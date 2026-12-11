package org.froonn.all_in_one.feature.bridge.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.froonn.all_in_one.core.bridge.BridgeAccessPolicy
import org.froonn.all_in_one.core.common.formatFingerprint
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.ui.components.AllInOneScaffold
import org.froonn.all_in_one.core.ui.components.QrCodeCard
import org.froonn.all_in_one.core.ui.components.SectionCard
import org.froonn.all_in_one.core.ui.components.SectionDivider
import org.froonn.all_in_one.core.ui.components.SectionHeader
import org.froonn.all_in_one.core.ui.components.SettingsActionRow
import org.froonn.all_in_one.core.ui.components.SettingsSwitchRow
import org.froonn.all_in_one.core.ui.components.StatusPill
import org.froonn.all_in_one.core.ui.theme.monospace
import org.froonn.all_in_one.core.ui.theme.tabular
import org.froonn.all_in_one.feature.bridge.R
import org.froonn.all_in_one.feature.bridge.data.WebDavRootPreset
import org.froonn.all_in_one.feature.bridge.network.InterfaceKind
import org.froonn.all_in_one.feature.bridge.network.NetworkEndpoint

@Composable
fun BridgeScreen(
    viewModel: BridgeViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshStoragePermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val copiedMessage = stringResource(R.string.bridge_copied_snackbar)
    val rotatedMessage = stringResource(R.string.bridge_token_rotated_snackbar)
    val certRegenMessage = stringResource(R.string.bridge_cert_regenerated_snackbar)

    fun copyAndNotify(label: String, text: String) {
        copyToClipboard(context, label, text)
        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        coroutineScope.launch { snackbarHostState.showSnackbar(copiedMessage) }
    }

    AllInOneScaffold(
        title = stringResource(R.string.bridge_screen_title),
        onNavigateBack = onNavigateBack,
        snackbarHostState = snackbarHostState,
        actions = {
            IconButton(onClick = viewModel::openQrSheet) {
                Icon(
                    imageVector = Icons.Rounded.QrCode2,
                    contentDescription = stringResource(R.string.bridge_qr_cd),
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
                BridgePowerCard(
                    isRunning = state.connection.isRunning,
                    port = state.settings.port,
                    peersCount = state.connection.peers.size,
                    onToggle = viewModel::toggleBridge,
                )
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionHeader(title = stringResource(R.string.bridge_section_addresses))
                    IconButton(
                        onClick = viewModel::refreshNetwork,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.bridge_refresh_net_cd),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                SectionCard {
                    if (state.network.localEndpoints.isEmpty()) {
                        AddressRow(
                            label = stringResource(R.string.bridge_no_local_ip),
                            value = "—",
                            onCopy = null,
                        )
                    } else {
                        state.network.localEndpoints.forEachIndexed { index, endpoint ->
                            if (index > 0) SectionDivider()
                            val urlValue = "${endpoint.address}:${state.settings.port}"
                            AddressRow(
                                label = endpoint.localizedLabel(),
                                value = urlValue,
                                onCopy = { copyAndNotify(endpoint.interfaceName, urlValue) },
                            )
                        }
                    }

                    SectionDivider()

                    val wgValue = state.network.wireGuardIp
                    AddressRow(
                        label = stringResource(R.string.bridge_iface_wg),
                        value = wgValue?.let { "$it:${state.settings.port}" }
                            ?: stringResource(R.string.bridge_wg_ip_not_detected),
                        onCopy = wgValue?.let { ip -> { copyAndNotify("WireGuard", "$ip:${state.settings.port}") } },
                    )

                    SectionDivider()

                    AddressRow(
                        label = stringResource(R.string.bridge_mdns_label),
                        value = "_allinone._tcp",
                        onCopy = null,
                    )

                    SectionDivider()

                    var manualWgDraft by remember { mutableStateOf(state.settings.manualWireGuardIp) }
                    LaunchedEffect(state.settings.manualWireGuardIp) {
                        if (manualWgDraft != state.settings.manualWireGuardIp) {
                            manualWgDraft = state.settings.manualWireGuardIp
                        }
                    }
                    OutlinedTextField(
                        value = manualWgDraft,
                        onValueChange = { next ->
                            manualWgDraft = next
                            viewModel.setManualWireGuardIp(next)
                        },
                        label = { Text(stringResource(R.string.bridge_wg_manual_hint)) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.monospace(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.bridge_section_webdav))
                SectionCard {
                    if (!state.hasStoragePermission) {
                        SettingsActionRow(
                            title = stringResource(R.string.bridge_webdav_perm_title),
                            subtitle = stringResource(R.string.bridge_webdav_perm_subtitle),
                            icon = Icons.Rounded.Security,
                            statusLabel = stringResource(R.string.bridge_webdav_perm_action),
                            statusTone = StatusTone.WARNING,
                            onClick = {
                                runCatching {
                                    context.startActivity(viewModel.createStoragePermissionIntent())
                                }
                            },
                        )
                        SectionDivider()
                    }

                    SettingsSwitchRow(
                        title = stringResource(R.string.bridge_webdav_enable_title),
                        subtitle = stringResource(R.string.bridge_webdav_enable_subtitle),
                        icon = Icons.Rounded.Storage,
                        checked = state.settings.webDavEnabled,
                        onCheckedChange = viewModel::setWebDavEnabled,
                    )

                    SectionDivider()

                    SettingsActionRow(
                        title = stringResource(R.string.bridge_webdav_root_title),
                        subtitle = localizedRootSubtitle(state.settings.webDavRootPath),
                        icon = Icons.Rounded.FolderOpen,
                        onClick = viewModel::openRootPickerSheet,
                    )

                    SectionDivider()

                    SettingsSwitchRow(
                        title = stringResource(R.string.bridge_webdav_macos_filter_title),
                        subtitle = stringResource(R.string.bridge_webdav_macos_filter_subtitle),
                        icon = Icons.Rounded.FilterAlt,
                        checked = state.settings.filterMacOsMetadata,
                        onCheckedChange = viewModel::setFilterMacOsMetadata,
                    )
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.bridge_section_peers))
                SectionCard {
                    if (state.connection.peers.isEmpty()) {
                        Text(
                            text = stringResource(R.string.bridge_no_peers),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        state.connection.peers.forEachIndexed { index, peer ->
                            if (index > 0) SectionDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = peer.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = peer.platform,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                StatusPill(
                                    label = peer.transport.name,
                                    tone = StatusTone.ACTIVE,
                                )
                            }
                        }
                    }
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.bridge_section_security))
                SectionCard {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.bridge_policy_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            val policies = listOf(
                                BridgeAccessPolicy.LAN_AND_WIREGUARD to stringResource(R.string.bridge_policy_lan_wg),
                                BridgeAccessPolicy.WIREGUARD_ONLY to stringResource(R.string.bridge_policy_wg_only),
                            )
                            policies.forEachIndexed { index, (policy, label) ->
                                SegmentedButton(
                                    selected = state.settings.accessPolicy == policy,
                                    onClick = { viewModel.setAccessPolicy(policy) },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = policies.size,
                                    ),
                                    label = { Text(label) },
                                )
                            }
                        }
                    }

                    SectionDivider()

                    SettingsActionRow(
                        title = stringResource(R.string.bridge_pair_pc_title),
                        subtitle = stringResource(R.string.bridge_pair_pc_subtitle),
                        icon = Icons.Rounded.QrCode2,
                        onClick = viewModel::openQrSheet,
                    )

                    SectionDivider()

                    val fpPreview = state.certSha256
                        .take(16)
                        .takeIf { it.isNotEmpty() }
                        ?.let { "${formatFingerprint(it)}…" }
                        ?: "—"

                    SettingsActionRow(
                        title = stringResource(R.string.bridge_fingerprint_title),
                        subtitle = fpPreview,
                        icon = Icons.Rounded.Fingerprint,
                        onClick = {
                            if (state.certSha256.isNotEmpty()) {
                                copyAndNotify("SHA-256", state.certSha256)
                            }
                        },
                    )
                }
            }
        }
    }

    if (state.showQrSheet && state.pairingJson.isNotEmpty()) {
        QrPairingBottomSheet(
            pairingJson = state.pairingJson,
            certSha256 = state.certSha256,
            onCopyJson = { copyAndNotify("AllInOne Pairing JSON", state.pairingJson) },
            onRotateToken = {
                viewModel.rotateToken()
                coroutineScope.launch { snackbarHostState.showSnackbar(rotatedMessage) }
            },
            onRegenerateCert = {
                viewModel.regenerateCertificate()
                coroutineScope.launch { snackbarHostState.showSnackbar(certRegenMessage) }
            },
            onDismiss = viewModel::dismissQrSheet,
        )
    }

    if (state.showRootPickerSheet) {
        WebDavRootPickerBottomSheet(
            currentPath = state.settings.webDavRootPath,
            onSelectPath = { path ->
                viewModel.setWebDavRootPath(path)
                viewModel.dismissRootPickerSheet()
            },
            onDismiss = viewModel::dismissRootPickerSheet,
        )
    }
}

@Composable
private fun BridgePowerCard(
    isRunning: Boolean,
    port: Int,
    peersCount: Int,
    onToggle: (Boolean) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
        ),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Hub,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(R.string.bridge_card_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Switch(
                    checked = isRunning,
                    onCheckedChange = { next ->
                        haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                        onToggle(next)
                    },
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatusPill(
                    label = if (isRunning) {
                        stringResource(R.string.bridge_status_running)
                    } else {
                        stringResource(R.string.bridge_status_stopped)
                    },
                    tone = if (isRunning) StatusTone.ACTIVE else StatusTone.NEUTRAL,
                )
                Text(
                    text = if (isRunning) {
                        stringResource(R.string.bridge_card_subtitle_on, port, peersCount)
                    } else {
                        stringResource(R.string.bridge_card_subtitle_off, port)
                    },
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AddressRow(
    label: String,
    value: String,
    onCopy: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge.monospace(),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        if (onCopy != null) {
            IconButton(onClick = onCopy) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = stringResource(R.string.bridge_copy_cd),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QrPairingBottomSheet(
    pairingJson: String,
    certSha256: String,
    onCopyJson: () -> Unit,
    onRotateToken: () -> Unit,
    onRegenerateCert: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(R.string.bridge_qr_sheet_title),
                style = MaterialTheme.typography.titleLarge,
            )

            QrCodeCard(content = pairingJson, size = 216.dp)

            Text(
                text = formatFingerprint(certSha256.take(32)),
                style = MaterialTheme.typography.labelMedium.monospace(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Text(
                text = stringResource(R.string.bridge_qr_sheet_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Button(
                onClick = onCopyJson,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.bridge_qr_copy_json))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onRotateToken,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.bridge_qr_rotate_token))
                }
                OutlinedButton(
                    onClick = onRegenerateCert,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.bridge_qr_regen_cert))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WebDavRootPickerBottomSheet(
    currentPath: String,
    onSelectPath: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val currentPreset = WebDavRootPreset.fromPath(currentPath)
    var customPathDraft by remember(currentPath) { mutableStateOf(currentPath) }

    val presets = listOf(
        WebDavRootPreset.INTERNAL_STORAGE to stringResource(R.string.bridge_webdav_root_internal),
        WebDavRootPreset.DOWNLOAD to stringResource(R.string.bridge_webdav_root_download),
        WebDavRootPreset.DCIM to stringResource(R.string.bridge_webdav_root_dcim),
        WebDavRootPreset.DOCUMENTS to stringResource(R.string.bridge_webdav_root_documents),
    )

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
                text = stringResource(R.string.bridge_webdav_root_sheet_title),
                style = MaterialTheme.typography.titleLarge,
            )

            SectionCard {
                presets.forEachIndexed { index, (preset, label) ->
                    if (index > 0) SectionDivider()
                    val selected = currentPreset == preset
                    Surface(
                        onClick = { onSelectPath(preset.path) },
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Folder,
                                contentDescription = null,
                                tint = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(22.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = preset.path,
                                    style = MaterialTheme.typography.bodySmall.monospace(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = customPathDraft,
                onValueChange = { customPathDraft = it },
                label = { Text(stringResource(R.string.bridge_webdav_root_custom_hint)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.monospace(),
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = {
                    val trimmed = customPathDraft.trim()
                    if (trimmed.startsWith("/")) {
                        onSelectPath(trimmed)
                    }
                },
                enabled = customPathDraft.trim().startsWith("/"),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.bridge_webdav_root_apply))
            }
        }
    }
}

@Composable
private fun localizedRootSubtitle(path: String): String {
    val label = when (WebDavRootPreset.fromPath(path)) {
        WebDavRootPreset.INTERNAL_STORAGE -> stringResource(R.string.bridge_webdav_root_internal)
        WebDavRootPreset.DOWNLOAD -> stringResource(R.string.bridge_webdav_root_download)
        WebDavRootPreset.DCIM -> stringResource(R.string.bridge_webdav_root_dcim)
        WebDavRootPreset.DOCUMENTS -> stringResource(R.string.bridge_webdav_root_documents)
        WebDavRootPreset.CUSTOM -> stringResource(R.string.bridge_webdav_root_custom)
    }
    return "$label · $path"
}

@Composable
private fun NetworkEndpoint.localizedLabel(): String = when (kind) {
    InterfaceKind.WIFI -> stringResource(R.string.bridge_iface_wifi, interfaceName)
    InterfaceKind.HOTSPOT -> stringResource(R.string.bridge_iface_hotspot, interfaceName)
    InterfaceKind.USB_TETHER -> stringResource(R.string.bridge_iface_usb, interfaceName)
    InterfaceKind.WIREGUARD -> stringResource(R.string.bridge_iface_wg)
    InterfaceKind.OTHER -> stringResource(R.string.bridge_iface_other, interfaceName)
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val manager = context.getSystemService(ClipboardManager::class.java) ?: return
    manager.setPrimaryClip(ClipData.newPlainText(label, text))
}
