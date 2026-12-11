package org.froonn.all_in_one.feature.remote.ui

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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.ui.components.AllInOneScaffold
import org.froonn.all_in_one.core.ui.components.SectionCard
import org.froonn.all_in_one.core.ui.components.SectionDivider
import org.froonn.all_in_one.core.ui.components.SectionHeader
import org.froonn.all_in_one.core.ui.components.SettingsActionRow
import org.froonn.all_in_one.core.ui.components.StatusPill
import org.froonn.all_in_one.core.ui.components.rememberReplacingSnackbar
import org.froonn.all_in_one.core.ui.theme.AllInOneThemeTokens
import org.froonn.all_in_one.feature.remote.R
import org.froonn.all_in_one.feature.remote.model.RemoteAction
import org.froonn.all_in_one.feature.remote.model.RemoteCommandOutcome

@Composable
fun RemoteScreen(
    viewModel: RemoteViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val snackbar = rememberReplacingSnackbar()

    LaunchedEffect(viewModel) {
        viewModel.outcomes.collect { outcome ->
            val msg = when (outcome) {
                is RemoteCommandOutcome.Sent -> {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    if (outcome.action == RemoteAction.LOCK_SCREEN) {
                        context.getString(R.string.remote_msg_locked)
                    } else {
                        null
                    }
                }

                RemoteCommandOutcome.BridgeOffline -> context.getString(R.string.remote_msg_bridge_off)
                RemoteCommandOutcome.NoPeersConnected -> context.getString(R.string.remote_msg_no_peers)
            }
            if (msg != null) {
                snackbar.show(msg)
            }
        }
    }

    fun trigger(action: RemoteAction) {
        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        viewModel.send(action)
    }

    AllInOneScaffold(
        title = stringResource(R.string.remote_screen_title),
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
            if (state.isRinging) {
                item {
                    val warning = AllInOneThemeTokens.statusColors.warning
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        color = warning.container,
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.NotificationsActive,
                                    contentDescription = null,
                                    tint = warning.content,
                                )
                                Text(
                                    text = stringResource(R.string.remote_find_ringing_banner),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = warning.content,
                                )
                            }
                            Button(
                                onClick = viewModel::stopRinging,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.remote_find_stop_btn))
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
                    SectionHeader(title = stringResource(R.string.remote_section_slides))
                    StatusPill(
                        label = state.connection.peers.firstOrNull()?.name
                            ?: stringResource(R.string.remote_no_pc),
                        tone = if (state.canControlPc) StatusTone.ACTIVE else StatusTone.NEUTRAL,
                    )
                }
                SectionCard {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            FilledTonalButton(
                                onClick = { trigger(RemoteAction.SLIDE_PREV) },
                                enabled = state.canControlPc,
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(84.dp),
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.remote_slide_prev))
                            }
                            Button(
                                onClick = { trigger(RemoteAction.SLIDE_NEXT) },
                                enabled = state.canControlPc,
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier
                                    .weight(1.35f)
                                    .height(84.dp),
                            ) {
                                Text(stringResource(R.string.remote_slide_next))
                                Spacer(modifier = Modifier.width(6.dp))
                                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { trigger(RemoteAction.SLIDE_START) },
                                enabled = state.canControlPc,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.PlayCircleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.remote_slide_start), maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { trigger(RemoteAction.SLIDE_START_CTRL_F5) },
                                enabled = state.canControlPc,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier.weight(1.15f),
                            ) {
                                Icon(Icons.Rounded.PlayCircleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.remote_slide_start_ctrl_f5), maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { trigger(RemoteAction.SLIDE_ESCAPE) },
                                enabled = state.canControlPc,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.remote_slide_esc), maxLines = 1)
                            }
                        }
                    }
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.remote_section_media))
                SectionCard {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            FilledTonalButton(
                                onClick = { trigger(RemoteAction.MEDIA_PREV) },
                                enabled = state.canControlPc,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(56.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SkipPrevious,
                                    contentDescription = stringResource(R.string.remote_media_prev_cd),
                                )
                            }
                            Button(
                                onClick = { trigger(RemoteAction.MEDIA_PLAY_PAUSE) },
                                enabled = state.canControlPc,
                                modifier = Modifier
                                    .weight(1.4f)
                                    .height(56.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = stringResource(R.string.remote_media_play_cd),
                                )
                            }
                            FilledTonalButton(
                                onClick = { trigger(RemoteAction.MEDIA_NEXT) },
                                enabled = state.canControlPc,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(56.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SkipNext,
                                    contentDescription = stringResource(R.string.remote_media_next_cd),
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = { trigger(RemoteAction.VOLUME_MUTE) },
                                enabled = state.canControlPc,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.VolumeOff,
                                    contentDescription = stringResource(R.string.remote_vol_mute_cd),
                                )
                            }
                            OutlinedButton(
                                onClick = { trigger(RemoteAction.VOLUME_DOWN) },
                                enabled = state.canControlPc,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.VolumeDown,
                                    contentDescription = stringResource(R.string.remote_vol_down_cd),
                                )
                            }
                            OutlinedButton(
                                onClick = { trigger(RemoteAction.VOLUME_UP) },
                                enabled = state.canControlPc,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                    contentDescription = stringResource(R.string.remote_vol_up_cd),
                                )
                            }
                        }
                    }
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.remote_section_system))
                SectionCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Button(
                            onClick = { trigger(RemoteAction.LOCK_SCREEN) },
                            enabled = state.canControlPc,
                            colors = ButtonDefaults.filledTonalButtonColors(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.remote_lock_pc_btn))
                        }
                    }

                    SectionDivider()

                    SettingsActionRow(
                        title = stringResource(R.string.remote_find_phone_title),
                        subtitle = stringResource(R.string.remote_find_phone_subtitle),
                        icon = Icons.Rounded.NotificationsActive,
                        statusLabel = if (state.isRinging) {
                            stringResource(R.string.remote_find_stop_btn)
                        } else {
                            stringResource(R.string.remote_find_test_btn)
                        },
                        statusTone = if (state.isRinging) StatusTone.WARNING else StatusTone.INFO,
                        onClick = {
                            if (state.isRinging) viewModel.stopRinging() else viewModel.testFindPhone()
                        },
                    )
                }
            }
        }
    }
}
