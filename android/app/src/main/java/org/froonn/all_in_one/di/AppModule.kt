package org.froonn.all_in_one.di

import org.froonn.all_in_one.core.bridge.BridgeController
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.bridge.NoOpBridgeController
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.hub.HubViewModel
import org.froonn.all_in_one.settings.SettingsViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.binds
import org.koin.dsl.module

val appModule = module {
    single { NoOpBridgeController() } binds arrayOf(
        BridgeController::class,
        BridgeMessenger::class,
    )

    viewModel {
        HubViewModel(
            plugins = getAll<FeaturePlugin>(),
            settingsRepository = get(),
            bridgeController = get(),
        )
    }

    viewModel {
        SettingsViewModel(
            plugins = getAll<FeaturePlugin>(),
            settingsRepository = get(),
            permissionInspector = get(),
            localeManager = get(),
        )
    }
}
