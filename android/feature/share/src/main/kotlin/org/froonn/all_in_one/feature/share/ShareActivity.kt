package org.froonn.all_in_one.feature.share

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.data.settings.AppSettingsRepository
import org.froonn.all_in_one.core.model.AppSettings
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.ui.components.AllInOneScaffold
import org.froonn.all_in_one.core.ui.components.QrCodeCard
import org.froonn.all_in_one.core.ui.components.SectionCard
import org.froonn.all_in_one.core.ui.components.SectionDivider
import org.froonn.all_in_one.core.ui.components.SettingsSwitchRow
import org.froonn.all_in_one.core.ui.components.StatusPill
import org.froonn.all_in_one.core.ui.theme.AllInOneTheme
import org.froonn.all_in_one.core.ui.theme.monospace
import org.froonn.all_in_one.feature.share.data.LocalAddressResolver
import org.froonn.all_in_one.feature.share.data.ShareSettingsRepository
import org.froonn.all_in_one.feature.share.model.GuestShareSession
import org.froonn.all_in_one.feature.share.model.LinkOpenAction
import org.froonn.all_in_one.feature.share.model.ShareSendOutcome
import org.froonn.all_in_one.feature.share.model.ShareSettings
import org.froonn.all_in_one.feature.share.model.ShareTextParser
import org.froonn.all_in_one.feature.share.sync.ShareTransferManager
import org.koin.android.ext.android.inject

private data class IncomingSharePayload(
    val text: String? = null,
    val subject: String? = null,
    val uris: List<Uri> = emptyList(),
)

/**
 * Android Share Target (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) allowing instant sending of
 * links, photos (with optional HEIC -> JPG conversion), and files from any app on Galaxy S24
 * either to a paired PC over WSS /ws or to a guest PC via a one-time QR web page.
 */
class ShareActivity : ComponentActivity() {

    private val appSettingsRepository: AppSettingsRepository by inject()
    private val shareSettingsRepository: ShareSettingsRepository by inject()
    private val messenger: BridgeMessenger by inject()
    private val transferManager: ShareTransferManager by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val payload = extractPayload(intent)

        setContent {
            val appSettings by appSettingsRepository.settings
                .collectAsStateWithLifecycle(initialValue = AppSettings())
            val shareSettings by shareSettingsRepository.settings
                .collectAsStateWithLifecycle(initialValue = ShareSettings())
            val connection by messenger.connectionState.collectAsStateWithLifecycle()

            AllInOneTheme(
                themeMode = appSettings.themeMode,
                dynamicColor = appSettings.dynamicColor,
                amoledBlack = appSettings.amoledBlack,
            ) {
                ShareTargetContent(
                    payload = payload,
                    initialSettings = shareSettings,
                    isBridgeRunning = connection.isRunning,
                    connectedPeerName = connection.peers.firstOrNull()?.name,
                    bridgePort = connection.port,
                    onSendToPc = { convertHeic, linkAction ->
                        if (payload.uris.isNotEmpty()) {
                            transferManager.sendUrisToPc(payload.uris, convertHeicOverride = convertHeic)
                        } else if (!payload.text.isNullOrBlank()) {
                            transferManager.sendTextOrUrlToPc(
                                rawText = payload.text,
                                subject = payload.subject,
                                linkActionOverride = linkAction,
                            )
                        } else {
                            ShareSendOutcome.EmptyPayload
                        }
                    },
                    onCreateGuestLink = { convertHeic ->
                        transferManager.startGuestWebSession(
                            uris = payload.uris,
                            convertHeicOverride = convertHeic,
                        )
                    },
                    onCloseGuestSession = { transferManager.closeGuestSession() },
                    onFinish = { finish() },
                )
            }
        }
    }

    private fun extractPayload(intent: Intent?): IncomingSharePayload {
        if (intent == null) return IncomingSharePayload()
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
                val stream = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                IncomingSharePayload(
                    text = text,
                    subject = subject,
                    uris = listOfNotNull(stream),
                )
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                val streams = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    .orEmpty()
                IncomingSharePayload(uris = streams)
            }

            else -> IncomingSharePayload()
        }
    }
}

@Composable
private fun ShareTargetContent(
    payload: IncomingSharePayload,
    initialSettings: ShareSettings,
    isBridgeRunning: Boolean,
    connectedPeerName: String?,
    bridgePort: Int,
    onSendToPc: suspend (convertHeic: Boolean, linkAction: LinkOpenAction) -> ShareSendOutcome,
    onCreateGuestLink: suspend (convertHeic: Boolean) -> ShareSendOutcome,
    onCloseGuestSession: () -> Unit,
    onFinish: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var convertHeic by remember(initialSettings.convertHeicToJpg) {
        mutableStateOf(initialSettings.convertHeicToJpg)
    }
    var linkAction by remember(initialSettings.linkAction) {
        mutableStateOf(initialSettings.linkAction)
    }
    var isWorking by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<ShareSendOutcome?>(null) }
    var guestSession by remember { mutableStateOf<GuestShareSession?>(null) }

    val parsedText = remember(payload.text, payload.subject) {
        payload.text?.let { ShareTextParser.parse(it, payload.subject) }
    }
    val canSendToPc = isBridgeRunning && connectedPeerName != null

    AllInOneScaffold(
        title = stringResource(R.string.share_target_title),
        actions = {
            IconButton(onClick = onFinish) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.share_close_cd),
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.share_payload_header),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        StatusPill(
                            label = connectedPeerName ?: stringResource(R.string.share_no_pc),
                            tone = if (canSendToPc) StatusTone.ACTIVE else StatusTone.WARNING,
                        )
                    }

                    when {
                        payload.uris.isNotEmpty() -> {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.share_files_count,
                                    payload.uris.size,
                                    payload.uris.size,
                                ),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }

                        parsedText?.url != null -> {
                            Text(
                                text = parsedText.url,
                                style = MaterialTheme.typography.bodyMedium.monospace(),
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        !payload.text.isNullOrBlank() -> {
                            Text(
                                text = payload.text,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        else -> {
                            Text(
                                text = stringResource(R.string.share_empty_payload),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (payload.uris.isNotEmpty()) {
                    SectionDivider()
                    SettingsSwitchRow(
                        title = stringResource(R.string.share_setting_heic_title),
                        subtitle = stringResource(R.string.share_setting_heic_subtitle),
                        checked = convertHeic,
                        onCheckedChange = { convertHeic = it },
                    )
                }

                if (parsedText?.url != null) {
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
                                    selected = linkAction == action,
                                    onClick = { linkAction = action },
                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = items.size),
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                }
            }

            if (outcome is ShareSendOutcome.SentToPc) {
                val sent = outcome as ShareSendOutcome.SentToPc
                SectionCard {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(R.string.share_msg_sent_pc, sent.itemCount, sent.peerCount),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
                Button(onClick = onFinish, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.share_done_btn))
                }
            } else {
                Button(
                    onClick = {
                        scope.launch {
                            isWorking = true
                            try {
                                outcome = onSendToPc(convertHeic, linkAction)
                            } finally {
                                isWorking = false
                            }
                        }
                    },
                    enabled = canSendToPc && !isWorking && (payload.uris.isNotEmpty() || !payload.text.isNullOrBlank()),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isWorking) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.share_send_my_pc_btn))
                }

                if (payload.uris.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                isWorking = true
                                try {
                                    val res = onCreateGuestLink(convertHeic)
                                    outcome = res
                                    if (res is ShareSendOutcome.GuestSessionStarted) {
                                        guestSession = res.session
                                    }
                                } finally {
                                    isWorking = false
                                }
                            }
                        },
                        enabled = !isWorking,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.share_guest_qr_btn))
                    }
                }
            }

            guestSession?.let { session ->
                val lanIp = remember { LocalAddressResolver.findPreferredLanIp() ?: "127.0.0.1" }
                val guestUrl = "https://$lanIp:$bridgePort/share/${session.token}"
                SectionCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.share_guest_active_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        QrCodeCard(content = guestUrl, size = 200.dp)
                        Text(
                            text = guestUrl,
                            style = MaterialTheme.typography.bodySmall.monospace(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        OutlinedButton(
                            onClick = {
                                onCloseGuestSession()
                                guestSession = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.share_guest_close_btn))
                        }
                    }
                }
            }

            if (outcome is ShareSendOutcome.Failed) {
                Text(
                    text = (outcome as ShareSendOutcome.Failed).reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
