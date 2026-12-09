package org.froonn.all_in_one.feature.bridge

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeController
import org.froonn.all_in_one.core.model.FeatureCategory
import org.froonn.all_in_one.core.model.FeatureId
import org.froonn.all_in_one.core.model.FeatureMetadata
import org.froonn.all_in_one.core.model.HubCardSize
import org.froonn.all_in_one.core.model.HubCardSummary
import org.froonn.all_in_one.core.model.PermissionRequirement
import org.froonn.all_in_one.core.model.QuickActionKind
import org.froonn.all_in_one.core.model.QuickActionState
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.model.SystemPermissionId
import org.froonn.all_in_one.core.model.UiText
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.feature.bridge.ui.BridgeScreen
import org.froonn.all_in_one.feature.bridge.ui.BridgeViewModel
import org.koin.androidx.compose.koinViewModel

@Serializable
data object BridgeRoute

class BridgeFeaturePlugin(
    private val controller: BridgeController,
) : FeaturePlugin {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val metadata = FeatureMetadata(
        id = FeatureId("bridge"),
        title = UiText.Res(R.string.bridge_feature_title),
        category = FeatureCategory.DESKTOP_BRIDGE,
        cardSize = HubCardSize.COMPACT,
        defaultOrder = 20,
        requiresBridge = false,
    )

    override val icon: ImageVector = Icons.Rounded.Hub

    override val requiredPermissions: List<PermissionRequirement> = listOf(
        PermissionRequirement(
            id = SystemPermissionId.MANAGE_EXTERNAL_STORAGE,
            title = "All files access",
            rationale = "Required for WebDAV network drive access to internal storage.",
            requiredBy = setOf(metadata.id),
            isOptional = true,
        ),
    )

    private val hubSummary: StateFlow<HubCardSummary> = controller.connectionState
        .map { state -> state.toHubSummary() }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = controller.connectionState.value.toHubSummary(),
        )

    override fun observeHubSummary(): StateFlow<HubCardSummary> = hubSummary

    override fun onQuickAction() {
        controller.toggle()
    }

    override fun navigateToFeature(navController: NavHostController) {
        navController.navigate(BridgeRoute)
    }

    override fun registerNavigation(builder: NavGraphBuilder, navController: NavHostController) {
        builder.composable<BridgeRoute> {
            val viewModel: BridgeViewModel = koinViewModel()
            BridgeScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
            )
        }
    }
}

private fun BridgeConnectionState.toHubSummary(): HubCardSummary {
    val quickAction = QuickActionState(
        kind = if (isRunning) QuickActionKind.TOGGLE_OFF else QuickActionKind.TOGGLE_ON,
        contentDescription = UiText.Res(R.string.bridge_toggle_cd),
    )

    return if (isRunning) {
        val subtitleText = if (webDavEnabled) ":$port · WebDAV" else ":$port · TLS 1.3"
        HubCardSummary(
            headline = UiText.Res(R.string.bridge_status_running),
            subtitle = UiText.Plain(subtitleText),
            status = StatusTone.ACTIVE,
            quickAction = quickAction,
            badgeCount = peers.size,
        )
    } else {
        HubCardSummary(
            headline = UiText.Res(R.string.bridge_status_stopped),
            subtitle = UiText.Plain(":$port · TLS 1.3"),
            status = StatusTone.NEUTRAL,
            quickAction = quickAction,
        )
    }
}
