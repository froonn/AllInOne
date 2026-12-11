package org.froonn.all_in_one.feature.clipboard

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.model.FeatureCategory
import org.froonn.all_in_one.core.model.FeatureId
import org.froonn.all_in_one.core.model.FeatureMetadata
import org.froonn.all_in_one.core.model.HubCardSize
import org.froonn.all_in_one.core.model.HubCardSummary
import org.froonn.all_in_one.core.model.QuickActionKind
import org.froonn.all_in_one.core.model.QuickActionState
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.model.UiText
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.feature.clipboard.data.ClipboardRepository
import org.froonn.all_in_one.feature.clipboard.model.ClipboardStorageState
import org.froonn.all_in_one.feature.clipboard.sync.ClipboardSyncManager
import org.froonn.all_in_one.feature.clipboard.ui.ClipboardScreen
import org.froonn.all_in_one.feature.clipboard.ui.ClipboardViewModel
import org.koin.androidx.compose.koinViewModel

@Serializable
data object ClipboardRoute

class ClipboardFeaturePlugin(
    private val messenger: BridgeMessenger,
    private val repository: ClipboardRepository,
    private val syncManager: ClipboardSyncManager,
) : FeaturePlugin {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val isPushing = MutableStateFlow(false)

    override val metadata = FeatureMetadata(
        id = FeatureId("clipboard"),
        title = UiText.Res(R.string.clipboard_feature_title),
        category = FeatureCategory.DESKTOP_BRIDGE,
        cardSize = HubCardSize.COMPACT,
        defaultOrder = 30,
        requiresBridge = true,
    )

    override val icon: ImageVector = Icons.Rounded.ContentPaste

    private val hubSummary: StateFlow<HubCardSummary> = combine(
        messenger.connectionState,
        repository.state,
        isPushing,
    ) { connection, storage, busy ->
        buildHubSummary(connection, storage, busy)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = buildHubSummary(
            messenger.connectionState.value,
            ClipboardStorageState(),
            busy = false,
        ),
    )

    override fun observeHubSummary(): StateFlow<HubCardSummary> = hubSummary

    override fun onQuickAction() {
        if (isPushing.value) return
        scope.launch {
            isPushing.value = true
            try {
                syncManager.pushSystemClipboard()
            } finally {
                isPushing.value = false
            }
        }
    }

    override fun navigateToFeature(navController: NavHostController) {
        navController.navigate(ClipboardRoute)
    }

    override fun registerNavigation(builder: NavGraphBuilder, navController: NavHostController) {
        builder.composable<ClipboardRoute> {
            val viewModel: ClipboardViewModel = koinViewModel()
            ClipboardScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
            )
        }
    }
}

private fun buildHubSummary(
    connection: BridgeConnectionState,
    storage: ClipboardStorageState,
    busy: Boolean,
): HubCardSummary {
    val peers = connection.peers
    val historyCount = storage.items.size
    val quickAction = if (connection.isRunning && peers.isNotEmpty()) {
        QuickActionState(
            kind = QuickActionKind.SEND,
            contentDescription = UiText.Res(R.string.clipboard_quick_send_cd),
            isBusy = busy,
        )
    } else {
        null
    }

    return when {
        !connection.isRunning -> HubCardSummary(
            headline = UiText.Res(R.string.clipboard_hub_bridge_off),
            subtitle = if (historyCount > 0) {
                UiText.Plural(R.plurals.clipboard_history_count, historyCount)
            } else {
                UiText.Res(R.string.clipboard_hub_start_bridge)
            },
            status = StatusTone.NEUTRAL,
        )

        peers.isEmpty() -> HubCardSummary(
            headline = UiText.Res(R.string.clipboard_hub_waiting),
            subtitle = if (historyCount > 0) {
                UiText.Plural(R.plurals.clipboard_history_count, historyCount)
            } else {
                UiText.Res(R.string.clipboard_hub_no_peers)
            },
            status = StatusTone.INFO,
        )

        else -> HubCardSummary(
            headline = UiText.Res(R.string.clipboard_hub_ready),
            subtitle = UiText.Plain(peers.first().name),
            status = StatusTone.ACTIVE,
            quickAction = quickAction,
            badgeCount = historyCount,
        )
    }
}
