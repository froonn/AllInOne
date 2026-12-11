package org.froonn.all_in_one.feature.share.server

import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.bridge.WsEnvelope
import org.froonn.all_in_one.feature.share.data.ShareSessionStore

/**
 * Processes `share.ack` delivery confirmations sent back by paired desktop companions
 * once a shared URL has been opened or a staged file has been downloaded to `~/Downloads`.
 */
class ShareWsHandler(
    private val sessionStore: ShareSessionStore,
) : BridgeWsHandler {

    override val handledPrefixes: Set<String> = setOf("share.")

    override suspend fun onMessage(
        envelope: WsEnvelope,
        peer: ConnectedPeer,
        reply: suspend (WsEnvelope) -> Unit,
    ) {
        if (envelope.type == TYPE_ACK) {
            val fileId = envelope.payload["file_id"]?.jsonPrimitive?.contentOrNull
                ?: envelope.payload["item_id"]?.jsonPrimitive?.contentOrNull
                ?: return
            sessionStore.markHistoryDelivered(fileId)
        }
    }

    companion object {
        const val TYPE_URL = "share.url"
        const val TYPE_TEXT = "share.text"
        const val TYPE_FILE_READY = "share.file_ready"
        const val TYPE_ACK = "share.ack"
    }
}
