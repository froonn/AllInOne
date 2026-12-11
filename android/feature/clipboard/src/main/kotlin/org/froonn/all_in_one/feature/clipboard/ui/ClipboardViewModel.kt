package org.froonn.all_in_one.feature.clipboard.ui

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
import org.froonn.all_in_one.feature.clipboard.data.ClipboardRepository
import org.froonn.all_in_one.feature.clipboard.model.ClipboardHistoryItem
import org.froonn.all_in_one.feature.clipboard.model.ClipboardPushOutcome
import org.froonn.all_in_one.feature.clipboard.model.ClipboardSettings
import org.froonn.all_in_one.feature.clipboard.sync.ClipboardSyncManager

data class ClipboardUiState(
    val connection: BridgeConnectionState = BridgeConnectionState(),
    val settings: ClipboardSettings = ClipboardSettings(),
    val items: List<ClipboardHistoryItem> = emptyList(),
    val draftText: String = "",
    val draftSensitive: Boolean = false,
    val isSending: Boolean = false,
) {
    val canSendToPc: Boolean get() = connection.isRunning && connection.peers.isNotEmpty()
}

sealed interface ClipboardEffect {
    data class ShowOutcome(val outcome: ClipboardPushOutcome) : ClipboardEffect
    data object CopiedLocally : ClipboardEffect
}

class ClipboardViewModel(
    private val messenger: BridgeMessenger,
    private val repository: ClipboardRepository,
    private val syncManager: ClipboardSyncManager,
) : ViewModel() {

    private data class DraftState(
        val text: String = "",
        val sensitive: Boolean = false,
        val isSending: Boolean = false,
    )

    private val draftFlow = MutableStateFlow(DraftState())
    private val effectsChannel = Channel<ClipboardEffect>(Channel.BUFFERED)
    val effects: Flow<ClipboardEffect> = effectsChannel.receiveAsFlow()

    val uiState: StateFlow<ClipboardUiState> = combine(
        messenger.connectionState,
        repository.state,
        draftFlow,
    ) { connection, storage, draft ->
        ClipboardUiState(
            connection = connection,
            settings = storage.settings,
            items = storage.items,
            draftText = draft.text,
            draftSensitive = draft.sensitive,
            isSending = draft.isSending,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ClipboardUiState(connection = messenger.connectionState.value),
    )

    fun onDraftChanged(text: String) {
        draftFlow.update { it.copy(text = text) }
    }

    fun toggleDraftSensitive() {
        draftFlow.update { it.copy(sensitive = !it.sensitive) }
    }

    fun sendSystemClipboard() {
        viewModelScope.launch {
            draftFlow.update { it.copy(isSending = true) }
            try {
                val outcome = syncManager.pushSystemClipboard()
                effectsChannel.trySend(ClipboardEffect.ShowOutcome(outcome))
            } finally {
                draftFlow.update { it.copy(isSending = false) }
            }
        }
    }

    fun sendDraftText() {
        val snapshot = draftFlow.value
        if (snapshot.text.isEmpty()) return
        viewModelScope.launch {
            draftFlow.update { it.copy(isSending = true) }
            try {
                val outcome = syncManager.pushText(snapshot.text, sensitive = snapshot.sensitive)
                if (outcome is ClipboardPushOutcome.Sent) {
                    draftFlow.update { it.copy(text = "", sensitive = false) }
                }
                effectsChannel.trySend(ClipboardEffect.ShowOutcome(outcome))
            } finally {
                draftFlow.update { it.copy(isSending = false) }
            }
        }
    }

    fun resendHistoryItem(item: ClipboardHistoryItem) {
        viewModelScope.launch {
            val outcome = syncManager.pushText(item.text, sensitive = item.isSensitive)
            effectsChannel.trySend(ClipboardEffect.ShowOutcome(outcome))
        }
    }

    fun copyHistoryItem(item: ClipboardHistoryItem) {
        syncManager.copyToSystemClipboard(item.text, sensitive = item.isSensitive)
        effectsChannel.trySend(ClipboardEffect.CopiedLocally)
    }

    fun deleteHistoryItem(id: String) {
        viewModelScope.launch {
            repository.deleteItem(id)
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            repository.clearHistory()
        }
    }

    fun setAutoApplyIncoming(enabled: Boolean) {
        viewModelScope.launch {
            repository.setAutoApplyIncoming(enabled)
        }
    }

    fun setAutoPushOnResume(enabled: Boolean) {
        viewModelScope.launch {
            repository.setAutoPushOnResume(enabled)
        }
    }

    fun setKeepHistory(enabled: Boolean) {
        viewModelScope.launch {
            repository.setKeepHistory(enabled)
        }
    }

    fun onScreenResumed() {
        val current = uiState.value
        if (!current.settings.autoPushOnResume || !current.canSendToPc) return
        viewModelScope.launch {
            val outcome = syncManager.pushSystemClipboardIfChanged()
            if (outcome is ClipboardPushOutcome.Sent) {
                effectsChannel.trySend(ClipboardEffect.ShowOutcome(outcome))
            }
        }
    }
}
