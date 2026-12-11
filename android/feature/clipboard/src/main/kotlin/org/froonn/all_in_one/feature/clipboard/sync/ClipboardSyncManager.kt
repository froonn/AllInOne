package org.froonn.all_in_one.feature.clipboard.sync

import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.core.common.formatBytes
import org.froonn.all_in_one.feature.clipboard.data.ClipboardRepository
import org.froonn.all_in_one.feature.clipboard.data.SystemClipboardAdapter
import org.froonn.all_in_one.feature.clipboard.model.ClipboardContent
import org.froonn.all_in_one.feature.clipboard.model.ClipboardDirection
import org.froonn.all_in_one.feature.clipboard.model.ClipboardPushOutcome

/**
 * Coordinates outgoing clipboard pushes (text and screenshots/images) from Galaxy S24
 * to paired desktop companions over WSS /ws.
 */
class ClipboardSyncManager(
    private val messenger: BridgeMessenger,
    private val repository: ClipboardRepository,
    private val systemClipboard: SystemClipboardAdapter,
    private val loopGuard: ClipboardLoopGuard,
    private val timeProvider: TimeProvider,
) {

    suspend fun pushSystemClipboard(): ClipboardPushOutcome {
        val content = withContext(Dispatchers.IO) { systemClipboard.readContent() }
            ?: return ClipboardPushOutcome.EmptyClipboard
        return when (content) {
            is ClipboardContent.Text -> pushText(content.text, sensitive = false)
            is ClipboardContent.Image -> pushImage(content.bytes, content.mimeType)
        }
    }

    suspend fun pushSystemClipboardIfChanged(): ClipboardPushOutcome {
        val content = withContext(Dispatchers.IO) { systemClipboard.readContent() }
            ?: return ClipboardPushOutcome.EmptyClipboard
        val now = timeProvider.nowMillis()
        return when (content) {
            is ClipboardContent.Text -> {
                if (loopGuard.shouldSkipAutoPush(content.text, now)) {
                    ClipboardPushOutcome.SkippedUnchanged
                } else {
                    pushText(content.text, sensitive = false)
                }
            }
            is ClipboardContent.Image -> {
                val fingerprint = imageFingerprint(content.bytes)
                if (loopGuard.shouldSkipAutoPush(fingerprint, now)) {
                    ClipboardPushOutcome.SkippedUnchanged
                } else {
                    pushImage(content.bytes, content.mimeType)
                }
            }
        }
    }

    suspend fun pushImage(
        bytes: ByteArray,
        mimeType: String = "image/png",
    ): ClipboardPushOutcome {
        if (bytes.isEmpty()) return ClipboardPushOutcome.EmptyClipboard
        if (bytes.size > MAX_CLIPBOARD_IMAGE_BYTES) return ClipboardPushOutcome.TextTooLarge

        val state = messenger.connectionState.value
        if (!state.isRunning) return ClipboardPushOutcome.BridgeOffline
        if (state.peers.isEmpty()) return ClipboardPushOutcome.NoPeersConnected

        val encoded = withContext(Dispatchers.Default) {
            Base64.getEncoder().encodeToString(bytes)
        }
        val payload = buildJsonObject {
            put("mime", mimeType)
            put("image_base64", encoded)
            put("size", bytes.size)
            put("sensitive", false)
        }
        messenger.broadcast(ClipboardWsHandler.TYPE_PUSH, payload)
        loopGuard.markOutgoingSent(imageFingerprint(bytes))

        val targetName = if (state.peers.size == 1) {
            state.peers.first().name
        } else {
            state.peers.joinToString(", ") { it.name }
        }
        val ext = mimeType.substringAfter('/', "png").uppercase()
        repository.recordItem(
            text = "[$ext · ${formatBytes(bytes.size.toLong())}]",
            direction = ClipboardDirection.OUTGOING,
            peerName = targetName,
            timestampMillis = timeProvider.nowMillis(),
            isSensitive = false,
        )

        return ClipboardPushOutcome.Sent(
            peerCount = state.peers.size,
            charCount = 0,
            isImage = true,
            byteCount = bytes.size,
        )
    }

    private fun imageFingerprint(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return "img:" + digest.joinToString("") { "%02x".format(it) }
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

    companion object {
        const val MAX_CLIPBOARD_IMAGE_BYTES = 10 * 1024 * 1024
    }
}
