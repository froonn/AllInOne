package org.froonn.all_in_one.feature.notifications.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.model.SystemPermissionId
import org.froonn.all_in_one.core.ui.components.AllInOneScaffold
import org.froonn.all_in_one.core.ui.components.SectionCard
import org.froonn.all_in_one.core.ui.components.SectionDivider
import org.froonn.all_in_one.core.ui.components.SectionHeader
import org.froonn.all_in_one.core.ui.components.SettingsActionRow
import org.froonn.all_in_one.core.ui.components.SettingsSwitchRow
import org.froonn.all_in_one.core.ui.theme.monospace
import org.froonn.all_in_one.core.ui.theme.tabular
import org.froonn.all_in_one.feature.notifications.R
import org.froonn.all_in_one.feature.notifications.model.NotificationEventKind
import org.froonn.all_in_one.feature.notifications.model.NotificationEventLogEntry

@Composable
fun NotificationsScreen(
    viewModel: NotificationsViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val revealedOtpIds = remember { mutableStateMapOf<String, Boolean>() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    AllInOneScaffold(
        title = stringResource(R.string.notif_screen_title),
        onNavigateBack = onNavigateBack,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!state.hasNotificationListenerAccess || !state.hasDndPolicyAccess) {
                item {
                    SectionHeader(title = stringResource(R.string.notif_section_permissions))
                    SectionCard {
                        var hasFirst = false
                        if (!state.hasNotificationListenerAccess) {
                            hasFirst = true
                            SettingsActionRow(
                                title = stringResource(R.string.notif_perm_listener_title),
                                subtitle = stringResource(R.string.notif_perm_listener_subtitle),
                                icon = Icons.Rounded.Security,
                                statusLabel = stringResource(R.string.notif_perm_grant),
                                statusTone = StatusTone.WARNING,
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            viewModel.createPermissionIntent(SystemPermissionId.NOTIFICATION_LISTENER),
                                        )
                                    }
                                },
                            )
                        }
                        if (!state.hasDndPolicyAccess) {
                            if (hasFirst) SectionDivider()
                            SettingsActionRow(
                                title = stringResource(R.string.notif_perm_dnd_title),
                                subtitle = stringResource(R.string.notif_perm_dnd_subtitle),
                                icon = Icons.Rounded.DoNotDisturbOn,
                                statusLabel = stringResource(R.string.notif_perm_grant),
                                statusTone = StatusTone.WARNING,
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            viewModel.createPermissionIntent(SystemPermissionId.ACCESS_NOTIFICATION_POLICY),
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.notif_section_calls))
                SectionCard {
                    SettingsSwitchRow(
                        title = stringResource(R.string.notif_calls_forward_title),
                        subtitle = stringResource(R.string.notif_calls_forward_subtitle),
                        icon = Icons.Rounded.Call,
                        checked = state.settings.forwardCalls,
                        onCheckedChange = viewModel::setForwardCalls,
                    )
                    SectionDivider()
                    SettingsSwitchRow(
                        title = stringResource(R.string.notif_calls_pause_media_title),
                        subtitle = stringResource(R.string.notif_calls_pause_media_subtitle),
                        icon = Icons.Rounded.PauseCircleOutline,
                        checked = state.settings.autoPauseMediaOnCall,
                        enabled = state.settings.forwardCalls,
                        onCheckedChange = viewModel::setAutoPauseMediaOnCall,
                    )
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.notif_section_otp))
                SectionCard {
                    SettingsSwitchRow(
                        title = stringResource(R.string.notif_otp_forward_title),
                        subtitle = stringResource(R.string.notif_otp_forward_subtitle),
                        icon = Icons.Rounded.Password,
                        checked = state.settings.forwardOtpCodes,
                        onCheckedChange = viewModel::setForwardOtpCodes,
                    )
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.notif_section_dnd))
                SectionCard {
                    SettingsSwitchRow(
                        title = stringResource(R.string.notif_dnd_sync_title),
                        subtitle = stringResource(R.string.notif_dnd_sync_subtitle),
                        icon = Icons.Rounded.Sync,
                        checked = state.settings.syncDnd,
                        onCheckedChange = viewModel::setSyncDnd,
                    )
                    SectionDivider()
                    SettingsSwitchRow(
                        title = stringResource(R.string.notif_dnd_current_title),
                        subtitle = if (state.hasDndPolicyAccess) {
                            stringResource(R.string.notif_dnd_current_subtitle)
                        } else {
                            stringResource(R.string.notif_perm_dnd_subtitle)
                        },
                        icon = Icons.Rounded.DoNotDisturbOn,
                        checked = state.isDndCurrentlyEnabled,
                        enabled = state.hasDndPolicyAccess,
                        onCheckedChange = viewModel::toggleLocalDnd,
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionHeader(title = stringResource(R.string.notif_section_log))
                    if (state.events.isNotEmpty()) {
                        TextButton(onClick = viewModel::clearEventLog) {
                            Text(stringResource(R.string.notif_clear_log))
                        }
                    }
                }
                SectionCard {
                    if (state.events.isEmpty()) {
                        Text(
                            text = stringResource(R.string.notif_log_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        state.events.forEachIndexed { index, entry ->
                            if (index > 0) SectionDivider()
                            val revealed = revealedOtpIds[entry.id] == true
                            EventLogRow(
                                entry = entry,
                                isRevealed = revealed,
                                onToggleReveal = {
                                    if (entry.secretValue != null) {
                                        revealedOtpIds[entry.id] = !revealed
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EventLogRow(
    entry: NotificationEventLogEntry,
    isRevealed: Boolean,
    onToggleReveal: () -> Unit,
) {
    val icon = when (entry.kind) {
        NotificationEventKind.CALL -> Icons.Rounded.Call
        NotificationEventKind.OTP -> Icons.Rounded.Password
        NotificationEventKind.DND_OUTGOING, NotificationEventKind.DND_INCOMING -> Icons.Rounded.DoNotDisturbOn
    }
    val timeStr = remember(entry.timestampMillis) {
        LOG_TIME_FORMATTER.format(Instant.ofEpochMilli(entry.timestampMillis).atZone(ZoneId.systemDefault()))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = entry.secretValue != null, onClick = onToggleReveal)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = if (entry.secretValue != null) {
                if (isRevealed) entry.secretValue else "••••••"
            } else {
                entry.detail
            }
            Text(
                text = subtitle,
                style = if (entry.secretValue != null) {
                    MaterialTheme.typography.bodySmall.monospace()
                } else {
                    MaterialTheme.typography.bodySmall
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = timeStr,
            style = MaterialTheme.typography.labelSmall.tabular(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val LOG_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
