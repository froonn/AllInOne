package org.froonn.all_in_one.feature.metro.di

import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.feature.metro.MetroFeaturePlugin
import org.froonn.all_in_one.feature.metro.data.DataStoreMetroRepository
import org.froonn.all_in_one.feature.metro.data.MetroApiClient
import org.froonn.all_in_one.feature.metro.data.MetroRepository
import org.froonn.all_in_one.feature.metro.data.MetroWidgetUpdater
import org.froonn.all_in_one.feature.metro.data.OkHttpMetroApiClient
import org.froonn.all_in_one.feature.metro.ui.MetroViewModel
import org.froonn.all_in_one.feature.metro.widget.GlanceMetroWidgetUpdater
import org.froonn.all_in_one.feature.metro.work.MetroNotifier
import org.froonn.all_in_one.feature.metro.work.MetroSyncScheduler
import org.froonn.all_in_one.feature.metro.work.WorkManagerMetroSyncScheduler
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.bind
import org.koin.dsl.module

val metroModule = module {
    single<MetroApiClient> { OkHttpMetroApiClient(dispatchers = get()) }
    single<MetroWidgetUpdater> { GlanceMetroWidgetUpdater(androidContext()) }
    single<MetroRepository> {
        DataStoreMetroRepository(
            context = androidContext(),
            apiClient = get(),
            timeProvider = get(),
            widgetUpdater = get(),
        )
    }
    single { MetroNotifier(androidContext()) }
    single<MetroSyncScheduler> { WorkManagerMetroSyncScheduler(androidContext()) }

    single { MetroFeaturePlugin(repository = get()) } bind FeaturePlugin::class

    viewModel {
        MetroViewModel(
            repository = get(),
            syncScheduler = get(),
        )
    }
}
