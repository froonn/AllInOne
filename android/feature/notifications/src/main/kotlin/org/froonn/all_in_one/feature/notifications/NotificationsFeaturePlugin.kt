package org.froonn.all_in_one.feature.notifications

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsActive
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
import org.froonn.all_in_one.core.model.PermissionRequirement
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.model.SystemPermissionId
import org.froonn.all_in_one.core.model.UiText
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.feature.notifications.data.NotificationsEventLog
import org.froonn.all_in_one.feature.notifications.data.NotificationsRepository
import org.froonn.all_in_one.feature.notifications.model.NotificationsSettings
import org.froonn.all_in_one.feature.notifications.ui.NotificationsScreen
import org.froonn.all_in_one.feature.notifications.ui.NotificationsViewModel
import org.koin.androidx.compose.koinViewModel

@Serializable
data object NotificationsRoute

class NotificationsFeaturePlugin(
    private val messenger: BridgeMessenger,
    private val repository: NotificationsRepository,
    private val eventLog: NotificationsEventLog,
) : FeaturePlugin {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val metadata = FeatureMetadata(
        id = FeatureId("notifications"),
        title = UiText.Res(R.string.notif_feature_title),
        category = FeatureCategory.DESKTOP_BRIDGE,
        cardSize = HubCardSize.COMPACT,
        defaultOrder = 35,
        requiresBridge = true,
    )

    override val icon: ImageVector = Icons.Rounded.NotificationsActive

    override val requiredPermissions: List<PermissionRequirement> = listOf(
        PermissionRequirement(
            id = SystemPermissionId.NOTIFICATION_LISTENER,
            title = "Notification access",
            rationale = "Needed to forward incoming calls and 2FA OTP codes to PC.",
            requiredBy = setOf(metadata.id),
            isOptional = true,
        ),
        PermissionRequirement(
            id = SystemPermissionId.ACCESS_NOTIFICATION_POLICY,
            title = "Do Not Disturb access",
            rationale = "Needed for bidirectional Do Not Disturb sync with PC.",
            requiredBy = setOf(metadata.id),
            isOptional = true,
        ),
    )

    private val hubSummary: StateFlow<HubCardSummary> = combine(
        messenger.connectionState,
        repository.settings,
        eventLog.entries,
    ) { conn, settings, events ->
        buildHubSummary(conn, settings, events.size)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = buildHubSummary(messenger.connectionState.value, NotificationsSettings(), 0),
    )

    override fun observeHubSummary(): StateFlow<HubCardSummary> = hubSummary

    override fun navigateToFeature(navController: NavHostController) {
        navController.navigate(NotificationsRoute)
    }

    override fun registerNavigation(builder: NavGraphBuilder, navController: NavHostController) {
        builder.composable<NotificationsRoute> {
            val viewModel: NotificationsViewModel = koinViewModel()
            NotificationsScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
            )
        }
    }
}

private fun buildHubSummary(
    connection: BridgeConnectionState,
    settings: NotificationsSettings,
    eventsCount: Int,
): HubCardSummary {
    val activeFeatures = listOfNotNull(
        "Calls".takeIf { settings.forwardCalls },
        "2FA".takeIf { settings.forwardOtpCodes },
        "DND".takeIf { settings.syncDnd },
    )
    if (activeFeatures.isEmpty()) {
        return HubCardSummary(
            headline = UiText.Res(R.string.notif_hub_off),
            subtitle = UiText.Res(R.string.notif_hub_subtitle_all_off),
            status = StatusTone.NEUTRAL,
        )
    }
    return if (connection.isRunning && connection.peers.isNotEmpty()) {
        HubCardSummary(
            headline = UiText.Res(R.string.notif_hub_active),
            subtitle = UiText.Plain(activeFeatures.joinToString(" · ")),
            status = StatusTone.ACTIVE,
            badgeCount = eventsCount,
        )
    } else {
        HubCardSummary(
            headline = UiText.Res(R.string.notif_hub_standby),
            subtitle = UiText.Plain(activeFeatures.joinToString(" · ")),
            status = StatusTone.NEUTRAL,
        )
    }
}
