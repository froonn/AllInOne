package org.froonn.all_in_one.feature.bridge.webdav

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

data class DavResourceInfo(
    val href: String,
    val displayName: String,
    val isCollection: Boolean,
    val contentLength: Long,
    val lastModifiedMillis: Long,
    val contentType: String?,
    val etag: String,
    val quotaAvailableBytes: Long? = null,
    val quotaUsedBytes: Long? = null,
    val activeLocks: List<WebDavLock> = emptyList(),
)

object WebDavXml {

    private val rfc1123Formatter: DateTimeFormatter = DateTimeFormatter
        .ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        .withZone(ZoneOffset.UTC)

    private val iso8601Formatter: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT

    fun formatHttpDate(epochMillis: Long): String =
        rfc1123Formatter.format(Instant.ofEpochMilli(epochMillis))

    fun formatIsoDate(epochMillis: Long): String =
        iso8601Formatter.format(Instant.ofEpochMilli(epochMillis))

    fun computeEtag(size: Long, lastModifiedMillis: Long): String =
        "\"$size-$lastModifiedMillis\""

    fun escapeXml(input: String): String {
        val sb = StringBuilder(input.length + 16)
        for (ch in input) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun buildPropfindMultiStatus(resources: List<DavResourceInfo>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<D:multistatus xmlns:D=\"DAV:\">\n")
        for (res in resources) {
            append("  <D:response>\n")
            append("    <D:href>").append(escapeXml(res.href)).append("</D:href>\n")
            append("    <D:propstat>\n")
            append("      <D:prop>\n")
            append("        <D:displayname>").append(escapeXml(res.displayName)).append("</D:displayname>\n")
            if (res.isCollection) {
                append("        <D:resourcetype><D:collection/></D:resourcetype>\n")
            } else {
                append("        <D:resourcetype/>\n")
                append("        <D:getcontentlength>").append(res.contentLength).append("</D:getcontentlength>\n")
                if (!res.contentType.isNullOrBlank()) {
                    append("        <D:getcontenttype>").append(escapeXml(res.contentType)).append("</D:getcontenttype>\n")
                }
            }
            append("        <D:getlastmodified>").append(formatHttpDate(res.lastModifiedMillis)).append("</D:getlastmodified>\n")
            append("        <D:creationdate>").append(formatIsoDate(res.lastModifiedMillis)).append("</D:creationdate>\n")
            append("        <D:getetag>").append(escapeXml(res.etag)).append("</D:getetag>\n")

            if (res.isCollection && res.quotaAvailableBytes != null && res.quotaUsedBytes != null) {
                append("        <D:quota-available-bytes>").append(res.quotaAvailableBytes).append("</D:quota-available-bytes>\n")
                append("        <D:quota-used-bytes>").append(res.quotaUsedBytes).append("</D:quota-used-bytes>\n")
            }

            append("        <D:supportedlock>\n")
            append("          <D:lockentry>\n")
            append("            <D:lockscope><D:exclusive/></D:lockscope>\n")
            append("            <D:locktype><D:write/></D:locktype>\n")
            append("          </D:lockentry>\n")
            append("        </D:supportedlock>\n")

            if (res.activeLocks.isEmpty()) {
                append("        <D:lockdiscovery/>\n")
            } else {
                append("        <D:lockdiscovery>\n")
                for (active in res.activeLocks) {
                    appendActiveLock(active, indent = "          ")
                }
                append("        </D:lockdiscovery>\n")
            }

            append("      </D:prop>\n")
            append("      <D:status>HTTP/1.1 200 OK</D:status>\n")
            append("    </D:propstat>\n")
            append("  </D:response>\n")
        }
        append("</D:multistatus>\n")
    }

    fun buildPropPatchMultiStatus(href: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<D:multistatus xmlns:D=\"DAV:\">\n")
        append("  <D:response>\n")
        append("    <D:href>").append(escapeXml(href)).append("</D:href>\n")
        append("    <D:propstat>\n")
        append("      <D:prop/>\n")
        append("      <D:status>HTTP/1.1 200 OK</D:status>\n")
        append("    </D:propstat>\n")
        append("  </D:response>\n")
        append("</D:multistatus>\n")
    }

    fun buildLockDiscoveryResponse(lock: WebDavLock): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<D:prop xmlns:D=\"DAV:\">\n")
        append("  <D:lockdiscovery>\n")
        appendActiveLock(lock, indent = "    ")
        append("  </D:lockdiscovery>\n")
        append("</D:prop>\n")
    }

    fun buildFiniteDepthError(): String =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<D:error xmlns:D=\"DAV:\"><D:propfind-finite-depth/></D:error>\n"

    /**
     * Lightly extracts owner text from an incoming `<D:lockinfo>` XML request body without
     * invoking an external XML parser (immune to XXE attacks by construction).
     */
    fun extractLockOwner(lockRequestXml: String): String? {
        val ownerRegex = Regex("<(?:[A-Za-z0-9_-]+:)?owner[^>]*>(.*?)</(?:[A-Za-z0-9_-]+:)?owner>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val raw = ownerRegex.find(lockRequestXml)?.groupValues?.getOrNull(1) ?: return null
        val stripped = raw.replace(Regex("<[^>]+>"), "").trim()
        return stripped.takeIf { it.isNotEmpty() }?.take(128)
    }

    fun extractLockScope(lockRequestXml: String): String {
        val sharedRegex = Regex("<(?:[A-Za-z0-9_-]+:)?shared\\s*/?>", RegexOption.IGNORE_CASE)
        return if (sharedRegex.containsMatchIn(lockRequestXml)) "shared" else "exclusive"
    }

    private fun StringBuilder.appendActiveLock(lock: WebDavLock, indent: String) {
        append(indent).append("<D:activelock>\n")
        append(indent).append("  <D:locktype><D:").append(escapeXml(lock.type)).append("/></D:locktype>\n")
        append(indent).append("  <D:lockscope><D:").append(escapeXml(lock.scope)).append("/></D:lockscope>\n")
        append(indent).append("  <D:depth>").append(escapeXml(lock.depth)).append("</D:depth>\n")
        if (!lock.owner.isNullOrBlank()) {
            append(indent).append("  <D:owner>").append(escapeXml(lock.owner)).append("</D:owner>\n")
        }
        append(indent).append("  <D:timeout>Second-").append(lock.timeoutSeconds).append("</D:timeout>\n")
        append(indent).append("  <D:locktoken><D:href>").append(escapeXml(lock.token)).append("</D:href></D:locktoken>\n")
        append(indent).append("</D:activelock>\n")
    }
}
