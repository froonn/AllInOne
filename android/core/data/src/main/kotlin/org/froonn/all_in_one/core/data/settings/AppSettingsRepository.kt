package org.froonn.all_in_one.core.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.froonn.all_in_one.core.model.AppSettings
import org.froonn.all_in_one.core.model.FeatureId
import org.froonn.all_in_one.core.model.ThemeMode

interface AppSettingsRepository {
    val settings: Flow<AppSettings>

    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setDynamicColor(enabled: Boolean)
    suspend fun setAmoledBlack(enabled: Boolean)
    suspend fun setFeatureVisible(id: FeatureId, visible: Boolean)
    suspend fun setFeatureOrder(order: List<FeatureId>)
}

private val Context.appSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "all_in_one_settings",
)

class DataStoreAppSettingsRepository(
    private val dataStore: DataStore<Preferences>,
) : AppSettingsRepository {

    constructor(context: Context) : this(context.appSettingsDataStore)

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val AMOLED_BLACK = booleanPreferencesKey("amoled_black")
        val HIDDEN_FEATURES = stringSetPreferencesKey("hidden_features")
        val FEATURE_ORDER = stringPreferencesKey("feature_order")
    }

    override val settings: Flow<AppSettings> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val mode = prefs[Keys.THEME_MODE]
                ?.let { raw -> runCatching { ThemeMode.valueOf(raw) }.getOrNull() }
                ?: ThemeMode.SYSTEM

            val order = prefs[Keys.FEATURE_ORDER]
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?: emptyList()

            AppSettings(
                themeMode = mode,
                dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: true,
                amoledBlack = prefs[Keys.AMOLED_BLACK] ?: false,
                hiddenFeatureIds = prefs[Keys.HIDDEN_FEATURES] ?: emptySet(),
                featureOrder = order,
            )
        }

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    override suspend fun setDynamicColor(enabled: Boolean) {
        dataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    override suspend fun setAmoledBlack(enabled: Boolean) {
        dataStore.edit { it[Keys.AMOLED_BLACK] = enabled }
    }

    override suspend fun setFeatureVisible(id: FeatureId, visible: Boolean) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.HIDDEN_FEATURES]?.toMutableSet() ?: mutableSetOf()
            if (visible) {
                current.remove(id.value)
            } else {
                current.add(id.value)
            }
            prefs[Keys.HIDDEN_FEATURES] = current
        }
    }

    override suspend fun setFeatureOrder(order: List<FeatureId>) {
        dataStore.edit { prefs ->
            prefs[Keys.FEATURE_ORDER] = order.joinToString(",") { it.value }
        }
    }
}
