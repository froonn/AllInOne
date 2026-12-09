package org.froonn.all_in_one.feature.bridge.webdav

import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.options
import io.ktor.client.request.put
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import java.io.File
import java.net.ServerSocket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.bridge.crypto.SecretProtector
import org.froonn.all_in_one.feature.bridge.crypto.TlsIdentityManager
import org.froonn.all_in_one.feature.bridge.data.BridgeSettings
import org.froonn.all_in_one.feature.bridge.network.InterfaceKind
import org.froonn.all_in_one.feature.bridge.network.NetworkEndpoint
import org.froonn.all_in_one.feature.bridge.network.NetworkInterfaceScanner
import org.froonn.all_in_one.feature.bridge.network.ScannedNetworkState
import org.froonn.all_in_one.feature.bridge.server.BridgeServer
import org.froonn.all_in_one.feature.bridge.server.BatteryTelemetry
import org.froonn.all_in_one.feature.bridge.server.DeviceTelemetryProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WebDavEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fakeProtector = object : SecretProtector {
        override fun encrypt(plainText: String): String = plainText
        override fun decrypt(cipherText: String): String = cipherText
    }

    private val fakeScanner = object : NetworkInterfaceScanner {
        override fun scan(manualWireGuardIp: String?) = ScannedNetworkState(
            wireGuardIp = "10.8.0.2",
            localEndpoints = listOf(NetworkEndpoint("wlan0", "192.168.1.42", InterfaceKind.WIFI)),
        )
    }

    private val fakeTelemetry = object : DeviceTelemetryProvider {
        override fun readBattery() = BatteryTelemetry(percent = 90, isCharging = false)
    }

    private val fixedTime = object : TimeProvider {
        override fun nowMillis(): Long = 1_733_500_000_000L
    }

    private fun createConfiguredServer(
        davRoot: File,
        webDavEnabled: Boolean = true,
        filterMacOsMetadata: Boolean = true,
    ): Pair<BridgeServer, String> {
        val identityManager = TlsIdentityManager(tempFolder.newFolder("id-${System.nanoTime()}"), fakeProtector)
        val token = identityManager.getOrCreateIdentity().bearerToken
        val server = BridgeServer(
            identityManager = identityManager,
            networkScanner = fakeScanner,
            telemetryProvider = fakeTelemetry,
            timeProvider = fixedTime,
        )
        server.updateSettings(
            BridgeSettings(
                deviceName = "Galaxy S24",
                webDavEnabled = webDavEnabled,
                webDavRootPath = davRoot.absolutePath,
                filterMacOsMetadata = filterMacOsMetadata,
            ),
        )
        return server to token
    }

    @Test
    fun rejectsUnauthenticatedRequestsAndDisabledWebDav() = testApplication {
        val davRoot = tempFolder.newFolder("dav-auth")
        val (server, token) = createConfiguredServer(davRoot, webDavEnabled = true)
        application { server.configureApplication(this) }

        // Unauthenticated PUT must fail with 401 and NOT write to disk
        val unauthPut = client.put("/dav/evil.txt") {
            setBody("should not exist")
        }
        assertEquals(HttpStatusCode.Unauthorized, unauthPut.status)
        assertFalse(File(davRoot, "evil.txt").exists())

        // Disabled WebDAV returns 503 even with valid Bearer token
        server.updateSettings(
            BridgeSettings(
                webDavEnabled = false,
                webDavRootPath = davRoot.absolutePath,
            ),
        )
        val disabledResp = client.options("/dav/") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.ServiceUnavailable, disabledResp.status)
    }

    @Test
    fun supportsOptionsMkcolStreamingPutGetHeadRangeAndDelete() = testApplication {
        val davRoot = tempFolder.newFolder("dav-crud")
        val (server, token) = createConfiguredServer(davRoot)
        application { server.configureApplication(this) }

        val options = client.options("/dav/") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, options.status)
        assertEquals("1, 2", options.headers["DAV"])
        assertEquals("bytes", options.headers[HttpHeaders.AcceptRanges])
        assertTrue(options.headers[HttpHeaders.Allow].orEmpty().contains("PROPFIND"))
        assertTrue(options.headers[HttpHeaders.Allow].orEmpty().contains("LOCK"))

        // MKCOL
        val mkcol = client.request("/dav/Projects") {
            method = HttpMethod("MKCOL")
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.Created, mkcol.status)
        assertTrue(File(davRoot, "Projects").isDirectory)

        // Duplicate MKCOL -> 405
        val dupMkcol = client.request("/dav/Projects") {
            method = HttpMethod("MKCOL")
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.MethodNotAllowed, dupMkcol.status)

        // Streaming PUT > 200 KB (multi-chunk)
        val largePayload = ByteArray(256 * 1024) { idx -> (idx % 251).toByte() }
        val putCreated = client.put("/dav/Projects/video.bin") {
            header(HttpHeaders.Authorization, "Bearer $token")
            setBody(largePayload)
        }
        assertEquals(HttpStatusCode.Created, putCreated.status)
        assertNotNull(putCreated.headers[HttpHeaders.ETag])

        // Overwrite existing -> 204
        val putUpdated = client.put("/dav/Projects/video.bin") {
            header(HttpHeaders.Authorization, "Bearer $token")
            setBody(largePayload)
        }
        assertEquals(HttpStatusCode.NoContent, putUpdated.status)

        // HEAD returns length & Accept-Ranges
        val head = client.head("/dav/Projects/video.bin") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, head.status)
        assertEquals(largePayload.size.toString(), head.headers[HttpHeaders.ContentLength])
        assertEquals("bytes", head.headers[HttpHeaders.AcceptRanges])

        // Full GET matches payload byte-for-byte
        val fullGet = client.get("/dav/Projects/video.bin") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, fullGet.status)
        assertArrayEquals(largePayload, fullGet.bodyAsBytes())

        // Range GET -> 206 Partial Content
        val rangeGet = client.get("/dav/Projects/video.bin") {
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.Range, "bytes=100-199")
        }
        assertEquals(HttpStatusCode.PartialContent, rangeGet.status)
        assertEquals("bytes 100-199/${largePayload.size}", rangeGet.headers[HttpHeaders.ContentRange])
        assertArrayEquals(largePayload.copyOfRange(100, 200), rangeGet.bodyAsBytes())

        // Suffix Range GET -> last 16 bytes
        val suffixGet = client.get("/dav/Projects/video.bin") {
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.Range, "bytes=-16")
        }
        assertEquals(HttpStatusCode.PartialContent, suffixGet.status)
        assertArrayEquals(
            largePayload.copyOfRange(largePayload.size - 16, largePayload.size),
            suffixGet.bodyAsBytes(),
        )

        // Unsatisfiable Range -> 416
        val badRange = client.get("/dav/Projects/video.bin") {
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.Range, "bytes=9999999-")
        }
        assertEquals(HttpStatusCode.RequestedRangeNotSatisfiable, badRange.status)
        assertEquals("bytes */${largePayload.size}", badRange.headers[HttpHeaders.ContentRange])

        // DELETE directory recursively -> 204
        val del = client.request("/dav/Projects") {
            method = HttpMethod.Delete
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.NoContent, del.status)
        assertFalse(File(davRoot, "Projects").exists())

        // DELETE root itself -> 403
        val delRoot = client.request("/dav/") {
            method = HttpMethod.Delete
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.Forbidden, delRoot.status)
    }

    @Test
    fun propfindHandlesDepthUnicodeEscapingAndRejectsInfinity() = testApplication {
        val davRoot = tempFolder.newFolder("dav-propfind")
        val subDir = File(davRoot, "Фото & Видео").apply { mkdir() }
        File(subDir, "Отчёт 1.txt").writeText("Привет, S24!")

        val (server, token) = createConfiguredServer(davRoot)
        application { server.configureApplication(this) }

        // Depth: infinity -> 403 Forbidden
        val inf = client.request("/dav/") {
            method = HttpMethod("PROPFIND")
            header(HttpHeaders.Authorization, "Bearer $token")
            header("Depth", "infinity")
        }
        assertEquals(HttpStatusCode.Forbidden, inf.status)
        assertTrue(inf.bodyAsText().contains("propfind-finite-depth"))

        // Depth: 0 on root lists only root collection
        val depth0 = client.request("/dav/") {
            method = HttpMethod("PROPFIND")
            header(HttpHeaders.Authorization, "Bearer $token")
            header("Depth", "0")
        }
        assertEquals(207, depth0.status.value)
        val xml0 = depth0.bodyAsText()
        assertTrue(xml0.contains("<D:href>/dav/</D:href>"))
        assertFalse(xml0.contains("Фото"))

        // Depth: 1 on root includes escaped displayname and UTF-8 URL-encoded href with trailing /
        val depth1 = client.request("/dav/") {
            method = HttpMethod("PROPFIND")
            header(HttpHeaders.Authorization, "Bearer $token")
            header("Depth", "1")
        }
        assertEquals(207, depth1.status.value)
        val xml1 = depth1.bodyAsText()
        assertTrue(xml1.contains("<D:displayname>Фото &amp; Видео</D:displayname>"))
        val expectedDirHref = WebDavPathResolver.buildHref("Фото & Видео", isCollection = true)
        assertTrue(xml1.contains("<D:href>$expectedDirHref</D:href>"))
        assertTrue(xml1.contains("<D:quota-available-bytes>"))

        // Depth: 1 on Cyrillic directory lists Cyrillic file
        val subListing = client.request(expectedDirHref) {
            method = HttpMethod("PROPFIND")
            header(HttpHeaders.Authorization, "Bearer $token")
            header("Depth", "1")
        }
        assertEquals(207, subListing.status.value)
        val subXml = subListing.bodyAsText()
        assertTrue(subXml.contains("<D:displayname>Отчёт 1.txt</D:displayname>"))
        val expectedFileHref = WebDavPathResolver.buildHref("Фото & Видео/Отчёт 1.txt", isCollection = false)
        assertTrue(subXml.contains("<D:href>$expectedFileHref</D:href>"))

        // PROPPATCH returns 207 OK
        val patch = client.request(expectedFileHref) {
            method = HttpMethod("PROPPATCH")
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(207, patch.status.value)
        assertTrue(patch.bodyAsText().contains("HTTP/1.1 200 OK"))
    }

    @Test
    fun supportsMoveCopyOverwriteAndBlocksTraversal() = testApplication {
        val davRoot = tempFolder.newFolder("dav-movecopy")
        File(davRoot, "a.txt").writeText("alpha")
        File(davRoot, "existing.txt").writeText("old")

        val (server, token) = createConfiguredServer(davRoot)
        application { server.configureApplication(this) }

        // COPY with Overwrite: F to existing file -> 412
        val copyNoOverwrite = client.request("/dav/a.txt") {
            method = HttpMethod("COPY")
            header(HttpHeaders.Authorization, "Bearer $token")
            header("Destination", "https://192.168.1.42:8443/dav/existing.txt")
            header("Overwrite", "F")
        }
        assertEquals(HttpStatusCode.PreconditionFailed, copyNoOverwrite.status)
        assertEquals("old", File(davRoot, "existing.txt").readText())

        // COPY to new file -> 201
        val copyNew = client.request("/dav/a.txt") {
            method = HttpMethod("COPY")
            header(HttpHeaders.Authorization, "Bearer $token")
            header("Destination", "/dav/b.txt")
        }
        assertEquals(HttpStatusCode.Created, copyNew.status)
        assertEquals("alpha", File(davRoot, "b.txt").readText())

        // MOVE with Overwrite: T over existing -> 204
        val moveOverwrite = client.request("/dav/b.txt") {
            method = HttpMethod("MOVE")
            header(HttpHeaders.Authorization, "Bearer $token")
            header("Destination", "https://192.168.1.42:8443/dav/existing.txt")
            header("Overwrite", "T")
        }
        assertEquals(HttpStatusCode.NoContent, moveOverwrite.status)
        assertFalse(File(davRoot, "b.txt").exists())
        assertEquals("alpha", File(davRoot, "existing.txt").readText())

        // Path traversal on GET and MOVE Destination -> 403
        val traversalGet = client.get("/dav/%2e%2e/outside.txt") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.Forbidden, traversalGet.status)

        val traversalMove = client.request("/dav/a.txt") {
            method = HttpMethod("MOVE")
            header(HttpHeaders.Authorization, "Bearer $token")
            header("Destination", "/dav/%2e%2e/escaped.txt")
        }
        assertEquals(HttpStatusCode.Forbidden, traversalMove.status)
    }

    @Test
    fun supportsLockRefreshUnlockAndVirtualizesMacOsMetadata() = testApplication {
        val davRoot = tempFolder.newFolder("dav-macos")
        val (server, token) = createConfiguredServer(davRoot, filterMacOsMetadata = true)
        application { server.configureApplication(this) }

        // LOCK on non-existent file creates it and returns Lock-Token
        val lockResp = client.request("/dav/notes.md") {
            method = HttpMethod("LOCK")
            header(HttpHeaders.Authorization, "Bearer $token")
            header("Timeout", "Second-600")
            setBody(
                """<D:lockinfo xmlns:D="DAV:"><D:lockscope><D:exclusive/></D:lockscope><D:locktype><D:write/></D:locktype><D:owner>Finder</D:owner></D:lockinfo>""",
            )
        }
        assertEquals(HttpStatusCode.Created, lockResp.status)
        val lockTokenHeader = lockResp.headers["Lock-Token"]
        assertNotNull(lockTokenHeader)
        assertTrue(lockTokenHeader!!.contains("opaquelocktoken:"))
        assertTrue(File(davRoot, "notes.md").exists())

        // Refresh lock via If header
        val refreshResp = client.request("/dav/notes.md") {
            method = HttpMethod("LOCK")
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.If, "($lockTokenHeader)")
            header("Timeout", "Second-900")
        }
        assertEquals(HttpStatusCode.OK, refreshResp.status)
        assertTrue(refreshResp.bodyAsText().contains("Second-900"))

        // UNLOCK -> 204
        val unlockResp = client.request("/dav/notes.md") {
            method = HttpMethod("UNLOCK")
            header(HttpHeaders.Authorization, "Bearer $token")
            header("Lock-Token", lockTokenHeader)
        }
        assertEquals(HttpStatusCode.NoContent, unlockResp.status)

        // macOS metadata virtualization: .DS_Store and ._* live only in RAM
        val dsBytes = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x42, 0x75, 0x64, 0x31)
        val dsPut = client.put("/dav/.DS_Store") {
            header(HttpHeaders.Authorization, "Bearer $token")
            setBody(dsBytes)
        }
        assertEquals(HttpStatusCode.Created, dsPut.status)
        assertFalse(File(davRoot, ".DS_Store").exists())

        val dsGet = client.get("/dav/.DS_Store") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, dsGet.status)
        assertArrayEquals(dsBytes, dsGet.bodyAsBytes())

        val appleDoublePut = client.put("/dav/._notes.md") {
            header(HttpHeaders.Authorization, "Bearer $token")
            setBody("appledouble-xattr")
        }
        assertEquals(HttpStatusCode.Created, appleDoublePut.status)
        assertFalse(File(davRoot, "._notes.md").exists())

        val appleDoublePropfind = client.request("/dav/._notes.md") {
            method = HttpMethod("PROPFIND")
            header(HttpHeaders.Authorization, "Bearer $token")
            header("Depth", "0")
        }
        assertEquals(207, appleDoublePropfind.status.value)

        // Blocked macOS directories return 403
        for (blocked in listOf("/dav/.Spotlight-V100", "/dav/.Trashes/501", "/dav/.fseventsd/no_log")) {
            val resp = client.request(blocked) {
                method = HttpMethod("PROPFIND")
                header(HttpHeaders.Authorization, "Bearer $token")
                header("Depth", "0")
            }
            assertEquals("Expected 403 for $blocked", HttpStatusCode.Forbidden, resp.status)
        }
    }

    @Test
    fun servesWebDavMethodsOverLiveNettyTls13Socket() {
        val davRoot = tempFolder.newFolder("dav-live-tls")
        val freePort = ServerSocket(0).use { it.localPort }
        val (server, token) = createConfiguredServer(davRoot)

        try {
            server.start(
                settings = BridgeSettings(
                    port = freePort,
                    deviceName = "Galaxy S24",
                    webDavEnabled = true,
                    webDavRootPath = davRoot.absolutePath,
                ),
                host = "127.0.0.1",
            )

            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val sslContext = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(trustAll), SecureRandom())
            }
            val okHttp = OkHttpClient.Builder()
                .sslSocketFactory(sslContext.socketFactory, trustAll)
                .hostnameVerifier { _, _ -> true }
                .build()

            val base = "https://127.0.0.1:$freePort/dav"

            // PUT over real TLS 1.3
            okHttp.newCall(
                Request.Builder()
                    .url("$base/hello.txt")
                    .header("Authorization", "Bearer $token")
                    .put("Hello Netty WebDAV".toRequestBody("text/plain".toMediaType()))
                    .build(),
            ).execute().use { resp ->
                assertEquals(201, resp.code)
            }

            // PROPFIND over real TLS 1.3
            okHttp.newCall(
                Request.Builder()
                    .url("$base/")
                    .header("Authorization", "Bearer $token")
                    .header("Depth", "1")
                    .method("PROPFIND", ByteArray(0).toRequestBody(null))
                    .build(),
            ).execute().use { resp ->
                assertEquals(207, resp.code)
                val xml = resp.body?.string().orEmpty()
                assertTrue(xml.contains("<D:href>/dav/hello.txt</D:href>"))
            }

            // GET with Range over real TLS 1.3
            okHttp.newCall(
                Request.Builder()
                    .url("$base/hello.txt")
                    .header("Authorization", "Bearer $token")
                    .header("Range", "bytes=6-10")
                    .get()
                    .build(),
            ).execute().use { resp ->
                assertEquals(206, resp.code)
                assertEquals("Netty", resp.body?.string())
            }
        } finally {
            server.stop()
        }
    }
}
