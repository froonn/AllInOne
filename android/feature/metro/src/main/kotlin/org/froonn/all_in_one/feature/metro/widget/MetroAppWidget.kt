package org.froonn.all_in_one.feature.metro.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import kotlinx.coroutines.flow.first
import org.froonn.all_in_one.feature.metro.R
import org.froonn.all_in_one.feature.metro.data.MetroRepository
import org.froonn.all_in_one.feature.metro.data.MetroWidgetUpdater
import org.froonn.all_in_one.feature.metro.model.MetroCard
import org.froonn.all_in_one.feature.metro.model.MetroCardAlert
import org.froonn.all_in_one.feature.metro.model.MetroExpiryCalculator
import org.froonn.all_in_one.feature.metro.model.MetroStorageState
import org.froonn.all_in_one.feature.metro.ui.MetroTimeFormatter
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class MetroAppWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MetroAppWidget()
}

class GlanceMetroWidgetUpdater(
    private val context: Context,
) : MetroWidgetUpdater {
    override suspend fun updateAll() {
        runCatching { MetroAppWidget().updateAll(context) }
    }
}

class MetroAppWidget : GlanceAppWidget(), KoinComponent {

    private val repository: MetroRepository by inject()

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val storageState = runCatching { repository.state.first() }.getOrNull()
        val primaryCard = storageState?.cards?.firstOrNull()
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)

        provideContent {
            GlanceTheme {
                MetroWidgetContent(
                    card = primaryCard,
                    lowTripsThresholds = storageState?.effectiveTripThresholds
                        ?: MetroStorageState.DEFAULT_TRIP_THRESHOLDS,
                    lowDaysThresholds = storageState?.effectiveDayThresholds
                        ?: MetroStorageState.DEFAULT_DAY_THRESHOLDS,
                    launchIntent = launchIntent,
                )
            }
        }
    }
}

@Composable
private fun MetroWidgetContent(
    card: MetroCard?,
    lowTripsThresholds: List<Int>,
    lowDaysThresholds: List<Int>,
    launchIntent: Intent?,
) {
    val context = LocalContext.current
    val rootModifier = GlanceModifier
        .fillMaxSize()
        .cornerRadius(22.dp)
        .background(GlanceTheme.colors.surface)
        .padding(horizontal = 14.dp, vertical = 12.dp)
        .let { base ->
            if (launchIntent != null) base.clickable(actionStartActivity(launchIntent)) else base
        }

    Column(
        modifier = rootModifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = card?.name ?: context.getString(R.string.metro_widget_label),
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
                modifier = GlanceModifier.defaultWeight(),
                maxLines = 1,
            )
            Spacer(modifier = GlanceModifier.width(8.dp))
            Text(
                text = "↻",
                style = TextStyle(
                    color = GlanceTheme.colors.primary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                ),
                modifier = GlanceModifier
                    .cornerRadius(12.dp)
                    .background(GlanceTheme.colors.primaryContainer)
                    .padding(horizontal = 10.dp, vertical = 2.dp)
                    .clickable(actionRunCallback<RefreshMetroWidgetAction>()),
            )
        }

        Spacer(modifier = GlanceModifier.height(4.dp))

        val cache = card?.cache
        val headline = when {
            card == null -> context.getString(R.string.metro_widget_add_card)
            cache == null -> context.getString(R.string.metro_widget_tap_refresh)
            !cache.cardFound -> context.getString(R.string.metro_headline_not_found)
            cache.remainingTrips != null ->
                context.resources.getQuantityString(
                    R.plurals.metro_trips_count,
                    cache.remainingTrips,
                    cache.remainingTrips,
                )
            cache.validUntil != null ->
                context.getString(R.string.metro_valid_until_short, cache.validUntil)
            else -> cache.rawSummary.ifBlank { context.getString(R.string.metro_headline_no_data) }
        }

        val alert = MetroExpiryCalculator.evaluateAlert(
            cache = cache,
            lowTripsThresholds = lowTripsThresholds,
            lowDaysThresholds = lowDaysThresholds,
        )
        val isAlert = alert !is MetroCardAlert.None
        Text(
            text = headline,
            style = TextStyle(
                color = if (isAlert) GlanceTheme.colors.error else GlanceTheme.colors.onSurface,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )

        if (cache != null) {
            Spacer(modifier = GlanceModifier.height(2.dp))
            val time = MetroTimeFormatter.formatShort(cache.updatedAtMillis)
            val subtitle = buildString {
                if (cache.remainingTrips != null && cache.validUntil != null) {
                    append(context.getString(R.string.metro_valid_until_short, cache.validUntil))
                    append(" · ")
                }
                append(context.getString(R.string.metro_updated_short, time))
            }
            Text(
                text = subtitle,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 11.sp,
                ),
                maxLines = 1,
            )
        }
    }
}

class RefreshMetroWidgetAction : ActionCallback, KoinComponent {
    private val repository: MetroRepository by inject()

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        repository.refreshAllCards()
        MetroAppWidget().updateAll(context)
    }
}
