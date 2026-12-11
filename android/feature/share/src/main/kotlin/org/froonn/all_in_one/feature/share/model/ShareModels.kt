package org.froonn.all_in_one.feature.share.model

import java.io.File
import kotlinx.serialization.Serializable

@Serializable
enum class LinkOpenAction(val wireValue: String) {
    OPEN_IN_BROWSER("open"),
    COPY_TO_CLIPBOARD("copy"),
}

@Serializable
data class ShareSettings(
    val convertHeicToJpg: Boolean = true,
    val linkAction: LinkOpenAction = LinkOpenAction.OPEN_IN_BROWSER,
    val guestTtlMinutes: Int = 15,
    val guestAllowUpload: Boolean = true,
)

@Serializable
enum class ShareItemKind {
    URL,
    TEXT,
    FILE,
    GUEST_UPLOAD,
}

@Serializable
enum class ShareDeliveryStatus {
    SENT,
    DELIVERED,
    READY_FOR_GUEST,
    RECEIVED,
}

@Serializable
data class ShareHistoryEntry(
    val id: String,
    val kind: ShareItemKind,
    val title: String,
    val targetLabel: String,
    val sizeBytes: Long = 0L,
    val timestampMillis: Long,
    val status: ShareDeliveryStatus,
    val convertedFromHeic: Boolean = false,
)

data class StagedShareFile(
    val id: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val file: File,
    val createdAtMillis: Long,
    val convertedFromHeic: Boolean = false,
)

data class GuestShareSession(
    val token: String,
    val files: List<StagedShareFile>,
    val allowUpload: Boolean,
    val createdAtMillis: Long,
    val expiresAtMillis: Long,
    val downloadCount: Int = 0,
    val uploadCount: Int = 0,
) {
    fun isExpired(nowMillis: Long): Boolean = nowMillis >= expiresAtMillis
}

sealed interface ShareSendOutcome {
    data class SentToPc(val itemCount: Int, val peerCount: Int, val convertedHeicCount: Int = 0) : ShareSendOutcome
    data class GuestSessionStarted(val session: GuestShareSession) : ShareSendOutcome
    data object BridgeOffline : ShareSendOutcome
    data object NoPeersConnected : ShareSendOutcome
    data object EmptyPayload : ShareSendOutcome
    data class Failed(val reason: String) : ShareSendOutcome
}

data class ExtractedShareText(
    val url: String?,
    val title: String?,
    val rawText: String,
)

object ShareTextParser {
    private val urlRegex = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)

    fun parse(rawText: String, subject: String? = null): ExtractedShareText {
        val trimmed = rawText.trim()
        val match = urlRegex.find(trimmed)
        val url = match?.value?.trimEnd('.', ',', ';', ')', ']')
        val derivedTitle = subject?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (match != null && url != null && trimmed != match.value) {
                trimmed.replace(match.value, "")
                    .trim()
                    .trim('-', '—', ':', '|', '.')
                    .trim()
                    .takeIf { it.isNotEmpty() }
            } else {
                null
            }
        return ExtractedShareText(
            url = url,
            title = derivedTitle,
            rawText = trimmed,
        )
    }
}

object ShareFilenameSanitizer {
    private val heicExtensions = setOf("heic", "heif")

    fun isHeic(fileName: String, mimeType: String?): Boolean {
        val lowerMime = mimeType?.lowercase().orEmpty()
        if (lowerMime == "image/heic" || lowerMime == "image/heif") return true
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in heicExtensions
    }

    fun replaceExtensionWithJpg(fileName: String): String {
        val base = fileName.substringBeforeLast('.', fileName).ifBlank { "photo" }
        return "$base.jpg"
    }

    fun sanitize(rawName: String?, fallback: String = "file.bin"): String {
        val stripped = rawName
            .orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001F\\u007F]"), "")
            .trim()
            .trimStart('.')
            .replace("..", "_")
            .trim()
            .take(180)
        return stripped.ifBlank { fallback }
    }
}
