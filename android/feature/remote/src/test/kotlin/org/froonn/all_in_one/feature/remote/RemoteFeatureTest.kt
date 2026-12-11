package org.froonn.all_in_one.feature.remote

import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.bridge.BridgeTransport
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.bridge.WsEnvelope
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.remote.model.RemoteAction
import org.froonn.all_in_one.feature.remote.model.RemoteCommandOutcome
import org.froonn.all_in_one.feature.remote.ringer.PhoneFinderRinger
import org.froonn.all_in_one.feature.remote.server.RemoteRouteContributor
import org.froonn.all_in_one.feature.remote.server.RemoteWsHandler
import org.froonn.all_in_one.feature.remote.sync.RemoteCommandDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteFeatureTest {

    private class FakeRinger : PhoneFinderRinger {
        private val _ringing = MutableStateFlow(false)
        override val isRinging: StateFlow<Boolean> = _ringing.asStateFlow()
        var lastDurationSec: Int = 0

        override fun startRinging(durationSec: Int): Boolean {
            lastDurationSec = durationSec
            _ringing.value = true
            return true
        }

        override fun stopRinging() {
            _ringing.value = false
        }
    }

    @Test
    fun routeContributorStartsClampsAndStopsRingEndpoint() = testApplication {
        val ringer = FakeRinger()
        val contributor = RemoteRouteContributor(ringer)

        application {
            routing {
                contributor.registerAuthenticatedRoutes(this)
            }
        }

        val start = client.post("/api/ring?duration=999")
        assertEquals(HttpStatusCode.OK, start.status)
        val startJson = Json.parseToJsonElement(start.bodyAsText()).jsonObject
        assertEquals(true, startJson["ringing"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(PhoneFinderRinger.MAX_DURATION_SEC, startJson["duration_sec"]?.jsonPrimitive?.intOrNull)
        assertTrue(ringer.isRinging.value)

        val stopDelete = client.delete("/api/ring")
        assertEquals(HttpStatusCode.OK, stopDelete.status)
        assertFalse(ringer.isRinging.value)

        client.post("/api/ring?duration=15")
        assertTrue(ringer.isRinging.value)
        assertEquals(15, ringer.lastDurationSec)

        val stopPost = client.post("/api/ring?action=stop")
        assertEquals(HttpStatusCode.OK, stopPost.status)
        assertFalse(ringer.isRinging.value)
    }

    @Test
    fun wsHandlerControlsRingerAndDispatcherSendsWhitelistedCommands() = runTest {
        val ringer = FakeRinger()
        val clock = object : TimeProvider {
            override fun nowMillis(): Long = 10_000L
        }
        val peer = ConnectedPeer("fedora-1", "Fedora GNOME", "linux", BridgeTransport.LOCAL_WIFI, 1_000L)
        val wsHandler = RemoteWsHandler(ringer, clock)

        val replies = mutableListOf<WsEnvelope>()
        wsHandler.onMessage(
            envelope = WsEnvelope(
                id = "ring-1",
                type = RemoteWsHandler.TYPE_RING,
                source = "fedora",
                ts = 10_000L,
                payload = buildJsonObject {
                    put("action", "start")
                    put("duration_sec", 25)
                },
            ),
            peer = peer,
            reply = { replies += it },
        )
        assertTrue(ringer.isRinging.value)
        assertEquals(25, ringer.lastDurationSec)
        assertEquals(RemoteWsHandler.TYPE_RING_ACK, replies.single().type)
        assertEquals(true, replies.single().payload["ringing"]?.jsonPrimitive?.booleanOrNull)

        wsHandler.onMessage(
            envelope = WsEnvelope(
                id = "ring-2",
                type = RemoteWsHandler.TYPE_RING,
                source = "fedora",
                ts = 11_000L,
                payload = buildJsonObject { put("action", "stop") },
            ),
            peer = peer,
            reply = { replies += it },
        )
        assertFalse(ringer.isRinging.value)
        assertEquals(false, replies.last().payload["ringing"]?.jsonPrimitive?.booleanOrNull)

        // Command dispatcher
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val connFlow = MutableStateFlow(BridgeConnectionState(isRunning = false, isAvailable = true))
        val messenger = object : BridgeMessenger {
            override val connectionState: StateFlow<BridgeConnectionState> = connFlow.asStateFlow()
            override suspend fun broadcast(type: String, payload: JsonObject) {
                broadcasts += type to payload
            }
            override suspend fun sendToPeer(peerId: String, type: String, payload: JsonObject) = Unit
        }
        val dispatcher = RemoteCommandDispatcher(messenger)

        assertEquals(RemoteCommandOutcome.BridgeOffline, dispatcher.sendAction(RemoteAction.SLIDE_NEXT))
        connFlow.value = BridgeConnectionState(isRunning = true, isAvailable = true, peers = emptyList())
        assertEquals(RemoteCommandOutcome.NoPeersConnected, dispatcher.sendAction(RemoteAction.SLIDE_NEXT))

        connFlow.value = BridgeConnectionState(isRunning = true, isAvailable = true, peers = listOf(peer))
        val sent = dispatcher.sendAction(RemoteAction.SLIDE_NEXT)
        assertEquals(RemoteCommandOutcome.Sent(RemoteAction.SLIDE_NEXT, 1), sent)
        assertEquals(RemoteWsHandler.TYPE_COMMAND, broadcasts.single().first)
        assertEquals("slide_next", broadcasts.single().second["action"]?.jsonPrimitive?.content)

        val ctrlF5 = dispatcher.sendAction(RemoteAction.SLIDE_START_CTRL_F5)
        assertEquals(RemoteCommandOutcome.Sent(RemoteAction.SLIDE_START_CTRL_F5, 1), ctrlF5)
        assertEquals("slide_start_ctrl_f5", broadcasts.last().second["action"]?.jsonPrimitive?.content)
    }
}
