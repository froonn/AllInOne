package org.froonn.all_in_one.core.data.di

import org.froonn.all_in_one.core.common.DefaultDispatcherProvider
import org.froonn.all_in_one.core.common.DispatcherProvider
import org.froonn.all_in_one.core.common.SystemTimeProvider
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.core.data.locale.AndroidAppLocaleManager
import org.froonn.all_in_one.core.data.locale.AppLocaleManager
import org.froonn.all_in_one.core.data.permissions.AndroidPermissionInspector
import org.froonn.all_in_one.core.data.permissions.SystemPermissionInspector
import org.froonn.all_in_one.core.data.settings.AppSettingsRepository
import org.froonn.all_in_one.core.data.settings.DataStoreAppSettingsRepository
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

val coreDataModule = module {
    single<DispatcherProvider> { DefaultDispatcherProvider() }
    single<TimeProvider> { SystemTimeProvider() }
    single<AppSettingsRepository> { DataStoreAppSettingsRepository(androidContext()) }
    single<SystemPermissionInspector> { AndroidPermissionInspector(androidContext()) }
    single<AppLocaleManager> { AndroidAppLocaleManager(androidContext()) }
}
