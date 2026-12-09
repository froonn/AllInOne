package org.froonn.all_in_one.feature.bridge.di

import java.io.File
import org.froonn.all_in_one.core.bridge.BridgeController
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.bridge.BridgeRouteContributor
import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.feature.bridge.BridgeFeaturePlugin
import org.froonn.all_in_one.feature.bridge.crypto.AndroidKeystoreSecretProtector
import org.froonn.all_in_one.feature.bridge.crypto.SecretProtector
import org.froonn.all_in_one.feature.bridge.crypto.TlsIdentityManager
import org.froonn.all_in_one.feature.bridge.data.BridgeSettingsRepository
import org.froonn.all_in_one.feature.bridge.data.DataStoreBridgeSettingsRepository
import org.froonn.all_in_one.feature.bridge.network.NetworkInterfaceScanner
import org.froonn.all_in_one.feature.bridge.network.SystemNetworkInterfaceScanner
import org.froonn.all_in_one.feature.bridge.server.AndroidDeviceTelemetryProvider
import org.froonn.all_in_one.feature.bridge.server.BridgeServer
import org.froonn.all_in_one.feature.bridge.server.DeviceTelemetryProvider
import org.froonn.all_in_one.feature.bridge.service.AndroidBridgeController
import org.froonn.all_in_one.feature.bridge.service.BridgeNsdAdvertiser
import org.froonn.all_in_one.feature.bridge.ui.BridgeViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.bind
import org.koin.dsl.module

val bridgeModule = module {
    single<SecretProtector> { AndroidKeystoreSecretProtector() }
    single {
        TlsIdentityManager(
            storageDir = File(androidContext().filesDir, "bridge"),
            secretProtector = get(),
        )
    }
    single<BridgeSettingsRepository> { DataStoreBridgeSettingsRepository(androidContext()) }
    single<NetworkInterfaceScanner> { SystemNetworkInterfaceScanner() }
    single<DeviceTelemetryProvider> { AndroidDeviceTelemetryProvider(androidContext()) }
    single { BridgeNsdAdvertiser(androidContext()) }

    single {
        BridgeServer(
            identityManager = get(),
            networkScanner = get(),
            telemetryProvider = get(),
            timeProvider = get(),
            wsHandlers = getAll<BridgeWsHandler>(),
            routeContributors = getAll<BridgeRouteContributor>(),
        )
    } bind BridgeMessenger::class

    single {
        AndroidBridgeController(
            context = androidContext(),
            bridgeServer = get(),
        )
    } bind BridgeController::class

    single { BridgeFeaturePlugin(controller = get()) } bind FeaturePlugin::class

    viewModel {
        BridgeViewModel(
            controller = get(),
            settingsRepository = get(),
            identityManager = get(),
            networkScanner = get(),
            permissionInspector = get(),
            dispatchers = get(),
        )
    }
}
