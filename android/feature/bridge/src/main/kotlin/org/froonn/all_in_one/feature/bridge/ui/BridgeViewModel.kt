package org.froonn.all_in_one.feature.bridge.ui

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.froonn.all_in_one.core.bridge.BridgeAccessPolicy
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.common.DispatcherProvider
import org.froonn.all_in_one.core.data.permissions.SystemPermissionInspector
import org.froonn.all_in_one.core.model.PermissionRequirement
import org.froonn.all_in_one.core.model.SystemPermissionId
import org.froonn.all_in_one.feature.bridge.crypto.TlsIdentityManager
import org.froonn.all_in_one.feature.bridge.data.BridgeSettings
import org.froonn.all_in_one.feature.bridge.data.BridgeSettingsRepository
import org.froonn.all_in_one.feature.bridge.network.NetworkInterfaceScanner
import org.froonn.all_in_one.feature.bridge.network.ScannedNetworkState
import org.froonn.all_in_one.feature.bridge.server.PairingPayload
import org.froonn.all_in_one.feature.bridge.service.AndroidBridgeController

data class BridgeUiState(
    val connection: BridgeConnectionState = BridgeConnectionState(isAvailable = true),
    val settings: BridgeSettings = BridgeSettings(),
    val network: ScannedNetworkState = ScannedNetworkState(wireGuardIp = null, localEndpoints = emptyList()),
    val certSha256: String = "",
    val pairingJson: String = "",
    val hasStoragePermission: Boolean = false,
    val showQrSheet: Boolean = false,
    val showRootPickerSheet: Boolean = false,
)

class BridgeViewModel(
    private val controller: AndroidBridgeController,
    private val settingsRepository: BridgeSettingsRepository,
    private val identityManager: TlsIdentityManager,
    private val networkScanner: NetworkInterfaceScanner,
    private val permissionInspector: SystemPermissionInspector,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {

    private val json = Json { encodeDefaults = true }

    private data class IdentitySnapshot(
        val certSha256: String = "",
        val bearerToken: String = "",
    )

    private data class UiOverlayState(
        val hasStoragePermission: Boolean = false,
        val showQrSheet: Boolean = false,
        val showRootPickerSheet: Boolean = false,
    )

    private val storagePermissionRequirement = PermissionRequirement(
        id = SystemPermissionId.MANAGE_EXTERNAL_STORAGE,
        title = "All files access",
        rationale = "WebDAV network drive",
    )

    private val identityFlow = MutableStateFlow(IdentitySnapshot())
    private val networkFlow = MutableStateFlow(ScannedNetworkState(null, emptyList()))
    private val overlayFlow = MutableStateFlow(
        UiOverlayState(
            hasStoragePermission = permissionInspector.check(storagePermissionRequirement).isGranted,
        ),
    )

    val uiState: StateFlow<BridgeUiState> = combine(
        controller.connectionState,
        settingsRepository.settings,
        networkFlow,
        identityFlow,
        overlayFlow,
    ) { connection, settings, network, identity, overlay ->
        val pairingJson = if (identity.certSha256.isNotEmpty() && identity.bearerToken.isNotEmpty()) {
            val payload = PairingPayload(
                device = settings.deviceName,
                port = settings.port,
                wireGuardIp = network.wireGuardIp,
                localIps = network.localEndpoints.map { it.address },
                token = identity.bearerToken,
                certSha256 = identity.certSha256,
            )
            json.encodeToString(payload)
        } else {
            ""
        }

        BridgeUiState(
            connection = connection,
            settings = settings,
            network = network,
            certSha256 = identity.certSha256,
            pairingJson = pairingJson,
            hasStoragePermission = overlay.hasStoragePermission,
            showQrSheet = overlay.showQrSheet,
            showRootPickerSheet = overlay.showRootPickerSheet,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = BridgeUiState(
            hasStoragePermission = overlayFlow.value.hasStoragePermission,
        ),
    )

    init {
        loadIdentityAndNetwork()
    }

    private fun loadIdentityAndNetwork() {
        viewModelScope.launch {
            val identity = withContext(dispatchers.io) {
                identityManager.getOrCreateIdentity()
            }
            identityFlow.value = IdentitySnapshot(
                certSha256 = identity.certSha256Hex,
                bearerToken = identity.bearerToken,
            )
            refreshNetwork()
        }
    }

    fun refreshStoragePermission() {
        val granted = permissionInspector.check(storagePermissionRequirement).isGranted
        overlayFlow.update { it.copy(hasStoragePermission = granted) }
    }

    fun createStoragePermissionIntent(): Intent =
        permissionInspector.createSettingsIntent(SystemPermissionId.MANAGE_EXTERNAL_STORAGE)

    fun refreshNetwork() {
        viewModelScope.launch {
            val manualWg = uiState.value.settings.manualWireGuardIp
            val scanned = withContext(dispatchers.io) {
                networkScanner.scan(manualWg)
            }
            networkFlow.value = scanned
        }
    }

    fun toggleBridge(enabled: Boolean) {
        if (enabled) controller.start() else controller.stop()
    }

    fun setWebDavEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setWebDavEnabled(enabled)
        }
    }

    fun setWebDavRootPath(path: String) {
        viewModelScope.launch {
            settingsRepository.setWebDavRootPath(path)
        }
    }

    fun setFilterMacOsMetadata(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setFilterMacOsMetadata(enabled)
        }
    }

    fun setAccessPolicy(policy: BridgeAccessPolicy) {
        viewModelScope.launch {
            settingsRepository.setAccessPolicy(policy)
        }
    }

    fun setManualWireGuardIp(ip: String) {
        viewModelScope.launch {
            settingsRepository.setManualWireGuardIp(ip)
            val scanned = withContext(dispatchers.io) {
                networkScanner.scan(ip)
            }
            networkFlow.value = scanned
        }
    }

    fun openQrSheet() {
        refreshNetwork()
        overlayFlow.update { it.copy(showQrSheet = true) }
    }

    fun dismissQrSheet() {
        overlayFlow.update { it.copy(showQrSheet = false) }
    }

    fun openRootPickerSheet() {
        overlayFlow.update { it.copy(showRootPickerSheet = true) }
    }

    fun dismissRootPickerSheet() {
        overlayFlow.update { it.copy(showRootPickerSheet = false) }
    }

    fun rotateToken() {
        viewModelScope.launch {
            val updated = withContext(dispatchers.io) {
                identityManager.rotateBearerToken()
            }
            identityFlow.update {
                it.copy(
                    certSha256 = updated.certSha256Hex,
                    bearerToken = updated.bearerToken,
                )
            }
        }
    }

    fun regenerateCertificate() {
        viewModelScope.launch {
            val updated = withContext(dispatchers.io) {
                identityManager.regenerateCertificate()
            }
            identityFlow.value = IdentitySnapshot(
                certSha256 = updated.certSha256Hex,
                bearerToken = updated.bearerToken,
            )
            controller.restartIfRunning()
        }
    }
}
