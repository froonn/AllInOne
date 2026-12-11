package org.froonn.all_in_one.feature.share

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.IosShare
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
import org.froonn.all_in_one.feature.share.data.ShareSessionStore
import org.froonn.all_in_one.feature.share.model.GuestShareSession
import org.froonn.all_in_one.feature.share.ui.ShareScreen
import org.froonn.all_in_one.feature.share.ui.ShareViewModel
import org.koin.androidx.compose.koinViewModel

@Serializable
data object ShareRoute

class ShareFeaturePlugin(
    private val messenger: BridgeMessenger,
    private val sessionStore: ShareSessionStore,
) : FeaturePlugin {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val metadata = FeatureMetadata(
        id = FeatureId("share"),
        title = UiText.Res(R.string.share_feature_title),
        category = FeatureCategory.DESKTOP_BRIDGE,
        cardSize = HubCardSize.COMPACT,
        defaultOrder = 25,
        requiresBridge = true,
    )

    override val icon: ImageVector = Icons.Rounded.IosShare

    private val hubSummary: StateFlow<HubCardSummary> = combine(
        messenger.connectionState,
        sessionStore.guestSession,
        sessionStore.history,
    ) { connection, guest, history ->
        buildHubSummary(connection, guest, history.size)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = buildHubSummary(messenger.connectionState.value, null, 0),
    )

    override fun observeHubSummary(): StateFlow<HubCardSummary> = hubSummary

    override fun navigateToFeature(navController: NavHostController) {
        navController.navigate(ShareRoute)
    }

    override fun registerNavigation(builder: NavGraphBuilder, navController: NavHostController) {
        builder.composable<ShareRoute> {
            val viewModel: ShareViewModel = koinViewModel()
            ShareScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
            )
        }
    }
}

private fun buildHubSummary(
    connection: BridgeConnectionState,
    guestSession: GuestShareSession?,
    historyCount: Int,
): HubCardSummary = when {
    guestSession != null -> HubCardSummary(
        headline = UiText.Res(R.string.share_hub_guest_active),
        subtitle = UiText.Plural(R.plurals.share_files_count, guestSession.files.size),
        status = StatusTone.INFO,
        badgeCount = guestSession.files.size,
    )

    connection.isRunning && connection.peers.isNotEmpty() -> HubCardSummary(
        headline = UiText.Res(R.string.share_hub_ready),
        subtitle = UiText.Plain(connection.peers.first().name),
        status = StatusTone.ACTIVE,
        badgeCount = historyCount,
    )

    else -> HubCardSummary(
        headline = UiText.Res(R.string.share_hub_idle),
        subtitle = UiText.Res(R.string.share_hub_subtitle_idle),
        status = StatusTone.NEUTRAL,
    )
}
