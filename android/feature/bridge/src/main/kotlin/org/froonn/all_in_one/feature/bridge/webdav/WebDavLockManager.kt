package org.froonn.all_in_one.feature.bridge.webdav

import java.util.UUID
import org.froonn.all_in_one.core.common.TimeProvider

data class WebDavLock(
    val token: String,
    val relativePath: String,
    val scope: String,
    val type: String,
    val depth: String,
    val owner: String?,
    val timeoutSeconds: Long,
    val expiresAtMillis: Long,
)

/**
 * In-memory RFC 4918 WebDAV lock table (`opaquelocktoken:...` with TTL).
 * Essential for macOS Finder / `mount_webdav`, which otherwise mounts WebDAV volumes read-only.
 */
class WebDavLockManager(
    private val timeProvider: TimeProvider,
) {
    private val lock = Any()
    private val locksByToken = LinkedHashMap<String, WebDavLock>()

    fun acquire(
        relativePath: String,
        depth: String = "0",
        scope: String = "exclusive",
        type: String = "write",
        owner: String? = null,
        requestedTimeoutHeader: String? = null,
    ): WebDavLock = synchronized(lock) {
        val now = timeProvider.nowMillis()
        pruneExpiredLocked(now)

        val timeoutSec = parseTimeoutSeconds(requestedTimeoutHeader)
        val token = "opaquelocktoken:${UUID.randomUUID()}"
        val entry = WebDavLock(
            token = token,
            relativePath = relativePath,
            scope = if (scope.equals("shared", ignoreCase = true)) "shared" else "exclusive",
            type = if (type.isNotBlank()) type.lowercase() else "write",
            depth = if (depth == "0" || depth.equals("infinity", ignoreCase = true)) depth else "0",
            owner = owner?.takeIf { it.isNotBlank() },
            timeoutSeconds = timeoutSec,
            expiresAtMillis = now + timeoutSec * 1_000L,
        )
        locksByToken[token] = entry
        entry
    }

    fun refresh(
        tokenHeaderOrIf: String,
        requestedTimeoutHeader: String? = null,
    ): WebDavLock? = synchronized(lock) {
        val now = timeProvider.nowMillis()
        pruneExpiredLocked(now)

        val token = extractToken(tokenHeaderOrIf) ?: return null
        val existing = locksByToken[token] ?: return null
        val timeoutSec = parseTimeoutSeconds(requestedTimeoutHeader)
        val refreshed = existing.copy(
            timeoutSeconds = timeoutSec,
            expiresAtMillis = now + timeoutSec * 1_000L,
        )
        locksByToken[token] = refreshed
        refreshed
    }

    fun unlock(tokenHeader: String): Boolean = synchronized(lock) {
        val now = timeProvider.nowMillis()
        pruneExpiredLocked(now)

        val token = extractToken(tokenHeader) ?: return false
        locksByToken.remove(token) != null
    }

    fun getLocksForPath(relativePath: String): List<WebDavLock> = synchronized(lock) {
        val now = timeProvider.nowMillis()
        pruneExpiredLocked(now)
        locksByToken.values.filter { it.relativePath == relativePath }
    }

    fun removeLocksUnder(relativePath: String) = synchronized(lock) {
        val prefix = if (relativePath.isEmpty()) "" else "$relativePath/"
        val iterator = locksByToken.values.iterator()
        while (iterator.hasNext()) {
            val current = iterator.next()
            if (relativePath.isEmpty() || current.relativePath == relativePath || current.relativePath.startsWith(prefix)) {
                iterator.remove()
            }
        }
    }

    fun moveLocks(sourcePath: String, destPath: String) = synchronized(lock) {
        val prefix = "$sourcePath/"
        val updated = LinkedHashMap<String, WebDavLock>(locksByToken.size)
        for ((token, entry) in locksByToken) {
            val mapped = when {
                entry.relativePath == sourcePath -> entry.copy(relativePath = destPath)
                entry.relativePath.startsWith(prefix) -> {
                    val suffix = entry.relativePath.removePrefix(sourcePath)
                    entry.copy(relativePath = destPath + suffix)
                }
                else -> entry
            }
            updated[token] = mapped
        }
        locksByToken.clear()
        locksByToken.putAll(updated)
    }

    private fun pruneExpiredLocked(nowMillis: Long) {
        val iterator = locksByToken.values.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().expiresAtMillis <= nowMillis) {
                iterator.remove()
            }
        }
    }

    companion object {
        private const val DEFAULT_TIMEOUT_SECONDS = 1_800L // 30 minutes
        private const val MIN_TIMEOUT_SECONDS = 30L
        private const val MAX_TIMEOUT_SECONDS = 86_400L // 24 hours

        private val TOKEN_REGEX = Regex("opaquelocktoken:[A-Za-z0-9._:-]+")
        private val SECOND_TIMEOUT_REGEX = Regex("Second-(\\d+)", RegexOption.IGNORE_CASE)

        fun extractToken(rawHeader: String?): String? {
            if (rawHeader.isNullOrBlank()) return null
            return TOKEN_REGEX.find(rawHeader)?.value
        }

        fun parseTimeoutSeconds(timeoutHeader: String?): Long {
            if (timeoutHeader.isNullOrBlank()) return DEFAULT_TIMEOUT_SECONDS
            val match = SECOND_TIMEOUT_REGEX.find(timeoutHeader)
            val parsed = match?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return DEFAULT_TIMEOUT_SECONDS
            return parsed.coerceIn(MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS)
        }
    }
}
