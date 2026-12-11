package org.froonn.all_in_one.feature.clipboard.sync

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.bridge.BridgeTransport
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.bridge.WsEnvelope
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.clipboard.data.DataStoreClipboardRepository
import org.froonn.all_in_one.feature.clipboard.data.SystemClipboardAdapter
import org.froonn.all_in_one.feature.clipboard.model.ClipboardDirection
import org.froonn.all_in_one.feature.clipboard.model.ClipboardPushOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClipboardSyncTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeClipboardAdapter : SystemClipboardAdapter {
        var currentText: String? = null
        var lastSensitive: Boolean = false
        var writeCount: Int = 0

        override fun readText(): String? = currentText

        override fun writeText(text: String, sensitive: Boolean) {
            currentText = text
            lastSensitive = sensitive
            writeCount++
        }
    }

    private class FakeBridgeMessenger(initial: BridgeConnectionState) : BridgeMessenger {
        val mutableState = MutableStateFlow(initial)
        override val connectionState: StateFlow<BridgeConnectionState> = mutableState.asStateFlow()
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()

        override suspend fun broadcast(type: String, payload: JsonObject) {
            broadcasts += type to payload
        }

        override suspend fun sendToPeer(peerId: String, type: String, payload: JsonObject) {
            broadcasts += type to payload
        }
    }

    private val fedoraPeer = ConnectedPeer(
        peerId = "fedora-1",
        name = "Fedora GNOME",
        platform = "linux",
        transport = BridgeTransport.LOCAL_WIFI,
        connectedAtMillis = 1_000L,
    )

    @Test
    fun wsHandlerAppliesIncomingPushPreventsEchoLoopAndHandlesPullRequest() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.newFolder(), "clip1.preferences_pb") },
        )
        val repo = DataStoreClipboardRepository(dataStore)
        val clipboard = FakeClipboardAdapter()
        val loopGuard = ClipboardLoopGuard()
        var now = 10_000L
        val clock = object : TimeProvider {
            override fun nowMillis(): Long = now
        }
        val messenger = FakeBridgeMessenger(
            BridgeConnectionState(isRunning = true, isAvailable = true, peers = listOf(fedoraPeer)),
        )

        val wsHandler = ClipboardWsHandler(repo, clipboard, loopGuard, clock)
        val syncManager = ClipboardSyncManager(messenger, repo, clipboard, loopGuard, clock)

        // Incoming push from Fedora with sensitive=true
        val replies = mutableListOf<WsEnvelope>()
        wsHandler.onMessage(
            envelope = WsEnvelope(
                id = "env-1",
                type = ClipboardWsHandler.TYPE_PUSH,
                source = "fedora",
                ts = now,
                payload = buildJsonObject {
                    put("text", "948201")
                    put("sensitive", true)
                },
            ),
            peer = fedoraPeer,
            reply = { replies += it },
        )

        assertEquals("948201", clipboard.currentText)
        assertTrue(clipboard.lastSensitive)
        assertEquals(1, replies.size)
        assertEquals(ClipboardWsHandler.TYPE_ACK, replies.single().type)
        assertEquals("env-1", replies.single().payload["reply_to"]?.jsonPrimitive?.content)
        assertEquals(true, replies.single().payload["applied"]?.jsonPrimitive?.booleanOrNull)

        val stored = repo.state.first().items.single()
        assertEquals(ClipboardDirection.INCOMING, stored.direction)
        assertEquals("Fedora GNOME", stored.peerName)
        assertTrue(stored.isSensitive)

        // Anti-loop: auto-push on resume must NOT bounce the exact same text back to Fedora
        now += 500L
        assertEquals(ClipboardPushOutcome.SkippedUnchanged, syncManager.pushSystemClipboardIfChanged())
        assertTrue(messenger.broadcasts.isEmpty())

        // New text copied on S24 -> auto-push broadcasts to Fedora
        clipboard.currentText = "https://example.org/docs"
        val pushed = syncManager.pushSystemClipboardIfChanged()
        assertEquals(ClipboardPushOutcome.Sent(peerCount = 1, charCount = 24), pushed)
        assertEquals(1, messenger.broadcasts.size)
        assertEquals(ClipboardWsHandler.TYPE_PUSH, messenger.broadcasts.single().first)

        // Pull request from Fedora replies with latest text
        val pullReplies = mutableListOf<WsEnvelope>()
        wsHandler.onMessage(
            envelope = WsEnvelope(
                id = "req-1",
                type = ClipboardWsHandler.TYPE_REQUEST,
                source = "fedora",
                ts = now,
            ),
            peer = fedoraPeer,
            reply = { pullReplies += it },
        )
        assertEquals(1, pullReplies.size)
        assertEquals(ClipboardWsHandler.TYPE_PUSH, pullReplies.single().type)
        assertEquals("https://example.org/docs", pullReplies.single().payload["text"]?.jsonPrimitive?.content)
    }

    @Test
    fun respectsAutoApplyOffSizeLimitOfflineAndHistoryCap() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.newFolder(), "clip2.preferences_pb") },
        )
        val repo = DataStoreClipboardRepository(dataStore)
        val clipboard = FakeClipboardAdapter()
        val loopGuard = ClipboardLoopGuard()
        val clock = object : TimeProvider {
            override fun nowMillis(): Long = 50_000L
        }
        val messenger = FakeBridgeMessenger(BridgeConnectionState(isRunning = false, isAvailable = true))
        val wsHandler = ClipboardWsHandler(repo, clipboard, loopGuard, clock)
        val syncManager = ClipboardSyncManager(messenger, repo, clipboard, loopGuard, clock)

        // Bridge offline & no peers checks
        assertEquals(ClipboardPushOutcome.BridgeOffline, syncManager.pushText("hello"))
        messenger.mutableState.value = BridgeConnectionState(isRunning = true, isAvailable = true, peers = emptyList())
        assertEquals(ClipboardPushOutcome.NoPeersConnected, syncManager.pushText("hello"))
        assertEquals(ClipboardPushOutcome.EmptyClipboard, syncManager.pushText(""))

        // Oversized text rejected
        val huge = "x".repeat(ClipboardWsHandler.MAX_CLIPBOARD_CHARS + 1)
        assertEquals(ClipboardPushOutcome.TextTooLarge, syncManager.pushText(huge))

        // autoApplyIncoming = false skips writing to system clipboard
        repo.setAutoApplyIncoming(false)
        val replies = mutableListOf<WsEnvelope>()
        wsHandler.onMessage(
            envelope = WsEnvelope(
                id = "env-2",
                type = ClipboardWsHandler.TYPE_PUSH,
                source = "fedora",
                ts = 50_000L,
                payload = buildJsonObject { put("text", "silent item") },
            ),
            peer = fedoraPeer,
            reply = { replies += it },
        )
        assertNull(clipboard.currentText)
        assertEquals(0, clipboard.writeCount)
        assertEquals(false, replies.single().payload["applied"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("silent item", repo.state.first().items.single().text)

        // Turning keepHistory off clears stored history
        repo.setKeepHistory(false)
        assertTrue(repo.state.first().items.isEmpty())
        assertFalse(repo.state.first().settings.keepHistory)
    }

    @Test
    fun pushesScreenshotImageFromClipboardAsBase64() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.newFolder(), "clip_img.preferences_pb") },
        )
        val repo = DataStoreClipboardRepository(dataStore)
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val imageClipboard = object : org.froonn.all_in_one.feature.clipboard.data.SystemClipboardAdapter {
            override fun readText(): String? = null
            override fun readContent() = org.froonn.all_in_one.feature.clipboard.model.ClipboardContent.Image(
                bytes = pngBytes,
                mimeType = "image/png",
            )
            override fun writeText(text: String, sensitive: Boolean) = Unit
        }
        val loopGuard = ClipboardLoopGuard()
        val clock = object : TimeProvider {
            override fun nowMillis(): Long = 60_000L
        }
        val messenger = FakeBridgeMessenger(
            BridgeConnectionState(isRunning = true, isAvailable = true, peers = listOf(fedoraPeer)),
        )
        val syncManager = ClipboardSyncManager(messenger, repo, imageClipboard, loopGuard, clock)

        val outcome = syncManager.pushSystemClipboard()
        assertEquals(
            ClipboardPushOutcome.Sent(peerCount = 1, charCount = 0, isImage = true, byteCount = pngBytes.size),
            outcome,
        )
        assertEquals(ClipboardWsHandler.TYPE_PUSH, messenger.broadcasts.single().first)
        val payload = messenger.broadcasts.single().second
        assertEquals("image/png", payload["mime"]?.jsonPrimitive?.content)
        assertEquals(
            java.util.Base64.getEncoder().encodeToString(pngBytes),
            payload["image_base64"]?.jsonPrimitive?.content,
        )
        // Auto-push dedup skips re-sending the exact same screenshot
        assertEquals(ClipboardPushOutcome.SkippedUnchanged, syncManager.pushSystemClipboardIfChanged())
        assertEquals(1, repo.state.first().items.size)
        assertTrue(repo.state.first().items.single().text.contains("PNG"))
    }
}
