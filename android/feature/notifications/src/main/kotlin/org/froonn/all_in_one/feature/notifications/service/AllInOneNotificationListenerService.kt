package org.froonn.all_in_one.feature.notifications.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.froonn.all_in_one.feature.notifications.domain.CallNotificationClassifier
import org.froonn.all_in_one.feature.notifications.domain.OtpCodeExtractor
import org.froonn.all_in_one.feature.notifications.model.CallEventState
import org.froonn.all_in_one.feature.notifications.model.ClassifiedCall
import org.froonn.all_in_one.feature.notifications.sync.NotificationsBridgeDispatcher
import org.froonn.all_in_one.feature.notifications.sync.SystemDndController
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Listens for:
 * 1. Incoming/ongoing calls (native dialer + Telegram/WhatsApp/Viber/Signal) + optional [TelephonyCallback].
 * 2. Incoming SMS and banking/service notifications containing 2FA/OTP codes.
 * 3. Local Android Do Not Disturb (interruption filter) changes for bidirectional DND sync.
 */
class AllInOneNotificationListenerService : NotificationListenerService(), KoinComponent {

    private val dispatcher: NotificationsBridgeDispatcher by inject()
    private val dndController: SystemDndController by inject()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeCallNotifications = ConcurrentHashMap<String, ClassifiedCall>()

    private var dndReceiverRegistered = false
    private var telephonyCallback: TelephonyCallback? = null

    private val dndBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED) return
            val enabled = dndController.isDndEnabled()
            serviceScope.launch {
                dispatcher.dispatchLocalDndChange(enabled)
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        registerDndReceiver()
        registerTelephonyCallbackIfPermitted()
    }

    override fun onListenerDisconnected() {
        unregisterDndReceiver()
        unregisterTelephonyCallback()
        activeCallNotifications.clear()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        unregisterDndReceiver()
        unregisterTelephonyCallback()
        activeCallNotifications.clear()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName) return
        val notification = sbn.notification ?: return
        val extras = notification.extras

        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val text = bigText ?: extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()

        // 1. Check if this is an incoming or ongoing call notification
        val classifiedCall = CallNotificationClassifier.classifyPosted(
            key = sbn.key,
            packageName = sbn.packageName,
            category = notification.category,
            title = title,
            text = text,
            isOngoing = sbn.isOngoing,
        )
        if (classifiedCall != null) {
            val previous = activeCallNotifications[sbn.key]
            if (previous == null || previous.state != classifiedCall.state) {
                activeCallNotifications[sbn.key] = classifiedCall
                serviceScope.launch {
                    dispatcher.dispatchCallEvent(
                        state = classifiedCall.state,
                        caller = classifiedCall.caller,
                        appName = classifiedCall.appName,
                    )
                }
            }
            return
        }

        // 2. Check for 2FA / OTP one-time verification code
        val otpMatch = OtpCodeExtractor.extract(
            packageName = sbn.packageName,
            title = title,
            text = text,
        )
        if (otpMatch != null) {
            serviceScope.launch {
                dispatcher.dispatchOtpMatch(otpMatch)
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val ended = activeCallNotifications.remove(sbn.key) ?: return
        serviceScope.launch {
            dispatcher.dispatchCallEvent(
                state = CallEventState.ENDED,
                caller = ended.caller,
                appName = ended.appName,
            )
        }
    }

    private fun registerDndReceiver() {
        if (dndReceiverRegistered) return
        val filter = IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        ContextCompat.registerReceiver(
            this,
            dndBroadcastReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        dndReceiverRegistered = true
    }

    private fun unregisterDndReceiver() {
        if (!dndReceiverRegistered) return
        runCatching { unregisterReceiver(dndBroadcastReceiver) }
        dndReceiverRegistered = false
    }

    private fun registerTelephonyCallbackIfPermitted() {
        if (telephonyCallback != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val telephony = getSystemService(TelephonyManager::class.java) ?: return
        val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            private var lastState: Int = TelephonyManager.CALL_STATE_IDLE

            override fun onCallStateChanged(state: Int) {
                if (state == lastState) return
                val mapped = when (state) {
                    TelephonyManager.CALL_STATE_RINGING -> CallEventState.RINGING
                    TelephonyManager.CALL_STATE_OFFHOOK -> CallEventState.ANSWERED
                    TelephonyManager.CALL_STATE_IDLE -> {
                        if (lastState != TelephonyManager.CALL_STATE_IDLE) CallEventState.ENDED else null
                    }
                    else -> null
                }
                lastState = state
                if (mapped != null) {
                    serviceScope.launch {
                        dispatcher.dispatchCallEvent(
                            state = mapped,
                            caller = "Phone call",
                            appName = "Phone",
                        )
                    }
                }
            }
        }

        runCatching {
            telephony.registerTelephonyCallback(mainExecutor, callback)
            telephonyCallback = callback
        }
    }

    private fun unregisterTelephonyCallback() {
        val callback = telephonyCallback ?: return
        val telephony = getSystemService(TelephonyManager::class.java)
        runCatching { telephony?.unregisterTelephonyCallback(callback) }
        telephonyCallback = null
    }
}
