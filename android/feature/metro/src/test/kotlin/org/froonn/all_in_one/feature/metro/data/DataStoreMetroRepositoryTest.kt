package org.froonn.all_in_one.feature.metro.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.froonn.all_in_one.core.common.AppError
import org.froonn.all_in_one.core.common.AppResult
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.metro.model.MetroLanguage
import org.froonn.all_in_one.feature.metro.model.ParsedMetroResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreMetroRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun preservesCachedDataWhenNetworkRefreshFails() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.newFolder(), "metro.preferences_pb") },
        )
        var shouldFail = false
        var widgetUpdates = 0

        val apiClient = object : MetroApiClient {
            override suspend fun fetchCardInfo(
                cardNumber: String,
                language: MetroLanguage,
            ): AppResult<ParsedMetroResponse> = if (shouldFail) {
                AppResult.Failure(AppError.Network("VPN blocked"))
            } else {
                AppResult.Success(
                    ParsedMetroResponse(
                        rawSummary = "Осталось 12 поездок до 20.01.2027",
                        detailLines = listOf("Осталось 12 поездок до 20.01.2027"),
                        remainingTrips = 12,
                        validUntil = "20.01.2027",
                        cardFound = true,
                    ),
                )
            }
        }

        val repository = DataStoreMetroRepository(
            dataStore = dataStore,
            apiClient = apiClient,
            timeProvider = object : TimeProvider {
                override fun nowMillis(): Long = 1_733_500_000_000L
            },
            widgetUpdater = object : MetroWidgetUpdater {
                override suspend fun updateAll() {
                    widgetUpdates++
                }
            },
        )

        val addResult = repository.addCard("Основная", "1234 5678 1234 5678")
        assertTrue(addResult is AppResult.Success)
        val cardId = (addResult as AppResult.Success).value.id

        val firstRefresh = repository.refreshCard(cardId)
        assertTrue(firstRefresh is AppResult.Success)
        assertEquals(2, widgetUpdates)

        shouldFail = true
        val offlineRefresh = repository.refreshCard(cardId)
        assertTrue(offlineRefresh is AppResult.Failure)

        val storedCard = repository.state.first().cards.single()
        assertNotNull(storedCard.cache)
        assertEquals(12, storedCard.cache?.remainingTrips)
        assertEquals("20.01.2027", storedCard.cache?.validUntil)

        // Multi-threshold persistence & notification token reset
        repository.setLowTripsThresholds(listOf(1, 5, 5))
        repository.setLowDaysThresholds(listOf(7, 1))
        repository.markNotified(cardId, "trips_t5_20.01.2027")
        var updated = repository.state.first()
        assertEquals(listOf(5, 1), updated.effectiveTripThresholds)
        assertEquals(listOf(7, 1), updated.effectiveDayThresholds)
        assertEquals("trips_t5_20.01.2027", updated.lastNotifiedTokens[cardId])

        repository.clearNotified(cardId)
        updated = repository.state.first()
        assertTrue(cardId !in updated.lastNotifiedTokens)
    }
}
