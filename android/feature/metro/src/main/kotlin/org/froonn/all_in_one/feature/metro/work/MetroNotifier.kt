package org.froonn.all_in_one.feature.metro.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.froonn.all_in_one.feature.metro.R
import org.froonn.all_in_one.feature.metro.model.MetroCard
import org.froonn.all_in_one.feature.metro.model.MetroCardAlert

class MetroNotifier(
    private val context: Context,
) {
    fun notifyAlert(card: MetroCard, alert: MetroCardAlert) {
        if (alert is MetroCardAlert.None) return
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        ensureChannel()

        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(
                context,
                card.id.hashCode(),
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val body = when (alert) {
            is MetroCardAlert.LowTrips -> {
                val tripsText = context.resources.getQuantityString(
                    R.plurals.metro_trips_count,
                    alert.remainingTrips,
                    alert.remainingTrips,
                )
                val validPart = alert.validUntil?.let {
                    " · ${context.getString(R.string.metro_valid_until_short, it)}"
                }.orEmpty()
                context.getString(R.string.metro_notif_body, tripsText, validPart)
            }

            is MetroCardAlert.ExpiringSoon -> {
                if (alert.daysLeft == 0) {
                    context.getString(R.string.metro_notif_expiring_today, alert.validUntil)
                } else {
                    val daysText = context.resources.getQuantityString(
                        R.plurals.metro_days_count,
                        alert.daysLeft,
                        alert.daysLeft,
                    )
                    context.getString(R.string.metro_notif_expiring_days, daysText, alert.validUntil)
                }
            }

            is MetroCardAlert.Expired ->
                context.getString(R.string.metro_notif_expired, alert.validUntil)

            MetroCardAlert.None -> return
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(context.getString(R.string.metro_notif_title, card.name))
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .apply { if (contentIntent != null) setContentIntent(contentIntent) }
            .build()

        NotificationManagerCompat.from(context).notify(card.id.hashCode(), notification)
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.metro_notif_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.metro_notif_channel_desc)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "metro_alerts"
    }
}
