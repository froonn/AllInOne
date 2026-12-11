package org.froonn.all_in_one.feature.notifications.ui

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.data.permissions.SystemPermissionInspector
import org.froonn.all_in_one.core.model.PermissionRequirement
import org.froonn.all_in_one.core.model.SystemPermissionId
import org.froonn.all_in_one.feature.notifications.data.NotificationsEventLog
import org.froonn.all_in_one.feature.notifications.data.NotificationsRepository
import org.froonn.all_in_one.feature.notifications.model.NotificationEventLogEntry
import org.froonn.all_in_one.feature.notifications.model.NotificationsSettings
import org.froonn.all_in_one.feature.notifications.sync.NotificationsBridgeDispatcher
import org.froonn.all_in_one.feature.notifications.sync.SystemDndController

data class NotificationsUiState(
    val connection: BridgeConnectionState = BridgeConnectionState(),
    val settings: NotificationsSettings = NotificationsSettings(),
    val events: List<NotificationEventLogEntry> = emptyList(),
    val hasNotificationListenerAccess: Boolean = false,
    val hasDndPolicyAccess: Boolean = false,
    val isDndCurrentlyEnabled: Boolean = false,
)

class NotificationsViewModel(
    private val messenger: BridgeMessenger,
    private val repository: NotificationsRepository,
    private val eventLog: NotificationsEventLog,
    private val dndController: SystemDndController,
    private val dispatcher: NotificationsBridgeDispatcher,
    private val permissionInspector: SystemPermissionInspector,
) : ViewModel() {

    private data class SystemSnapshot(
        val listenerGranted: Boolean,
        val dndGranted: Boolean,
        val dndEnabled: Boolean,
    )

    private val listenerReq = PermissionRequirement(
        id = SystemPermissionId.NOTIFICATION_LISTENER,
        title = "Notification access",
        rationale = "Calls & 2FA OTP",
    )
    private val dndReq = PermissionRequirement(
        id = SystemPermissionId.ACCESS_NOTIFICATION_POLICY,
        title = "DND policy",
        rationale = "DND sync",
    )

    private val systemFlow = MutableStateFlow(readSystemSnapshot())

    val uiState: StateFlow<NotificationsUiState> = combine(
        messenger.connectionState,
        repository.settings,
        eventLog.entries,
        systemFlow,
    ) { conn, settings, events, sys ->
        NotificationsUiState(
            connection = conn,
            settings = settings,
            events = events,
            hasNotificationListenerAccess = sys.listenerGranted,
            hasDndPolicyAccess = sys.dndGranted,
            isDndCurrentlyEnabled = sys.dndEnabled,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = NotificationsUiState(
            connection = messenger.connectionState.value,
            hasNotificationListenerAccess = systemFlow.value.listenerGranted,
            hasDndPolicyAccess = systemFlow.value.dndGranted,
            isDndCurrentlyEnabled = systemFlow.value.dndEnabled,
        ),
    )

    fun refreshSystemState() {
        systemFlow.value = readSystemSnapshot()
    }

    fun createPermissionIntent(id: SystemPermissionId): Intent =
        permissionInspector.createSettingsIntent(id)

    fun setForwardCalls(enabled: Boolean) {
        viewModelScope.launch { repository.setForwardCalls(enabled) }
    }

    fun setAutoPauseMediaOnCall(enabled: Boolean) {
        viewModelScope.launch { repository.setAutoPauseMediaOnCall(enabled) }
    }

    fun setForwardOtpCodes(enabled: Boolean) {
        viewModelScope.launch { repository.setForwardOtpCodes(enabled) }
    }

    fun setSyncDnd(enabled: Boolean) {
        viewModelScope.launch { repository.setSyncDnd(enabled) }
    }

    fun toggleLocalDnd(enabled: Boolean) {
        viewModelScope.launch {
            dispatcher.toggleLocalDndAndSync(enabled)
            refreshSystemState()
        }
    }

    fun clearEventLog() {
        eventLog.clear()
    }

    private fun readSystemSnapshot(): SystemSnapshot = SystemSnapshot(
        listenerGranted = permissionInspector.check(listenerReq).isGranted,
        dndGranted = permissionInspector.check(dndReq).isGranted,
        dndEnabled = dndController.isDndEnabled(),
    )
}
