package org.froonn.all_in_one.di

import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.hub.HubViewModel
import org.froonn.all_in_one.settings.SettingsViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val appModule = module {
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
