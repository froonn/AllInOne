package org.froonn.all_in_one.feature.bridge.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.froonn.all_in_one.feature.bridge.R
import org.froonn.all_in_one.feature.bridge.crypto.TlsIdentityManager
import org.froonn.all_in_one.feature.bridge.data.BridgeSettingsRepository
import org.froonn.all_in_one.feature.bridge.server.BridgeServer
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class BridgeForegroundService : Service(), KoinComponent {

    private val bridgeServer: BridgeServer by inject()
    private val settingsRepository: BridgeSettingsRepository by inject()
    private val identityManager: TlsIdentityManager by inject()
    private val nsdAdvertiser: BridgeNsdAdvertiser by inject()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wifiLock: WifiManager.WifiLock? = null
    private var stateObserverJob: Job? = null
    private var settingsObserverJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopBridgeAndSelf()
                return START_NOT_STICKY
            }

            ACTION_RESTART -> {
                val state = bridgeServer.connectionState.value
                if (!ensureForeground(port = state.port, peers = 0, webDavEnabled = state.webDavEnabled)) {
                    stopBridgeAndSelf()
                    return START_NOT_STICKY
                }
                serviceScope.launch {
                    bridgeServer.stop()
                    startBridgeInternal()
                }
            }

            else -> {
                val state = bridgeServer.connectionState.value
                if (!ensureForeground(port = state.port, peers = 0, webDavEnabled = state.webDavEnabled)) {
                    stopBridgeAndSelf()
                    return START_NOT_STICKY
                }
                serviceScope.launch {
                    startBridgeInternal()
                }
            }
        }
        return START_STICKY
    }

    private suspend fun startBridgeInternal() {
        val settings = settingsRepository.settings.first()
        val identity = identityManager.getOrCreateIdentity()

        acquireWifiLock()
        runCatching {
            bridgeServer.start(settings)
            nsdAdvertiser.register(
                port = settings.port,
                deviceName = settings.deviceName,
                certSha256Prefix = identity.certSha256Hex,
            )
            observeLiveState()
            requestTileRefresh()
        }.onFailure {
            stopBridgeAndSelf()
        }
    }

    private fun observeLiveState() {
        settingsObserverJob?.cancel()
        settingsObserverJob = serviceScope.launch {
            settingsRepository.settings.collect { settings ->
                bridgeServer.updateSettings(settings)
            }
        }

        stateObserverJob?.cancel()
        stateObserverJob = serviceScope.launch {
            bridgeServer.connectionState.collect { state ->
                if (state.isRunning) {
                    val notification = buildNotification(
                        port = state.port,
                        connectedPeers = state.peers.size,
                        webDavEnabled = state.webDavEnabled,
                    )
                    getSystemService(NotificationManager::class.java)
                        ?.notify(NOTIFICATION_ID, notification)
                }
                requestTileRefresh()
            }
        }
    }

    private fun stopBridgeAndSelf() {
        stateObserverJob?.cancel()
        settingsObserverJob?.cancel()
        nsdAdvertiser.unregister()
        bridgeServer.stop()
        releaseWifiLock()
        requestTileRefresh()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service timeout reached (startId=$startId, fgsType=$fgsType); stopping bridge")
        stopBridgeAndSelf()
    }

    override fun onDestroy() {
        nsdAdvertiser.unregister()
        bridgeServer.stop()
        releaseWifiLock()
        requestTileRefresh()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureForeground(port: Int, peers: Int, webDavEnabled: Boolean): Boolean {
        ensureNotificationChannel()
        val notification = buildNotification(port, peers, webDavEnabled)
        return try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
            true
        } catch (e: ForegroundServiceStartNotAllowedException) {
            Log.w(TAG, "Unable to enter foreground for bridge service", e)
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing permission to enter foreground for bridge service", e)
            false
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.bridge_notif_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.bridge_notif_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(
        port: Int,
        connectedPeers: Int,
        webDavEnabled: Boolean,
    ): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val stopIntent = Intent(this, BridgeForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val contentText = if (webDavEnabled) {
            getString(R.string.bridge_notif_text_webdav, port, connectedPeers)
        } else {
            getString(R.string.bridge_notif_text, port, connectedPeers)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bridge_tile)
            .setContentTitle(getString(R.string.bridge_notif_title))
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, getString(R.string.bridge_notif_stop), stopPendingIntent)
            .apply { if (contentIntent != null) setContentIntent(contentIntent) }
            .build()
    }

    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        val wifiManager = applicationContext.getSystemService(WifiManager::class.java) ?: return
        wifiLock = wifiManager.createWifiLock(
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
            "AllInOne:BridgeWifiLock",
        ).apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
    }

    private fun releaseWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
    }

    private fun requestTileRefresh() {
        runCatching {
            TileService.requestListeningState(
                this,
                ComponentName(this, BridgeTileService::class.java),
            )
        }
    }

    companion object {
        const val ACTION_START = "org.froonn.all_in_one.bridge.START"
        const val ACTION_STOP = "org.froonn.all_in_one.bridge.STOP"
        const val ACTION_RESTART = "org.froonn.all_in_one.bridge.RESTART"

        private const val TAG = "BridgeForegroundService"
        private const val CHANNEL_ID = "bridge_service"
        private const val NOTIFICATION_ID = 2001

        fun startIntent(context: Context): Intent =
            Intent(context, BridgeForegroundService::class.java).apply { action = ACTION_START }

        fun stopIntent(context: Context): Intent =
            Intent(context, BridgeForegroundService::class.java).apply { action = ACTION_STOP }

        fun restartIntent(context: Context): Intent =
            Intent(context, BridgeForegroundService::class.java).apply { action = ACTION_RESTART }
    }
}
