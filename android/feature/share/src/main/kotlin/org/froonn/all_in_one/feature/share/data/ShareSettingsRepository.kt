package org.froonn.all_in_one.feature.share.data

import android.content.Context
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
import org.froonn.all_in_one.feature.share.model.LinkOpenAction
import org.froonn.all_in_one.feature.share.model.ShareSettings

interface ShareSettingsRepository {
    val settings: Flow<ShareSettings>

    suspend fun setConvertHeicToJpg(enabled: Boolean)
    suspend fun setLinkAction(action: LinkOpenAction)
    suspend fun setGuestTtlMinutes(minutes: Int)
    suspend fun setGuestAllowUpload(enabled: Boolean)
}

private val Context.shareDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "all_in_one_share_settings",
)

class DataStoreShareSettingsRepository(
    private val dataStore: DataStore<Preferences>,
) : ShareSettingsRepository {

    constructor(context: Context) : this(context.shareDataStore)

    private object Keys {
        val CONVERT_HEIC = booleanPreferencesKey("convert_heic_to_jpg")
        val LINK_ACTION = stringPreferencesKey("link_action")
        val GUEST_TTL_MINUTES = intPreferencesKey("guest_ttl_minutes")
        val GUEST_ALLOW_UPLOAD = booleanPreferencesKey("guest_allow_upload")
    }

    override val settings: Flow<ShareSettings> = dataStore.data
        .catch { ex ->
            if (ex is IOException) emit(emptyPreferences()) else throw ex
        }
        .map { prefs ->
            val action = prefs[Keys.LINK_ACTION]
                ?.let { raw -> runCatching { LinkOpenAction.valueOf(raw) }.getOrNull() }
                ?: LinkOpenAction.OPEN_IN_BROWSER
            ShareSettings(
                convertHeicToJpg = prefs[Keys.CONVERT_HEIC] ?: true,
                linkAction = action,
                guestTtlMinutes = (prefs[Keys.GUEST_TTL_MINUTES] ?: 15).coerceIn(5, 60),
                guestAllowUpload = prefs[Keys.GUEST_ALLOW_UPLOAD] ?: true,
            )
        }

    override suspend fun setConvertHeicToJpg(enabled: Boolean) {
        dataStore.edit { it[Keys.CONVERT_HEIC] = enabled }
    }

    override suspend fun setLinkAction(action: LinkOpenAction) {
        dataStore.edit { it[Keys.LINK_ACTION] = action.name }
    }

    override suspend fun setGuestTtlMinutes(minutes: Int) {
        dataStore.edit { it[Keys.GUEST_TTL_MINUTES] = minutes.coerceIn(5, 60) }
    }

    override suspend fun setGuestAllowUpload(enabled: Boolean) {
        dataStore.edit { it[Keys.GUEST_ALLOW_UPLOAD] = enabled }
    }
}
