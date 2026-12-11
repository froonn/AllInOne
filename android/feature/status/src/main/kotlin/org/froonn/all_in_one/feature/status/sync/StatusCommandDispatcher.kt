package org.froonn.all_in_one.feature.status.sync

import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.common.AppError
import org.froonn.all_in_one.core.common.AppResult
import org.froonn.all_in_one.feature.status.data.StatusRepository
import org.froonn.all_in_one.feature.status.data.VpsApiClient
import org.froonn.all_in_one.feature.status.model.LaptopGpuMode
import org.froonn.all_in_one.feature.status.model.LaptopPowerProfile
import org.froonn.all_in_one.feature.status.model.LaptopSystemPowerMode
import org.froonn.all_in_one.feature.status.model.VpsStatusSnapshot

class StatusCommandDispatcher(
    private val messenger: BridgeMessenger,
    private val repository: StatusRepository,
    private val vpsApiClient: VpsApiClient,
) {

    suspend fun requestLaptopTelemetry(): Boolean {
        if (!isLaptopOnline()) return false
        messenger.broadcast(StatusWsHandler.TYPE_REQUEST, JsonObject(emptyMap()))
        return true
    }

    suspend fun setPowerProfile(profile: LaptopPowerProfile, cmdId: String? = null): Boolean {
        if (!isLaptopOnline()) return false
        val syncModes = repository.state.first().settings.syncPowerModes
        messenger.broadcast(
            type = StatusWsHandler.TYPE_POWER_COMMAND,
            payload = buildJsonObject {
                put("kind", "profile")
                put("value", profile.wireValue)
                put("sync_modes", syncModes)
                if (!cmdId.isNullOrBlank()) put("cmd_id", cmdId)
            },
        )
        return true
    }

    suspend fun setSystemPowerMode(mode: LaptopSystemPowerMode, cmdId: String? = null): Boolean {
        if (!isLaptopOnline()) return false
        val syncModes = repository.state.first().settings.syncPowerModes
        messenger.broadcast(
            type = StatusWsHandler.TYPE_POWER_COMMAND,
            payload = buildJsonObject {
                put("kind", "system_power_mode")
                put("value", mode.wireValue)
                put("sync_modes", syncModes)
                if (!cmdId.isNullOrBlank()) put("cmd_id", cmdId)
            },
        )
        return true
    }

    suspend fun setChargeLimit(limitPercent: Int, cmdId: String? = null): Boolean {
        if (limitPercent !in ALLOWED_CHARGE_LIMITS) return false
        if (!isLaptopOnline()) return false
        messenger.broadcast(
            type = StatusWsHandler.TYPE_POWER_COMMAND,
            payload = buildJsonObject {
                put("kind", "charge_limit")
                put("value", limitPercent)
                if (!cmdId.isNullOrBlank()) put("cmd_id", cmdId)
            },
        )
        return true
    }

    suspend fun setGpuMode(mode: LaptopGpuMode, cmdId: String? = null): Boolean {
        if (!isLaptopOnline()) return false
        messenger.broadcast(
            type = StatusWsHandler.TYPE_POWER_COMMAND,
            payload = buildJsonObject {
                put("kind", "gpu_mode")
                put("value", mode.wireValue)
                if (!cmdId.isNullOrBlank()) put("cmd_id", cmdId)
            },
        )
        return true
    }

    suspend fun refreshVpsStatus(): AppResult<VpsStatusSnapshot> {
        val settings = repository.state.first().settings
        if (settings.vpsEndpointUrl.isBlank()) {
            return AppResult.Failure(AppError.Validation("VPS URL is not configured"))
        }
        val result = vpsApiClient.fetchStatus(settings.vpsEndpointUrl, settings.vpsBearerToken)
        if (result is AppResult.Success) {
            repository.saveVpsStatus(result.value)
        }
        return result
    }

    suspend fun restartVpsService(serviceName: String): AppResult<Unit> {
        val storage = repository.state.first()
        val settings = storage.settings
        val allowed = storage.cachedVps?.services?.map { it.name }?.toSet().orEmpty()
        if (serviceName !in allowed) {
            return AppResult.Failure(AppError.Validation("Service is not in the VPS whitelist"))
        }
        return vpsApiClient.restartService(settings.vpsEndpointUrl, settings.vpsBearerToken, serviceName)
    }

    private fun isLaptopOnline(): Boolean {
        val conn = messenger.connectionState.value
        return conn.isRunning && conn.peers.isNotEmpty()
    }

    companion object {
        val ALLOWED_CHARGE_LIMITS = setOf(60, 80, 100)
    }
}
