package org.froonn.all_in_one.feature.bridge.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import org.froonn.all_in_one.core.bridge.BridgeController
import org.froonn.all_in_one.feature.bridge.R
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class BridgeTileService : TileService(), KoinComponent {

    private val bridgeController: BridgeController by inject()

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    override fun onClick() {
        super.onClick()
        bridgeController.toggle()
        syncTileState()
    }

    private fun syncTileState() {
        val tile = qsTile ?: return
        val state = bridgeController.connectionState.value
        tile.label = getString(R.string.bridge_tile_label)
        if (state.isRunning) {
            tile.state = Tile.STATE_ACTIVE
            tile.subtitle = getString(R.string.bridge_tile_on, state.port)
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.subtitle = getString(R.string.bridge_tile_off)
        }
        tile.updateTile()
    }
}
