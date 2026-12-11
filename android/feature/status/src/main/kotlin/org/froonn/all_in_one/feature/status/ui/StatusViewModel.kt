package org.froonn.all_in_one.feature.status.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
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
    private val commandDebounceMillis: Long = DEFAULT_COMMAND_DEBOUNCE_MS,
) : ViewModel() {

    private data class PendingOverride<T>(
        val value: T,
        val cmdId: String,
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

    private val instanceTag = UUID.randomUUID().toString().take(8)
    private var nextSeq = 0L
    private val pendingJobs = mutableMapOf<String, Job>()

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
        if (!uiState.value.isLaptopOnline) {
            effectsChannel.trySend(StatusEffect.LaptopOffline)
            return
        }
        val syncModes = uiState.value.settings.syncPowerModes
        val cmdId = nextCommandId()
        val superseded = mutableSetOf<String>()
        overlayFlow.update { ov ->
            ov.pendingProfile?.cmdId?.let(superseded::add)
            if (syncModes) ov.pendingSystemMode?.cmdId?.let(superseded::add)
            ov.copy(
                pendingProfile = PendingOverride(profile, cmdId),
                pendingSystemMode = if (syncModes) {
                    PendingOverride(profile.toSystemPowerMode(), cmdId)
                } else {
                    ov.pendingSystemMode
                },
            )
        }
        superseded.forEach(::cancelCommandJob)
        launchDebouncedCommand(cmdId) { dispatcher.setPowerProfile(profile, cmdId) }
    }

    fun setSystemPowerMode(mode: LaptopSystemPowerMode) {
        if (!uiState.value.isLaptopOnline) {
            effectsChannel.trySend(StatusEffect.LaptopOffline)
            return
        }
        val syncModes = uiState.value.settings.syncPowerModes
        val cmdId = nextCommandId()
        val superseded = mutableSetOf<String>()
        overlayFlow.update { ov ->
            ov.pendingSystemMode?.cmdId?.let(superseded::add)
            if (syncModes) ov.pendingProfile?.cmdId?.let(superseded::add)
            ov.copy(
                pendingSystemMode = PendingOverride(mode, cmdId),
                pendingProfile = if (syncModes) {
                    PendingOverride(mode.toPowerProfile(), cmdId)
                } else {
                    ov.pendingProfile
                },
            )
        }
        superseded.forEach(::cancelCommandJob)
        launchDebouncedCommand(cmdId) { dispatcher.setSystemPowerMode(mode, cmdId) }
    }

    fun setChargeLimit(limitPercent: Int) {
        if (!uiState.value.isLaptopOnline) {
            effectsChannel.trySend(StatusEffect.LaptopOffline)
            return
        }
        val cmdId = nextCommandId()
        val prev = overlayFlow.value.pendingChargeLimit?.cmdId
        overlayFlow.update { it.copy(pendingChargeLimit = PendingOverride(limitPercent, cmdId)) }
        if (prev != null) cancelCommandJob(prev)
        launchDebouncedCommand(cmdId) { dispatcher.setChargeLimit(limitPercent, cmdId) }
    }

    fun setGpuMode(mode: LaptopGpuMode) {
        if (!uiState.value.isLaptopOnline) {
            effectsChannel.trySend(StatusEffect.LaptopOffline)
            return
        }
        val cmdId = nextCommandId()
        val prev = overlayFlow.value.pendingGpuMode?.cmdId
        overlayFlow.update { it.copy(pendingGpuMode = PendingOverride(mode, cmdId)) }
        if (prev != null) cancelCommandJob(prev)
        launchDebouncedCommand(cmdId) { dispatcher.setGpuMode(mode, cmdId) }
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

    private fun nextCommandId(): String = "$instanceTag-${++nextSeq}"

    private fun launchDebouncedCommand(cmdId: String, dispatch: suspend () -> Boolean) {
        cancelCommandJob(cmdId)
        pendingJobs[cmdId] = viewModelScope.launch {
            if (commandDebounceMillis > 0L) {
                delay(commandDebounceMillis)
            }
            if (!isPending(cmdId)) {
                pendingJobs.remove(cmdId)
                return@launch
            }
            val sent = dispatch()
            if (!sent) {
                clearCommand(cmdId)
                effectsChannel.trySend(StatusEffect.LaptopOffline)
                return@launch
            }
            delay(ackTimeoutMillis)
            pendingJobs.remove(cmdId)
            if (isPending(cmdId)) {
                clearCommand(cmdId)
                effectsChannel.trySend(StatusEffect.CommandFailed)
            }
        }
    }

    private fun onPowerAck(ack: PowerCommandAck) {
        val ov = overlayFlow.value
        val matchedCmdId: String? = if (!ack.cmdId.isNullOrBlank()) {
            // Strict correlation by cmd_id: ignores obsolete A -> B -> A acknowledgements
            ack.cmdId.takeIf { isPending(it) }
        } else {
            // Backwards-compatible fallback for peers that do not echo cmd_id
            when (ack.kind) {
                "profile" -> ov.pendingProfile
                    ?.takeIf { it.value.wireValue.equals(ack.value, ignoreCase = true) }
                    ?.cmdId
                "system_power_mode" -> ov.pendingSystemMode
                    ?.takeIf { it.value.wireValue.equals(ack.value, ignoreCase = true) }
                    ?.cmdId
                "charge_limit" -> ov.pendingChargeLimit
                    ?.takeIf { it.value.toString() == ack.value }
                    ?.cmdId
                "gpu_mode" -> ov.pendingGpuMode
                    ?.takeIf { it.value.wireValue.equals(ack.value, ignoreCase = true) }
                    ?.cmdId
                else -> null
            }
        }

        if (matchedCmdId == null) return
        clearCommand(matchedCmdId)
        if (!ack.applied) {
            effectsChannel.trySend(StatusEffect.CommandFailed)
        }
    }

    private fun isPending(cmdId: String): Boolean {
        val ov = overlayFlow.value
        return ov.pendingProfile?.cmdId == cmdId ||
            ov.pendingSystemMode?.cmdId == cmdId ||
            ov.pendingChargeLimit?.cmdId == cmdId ||
            ov.pendingGpuMode?.cmdId == cmdId
    }

    private fun cancelCommandJob(cmdId: String) {
        pendingJobs.remove(cmdId)?.cancel()
    }

    private fun clearCommand(cmdId: String) {
        cancelCommandJob(cmdId)
        overlayFlow.update { ov ->
            ov.copy(
                pendingProfile = ov.pendingProfile?.takeUnless { it.cmdId == cmdId },
                pendingSystemMode = ov.pendingSystemMode?.takeUnless { it.cmdId == cmdId },
                pendingChargeLimit = ov.pendingChargeLimit?.takeUnless { it.cmdId == cmdId },
                pendingGpuMode = ov.pendingGpuMode?.takeUnless { it.cmdId == cmdId },
            )
        }
    }

    companion object {
        private const val DEFAULT_ACK_TIMEOUT_MS = 8_000L
        private const val DEFAULT_COMMAND_DEBOUNCE_MS = 180L
    }
}
