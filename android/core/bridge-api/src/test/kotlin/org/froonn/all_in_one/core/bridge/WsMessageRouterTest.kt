package org.froonn.all_in_one.core.bridge

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class WsMessageRouterTest {

    private val peer = ConnectedPeer(
        peerId = "fedora-1",
        name = "Fedora Laptop",
        platform = "linux",
        transport = BridgeTransport.LOCAL_WIFI,
        connectedAtMillis = 1_000L,
    )

    @Test
    fun routesMessagesOnlyToMatchingPrefixHandlers() = runTest {
        val clipboardReceived = mutableListOf<String>()
        val remoteReceived = mutableListOf<String>()

        val router = WsMessageRouter(
            listOf(
                object : BridgeWsHandler {
                    override val handledPrefixes = setOf("clipboard.")
                    override suspend fun onMessage(
                        envelope: WsEnvelope,
                        peer: ConnectedPeer,
                        reply: suspend (WsEnvelope) -> Unit,
                    ) {
                        clipboardReceived += envelope.type
                    }
                },
                object : BridgeWsHandler {
                    override val handledPrefixes = setOf("remote.")
                    override suspend fun onMessage(
                        envelope: WsEnvelope,
                        peer: ConnectedPeer,
                        reply: suspend (WsEnvelope) -> Unit,
                    ) {
                        remoteReceived += envelope.type
                    }
                },
            ),
        )

        val envelope = WsEnvelope(
            id = "msg-1",
            type = "clipboard.push",
            source = "fedora",
            ts = 1_733_500_000_000L,
            payload = buildJsonObject { put("text", "123456") },
        )

        val handledCount = router.dispatch(envelope, peer) {}

        assertEquals(1, handledCount)
        assertEquals(listOf("clipboard.push"), clipboardReceived)
        assertEquals(emptyList<String>(), remoteReceived)
    }

    @Test
    fun serializesAndDeserializesEnvelopeLosslessly() {
        val original = WsEnvelope(
            id = "evt-42",
            type = "dnd.sync",
            source = "s24",
            ts = 1_733_500_123_456L,
            payload = buildJsonObject { put("enabled", true) },
        )
        val encoded = Json.encodeToString(original)
        val decoded = Json.decodeFromString<WsEnvelope>(encoded)

        assertEquals(original, decoded)
    }
}
