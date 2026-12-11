package org.froonn.all_in_one.feature.share.data

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.share.model.GuestShareSession
import org.froonn.all_in_one.feature.share.model.ShareDeliveryStatus
import org.froonn.all_in_one.feature.share.model.ShareHistoryEntry
import org.froonn.all_in_one.feature.share.model.StagedShareFile

/**
 * Thread-safe in-memory coordinator for staged files awaiting PC download, active one-time
 * guest web-drop sessions, and recent share history.
 */
class ShareSessionStore(
    private val timeProvider: TimeProvider,
) {
    private val secureRandom = SecureRandom()
    private val stagedFiles = ConcurrentHashMap<String, StagedShareFile>()

    private val _guestSession = MutableStateFlow<GuestShareSession?>(null)
    val guestSession: StateFlow<GuestShareSession?> = _guestSession.asStateFlow()

    private val _history = MutableStateFlow<List<ShareHistoryEntry>>(emptyList())
    val history: StateFlow<List<ShareHistoryEntry>> = _history.asStateFlow()

    fun registerStagedFile(file: StagedShareFile) {
        pruneExpired()
        stagedFiles[file.id] = file
    }

    fun getStagedFile(fileId: String): StagedShareFile? {
        pruneExpired()
        val entry = stagedFiles[fileId] ?: return null
        return if (entry.file.exists()) entry else null
    }

    fun startGuestSession(
        files: List<StagedShareFile>,
        allowUpload: Boolean,
        ttlMinutes: Int,
    ): GuestShareSession {
        pruneExpired()
        files.forEach { stagedFiles[it.id] = it }

        val now = timeProvider.nowMillis()
        val session = GuestShareSession(
            token = generateSecureToken(),
            files = files,
            allowUpload = allowUpload,
            createdAtMillis = now,
            expiresAtMillis = now + ttlMinutes.coerceIn(1, 120) * 60_000L,
        )
        _guestSession.value = session
        return session
    }

    fun resolveValidGuestSession(candidateToken: String?): GuestShareSession? {
        if (candidateToken.isNullOrBlank()) return null
        val active = _guestSession.value ?: return null
        val now = timeProvider.nowMillis()
        if (active.isExpired(now)) {
            closeGuestSession()
            return null
        }
        val matches = MessageDigest.isEqual(
            active.token.toByteArray(Charsets.UTF_8),
            candidateToken.toByteArray(Charsets.UTF_8),
        )
        return if (matches) active else null
    }

    fun recordGuestDownload(token: String) {
        _guestSession.update { current ->
            if (current != null && current.token == token) {
                current.copy(downloadCount = current.downloadCount + 1)
            } else {
                current
            }
        }
    }

    fun recordGuestUpload(token: String) {
        _guestSession.update { current ->
            if (current != null && current.token == token) {
                current.copy(uploadCount = current.uploadCount + 1)
            } else {
                current
            }
        }
    }

    fun closeGuestSession() {
        val previous = _guestSession.getAndUpdate { null } ?: return
        // Clean up staged files exclusive to this guest session if older than grace period
        for (file in previous.files) {
            stagedFiles.remove(file.id)
            runCatching { file.file.parentFile?.deleteRecursively() }
        }
    }

    fun addHistory(entry: ShareHistoryEntry) {
        _history.update { current ->
            (listOf(entry) + current).take(MAX_HISTORY_ITEMS)
        }
    }

    fun markHistoryDelivered(fileId: String) {
        _history.update { list ->
            list.map { item ->
                if (item.id == fileId) item.copy(status = ShareDeliveryStatus.DELIVERED) else item
            }
        }
    }

    fun clearHistory() {
        _history.value = emptyList()
    }

    fun pruneExpired() {
        val now = timeProvider.nowMillis()
        val activeGuest = _guestSession.value
        if (activeGuest != null && activeGuest.isExpired(now)) {
            closeGuestSession()
        }
        val guestFileIds = _guestSession.value?.files?.map { it.id }?.toSet().orEmpty()
        val iterator = stagedFiles.entries.iterator()
        while (iterator.hasNext()) {
            val (id, staged) = iterator.next()
            if (id !in guestFileIds && (now - staged.createdAtMillis) > STAGED_FILE_TTL_MILLIS) {
                iterator.remove()
                runCatching { staged.file.parentFile?.deleteRecursively() }
            }
        }
    }

    private fun generateSecureToken(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val MAX_HISTORY_ITEMS = 30
        private const val STAGED_FILE_TTL_MILLIS = 60 * 60 * 1_000L // 1 hour
    }
}
