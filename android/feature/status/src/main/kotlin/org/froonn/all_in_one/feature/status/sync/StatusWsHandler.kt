package org.froonn.all_in_one.feature.status.sync

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.bridge.WsEnvelope
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.status.data.StatusRepository
import org.froonn.all_in_one.feature.status.domain.BatteryAlertEvaluator
import org.froonn.all_in_one.feature.status.model.LaptopGpuMode
import org.froonn.all_in_one.feature.status.model.LaptopPowerProfile
import org.froonn.all_in_one.feature.status.model.LaptopSystemPowerMode
import org.froonn.all_in_one.feature.status.model.LaptopTelemetry

data class PowerCommandAck(
    val kind: String,
    val value: String,
    val applied: Boolean,
    val cmdId: String? = null,
)

/**
 * Receives `status.telemetry` and `power.ack` packets pushed by the desktop daemon (`allinone-agent`)
 * over `WSS /ws`, caches the latest snapshot in [StatusRepository], emits power acknowledgements,
 * and triggers low-battery notifications with hysteresis.
 */
class StatusWsHandler(
    private val repository: StatusRepository,
    private val alertEvaluator: BatteryAlertEvaluator,
    private val notifier: StatusNotifier,
    private val timeProvider: TimeProvider,
) : BridgeWsHandler {

    private val _powerAcks = MutableSharedFlow<PowerCommandAck>(extraBufferCapacity = 16)
    val powerAcks: SharedFlow<PowerCommandAck> = _powerAcks.asSharedFlow()

    override val handledPrefixes: Set<String> = setOf("status.", "power.")

    override suspend fun onMessage(
        envelope: WsEnvelope,
        peer: ConnectedPeer,
        reply: suspend (WsEnvelope) -> Unit,
    ) {
        if (envelope.type == TYPE_POWER_ACK) {
            val p = envelope.payload
            val kind = p["kind"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
            val value = p["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val applied = p["applied"]?.jsonPrimitive?.booleanOrNull ?: false
            val cmdId = p["cmd_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            if (kind.isNotEmpty()) {
                _powerAcks.tryEmit(
                    PowerCommandAck(kind = kind, value = value, applied = applied, cmdId = cmdId),
                )
            }
            return
        }
        if (envelope.type != TYPE_TELEMETRY) return

        val p = envelope.payload
        val battery = p["battery_percent"]?.jsonPrimitive?.intOrNull?.coerceIn(0, 100) ?: return
        val isCharging = p["is_charging"]?.jsonPrimitive?.booleanOrNull ?: false
        val host = p["host"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: peer.name
        val platform = p["platform"]?.jsonPrimitive?.contentOrNull ?: peer.platform
        val cpuTempC = p["cpu_temp_c"]?.jsonPrimitive?.intOrNull
        val fanRpm = p["fan_rpm"]?.jsonPrimitive?.intOrNull
        val profile = LaptopPowerProfile.fromWire(p["power_profile"]?.jsonPrimitive?.contentOrNull)
        val systemMode = LaptopSystemPowerMode.fromWire(p["system_power_mode"]?.jsonPrimitive?.contentOrNull)
        val gpuMode = LaptopGpuMode.fromWire(p["gpu_mode"]?.jsonPrimitive?.contentOrNull)
        val chargeLimit = p["charge_limit_percent"]?.jsonPrimitive?.intOrNull
        val uptimeSec = p["uptime_sec"]?.jsonPrimitive?.longOrNull ?: 0L

        val telemetry = LaptopTelemetry(
            host = host,
            platform = platform,
            batteryPercent = battery,
            isCharging = isCharging,
            cpuTempC = cpuTempC,
            fanRpm = fanRpm,
            powerProfile = profile,
            systemPowerMode = systemMode,
            gpuMode = gpuMode,
            chargeLimitPercent = chargeLimit,
            uptimeSec = uptimeSec,
            updatedAtMillis = timeProvider.nowMillis(),
        )

        repository.saveLaptopTelemetry(telemetry)

        val settings = repository.state.first().settings
        if (settings.alertsEnabled &&
            alertEvaluator.shouldNotifyLaptopLow(
                batteryPercent = battery,
                isCharging = isCharging,
                thresholdPercent = settings.laptopLowBatteryThreshold,
            )
        ) {
            notifier.notifyLaptopLowBattery(host, battery)
        }
    }

    companion object {
        const val TYPE_TELEMETRY = "status.telemetry"
        const val TYPE_REQUEST = "status.request"
        const val TYPE_POWER_COMMAND = "power.command"
        const val TYPE_POWER_ACK = "power.ack"
    }
}
