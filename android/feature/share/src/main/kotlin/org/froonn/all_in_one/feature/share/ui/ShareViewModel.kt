package org.froonn.all_in_one.feature.share.ui

import android.net.Uri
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
import org.froonn.all_in_one.feature.share.data.LocalAddressResolver
import org.froonn.all_in_one.feature.share.data.ShareSessionStore
import org.froonn.all_in_one.feature.share.data.ShareSettingsRepository
import org.froonn.all_in_one.feature.share.model.GuestShareSession
import org.froonn.all_in_one.feature.share.model.LinkOpenAction
import org.froonn.all_in_one.feature.share.model.ShareHistoryEntry
import org.froonn.all_in_one.feature.share.model.ShareSendOutcome
import org.froonn.all_in_one.feature.share.model.ShareSettings
import org.froonn.all_in_one.feature.share.sync.ShareTransferManager

data class ShareUiState(
    val connection: BridgeConnectionState = BridgeConnectionState(),
    val settings: ShareSettings = ShareSettings(),
    val guestSession: GuestShareSession? = null,
    val guestUrl: String? = null,
    val history: List<ShareHistoryEntry> = emptyList(),
    val urlDraft: String = "",
    val isWorking: Boolean = false,
) {
    val canSendToPc: Boolean get() = connection.isRunning && connection.peers.isNotEmpty()
}

class ShareViewModel(
    private val messenger: BridgeMessenger,
    private val sessionStore: ShareSessionStore,
    private val settingsRepository: ShareSettingsRepository,
    private val transferManager: ShareTransferManager,
) : ViewModel() {

    private data class LocalUiState(
        val urlDraft: String = "",
        val isWorking: Boolean = false,
        val lanIp: String? = LocalAddressResolver.findPreferredLanIp(),
    )

    private val localFlow = MutableStateFlow(LocalUiState())
    private val outcomesChannel = Channel<ShareSendOutcome>(Channel.BUFFERED)
    val outcomes: Flow<ShareSendOutcome> = outcomesChannel.receiveAsFlow()

    val uiState: StateFlow<ShareUiState> = combine(
        messenger.connectionState,
        settingsRepository.settings,
        sessionStore.guestSession,
        sessionStore.history,
        localFlow,
    ) { connection, settings, guest, history, local ->
        val guestUrl = guest?.let { session ->
            val host = local.lanIp ?: "127.0.0.1"
            "https://$host:${connection.port}/share/${session.token}"
        }
        ShareUiState(
            connection = connection,
            settings = settings,
            guestSession = guest,
            guestUrl = guestUrl,
            history = history,
            urlDraft = local.urlDraft,
            isWorking = local.isWorking,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ShareUiState(connection = messenger.connectionState.value),
    )

    fun refreshLocalIp() {
        localFlow.update { it.copy(lanIp = LocalAddressResolver.findPreferredLanIp()) }
    }

    fun onUrlDraftChanged(value: String) {
        localFlow.update { it.copy(urlDraft = value) }
    }

    fun sendUrlOrText() {
        val text = localFlow.value.urlDraft.trim()
        if (text.isEmpty()) return
        viewModelScope.launch {
            localFlow.update { it.copy(isWorking = true) }
            try {
                val outcome = transferManager.sendTextOrUrlToPc(text)
                if (outcome is ShareSendOutcome.SentToPc) {
                    localFlow.update { it.copy(urlDraft = "") }
                }
                outcomesChannel.trySend(outcome)
            } finally {
                localFlow.update { it.copy(isWorking = false) }
            }
        }
    }

    fun sendFilesToPc(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            localFlow.update { it.copy(isWorking = true) }
            try {
                val outcome = transferManager.sendUrisToPc(uris)
                outcomesChannel.trySend(outcome)
            } finally {
                localFlow.update { it.copy(isWorking = false) }
            }
        }
    }

    fun startGuestSession(uris: List<Uri> = emptyList()) {
        viewModelScope.launch {
            localFlow.update { it.copy(isWorking = true, lanIp = LocalAddressResolver.findPreferredLanIp()) }
            try {
                val outcome = transferManager.startGuestWebSession(uris)
                outcomesChannel.trySend(outcome)
            } finally {
                localFlow.update { it.copy(isWorking = false) }
            }
        }
    }

    fun closeGuestSession() {
        transferManager.closeGuestSession()
    }

    fun clearHistory() {
        sessionStore.clearHistory()
    }

    fun setConvertHeicToJpg(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setConvertHeicToJpg(enabled) }
    }

    fun setLinkAction(action: LinkOpenAction) {
        viewModelScope.launch { settingsRepository.setLinkAction(action) }
    }

    fun setGuestTtlMinutes(minutes: Int) {
        viewModelScope.launch { settingsRepository.setGuestTtlMinutes(minutes) }
    }

    fun setGuestAllowUpload(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setGuestAllowUpload(enabled) }
    }
}
