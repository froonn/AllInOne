package org.froonn.all_in_one.feature.status.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.common.AppResult
import org.froonn.all_in_one.feature.status.data.StatusRepository
import org.froonn.all_in_one.feature.status.model.LaptopGpuMode
import org.froonn.all_in_one.feature.status.model.LaptopPowerProfile
import org.froonn.all_in_one.feature.status.model.LaptopSystemPowerMode
import org.froonn.all_in_one.feature.status.model.LaptopTelemetry
import org.froonn.all_in_one.feature.status.model.StatusSettings
import org.froonn.all_in_one.feature.status.model.VpsStatusSnapshot
import org.froonn.all_in_one.feature.status.sync.StatusCommandDispatcher

data class StatusUiState(
    val connection: BridgeConnectionState = BridgeConnectionState(),
    val settings: StatusSettings = StatusSettings(),
    val laptop: LaptopTelemetry? = null,
    val vps: VpsStatusSnapshot? = null,
    val isRefreshingVps: Boolean = false,
    val showVpsConfigSheet: Boolean = false,
) {
    val isLaptopOnline: Boolean get() = connection.isRunning && connection.peers.isNotEmpty()
}

sealed interface StatusEffect {
    data object CommandSent : StatusEffect
    data object LaptopOffline : StatusEffect
    data class VpsMessage(val text: String) : StatusEffect
    data class ServiceRestarted(val name: String) : StatusEffect
}

class StatusViewModel(
    private val messenger: BridgeMessenger,
    private val repository: StatusRepository,
    private val dispatcher: StatusCommandDispatcher,
) : ViewModel() {

    private data class Overlay(
        val isRefreshingVps: Boolean = false,
        val showVpsConfigSheet: Boolean = false,
    )

    private val overlayFlow = MutableStateFlow(Overlay())
    private val effectsChannel = Channel<StatusEffect>(Channel.BUFFERED)
    val effects: Flow<StatusEffect> = effectsChannel.receiveAsFlow()

    val uiState: StateFlow<StatusUiState> = combine(
        messenger.connectionState,
        repository.state,
        overlayFlow,
    ) { conn, storage, overlay ->
        StatusUiState(
            connection = conn,
            settings = storage.settings,
            laptop = storage.cachedLaptop,
            vps = storage.cachedVps,
            isRefreshingVps = overlay.isRefreshingVps,
            showVpsConfigSheet = overlay.showVpsConfigSheet,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = StatusUiState(connection = messenger.connectionState.value),
    )

    fun refreshAll() {
        viewModelScope.launch {
            dispatcher.requestLaptopTelemetry()
            refreshVps()
        }
    }

    fun refreshVps() {
        viewModelScope.launch {
            if (uiState.value.settings.vpsEndpointUrl.isBlank()) return@launch
            overlayFlow.update { it.copy(isRefreshingVps = true) }
            try {
                when (val res = dispatcher.refreshVpsStatus()) {
                    is AppResult.Failure -> effectsChannel.trySend(StatusEffect.VpsMessage(res.error.message))
                    is AppResult.Success -> Unit
                }
            } finally {
                overlayFlow.update { it.copy(isRefreshingVps = false) }
            }
        }
    }

    fun setPowerProfile(profile: LaptopPowerProfile) {
        viewModelScope.launch {
            val sent = dispatcher.setPowerProfile(profile)
            effectsChannel.trySend(if (sent) StatusEffect.CommandSent else StatusEffect.LaptopOffline)
        }
    }

    fun setSystemPowerMode(mode: LaptopSystemPowerMode) {
        viewModelScope.launch {
            val sent = dispatcher.setSystemPowerMode(mode)
            effectsChannel.trySend(if (sent) StatusEffect.CommandSent else StatusEffect.LaptopOffline)
        }
    }

    fun setChargeLimit(limitPercent: Int) {
        viewModelScope.launch {
            val sent = dispatcher.setChargeLimit(limitPercent)
            effectsChannel.trySend(if (sent) StatusEffect.CommandSent else StatusEffect.LaptopOffline)
        }
    }

    fun setGpuMode(mode: LaptopGpuMode) {
        viewModelScope.launch {
            val sent = dispatcher.setGpuMode(mode)
            effectsChannel.trySend(if (sent) StatusEffect.CommandSent else StatusEffect.LaptopOffline)
        }
    }

    fun restartVpsService(serviceName: String) {
        viewModelScope.launch {
            when (val res = dispatcher.restartVpsService(serviceName)) {
                is AppResult.Success -> {
                    effectsChannel.trySend(StatusEffect.ServiceRestarted(serviceName))
                    refreshVps()
                }
                is AppResult.Failure -> {
                    effectsChannel.trySend(StatusEffect.VpsMessage(res.error.message))
                }
            }
        }
    }

    fun setSyncPowerModes(enabled: Boolean) {
        viewModelScope.launch { repository.setSyncPowerModes(enabled) }
    }

    fun setAlertsEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setAlertsEnabled(enabled) }
    }

    fun setLaptopLowThreshold(percent: Int) {
        viewModelScope.launch { repository.setLaptopLowThreshold(percent) }
    }

    fun setPhoneHighThreshold(percent: Int) {
        viewModelScope.launch { repository.setPhoneHighThreshold(percent) }
    }

    fun openVpsConfigSheet() {
        overlayFlow.update { it.copy(showVpsConfigSheet = true) }
    }

    fun dismissVpsConfigSheet() {
        overlayFlow.update { it.copy(showVpsConfigSheet = false) }
    }

    fun saveVpsConfig(url: String, token: String) {
        viewModelScope.launch {
            repository.setVpsConfig(url, token)
            overlayFlow.update { it.copy(showVpsConfigSheet = false) }
            if (url.isNotBlank()) refreshVps()
        }
    }
}
