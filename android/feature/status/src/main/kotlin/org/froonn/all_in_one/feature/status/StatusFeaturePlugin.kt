package org.froonn.all_in_one.feature.status

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Laptop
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
import org.froonn.all_in_one.feature.status.data.StatusRepository
import org.froonn.all_in_one.feature.status.model.StatusStorageState
import org.froonn.all_in_one.feature.status.model.formatCompactUptime
import org.froonn.all_in_one.feature.status.sync.StatusCommandDispatcher
import org.froonn.all_in_one.feature.status.ui.StatusScreen
import org.froonn.all_in_one.feature.status.ui.StatusViewModel
import org.koin.androidx.compose.koinViewModel

@Serializable
data object StatusRoute

class StatusFeaturePlugin(
    private val messenger: BridgeMessenger,
    private val repository: StatusRepository,
    private val dispatcher: StatusCommandDispatcher,
) : FeaturePlugin {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val isRefreshing = MutableStateFlow(false)

    override val metadata = FeatureMetadata(
        id = FeatureId("status"),
        title = UiText.Res(R.string.status_feature_title),
        category = FeatureCategory.SYSTEM,
        cardSize = HubCardSize.WIDE,
        defaultOrder = 50,
        requiresBridge = false,
    )

    override val icon: ImageVector = Icons.Rounded.Laptop

    private val hubSummary: StateFlow<HubCardSummary> = combine(
        messenger.connectionState,
        repository.state,
        isRefreshing,
    ) { conn, storage, busy ->
        buildHubSummary(conn, storage, busy)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = buildHubSummary(messenger.connectionState.value, StatusStorageState(), false),
    )

    override fun observeHubSummary(): StateFlow<HubCardSummary> = hubSummary

    override fun onQuickAction() {
        if (isRefreshing.value) return
        scope.launch {
            isRefreshing.value = true
            try {
                dispatcher.requestLaptopTelemetry()
                dispatcher.refreshVpsStatus()
            } finally {
                isRefreshing.value = false
            }
        }
    }

    override fun navigateToFeature(navController: NavHostController) {
        navController.navigate(StatusRoute)
    }

    override fun registerNavigation(builder: NavGraphBuilder, navController: NavHostController) {
        builder.composable<StatusRoute> {
            val viewModel: StatusViewModel = koinViewModel()
            StatusScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
            )
        }
    }
}

private fun buildHubSummary(
    connection: BridgeConnectionState,
    storage: StatusStorageState,
    busy: Boolean,
): HubCardSummary {
    val laptop = storage.cachedLaptop
    val vps = storage.cachedVps
    val online = connection.isRunning && connection.peers.isNotEmpty()
    val quickAction = QuickActionState(
        kind = QuickActionKind.REFRESH,
        contentDescription = UiText.Res(R.string.status_refresh_cd),
        isBusy = busy,
    )

    if (laptop == null && vps == null) {
        return HubCardSummary(
            headline = UiText.Res(R.string.status_hub_no_data),
            subtitle = UiText.Res(R.string.status_hub_subtitle_empty),
            status = StatusTone.NEUTRAL,
            quickAction = quickAction,
        )
    }

    val headline = if (laptop != null) {
        buildString {
            append("${laptop.batteryPercent}%")
            if (laptop.isCharging) append(" ⚡")
            laptop.cpuTempC?.let { append(" · ${it}°C") }
        }
    } else {
        "VPS ${formatCompactUptime(vps!!.uptimeSec)}"
    }

    val subtitleParts = buildList {
        laptop?.powerProfile?.let { add(it.wireValue) }
        laptop?.gpuMode?.let { add(it.wireValue) }
        vps?.let { add("VPS ${formatCompactUptime(it.uptimeSec)}") }
        if (!online && laptop != null) add("cache")
    }

    val isLowBattery = laptop != null && !laptop.isCharging &&
        laptop.batteryPercent <= storage.settings.laptopLowBatteryThreshold
    val tone = when {
        isLowBattery -> StatusTone.WARNING
        online -> StatusTone.ACTIVE
        vps?.wgUp == true -> StatusTone.INFO
        else -> StatusTone.NEUTRAL
    }

    return HubCardSummary(
        headline = UiText.Plain(headline),
        subtitle = if (subtitleParts.isNotEmpty()) UiText.Plain(subtitleParts.joinToString(" · ")) else null,
        status = tone,
        quickAction = quickAction,
    )
}
