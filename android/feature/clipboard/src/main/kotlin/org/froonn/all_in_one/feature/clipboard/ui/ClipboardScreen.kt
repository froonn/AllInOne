package org.froonn.all_in_one.feature.clipboard.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPasteGo
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.SouthWest
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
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
import org.froonn.all_in_one.core.common.formatBytes
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.ui.components.AllInOneScaffold
import org.froonn.all_in_one.core.ui.components.SectionCard
import org.froonn.all_in_one.core.ui.components.SectionDivider
import org.froonn.all_in_one.core.ui.components.SectionHeader
import org.froonn.all_in_one.core.ui.components.SettingsSwitchRow
import org.froonn.all_in_one.core.ui.components.StatusPill
import org.froonn.all_in_one.core.ui.components.rememberReplacingSnackbar
import org.froonn.all_in_one.core.ui.theme.monospace
import org.froonn.all_in_one.core.ui.theme.tabular
import org.froonn.all_in_one.feature.clipboard.R
import org.froonn.all_in_one.feature.clipboard.model.ClipboardDirection
import org.froonn.all_in_one.feature.clipboard.model.ClipboardHistoryItem
import org.froonn.all_in_one.feature.clipboard.model.ClipboardPushOutcome

@Composable
fun ClipboardScreen(
    viewModel: ClipboardViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbar = rememberReplacingSnackbar()
    val revealedSensitiveIds = remember { mutableStateMapOf<String, Boolean>() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.onScreenResumed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            val message = when (effect) {
                ClipboardEffect.CopiedLocally -> {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    context.getString(R.string.clipboard_msg_copied)
                }

                is ClipboardEffect.ShowOutcome -> when (val outcome = effect.outcome) {
                    is ClipboardPushOutcome.Sent -> {
                        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                        if (outcome.isImage) {
                            context.getString(
                                R.string.clipboard_msg_image_sent,
                                formatBytes(outcome.byteCount.toLong()),
                            )
                        } else {
                            context.getString(R.string.clipboard_msg_sent, outcome.peerCount)
                        }
                    }

                    ClipboardPushOutcome.EmptyClipboard ->
                        context.getString(R.string.clipboard_msg_empty)

                    ClipboardPushOutcome.TextTooLarge ->
                        context.getString(R.string.clipboard_msg_too_large)

                    ClipboardPushOutcome.BridgeOffline ->
                        context.getString(R.string.clipboard_msg_bridge_off)

                    ClipboardPushOutcome.NoPeersConnected ->
                        context.getString(R.string.clipboard_msg_no_peers)

                    ClipboardPushOutcome.SkippedUnchanged -> null
                }
            }
            if (message != null) {
                snackbar.show(message)
            }
        }
    }

    AllInOneScaffold(
        title = stringResource(R.string.clipboard_screen_title),
        onNavigateBack = onNavigateBack,
        snackbarHostState = snackbar.hostState,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                ClipboardSyncHeroCard(
                    state = state,
                    onSendSystemClipboard = viewModel::sendSystemClipboard,
                    onDraftChange = viewModel::onDraftChanged,
                    onToggleSensitive = viewModel::toggleDraftSensitive,
                    onSendDraft = viewModel::sendDraftText,
                )
            }

            item {
                SectionHeader(title = stringResource(R.string.clipboard_section_settings))
                SectionCard {
                    SettingsSwitchRow(
                        title = stringResource(R.string.clipboard_setting_auto_apply_title),
                        subtitle = stringResource(R.string.clipboard_setting_auto_apply_subtitle),
                        icon = Icons.Rounded.ContentPasteGo,
                        checked = state.settings.autoApplyIncoming,
                        onCheckedChange = viewModel::setAutoApplyIncoming,
                    )
                    SectionDivider()
                    SettingsSwitchRow(
                        title = stringResource(R.string.clipboard_setting_auto_push_title),
                        subtitle = stringResource(R.string.clipboard_setting_auto_push_subtitle),
                        icon = Icons.Rounded.Sync,
                        checked = state.settings.autoPushOnResume,
                        onCheckedChange = viewModel::setAutoPushOnResume,
                    )
                    SectionDivider()
                    SettingsSwitchRow(
                        title = stringResource(R.string.clipboard_setting_history_title),
                        subtitle = stringResource(R.string.clipboard_setting_history_subtitle),
                        icon = Icons.Rounded.History,
                        checked = state.settings.keepHistory,
                        onCheckedChange = viewModel::setKeepHistory,
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionHeader(title = stringResource(R.string.clipboard_section_history))
                    if (state.items.isNotEmpty()) {
                        TextButton(onClick = viewModel::clearHistory) {
                            Text(stringResource(R.string.clipboard_clear_history))
                        }
                    }
                }

                SectionCard {
                    if (state.items.isEmpty()) {
                        Text(
                            text = stringResource(R.string.clipboard_history_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        state.items.forEachIndexed { index, item ->
                            if (index > 0) SectionDivider()
                            val revealed = revealedSensitiveIds[item.id] == true
                            ClipboardHistoryRow(
                                item = item,
                                isRevealed = revealed,
                                canSendToPc = state.canSendToPc,
                                onToggleReveal = {
                                    if (item.isSensitive) {
                                        revealedSensitiveIds[item.id] = !revealed
                                    }
                                },
                                onCopy = { viewModel.copyHistoryItem(item) },
                                onResend = { viewModel.resendHistoryItem(item) },
                                onDelete = { viewModel.deleteHistoryItem(item.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ClipboardSyncHeroCard(
    state: ClipboardUiState,
    onSendSystemClipboard: () -> Unit,
    onDraftChange: (String) -> Unit,
    onToggleSensitive: () -> Unit,
    onSendDraft: () -> Unit,
) {
    val (pillLabel, pillTone) = when {
        !state.connection.isRunning ->
            stringResource(R.string.clipboard_hub_bridge_off) to StatusTone.NEUTRAL
        state.connection.peers.isEmpty() ->
            stringResource(R.string.clipboard_hub_waiting) to StatusTone.INFO
        else ->
            stringResource(
                R.string.clipboard_status_connected,
                state.connection.peers.first().name,
            ) to StatusTone.ACTIVE
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.clipboard_hero_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                StatusPill(label = pillLabel, tone = pillTone)
            }

            Button(
                onClick = onSendSystemClipboard,
                enabled = state.canSendToPc && !state.isSending,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentPasteGo,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.clipboard_send_current_btn))
            }

            OutlinedTextField(
                value = state.draftText,
                onValueChange = onDraftChange,
                label = { Text(stringResource(R.string.clipboard_draft_hint)) },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = state.draftSensitive,
                    onClick = onToggleSensitive,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = { Text(stringResource(R.string.clipboard_sensitive_chip)) },
                )

                FilledTonalButton(
                    onClick = onSendDraft,
                    enabled = state.canSendToPc && state.draftText.isNotEmpty() && !state.isSending,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.clipboard_send_text_btn))
                }
            }
        }
    }
}

@Composable
private fun ClipboardHistoryRow(
    item: ClipboardHistoryItem,
    isRevealed: Boolean,
    canSendToPc: Boolean,
    onToggleReveal: () -> Unit,
    onCopy: () -> Unit,
    onResend: () -> Unit,
    onDelete: () -> Unit,
) {
    val directionIcon = when (item.direction) {
        ClipboardDirection.OUTGOING -> Icons.Rounded.NorthEast
        ClipboardDirection.INCOMING -> Icons.Rounded.SouthWest
    }
    val directionLabel = when (item.direction) {
        ClipboardDirection.OUTGOING -> stringResource(R.string.clipboard_dir_to_pc, item.peerName)
        ClipboardDirection.INCOMING -> stringResource(R.string.clipboard_dir_from_pc, item.peerName)
    }
    val formattedTime = remember(item.timestampMillis) {
        TIME_FORMATTER.format(Instant.ofEpochMilli(item.timestampMillis).atZone(ZoneId.systemDefault()))
    }
    val displayText = if (item.isSensitive && !isRevealed) {
        "••••••••••••"
    } else {
        item.text
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = item.isSensitive, onClick = onToggleReveal)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = directionIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = directionLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.isSensitive) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = formattedTime,
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = displayText,
            style = if (item.isSensitive && !isRevealed) {
                MaterialTheme.typography.bodyMedium.monospace()
            } else {
                MaterialTheme.typography.bodyMedium
            },
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onCopy, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = stringResource(R.string.clipboard_copy_cd),
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = onResend,
                enabled = canSendToPc,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = stringResource(R.string.clipboard_resend_cd),
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = stringResource(R.string.clipboard_delete_cd),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
