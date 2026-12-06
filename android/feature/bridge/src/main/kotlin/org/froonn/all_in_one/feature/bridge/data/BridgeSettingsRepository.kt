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

data class BridgeSettings(
    val port: Int = DEFAULT_BRIDGE_PORT,
    val accessPolicy: BridgeAccessPolicy = BridgeAccessPolicy.LAN_AND_WIREGUARD,
    val webDavEnabled: Boolean = false,
    val manualWireGuardIp: String = "",
    val deviceName: String = defaultDeviceName(),
)

private fun defaultDeviceName(): String =
    Build.MODEL?.takeIf { it.isNotBlank() } ?: "Galaxy S24"

interface BridgeSettingsRepository {
    val settings: Flow<BridgeSettings>

    suspend fun setAccessPolicy(policy: BridgeAccessPolicy)
    suspend fun setWebDavEnabled(enabled: Boolean)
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

            BridgeSettings(
                port = prefs[Keys.PORT] ?: DEFAULT_BRIDGE_PORT,
                accessPolicy = policy,
                webDavEnabled = prefs[Keys.WEBDAV_ENABLED] ?: false,
                manualWireGuardIp = prefs[Keys.MANUAL_WG_IP].orEmpty(),
            )
        }

    override suspend fun setAccessPolicy(policy: BridgeAccessPolicy) {
        dataStore.edit { it[Keys.ACCESS_POLICY] = policy.name }
    }

    override suspend fun setWebDavEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.WEBDAV_ENABLED] = enabled }
    }

    override suspend fun setManualWireGuardIp(ip: String) {
        dataStore.edit { it[Keys.MANUAL_WG_IP] = ip.trim() }
    }

    override suspend fun setPort(port: Int) {
        dataStore.edit { it[Keys.PORT] = port.coerceIn(1024, 65535) }
    }
}
