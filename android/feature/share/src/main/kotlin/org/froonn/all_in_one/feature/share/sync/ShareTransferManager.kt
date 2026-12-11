package org.froonn.all_in_one.feature.share.sync

import android.net.Uri
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeController
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.share.data.ShareFilePreparer
import org.froonn.all_in_one.feature.share.data.ShareSessionStore
import org.froonn.all_in_one.feature.share.data.ShareSettingsRepository
import org.froonn.all_in_one.feature.share.model.LinkOpenAction
import org.froonn.all_in_one.feature.share.model.ShareDeliveryStatus
import org.froonn.all_in_one.feature.share.model.ShareHistoryEntry
import org.froonn.all_in_one.feature.share.model.ShareItemKind
import org.froonn.all_in_one.feature.share.model.ShareSendOutcome
import org.froonn.all_in_one.feature.share.model.ShareTextParser
import org.froonn.all_in_one.feature.share.model.StagedShareFile
import org.froonn.all_in_one.feature.share.server.ShareWsHandler

/**
 * Coordinates sending URLs, text, and staged files (with optional HEIC -> JPG conversion)
 * to paired desktop companions over WSS /ws, or publishing them as a one-time guest web session.
 */
class ShareTransferManager(
    private val messenger: BridgeMessenger,
    private val bridgeController: BridgeController,
    private val sessionStore: ShareSessionStore,
    private val filePreparer: ShareFilePreparer,
    private val settingsRepository: ShareSettingsRepository,
    private val timeProvider: TimeProvider,
) {

    suspend fun sendTextOrUrlToPc(
        rawText: String,
        subject: String? = null,
        linkActionOverride: LinkOpenAction? = null,
    ): ShareSendOutcome {
        val parsed = ShareTextParser.parse(rawText, subject)
        if (parsed.rawText.isEmpty()) return ShareSendOutcome.EmptyPayload

        val conn = messenger.connectionState.value
        if (!conn.isRunning) return ShareSendOutcome.BridgeOffline
        if (conn.peers.isEmpty()) return ShareSendOutcome.NoPeersConnected

        val itemId = UUID.randomUUID().toString()
        val peerLabel = conn.peers.joinToString(", ") { it.name }
        val now = timeProvider.nowMillis()

        if (parsed.url != null) {
            val action = linkActionOverride ?: settingsRepository.settings.first().linkAction
            messenger.broadcast(
                type = ShareWsHandler.TYPE_URL,
                payload = buildJsonObject {
                    put("item_id", itemId)
                    put("url", parsed.url)
                    parsed.title?.let { put("title", it) }
                    put("action", action.wireValue)
                },
            )
            sessionStore.addHistory(
                ShareHistoryEntry(
                    id = itemId,
                    kind = ShareItemKind.URL,
                    title = parsed.title ?: parsed.url,
                    targetLabel = peerLabel,
                    timestampMillis = now,
                    status = ShareDeliveryStatus.SENT,
                ),
            )
        } else {
            messenger.broadcast(
                type = ShareWsHandler.TYPE_TEXT,
                payload = buildJsonObject {
                    put("item_id", itemId)
                    put("text", parsed.rawText)
                    parsed.title?.let { put("title", it) }
                },
            )
            sessionStore.addHistory(
                ShareHistoryEntry(
                    id = itemId,
                    kind = ShareItemKind.TEXT,
                    title = parsed.rawText.take(120),
                    targetLabel = peerLabel,
                    timestampMillis = now,
                    status = ShareDeliveryStatus.SENT,
                ),
            )
        }

        return ShareSendOutcome.SentToPc(itemCount = 1, peerCount = conn.peers.size)
    }

    suspend fun sendUrisToPc(
        uris: List<Uri>,
        convertHeicOverride: Boolean? = null,
    ): ShareSendOutcome {
        if (uris.isEmpty()) return ShareSendOutcome.EmptyPayload

        val conn = messenger.connectionState.value
        if (!conn.isRunning) return ShareSendOutcome.BridgeOffline
        if (conn.peers.isEmpty()) return ShareSendOutcome.NoPeersConnected

        val convertHeic = convertHeicOverride ?: settingsRepository.settings.first().convertHeicToJpg
        val staged = prepareFiles(uris, convertHeic)
        if (staged.isEmpty()) return ShareSendOutcome.Failed("Could not read selected files")

        val peerLabel = conn.peers.joinToString(", ") { it.name }
        for (file in staged) {
            sessionStore.registerStagedFile(file)
            messenger.broadcast(
                type = ShareWsHandler.TYPE_FILE_READY,
                payload = buildJsonObject {
                    put("file_id", file.id)
                    put("name", file.displayName)
                    put("mime", file.mimeType)
                    put("size", file.sizeBytes)
                    put("download_path", "/api/share/files/${file.id}")
                    put("converted_from_heic", file.convertedFromHeic)
                },
            )
            sessionStore.addHistory(
                ShareHistoryEntry(
                    id = file.id,
                    kind = ShareItemKind.FILE,
                    title = file.displayName,
                    targetLabel = peerLabel,
                    sizeBytes = file.sizeBytes,
                    timestampMillis = timeProvider.nowMillis(),
                    status = ShareDeliveryStatus.SENT,
                    convertedFromHeic = file.convertedFromHeic,
                ),
            )
        }

        return ShareSendOutcome.SentToPc(
            itemCount = staged.size,
            peerCount = conn.peers.size,
            convertedHeicCount = staged.count { it.convertedFromHeic },
        )
    }

    suspend fun startGuestWebSession(
        uris: List<Uri>,
        convertHeicOverride: Boolean? = null,
        allowUploadOverride: Boolean? = null,
        ttlMinutesOverride: Int? = null,
    ): ShareSendOutcome {
        val settings = settingsRepository.settings.first()
        val convertHeic = convertHeicOverride ?: settings.convertHeicToJpg
        val allowUpload = allowUploadOverride ?: settings.guestAllowUpload
        val ttlMinutes = ttlMinutesOverride ?: settings.guestTtlMinutes

        val staged = if (uris.isNotEmpty()) prepareFiles(uris, convertHeic) else emptyList()
        if (uris.isNotEmpty() && staged.isEmpty()) {
            return ShareSendOutcome.Failed("Could not read selected files")
        }

        if (!messenger.connectionState.value.isRunning) {
            bridgeController.start()
        }

        val session = sessionStore.startGuestSession(
            files = staged,
            allowUpload = allowUpload,
            ttlMinutes = ttlMinutes,
        )

        for (file in staged) {
            sessionStore.addHistory(
                ShareHistoryEntry(
                    id = file.id,
                    kind = ShareItemKind.FILE,
                    title = file.displayName,
                    targetLabel = "Guest QR",
                    sizeBytes = file.sizeBytes,
                    timestampMillis = timeProvider.nowMillis(),
                    status = ShareDeliveryStatus.READY_FOR_GUEST,
                    convertedFromHeic = file.convertedFromHeic,
                ),
            )
        }

        return ShareSendOutcome.GuestSessionStarted(session)
    }

    fun closeGuestSession() {
        sessionStore.closeGuestSession()
    }

    private suspend fun prepareFiles(
        uris: List<Uri>,
        convertHeic: Boolean,
    ): List<StagedShareFile> = buildList {
        for (uri in uris) {
            val prepared = filePreparer.prepareUri(uri, convertHeicToJpg = convertHeic)
            if (prepared != null) add(prepared)
        }
    }
}
