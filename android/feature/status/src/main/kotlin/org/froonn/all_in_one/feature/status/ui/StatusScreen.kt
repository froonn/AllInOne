package org.froonn.all_in_one.feature.status.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.ui.components.AllInOneScaffold
import org.froonn.all_in_one.core.ui.components.SectionCard
import org.froonn.all_in_one.core.ui.components.SectionDivider
import org.froonn.all_in_one.core.ui.components.SectionHeader
import org.froonn.all_in_one.core.ui.components.SettingsActionRow
import org.froonn.all_in_one.core.ui.components.SettingsSwitchRow
import org.froonn.all_in_one.core.ui.components.StatusPill
import org.froonn.all_in_one.core.ui.components.rememberReplacingSnackbar
import org.froonn.all_in_one.core.ui.theme.monospace
import org.froonn.all_in_one.core.ui.theme.tabular
import org.froonn.all_in_one.feature.status.R
import org.froonn.all_in_one.feature.status.model.LaptopGpuMode
import org.froonn.all_in_one.feature.status.model.LaptopPowerProfile
import org.froonn.all_in_one.feature.status.model.LaptopSystemPowerMode
import org.froonn.all_in_one.feature.status.model.LaptopTelemetry
import org.froonn.all_in_one.feature.status.model.VpsStatusSnapshot
import org.froonn.all_in_one.feature.status.model.formatCompactUptime

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatusScreen(
    viewModel: StatusViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = rememberReplacingSnackbar()

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            val msg = when (effect) {
                StatusEffect.CommandFailed -> context.getString(R.string.status_msg_command_failed)
                StatusEffect.LaptopOffline -> context.getString(R.string.status_msg_laptop_offline)
                is StatusEffect.VpsMessage -> effect.text
                is StatusEffect.ServiceRestarted -> context.getString(R.string.status_msg_restarted, effect.name)
            }
            snackbar.show(msg)
        }
    }

    AllInOneScaffold(
        title = stringResource(R.string.status_screen_title),
        onNavigateBack = onNavigateBack,
        snackbarHostState = snackbar.hostState,
        actions = {
            IconButton(onClick = viewModel::refreshAll) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.status_refresh_cd),
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                LaptopTelemetryCard(
                    laptop = state.laptop,
                    isOnline = state.isLaptopOnline,
                    lowThreshold = state.settings.laptopLowBatteryThreshold,
                )
            }

            item {
                SectionHeader(title = stringResource(R.string.status_section_power))
                SectionCard {
                    SettingsSwitchRow(
                        title = stringResource(R.string.status_sync_power_modes_title),
                        subtitle = stringResource(R.string.status_sync_power_modes_subtitle),
                        icon = Icons.Rounded.Sync,
                        checked = state.settings.syncPowerModes,
                        onCheckedChange = viewModel::setSyncPowerModes,
                    )

                    SectionDivider()

                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.status_power_profile_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            LaptopPowerProfile.entries.forEachIndexed { index, profile ->
                                SegmentedButton(
                                    selected = state.laptop?.powerProfile == profile,
                                    enabled = state.isLaptopOnline,
                                    onClick = { viewModel.setPowerProfile(profile) },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = LaptopPowerProfile.entries.size,
                                    ),
                                    label = { Text(profile.wireValue, maxLines = 1) },
                                )
                            }
                        }
                    }

                    SectionDivider()

                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.status_system_power_mode_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            LaptopSystemPowerMode.entries.forEachIndexed { index, mode ->
                                val labelRes = when (mode) {
                                    LaptopSystemPowerMode.POWER_SAVER -> R.string.status_sys_mode_saver
                                    LaptopSystemPowerMode.BALANCED -> R.string.status_sys_mode_balanced
                                    LaptopSystemPowerMode.PERFORMANCE -> R.string.status_sys_mode_performance
                                }
                                SegmentedButton(
                                    selected = state.laptop?.systemPowerMode == mode,
                                    enabled = state.isLaptopOnline,
                                    onClick = { viewModel.setSystemPowerMode(mode) },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = LaptopSystemPowerMode.entries.size,
                                    ),
                                    label = { Text(stringResource(labelRes), maxLines = 1) },
                                )
                            }
                        }
                    }

                    SectionDivider()

                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.status_charge_limit_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(60, 80, 100).forEach { limit ->
                                FilterChip(
                                    selected = state.laptop?.chargeLimitPercent == limit,
                                    enabled = state.isLaptopOnline,
                                    onClick = { viewModel.setChargeLimit(limit) },
                                    label = { Text("$limit%") },
                                )
                            }
                        }
                    }

                    SectionDivider()

                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.status_gpu_mode_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            LaptopGpuMode.entries.forEachIndexed { index, mode ->
                                SegmentedButton(
                                    selected = state.laptop?.gpuMode == mode,
                                    enabled = state.isLaptopOnline,
                                    onClick = { viewModel.setGpuMode(mode) },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = LaptopGpuMode.entries.size,
                                    ),
                                    label = { Text(mode.wireValue) },
                                )
                            }
                        }
                    }
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.status_section_alerts))
                SectionCard {
                    SettingsSwitchRow(
                        title = stringResource(R.string.status_alerts_enable_title),
                        subtitle = stringResource(R.string.status_alerts_enable_subtitle),
                        icon = Icons.Rounded.BatteryAlert,
                        checked = state.settings.alertsEnabled,
                        onCheckedChange = viewModel::setAlertsEnabled,
                    )

                    SectionDivider()

                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.status_laptop_low_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(15, 20, 25, 30).forEach { pct ->
                                FilterChip(
                                    selected = state.settings.laptopLowBatteryThreshold == pct,
                                    onClick = { viewModel.setLaptopLowThreshold(pct) },
                                    label = { Text("≤ $pct%") },
                                )
                            }
                        }
                    }

                    SectionDivider()

                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.status_phone_high_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(80, 85, 90, 95).forEach { pct ->
                                FilterChip(
                                    selected = state.settings.phoneHighBatteryThreshold == pct,
                                    onClick = { viewModel.setPhoneHighThreshold(pct) },
                                    label = { Text("≥ $pct%") },
                                )
                            }
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionHeader(title = stringResource(R.string.status_section_vps))
                    IconButton(onClick = viewModel::openVpsConfigSheet, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.status_vps_config_cd),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                SectionCard {
                    if (state.settings.vpsEndpointUrl.isBlank()) {
                        SettingsActionRow(
                            title = stringResource(R.string.status_vps_setup_title),
                            subtitle = stringResource(R.string.status_vps_setup_subtitle),
                            icon = Icons.Rounded.Dns,
                            onClick = viewModel::openVpsConfigSheet,
                        )
                    } else {
                        VpsSummaryContent(
                            vps = state.vps,
                            endpointUrl = state.settings.vpsEndpointUrl,
                            onRestartService = viewModel::restartVpsService,
                        )
                    }
                }
            }
        }
    }

    if (state.showVpsConfigSheet) {
        VpsConfigBottomSheet(
            initialUrl = state.settings.vpsEndpointUrl,
            initialToken = state.settings.vpsBearerToken,
            onSave = viewModel::saveVpsConfig,
            onDismiss = viewModel::dismissVpsConfigSheet,
        )
    }
}

@Composable
private fun LaptopTelemetryCard(
    laptop: LaptopTelemetry?,
    isOnline: Boolean,
    lowThreshold: Int,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.Laptop, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = laptop?.host ?: stringResource(R.string.status_laptop_default_name),
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                val isLow = laptop != null && !laptop.isCharging && laptop.batteryPercent <= lowThreshold
                StatusPill(
                    label = when {
                        isOnline -> stringResource(R.string.status_online)
                        laptop != null -> stringResource(R.string.status_cached)
                        else -> stringResource(R.string.status_offline)
                    },
                    tone = when {
                        isLow -> StatusTone.WARNING
                        isOnline -> StatusTone.ACTIVE
                        else -> StatusTone.NEUTRAL
                    },
                )
            }

            if (laptop == null) {
                Text(
                    text = stringResource(R.string.status_laptop_waiting),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    MetricBlock(
                        label = stringResource(R.string.status_metric_battery),
                        value = "${laptop.batteryPercent}%${if (laptop.isCharging) " ⚡" else ""}",
                    )
                    MetricBlock(
                        label = stringResource(R.string.status_metric_cpu),
                        value = laptop.cpuTempC?.let { "${it}°C" } ?: "—",
                    )
                    MetricBlock(
                        label = stringResource(R.string.status_metric_fan),
                        value = laptop.fanRpm?.let { "$it RPM" } ?: "—",
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricBlock(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.tabular(),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun VpsSummaryContent(
    vps: VpsStatusSnapshot?,
    endpointUrl: String,
    onRestartService: (String) -> Unit,
) {
    Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = vps?.host ?: "VPS",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = endpointUrl,
                    style = MaterialTheme.typography.bodySmall.monospace(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusPill(
                label = if (vps?.wgUp == true) "WG UP" else "—",
                tone = if (vps?.wgUp == true) StatusTone.ACTIVE else StatusTone.NEUTRAL,
            )
        }

        if (vps != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                MetricBlock(stringResource(R.string.status_vps_uptime), formatCompactUptime(vps.uptimeSec))
                MetricBlock(stringResource(R.string.status_vps_load), String.format(Locale.US, "%.2f", vps.load1m))
                MetricBlock(stringResource(R.string.status_vps_disk), "${vps.diskUsedPercent}%")
            }
        }
    }

    if (vps != null && vps.services.isNotEmpty()) {
        vps.services.forEach { svc ->
            SectionDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = svc.name,
                    style = MaterialTheme.typography.bodyMedium.monospace(),
                    modifier = Modifier.weight(1f),
                )
                StatusPill(
                    label = if (svc.active) "active" else "down",
                    tone = if (svc.active) StatusTone.ACTIVE else StatusTone.ERROR,
                )
                IconButton(
                    onClick = { onRestartService(svc.name) },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = stringResource(R.string.status_vps_restart_cd),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VpsConfigBottomSheet(
    initialUrl: String,
    initialToken: String,
    onSave: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var urlDraft by remember(initialUrl) { mutableStateOf(initialUrl) }
    var tokenDraft by remember(initialToken) { mutableStateOf(initialToken) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.status_vps_sheet_title),
                style = MaterialTheme.typography.titleLarge,
            )
            OutlinedTextField(
                value = urlDraft,
                onValueChange = { urlDraft = it },
                label = { Text(stringResource(R.string.status_vps_url_hint)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.monospace(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = tokenDraft,
                onValueChange = { tokenDraft = it },
                label = { Text(stringResource(R.string.status_vps_token_hint)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.monospace(),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { onSave(urlDraft, tokenDraft) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.status_vps_save))
            }
        }
    }
}
