package org.froonn.all_in_one.feature.bridge.webdav

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.bridge.data.BridgeSettings

/**
 * Streaming RFC 4918 WebDAV engine mounted under `/dav/{...}` on the TLS 1.3 BridgeServer.
 *
 * Designed for GNOME Files (GVfs `davs://`), `rclone`, and macOS Finder (`mount_webdav`):
 * - Zero full-file RAM buffering for `GET` / `PUT` / `COPY` (64 KB streaming chunks on [Dispatchers.IO]).
 * - `Accept-Ranges: bytes` + `206 Partial Content` for video scrubbing and QuickLook.
 * - Strict canonical path traversal protection inside the configured shared root.
 * - In-memory `LOCK` / `UNLOCK` (`DAV: 1, 2`) so macOS Finder mounts read/write.
 * - Optional in-memory virtualization for `.DS_Store` / `._*` and `403` for `.Spotlight-V100` / `.Trashes` / `.fseventsd`.
 */
class WebDavEngine(
    private val settingsProvider: () -> BridgeSettings,
    private val timeProvider: TimeProvider,
    private val lockManager: WebDavLockManager = WebDavLockManager(timeProvider),
    private val metadataFilter: MacOsMetadataFilter = MacOsMetadataFilter(),
) {

    suspend fun handle(call: ApplicationCall) {
        val settings = settingsProvider()
        if (!settings.webDavEnabled) {
            call.respond(
                HttpStatusCode.ServiceUnavailable,
                mapOf("error" to "WebDAV is disabled"),
            )
            return
        }

        val method = call.request.httpMethod
        if (method == HttpMethod.Options) {
            handleOptions(call)
            return
        }

        val rootDir = File(settings.webDavRootPath)
        val rootReady = withContext(Dispatchers.IO) {
            rootDir.exists() && rootDir.isDirectory && rootDir.canRead()
        }
        if (!rootReady) {
            call.respond(
                HttpStatusCode.ServiceUnavailable,
                mapOf("error" to "WebDAV root directory is unavailable or storage permission is not granted"),
            )
            return
        }

        val rawSubPath = WebDavPathResolver.extractSubPathFromRequestUri(call.request.uri)
        val resolved = when (val result = WebDavPathResolver.resolve(rootDir, rawSubPath)) {
            is PathResolution.Valid -> result
            PathResolution.TraversalForbidden -> {
                call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Path traversal is forbidden"))
                return
            }
            PathResolution.BadRequest -> {
                call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Malformed WebDAV path"))
                return
            }
        }

        val filterEnabled = settings.filterMacOsMetadata
        val disposition = metadataFilter.classify(resolved.relativePath, filterEnabled)
        if (disposition == MetadataDisposition.BLOCKED) {
            call.respond(HttpStatusCode.Forbidden)
            return
        }

        when (method.value.uppercase()) {
            "PROPFIND" -> handlePropfind(call, rootDir, resolved, disposition, filterEnabled)
            "PROPPATCH" -> handleProppatch(call, resolved, disposition)
            "MKCOL" -> handleMkcol(call, resolved, disposition)
            "GET" -> handleGetOrHead(call, resolved, disposition, headOnly = false)
            "HEAD" -> handleGetOrHead(call, resolved, disposition, headOnly = true)
            "PUT" -> handlePut(call, resolved, disposition)
            "DELETE" -> handleDelete(call, resolved, disposition)
            "MOVE" -> handleMoveOrCopy(call, rootDir, resolved, disposition, filterEnabled, isMove = true)
            "COPY" -> handleMoveOrCopy(call, rootDir, resolved, disposition, filterEnabled, isMove = false)
            "LOCK" -> handleLock(call, resolved, disposition)
            "UNLOCK" -> handleUnlock(call)
            else -> {
                call.response.header(HttpHeaders.Allow, ALLOWED_METHODS)
                call.respond(HttpStatusCode.MethodNotAllowed)
            }
        }
    }

    private suspend fun handleOptions(call: ApplicationCall) {
        call.response.header("DAV", "1, 2")
        call.response.header(HttpHeaders.Allow, ALLOWED_METHODS)
        call.response.header("MS-Author-Via", "DAV")
        call.response.header(HttpHeaders.AcceptRanges, "bytes")
        call.respond(HttpStatusCode.OK)
    }

    private suspend fun handlePropfind(
        call: ApplicationCall,
        rootDir: File,
        resolved: PathResolution.Valid,
        disposition: MetadataDisposition,
        filterEnabled: Boolean,
    ) {
        val rawDepth = call.request.headers["Depth"]?.trim()
        val depth = when {
            rawDepth == null -> 1
            rawDepth == "0" -> 0
            rawDepth == "1" -> 1
            rawDepth.equals("infinity", ignoreCase = true) -> {
                call.respondText(
                    text = WebDavXml.buildFiniteDepthError(),
                    contentType = XML_CONTENT_TYPE,
                    status = HttpStatusCode.Forbidden,
                )
                return
            }
            else -> {
                call.respond(HttpStatusCode.BadRequest)
                return
            }
        }

        if (disposition == MetadataDisposition.VIRTUAL) {
            val entry = metadataFilter.get(resolved.relativePath)
            if (entry == null) {
                call.respond(HttpStatusCode.NotFound)
                return
            }
            val displayName = resolved.relativePath.substringAfterLast('/')
            val info = DavResourceInfo(
                href = WebDavPathResolver.buildHref(resolved.relativePath, isCollection = false),
                displayName = displayName,
                isCollection = false,
                contentLength = entry.size,
                lastModifiedMillis = entry.lastModifiedMillis,
                contentType = entry.contentType,
                etag = WebDavXml.computeEtag(entry.size, entry.lastModifiedMillis),
                activeLocks = lockManager.getLocksForPath(resolved.relativePath),
            )
            call.respondText(
                text = WebDavXml.buildPropfindMultiStatus(listOf(info)),
                contentType = XML_CONTENT_TYPE,
                status = MULTI_STATUS,
            )
            return
        }

        val resources = withContext(Dispatchers.IO) {
            val target = resolved.file
            if (!target.exists()) return@withContext null

            val rootCanonical = rootDir.canonicalFile
            val list = mutableListOf<DavResourceInfo>()
            list.add(buildFileResourceInfo(target, resolved.relativePath, rootCanonical))

            if (depth >= 1 && target.isDirectory) {
                val children = target.listFiles().orEmpty()
                    .filter { child ->
                        if (metadataFilter.isTemporaryUploadFile(child.name)) return@filter false
                        val childRel = joinRelative(resolved.relativePath, child.name)
                        if (filterEnabled && metadataFilter.classify(childRel, true) != MetadataDisposition.REAL) {
                            return@filter false
                        }
                        val childCanonical = runCatching { child.canonicalFile }.getOrNull() ?: return@filter false
                        WebDavPathResolver.isInsideRoot(rootCanonical, childCanonical)
                    }
                    .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))

                for (child in children) {
                    val childRel = joinRelative(resolved.relativePath, child.name)
                    list.add(buildFileResourceInfo(child, childRel, rootCanonical))
                }
            }
            list
        }

        if (resources == null) {
            call.respond(HttpStatusCode.NotFound)
            return
        }

        call.respondText(
            text = WebDavXml.buildPropfindMultiStatus(resources),
            contentType = XML_CONTENT_TYPE,
            status = MULTI_STATUS,
        )
    }

    private suspend fun handleProppatch(
        call: ApplicationCall,
        resolved: PathResolution.Valid,
        disposition: MetadataDisposition,
    ) {
        val exists = when (disposition) {
            MetadataDisposition.VIRTUAL -> metadataFilter.exists(resolved.relativePath)
            MetadataDisposition.REAL -> withContext(Dispatchers.IO) { resolved.file.exists() }
            MetadataDisposition.BLOCKED -> false
        }
        if (!exists) {
            call.respond(HttpStatusCode.NotFound)
            return
        }

        val isCollection = disposition == MetadataDisposition.REAL &&
            withContext(Dispatchers.IO) { resolved.file.isDirectory }
        val href = WebDavPathResolver.buildHref(resolved.relativePath, isCollection = isCollection)
        call.respondText(
            text = WebDavXml.buildPropPatchMultiStatus(href),
            contentType = XML_CONTENT_TYPE,
            status = MULTI_STATUS,
        )
    }

    private suspend fun handleMkcol(
        call: ApplicationCall,
        resolved: PathResolution.Valid,
        disposition: MetadataDisposition,
    ) {
        if (disposition == MetadataDisposition.VIRTUAL) {
            call.respond(HttpStatusCode.Forbidden)
            return
        }

        val contentLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0L
        if (contentLength > 0L) {
            call.respond(HttpStatusCode.UnsupportedMediaType)
            return
        }

        val status = withContext(Dispatchers.IO) {
            val target = resolved.file
            if (target.exists()) return@withContext HttpStatusCode.MethodNotAllowed
            val parent = target.parentFile
            if (parent == null || !parent.exists() || !parent.isDirectory) {
                return@withContext HttpStatusCode.Conflict
            }
            if (target.mkdir()) HttpStatusCode.Created else HttpStatusCode.InternalServerError
        }
        call.respond(status)
    }

    private suspend fun handleGetOrHead(
        call: ApplicationCall,
        resolved: PathResolution.Valid,
        disposition: MetadataDisposition,
        headOnly: Boolean,
    ) {
        if (disposition == MetadataDisposition.VIRTUAL) {
            val entry = metadataFilter.get(resolved.relativePath)
            if (entry == null) {
                call.respond(HttpStatusCode.NotFound)
                return
            }
            serveBytes(
                call = call,
                bytes = entry.bytes,
                lastModifiedMillis = entry.lastModifiedMillis,
                contentType = parseContentTypeSafe(entry.contentType),
                headOnly = headOnly,
            )
            return
        }

        val meta = withContext(Dispatchers.IO) {
            val target = resolved.file
            if (!target.exists()) return@withContext null
            FileMeta(
                file = target,
                isDirectory = target.isDirectory,
                length = if (target.isDirectory) 0L else target.length(),
                lastModified = target.lastModified().takeIf { it > 0L } ?: timeProvider.nowMillis(),
            )
        }

        if (meta == null) {
            call.respond(HttpStatusCode.NotFound)
            return
        }

        if (meta.isDirectory) {
            call.response.header(HttpHeaders.Allow, COLLECTION_METHODS)
            call.respond(HttpStatusCode.MethodNotAllowed)
            return
        }

        val contentType = guessContentType(meta.file.name)
        val etag = WebDavXml.computeEtag(meta.length, meta.lastModified)
        val lastModifiedStr = WebDavXml.formatHttpDate(meta.lastModified)

        call.response.header(HttpHeaders.AcceptRanges, "bytes")
        call.response.header(HttpHeaders.ETag, etag)
        call.response.header(HttpHeaders.LastModified, lastModifiedStr)

        if (headOnly) {
            call.respond(
                HeaderOnlyContent(
                    contentType = contentType,
                    contentLength = meta.length,
                    status = HttpStatusCode.OK,
                ),
            )
            return
        }

        val rangeHeader = call.request.headers[HttpHeaders.Range]
        when (val range = WebDavRangeParser.parse(rangeHeader, meta.length)) {
            ByteRangeResult.Unsatisfiable -> {
                call.response.header(HttpHeaders.ContentRange, "bytes */${meta.length}")
                call.respond(HttpStatusCode.RequestedRangeNotSatisfiable)
            }

            is ByteRangeResult.Satisfiable -> {
                call.response.header(
                    HttpHeaders.ContentRange,
                    "bytes ${range.start}-${range.endInclusive}/${meta.length}",
                )
                call.respond(
                    StreamingFileContent(
                        file = meta.file,
                        offset = range.start,
                        length = range.length,
                        contentType = contentType,
                        status = HttpStatusCode.PartialContent,
                    ),
                )
            }

            ByteRangeResult.None -> {
                call.respond(
                    StreamingFileContent(
                        file = meta.file,
                        offset = 0L,
                        length = meta.length,
                        contentType = contentType,
                        status = HttpStatusCode.OK,
                    ),
                )
            }
        }
    }

    private suspend fun serveBytes(
        call: ApplicationCall,
        bytes: ByteArray,
        lastModifiedMillis: Long,
        contentType: ContentType,
        headOnly: Boolean,
    ) {
        val total = bytes.size.toLong()
        call.response.header(HttpHeaders.AcceptRanges, "bytes")
        call.response.header(HttpHeaders.ETag, WebDavXml.computeEtag(total, lastModifiedMillis))
        call.response.header(HttpHeaders.LastModified, WebDavXml.formatHttpDate(lastModifiedMillis))

        if (headOnly) {
            call.respond(
                HeaderOnlyContent(
                    contentType = contentType,
                    contentLength = total,
                    status = HttpStatusCode.OK,
                ),
            )
            return
        }

        when (val range = WebDavRangeParser.parse(call.request.headers[HttpHeaders.Range], total)) {
            ByteRangeResult.Unsatisfiable -> {
                call.response.header(HttpHeaders.ContentRange, "bytes */$total")
                call.respond(HttpStatusCode.RequestedRangeNotSatisfiable)
            }

            is ByteRangeResult.Satisfiable -> {
                call.response.header(
                    HttpHeaders.ContentRange,
                    "bytes ${range.start}-${range.endInclusive}/$total",
                )
                val slice = bytes.copyOfRange(range.start.toInt(), range.endInclusive.toInt() + 1)
                call.respond(
                    StreamingByteArrayContent(
                        bytes = slice,
                        contentType = contentType,
                        status = HttpStatusCode.PartialContent,
                    ),
                )
            }

            ByteRangeResult.None -> {
                call.respond(
                    StreamingByteArrayContent(
                        bytes = bytes,
                        contentType = contentType,
                        status = HttpStatusCode.OK,
                    ),
                )
            }
        }
    }

    private suspend fun handlePut(
        call: ApplicationCall,
        resolved: PathResolution.Valid,
        disposition: MetadataDisposition,
    ) {
        if (resolved.relativePath.isEmpty()) {
            call.respond(HttpStatusCode.MethodNotAllowed)
            return
        }

        if (disposition == MetadataDisposition.VIRTUAL) {
            val bytes = readChannelCapped(call.receiveChannel(), MacOsMetadataFilter.DEFAULT_MAX_ENTRY_BYTES)
            val now = timeProvider.nowMillis()
            val existed = metadataFilter.put(resolved.relativePath, bytes, now)
            call.response.header(HttpHeaders.ETag, WebDavXml.computeEtag(bytes.size.toLong(), now))
            call.respond(if (existed) HttpStatusCode.NoContent else HttpStatusCode.Created)
            return
        }

        val channel = call.receiveChannel()
        val result = withContext(Dispatchers.IO) {
            val target = resolved.file
            if (target.exists() && target.isDirectory) {
                return@withContext PutOutcome.Error(HttpStatusCode.MethodNotAllowed)
            }
            val parent = target.parentFile
            if (parent == null || !parent.exists() || !parent.isDirectory) {
                return@withContext PutOutcome.Error(HttpStatusCode.Conflict)
            }

            val existed = target.exists()
            val tempFile = File(parent, "${MacOsMetadataFilter.TEMP_UPLOAD_PREFIX}${UUID.randomUUID()}")
            try {
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    while (true) {
                        val read = channel.readAvailable(buffer, 0, buffer.size)
                        if (read == -1) break
                        if (read > 0) {
                            output.write(buffer, 0, read)
                        }
                    }
                    output.flush()
                }

                replaceFileAtomically(tempFile, target)
                val size = target.length()
                val mtime = target.lastModified().takeIf { it > 0L } ?: timeProvider.nowMillis()
                PutOutcome.Success(
                    existed = existed,
                    etag = WebDavXml.computeEtag(size, mtime),
                )
            } catch (ex: Throwable) {
                runCatching { tempFile.delete() }
                throw ex
            }
        }

        when (result) {
            is PutOutcome.Error -> call.respond(result.status)
            is PutOutcome.Success -> {
                call.response.header(HttpHeaders.ETag, result.etag)
                call.respond(if (result.existed) HttpStatusCode.NoContent else HttpStatusCode.Created)
            }
        }
    }

    private suspend fun handleDelete(
        call: ApplicationCall,
        resolved: PathResolution.Valid,
        disposition: MetadataDisposition,
    ) {
        if (resolved.relativePath.isEmpty()) {
            call.respond(HttpStatusCode.Forbidden)
            return
        }

        if (disposition == MetadataDisposition.VIRTUAL) {
            val removed = metadataFilter.delete(resolved.relativePath)
            lockManager.removeLocksUnder(resolved.relativePath)
            call.respond(if (removed) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
            return
        }

        val status = withContext(Dispatchers.IO) {
            val target = resolved.file
            if (!target.exists()) return@withContext HttpStatusCode.NotFound
            val deleted = if (target.isDirectory) target.deleteRecursively() else target.delete()
            if (deleted) HttpStatusCode.NoContent else HttpStatusCode.InternalServerError
        }
        if (status == HttpStatusCode.NoContent) {
            lockManager.removeLocksUnder(resolved.relativePath)
        }
        call.respond(status)
    }

    private suspend fun handleMoveOrCopy(
        call: ApplicationCall,
        rootDir: File,
        source: PathResolution.Valid,
        sourceDisposition: MetadataDisposition,
        filterEnabled: Boolean,
        isMove: Boolean,
    ) {
        if (source.relativePath.isEmpty()) {
            call.respond(HttpStatusCode.Forbidden)
            return
        }

        val destinationHeader = call.request.headers["Destination"]
        val destRawSubPath = destinationHeader?.let {
            WebDavPathResolver.extractSubPathFromDestinationHeader(it)
        }
        if (destRawSubPath == null) {
            call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Missing or invalid Destination header"))
            return
        }

        val dest = when (val res = WebDavPathResolver.resolve(rootDir, destRawSubPath)) {
            is PathResolution.Valid -> res
            PathResolution.TraversalForbidden -> {
                call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Destination path traversal is forbidden"))
                return
            }
            PathResolution.BadRequest -> {
                call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Malformed Destination path"))
                return
            }
        }

        if (dest.relativePath.isEmpty() || source.relativePath == dest.relativePath) {
            call.respond(HttpStatusCode.Forbidden)
            return
        }

        if (dest.relativePath.startsWith("${source.relativePath}/")) {
            call.respond(HttpStatusCode.Conflict)
            return
        }

        val destDisposition = metadataFilter.classify(dest.relativePath, filterEnabled)
        if (destDisposition == MetadataDisposition.BLOCKED) {
            call.respond(HttpStatusCode.Forbidden)
            return
        }

        val overwrite = !call.request.headers["Overwrite"].equals("F", ignoreCase = true)
        val depthInfinity = !call.request.headers["Depth"].equals("0", ignoreCase = true)
        val now = timeProvider.nowMillis()

        // Virtual source handling
        if (sourceDisposition == MetadataDisposition.VIRTUAL) {
            val srcEntry = metadataFilter.get(source.relativePath)
            if (srcEntry == null) {
                call.respond(HttpStatusCode.NotFound)
                return
            }
            if (destDisposition == MetadataDisposition.VIRTUAL) {
                val destExisted = metadataFilter.exists(dest.relativePath)
                if (destExisted && !overwrite) {
                    call.respond(HttpStatusCode.PreconditionFailed)
                    return
                }
                if (isMove) {
                    metadataFilter.move(source.relativePath, dest.relativePath, now)
                    lockManager.moveLocks(source.relativePath, dest.relativePath)
                } else {
                    metadataFilter.copy(source.relativePath, dest.relativePath, now)
                }
                call.respond(if (destExisted) HttpStatusCode.NoContent else HttpStatusCode.Created)
                return
            } else {
                // Virtual -> Real
                val status = withContext(Dispatchers.IO) {
                    val destFile = dest.file
                    val parent = destFile.parentFile
                    if (parent == null || !parent.exists() || !parent.isDirectory) {
                        return@withContext HttpStatusCode.Conflict
                    }
                    val destExisted = destFile.exists()
                    if (destExisted && !overwrite) return@withContext HttpStatusCode.PreconditionFailed
                    if (destExisted && destFile.isDirectory) destFile.deleteRecursively()
                    destFile.writeBytes(srcEntry.bytes)
                    if (isMove) {
                        metadataFilter.delete(source.relativePath)
                        lockManager.moveLocks(source.relativePath, dest.relativePath)
                    }
                    if (destExisted) HttpStatusCode.NoContent else HttpStatusCode.Created
                }
                call.respond(status)
                return
            }
        }

        // Real -> Virtual (e.g. Finder renaming a real file to ._* metadata)
        if (destDisposition == MetadataDisposition.VIRTUAL) {
            val status = withContext(Dispatchers.IO) {
                val srcFile = source.file
                if (!srcFile.exists()) return@withContext HttpStatusCode.NotFound
                if (srcFile.isDirectory) return@withContext HttpStatusCode.Forbidden
                val destExisted = metadataFilter.exists(dest.relativePath)
                if (destExisted && !overwrite) return@withContext HttpStatusCode.PreconditionFailed
                val capped = readFileCapped(srcFile, MacOsMetadataFilter.DEFAULT_MAX_ENTRY_BYTES)
                metadataFilter.put(dest.relativePath, capped, now)
                if (isMove) {
                    srcFile.delete()
                    lockManager.moveLocks(source.relativePath, dest.relativePath)
                }
                if (destExisted) HttpStatusCode.NoContent else HttpStatusCode.Created
            }
            call.respond(status)
            return
        }

        // Real -> Real
        val status = withContext(Dispatchers.IO) {
            val srcFile = source.file
            val dstFile = dest.file
            if (!srcFile.exists()) return@withContext HttpStatusCode.NotFound

            val dstParent = dstFile.parentFile
            if (dstParent == null || !dstParent.exists() || !dstParent.isDirectory) {
                return@withContext HttpStatusCode.Conflict
            }

            val destExisted = dstFile.exists()
            if (destExisted && !overwrite) {
                return@withContext HttpStatusCode.PreconditionFailed
            }

            if (destExisted) {
                val cleared = if (dstFile.isDirectory) dstFile.deleteRecursively() else dstFile.delete()
                if (!cleared) return@withContext HttpStatusCode.InternalServerError
            }

            val rootCanonical = rootDir.canonicalFile
            if (isMove) {
                val moved = runCatching {
                    Files.move(srcFile.toPath(), dstFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    true
                }.getOrElse {
                    srcFile.renameTo(dstFile)
                }
                if (!moved) {
                    val copied = copyRecursivelyStreaming(srcFile, dstFile, rootCanonical, recursive = true)
                    if (!copied) return@withContext HttpStatusCode.InternalServerError
                    if (srcFile.isDirectory) srcFile.deleteRecursively() else srcFile.delete()
                }
                lockManager.moveLocks(source.relativePath, dest.relativePath)
            } else {
                val copied = copyRecursivelyStreaming(srcFile, dstFile, rootCanonical, recursive = depthInfinity)
                if (!copied) return@withContext HttpStatusCode.InternalServerError
            }

            if (destExisted) HttpStatusCode.NoContent else HttpStatusCode.Created
        }
        call.respond(status)
    }

    private suspend fun handleLock(
        call: ApplicationCall,
        resolved: PathResolution.Valid,
        disposition: MetadataDisposition,
    ) {
        val timeoutHeader = call.request.headers["Timeout"]
        val ifHeader = call.request.headers[HttpHeaders.If]
        val bodyBytes = readChannelCapped(call.receiveChannel(), MAX_LOCK_BODY_BYTES)
        val bodyText = bodyBytes.toString(Charsets.UTF_8)

        // Lock refresh (empty body + If: (<opaquelocktoken:...>) header)
        if (bodyText.isBlank() && !ifHeader.isNullOrBlank()) {
            val refreshed = lockManager.refresh(ifHeader, timeoutHeader)
            if (refreshed == null) {
                call.respond(HttpStatusCode.PreconditionFailed)
                return
            }
            call.response.header("Lock-Token", "<${refreshed.token}>")
            call.respondText(
                text = WebDavXml.buildLockDiscoveryResponse(refreshed),
                contentType = XML_CONTENT_TYPE,
                status = HttpStatusCode.OK,
            )
            return
        }

        val depth = call.request.headers["Depth"]?.trim() ?: "0"
        val owner = WebDavXml.extractLockOwner(bodyText)
        val scope = WebDavXml.extractLockScope(bodyText)

        var createdNew = false
        if (disposition == MetadataDisposition.VIRTUAL) {
            if (!metadataFilter.exists(resolved.relativePath)) {
                metadataFilter.put(resolved.relativePath, ByteArray(0), timeProvider.nowMillis())
                createdNew = true
            }
        } else {
            val prepError = withContext(Dispatchers.IO) {
                val target = resolved.file
                if (!target.exists()) {
                    val parent = target.parentFile
                    if (parent == null || !parent.exists() || !parent.isDirectory) {
                        return@withContext HttpStatusCode.Conflict
                    }
                    if (!target.createNewFile()) {
                        return@withContext HttpStatusCode.InternalServerError
                    }
                    createdNew = true
                }
                null
            }
            if (prepError != null) {
                call.respond(prepError)
                return
            }
        }

        val acquired = lockManager.acquire(
            relativePath = resolved.relativePath,
            depth = depth,
            scope = scope,
            type = "write",
            owner = owner,
            requestedTimeoutHeader = timeoutHeader,
        )

        call.response.header("Lock-Token", "<${acquired.token}>")
        call.respondText(
            text = WebDavXml.buildLockDiscoveryResponse(acquired),
            contentType = XML_CONTENT_TYPE,
            status = if (createdNew) HttpStatusCode.Created else HttpStatusCode.OK,
        )
    }

    private suspend fun handleUnlock(call: ApplicationCall) {
        val lockTokenHeader = call.request.headers["Lock-Token"]
        if (lockTokenHeader.isNullOrBlank()) {
            call.respond(HttpStatusCode.BadRequest)
            return
        }
        val unlocked = lockManager.unlock(lockTokenHeader)
        call.respond(if (unlocked) HttpStatusCode.NoContent else HttpStatusCode.Conflict)
    }

    private fun buildFileResourceInfo(
        file: File,
        relativePath: String,
        rootCanonical: File,
    ): DavResourceInfo {
        val isDir = file.isDirectory
        val length = if (isDir) 0L else file.length()
        val lastModified = file.lastModified().takeIf { it > 0L } ?: timeProvider.nowMillis()
        val displayName = if (relativePath.isEmpty()) {
            rootCanonical.name.ifEmpty { "dav" }
        } else {
            file.name
        }

        val (quotaAvail, quotaUsed) = if (isDir) {
            val total = rootCanonical.totalSpace.coerceAtLeast(0L)
            val usable = rootCanonical.usableSpace.coerceAtLeast(0L)
            val used = (total - usable).coerceAtLeast(0L)
            if (total > 0L) usable to used else null to null
        } else {
            null to null
        }

        return DavResourceInfo(
            href = WebDavPathResolver.buildHref(relativePath, isCollection = isDir),
            displayName = displayName,
            isCollection = isDir,
            contentLength = length,
            lastModifiedMillis = lastModified,
            contentType = if (isDir) null else guessContentType(file.name).toString(),
            etag = WebDavXml.computeEtag(length, lastModified),
            quotaAvailableBytes = quotaAvail,
            quotaUsedBytes = quotaUsed,
            activeLocks = lockManager.getLocksForPath(relativePath),
        )
    }

    private fun copyRecursivelyStreaming(
        source: File,
        dest: File,
        rootCanonical: File?,
        recursive: Boolean,
    ): Boolean {
        if (rootCanonical != null) {
            val srcCanonical = runCatching { source.canonicalFile }.getOrNull() ?: return false
            if (!WebDavPathResolver.isInsideRoot(rootCanonical, srcCanonical)) return false
        }
        if (source.isDirectory) {
            if (!dest.exists() && !dest.mkdir()) return false
            if (!recursive) return true
            val children = source.listFiles().orEmpty()
            for (child in children) {
                if (metadataFilter.isTemporaryUploadFile(child.name)) continue
                if (!copyRecursivelyStreaming(child, File(dest, child.name), rootCanonical, recursive = true)) {
                    return false
                }
            }
            return true
        }

        FileInputStream(source).use { input ->
            FileOutputStream(dest).use { output ->
                val buffer = ByteArray(STREAM_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                }
            }
        }
        return true
    }

    private fun replaceFileAtomically(tempFile: File, target: File) {
        try {
            Files.move(
                tempFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Throwable) {
            if (target.exists()) target.delete()
            if (!tempFile.renameTo(target)) {
                copyRecursivelyStreaming(tempFile, target, rootCanonical = null, recursive = false)
                tempFile.delete()
            }
        }
    }

    private suspend fun readChannelCapped(channel: ByteReadChannel, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read == -1) break
            if (read > 0 && total < maxBytes) {
                val toWrite = (maxBytes - total).coerceAtMost(read)
                out.write(buffer, 0, toWrite)
                total += toWrite
            }
        }
        return out.toByteArray()
    }

    private fun readFileCapped(file: File, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        FileInputStream(file).use { input ->
            val buffer = ByteArray(8 * 1024)
            var remaining = maxBytes
            while (remaining > 0) {
                val read = input.read(buffer, 0, buffer.size.coerceAtMost(remaining))
                if (read == -1) break
                out.write(buffer, 0, read)
                remaining -= read
            }
        }
        return out.toByteArray()
    }

    private fun joinRelative(parent: String, child: String): String =
        if (parent.isEmpty()) child else "$parent/$child"

    private fun parseContentTypeSafe(raw: String): ContentType =
        runCatching { ContentType.parse(raw) }.getOrDefault(ContentType.Application.OctetStream)

    private fun guessContentType(fileName: String): ContentType {
        val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        return when (ext) {
            "txt", "log" -> ContentType.Text.Plain.withCharset(Charsets.UTF_8)
            "md", "markdown" -> ContentType("text", "markdown").withCharset(Charsets.UTF_8)
            "html", "htm" -> ContentType.Text.Html.withCharset(Charsets.UTF_8)
            "css" -> ContentType.Text.CSS.withCharset(Charsets.UTF_8)
            "csv" -> ContentType.Text.CSV.withCharset(Charsets.UTF_8)
            "json" -> ContentType.Application.Json
            "xml" -> ContentType.Application.Xml
            "pdf" -> ContentType.Application.Pdf
            "zip" -> ContentType.Application.Zip
            "gz", "gzip" -> ContentType("application", "gzip")
            "tar" -> ContentType("application", "x-tar")
            "jpg", "jpeg" -> ContentType.Image.JPEG
            "png" -> ContentType.Image.PNG
            "gif" -> ContentType.Image.GIF
            "webp" -> ContentType("image", "webp")
            "heic", "heif" -> ContentType("image", "heic")
            "svg" -> ContentType.Image.SVG
            "mp4", "m4v" -> ContentType.Video.MP4
            "mkv" -> ContentType("video", "x-matroska")
            "webm" -> ContentType("video", "webm")
            "mov" -> ContentType.Video.QuickTime
            "mp3" -> ContentType.Audio.MPEG
            "m4a" -> ContentType("audio", "mp4")
            "flac" -> ContentType("audio", "flac")
            "ogg", "opus" -> ContentType.Audio.OGG
            "wav" -> ContentType("audio", "wav")
            "apk" -> ContentType("application", "vnd.android.package-archive")
            else -> ContentType.Application.OctetStream
        }
    }

    private data class FileMeta(
        val file: File,
        val isDirectory: Boolean,
        val length: Long,
        val lastModified: Long,
    )

    private sealed interface PutOutcome {
        data class Success(val existed: Boolean, val etag: String) : PutOutcome
        data class Error(val status: HttpStatusCode) : PutOutcome
    }

    private class HeaderOnlyContent(
        override val contentType: ContentType,
        override val contentLength: Long,
        override val status: HttpStatusCode,
    ) : OutgoingContent.NoContent()

    private class StreamingByteArrayContent(
        private val bytes: ByteArray,
        override val contentType: ContentType,
        override val status: HttpStatusCode,
    ) : OutgoingContent.ByteArrayContent() {
        override val contentLength: Long = bytes.size.toLong()
        override fun bytes(): ByteArray = bytes
    }

    private class StreamingFileContent(
        private val file: File,
        private val offset: Long,
        private val length: Long,
        override val contentType: ContentType,
        override val status: HttpStatusCode,
    ) : OutgoingContent.WriteChannelContent() {

        override val contentLength: Long = length

        override suspend fun writeTo(channel: ByteWriteChannel) {
            if (length <= 0L) return
            withContext(Dispatchers.IO) {
                RandomAccessFile(file, "r").use { raf ->
                    raf.seek(offset)
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    var remaining = length
                    while (remaining > 0L) {
                        val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                        val read = raf.read(buffer, 0, toRead)
                        if (read == -1) break
                        channel.writeFully(buffer, 0, read)
                        remaining -= read
                    }
                }
            }
        }
    }

    companion object {
        const val STREAM_BUFFER_SIZE = 64 * 1024 // 64 KB chunks
        private const val MAX_LOCK_BODY_BYTES = 64 * 1024

        private val MULTI_STATUS = HttpStatusCode(207, "Multi-Status")
        private val XML_CONTENT_TYPE = ContentType.Application.Xml.withCharset(Charsets.UTF_8)

        private const val ALLOWED_METHODS =
            "OPTIONS, GET, HEAD, PUT, DELETE, MKCOL, PROPFIND, PROPPATCH, MOVE, COPY, LOCK, UNLOCK"

        private const val COLLECTION_METHODS =
            "OPTIONS, PROPFIND, PROPPATCH, MKCOL, DELETE, MOVE, COPY, LOCK, UNLOCK"
    }
}
