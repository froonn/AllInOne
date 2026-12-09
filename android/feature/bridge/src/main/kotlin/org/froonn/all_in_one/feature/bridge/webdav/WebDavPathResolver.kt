package org.froonn.all_in_one.feature.bridge.webdav

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI

sealed interface PathResolution {
    data class Valid(
        val file: File,
        val relativePath: String,
    ) : PathResolution

    data object TraversalForbidden : PathResolution
    data object BadRequest : PathResolution
}

object WebDavPathResolver {

    const val DAV_PREFIX = "/dav"

    /**
     * Resolves a raw percent-encoded sub-path (relative to `/dav`) strictly inside [rootDir].
     * Rejects null bytes, encoded path separators (`%2F`, `%5C`), `..` segments, and symlink escapes.
     */
    fun resolve(rootDir: File, rawSubPath: String): PathResolution {
        val rootCanonical = runCatching { rootDir.canonicalFile }.getOrElse { return PathResolution.BadRequest }

        val cleanedRaw = rawSubPath
            .substringBefore('?')
            .substringBefore('#')
            .trimStart('/')
            .trimEnd('/')

        if (cleanedRaw.isEmpty()) {
            return PathResolution.Valid(file = rootCanonical, relativePath = "")
        }

        val rawSegments = cleanedRaw.split('/')
        val decodedSegments = ArrayList<String>(rawSegments.size)

        for (rawSegment in rawSegments) {
            if (rawSegment.isEmpty()) continue
            val decoded = decodePercentUtf8(rawSegment) ?: return PathResolution.BadRequest
            if (decoded.contains('\u0000') || decoded.contains('/') || decoded.contains('\\')) {
                return PathResolution.TraversalForbidden
            }
            if (decoded == "." || decoded == "..") {
                return PathResolution.TraversalForbidden
            }
            decodedSegments.add(decoded)
        }

        if (decodedSegments.isEmpty()) {
            return PathResolution.Valid(file = rootCanonical, relativePath = "")
        }

        val relativePath = decodedSegments.joinToString("/")
        val candidate = decodedSegments.fold(rootCanonical) { acc, seg -> File(acc, seg) }
        val canonicalCandidate = runCatching { candidate.canonicalFile }
            .getOrElse { return PathResolution.BadRequest }

        if (!isInsideRoot(rootCanonical, canonicalCandidate)) {
            return PathResolution.TraversalForbidden
        }

        return PathResolution.Valid(
            file = canonicalCandidate,
            relativePath = relativePath,
        )
    }

    /**
     * Extracts the raw percent-encoded sub-path after `/dav` from a full request URI
     * (e.g. `/dav/My%20Docs/file.txt?x=1` -> `/My%20Docs/file.txt`).
     */
    fun extractSubPathFromRequestUri(requestUri: String): String {
        val pathOnly = requestUri.substringBefore('?').substringBefore('#')
        return when {
            pathOnly == DAV_PREFIX -> ""
            pathOnly.startsWith("$DAV_PREFIX/") -> pathOnly.removePrefix(DAV_PREFIX)
            else -> pathOnly
        }
    }

    /**
     * Extracts the raw percent-encoded sub-path after `/dav` from a WebDAV `Destination` header
     * (absolute URL like `https://host:8443/dav/a/b` or absolute path `/dav/a/b`).
     * Returns null if the header is malformed or does not point inside `/dav`.
     */
    fun extractSubPathFromDestinationHeader(destinationHeader: String): String? {
        val trimmed = destinationHeader.trim()
        if (trimmed.isEmpty()) return null

        val rawPath = if (trimmed.contains("://")) {
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            uri.rawPath ?: return null
        } else {
            trimmed.substringBefore('?').substringBefore('#')
        }

        return when {
            rawPath == DAV_PREFIX -> ""
            rawPath.startsWith("$DAV_PREFIX/") -> rawPath.removePrefix(DAV_PREFIX)
            else -> null
        }
    }

    /**
     * Builds a standards-compliant, UTF-8 percent-encoded WebDAV `<D:href>` value.
     * Collections always end with a trailing `/`.
     */
    fun buildHref(relativePath: String, isCollection: Boolean): String {
        if (relativePath.isEmpty()) {
            return "$DAV_PREFIX/"
        }
        val encoded = relativePath
            .split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { encodePathSegmentUtf8(it) }
        val suffix = if (isCollection) "/" else ""
        return "$DAV_PREFIX/$encoded$suffix"
    }

    fun isInsideRoot(rootCanonical: File, targetCanonical: File): Boolean {
        val rootPath = rootCanonical.path
        val targetPath = targetCanonical.path
        if (targetPath == rootPath) return true
        val prefix = if (rootPath.endsWith(File.separatorChar)) rootPath else rootPath + File.separatorChar
        return targetPath.startsWith(prefix)
    }

    /**
     * RFC 3986 path percent-decoding: preserves literal `+` (unlike application/x-www-form-urlencoded).
     * Returns null on malformed percent sequences.
     */
    fun decodePercentUtf8(input: String): String? {
        if ('%' !in input) return input
        val out = ByteArrayOutputStream(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '%') {
                if (i + 2 >= input.length) return null
                val hi = hexDigit(input[i + 1])
                val lo = hexDigit(input[i + 2])
                if (hi < 0 || lo < 0) return null
                out.write((hi shl 4) or lo)
                i += 3
            } else {
                val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                out.write(bytes)
                i++
            }
        }
        return out.toString(Charsets.UTF_8)
    }

    /**
     * RFC 3986 path segment percent-encoding: keeps unreserved `[A-Za-z0-9._~-]` literal and encodes
     * all other UTF-8 bytes as uppercase `%XX`.
     */
    fun encodePathSegmentUtf8(segment: String): String {
        val bytes = segment.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val unsigned = b.toInt() and 0xFF
            if (isUnreserved(unsigned)) {
                sb.append(unsigned.toChar())
            } else {
                sb.append('%')
                sb.append(HEX_CHARS[unsigned ushr 4])
                sb.append(HEX_CHARS[unsigned and 0x0F])
            }
        }
        return sb.toString()
    }

    private fun isUnreserved(code: Int): Boolean =
        (code in 'A'.code..'Z'.code) ||
            (code in 'a'.code..'z'.code) ||
            (code in '0'.code..'9'.code) ||
            code == '-'.code ||
            code == '.'.code ||
            code == '_'.code ||
            code == '~'.code

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> 10 + (c - 'a')
        in 'A'..'F' -> 10 + (c - 'A')
        else -> -1
    }

    private const val HEX_CHARS = "0123456789ABCDEF"
}
