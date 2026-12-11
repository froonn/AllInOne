package org.froonn.all_in_one.feature.status.di

import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.feature.status.StatusFeaturePlugin
import org.froonn.all_in_one.feature.status.data.DataStoreStatusRepository
import org.froonn.all_in_one.feature.status.data.OkHttpVpsApiClient
import org.froonn.all_in_one.feature.status.data.StatusRepository
import org.froonn.all_in_one.feature.status.data.StatusWidgetUpdater
import org.froonn.all_in_one.feature.status.data.VpsApiClient
import org.froonn.all_in_one.feature.status.domain.BatteryAlertEvaluator
import org.froonn.all_in_one.feature.status.sync.AndroidStatusNotifier
import org.froonn.all_in_one.feature.status.sync.StatusCommandDispatcher
import org.froonn.all_in_one.feature.status.sync.StatusNotifier
import org.froonn.all_in_one.feature.status.sync.StatusWsHandler
import org.froonn.all_in_one.feature.status.ui.StatusViewModel
import org.froonn.all_in_one.feature.status.widget.GlanceStatusWidgetUpdater
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.bind
import org.koin.dsl.module

val statusModule = module {
    single<StatusWidgetUpdater> { GlanceStatusWidgetUpdater(androidContext()) }
    single<StatusRepository> {
        DataStoreStatusRepository(
            context = androidContext(),
            widgetUpdater = get(),
        )
    }
    single { BatteryAlertEvaluator() }
    single<StatusNotifier> { AndroidStatusNotifier(androidContext()) }
    single<VpsApiClient> { OkHttpVpsApiClient(timeProvider = get()) }

    single {
        StatusWsHandler(
            repository = get(),
            alertEvaluator = get(),
            notifier = get(),
            timeProvider = get(),
        )
    } bind BridgeWsHandler::class

    single {
        StatusCommandDispatcher(
            messenger = get(),
            repository = get(),
            vpsApiClient = get(),
        )
    }

    single {
        StatusFeaturePlugin(
            messenger = get(),
            repository = get(),
            dispatcher = get(),
        )
    } bind FeaturePlugin::class

    viewModel {
        StatusViewModel(
            messenger = get(),
            repository = get(),
            dispatcher = get(),
            powerAcks = get<StatusWsHandler>().powerAcks,
        )
    }
}
