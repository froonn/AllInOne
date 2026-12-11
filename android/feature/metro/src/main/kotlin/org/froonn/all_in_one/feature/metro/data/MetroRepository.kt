package org.froonn.all_in_one.feature.metro.data

import android.content.Context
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import org.froonn.all_in_one.core.common.AppError
import org.froonn.all_in_one.core.common.AppResult
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.metro.model.MetroCard
import org.froonn.all_in_one.feature.metro.model.MetroCardCache
import org.froonn.all_in_one.feature.metro.model.MetroLanguage
import org.froonn.all_in_one.feature.metro.model.MetroStorageState

interface MetroWidgetUpdater {
    suspend fun updateAll()
}

interface MetroRepository {
    val state: Flow<MetroStorageState>

    suspend fun addCard(name: String, rawNumber: String): AppResult<MetroCard>
    suspend fun updateCard(cardId: String, name: String, rawNumber: String): AppResult<MetroCard>
    suspend fun deleteCard(cardId: String)
    suspend fun refreshCard(cardId: String): AppResult<MetroCardCache>
    suspend fun refreshAllCards(): AppResult<Unit>
    suspend fun setLanguage(language: MetroLanguage)
    suspend fun setAutoRefreshIntervalHours(hours: Int)
    suspend fun setLowTripsThresholds(thresholds: List<Int>)
    suspend fun setLowDaysThresholds(days: List<Int>)
    suspend fun markNotified(cardId: String, token: String)
    suspend fun clearNotified(cardId: String)
}

private val Context.metroDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "all_in_one_metro",
)

class DataStoreMetroRepository(
    private val dataStore: DataStore<Preferences>,
    private val apiClient: MetroApiClient,
    private val timeProvider: TimeProvider,
    private val widgetUpdater: MetroWidgetUpdater? = null,
) : MetroRepository {

    constructor(
        context: Context,
        apiClient: MetroApiClient,
        timeProvider: TimeProvider,
        widgetUpdater: MetroWidgetUpdater? = null,
    ) : this(context.metroDataStore, apiClient, timeProvider, widgetUpdater)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private object Keys {
        val STATE_JSON = stringPreferencesKey("metro_state_json")
    }

    override val state: Flow<MetroStorageState> = dataStore.data
        .catch { ex ->
            if (ex is IOException) emit(emptyPreferences()) else throw ex
        }
        .map { prefs ->
            prefs[Keys.STATE_JSON]?.let { encoded ->
                runCatching { json.decodeFromString<MetroStorageState>(encoded) }.getOrNull()
            } ?: MetroStorageState()
        }

    override suspend fun addCard(name: String, rawNumber: String): AppResult<MetroCard> {
        val digits = rawNumber.filter { it.isDigit() }
        if (digits.length != 16) {
            return AppResult.Failure(AppError.Validation("Введите 16 цифр номера карты."))
        }
        val cleanName = name.trim().ifEmpty { "Основная карта" }
        val card = MetroCard(
            id = UUID.randomUUID().toString(),
            name = cleanName,
            number = digits,
        )
        updateState { current ->
            current.copy(cards = current.cards + card)
        }
        widgetUpdater?.updateAll()
        return AppResult.Success(card)
    }

    override suspend fun updateCard(
        cardId: String,
        name: String,
        rawNumber: String,
    ): AppResult<MetroCard> {
        val digits = rawNumber.filter { it.isDigit() }
        if (digits.length != 16) {
            return AppResult.Failure(AppError.Validation("Введите 16 цифр номера карты."))
        }
        val cleanName = name.trim().ifEmpty { "Карта метро" }
        var updatedCard: MetroCard? = null
        updateState { current ->
            val nextCards = current.cards.map { card ->
                if (card.id == cardId) {
                    val numberChanged = card.number != digits
                    card.copy(
                        name = cleanName,
                        number = digits,
                        cache = if (numberChanged) null else card.cache,
                    ).also { updatedCard = it }
                } else {
                    card
                }
            }
            current.copy(cards = nextCards)
        }
        widgetUpdater?.updateAll()
        return updatedCard?.let { AppResult.Success(it) }
            ?: AppResult.Failure(AppError.NotFound("Карта не найдена."))
    }

    override suspend fun deleteCard(cardId: String) {
        updateState { current ->
            current.copy(
                cards = current.cards.filterNot { it.id == cardId },
                lastNotifiedTokens = current.lastNotifiedTokens - cardId,
            )
        }
        widgetUpdater?.updateAll()
    }

    override suspend fun refreshCard(cardId: String): AppResult<MetroCardCache> {
        val current = state.first()
        val card = current.cards.firstOrNull { it.id == cardId }
            ?: return AppResult.Failure(AppError.NotFound("Карта не найдена."))

        return when (val response = apiClient.fetchCardInfo(card.number, current.language)) {
            is AppResult.Failure -> response
            is AppResult.Success -> {
                val parsed = response.value
                val cache = MetroCardCache(
                    rawSummary = parsed.rawSummary,
                    detailLines = parsed.detailLines,
                    remainingTrips = parsed.remainingTrips,
                    validUntil = parsed.validUntil,
                    cardFound = parsed.cardFound,
                    updatedAtMillis = timeProvider.nowMillis(),
                )
                updateState { latest ->
                    latest.copy(
                        cards = latest.cards.map { item ->
                            if (item.id == cardId) item.copy(cache = cache) else item
                        },
                    )
                }
                widgetUpdater?.updateAll()
                AppResult.Success(cache)
            }
        }
    }

    override suspend fun refreshAllCards(): AppResult<Unit> {
        val current = state.first()
        if (current.cards.isEmpty()) return AppResult.Success(Unit)

        var firstError: AppError? = null
        for (card in current.cards) {
            val result = refreshCard(card.id)
            if (result is AppResult.Failure && firstError == null) {
                firstError = result.error
            }
        }
        return firstError?.let { AppResult.Failure(it) } ?: AppResult.Success(Unit)
    }

    override suspend fun setLanguage(language: MetroLanguage) {
        updateState { it.copy(language = language) }
    }

    override suspend fun setAutoRefreshIntervalHours(hours: Int) {
        updateState { it.copy(autoRefreshIntervalHours = hours.coerceAtLeast(0)) }
    }

    override suspend fun setLowTripsThresholds(thresholds: List<Int>) {
        val normalized = thresholds.filter { it > 0 }.distinct().sortedDescending()
        updateState {
            it.copy(
                lowTripsThresholds = normalized,
                lowTripsThreshold = normalized.maxOrNull() ?: 0,
            )
        }
    }

    override suspend fun setLowDaysThresholds(days: List<Int>) {
        val normalized = days.filter { it > 0 }.distinct().sortedDescending()
        updateState {
            it.copy(
                lowDaysThresholds = normalized,
                lowDaysThreshold = normalized.maxOrNull() ?: 0,
            )
        }
    }

    override suspend fun markNotified(cardId: String, token: String) {
        updateState { current ->
            current.copy(lastNotifiedTokens = current.lastNotifiedTokens + (cardId to token))
        }
    }

    override suspend fun clearNotified(cardId: String) {
        updateState { current ->
            if (cardId !in current.lastNotifiedTokens) {
                current
            } else {
                current.copy(lastNotifiedTokens = current.lastNotifiedTokens - cardId)
            }
        }
    }

    private suspend fun updateState(transform: (MetroStorageState) -> MetroStorageState) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.STATE_JSON]?.let { encoded ->
                runCatching { json.decodeFromString<MetroStorageState>(encoded) }.getOrNull()
            } ?: MetroStorageState()
            val next = transform(current)
            prefs[Keys.STATE_JSON] = json.encodeToString(next)
        }
    }
}
