package org.froonn.all_in_one.feature.clipboard.sync

/**
 * Thread-safe loop guard preventing incoming PC clipboard pushes from being immediately echoed
 * back to the PC when auto-push-on-resume or rapid manual sync triggers.
 */
class ClipboardLoopGuard {
    private val lock = Any()
    private var lastSyncedText: String? = null
    private var lastIncomingText: String? = null
    private var lastIncomingAtMillis: Long = 0L

    fun markIncomingApplied(text: String, nowMillis: Long) = synchronized(lock) {
        lastIncomingText = text
        lastIncomingAtMillis = nowMillis
        lastSyncedText = text
    }

    fun markOutgoingSent(text: String) = synchronized(lock) {
        lastSyncedText = text
    }

    /**
     * Returns true when [text] was either just applied from a desktop peer or matches the
     * last text already synchronized across devices.
     */
    fun shouldSkipAutoPush(text: String, nowMillis: Long, debounceMs: Long = DEFAULT_DEBOUNCE_MS): Boolean =
        synchronized(lock) {
            if (text == lastSyncedText) return true
            if (text == lastIncomingText && (nowMillis - lastIncomingAtMillis) in 0..debounceMs) {
                return true
            }
            false
        }

    fun lastKnownText(): String? = synchronized(lock) { lastSyncedText }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 3_000L
    }
}
