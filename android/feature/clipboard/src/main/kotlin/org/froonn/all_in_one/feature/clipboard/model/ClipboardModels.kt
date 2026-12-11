package org.froonn.all_in_one.feature.clipboard.model

import kotlinx.serialization.Serializable

@Serializable
enum class ClipboardDirection {
    OUTGOING,
    INCOMING,
}

@Serializable
data class ClipboardHistoryItem(
    val id: String,
    val text: String,
    val direction: ClipboardDirection,
    val peerName: String,
    val timestampMillis: Long,
    val isSensitive: Boolean = false,
)

@Serializable
data class ClipboardSettings(
    val autoApplyIncoming: Boolean = true,
    val autoPushOnResume: Boolean = false,
    val keepHistory: Boolean = true,
)

@Serializable
data class ClipboardStorageState(
    val settings: ClipboardSettings = ClipboardSettings(),
    val items: List<ClipboardHistoryItem> = emptyList(),
)

sealed interface ClipboardContent {
    data class Text(val text: String) : ClipboardContent
    data class Image(val bytes: ByteArray, val mimeType: String) : ClipboardContent
}

sealed interface ClipboardPushOutcome {
    data class Sent(
        val peerCount: Int,
        val charCount: Int = 0,
        val isImage: Boolean = false,
        val byteCount: Int = 0,
    ) : ClipboardPushOutcome

    data object SkippedUnchanged : ClipboardPushOutcome
    data object EmptyClipboard : ClipboardPushOutcome
    data object TextTooLarge : ClipboardPushOutcome
    data object BridgeOffline : ClipboardPushOutcome
    data object NoPeersConnected : ClipboardPushOutcome
}
