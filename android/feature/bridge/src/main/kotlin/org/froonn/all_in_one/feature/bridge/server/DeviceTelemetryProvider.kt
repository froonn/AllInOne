package org.froonn.all_in_one.feature.bridge.server

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

data class BatteryTelemetry(
    val percent: Int,
    val isCharging: Boolean,
)

interface DeviceTelemetryProvider {
    fun readBattery(): BatteryTelemetry
}

class AndroidDeviceTelemetryProvider(
    private val context: Context,
) : DeviceTelemetryProvider {

    override fun readBattery(): BatteryTelemetry {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (intent == null) return BatteryTelemetry(percent = -1, isCharging = false)

        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val percent = if (level >= 0) (level * 100) / scale else -1

        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        return BatteryTelemetry(percent = percent, isCharging = isCharging)
    }
}
