package org.froonn.all_in_one.hub

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsSubway
import androidx.compose.material.icons.rounded.Hub
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import app.cash.turbine.test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeController
import org.froonn.all_in_one.core.bridge.BridgeTransport
import org.froonn.all_in_one.core.data.settings.AppSettingsRepository
import org.froonn.all_in_one.core.model.AppSettings
import org.froonn.all_in_one.core.model.FeatureCategory
import org.froonn.all_in_one.core.model.FeatureId
import org.froonn.all_in_one.core.model.FeatureMetadata
import org.froonn.all_in_one.core.model.HubCardSummary
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.model.ThemeMode
import org.froonn.all_in_one.core.model.UiText
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HubViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun ordersFiltersAndDispatchesQuickActionsAcrossPlugins() = runTest {
        val settingsRepo = FakeSettingsRepository(
            AppSettings(
                hiddenFeatureIds = setOf("hidden"),
                featureOrder = listOf("bridge", "metro"),
            ),
        )
        val bridgeController = FakeBridgeController()
        val metroPlugin = FakePlugin(
            id = "metro",
            title = "Metro",
            defaultOrder = 10,
            initialHeadline = "14 trips",
        )
        val bridgePlugin = FakePlugin(
            id = "bridge",
            title = "Bridge",
            defaultOrder = 20,
            initialHeadline = "Wi-Fi",
        )
        val hiddenPlugin = FakePlugin(
            id = "hidden",
            title = "Hidden",
            defaultOrder = 5,
            initialHeadline = "Off",
        )

        val viewModel = HubViewModel(
            plugins = listOf(metroPlugin, bridgePlugin, hiddenPlugin),
            settingsRepository = settingsRepo,
            bridgeController = bridgeController,
        )

        viewModel.uiState.test {
            var latest = awaitItem()
            if (latest.tools.isEmpty()) {
                latest = awaitItem()
            }

            assertEquals(listOf("bridge", "metro"), latest.tools.map { it.metadata.id.value })
            assertEquals(1, latest.hiddenToolsCount)
            assertEquals(StatusTone.ACTIVE, latest.bridgeBanner.statusTone)

            viewModel.onToolQuickAction(FeatureId("metro"))
            assertEquals(1, metroPlugin.quickActionCalls)

            metroPlugin.summaryFlow.value = HubCardSummary(
                headline = UiText.Plain("13 trips"),
                status = StatusTone.ACTIVE,
            )
            val updated = awaitItem()
            assertEquals(UiText.Plain("13 trips"), updated.tools.last().summary.headline)

            cancelAndIgnoreRemainingEvents()
        }
    }
}

private class FakePlugin(
    id: String,
    title: String,
    defaultOrder: Int,
    initialHeadline: String,
) : FeaturePlugin {
    override val metadata = FeatureMetadata(
        id = FeatureId(id),
        title = UiText.Plain(title),
        category = FeatureCategory.UTILITY,
        defaultOrder = defaultOrder,
    )
    override val icon = if (id == "metro") Icons.Rounded.DirectionsSubway else Icons.Rounded.Hub

    val summaryFlow = MutableStateFlow(HubCardSummary(headline = UiText.Plain(initialHeadline)))
    var quickActionCalls = 0

    override fun observeHubSummary(): StateFlow<HubCardSummary> = summaryFlow.asStateFlow()
    override fun onQuickAction() {
        quickActionCalls++
    }

    override fun navigateToFeature(navController: NavHostController) = Unit
    override fun registerNavigation(builder: NavGraphBuilder, navController: NavHostController) = Unit
}

private class FakeBridgeController : BridgeController {
    private val state = MutableStateFlow(
        BridgeConnectionState(
            isRunning = true,
            isAvailable = true,
            activeTransport = BridgeTransport.LOCAL_WIFI,
            latencyMs = 2,
            webDavEnabled = true,
        ),
    )
    override val connectionState: StateFlow<BridgeConnectionState> = state.asStateFlow()
    override fun start() {
        state.value = state.value.copy(isRunning = true)
    }

    override fun stop() {
        state.value = state.value.copy(isRunning = false)
    }
}

private class FakeSettingsRepository(initial: AppSettings) : AppSettingsRepository {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state.asStateFlow()

    override suspend fun setThemeMode(mode: ThemeMode) {
        state.value = state.value.copy(themeMode = mode)
    }

    override suspend fun setDynamicColor(enabled: Boolean) {
        state.value = state.value.copy(dynamicColor = enabled)
    }

    override suspend fun setAmoledBlack(enabled: Boolean) {
        state.value = state.value.copy(amoledBlack = enabled)
    }

    override suspend fun setFeatureVisible(id: FeatureId, visible: Boolean) {
        val next = state.value.hiddenFeatureIds.toMutableSet()
        if (visible) next.remove(id.value) else next.add(id.value)
        state.value = state.value.copy(hiddenFeatureIds = next)
    }

    override suspend fun setFeatureOrder(order: List<FeatureId>) {
        state.value = state.value.copy(featureOrder = order.map { it.value })
    }
}
