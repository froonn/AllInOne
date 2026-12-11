package org.froonn.all_in_one.feature.status.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import org.froonn.all_in_one.feature.status.model.LaptopTelemetry
import org.froonn.all_in_one.feature.status.model.StatusStorageState
import org.froonn.all_in_one.feature.status.model.VpsStatusSnapshot

interface StatusWidgetUpdater {
    suspend fun updateAll()
}

interface StatusRepository {
    val state: Flow<StatusStorageState>

    suspend fun saveLaptopTelemetry(telemetry: LaptopTelemetry)
    suspend fun saveVpsStatus(snapshot: VpsStatusSnapshot)
    suspend fun setSyncPowerModes(enabled: Boolean)
    suspend fun setAlertsEnabled(enabled: Boolean)
    suspend fun setLaptopLowThreshold(percent: Int)
    suspend fun setPhoneHighThreshold(percent: Int)
    suspend fun setVpsConfig(endpointUrl: String, bearerToken: String)
}

private val Context.statusDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "all_in_one_status",
)

class DataStoreStatusRepository(
    private val dataStore: DataStore<Preferences>,
    private val widgetUpdater: StatusWidgetUpdater? = null,
) : StatusRepository {

    constructor(
        context: Context,
        widgetUpdater: StatusWidgetUpdater? = null,
    ) : this(context.statusDataStore, widgetUpdater)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private object Keys {
        val STATE_JSON = stringPreferencesKey("status_state_json")
    }

    override val state: Flow<StatusStorageState> = dataStore.data
        .catch { ex ->
            if (ex is IOException) emit(emptyPreferences()) else throw ex
        }
        .map { prefs ->
            prefs[Keys.STATE_JSON]?.let { encoded ->
                runCatching { json.decodeFromString<StatusStorageState>(encoded) }.getOrNull()
            } ?: StatusStorageState()
        }

    override suspend fun saveLaptopTelemetry(telemetry: LaptopTelemetry) {
        updateState { it.copy(cachedLaptop = telemetry) }
        widgetUpdater?.updateAll()
    }

    override suspend fun saveVpsStatus(snapshot: VpsStatusSnapshot) {
        updateState { it.copy(cachedVps = snapshot) }
        widgetUpdater?.updateAll()
    }

    override suspend fun setSyncPowerModes(enabled: Boolean) {
        updateState { it.copy(settings = it.settings.copy(syncPowerModes = enabled)) }
    }

    override suspend fun setAlertsEnabled(enabled: Boolean) {
        updateState { it.copy(settings = it.settings.copy(alertsEnabled = enabled)) }
    }

    override suspend fun setLaptopLowThreshold(percent: Int) {
        updateState {
            it.copy(settings = it.settings.copy(laptopLowBatteryThreshold = percent.coerceIn(5, 50)))
        }
    }

    override suspend fun setPhoneHighThreshold(percent: Int) {
        updateState {
            it.copy(settings = it.settings.copy(phoneHighBatteryThreshold = percent.coerceIn(60, 100)))
        }
    }

    override suspend fun setVpsConfig(endpointUrl: String, bearerToken: String) {
        updateState {
            it.copy(
                settings = it.settings.copy(
                    vpsEndpointUrl = endpointUrl.trim().trimEnd('/'),
                    vpsBearerToken = bearerToken.trim(),
                ),
            )
        }
    }

    private suspend fun updateState(transform: (StatusStorageState) -> StatusStorageState) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.STATE_JSON]?.let { encoded ->
                runCatching { json.decodeFromString<StatusStorageState>(encoded) }.getOrNull()
            } ?: StatusStorageState()
            val next = transform(current)
            prefs[Keys.STATE_JSON] = json.encodeToString(next)
        }
    }
}
