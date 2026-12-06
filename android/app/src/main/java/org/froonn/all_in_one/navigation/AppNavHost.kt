package org.froonn.all_in_one.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.serialization.Serializable
import org.froonn.all_in_one.core.model.FeatureId
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.core.ui.theme.AppMotion
import org.froonn.all_in_one.hub.HubScreen
import org.froonn.all_in_one.hub.HubViewModel
import org.froonn.all_in_one.settings.LanguageScreen
import org.froonn.all_in_one.settings.SettingsScreen
import org.froonn.all_in_one.settings.SettingsViewModel
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.getKoin

@Serializable
data object HubRoute

@Serializable
data object SettingsRoute

@Serializable
data object LanguageRoute

private val BRIDGE_FEATURE_ID = FeatureId("bridge")

@Composable
fun AppNavHost(
    navController: NavHostController = rememberNavController(),
) {
    val koin = getKoin()
    val plugins = koin.getAll<FeaturePlugin>()

    NavHost(
        navController = navController,
        startDestination = HubRoute,
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        enterTransition = { AppMotion.navEnter() },
        exitTransition = { AppMotion.navExit() },
        popEnterTransition = { AppMotion.navPopEnter() },
        popExitTransition = { AppMotion.navPopExit() },
    ) {
        composable<HubRoute> {
            val viewModel: HubViewModel = koinViewModel()
            HubScreen(
                viewModel = viewModel,
                onOpenSettings = { navController.navigate(SettingsRoute) },
                onOpenBridge = {
                    val bridgePlugin = viewModel.findPlugin(BRIDGE_FEATURE_ID)
                    if (bridgePlugin != null) {
                        bridgePlugin.navigateToFeature(navController)
                    } else {
                        navController.navigate(SettingsRoute)
                    }
                },
                onOpenTool = { featureId ->
                    viewModel.findPlugin(featureId)?.navigateToFeature(navController)
                },
            )
        }

        composable<SettingsRoute> {
            val viewModel: SettingsViewModel = koinViewModel()
            SettingsScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
                onOpenLanguagePicker = { navController.navigate(LanguageRoute) },
            )
        }

        composable<LanguageRoute> {
            val viewModel: SettingsViewModel = koinViewModel()
            LanguageScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
            )
        }

        for (plugin in plugins) {
            plugin.registerNavigation(this, navController)
        }
    }
}
