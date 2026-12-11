package org.froonn.all_in_one.feature.share.server

import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeRouteContributor
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.core.common.formatBytes
import org.froonn.all_in_one.feature.share.data.ShareSessionStore
import org.froonn.all_in_one.feature.share.data.ShareUploadDirProvider
import org.froonn.all_in_one.feature.share.model.GuestShareSession
import org.froonn.all_in_one.feature.share.model.ShareDeliveryStatus
import org.froonn.all_in_one.feature.share.model.ShareFilenameSanitizer
import org.froonn.all_in_one.feature.share.model.ShareHistoryEntry
import org.froonn.all_in_one.feature.share.model.ShareItemKind
import org.froonn.all_in_one.feature.share.model.StagedShareFile

/**
 * Contributes both:
 * 1. Authenticated `/api/share/files/{fileId}` download route for paired desktop companions.
 * 2. Public one-time-token guest web-drop routes under `/share/{token}` so any browser on a guest
 *    PC can download shared files or stream uploads to the S24 without installing client software.
 */
class ShareRouteContributor(
    private val sessionStore: ShareSessionStore,
    private val uploadDirProvider: ShareUploadDirProvider,
    private val timeProvider: TimeProvider,
) : BridgeRouteContributor {

    override fun registerAuthenticatedRoutes(route: Route) {
        route.route("/api/share") {
            get("/files/{fileId}") {
                val fileId = call.parameters["fileId"].orEmpty()
                val staged = sessionStore.getStagedFile(fileId)
                if (staged == null) {
                    call.respond(HttpStatusCode.NotFound, mapOf("error" to "Shared file not found or expired"))
                    return@get
                }
                respondStreamingFile(call, staged)
            }
        }
    }

    override fun registerPublicRoutes(route: Route) {
        route.route("/share/{token}") {
            get {
                val token = call.parameters["token"]
                val session = sessionStore.resolveValidGuestSession(token)
                if (session == null) {
                    call.respondText(
                        text = buildExpiredHtml(),
                        contentType = ContentType.Text.Html.withCharset(Charsets.UTF_8),
                        status = HttpStatusCode.NotFound,
                    )
                    return@get
                }

                call.respondText(
                    text = buildGuestDropHtml(session, timeProvider.nowMillis()),
                    contentType = ContentType.Text.Html.withCharset(Charsets.UTF_8),
                    status = HttpStatusCode.OK,
                )
            }

            get("/files/{fileId}") {
                val token = call.parameters["token"]
                val session = sessionStore.resolveValidGuestSession(token)
                if (session == null) {
                    call.respond(HttpStatusCode.NotFound)
                    return@get
                }
                val fileId = call.parameters["fileId"].orEmpty()
                val staged = session.files.firstOrNull { it.id == fileId }?.takeIf { it.file.exists() }
                if (staged == null) {
                    call.respond(HttpStatusCode.NotFound)
                    return@get
                }

                sessionStore.recordGuestDownload(session.token)
                respondStreamingFile(call, staged)
            }

            post("/upload") {
                val token = call.parameters["token"]
                val session = sessionStore.resolveValidGuestSession(token)
                if (session == null) {
                    call.respond(HttpStatusCode.NotFound, mapOf("error" to "Session expired or invalid"))
                    return@post
                }
                if (!session.allowUpload) {
                    call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Uploads disabled for this session"))
                    return@post
                }

                val rawHeaderName = call.request.headers[HEADER_FILE_NAME]
                    ?.let { encoded -> runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded) }
                val safeName = ShareFilenameSanitizer.sanitize(rawHeaderName, fallback = "upload_${timeProvider.nowMillis()}.bin")

                val channel = call.receiveChannel()
                val savedFile = withContext(Dispatchers.IO) {
                    val incomingDir = uploadDirProvider.resolveIncomingDir().canonicalFile
                    incomingDir.mkdirs()

                    val target = resolveUniqueDestination(incomingDir, safeName)
                    if (!target.canonicalFile.path.startsWith(incomingDir.path + File.separator)) {
                        return@withContext null
                    }

                    val tempFile = File(incomingDir, ".allinone-share-tmp-${UUID.randomUUID()}")
                    try {
                        FileOutputStream(tempFile).use { output ->
                            val buffer = ByteArray(STREAM_BUFFER_SIZE)
                            while (true) {
                                val read = channel.readAvailable(buffer, 0, buffer.size)
                                if (read == -1) break
                                if (read > 0) output.write(buffer, 0, read)
                            }
                            output.flush()
                        }
                        runCatching {
                            Files.move(tempFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                        }.onFailure {
                            if (!tempFile.renameTo(target)) {
                                tempFile.copyTo(target, overwrite = true)
                                tempFile.delete()
                            }
                        }
                        target
                    } catch (ex: Throwable) {
                        runCatching { tempFile.delete() }
                        throw ex
                    }
                }

                if (savedFile == null) {
                    call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Invalid filename"))
                    return@post
                }

                sessionStore.recordGuestUpload(session.token)
                sessionStore.addHistory(
                    ShareHistoryEntry(
                        id = UUID.randomUUID().toString(),
                        kind = ShareItemKind.GUEST_UPLOAD,
                        title = savedFile.name,
                        targetLabel = "Guest Web",
                        sizeBytes = savedFile.length(),
                        timestampMillis = timeProvider.nowMillis(),
                        status = ShareDeliveryStatus.RECEIVED,
                    ),
                )

                val responseJson = buildJsonObject {
                    put("ok", true)
                    put("name", savedFile.name)
                    put("size", savedFile.length())
                }.toString()
                call.respondText(
                    text = responseJson,
                    contentType = ContentType.Application.Json,
                    status = HttpStatusCode.Created,
                )
            }
        }
    }

    private suspend fun respondStreamingFile(call: ApplicationCall, staged: StagedShareFile) {
        val disposition = ContentDisposition.Attachment
            .withParameter(ContentDisposition.Parameters.FileName, staged.displayName)
            .toString()
        call.response.header(HttpHeaders.ContentDisposition, disposition)
        val contentType = runCatching { ContentType.parse(staged.mimeType) }
            .getOrDefault(ContentType.Application.OctetStream)

        call.respond(
            StreamingShareFileContent(
                file = staged.file,
                contentType = contentType,
                length = staged.file.length(),
            ),
        )
    }

    private fun resolveUniqueDestination(dir: File, safeName: String): File {
        val initial = File(dir, safeName)
        if (!initial.exists()) return initial

        val dotIdx = safeName.lastIndexOf('.')
        val base = if (dotIdx > 0) safeName.substring(0, dotIdx) else safeName
        val ext = if (dotIdx > 0) safeName.substring(dotIdx) else ""
        for (i in 1..999) {
            val candidate = File(dir, "$base ($i)$ext")
            if (!candidate.exists()) return candidate
        }
        return File(dir, "${base}_${UUID.randomUUID().toString().take(6)}$ext")
    }

    private fun buildGuestDropHtml(session: GuestShareSession, nowMillis: Long): String {
        val remainingMin = ((session.expiresAtMillis - nowMillis).coerceAtLeast(0L) / 60_000L).coerceAtLeast(1L)
        val filesHtml = if (session.files.isEmpty()) {
            "<p class=\"muted\">No files attached for download.</p>"
        } else {
            session.files.joinToString("\n") { file ->
                val escapedName = escapeHtml(file.displayName)
                val sizeStr = escapeHtml(formatBytes(file.sizeBytes))
                """
                <div class="file-row">
                  <div class="file-meta">
                    <div class="file-name">$escapedName</div>
                    <div class="muted">$sizeStr</div>
                  </div>
                  <a class="btn" href="/share/${session.token}/files/${file.id}">Download</a>
                </div>
                """.trimIndent()
            }
        }

        val uploadSection = if (session.allowUpload) {
            """
            <section class="card">
              <h2>Send files to Galaxy S24</h2>
              <p class="muted">Select one or more files to stream directly to this phone.</p>
              <input id="fileInput" type="file" multiple />
              <button id="uploadBtn" class="btn primary" type="button">Upload to phone</button>
              <div id="status" class="status muted"></div>
            </section>
            <script>
              const btn = document.getElementById('uploadBtn');
              const input = document.getElementById('fileInput');
              const status = document.getElementById('status');
              btn.addEventListener('click', async () => {
                const files = Array.from(input.files || []);
                if (!files.length) { status.textContent = 'Choose files first.'; return; }
                btn.disabled = true;
                try {
                  for (let i = 0; i < files.length; i++) {
                    const f = files[i];
                    status.textContent = 'Uploading (' + (i + 1) + '/' + files.length + '): ' + f.name + '...';
                    const res = await fetch('/share/${session.token}/upload', {
                      method: 'POST',
                      headers: { 'X-File-Name': encodeURIComponent(f.name) },
                      body: f
                    });
                    if (!res.ok) throw new Error('HTTP ' + res.status);
                  }
                  status.textContent = 'Uploaded ' + files.length + ' file(s) to Galaxy S24.';
                  input.value = '';
                } catch (e) {
                  status.textContent = 'Upload failed: ' + e.message;
                } finally {
                  btn.disabled = false;
                }
              });
            </script>
            """.trimIndent()
        } else {
            ""
        }

        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1" />
              <title>AllInOne Quick Share</title>
              <style>
                :root { color-scheme: light dark; font-family: system-ui, -apple-system, sans-serif; }
                body { max-width: 640px; margin: 24px auto; padding: 0 16px; line-height: 1.45; }
                h1 { font-size: 1.4rem; margin-bottom: 4px; }
                h2 { font-size: 1.05rem; margin-top: 0; }
                .muted { opacity: 0.72; font-size: 0.9rem; }
                .card { border: 1px solid rgba(127,127,127,.28); border-radius: 16px; padding: 16px; margin: 16px 0; }
                .file-row { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 10px 0; border-top: 1px solid rgba(127,127,127,.18); }
                .file-row:first-of-type { border-top: none; }
                .file-meta { min-width: 0; }
                .file-name { font-weight: 600; word-break: break-all; }
                .btn { display: inline-block; padding: 8px 14px; border-radius: 10px; border: 1px solid rgba(127,127,127,.35); text-decoration: none; color: inherit; background: transparent; cursor: pointer; font-weight: 600; }
                .btn.primary { background: #4C8DFF; color: #fff; border-color: #4C8DFF; margin-top: 10px; }
                input[type=file] { display: block; width: 100%; margin-top: 8px; }
                .status { margin-top: 10px; }
              </style>
            </head>
            <body>
              <h1>AllInOne Quick Share</h1>
              <p class="muted">Temporary session · expires in ~$remainingMin min</p>
              <section class="card">
                <h2>Files from Galaxy S24</h2>
                $filesHtml
              </section>
              $uploadSection
            </body>
            </html>
        """.trimIndent()
    }

    private fun buildExpiredHtml(): String = """
        <!doctype html>
        <html lang="en">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width, initial-scale=1" />
          <title>Session expired</title>
          <style>
            :root { color-scheme: light dark; font-family: system-ui, sans-serif; }
            body { max-width: 520px; margin: 48px auto; padding: 0 16px; text-align: center; }
          </style>
        </head>
        <body>
          <h1>Link expired or revoked</h1>
          <p>Generate a new one-time QR link in AllInOne on Galaxy S24.</p>
        </body>
        </html>
    """.trimIndent()

    private fun escapeHtml(input: String): String = buildString(input.length) {
        for (ch in input) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private class StreamingShareFileContent(
        private val file: File,
        override val contentType: ContentType,
        private val length: Long,
    ) : OutgoingContent.WriteChannelContent() {
        override val contentLength: Long = length

        override suspend fun writeTo(channel: ByteWriteChannel) {
            withContext(Dispatchers.IO) {
                FileInputStream(file).use { input ->
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        channel.writeFully(buffer, 0, read)
                    }
                }
            }
        }
    }

    companion object {
        const val HEADER_FILE_NAME = "X-File-Name"
        private const val STREAM_BUFFER_SIZE = 64 * 1024
    }
}
