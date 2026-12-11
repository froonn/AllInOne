package org.froonn.all_in_one.feature.status.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.feature.status.R
import org.froonn.all_in_one.feature.status.data.StatusRepository
import org.froonn.all_in_one.feature.status.model.LaptopPowerProfile
import org.froonn.all_in_one.feature.status.sync.StatusCommandDispatcher
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * One UI Quick Settings Tile that displays the laptop's current power profile and cycles
 * `Quiet -> Balanced -> Performance` over `WSS /ws` on tap.
 */
class StatusProfileTileService : TileService(), KoinComponent {

    private val messenger: BridgeMessenger by inject()
    private val repository: StatusRepository by inject()
    private val dispatcher: StatusCommandDispatcher by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        scope.launch { updateTile() }
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            val cachedProfile = repository.state.first().cachedLaptop?.powerProfile
                ?: LaptopPowerProfile.BALANCED
            val next = cachedProfile.next()
            dispatcher.setPowerProfile(next)
            updateTile(overrideProfile = next)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun updateTile(overrideProfile: LaptopPowerProfile? = null) {
        val tile = qsTile ?: return
        val online = messenger.connectionState.value.let { it.isRunning && it.peers.isNotEmpty() }
        val laptop = repository.state.first().cachedLaptop
        val profile = overrideProfile ?: laptop?.powerProfile

        tile.state = if (online) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.status_tile_label)
        tile.subtitle = when {
            !online -> getString(R.string.status_tile_offline)
            profile != null -> profile.wireValue
            else -> getString(R.string.status_tile_online)
        }
        tile.updateTile()
    }
}
