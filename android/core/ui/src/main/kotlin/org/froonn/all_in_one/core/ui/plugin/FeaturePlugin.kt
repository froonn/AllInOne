package org.froonn.all_in_one.core.ui.plugin

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import kotlinx.coroutines.flow.StateFlow
import org.froonn.all_in_one.core.model.FeatureMetadata
import org.froonn.all_in_one.core.model.HubCardSummary
import org.froonn.all_in_one.core.model.PermissionRequirement

/**
 * Primary extension contract for every feature module.
 * Implementing and binding this in Koin automatically registers the module on the Hub,
 * in the Navigation Graph, and in the Settings permission health center.
 */
interface FeaturePlugin {
    val metadata: FeatureMetadata
    val icon: ImageVector
    val requiredPermissions: List<PermissionRequirement>
        get() = emptyList()

    fun observeHubSummary(): StateFlow<HubCardSummary>
    fun onQuickAction() {}
    fun navigateToFeature(navController: NavHostController)
    fun registerNavigation(builder: NavGraphBuilder, navController: NavHostController)
}
