package org.froonn.all_in_one.feature.share.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import org.froonn.all_in_one.core.common.formatBytes
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.ui.components.AllInOneScaffold
import org.froonn.all_in_one.core.ui.components.QrCodeCard
import org.froonn.all_in_one.core.ui.components.SectionCard
import org.froonn.all_in_one.core.ui.components.SectionDivider
import org.froonn.all_in_one.core.ui.components.SectionHeader
import org.froonn.all_in_one.core.ui.components.SettingsSwitchRow
import org.froonn.all_in_one.core.ui.components.StatusPill
import org.froonn.all_in_one.core.ui.theme.monospace
import org.froonn.all_in_one.core.ui.theme.tabular
import org.froonn.all_in_one.feature.share.R
import org.froonn.all_in_one.feature.share.model.LinkOpenAction
import org.froonn.all_in_one.feature.share.model.ShareDeliveryStatus
import org.froonn.all_in_one.feature.share.model.ShareHistoryEntry
import org.froonn.all_in_one.feature.share.model.ShareItemKind
import org.froonn.all_in_one.feature.share.model.ShareSendOutcome

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShareScreen(
    viewModel: ShareViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    val pickForPcLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.sendFilesToPc(uris)
        }
    }

    val pickForGuestLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.startGuestSession(uris)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.refreshLocalIp()
        viewModel.outcomes.collect { outcome ->
            val msg = when (outcome) {
                is ShareSendOutcome.SentToPc -> {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    context.getString(R.string.share_msg_sent_pc, outcome.itemCount, outcome.peerCount)
                }

                is ShareSendOutcome.GuestSessionStarted -> {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    context.getString(R.string.share_msg_guest_started)
                }

                ShareSendOutcome.BridgeOffline -> context.getString(R.string.share_msg_bridge_off)
                ShareSendOutcome.NoPeersConnected -> context.getString(R.string.share_msg_no_peers)
                ShareSendOutcome.EmptyPayload -> context.getString(R.string.share_empty_payload)
                is ShareSendOutcome.Failed -> outcome.reason
            }
            snackbarHostState.showSnackbar(msg)
        }
    }

    AllInOneScaffold(
        title = stringResource(R.string.share_screen_title),
        onNavigateBack = onNavigateBack,
        snackbarHostState = snackbarHostState,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                ShareQuickSendCard(
                    state = state,
                    onPickFilesForPc = { pickForPcLauncher.launch(arrayOf("*/*")) },
                    onUrlDraftChange = viewModel::onUrlDraftChanged,
                    onSendUrl = viewModel::sendUrlOrText,
                )
            }

            item {
                SectionHeader(title = stringResource(R.string.share_section_guest))
                SectionCard {
                    val activeGuest = state.guestSession
                    val guestUrl = state.guestUrl
                    if (activeGuest != null && guestUrl != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.share_guest_active_title),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                StatusPill(
                                    label = pluralStringResource(
                                        R.plurals.share_files_count,
                                        activeGuest.files.size,
                                        activeGuest.files.size,
                                    ),
                                    tone = StatusTone.ACTIVE,
                                )
                            }

                            QrCodeCard(content = guestUrl, size = 200.dp)

                            Text(
                                text = guestUrl,
                                style = MaterialTheme.typography.bodySmall.monospace(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )

                            Text(
                                text = stringResource(
                                    R.string.share_guest_counters,
                                    activeGuest.downloadCount,
                                    activeGuest.uploadCount,
                                ),
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        copyToClipboard(context, guestUrl)
                                        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar(
                                                context.getString(R.string.share_msg_url_copied),
                                            )
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.share_copy_url_btn))
                                }
                                OutlinedButton(
                                    onClick = viewModel::closeGuestSession,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(stringResource(R.string.share_guest_close_btn))
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.share_guest_description),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = { pickForGuestLauncher.launch(arrayOf("*/*")) },
                                    enabled = !state.isWorking,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.share_guest_pick_files_btn))
                                }
                                OutlinedButton(
                                    onClick = { viewModel.startGuestSession(emptyList()) },
                                    enabled = !state.isWorking && state.settings.guestAllowUpload,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.share_guest_receive_only_btn))
                                }
                            }
                        }
                    }
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.share_section_settings))
                SectionCard {
                    SettingsSwitchRow(
                        title = stringResource(R.string.share_setting_heic_title),
                        subtitle = stringResource(R.string.share_setting_heic_subtitle),
                        icon = Icons.Rounded.Image,
                        checked = state.settings.convertHeicToJpg,
                        onCheckedChange = viewModel::setConvertHeicToJpg,
                    )

                    SectionDivider()

                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.share_setting_link_action_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            val items = listOf(
                                LinkOpenAction.OPEN_IN_BROWSER to stringResource(R.string.share_link_action_open),
                                LinkOpenAction.COPY_TO_CLIPBOARD to stringResource(R.string.share_link_action_copy),
                            )
                            items.forEachIndexed { index, (action, label) ->
                                SegmentedButton(
                                    selected = state.settings.linkAction == action,
                                    onClick = { viewModel.setLinkAction(action) },
                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = items.size),
                                    label = { Text(label) },
                                )
                            }
                        }
                    }

                    SectionDivider()

                    SettingsSwitchRow(
                        title = stringResource(R.string.share_setting_guest_upload_title),
                        subtitle = stringResource(R.string.share_setting_guest_upload_subtitle),
                        icon = Icons.Rounded.UploadFile,
                        checked = state.settings.guestAllowUpload,
                        onCheckedChange = viewModel::setGuestAllowUpload,
                    )

                    SectionDivider()

                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.share_setting_guest_ttl_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            listOf(5, 15, 30, 60).forEach { minutes ->
                                FilterChip(
                                    selected = state.settings.guestTtlMinutes == minutes,
                                    onClick = { viewModel.setGuestTtlMinutes(minutes) },
                                    label = { Text(stringResource(R.string.share_ttl_minutes, minutes)) },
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
                    SectionHeader(title = stringResource(R.string.share_section_history))
                    if (state.history.isNotEmpty()) {
                        TextButton(onClick = viewModel::clearHistory) {
                            Text(stringResource(R.string.share_clear_history))
                        }
                    }
                }
                SectionCard {
                    if (state.history.isEmpty()) {
                        Text(
                            text = stringResource(R.string.share_history_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        state.history.forEachIndexed { index, entry ->
                            if (index > 0) SectionDivider()
                            ShareHistoryRow(entry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShareQuickSendCard(
    state: ShareUiState,
    onPickFilesForPc: () -> Unit,
    onUrlDraftChange: (String) -> Unit,
    onSendUrl: () -> Unit,
) {
    val (statusLabel, statusTone) = when {
        !state.connection.isRunning -> stringResource(R.string.share_bridge_off) to StatusTone.NEUTRAL
        state.connection.peers.isEmpty() -> stringResource(R.string.share_no_pc) to StatusTone.INFO
        else -> state.connection.peers.first().name to StatusTone.ACTIVE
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.share_card_title),
                    style = MaterialTheme.typography.titleLarge,
                )
                StatusPill(label = statusLabel, tone = statusTone)
            }

            Button(
                onClick = onPickFilesForPc,
                enabled = state.canSendToPc && !state.isWorking,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.AttachFile, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.share_pick_files_pc_btn))
            }

            OutlinedTextField(
                value = state.urlDraft,
                onValueChange = onUrlDraftChange,
                label = { Text(stringResource(R.string.share_url_draft_hint)) },
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                FilledTonalButton(
                    onClick = onSendUrl,
                    enabled = state.canSendToPc && state.urlDraft.isNotBlank() && !state.isWorking,
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.share_send_link_btn))
                }
            }
        }
    }
}

@Composable
private fun ShareHistoryRow(entry: ShareHistoryEntry) {
    val timeStr = remember(entry.timestampMillis) {
        SHARE_TIME_FORMATTER.format(Instant.ofEpochMilli(entry.timestampMillis).atZone(ZoneId.systemDefault()))
    }
    val statusText = when (entry.status) {
        ShareDeliveryStatus.SENT -> stringResource(R.string.share_status_sent)
        ShareDeliveryStatus.DELIVERED -> stringResource(R.string.share_status_delivered)
        ShareDeliveryStatus.READY_FOR_GUEST -> stringResource(R.string.share_status_guest)
        ShareDeliveryStatus.RECEIVED -> stringResource(R.string.share_status_received)
    }
    val tone = when (entry.status) {
        ShareDeliveryStatus.DELIVERED, ShareDeliveryStatus.RECEIVED -> StatusTone.ACTIVE
        ShareDeliveryStatus.READY_FOR_GUEST -> StatusTone.INFO
        ShareDeliveryStatus.SENT -> StatusTone.NEUTRAL
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildString {
                append(entry.targetLabel)
                if (entry.sizeBytes > 0L) {
                    append(" · ")
                    append(formatBytes(entry.sizeBytes))
                }
                if (entry.convertedFromHeic) {
                    append(" · HEIC→JPG")
                }
                append(" · ")
                append(timeStr)
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        StatusPill(label = statusText, tone = tone)
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val manager = context.getSystemService(ClipboardManager::class.java) ?: return
    manager.setPrimaryClip(ClipData.newPlainText("AllInOne Guest Share URL", text))
}

private val SHARE_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
