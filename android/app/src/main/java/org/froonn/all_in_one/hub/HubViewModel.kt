package org.froonn.all_in_one.hub

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import org.froonn.all_in_one.R
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeController
import org.froonn.all_in_one.core.bridge.BridgeTransport
import org.froonn.all_in_one.core.data.settings.AppSettingsRepository
import org.froonn.all_in_one.core.model.FeatureId
import org.froonn.all_in_one.core.model.FeatureMetadata
import org.froonn.all_in_one.core.model.HubCardSummary
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.model.UiText
import org.froonn.all_in_one.core.ui.components.BridgeBannerModel
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin

data class HubToolItem(
    val metadata: FeatureMetadata,
    val icon: ImageVector,
    val summary: HubCardSummary,
)

data class HubUiState(
    val bridgeBanner: BridgeBannerModel = BridgeBannerModel(
        title = UiText.Res(R.string.bridge_banner_title_unavailable),
        subtitle = UiText.Res(R.string.bridge_banner_subtitle_unavailable),
        statusLabel = UiText.Res(R.string.bridge_banner_status_pending),
        statusTone = StatusTone.NEUTRAL,
        actionLabel = null,
        isActionEnabled = false,
    ),
    val tools: List<HubToolItem> = emptyList(),
    val hiddenToolsCount: Int = 0,
)

class HubViewModel(
    private val plugins: List<FeaturePlugin>,
    settingsRepository: AppSettingsRepository,
    private val bridgeController: BridgeController,
) : ViewModel() {

    private val pluginSummariesFlow: StateFlow<Map<FeatureId, HubCardSummary>> =
        if (plugins.isEmpty()) {
            MutableStateFlow(emptyMap())
        } else {
            combine(plugins.map { plugin -> plugin.observeHubSummary() }) { summaries ->
                plugins.indices.associate { index -> plugins[index].metadata.id to summaries[index] }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = plugins.associate { it.metadata.id to it.observeHubSummary().value },
            )
        }

    val uiState: StateFlow<HubUiState> = combine(
        settingsRepository.settings,
        bridgeController.connectionState,
        pluginSummariesFlow,
    ) { settings, bridgeState, summaries ->
        val orderIndex = settings.featureOrder.withIndex().associate { it.value to it.index }

        val sortedPlugins = plugins.sortedWith(
            compareBy<FeaturePlugin> { orderIndex[it.metadata.id.value] ?: Int.MAX_VALUE }
                .thenBy { it.metadata.defaultOrder }
                .thenBy { it.metadata.id.value },
        )

        val visibleItems = sortedPlugins
            .filterNot { it.metadata.id.value in settings.hiddenFeatureIds }
            .map { plugin ->
                HubToolItem(
                    metadata = plugin.metadata,
                    icon = plugin.icon,
                    summary = summaries[plugin.metadata.id]
                        ?: HubCardSummary(headline = UiText.Res(R.string.hub_tool_ready)),
                )
            }

        HubUiState(
            bridgeBanner = bridgeState.toBannerModel(),
            tools = visibleItems,
            hiddenToolsCount = sortedPlugins.size - visibleItems.size,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HubUiState(),
    )

    fun onToggleBridge() {
        bridgeController.toggle()
    }

    fun onToolQuickAction(featureId: FeatureId) {
        plugins.firstOrNull { it.metadata.id == featureId }?.onQuickAction()
    }

    fun findPlugin(featureId: FeatureId): FeaturePlugin? =
        plugins.firstOrNull { it.metadata.id == featureId }
}

private fun BridgeConnectionState.toBannerModel(): BridgeBannerModel {
    if (!isAvailable) {
        return BridgeBannerModel(
            title = UiText.Res(R.string.bridge_banner_title_unavailable),
            subtitle = UiText.Res(R.string.bridge_banner_subtitle_unavailable),
            statusLabel = UiText.Res(R.string.bridge_banner_status_pending),
            statusTone = StatusTone.NEUTRAL,
            actionLabel = null,
            isActionEnabled = false,
        )
    }

    if (!isRunning) {
        return BridgeBannerModel(
            title = UiText.Res(R.string.bridge_banner_title_off),
            subtitle = UiText.Res(R.string.bridge_banner_subtitle_off, listOf(port)),
            statusLabel = UiText.Res(R.string.bridge_banner_status_off),
            statusTone = StatusTone.NEUTRAL,
            actionLabel = UiText.Res(R.string.bridge_banner_action_start),
            isActionEnabled = true,
        )
    }

    val transportText = when (activeTransport) {
        BridgeTransport.USB -> UiText.Res(R.string.bridge_transport_usb)
        BridgeTransport.LOCAL_WIFI -> UiText.Res(R.string.bridge_transport_wifi)
        BridgeTransport.WIREGUARD -> UiText.Res(R.string.bridge_transport_wireguard)
        BridgeTransport.NONE -> UiText.Res(R.string.bridge_transport_waiting)
    }

    val subtitleParts = buildList {
        add(transportText)
        latencyMs?.let { add(UiText.Res(R.string.bridge_latency_ms, listOf(it))) }
        if (webDavEnabled) add(UiText.Plain("WebDAV"))
    }

    val tone = when (activeTransport) {
        BridgeTransport.USB, BridgeTransport.LOCAL_WIFI -> StatusTone.ACTIVE
        BridgeTransport.WIREGUARD -> StatusTone.WARNING
        BridgeTransport.NONE -> StatusTone.INFO
    }

    return BridgeBannerModel(
        title = UiText.Res(R.string.bridge_banner_title_active),
        subtitle = UiText.Composite(subtitleParts, separator = " · "),
        statusLabel = transportText,
        statusTone = tone,
        actionLabel = UiText.Res(R.string.bridge_banner_action_stop),
        isActionEnabled = true,
    )
}
