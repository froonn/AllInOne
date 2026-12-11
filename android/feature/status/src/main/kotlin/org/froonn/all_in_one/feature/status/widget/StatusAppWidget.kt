package org.froonn.all_in_one.feature.status.widget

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
import org.froonn.all_in_one.feature.status.R
import org.froonn.all_in_one.feature.status.data.StatusRepository
import org.froonn.all_in_one.feature.status.data.StatusWidgetUpdater
import org.froonn.all_in_one.feature.status.model.StatusStorageState
import org.froonn.all_in_one.feature.status.model.formatCompactUptime
import org.froonn.all_in_one.feature.status.sync.StatusCommandDispatcher
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class StatusAppWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StatusAppWidget()
}

class GlanceStatusWidgetUpdater(
    private val context: Context,
) : StatusWidgetUpdater {
    override suspend fun updateAll() {
        runCatching { StatusAppWidget().updateAll(context) }
    }
}

class StatusAppWidget : GlanceAppWidget(), KoinComponent {

    private val repository: StatusRepository by inject()

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val storage = runCatching { repository.state.first() }.getOrNull() ?: StatusStorageState()
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)

        provideContent {
            GlanceTheme {
                StatusWidgetContent(
                    storage = storage,
                    launchIntent = launchIntent,
                )
            }
        }
    }
}

@Composable
private fun StatusWidgetContent(
    storage: StatusStorageState,
    launchIntent: Intent?,
) {
    val context = LocalContext.current
    val laptop = storage.cachedLaptop
    val vps = storage.cachedVps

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
                text = laptop?.host ?: context.getString(R.string.status_widget_label),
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
                    .clickable(actionRunCallback<RefreshStatusWidgetAction>()),
            )
        }

        Spacer(modifier = GlanceModifier.height(4.dp))

        val headline = if (laptop != null) {
            buildString {
                append("${laptop.batteryPercent}%")
                if (laptop.isCharging) append(" ⚡")
                laptop.cpuTempC?.let { append(" · ${it}°C") }
            }
        } else {
            context.getString(R.string.status_widget_no_data)
        }

        val isLow = laptop != null && !laptop.isCharging &&
            laptop.batteryPercent <= storage.settings.laptopLowBatteryThreshold

        Text(
            text = headline,
            style = TextStyle(
                color = if (isLow) GlanceTheme.colors.error else GlanceTheme.colors.onSurface,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )

        val subtitle = buildList {
            laptop?.powerProfile?.let { add(it.wireValue) }
            laptop?.gpuMode?.let { add(it.wireValue) }
            vps?.let { add("VPS ${formatCompactUptime(it.uptimeSec)}") }
        }.joinToString(" · ")

        if (subtitle.isNotEmpty()) {
            Spacer(modifier = GlanceModifier.height(2.dp))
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

class RefreshStatusWidgetAction : ActionCallback, KoinComponent {
    private val dispatcher: StatusCommandDispatcher by inject()

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        dispatcher.requestLaptopTelemetry()
        dispatcher.refreshVpsStatus()
        StatusAppWidget().updateAll(context)
    }
}
