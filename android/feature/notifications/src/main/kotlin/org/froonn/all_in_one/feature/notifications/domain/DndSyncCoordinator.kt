package org.froonn.all_in_one.feature.notifications.domain

/**
 * Prevents feedback loops when synchronizing Do Not Disturb (DND) bidirectionally between
 * Galaxy S24 and desktop companions (Fedora GNOME / macOS) using `source_device`, timestamps,
 * and a 2-second debounce window.
 */
class DndSyncCoordinator(
    private val localDeviceId: String = LOCAL_DEVICE_ID,
    private val debounceWindowMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
) {
    private val lock = Any()
    private var lastRemoteAppliedState: Boolean? = null
    private var lastRemoteAppliedAtMillis: Long = 0L
    private var lastRemoteTimestampMillis: Long = 0L
    private var lastBroadcastState: Boolean? = null
    private var lastBroadcastAtMillis: Long = 0L

    /**
     * Evaluates an incoming `dnd.state` event from a desktop peer.
     * Returns true if the local Android DND state should be updated.
     */
    fun shouldApplyRemote(
        enabled: Boolean,
        sourceDevice: String,
        remoteTimestampMillis: Long,
        nowMillis: Long,
    ): Boolean = synchronized(lock) {
        if (sourceDevice.equals(localDeviceId, ignoreCase = true)) {
            return false
        }
        if (remoteTimestampMillis > 0L && remoteTimestampMillis < lastRemoteTimestampMillis) {
            return false
        }
        lastRemoteTimestampMillis = maxOf(lastRemoteTimestampMillis, remoteTimestampMillis)
        lastRemoteAppliedState = enabled
        lastRemoteAppliedAtMillis = nowMillis
        lastBroadcastState = enabled
        lastBroadcastAtMillis = nowMillis
        true
    }

    /**
     * Evaluates a local Android DND state change (from One UI Quick Settings or manual toggle).
     * Returns true if `dnd.state` should be broadcast to connected PCs.
     */
    fun shouldBroadcastLocalChange(
        enabled: Boolean,
        nowMillis: Long,
    ): Boolean = synchronized(lock) {
        // Suppress immediate echo of a DND state that was just applied from a desktop peer
        if (lastRemoteAppliedState == enabled && (nowMillis - lastRemoteAppliedAtMillis) in 0..debounceWindowMillis) {
            return false
        }
        // Suppress duplicate bursts for the same state within debounce window
        if (lastBroadcastState == enabled && (nowMillis - lastBroadcastAtMillis) in 0..debounceWindowMillis) {
            return false
        }
        lastBroadcastState = enabled
        lastBroadcastAtMillis = nowMillis
        true
    }

    companion object {
        const val LOCAL_DEVICE_ID = "s24"
        const val DEFAULT_DEBOUNCE_MILLIS = 2_000L
    }
}
