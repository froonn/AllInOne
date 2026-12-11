package org.froonn.all_in_one.feature.notifications.di

import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.feature.notifications.NotificationsFeaturePlugin
import org.froonn.all_in_one.feature.notifications.data.DataStoreNotificationsRepository
import org.froonn.all_in_one.feature.notifications.data.NotificationsEventLog
import org.froonn.all_in_one.feature.notifications.data.NotificationsRepository
import org.froonn.all_in_one.feature.notifications.domain.DndSyncCoordinator
import org.froonn.all_in_one.feature.notifications.domain.OtpDeduplicator
import org.froonn.all_in_one.feature.notifications.sync.AndroidSystemDndController
import org.froonn.all_in_one.feature.notifications.sync.DndWsHandler
import org.froonn.all_in_one.feature.notifications.sync.NotificationsBridgeDispatcher
import org.froonn.all_in_one.feature.notifications.sync.SystemDndController
import org.froonn.all_in_one.feature.notifications.ui.NotificationsViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.bind
import org.koin.dsl.module

val notificationsModule = module {
    single<NotificationsRepository> { DataStoreNotificationsRepository(androidContext()) }
    single { NotificationsEventLog() }
    single { DndSyncCoordinator() }
    single { OtpDeduplicator() }
    single<SystemDndController> { AndroidSystemDndController(androidContext()) }

    single {
        DndWsHandler(
            repository = get(),
            dndController = get(),
            coordinator = get(),
            eventLog = get(),
            timeProvider = get(),
        )
    } bind BridgeWsHandler::class

    single {
        NotificationsBridgeDispatcher(
            messenger = get(),
            repository = get(),
            dndCoordinator = get(),
            dndController = get(),
            otpDeduplicator = get(),
            eventLog = get(),
            timeProvider = get(),
        )
    }

    single {
        NotificationsFeaturePlugin(
            messenger = get(),
            repository = get(),
            eventLog = get(),
        )
    } bind FeaturePlugin::class

    viewModel {
        NotificationsViewModel(
            messenger = get(),
            repository = get(),
            eventLog = get(),
            dndController = get(),
            dispatcher = get(),
            permissionInspector = get(),
        )
    }
}
