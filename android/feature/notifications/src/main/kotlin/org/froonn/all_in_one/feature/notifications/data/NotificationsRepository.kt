package org.froonn.all_in_one.feature.notifications.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import org.froonn.all_in_one.feature.notifications.model.NotificationEventLogEntry
import org.froonn.all_in_one.feature.notifications.model.NotificationsSettings

interface NotificationsRepository {
    val settings: Flow<NotificationsSettings>

    suspend fun setForwardCalls(enabled: Boolean)
    suspend fun setAutoPauseMediaOnCall(enabled: Boolean)
    suspend fun setForwardOtpCodes(enabled: Boolean)
    suspend fun setSyncDnd(enabled: Boolean)
}

private val Context.notificationsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "all_in_one_notifications_settings",
)

class DataStoreNotificationsRepository(
    private val dataStore: DataStore<Preferences>,
) : NotificationsRepository {

    constructor(context: Context) : this(context.notificationsDataStore)

    private object Keys {
        val FORWARD_CALLS = booleanPreferencesKey("forward_calls")
        val AUTO_PAUSE_MEDIA = booleanPreferencesKey("auto_pause_media_on_call")
        val FORWARD_OTP = booleanPreferencesKey("forward_otp_codes")
        val SYNC_DND = booleanPreferencesKey("sync_dnd")
    }

    override val settings: Flow<NotificationsSettings> = dataStore.data
        .catch { ex ->
            if (ex is IOException) emit(emptyPreferences()) else throw ex
        }
        .map { prefs ->
            NotificationsSettings(
                forwardCalls = prefs[Keys.FORWARD_CALLS] ?: true,
                autoPauseMediaOnCall = prefs[Keys.AUTO_PAUSE_MEDIA] ?: true,
                forwardOtpCodes = prefs[Keys.FORWARD_OTP] ?: true,
                syncDnd = prefs[Keys.SYNC_DND] ?: true,
            )
        }

    override suspend fun setForwardCalls(enabled: Boolean) {
        dataStore.edit { it[Keys.FORWARD_CALLS] = enabled }
    }

    override suspend fun setAutoPauseMediaOnCall(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_PAUSE_MEDIA] = enabled }
    }

    override suspend fun setForwardOtpCodes(enabled: Boolean) {
        dataStore.edit { it[Keys.FORWARD_OTP] = enabled }
    }

    override suspend fun setSyncDnd(enabled: Boolean) {
        dataStore.edit { it[Keys.SYNC_DND] = enabled }
    }
}

class NotificationsEventLog {
    private val _entries = MutableStateFlow<List<NotificationEventLogEntry>>(emptyList())
    val entries: StateFlow<List<NotificationEventLogEntry>> = _entries.asStateFlow()

    fun append(entry: NotificationEventLogEntry) {
        _entries.update { current ->
            (listOf(entry) + current).take(MAX_ENTRIES)
        }
    }

    fun clear() {
        _entries.value = emptyList()
    }

    companion object {
        private const val MAX_ENTRIES = 30
    }
}
