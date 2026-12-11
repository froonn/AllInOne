package org.froonn.all_in_one.feature.remote

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.model.FeatureCategory
import org.froonn.all_in_one.core.model.FeatureId
import org.froonn.all_in_one.core.model.FeatureMetadata
import org.froonn.all_in_one.core.model.HubCardSize
import org.froonn.all_in_one.core.model.HubCardSummary
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.model.UiText
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.feature.remote.ringer.PhoneFinderRinger
import org.froonn.all_in_one.feature.remote.ui.RemoteScreen
import org.froonn.all_in_one.feature.remote.ui.RemoteViewModel
import org.koin.androidx.compose.koinViewModel

@Serializable
data object RemoteRoute

class RemoteFeaturePlugin(
    private val messenger: BridgeMessenger,
    private val ringer: PhoneFinderRinger,
) : FeaturePlugin {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val metadata = FeatureMetadata(
        id = FeatureId("remote"),
        title = UiText.Res(R.string.remote_feature_title),
        category = FeatureCategory.DESKTOP_BRIDGE,
        cardSize = HubCardSize.COMPACT,
        defaultOrder = 40,
        requiresBridge = true,
    )

    override val icon: ImageVector = Icons.Rounded.SettingsRemote

    private val hubSummary: StateFlow<HubCardSummary> = combine(
        messenger.connectionState,
        ringer.isRinging,
    ) { conn, ringing ->
        buildHubSummary(conn, ringing)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = buildHubSummary(messenger.connectionState.value, ringer.isRinging.value),
    )

    override fun observeHubSummary(): StateFlow<HubCardSummary> = hubSummary

    override fun navigateToFeature(navController: NavHostController) {
        navController.navigate(RemoteRoute)
    }

    override fun registerNavigation(builder: NavGraphBuilder, navController: NavHostController) {
        builder.composable<RemoteRoute> {
            val viewModel: RemoteViewModel = koinViewModel()
            RemoteScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
            )
        }
    }
}

private fun buildHubSummary(
    connection: BridgeConnectionState,
    ringing: Boolean,
): HubCardSummary = when {
    ringing -> HubCardSummary(
        headline = UiText.Res(R.string.remote_hub_ringing),
        subtitle = UiText.Res(R.string.remote_hub_tap_stop),
        status = StatusTone.WARNING,
    )

    connection.isRunning && connection.peers.isNotEmpty() -> HubCardSummary(
        headline = UiText.Res(R.string.remote_hub_ready),
        subtitle = UiText.Plain(connection.peers.first().name),
        status = StatusTone.ACTIVE,
    )

    else -> HubCardSummary(
        headline = UiText.Res(R.string.remote_hub_idle),
        subtitle = UiText.Res(R.string.remote_hub_subtitle),
        status = StatusTone.NEUTRAL,
    )
}
