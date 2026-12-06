package org.froonn.all_in_one.feature.bridge.service

import android.content.Context
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.StateFlow
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeController
import org.froonn.all_in_one.feature.bridge.server.BridgeServer

class AndroidBridgeController(
    private val context: Context,
    private val bridgeServer: BridgeServer,
) : BridgeController {

    override val connectionState: StateFlow<BridgeConnectionState> = bridgeServer.connectionState

    override fun start() {
        ContextCompat.startForegroundService(context, BridgeForegroundService.startIntent(context))
    }

    override fun stop() {
        if (connectionState.value.isRunning) {
            context.startService(BridgeForegroundService.stopIntent(context))
        } else {
            bridgeServer.stop()
        }
    }

    fun restartIfRunning() {
        if (connectionState.value.isRunning) {
            ContextCompat.startForegroundService(context, BridgeForegroundService.restartIntent(context))
        }
    }
}
