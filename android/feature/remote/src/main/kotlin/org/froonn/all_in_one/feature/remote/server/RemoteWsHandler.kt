package org.froonn.all_in_one.feature.remote.server

import java.util.UUID
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BRIDGE_PROTOCOL_VERSION
import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.bridge.WsEnvelope
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.remote.ringer.PhoneFinderRinger

/**
 * Handles `remote.ring` commands arriving over `WSS /ws` so a desktop companion can trigger or
 * stop "Find My Phone" over the persistent WebSocket connection.
 */
class RemoteWsHandler(
    private val ringer: PhoneFinderRinger,
    private val timeProvider: TimeProvider,
) : BridgeWsHandler {

    override val handledPrefixes: Set<String> = setOf("remote.")

    override suspend fun onMessage(
        envelope: WsEnvelope,
        peer: ConnectedPeer,
        reply: suspend (WsEnvelope) -> Unit,
    ) {
        if (envelope.type != TYPE_RING) return

        val action = envelope.payload["action"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: "start"
        val duration = envelope.payload["duration_sec"]?.jsonPrimitive?.intOrNull
            ?: PhoneFinderRinger.DEFAULT_DURATION_SEC

        if (action == "stop") {
            ringer.stopRinging()
        } else {
            ringer.startRinging(duration)
        }

        reply(
            WsEnvelope(
                v = BRIDGE_PROTOCOL_VERSION,
                id = UUID.randomUUID().toString(),
                type = TYPE_RING_ACK,
                source = "s24",
                ts = timeProvider.nowMillis(),
                payload = buildJsonObject {
                    put("reply_to", envelope.id)
                    put("ringing", ringer.isRinging.value)
                },
            ),
        )
    }

    companion object {
        const val TYPE_COMMAND = "remote.command"
        const val TYPE_RING = "remote.ring"
        const val TYPE_RING_ACK = "remote.ring_ack"
    }
}
