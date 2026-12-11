package org.froonn.all_in_one.feature.notifications.sync

import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.notifications.data.NotificationsEventLog
import org.froonn.all_in_one.feature.notifications.data.NotificationsRepository
import org.froonn.all_in_one.feature.notifications.domain.DndSyncCoordinator
import org.froonn.all_in_one.feature.notifications.domain.OtpDeduplicator
import org.froonn.all_in_one.feature.notifications.model.CallEventState
import org.froonn.all_in_one.feature.notifications.model.NotificationEventKind
import org.froonn.all_in_one.feature.notifications.model.NotificationEventLogEntry
import org.froonn.all_in_one.feature.notifications.model.OtpMatch

/**
 * Outgoing dispatcher pushing call alerts, 2FA OTP codes, and local DND changes from S24
 * to all connected desktop companions over `WSS /ws`.
 */
class NotificationsBridgeDispatcher(
    private val messenger: BridgeMessenger,
    private val repository: NotificationsRepository,
    private val dndCoordinator: DndSyncCoordinator,
    private val dndController: SystemDndController,
    private val otpDeduplicator: OtpDeduplicator,
    private val eventLog: NotificationsEventLog,
    private val timeProvider: TimeProvider,
) {

    suspend fun dispatchCallEvent(
        state: CallEventState,
        caller: String,
        appName: String,
    ): Boolean {
        val settings = repository.settings.first()
        if (!settings.forwardCalls) return false
        if (!isBridgeReady()) return false

        val now = timeProvider.nowMillis()
        messenger.broadcast(
            type = DndWsHandler.TYPE_NOTIFY_CALL,
            payload = buildJsonObject {
                put("state", state.wireValue)
                put("caller", caller)
                put("app", appName)
                put("pause_media", settings.autoPauseMediaOnCall && state != CallEventState.ENDED)
            },
        )
        eventLog.append(
            NotificationEventLogEntry(
                id = UUID.randomUUID().toString(),
                kind = NotificationEventKind.CALL,
                title = caller,
                detail = "$appName · ${state.wireValue}",
                timestampMillis = now,
            ),
        )
        return true
    }

    suspend fun dispatchOtpMatch(match: OtpMatch): Boolean {
        val settings = repository.settings.first()
        if (!settings.forwardOtpCodes) return false

        val now = timeProvider.nowMillis()
        if (!otpDeduplicator.shouldEmit(match.code, match.sender, now)) return false
        if (!isBridgeReady()) return false

        messenger.broadcast(
            type = DndWsHandler.TYPE_NOTIFY_OTP,
            payload = buildJsonObject {
                put("code", match.code)
                put("sender", match.sender)
                put("package", match.packageName)
                put("snippet", match.snippet)
            },
        )
        eventLog.append(
            NotificationEventLogEntry(
                id = UUID.randomUUID().toString(),
                kind = NotificationEventKind.OTP,
                title = match.sender,
                detail = "2FA code forwarded",
                secretValue = match.code,
                timestampMillis = now,
            ),
        )
        return true
    }

    suspend fun dispatchLocalDndChange(enabled: Boolean): Boolean {
        val settings = repository.settings.first()
        if (!settings.syncDnd) return false

        val now = timeProvider.nowMillis()
        if (!dndCoordinator.shouldBroadcastLocalChange(enabled, now)) return false
        if (!isBridgeReady()) return false

        messenger.broadcast(
            type = DndWsHandler.TYPE_DND_STATE,
            payload = buildJsonObject {
                put("enabled", enabled)
                put("source_device", DndSyncCoordinator.LOCAL_DEVICE_ID)
                put("timestamp", now)
            },
        )
        eventLog.append(
            NotificationEventLogEntry(
                id = UUID.randomUUID().toString(),
                kind = NotificationEventKind.DND_OUTGOING,
                title = "Galaxy S24",
                detail = if (enabled) "DND ON" else "DND OFF",
                timestampMillis = now,
            ),
        )
        return true
    }

    suspend fun toggleLocalDndAndSync(enabled: Boolean): Boolean {
        if (!dndController.setDndEnabled(enabled)) return false
        dispatchLocalDndChange(enabled)
        return true
    }

    private fun isBridgeReady(): Boolean {
        val conn = messenger.connectionState.value
        return conn.isRunning && conn.peers.isNotEmpty()
    }
}
