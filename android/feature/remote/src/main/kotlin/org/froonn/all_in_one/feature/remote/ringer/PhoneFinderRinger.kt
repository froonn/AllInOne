package org.froonn.all_in_one.feature.remote.ringer

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.VibrationEffect
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.froonn.all_in_one.feature.remote.R
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

interface PhoneFinderRinger {
    val isRinging: StateFlow<Boolean>

    fun startRinging(durationSec: Int = DEFAULT_DURATION_SEC): Boolean
    fun stopRinging()

    companion object {
        const val DEFAULT_DURATION_SEC = 30
        const val MIN_DURATION_SEC = 5
        const val MAX_DURATION_SEC = 120
    }
}

class FindPhoneStopReceiver : BroadcastReceiver(), KoinComponent {
    private val ringer: PhoneFinderRinger by inject()

    override fun onReceive(context: Context?, intent: Intent?) {
        ringer.stopRinging()
    }
}

/**
 * Rings Galaxy S24 loudly over the alarm stream (`USAGE_ALARM`), bypassing silent/vibrate mode,
 * vibrates in a repeating pattern, posts a notification with a one-tap Stop button, and restores
 * the original alarm volume when stopped or timed out.
 */
class AndroidPhoneFinderRinger(
    private val context: Context,
) : PhoneFinderRinger {

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _isRinging = MutableStateFlow(false)
    override val isRinging: StateFlow<Boolean> = _isRinging.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var autoStopJob: Job? = null
    private var savedAlarmVolume: Int? = null

    override fun startRinging(durationSec: Int): Boolean = synchronized(lock) {
        val clampedDuration = durationSec.coerceIn(
            PhoneFinderRinger.MIN_DURATION_SEC,
            PhoneFinderRinger.MAX_DURATION_SEC,
        )

        stopInternalLocked()

        val audioManager = context.getSystemService(AudioManager::class.java)
        if (audioManager != null) {
            val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            savedAlarmVolume = currentVol
            val targetVol = (maxVol * 0.85f).toInt().coerceAtLeast(1).coerceAtMost(maxVol)
            runCatching {
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM, targetVol, 0)
            }
        }

        val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)

        if (alarmUri != null) {
            runCatching {
                val player = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    setDataSource(context, alarmUri)
                    isLooping = true
                    prepare()
                    start()
                }
                mediaPlayer = player
            }
        }

        startVibration()
        showRingingNotification()
        _isRinging.value = true

        autoStopJob = scope.launch {
            delay(clampedDuration * 1_000L)
            stopRinging()
        }

        true
    }

    override fun stopRinging() {
        synchronized(lock) {
            stopInternalLocked()
        }
    }

    private fun stopInternalLocked() {
        autoStopJob?.cancel()
        autoStopJob = null

        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null

        stopVibration()
        cancelNotification()

        savedAlarmVolume?.let { previous ->
            val audioManager = context.getSystemService(AudioManager::class.java)
            runCatching {
                audioManager?.setStreamVolume(AudioManager.STREAM_ALARM, previous, 0)
            }
        }
        savedAlarmVolume = null
        _isRinging.value = false
    }

    private fun startVibration() {
        val vibratorManager = context.getSystemService(VibratorManager::class.java) ?: return
        val vibrator = vibratorManager.defaultVibrator
        val pattern = longArrayOf(0L, 600L, 400L, 600L, 400L)
        runCatching {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0))
        }
    }

    private fun stopVibration() {
        val vibratorManager = context.getSystemService(VibratorManager::class.java) ?: return
        runCatching { vibratorManager.defaultVibrator.cancel() }
    }

    private fun showRingingNotification() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.remote_find_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            )
            manager.createNotificationChannel(channel)
        }

        val stopIntent = Intent(context, FindPhoneStopReceiver::class.java)
        val stopPending = PendingIntent.getBroadcast(
            context,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(context.getString(R.string.remote_find_notif_title))
            .setContentText(context.getString(R.string.remote_find_notif_body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .addAction(0, context.getString(R.string.remote_find_stop_btn), stopPending)
            .setContentIntent(stopPending)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun cancelNotification() {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
    }

    companion object {
        private const val CHANNEL_ID = "find_phone_alarm"
        private const val NOTIFICATION_ID = 3001
    }
}
