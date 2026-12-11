package org.froonn.all_in_one.feature.clipboard.data

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import org.froonn.all_in_one.feature.clipboard.model.ClipboardDirection
import org.froonn.all_in_one.feature.clipboard.model.ClipboardHistoryItem
import org.froonn.all_in_one.feature.clipboard.model.ClipboardSettings
import org.froonn.all_in_one.feature.clipboard.model.ClipboardStorageState

interface SystemClipboardAdapter {
    fun readText(): String?
    fun writeText(text: String, sensitive: Boolean = false)
}

class AndroidClipboardAdapter(
    private val context: Context,
) : SystemClipboardAdapter {

    private val clipboardManager: ClipboardManager?
        get() = context.getSystemService(ClipboardManager::class.java)

    override fun readText(): String? {
        val manager = clipboardManager ?: return null
        val clip = runCatching { manager.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount <= 0) return null
        return runCatching { clip.getItemAt(0).coerceToText(context)?.toString() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    override fun writeText(text: String, sensitive: Boolean) {
        val manager = clipboardManager ?: return
        val clip = ClipData.newPlainText("AllInOne", text)
        if (sensitive) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        runCatching { manager.setPrimaryClip(clip) }
    }
}

interface ClipboardRepository {
    val state: Flow<ClipboardStorageState>

    suspend fun recordItem(
        text: String,
        direction: ClipboardDirection,
        peerName: String,
        timestampMillis: Long,
        isSensitive: Boolean = false,
    )

    suspend fun deleteItem(id: String)
    suspend fun clearHistory()
    suspend fun setAutoApplyIncoming(enabled: Boolean)
    suspend fun setAutoPushOnResume(enabled: Boolean)
    suspend fun setKeepHistory(enabled: Boolean)
}

private val Context.clipboardDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "all_in_one_clipboard",
)

class DataStoreClipboardRepository(
    private val dataStore: DataStore<Preferences>,
) : ClipboardRepository {

    constructor(context: Context) : this(context.clipboardDataStore)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private object Keys {
        val STATE_JSON = stringPreferencesKey("clipboard_state_json")
    }

    override val state: Flow<ClipboardStorageState> = dataStore.data
        .catch { ex ->
            if (ex is IOException) emit(emptyPreferences()) else throw ex
        }
        .map { prefs ->
            prefs[Keys.STATE_JSON]?.let { encoded ->
                runCatching { json.decodeFromString<ClipboardStorageState>(encoded) }.getOrNull()
            } ?: ClipboardStorageState()
        }

    override suspend fun recordItem(
        text: String,
        direction: ClipboardDirection,
        peerName: String,
        timestampMillis: Long,
        isSensitive: Boolean,
    ) {
        updateState { current ->
            if (!current.settings.keepHistory) return@updateState current
            val newItem = ClipboardHistoryItem(
                id = UUID.randomUUID().toString(),
                text = text,
                direction = direction,
                peerName = peerName,
                timestampMillis = timestampMillis,
                isSensitive = isSensitive,
            )
            // Deduplicate consecutive identical entries with the same direction
            val trimmed = current.items.filterNot {
                it.text == text && it.direction == direction
            }
            current.copy(items = (listOf(newItem) + trimmed).take(MAX_HISTORY_ITEMS))
        }
    }

    override suspend fun deleteItem(id: String) {
        updateState { current ->
            current.copy(items = current.items.filterNot { it.id == id })
        }
    }

    override suspend fun clearHistory() {
        updateState { current ->
            current.copy(items = emptyList())
        }
    }

    override suspend fun setAutoApplyIncoming(enabled: Boolean) {
        updateState { current ->
            current.copy(settings = current.settings.copy(autoApplyIncoming = enabled))
        }
    }

    override suspend fun setAutoPushOnResume(enabled: Boolean) {
        updateState { current ->
            current.copy(settings = current.settings.copy(autoPushOnResume = enabled))
        }
    }

    override suspend fun setKeepHistory(enabled: Boolean) {
        updateState { current ->
            current.copy(
                settings = current.settings.copy(keepHistory = enabled),
                items = if (enabled) current.items else emptyList(),
            )
        }
    }

    private suspend fun updateState(transform: (ClipboardStorageState) -> ClipboardStorageState) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.STATE_JSON]?.let { encoded ->
                runCatching { json.decodeFromString<ClipboardStorageState>(encoded) }.getOrNull()
            } ?: ClipboardStorageState()
            val next = transform(current)
            prefs[Keys.STATE_JSON] = json.encodeToString(next)
        }
    }

    companion object {
        const val MAX_HISTORY_ITEMS = 30
    }
}
