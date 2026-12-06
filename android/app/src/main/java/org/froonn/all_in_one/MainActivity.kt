package org.froonn.all_in_one

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.froonn.all_in_one.core.data.settings.AppSettingsRepository
import org.froonn.all_in_one.core.model.AppSettings
import org.froonn.all_in_one.core.ui.theme.AllInOneTheme
import org.froonn.all_in_one.navigation.AppNavHost
import org.koin.android.ext.android.inject

class MainActivity : ComponentActivity() {

    private val settingsRepository: AppSettingsRepository by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val settings by settingsRepository.settings.collectAsStateWithLifecycle(
                initialValue = AppSettings(),
            )
            AllInOneTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor,
                amoledBlack = settings.amoledBlack,
            ) {
                AppNavHost()
            }
        }
    }
}
