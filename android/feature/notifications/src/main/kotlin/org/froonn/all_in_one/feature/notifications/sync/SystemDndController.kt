package org.froonn.all_in_one.feature.notifications.sync

import android.app.NotificationManager
import android.content.Context

interface SystemDndController {
    fun hasPolicyAccess(): Boolean
    fun isDndEnabled(): Boolean
    fun setDndEnabled(enabled: Boolean): Boolean
}

class AndroidSystemDndController(
    private val context: Context,
) : SystemDndController {

    private val notificationManager: NotificationManager?
        get() = context.getSystemService(NotificationManager::class.java)

    override fun hasPolicyAccess(): Boolean =
        notificationManager?.isNotificationPolicyAccessGranted == true

    override fun isDndEnabled(): Boolean {
        val filter = notificationManager?.currentInterruptionFilter
            ?: return false
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    override fun setDndEnabled(enabled: Boolean): Boolean {
        val manager = notificationManager ?: return false
        if (!manager.isNotificationPolicyAccessGranted) return false
        val targetFilter = if (enabled) {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY
        } else {
            NotificationManager.INTERRUPTION_FILTER_ALL
        }
        return runCatching {
            manager.setInterruptionFilter(targetFilter)
            true
        }.getOrDefault(false)
    }
}
