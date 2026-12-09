package org.froonn.all_in_one.feature.bridge.data

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.froonn.all_in_one.core.bridge.BridgeAccessPolicy
import org.froonn.all_in_one.core.bridge.DEFAULT_BRIDGE_PORT

const val DEFAULT_WEBDAV_ROOT_PATH = "/storage/emulated/0"

enum class WebDavRootPreset(val path: String) {
    INTERNAL_STORAGE(DEFAULT_WEBDAV_ROOT_PATH),
    DOWNLOAD("$DEFAULT_WEBDAV_ROOT_PATH/Download"),
    DCIM("$DEFAULT_WEBDAV_ROOT_PATH/DCIM"),
    DOCUMENTS("$DEFAULT_WEBDAV_ROOT_PATH/Documents"),
    CUSTOM(""),
    ;

    companion object {
        fun fromPath(path: String): WebDavRootPreset {
            val normalized = path.trimEnd('/').ifEmpty { "/" }
            return entries.firstOrNull { it != CUSTOM && it.path == normalized } ?: CUSTOM
        }
    }
}

data class BridgeSettings(
    val port: Int = DEFAULT_BRIDGE_PORT,
    val accessPolicy: BridgeAccessPolicy = BridgeAccessPolicy.LAN_AND_WIREGUARD,
    val webDavEnabled: Boolean = false,
    val webDavRootPath: String = DEFAULT_WEBDAV_ROOT_PATH,
    val filterMacOsMetadata: Boolean = true,
    val manualWireGuardIp: String = "",
    val deviceName: String = defaultDeviceName(),
)

private fun defaultDeviceName(): String =
    Build.MODEL?.takeIf { it.isNotBlank() } ?: "Galaxy S24"

interface BridgeSettingsRepository {
    val settings: Flow<BridgeSettings>

    suspend fun setAccessPolicy(policy: BridgeAccessPolicy)
    suspend fun setWebDavEnabled(enabled: Boolean)
    suspend fun setWebDavRootPath(path: String)
    suspend fun setFilterMacOsMetadata(enabled: Boolean)
    suspend fun setManualWireGuardIp(ip: String)
    suspend fun setPort(port: Int)
}

private val Context.bridgeDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "all_in_one_bridge_settings",
)

class DataStoreBridgeSettingsRepository(
    private val dataStore: DataStore<Preferences>,
) : BridgeSettingsRepository {

    constructor(context: Context) : this(context.bridgeDataStore)

    private object Keys {
        val PORT = intPreferencesKey("port")
        val ACCESS_POLICY = stringPreferencesKey("access_policy")
        val WEBDAV_ENABLED = booleanPreferencesKey("webdav_enabled")
        val WEBDAV_ROOT_PATH = stringPreferencesKey("webdav_root_path")
        val FILTER_MACOS_METADATA = booleanPreferencesKey("filter_macos_metadata")
        val MANUAL_WG_IP = stringPreferencesKey("manual_wg_ip")
    }

    override val settings: Flow<BridgeSettings> = dataStore.data
        .catch { ex ->
            if (ex is IOException) emit(emptyPreferences()) else throw ex
        }
        .map { prefs ->
            val policy = prefs[Keys.ACCESS_POLICY]
                ?.let { raw -> runCatching { BridgeAccessPolicy.valueOf(raw) }.getOrNull() }
                ?: BridgeAccessPolicy.LAN_AND_WIREGUARD

            val storedRoot = prefs[Keys.WEBDAV_ROOT_PATH]
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: DEFAULT_WEBDAV_ROOT_PATH

            BridgeSettings(
                port = prefs[Keys.PORT] ?: DEFAULT_BRIDGE_PORT,
                accessPolicy = policy,
                webDavEnabled = prefs[Keys.WEBDAV_ENABLED] ?: false,
                webDavRootPath = storedRoot,
                filterMacOsMetadata = prefs[Keys.FILTER_MACOS_METADATA] ?: true,
                manualWireGuardIp = prefs[Keys.MANUAL_WG_IP].orEmpty(),
            )
        }

    override suspend fun setAccessPolicy(policy: BridgeAccessPolicy) {
        dataStore.edit { it[Keys.ACCESS_POLICY] = policy.name }
    }

    override suspend fun setWebDavEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.WEBDAV_ENABLED] = enabled }
    }

    override suspend fun setWebDavRootPath(path: String) {
        val cleaned = path.trim().trimEnd('/').ifEmpty { DEFAULT_WEBDAV_ROOT_PATH }
        dataStore.edit { it[Keys.WEBDAV_ROOT_PATH] = cleaned }
    }

    override suspend fun setFilterMacOsMetadata(enabled: Boolean) {
        dataStore.edit { it[Keys.FILTER_MACOS_METADATA] = enabled }
    }

    override suspend fun setManualWireGuardIp(ip: String) {
        dataStore.edit { it[Keys.MANUAL_WG_IP] = ip.trim() }
    }

    override suspend fun setPort(port: Int) {
        dataStore.edit { it[Keys.PORT] = port.coerceIn(1024, 65535) }
    }
}
