package org.froonn.all_in_one.feature.clipboard.sync

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.clipboard.data.ClipboardRepository
import org.froonn.all_in_one.feature.clipboard.data.SystemClipboardAdapter
import org.froonn.all_in_one.feature.clipboard.model.ClipboardDirection
import org.froonn.all_in_one.feature.clipboard.model.ClipboardPushOutcome

/**
 * Coordinates outgoing clipboard pushes from Galaxy S24 to paired desktop companions over WSS /ws.
 */
class ClipboardSyncManager(
    private val messenger: BridgeMessenger,
    private val repository: ClipboardRepository,
    private val systemClipboard: SystemClipboardAdapter,
    private val loopGuard: ClipboardLoopGuard,
    private val timeProvider: TimeProvider,
) {

    suspend fun pushSystemClipboard(): ClipboardPushOutcome {
        val text = systemClipboard.readText()
            ?: return ClipboardPushOutcome.EmptyClipboard
        return pushText(text, sensitive = false)
    }

    suspend fun pushSystemClipboardIfChanged(): ClipboardPushOutcome {
        val text = systemClipboard.readText()
            ?: return ClipboardPushOutcome.EmptyClipboard
        val now = timeProvider.nowMillis()
        if (loopGuard.shouldSkipAutoPush(text, now)) {
            return ClipboardPushOutcome.SkippedUnchanged
        }
        return pushText(text, sensitive = false)
    }

    suspend fun pushText(
        text: String,
        sensitive: Boolean = false,
    ): ClipboardPushOutcome {
        if (text.isEmpty()) return ClipboardPushOutcome.EmptyClipboard
        if (text.length > ClipboardWsHandler.MAX_CLIPBOARD_CHARS) {
            return ClipboardPushOutcome.TextTooLarge
        }

        val state = messenger.connectionState.value
        if (!state.isRunning) return ClipboardPushOutcome.BridgeOffline
        if (state.peers.isEmpty()) return ClipboardPushOutcome.NoPeersConnected

        val payload = buildJsonObject {
            put("text", text)
            put("mime", "text/plain")
            put("sensitive", sensitive)
        }
        messenger.broadcast(ClipboardWsHandler.TYPE_PUSH, payload)
        loopGuard.markOutgoingSent(text)

        val targetName = if (state.peers.size == 1) {
            state.peers.first().name
        } else {
            state.peers.joinToString(", ") { it.name }
        }
        repository.recordItem(
            text = text,
            direction = ClipboardDirection.OUTGOING,
            peerName = targetName,
            timestampMillis = timeProvider.nowMillis(),
            isSensitive = sensitive,
        )

        return ClipboardPushOutcome.Sent(
            peerCount = state.peers.size,
            charCount = text.length,
        )
    }

    fun copyToSystemClipboard(text: String, sensitive: Boolean = false) {
        loopGuard.markOutgoingSent(text)
        systemClipboard.writeText(text, sensitive = sensitive)
    }
}
