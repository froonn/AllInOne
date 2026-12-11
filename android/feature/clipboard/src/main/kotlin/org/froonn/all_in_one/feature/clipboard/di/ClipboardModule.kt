package org.froonn.all_in_one.feature.clipboard.di

import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.feature.clipboard.ClipboardFeaturePlugin
import org.froonn.all_in_one.feature.clipboard.data.AndroidClipboardAdapter
import org.froonn.all_in_one.feature.clipboard.data.ClipboardRepository
import org.froonn.all_in_one.feature.clipboard.data.DataStoreClipboardRepository
import org.froonn.all_in_one.feature.clipboard.data.SystemClipboardAdapter
import org.froonn.all_in_one.feature.clipboard.sync.ClipboardLoopGuard
import org.froonn.all_in_one.feature.clipboard.sync.ClipboardSyncManager
import org.froonn.all_in_one.feature.clipboard.sync.ClipboardWsHandler
import org.froonn.all_in_one.feature.clipboard.ui.ClipboardViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.bind
import org.koin.dsl.module

val clipboardModule = module {
    single { ClipboardLoopGuard() }
    single<SystemClipboardAdapter> { AndroidClipboardAdapter(androidContext()) }
    single<ClipboardRepository> { DataStoreClipboardRepository(androidContext()) }

    single {
        ClipboardWsHandler(
            repository = get(),
            systemClipboard = get(),
            loopGuard = get(),
            timeProvider = get(),
        )
    } bind BridgeWsHandler::class

    single {
        ClipboardSyncManager(
            messenger = get(),
            repository = get(),
            systemClipboard = get(),
            loopGuard = get(),
            timeProvider = get(),
        )
    }

    single {
        ClipboardFeaturePlugin(
            messenger = get(),
            repository = get(),
            syncManager = get(),
        )
    } bind FeaturePlugin::class

    viewModel {
        ClipboardViewModel(
            messenger = get(),
            repository = get(),
            syncManager = get(),
        )
    }
}
