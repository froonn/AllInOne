package org.froonn.all_in_one.feature.remote.sync

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.feature.remote.model.RemoteAction
import org.froonn.all_in_one.feature.remote.model.RemoteCommandOutcome
import org.froonn.all_in_one.feature.remote.server.RemoteWsHandler

class RemoteCommandDispatcher(
    private val messenger: BridgeMessenger,
) {
    suspend fun sendAction(action: RemoteAction): RemoteCommandOutcome {
        val state = messenger.connectionState.value
        if (!state.isRunning) return RemoteCommandOutcome.BridgeOffline
        if (state.peers.isEmpty()) return RemoteCommandOutcome.NoPeersConnected

        messenger.broadcast(
            type = RemoteWsHandler.TYPE_COMMAND,
            payload = buildJsonObject {
                put("action", action.wireValue)
            },
        )
        return RemoteCommandOutcome.Sent(action = action, peerCount = state.peers.size)
    }
}
