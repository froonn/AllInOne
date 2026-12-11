package org.froonn.all_in_one.feature.status.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.froonn.all_in_one.feature.status.R

interface StatusNotifier {
    fun notifyLaptopLowBattery(host: String, percent: Int)
}

class AndroidStatusNotifier(
    private val context: Context,
) : StatusNotifier {

    override fun notifyLaptopLowBattery(host: String, percent: Int) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.status_notif_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            )
            manager.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_status_tile)
            .setContentTitle(context.getString(R.string.status_notif_laptop_low_title, host))
            .setContentText(context.getString(R.string.status_notif_laptop_low_body, percent))
            .setAutoCancel(true)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "status_alerts"
        private const val NOTIFICATION_ID = 4001
    }
}
