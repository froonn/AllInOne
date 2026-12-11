package org.froonn.all_in_one.feature.status.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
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
import org.froonn.all_in_one.feature.status.sync.PowerCommandAck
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
    data object CommandFailed : StatusEffect
    data object LaptopOffline : StatusEffect
    data class VpsMessage(val text: String) : StatusEffect
    data class ServiceRestarted(val name: String) : StatusEffect
}

class StatusViewModel(
    private val messenger: BridgeMessenger,
    private val repository: StatusRepository,
    private val dispatcher: StatusCommandDispatcher,
    private val powerAcks: Flow<PowerCommandAck> = emptyFlow(),
    private val ackTimeoutMillis: Long = DEFAULT_ACK_TIMEOUT_MS,
) : ViewModel() {

    private data class PendingOverride<T>(
        val value: T,
        val token: Long,
        val acked: Boolean = false,
    )

    private data class Overlay(
        val isRefreshingVps: Boolean = false,
        val showVpsConfigSheet: Boolean = false,
        val pendingProfile: PendingOverride<LaptopPowerProfile>? = null,
        val pendingSystemMode: PendingOverride<LaptopSystemPowerMode>? = null,
        val pendingChargeLimit: PendingOverride<Int>? = null,
        val pendingGpuMode: PendingOverride<LaptopGpuMode>? = null,
    )

    private val overlayFlow = MutableStateFlow(Overlay())
    private val effectsChannel = Channel<StatusEffect>(Channel.BUFFERED)
    val effects: Flow<StatusEffect> = effectsChannel.receiveAsFlow()

    private var nextToken = 0L
    private val pendingTimeouts = mutableMapOf<Long, Job>()

    val uiState: StateFlow<StatusUiState> = combine(
        messenger.connectionState,
        repository.state,
        overlayFlow,
    ) { conn, storage, overlay ->
        val effectiveLaptop = storage.cachedLaptop?.let { real ->
            real.copy(
                powerProfile = overlay.pendingProfile?.value ?: real.powerProfile,
                systemPowerMode = overlay.pendingSystemMode?.value ?: real.systemPowerMode,
                chargeLimitPercent = overlay.pendingChargeLimit?.value ?: real.chargeLimitPercent,
                gpuMode = overlay.pendingGpuMode?.value ?: real.gpuMode,
            )
        }
        StatusUiState(
            connection = conn,
            settings = storage.settings,
            laptop = effectiveLaptop,
            vps = storage.cachedVps,
            isRefreshingVps = overlay.isRefreshingVps,
            showVpsConfigSheet = overlay.showVpsConfigSheet,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = StatusUiState(connection = messenger.connectionState.value),
    )

    init {
        viewModelScope.launch {
            powerAcks.collect(::onPowerAck)
        }
        viewModelScope.launch {
            var initialized = false
            repository.state
                .map { it.cachedLaptop?.updatedAtMillis }
                .distinctUntilChanged()
                .collect {
                    if (!initialized) {
                        initialized = true
                        return@collect
                    }
                    // Clear acked optimistic overrides once fresh laptop telemetry arrives
                    overlayFlow.update { ov ->
                        ov.copy(
                            pendingProfile = ov.pendingProfile?.takeUnless { it.acked },
                            pendingSystemMode = ov.pendingSystemMode?.takeUnless { it.acked },
                            pendingChargeLimit = ov.pendingChargeLimit?.takeUnless { it.acked },
                            pendingGpuMode = ov.pendingGpuMode?.takeUnless { it.acked },
                        )
                    }
                }
        }
    }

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
        val syncModes = uiState.value.settings.syncPowerModes
        val token = ++nextToken
        val previousTokens = mutableSetOf<Long>()
        overlayFlow.update { ov ->
            ov.pendingProfile?.token?.let(previousTokens::add)
            if (syncModes) ov.pendingSystemMode?.token?.let(previousTokens::add)
            ov.copy(
                pendingProfile = PendingOverride(profile, token),
                pendingSystemMode = if (syncModes) {
                    PendingOverride(profile.toSystemPowerMode(), token)
                } else {
                    ov.pendingSystemMode
                },
            )
        }
        previousTokens.forEach(::cancelTimeout)

        viewModelScope.launch {
            val sent = dispatcher.setPowerProfile(profile)
            if (!sent) {
                rollbackToken(token)
                effectsChannel.trySend(StatusEffect.LaptopOffline)
            } else {
                scheduleTimeout(token)
            }
        }
    }

    fun setSystemPowerMode(mode: LaptopSystemPowerMode) {
        val syncModes = uiState.value.settings.syncPowerModes
        val token = ++nextToken
        val previousTokens = mutableSetOf<Long>()
        overlayFlow.update { ov ->
            ov.pendingSystemMode?.token?.let(previousTokens::add)
            if (syncModes) ov.pendingProfile?.token?.let(previousTokens::add)
            ov.copy(
                pendingSystemMode = PendingOverride(mode, token),
                pendingProfile = if (syncModes) {
                    PendingOverride(mode.toPowerProfile(), token)
                } else {
                    ov.pendingProfile
                },
            )
        }
        previousTokens.forEach(::cancelTimeout)

        viewModelScope.launch {
            val sent = dispatcher.setSystemPowerMode(mode)
            if (!sent) {
                rollbackToken(token)
                effectsChannel.trySend(StatusEffect.LaptopOffline)
            } else {
                scheduleTimeout(token)
            }
        }
    }

    fun setChargeLimit(limitPercent: Int) {
        val token = ++nextToken
        val previousToken = overlayFlow.value.pendingChargeLimit?.token
        overlayFlow.update { it.copy(pendingChargeLimit = PendingOverride(limitPercent, token)) }
        if (previousToken != null) cancelTimeout(previousToken)

        viewModelScope.launch {
            val sent = dispatcher.setChargeLimit(limitPercent)
            if (!sent) {
                rollbackToken(token)
                effectsChannel.trySend(StatusEffect.LaptopOffline)
            } else {
                scheduleTimeout(token)
            }
        }
    }

    fun setGpuMode(mode: LaptopGpuMode) {
        val token = ++nextToken
        val previousToken = overlayFlow.value.pendingGpuMode?.token
        overlayFlow.update { it.copy(pendingGpuMode = PendingOverride(mode, token)) }
        if (previousToken != null) cancelTimeout(previousToken)

        viewModelScope.launch {
            val sent = dispatcher.setGpuMode(mode)
            if (!sent) {
                rollbackToken(token)
                effectsChannel.trySend(StatusEffect.LaptopOffline)
            } else {
                scheduleTimeout(token)
            }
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

    private fun onPowerAck(ack: PowerCommandAck) {
        val ov = overlayFlow.value
        val matchedToken: Long? = when (ack.kind) {
            "profile" -> ov.pendingProfile
                ?.takeIf { it.value.wireValue.equals(ack.value, ignoreCase = true) }
                ?.token
            "system_power_mode" -> ov.pendingSystemMode
                ?.takeIf { it.value.wireValue.equals(ack.value, ignoreCase = true) }
                ?.token
            "charge_limit" -> ov.pendingChargeLimit
                ?.takeIf { it.value.toString() == ack.value }
                ?.token
            "gpu_mode" -> ov.pendingGpuMode
                ?.takeIf { it.value.wireValue.equals(ack.value, ignoreCase = true) }
                ?.token
            else -> null
        }

        if (matchedToken == null) return
        cancelTimeout(matchedToken)

        if (ack.applied) {
            overlayFlow.update { cur ->
                cur.copy(
                    pendingProfile = cur.pendingProfile?.let {
                        if (it.token == matchedToken) it.copy(acked = true) else it
                    },
                    pendingSystemMode = cur.pendingSystemMode?.let {
                        if (it.token == matchedToken) it.copy(acked = true) else it
                    },
                    pendingChargeLimit = cur.pendingChargeLimit?.let {
                        if (it.token == matchedToken) it.copy(acked = true) else it
                    },
                    pendingGpuMode = cur.pendingGpuMode?.let {
                        if (it.token == matchedToken) it.copy(acked = true) else it
                    },
                )
            }
        } else {
            rollbackToken(matchedToken)
            effectsChannel.trySend(StatusEffect.CommandFailed)
        }
    }

    private fun scheduleTimeout(token: Long) {
        cancelTimeout(token)
        pendingTimeouts[token] = viewModelScope.launch {
            delay(ackTimeoutMillis)
            pendingTimeouts.remove(token)
            val stillUnacked = overlayFlow.value.let { ov ->
                (ov.pendingProfile?.let { it.token == token && !it.acked } == true) ||
                    (ov.pendingSystemMode?.let { it.token == token && !it.acked } == true) ||
                    (ov.pendingChargeLimit?.let { it.token == token && !it.acked } == true) ||
                    (ov.pendingGpuMode?.let { it.token == token && !it.acked } == true)
            }
            if (stillUnacked) {
                rollbackToken(token)
                effectsChannel.trySend(StatusEffect.CommandFailed)
            }
        }
    }

    private fun cancelTimeout(token: Long) {
        pendingTimeouts.remove(token)?.cancel()
    }

    private fun rollbackToken(token: Long) {
        cancelTimeout(token)
        overlayFlow.update { ov ->
            ov.copy(
                pendingProfile = ov.pendingProfile?.takeUnless { it.token == token },
                pendingSystemMode = ov.pendingSystemMode?.takeUnless { it.token == token },
                pendingChargeLimit = ov.pendingChargeLimit?.takeUnless { it.token == token },
                pendingGpuMode = ov.pendingGpuMode?.takeUnless { it.token == token },
            )
        }
    }

    companion object {
        private const val DEFAULT_ACK_TIMEOUT_MS = 8_000L
    }
}
