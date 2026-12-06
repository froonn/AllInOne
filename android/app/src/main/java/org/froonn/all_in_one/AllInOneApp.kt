package org.froonn.all_in_one

import android.app.Application
import org.froonn.all_in_one.core.data.di.coreDataModule
import org.froonn.all_in_one.di.appModule
import org.froonn.all_in_one.feature.metro.di.metroModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class AllInOneApp : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@AllInOneApp)
            modules(
                coreDataModule,
                metroModule,
                appModule,
            )
        }
    }
}
