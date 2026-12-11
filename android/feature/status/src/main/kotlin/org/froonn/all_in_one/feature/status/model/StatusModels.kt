package org.froonn.all_in_one.feature.status.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class LaptopPowerProfile(val wireValue: String) {
    QUIET("Quiet"),
    BALANCED("Balanced"),
    PERFORMANCE("Performance"),
    ;

    fun next(): LaptopPowerProfile = when (this) {
        QUIET -> BALANCED
        BALANCED -> PERFORMANCE
        PERFORMANCE -> QUIET
    }

    fun toSystemPowerMode(): LaptopSystemPowerMode = when (this) {
        QUIET -> LaptopSystemPowerMode.POWER_SAVER
        BALANCED -> LaptopSystemPowerMode.BALANCED
        PERFORMANCE -> LaptopSystemPowerMode.PERFORMANCE
    }

    companion object {
        fun fromWire(raw: String?): LaptopPowerProfile? =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
    }
}

@Serializable
enum class LaptopSystemPowerMode(val wireValue: String) {
    POWER_SAVER("power-saver"),
    BALANCED("balanced"),
    PERFORMANCE("performance"),
    ;

    fun toPowerProfile(): LaptopPowerProfile = when (this) {
        POWER_SAVER -> LaptopPowerProfile.QUIET
        BALANCED -> LaptopPowerProfile.BALANCED
        PERFORMANCE -> LaptopPowerProfile.PERFORMANCE
    }

    companion object {
        fun fromWire(raw: String?): LaptopSystemPowerMode? =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
    }
}

@Serializable
enum class LaptopGpuMode(val wireValue: String) {
    INTEGRATED("Integrated"),
    HYBRID("Hybrid"),
    ;

    companion object {
        fun fromWire(raw: String?): LaptopGpuMode? =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
    }
}

@Serializable
data class LaptopTelemetry(
    val host: String = "Laptop",
    val platform: String = "linux",
    val batteryPercent: Int = 0,
    val isCharging: Boolean = false,
    val cpuTempC: Int? = null,
    val fanRpm: Int? = null,
    val powerProfile: LaptopPowerProfile? = null,
    val systemPowerMode: LaptopSystemPowerMode? = null,
    val gpuMode: LaptopGpuMode? = null,
    val chargeLimitPercent: Int? = null,
    val uptimeSec: Long = 0L,
    val updatedAtMillis: Long = 0L,
)

@Serializable
data class VpsServiceStatus(
    val name: String,
    val active: Boolean,
)

@Serializable
data class VpsStatusSnapshot(
    val host: String = "VPS",
    @SerialName("wg_up")
    val wgUp: Boolean = false,
    @SerialName("uptime_sec")
    val uptimeSec: Long = 0L,
    @SerialName("load_1m")
    val load1m: Double = 0.0,
    @SerialName("disk_used_percent")
    val diskUsedPercent: Int = 0,
    @SerialName("ram_used_percent")
    val ramUsedPercent: Int = 0,
    val services: List<VpsServiceStatus> = emptyList(),
    val updatedAtMillis: Long = 0L,
)

@Serializable
data class StatusSettings(
    val syncPowerModes: Boolean = true,
    val alertsEnabled: Boolean = true,
    val laptopLowBatteryThreshold: Int = 20,
    val phoneHighBatteryThreshold: Int = 80,
    val vpsEndpointUrl: String = "",
    val vpsBearerToken: String = "",
)

@Serializable
data class StatusStorageState(
    val settings: StatusSettings = StatusSettings(),
    val cachedLaptop: LaptopTelemetry? = null,
    val cachedVps: VpsStatusSnapshot? = null,
)

fun formatCompactUptime(uptimeSec: Long): String {
    val safe = uptimeSec.coerceAtLeast(0L)
    val days = safe / 86_400L
    val hours = (safe % 86_400L) / 3_600L
    val minutes = (safe % 3_600L) / 60L
    return when {
        days > 0L -> "${days}d ${hours}h"
        hours > 0L -> "${hours}h ${minutes}m"
        else -> "${minutes}m"
    }
}
