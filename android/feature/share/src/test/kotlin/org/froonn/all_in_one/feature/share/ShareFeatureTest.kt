package org.froonn.all_in_one.feature.share

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeController
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.bridge.BridgeTransport
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.bridge.WsEnvelope
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.share.data.ShareFilePreparer
import org.froonn.all_in_one.feature.share.data.ShareSessionStore
import org.froonn.all_in_one.feature.share.data.ShareSettingsRepository
import org.froonn.all_in_one.feature.share.data.ShareUploadDirProvider
import org.froonn.all_in_one.feature.share.model.LinkOpenAction
import org.froonn.all_in_one.feature.share.model.ShareDeliveryStatus
import org.froonn.all_in_one.feature.share.model.ShareFilenameSanitizer
import org.froonn.all_in_one.feature.share.model.ShareItemKind
import org.froonn.all_in_one.feature.share.model.ShareSendOutcome
import org.froonn.all_in_one.feature.share.model.ShareSettings
import org.froonn.all_in_one.feature.share.model.ShareTextParser
import org.froonn.all_in_one.feature.share.model.StagedShareFile
import org.froonn.all_in_one.feature.share.server.ShareRouteContributor
import org.froonn.all_in_one.feature.share.server.ShareWsHandler
import org.froonn.all_in_one.feature.share.sync.ShareTransferManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShareFeatureTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesUrlsAndSanitizesFilenamesAndHeicDetection() {
        val pureUrl = ShareTextParser.parse("https://docs.fedoraproject.org/en-US/docs/")
        assertEquals("https://docs.fedoraproject.org/en-US/docs/", pureUrl.url)
        assertNull(pureUrl.title)

        val titledUrl = ShareTextParser.parse("Check this out: https://example.com/page.")
        assertEquals("https://example.com/page", titledUrl.url)
        assertEquals("Check this out", titledUrl.title)

        val plain = ShareTextParser.parse("Meeting at 15:00")
        assertNull(plain.url)
        assertEquals("Meeting at 15:00", plain.rawText)

        assertTrue(ShareFilenameSanitizer.isHeic("IMG_001.HEIC", "application/octet-stream"))
        assertTrue(ShareFilenameSanitizer.isHeic("photo", "image/heif"))
        assertFalse(ShareFilenameSanitizer.isHeic("photo.jpg", "image/jpeg"))
        assertEquals("IMG_001.jpg", ShareFilenameSanitizer.replaceExtensionWithJpg("IMG_001.HEIC"))

        assertEquals("passwd", ShareFilenameSanitizer.sanitize("../../etc/passwd"))
        assertEquals("safe_name.txt", ShareFilenameSanitizer.sanitize("..safe..name.txt").replace("..", "_"))
        assertEquals("file.bin", ShareFilenameSanitizer.sanitize(".../"))
    }

    @Test
    fun routeContributorServesAuthenticatedDownloadsAndGuestWebDropSecurely() = testApplication {
        var now = 1_733_500_000_000L
        val clock = object : TimeProvider {
            override fun nowMillis(): Long = now
        }
        val sessionStore = ShareSessionStore(clock)
        val incomingDir = tempFolder.newFolder("incoming")
        val contributor = ShareRouteContributor(
            sessionStore = sessionStore,
            uploadDirProvider = object : ShareUploadDirProvider {
                override fun resolveIncomingDir(): File = incomingDir
            },
            timeProvider = clock,
        )

        val file1 = tempFolder.newFile("photo.jpg").apply { writeBytes("jpeg-binary-data".toByteArray()) }
        val file2 = tempFolder.newFile("private.pdf").apply { writeBytes("private-only".toByteArray()) }
        val staged1 = StagedShareFile("file-1", "photo.jpg", "image/jpeg", file1.length(), file1, now, convertedFromHeic = true)
        val staged2 = StagedShareFile("file-2", "private.pdf", "application/pdf", file2.length(), file2, now)
        sessionStore.registerStagedFile(staged1)
        sessionStore.registerStagedFile(staged2)

        val guestSession = sessionStore.startGuestSession(
            files = listOf(staged1),
            allowUpload = true,
            ttlMinutes = 10,
        )

        application {
            routing {
                contributor.registerPublicRoutes(this)
                contributor.registerAuthenticatedRoutes(this)
            }
        }

        // Authenticated companion download route
        val authDownload = client.get("/api/share/files/file-2")
        assertEquals(HttpStatusCode.OK, authDownload.status)
        assertArrayEquals("private-only".toByteArray(), authDownload.bodyAsBytes())
        assertTrue(authDownload.headers[HttpHeaders.ContentDisposition].orEmpty().contains("private.pdf"))

        // Guest HTML page renders with valid token
        val page = client.get("/share/${guestSession.token}")
        assertEquals(HttpStatusCode.OK, page.status)
        val html = page.bodyAsText()
        assertTrue(html.contains("photo.jpg"))
        assertTrue(html.contains("Upload to phone"))

        // Wrong token -> 404
        assertEquals(HttpStatusCode.NotFound, client.get("/share/wrongtoken").status)

        // Guest download of session file -> 200 and increments counter
        val guestDl = client.get("/share/${guestSession.token}/files/file-1")
        assertEquals(HttpStatusCode.OK, guestDl.status)
        assertArrayEquals("jpeg-binary-data".toByteArray(), guestDl.bodyAsBytes())
        assertEquals(1, sessionStore.guestSession.value?.downloadCount)

        // Guest cannot download staged file belonging to another transfer
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/share/${guestSession.token}/files/file-2").status,
        )

        // Guest upload sanitizes traversal filename and streams to incomingDir
        val uploadPayload = ByteArray(96 * 1024) { (it % 127).toByte() }
        val uploadResp = client.post("/share/${guestSession.token}/upload") {
            header(ShareRouteContributor.HEADER_FILE_NAME, "..%2F..%2Freport%20final.bin")
            setBody(uploadPayload)
        }
        assertEquals(HttpStatusCode.Created, uploadResp.status)
        val saved = File(incomingDir, "report final.bin")
        assertTrue(saved.exists())
        assertArrayEquals(uploadPayload, saved.readBytes())
        assertEquals(1, sessionStore.guestSession.value?.uploadCount)
        assertEquals(ShareItemKind.GUEST_UPLOAD, sessionStore.history.value.first().kind)

        // Expire session -> 404
        now += 11 * 60_000L
        assertEquals(HttpStatusCode.NotFound, client.get("/share/${guestSession.token}").status)
        assertNull(sessionStore.guestSession.value)
    }

    @Test
    fun transferManagerSendsUrlAndWsHandlerMarksDeliveredOnAck() = runTest {
        val peer = ConnectedPeer("fedora-1", "Fedora GNOME", "linux", BridgeTransport.LOCAL_WIFI, 1_000L)
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val messenger = object : BridgeMessenger {
            override val connectionState: StateFlow<BridgeConnectionState> =
                MutableStateFlow(BridgeConnectionState(isRunning = true, isAvailable = true, peers = listOf(peer)))
                    .asStateFlow()

            override suspend fun broadcast(type: String, payload: JsonObject) {
                broadcasts += type to payload
            }

            override suspend fun sendToPeer(peerId: String, type: String, payload: JsonObject) = Unit
        }
        val controller = object : BridgeController {
            override val connectionState: StateFlow<BridgeConnectionState> = messenger.connectionState
            override fun start() = Unit
            override fun stop() = Unit
        }
        val clock = object : TimeProvider {
            override fun nowMillis(): Long = 500_000L
        }
        val store = ShareSessionStore(clock)
        val settingsRepo = object : ShareSettingsRepository {
            private val flow = MutableStateFlow(ShareSettings(linkAction = LinkOpenAction.OPEN_IN_BROWSER))
            override val settings: Flow<ShareSettings> = flow.asStateFlow()
            override suspend fun setConvertHeicToJpg(enabled: Boolean) = Unit
            override suspend fun setLinkAction(action: LinkOpenAction) = Unit
            override suspend fun setGuestTtlMinutes(minutes: Int) = Unit
            override suspend fun setGuestAllowUpload(enabled: Boolean) = Unit
        }
        val dummyPreparer = object : ShareFilePreparer {
            override suspend fun prepareUri(uri: android.net.Uri, convertHeicToJpg: Boolean): StagedShareFile? = null
        }

        val manager = ShareTransferManager(messenger, controller, store, dummyPreparer, settingsRepo, clock)
        val wsHandler = ShareWsHandler(store)

        val outcome = manager.sendTextOrUrlToPc("https://kotlinlang.org")
        assertEquals(ShareSendOutcome.SentToPc(itemCount = 1, peerCount = 1), outcome)
        assertEquals(1, broadcasts.size)
        assertEquals(ShareWsHandler.TYPE_URL, broadcasts.single().first)
        assertEquals("open", broadcasts.single().second["action"]?.jsonPrimitive?.content)

        val itemId = broadcasts.single().second["item_id"]?.jsonPrimitive?.content
        assertNotNull(itemId)
        assertEquals(ShareDeliveryStatus.SENT, store.history.value.single().status)

        // Companion replies with share.ack -> history marked DELIVERED
        wsHandler.onMessage(
            envelope = WsEnvelope(
                id = "ack-1",
                type = ShareWsHandler.TYPE_ACK,
                source = "fedora",
                ts = 501_000L,
                payload = buildJsonObject { put("item_id", itemId!!) },
            ),
            peer = peer,
            reply = {},
        )
        assertEquals(ShareDeliveryStatus.DELIVERED, store.history.value.single().status)
    }
}
