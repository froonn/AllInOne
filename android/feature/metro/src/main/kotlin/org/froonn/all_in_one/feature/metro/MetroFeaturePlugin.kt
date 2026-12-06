package org.froonn.all_in_one.feature.metro

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsSubway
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
import org.froonn.all_in_one.core.model.FeatureCategory
import org.froonn.all_in_one.core.model.FeatureId
import org.froonn.all_in_one.core.model.FeatureMetadata
import org.froonn.all_in_one.core.model.HubCardSize
import org.froonn.all_in_one.core.model.HubCardSummary
import org.froonn.all_in_one.core.model.QuickActionKind
import org.froonn.all_in_one.core.model.QuickActionState
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin
import org.froonn.all_in_one.feature.metro.data.MetroRepository
import org.froonn.all_in_one.feature.metro.model.MetroStorageState
import org.froonn.all_in_one.feature.metro.model.formatTripsCountRu
import org.froonn.all_in_one.feature.metro.ui.MetroScreen
import org.froonn.all_in_one.feature.metro.ui.MetroTimeFormatter
import org.froonn.all_in_one.feature.metro.ui.MetroViewModel
import org.koin.androidx.compose.koinViewModel

@Serializable
data object MetroRoute

class MetroFeaturePlugin(
    private val repository: MetroRepository,
) : FeaturePlugin {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val isQuickRefreshing = MutableStateFlow(false)

    override val metadata = FeatureMetadata(
        id = FeatureId("metro"),
        title = "Метро",
        category = FeatureCategory.UTILITY,
        cardSize = HubCardSize.COMPACT,
        defaultOrder = 10,
        requiresBridge = false,
    )

    override val icon: ImageVector = Icons.Rounded.DirectionsSubway

    private val hubSummary: StateFlow<HubCardSummary> = combine(
        repository.state,
        isQuickRefreshing,
    ) { storage, refreshing ->
        storage.toHubSummary(isBusy = refreshing)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = HubCardSummary(headline = "Нет карт", subtitle = "Нажмите, чтобы добавить"),
    )

    override fun observeHubSummary(): StateFlow<HubCardSummary> = hubSummary

    override fun onQuickAction() {
        if (isQuickRefreshing.value) return
        scope.launch {
            isQuickRefreshing.value = true
            try {
                repository.refreshAllCards()
            } finally {
                isQuickRefreshing.value = false
            }
        }
    }

    override fun navigateToFeature(navController: NavHostController) {
        navController.navigate(MetroRoute)
    }

    override fun registerNavigation(builder: NavGraphBuilder, navController: NavHostController) {
        builder.composable<MetroRoute> {
            val viewModel: MetroViewModel = koinViewModel()
            MetroScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
            )
        }
    }
}

private fun MetroStorageState.toHubSummary(isBusy: Boolean): HubCardSummary {
    val primary = cards.firstOrNull()
        ?: return HubCardSummary(
            headline = "Нет карт",
            subtitle = "Нажмите, чтобы добавить",
            status = StatusTone.NEUTRAL,
        )

    val quickAction = QuickActionState(
        kind = QuickActionKind.REFRESH,
        contentDescription = "Обновить проездной",
        isBusy = isBusy,
    )

    val cache = primary.cache
        ?: return HubCardSummary(
            headline = primary.name,
            subtitle = "Нажмите ↻ для проверки",
            status = StatusTone.INFO,
            quickAction = quickAction,
        )

    val time = MetroTimeFormatter.formatShort(cache.updatedAtMillis)
    if (!cache.cardFound) {
        return HubCardSummary(
            headline = "Не найдена",
            subtitle = "Обн. $time",
            status = StatusTone.ERROR,
            quickAction = quickAction,
        )
    }

    val trips = cache.remainingTrips
    return if (trips != null) {
        val tone = if (lowTripsThreshold > 0 && trips <= lowTripsThreshold) {
            StatusTone.WARNING
        } else {
            StatusTone.ACTIVE
        }
        val subtitle = buildString {
            cache.validUntil?.let { append("до $it · ") }
            append(time)
        }
        HubCardSummary(
            headline = formatTripsCountRu(trips),
            subtitle = subtitle,
            status = tone,
            quickAction = quickAction,
        )
    } else {
        HubCardSummary(
            headline = cache.validUntil?.let { "до $it" } ?: "Активен",
            subtitle = "Обн. $time",
            status = StatusTone.ACTIVE,
            quickAction = quickAction,
        )
    }
}
