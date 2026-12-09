package org.froonn.all_in_one.feature.bridge.webdav

import java.io.File
import java.nio.file.Files
import org.froonn.all_in_one.core.common.TimeProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WebDavUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun pathResolverHandlesUnicodeSpacesPlusAndBlocksTraversalAndSymlinks() {
        val root = tempFolder.newFolder("dav-root")
        val outside = tempFolder.newFile("outside-secret.txt").apply { writeText("secret") }

        val rootRes = WebDavPathResolver.resolve(root, "")
        assertTrue(rootRes is PathResolution.Valid)
        assertEquals("", (rootRes as PathResolution.Valid).relativePath)

        // Cyrillic + spaces + literal '+' must not turn '+' into space
        val encoded = "/%D0%9F%D0%B0%D0%BF%D0%BA%D0%B0%201/a+b%20c.txt"
        val unicodeRes = WebDavPathResolver.resolve(root, encoded)
        assertTrue(unicodeRes is PathResolution.Valid)
        assertEquals("Папка 1/a+b c.txt", (unicodeRes as PathResolution.Valid).relativePath)

        // Direct and percent-encoded path traversal must be forbidden
        assertEquals(PathResolution.TraversalForbidden, WebDavPathResolver.resolve(root, "/../outside-secret.txt"))
        assertEquals(PathResolution.TraversalForbidden, WebDavPathResolver.resolve(root, "/%2e%2e/outside-secret.txt"))
        assertEquals(PathResolution.TraversalForbidden, WebDavPathResolver.resolve(root, "/sub/%2e%2e/%2e%2e/etc"))
        assertEquals(PathResolution.TraversalForbidden, WebDavPathResolver.resolve(root, "/a%2Fb"))
        assertEquals(PathResolution.TraversalForbidden, WebDavPathResolver.resolve(root, "/a%00b"))
        assertEquals(PathResolution.BadRequest, WebDavPathResolver.resolve(root, "/bad%ZZ"))

        // Symlink escaping outside root must be rejected
        val symlink = File(root, "escape-link")
        Files.createSymbolicLink(symlink.toPath(), outside.toPath())
        assertEquals(PathResolution.TraversalForbidden, WebDavPathResolver.resolve(root, "/escape-link"))

        // href building encodes UTF-8 segments and adds trailing slash for collections
        assertEquals("/dav/", WebDavPathResolver.buildHref("", isCollection = true))
        assertEquals(
            "/dav/%D0%A4%D0%BE%D1%82%D0%BE%202026/",
            WebDavPathResolver.buildHref("Фото 2026", isCollection = true),
        )
        assertEquals(
            "/dav/a%2Bb/%D1%84%D0%B0%D0%B9%D0%BB%201.txt",
            WebDavPathResolver.buildHref("a+b/файл 1.txt", isCollection = false),
        )

        // Destination header extraction
        assertEquals(
            "/Download/new%20name.txt",
            WebDavPathResolver.extractSubPathFromDestinationHeader("https://192.168.1.42:8443/dav/Download/new%20name.txt"),
        )
        assertEquals(
            "/moved",
            WebDavPathResolver.extractSubPathFromDestinationHeader("/dav/moved"),
        )
        assertNull(WebDavPathResolver.extractSubPathFromDestinationHeader("https://192.168.1.42:8443/api/ping"))
    }

    @Test
    fun rangeParserHandlesAllStandardAndEdgeCases() {
        assertEquals(ByteRangeResult.None, WebDavRangeParser.parse(null, 100))
        assertEquals(ByteRangeResult.Satisfiable(0, 9), WebDavRangeParser.parse("bytes=0-9", 100))
        assertEquals(ByteRangeResult.Satisfiable(50, 99), WebDavRangeParser.parse("bytes=50-", 100))
        assertEquals(ByteRangeResult.Satisfiable(90, 99), WebDavRangeParser.parse("bytes=-10", 100))
        assertEquals(ByteRangeResult.Satisfiable(0, 99), WebDavRangeParser.parse("bytes=-500", 100))
        assertEquals(ByteRangeResult.Satisfiable(95, 99), WebDavRangeParser.parse("bytes=95-500", 100))

        // Out-of-bounds / invalid -> 416
        assertEquals(ByteRangeResult.Unsatisfiable, WebDavRangeParser.parse("bytes=100-110", 100))
        assertEquals(ByteRangeResult.Unsatisfiable, WebDavRangeParser.parse("bytes=50-10", 100))
        assertEquals(ByteRangeResult.Unsatisfiable, WebDavRangeParser.parse("bytes=-0", 100))
        assertEquals(ByteRangeResult.Unsatisfiable, WebDavRangeParser.parse("bytes=0-0", 0))

        // Multi-range falls back to full 200 OK
        assertEquals(ByteRangeResult.None, WebDavRangeParser.parse("bytes=0-5, 10-15", 100))
    }

    @Test
    fun macOsMetadataFilterClassifiesVirtualizesAndCapsEntries() {
        val filter = MacOsMetadataFilter(maxEntries = 2, maxEntrySizeBytes = 16)

        assertEquals(MetadataDisposition.VIRTUAL, filter.classify(".DS_Store", enabled = true))
        assertEquals(MetadataDisposition.VIRTUAL, filter.classify("Photos/._IMG_001.jpg", enabled = true))
        assertEquals(MetadataDisposition.BLOCKED, filter.classify(".Spotlight-V100/Store", enabled = true))
        assertEquals(MetadataDisposition.BLOCKED, filter.classify(".Trashes/501", enabled = true))
        assertEquals(MetadataDisposition.BLOCKED, filter.classify(".fseventsd/no_log", enabled = true))
        assertEquals(MetadataDisposition.REAL, filter.classify("Documents/notes.md", enabled = true))
        assertEquals(MetadataDisposition.REAL, filter.classify(".DS_Store", enabled = false))

        // Size capping & LRU eviction
        assertFalse(filter.put("a/.DS_Store", ByteArray(32) { 7 }, 1_000L))
        assertEquals(16, filter.get("a/.DS_Store")?.bytes?.size)
        filter.put("b/.DS_Store", byteArrayOf(1, 2), 2_000L)
        // Touch a/.DS_Store so b/.DS_Store becomes eldest
        assertNotNull(filter.get("a/.DS_Store"))
        filter.put("c/.DS_Store", byteArrayOf(3, 4), 3_000L)

        assertNotNull(filter.get("a/.DS_Store"))
        assertNull(filter.get("b/.DS_Store"))
        assertArrayEquals(byteArrayOf(3, 4), filter.get("c/.DS_Store")?.bytes)
    }

    @Test
    fun lockManagerSupportsAcquireRefreshExpiryMoveAndUnlock() {
        var now = 1_000_000L
        val clock = object : TimeProvider {
            override fun nowMillis(): Long = now
        }
        val manager = WebDavLockManager(clock)

        val lock = manager.acquire(
            relativePath = "docs/report.pdf",
            owner = "macOS Finder",
            requestedTimeoutHeader = "Second-60",
        )
        assertTrue(lock.token.startsWith("opaquelocktoken:"))
        assertEquals(60L, lock.timeoutSeconds)
        assertEquals(1, manager.getLocksForPath("docs/report.pdf").size)

        // Move updates lock path
        manager.moveLocks("docs/report.pdf", "docs/final.pdf")
        assertTrue(manager.getLocksForPath("docs/report.pdf").isEmpty())
        assertEquals(1, manager.getLocksForPath("docs/final.pdf").size)

        // Refresh extends TTL
        now += 40_000L
        val refreshed = manager.refresh("(<${lock.token}>)", "Second-120")
        assertNotNull(refreshed)
        assertEquals(120L, refreshed?.timeoutSeconds)

        // Advance past expiry -> pruned automatically
        now += 121_000L
        assertTrue(manager.getLocksForPath("docs/final.pdf").isEmpty())
        assertFalse(manager.unlock("<${lock.token}>"))

        // Explicit unlock before expiry
        val lock2 = manager.acquire(relativePath = "a.txt", requestedTimeoutHeader = "Second-300")
        assertTrue(manager.unlock("<${lock2.token}>"))
        assertTrue(manager.getLocksForPath("a.txt").isEmpty())
    }

    @Test
    fun xmlHelperEscapesSpecialCharsAndExtractsLockFields() {
        assertEquals("A &amp; B &lt;1&gt; &quot;q&quot; &apos;s&apos;", WebDavXml.escapeXml("A & B <1> \"q\" 's'"))

        val lockXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:lockinfo xmlns:D="DAV:">
              <D:lockscope><D:shared/></D:lockscope>
              <D:locktype><D:write/></D:locktype>
              <D:owner><D:href>mailto:user@example.com</D:href></D:owner>
            </D:lockinfo>
        """.trimIndent()
        assertEquals("shared", WebDavXml.extractLockScope(lockXml))
        assertEquals("mailto:user@example.com", WebDavXml.extractLockOwner(lockXml))
    }
}
