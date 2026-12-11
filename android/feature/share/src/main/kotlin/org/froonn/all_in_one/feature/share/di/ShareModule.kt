package org.froonn.all_in_one.feature.share.di

import org.froonn.all_in_one.core.bridge.BridgeRouteContributor
import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.feature.share.ShareFeaturePlugin
import org.froonn.all_in_one.feature.share.data.AndroidShareFilePreparer
import org.froonn.all_in_one.feature.share.data.AndroidShareUploadDirProvider
import org.froonn.all_in_one.feature.share.data.DataStoreShareSettingsRepository
import org.froonn.all_in_one.feature.share.data.ShareFilePreparer
import org.froonn.all_in_one.feature.share.data.ShareSessionStore
import org.froonn.all_in_one.feature.share.data.ShareSettingsRepository
import org.froonn.all_in_one.feature.share.data.ShareUploadDirProvider
import org.froonn.all_in_one.feature.share.server.ShareRouteContributor
import org.froonn.all_in_one.feature.share.server.ShareWsHandler
import org.froonn.all_in_one.feature.share.sync.ShareTransferManager
import org.froonn.all_in_one.feature.share.ui.ShareViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.bind
import org.koin.dsl.module

val shareModule = module {
    single<ShareSettingsRepository> { DataStoreShareSettingsRepository(androidContext()) }
    single<ShareUploadDirProvider> { AndroidShareUploadDirProvider(androidContext()) }
    single<ShareFilePreparer> {
        AndroidShareFilePreparer(
            context = androidContext(),
            timeProvider = get(),
        )
    }
    single { ShareSessionStore(timeProvider = get()) }

    single {
        ShareRouteContributor(
            sessionStore = get(),
            uploadDirProvider = get(),
            timeProvider = get(),
        )
    } bind BridgeRouteContributor::class

    single { ShareWsHandler(sessionStore = get()) } bind BridgeWsHandler::class

    single {
        ShareTransferManager(
            messenger = get(),
            bridgeController = get(),
            sessionStore = get(),
            filePreparer = get(),
            settingsRepository = get(),
            timeProvider = get(),
        )
    }

    single {
        ShareFeaturePlugin(
            messenger = get(),
            sessionStore = get(),
        )
    } bind FeaturePlugin::class

    viewModel {
        ShareViewModel(
            messenger = get(),
            sessionStore = get(),
            settingsRepository = get(),
            transferManager = get(),
        )
    }
}
