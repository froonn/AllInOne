package org.froonn.all_in_one.feature.remote.ui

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
import kotlinx.coroutines.launch
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.feature.remote.model.RemoteAction
import org.froonn.all_in_one.feature.remote.model.RemoteCommandOutcome
import org.froonn.all_in_one.feature.remote.ringer.PhoneFinderRinger
import org.froonn.all_in_one.feature.remote.sync.RemoteCommandDispatcher

data class RemoteUiState(
    val connection: BridgeConnectionState = BridgeConnectionState(),
    val isRinging: Boolean = false,
    val lastAction: RemoteAction? = null,
) {
    val canControlPc: Boolean get() = connection.isRunning && connection.peers.isNotEmpty()
}

class RemoteViewModel(
    private val messenger: BridgeMessenger,
    private val dispatcher: RemoteCommandDispatcher,
    private val ringer: PhoneFinderRinger,
) : ViewModel() {

    private val lastActionFlow = MutableStateFlow<RemoteAction?>(null)
    private val outcomesChannel = Channel<RemoteCommandOutcome>(Channel.BUFFERED)
    val outcomes: Flow<RemoteCommandOutcome> = outcomesChannel.receiveAsFlow()

    val uiState: StateFlow<RemoteUiState> = combine(
        messenger.connectionState,
        ringer.isRinging,
        lastActionFlow,
    ) { conn, ringing, last ->
        RemoteUiState(
            connection = conn,
            isRinging = ringing,
            lastAction = last,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = RemoteUiState(
            connection = messenger.connectionState.value,
            isRinging = ringer.isRinging.value,
        ),
    )

    fun send(action: RemoteAction) {
        viewModelScope.launch {
            val outcome = dispatcher.sendAction(action)
            if (outcome is RemoteCommandOutcome.Sent) {
                lastActionFlow.value = action
            }
            outcomesChannel.trySend(outcome)
        }
    }

    fun testFindPhone() {
        ringer.startRinging(durationSec = 10)
    }

    fun stopRinging() {
        ringer.stopRinging()
    }
}
