package org.froonn.all_in_one.feature.remote.di

import org.froonn.all_in_one.core.bridge.BridgeRouteContributor
import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.feature.remote.RemoteFeaturePlugin
import org.froonn.all_in_one.feature.remote.ringer.AndroidPhoneFinderRinger
import org.froonn.all_in_one.feature.remote.ringer.PhoneFinderRinger
import org.froonn.all_in_one.feature.remote.server.RemoteRouteContributor
import org.froonn.all_in_one.feature.remote.server.RemoteWsHandler
import org.froonn.all_in_one.feature.remote.sync.RemoteCommandDispatcher
import org.froonn.all_in_one.feature.remote.ui.RemoteViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.bind
import org.koin.dsl.module

val remoteModule = module {
    single<PhoneFinderRinger> { AndroidPhoneFinderRinger(androidContext()) }

    single { RemoteRouteContributor(ringer = get()) } bind BridgeRouteContributor::class
    single {
        RemoteWsHandler(
            ringer = get(),
            timeProvider = get(),
        )
    } bind BridgeWsHandler::class

    single { RemoteCommandDispatcher(messenger = get()) }

    single {
        RemoteFeaturePlugin(
            messenger = get(),
            ringer = get(),
        )
    } bind FeaturePlugin::class

    viewModel {
        RemoteViewModel(
            messenger = get(),
            dispatcher = get(),
            ringer = get(),
        )
    }
}
