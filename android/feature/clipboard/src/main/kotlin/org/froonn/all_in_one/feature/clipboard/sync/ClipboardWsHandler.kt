package org.froonn.all_in_one.feature.clipboard.sync

import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BRIDGE_PROTOCOL_VERSION
import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.bridge.WsEnvelope
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.clipboard.data.ClipboardRepository
import org.froonn.all_in_one.feature.clipboard.data.SystemClipboardAdapter
import org.froonn.all_in_one.feature.clipboard.model.ClipboardDirection

/**
 * Processes incoming `clipboard.*` WebSocket envelopes from paired desktop companions:
 * - `clipboard.push` -> validates payload, updates loop guard, optionally writes to S24 system clipboard,
 *   persists to local history, and replies with `clipboard.ack`.
 * - `clipboard.request` -> replies with the latest shared clipboard item if available.
 */
class ClipboardWsHandler(
    private val repository: ClipboardRepository,
    private val systemClipboard: SystemClipboardAdapter,
    private val loopGuard: ClipboardLoopGuard,
    private val timeProvider: TimeProvider,
) : BridgeWsHandler {

    override val handledPrefixes: Set<String> = setOf("clipboard.")

    override suspend fun onMessage(
        envelope: WsEnvelope,
        peer: ConnectedPeer,
        reply: suspend (WsEnvelope) -> Unit,
    ) {
        when (envelope.type) {
            TYPE_PUSH -> handleIncomingPush(envelope, peer, reply)
            TYPE_REQUEST -> handlePullRequest(envelope, reply)
        }
    }

    private suspend fun handleIncomingPush(
        envelope: WsEnvelope,
        peer: ConnectedPeer,
        reply: suspend (WsEnvelope) -> Unit,
    ) {
        val text = envelope.payload["text"]?.jsonPrimitive?.contentOrNull
        if (text.isNullOrEmpty() || text.length > MAX_CLIPBOARD_CHARS) {
            reply(
                buildEnvelope(
                    type = TYPE_ACK,
                    payload = buildJsonObject {
                        put("reply_to", envelope.id)
                        put("applied", false)
                    },
                ),
            )
            return
        }

        val sensitive = envelope.payload["sensitive"]?.jsonPrimitive?.booleanOrNull ?: false
        val now = timeProvider.nowMillis()
        val settings = repository.state.first().settings

        loopGuard.markIncomingApplied(text, now)
        if (settings.autoApplyIncoming) {
            systemClipboard.writeText(text, sensitive = sensitive)
        }
        repository.recordItem(
            text = text,
            direction = ClipboardDirection.INCOMING,
            peerName = peer.name,
            timestampMillis = now,
            isSensitive = sensitive,
        )

        reply(
            buildEnvelope(
                type = TYPE_ACK,
                payload = buildJsonObject {
                    put("reply_to", envelope.id)
                    put("applied", settings.autoApplyIncoming)
                },
            ),
        )
    }

    private suspend fun handlePullRequest(
        envelope: WsEnvelope,
        reply: suspend (WsEnvelope) -> Unit,
    ) {
        val latest = systemClipboard.readText()
            ?: loopGuard.lastKnownText()
            ?: repository.state.first().items.firstOrNull()?.text

        if (latest.isNullOrEmpty() || latest.length > MAX_CLIPBOARD_CHARS) return

        reply(
            buildEnvelope(
                type = TYPE_PUSH,
                payload = buildJsonObject {
                    put("text", latest)
                    put("mime", "text/plain")
                    put("reply_to", envelope.id)
                },
            ),
        )
    }

    private fun buildEnvelope(type: String, payload: kotlinx.serialization.json.JsonObject): WsEnvelope =
        WsEnvelope(
            v = BRIDGE_PROTOCOL_VERSION,
            id = UUID.randomUUID().toString(),
            type = type,
            source = "s24",
            ts = timeProvider.nowMillis(),
            payload = payload,
        )

    companion object {
        const val TYPE_PUSH = "clipboard.push"
        const val TYPE_ACK = "clipboard.ack"
        const val TYPE_REQUEST = "clipboard.request"
        const val MAX_CLIPBOARD_CHARS = 256 * 1024
    }
}
