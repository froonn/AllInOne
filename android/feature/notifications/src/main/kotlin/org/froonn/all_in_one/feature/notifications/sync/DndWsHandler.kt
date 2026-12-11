package org.froonn.all_in_one.feature.notifications.sync

import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BRIDGE_PROTOCOL_VERSION
import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.bridge.WsEnvelope
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.notifications.data.NotificationsEventLog
import org.froonn.all_in_one.feature.notifications.data.NotificationsRepository
import org.froonn.all_in_one.feature.notifications.domain.DndSyncCoordinator
import org.froonn.all_in_one.feature.notifications.model.NotificationEventKind
import org.froonn.all_in_one.feature.notifications.model.NotificationEventLogEntry

/**
 * Handles incoming `dnd.state` events from desktop companions (GNOME / macOS) over `WSS /ws`,
 * applying the requested Do Not Disturb mode via [SystemDndController] with anti-loop protection.
 */
class DndWsHandler(
    private val repository: NotificationsRepository,
    private val dndController: SystemDndController,
    private val coordinator: DndSyncCoordinator,
    private val eventLog: NotificationsEventLog,
    private val timeProvider: TimeProvider,
) : BridgeWsHandler {

    override val handledPrefixes: Set<String> = setOf("dnd.")

    override suspend fun onMessage(
        envelope: WsEnvelope,
        peer: ConnectedPeer,
        reply: suspend (WsEnvelope) -> Unit,
    ) {
        if (envelope.type != TYPE_DND_STATE) return

        val enabled = envelope.payload["enabled"]?.jsonPrimitive?.booleanOrNull ?: return
        val sourceDevice = envelope.payload["source_device"]?.jsonPrimitive?.contentOrNull
            ?: envelope.source
        val remoteTs = envelope.payload["timestamp"]?.jsonPrimitive?.longOrNull ?: envelope.ts
        val now = timeProvider.nowMillis()

        val settings = repository.settings.first()
        var applied = false

        if (settings.syncDnd && coordinator.shouldApplyRemote(enabled, sourceDevice, remoteTs, now)) {
            applied = dndController.setDndEnabled(enabled)
            if (applied) {
                eventLog.append(
                    NotificationEventLogEntry(
                        id = UUID.randomUUID().toString(),
                        kind = NotificationEventKind.DND_INCOMING,
                        title = peer.name,
                        detail = if (enabled) "DND ON" else "DND OFF",
                        timestampMillis = now,
                    ),
                )
            }
        }

        reply(
            WsEnvelope(
                v = BRIDGE_PROTOCOL_VERSION,
                id = UUID.randomUUID().toString(),
                type = TYPE_DND_ACK,
                source = DndSyncCoordinator.LOCAL_DEVICE_ID,
                ts = now,
                payload = buildJsonObject {
                    put("reply_to", envelope.id)
                    put("applied", applied)
                    put("enabled", enabled)
                },
            ),
        )
    }

    companion object {
        const val TYPE_DND_STATE = "dnd.state"
        const val TYPE_DND_ACK = "dnd.ack"
        const val TYPE_NOTIFY_CALL = "notify.call"
        const val TYPE_NOTIFY_OTP = "notify.otp"
    }
}
