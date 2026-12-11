package org.froonn.all_in_one.feature.status

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.bridge.BridgeTransport
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.bridge.WsEnvelope
import org.froonn.all_in_one.core.common.AppResult
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.status.data.StatusRepository
import org.froonn.all_in_one.feature.status.data.VpsApiClient
import org.froonn.all_in_one.feature.status.data.VpsServiceNameValidator
import org.froonn.all_in_one.feature.status.domain.BatteryAlertEvaluator
import org.froonn.all_in_one.feature.status.model.LaptopGpuMode
import org.froonn.all_in_one.feature.status.model.LaptopPowerProfile
import org.froonn.all_in_one.feature.status.model.LaptopSystemPowerMode
import org.froonn.all_in_one.feature.status.model.LaptopTelemetry
import org.froonn.all_in_one.feature.status.model.StatusSettings
import org.froonn.all_in_one.feature.status.model.StatusStorageState
import org.froonn.all_in_one.feature.status.model.VpsServiceStatus
import org.froonn.all_in_one.feature.status.model.VpsStatusSnapshot
import org.froonn.all_in_one.feature.status.model.formatCompactUptime
import org.froonn.all_in_one.feature.status.sync.PowerCommandAck
import org.froonn.all_in_one.feature.status.sync.StatusCommandDispatcher
import org.froonn.all_in_one.feature.status.sync.StatusNotifier
import org.froonn.all_in_one.feature.status.sync.StatusWsHandler
import org.froonn.all_in_one.feature.status.ui.StatusEffect
import org.froonn.all_in_one.feature.status.ui.StatusViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusFeatureTest {

    @Test
    fun batteryAlertEvaluatorEnforcesHysteresisForLaptopAndPhone() {
        val evaluator = BatteryAlertEvaluator(hysteresisPercent = 5)

        // Laptop low battery (<= 20%, not charging)
        assertFalse(evaluator.shouldNotifyLaptopLow(25, isCharging = false, thresholdPercent = 20))
        assertTrue(evaluator.shouldNotifyLaptopLow(20, isCharging = false, thresholdPercent = 20))
        // Repeated readings <= 20% do not spam
        assertFalse(evaluator.shouldNotifyLaptopLow(18, isCharging = false, thresholdPercent = 20))
        // Slightly above threshold but inside hysteresis band (23% < 25%) does not reset latch
        assertFalse(evaluator.shouldNotifyLaptopLow(23, isCharging = false, thresholdPercent = 20))
        assertFalse(evaluator.shouldNotifyLaptopLow(19, isCharging = false, thresholdPercent = 20))
        // Charging resets latch -> next discharge triggers again
        assertFalse(evaluator.shouldNotifyLaptopLow(19, isCharging = true, thresholdPercent = 20))
        assertTrue(evaluator.shouldNotifyLaptopLow(20, isCharging = false, thresholdPercent = 20))

        // Phone charged (>= 80%, charging)
        assertFalse(evaluator.shouldNotifyPhoneCharged(79, isCharging = true, thresholdPercent = 80))
        assertTrue(evaluator.shouldNotifyPhoneCharged(80, isCharging = true, thresholdPercent = 80))
        assertFalse(evaluator.shouldNotifyPhoneCharged(83, isCharging = true, thresholdPercent = 80))
        assertFalse(evaluator.shouldNotifyPhoneCharged(78, isCharging = false, thresholdPercent = 80))
        assertTrue(evaluator.shouldNotifyPhoneCharged(80, isCharging = true, thresholdPercent = 80))
    }

    @Test
    fun wsHandlerCachesTelemetryNotifiesLowBatteryAndDispatcherEnforcesWhitelists() = runTest {
        val repo = InMemoryStatusRepository()
        val alerted = mutableListOf<Pair<String, Int>>()
        val notifier = object : StatusNotifier {
            override fun notifyLaptopLowBattery(host: String, percent: Int) {
                alerted += host to percent
            }
        }
        val clock = object : TimeProvider {
            override fun nowMillis(): Long = 1_733_500_000_000L
        }
        val peer = ConnectedPeer("fedora-1", "Fedora ROG", "linux", BridgeTransport.LOCAL_WIFI, 1_000L)
        val wsHandler = StatusWsHandler(repo, BatteryAlertEvaluator(), notifier, clock)

        wsHandler.onMessage(
            envelope = WsEnvelope(
                id = "t-1",
                type = StatusWsHandler.TYPE_TELEMETRY,
                source = "fedora",
                ts = 1_000L,
                payload = buildJsonObject {
                    put("host", "Fedora ROG")
                    put("platform", "linux")
                    put("battery_percent", 18)
                    put("is_charging", false)
                    put("cpu_temp_c", 56)
                    put("fan_rpm", 2200)
                    put("power_profile", "Balanced")
                    put("system_power_mode", "power-saver")
                    put("gpu_mode", "Hybrid")
                    put("charge_limit_percent", 80)
                    put("uptime_sec", 90_000L)
                },
            ),
            peer = peer,
            reply = {},
        )

        val cached = repo.mutable.value.cachedLaptop!!
        assertEquals("Fedora ROG", cached.host)
        assertEquals(18, cached.batteryPercent)
        assertEquals(56, cached.cpuTempC)
        assertEquals(LaptopPowerProfile.BALANCED, cached.powerProfile)
        assertEquals(LaptopSystemPowerMode.POWER_SAVER, cached.systemPowerMode)
        assertEquals(LaptopGpuMode.HYBRID, cached.gpuMode)
        assertEquals(listOf("Fedora ROG" to 18), alerted)

        // Dispatcher whitelist tests
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val messenger = object : BridgeMessenger {
            override val connectionState: StateFlow<BridgeConnectionState> =
                MutableStateFlow(BridgeConnectionState(isRunning = true, isAvailable = true, peers = listOf(peer)))
                    .asStateFlow()
            override suspend fun broadcast(type: String, payload: JsonObject) {
                broadcasts += type to payload
            }
            override suspend fun sendToPeer(peerId: String, type: String, payload: JsonObject) = Unit
        }
        val restarted = mutableListOf<String>()
        val vpsClient = object : VpsApiClient {
            override suspend fun fetchStatus(baseUrl: String, bearerToken: String) =
                AppResult.Success(
                    VpsStatusSnapshot(
                        host = "vps-de",
                        wgUp = true,
                        uptimeSec = 14 * 86_400L + 3_600L,
                        services = listOf(VpsServiceStatus("wg-quick@wg0", true)),
                    ),
                )
            override suspend fun restartService(baseUrl: String, bearerToken: String, serviceName: String): AppResult<Unit> {
                restarted += serviceName
                return AppResult.Success(Unit)
            }
        }
        val dispatcher = StatusCommandDispatcher(messenger, repo, vpsClient)

        assertTrue(dispatcher.setPowerProfile(LaptopPowerProfile.QUIET))
        assertEquals("Quiet", broadcasts.last().second["value"]?.jsonPrimitive?.content)
        assertEquals(true, broadcasts.last().second["sync_modes"]?.jsonPrimitive?.booleanOrNull)

        repo.setSyncPowerModes(false)
        assertTrue(dispatcher.setSystemPowerMode(LaptopSystemPowerMode.PERFORMANCE))
        assertEquals("system_power_mode", broadcasts.last().second["kind"]?.jsonPrimitive?.content)
        assertEquals("performance", broadcasts.last().second["value"]?.jsonPrimitive?.content)
        assertEquals(false, broadcasts.last().second["sync_modes"]?.jsonPrimitive?.booleanOrNull)

        assertFalse(dispatcher.setChargeLimit(55))
        assertTrue(dispatcher.setChargeLimit(80))
        assertEquals(80, broadcasts.last().second["value"]?.jsonPrimitive?.intOrNull)

        assertTrue(dispatcher.setGpuMode(LaptopGpuMode.INTEGRATED))
        assertEquals("Integrated", broadcasts.last().second["value"]?.jsonPrimitive?.content)

        // VPS whitelist & validation
        repo.setVpsConfig("http://10.8.0.1:9100", "tok")
        assertTrue(dispatcher.refreshVpsStatus() is AppResult.Success)
        assertEquals("14d 1h", formatCompactUptime(repo.mutable.value.cachedVps!!.uptimeSec))

        assertTrue(dispatcher.restartVpsService("rm -rf /") is AppResult.Failure)
        assertTrue(dispatcher.restartVpsService("wg-quick@wg0") is AppResult.Success)
        assertEquals(listOf("wg-quick@wg0"), restarted)

        assertTrue(VpsServiceNameValidator.isValid("wg-quick@wg0"))
        assertFalse(VpsServiceNameValidator.isValid("foo; bar"))
        assertFalse(VpsServiceNameValidator.isValid("-bad"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun optimisticPowerSwitchIsSilentOnSuccessAndRollsBackWithEffectOnFailureOrTimeout() = runTest {
        val dispatcherMain = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcherMain)
        try {
            val repo = InMemoryStatusRepository()
            repo.saveLaptopTelemetry(
                LaptopTelemetry(
                    host = "Fedora ROG",
                    batteryPercent = 80,
                    powerProfile = LaptopPowerProfile.BALANCED,
                    systemPowerMode = LaptopSystemPowerMode.BALANCED,
                    gpuMode = LaptopGpuMode.HYBRID,
                    chargeLimitPercent = 80,
                    updatedAtMillis = 1_000L,
                ),
            )
            val peer = ConnectedPeer("fedora-1", "Fedora ROG", "linux", BridgeTransport.LOCAL_WIFI, 1_000L)
            val sentCommands = mutableListOf<JsonObject>()
            val messenger = object : BridgeMessenger {
                override val connectionState: StateFlow<BridgeConnectionState> =
                    MutableStateFlow(BridgeConnectionState(isRunning = true, isAvailable = true, peers = listOf(peer)))
                        .asStateFlow()
                override suspend fun broadcast(type: String, payload: JsonObject) {
                    if (type == StatusWsHandler.TYPE_POWER_COMMAND) sentCommands += payload
                }
                override suspend fun sendToPeer(peerId: String, type: String, payload: JsonObject) = Unit
            }
            val vpsClient = object : VpsApiClient {
                override suspend fun fetchStatus(baseUrl: String, bearerToken: String) =
                    AppResult.Success(VpsStatusSnapshot())
                override suspend fun restartService(baseUrl: String, bearerToken: String, serviceName: String) =
                    AppResult.Success(Unit)
            }
            val acks = MutableSharedFlow<PowerCommandAck>(extraBufferCapacity = 8)
            val viewModel = StatusViewModel(
                messenger = messenger,
                repository = repo,
                dispatcher = StatusCommandDispatcher(messenger, repo, vpsClient),
                powerAcks = acks,
                ackTimeoutMillis = 500L,
                commandDebounceMillis = 150L,
            )

            val effects = mutableListOf<StatusEffect>()
            val collectUi = launch { viewModel.uiState.collect {} }
            val collectEffects = launch { viewModel.effects.collect { effects += it } }
            runCurrent()

            // 1. Rapid taps within debounce window: UI updates instantly on every tap, only final command sent
            viewModel.setPowerProfile(LaptopPowerProfile.QUIET)
            runCurrent()
            assertEquals(LaptopPowerProfile.QUIET, viewModel.uiState.value.laptop?.powerProfile)
            assertEquals(LaptopSystemPowerMode.POWER_SAVER, viewModel.uiState.value.laptop?.systemPowerMode)
            advanceTimeBy(50L)
            viewModel.setPowerProfile(LaptopPowerProfile.PERFORMANCE)
            runCurrent()
            assertEquals(LaptopPowerProfile.PERFORMANCE, viewModel.uiState.value.laptop?.powerProfile)
            advanceTimeBy(50L)
            viewModel.setPowerProfile(LaptopPowerProfile.QUIET)
            runCurrent()
            assertTrue(sentCommands.isEmpty())

            advanceTimeBy(160L)
            runCurrent()
            assertEquals(1, sentCommands.size)
            val cmd1Id = sentCommands.last()["cmd_id"]?.jsonPrimitive?.content!!

            // 2. Stale A -> B -> A ack and stale intermediate telemetry MUST NOT jump the button!
            // Now tap Balanced -> wait past debounce -> tap Quiet -> wait past debounce
            viewModel.setPowerProfile(LaptopPowerProfile.BALANCED)
            advanceTimeBy(160L)
            runCurrent()
            val cmd2Id = sentCommands.last()["cmd_id"]?.jsonPrimitive?.content!!

            viewModel.setPowerProfile(LaptopPowerProfile.QUIET)
            advanceTimeBy(160L)
            runCurrent()
            val cmd3Id = sentCommands.last()["cmd_id"]?.jsonPrimitive?.content!!

            // Stale ack for cmd1 (which ALSO had value="Quiet"!) must be ignored because cmd_id != cmd3Id
            acks.tryEmit(PowerCommandAck(kind = "profile", value = "Quiet", applied = true, cmdId = cmd1Id))
            // Stale intermediate telemetry for cmd2 (Balanced) arrives -> UI must remain Quiet!
            repo.saveLaptopTelemetry(
                repo.mutable.value.cachedLaptop!!.copy(
                    powerProfile = LaptopPowerProfile.BALANCED,
                    systemPowerMode = LaptopSystemPowerMode.BALANCED,
                    updatedAtMillis = 1_500L,
                ),
            )
            acks.tryEmit(PowerCommandAck(kind = "profile", value = "Balanced", applied = true, cmdId = cmd2Id))
            runCurrent()
            assertEquals(LaptopPowerProfile.QUIET, viewModel.uiState.value.laptop?.powerProfile)
            assertEquals(LaptopSystemPowerMode.POWER_SAVER, viewModel.uiState.value.laptop?.systemPowerMode)
            assertTrue(effects.isEmpty())

            // Final telemetry followed by matching cmd3 ack commits cleanly without flicker or snackbar
            repo.saveLaptopTelemetry(
                repo.mutable.value.cachedLaptop!!.copy(
                    powerProfile = LaptopPowerProfile.QUIET,
                    systemPowerMode = LaptopSystemPowerMode.POWER_SAVER,
                    updatedAtMillis = 2_000L,
                ),
            )
            acks.tryEmit(PowerCommandAck(kind = "profile", value = "Quiet", applied = true, cmdId = cmd3Id))
            runCurrent()
            assertEquals(LaptopPowerProfile.QUIET, viewModel.uiState.value.laptop?.powerProfile)
            assertEquals(LaptopSystemPowerMode.POWER_SAVER, viewModel.uiState.value.laptop?.systemPowerMode)
            assertTrue(effects.isEmpty())

            // 3. Failed command (applied=false) -> rolls back to real state and emits CommandFailed
            viewModel.setGpuMode(LaptopGpuMode.INTEGRATED)
            runCurrent()
            assertEquals(LaptopGpuMode.INTEGRATED, viewModel.uiState.value.laptop?.gpuMode)
            advanceTimeBy(160L)
            runCurrent()
            val gpuCmdId = sentCommands.last()["cmd_id"]?.jsonPrimitive?.content!!
            acks.tryEmit(PowerCommandAck(kind = "gpu_mode", value = "Integrated", applied = false, cmdId = gpuCmdId))
            runCurrent()
            assertEquals(LaptopGpuMode.HYBRID, viewModel.uiState.value.laptop?.gpuMode)
            assertEquals(listOf(StatusEffect.CommandFailed), effects)

            // 4. Timeout with no ack -> rolls back and emits CommandFailed
            effects.clear()
            viewModel.setChargeLimit(100)
            runCurrent()
            assertEquals(100, viewModel.uiState.value.laptop?.chargeLimitPercent)
            advanceTimeBy(160L + 550L)
            runCurrent()
            assertEquals(80, viewModel.uiState.value.laptop?.chargeLimitPercent)
            assertEquals(listOf(StatusEffect.CommandFailed), effects)

            collectUi.cancel()
            collectEffects.cancel()
            advanceUntilIdle()
        } finally {
            Dispatchers.resetMain()
        }
    }
}

private class InMemoryStatusRepository : StatusRepository {
    val mutable = MutableStateFlow(StatusStorageState(settings = StatusSettings()))
    override val state: Flow<StatusStorageState> = mutable.asStateFlow()

    override suspend fun saveLaptopTelemetry(telemetry: LaptopTelemetry) {
        mutable.value = mutable.value.copy(cachedLaptop = telemetry)
    }

    override suspend fun saveVpsStatus(snapshot: VpsStatusSnapshot) {
        mutable.value = mutable.value.copy(cachedVps = snapshot)
    }

    override suspend fun setSyncPowerModes(enabled: Boolean) {
        mutable.value = mutable.value.copy(settings = mutable.value.settings.copy(syncPowerModes = enabled))
    }

    override suspend fun setAlertsEnabled(enabled: Boolean) {
        mutable.value = mutable.value.copy(settings = mutable.value.settings.copy(alertsEnabled = enabled))
    }

    override suspend fun setLaptopLowThreshold(percent: Int) {
        mutable.value = mutable.value.copy(settings = mutable.value.settings.copy(laptopLowBatteryThreshold = percent))
    }

    override suspend fun setPhoneHighThreshold(percent: Int) {
        mutable.value = mutable.value.copy(settings = mutable.value.settings.copy(phoneHighBatteryThreshold = percent))
    }

    override suspend fun setVpsConfig(endpointUrl: String, bearerToken: String) {
        mutable.value = mutable.value.copy(
            settings = mutable.value.settings.copy(
                vpsEndpointUrl = endpointUrl,
                vpsBearerToken = bearerToken,
            ),
        )
    }
}
