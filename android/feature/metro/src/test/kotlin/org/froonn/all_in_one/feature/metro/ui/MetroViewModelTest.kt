package org.froonn.all_in_one.feature.metro.ui

import app.cash.turbine.test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.froonn.all_in_one.core.common.AppError
import org.froonn.all_in_one.core.common.AppResult
import org.froonn.all_in_one.feature.metro.data.MetroRepository
import org.froonn.all_in_one.feature.metro.model.MetroCard
import org.froonn.all_in_one.feature.metro.model.MetroCardCache
import org.froonn.all_in_one.feature.metro.model.MetroLanguage
import org.froonn.all_in_one.feature.metro.model.MetroStorageState
import org.froonn.all_in_one.feature.metro.work.MetroSyncScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MetroViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun addsCardRefreshesImmediatelyAndSchedulesInterval() = runTest {
        val repo = FakeMetroRepository()
        val scheduledIntervals = mutableListOf<Int>()
        val scheduler = object : MetroSyncScheduler {
            override fun schedule(intervalHours: Int) {
                scheduledIntervals += intervalHours
            }
        }

        val viewModel = MetroViewModel(repo, scheduler)

        viewModel.uiState.test {
            awaitItem() // initial

            viewModel.openAddCardSheet()
            viewModel.onEditorNameChanged("Проездной")
            viewModel.onEditorNumberChanged("1234 5678 1234 5678")
            viewModel.saveEditorCard()
            advanceUntilIdle()

            var latest = awaitItem()
            while (latest.cards.isEmpty() || latest.cards.first().cache == null || latest.isAnyRefreshing) {
                latest = awaitItem()
            }

            assertNull(latest.editor)
            assertEquals("Проездной", latest.cards.single().name)
            assertEquals(15, latest.cards.single().cache?.remainingTrips)

            repo.failNextRefresh = true
            viewModel.refreshCard(latest.cards.single().id)
            advanceUntilIdle()

            var afterFail = awaitItem()
            while (afterFail.errorBanner == null) {
                afterFail = awaitItem()
            }
            assertNotNull(afterFail.errorBanner)
            assertEquals(15, afterFail.cards.single().cache?.remainingTrips)

            viewModel.setAutoRefreshIntervalHours(12)
            viewModel.toggleLowTripsThreshold(3)
            advanceUntilIdle()
            assertEquals(listOf(12), scheduledIntervals)
            assertEquals(listOf(5, 3, 1), repo.latestState.effectiveTripThresholds)

            viewModel.clearLowTripsThresholds()
            advanceUntilIdle()
            assertEquals(emptyList<Int>(), repo.latestState.effectiveTripThresholds)

            cancelAndIgnoreRemainingEvents()
        }
    }
}

private class FakeMetroRepository : MetroRepository {
    private val mutableState = MutableStateFlow(MetroStorageState())
    override val state: Flow<MetroStorageState> = mutableState.asStateFlow()
    val latestState: MetroStorageState get() = mutableState.value
    var failNextRefresh = false

    override suspend fun addCard(name: String, rawNumber: String): AppResult<MetroCard> {
        val card = MetroCard(id = "card-1", name = name, number = rawNumber.filter { it.isDigit() })
        mutableState.value = mutableState.value.copy(cards = mutableState.value.cards + card)
        return AppResult.Success(card)
    }

    override suspend fun updateCard(cardId: String, name: String, rawNumber: String): AppResult<MetroCard> =
        AppResult.Failure(AppError.NotFound("unused"))

    override suspend fun deleteCard(cardId: String) {
        mutableState.value = mutableState.value.copy(cards = mutableState.value.cards.filterNot { it.id == cardId })
    }

    override suspend fun refreshCard(cardId: String): AppResult<MetroCardCache> {
        if (failNextRefresh) {
            return AppResult.Failure(AppError.Network("Нет сети"))
        }
        val cache = MetroCardCache(
            rawSummary = "Осталось 15 поездок",
            detailLines = listOf("Осталось 15 поездок"),
            remainingTrips = 15,
            validUntil = "30.01.2027",
            cardFound = true,
            updatedAtMillis = 1_733_500_000_000L,
        )
        mutableState.value = mutableState.value.copy(
            cards = mutableState.value.cards.map { if (it.id == cardId) it.copy(cache = cache) else it },
        )
        return AppResult.Success(cache)
    }

    override suspend fun refreshAllCards(): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun setLanguage(language: MetroLanguage) {
        mutableState.value = mutableState.value.copy(language = language)
    }

    override suspend fun setAutoRefreshIntervalHours(hours: Int) {
        mutableState.value = mutableState.value.copy(autoRefreshIntervalHours = hours)
    }

    override suspend fun setLowTripsThresholds(thresholds: List<Int>) {
        val normalized = thresholds.filter { it > 0 }.distinct().sortedDescending()
        mutableState.value = mutableState.value.copy(
            lowTripsThresholds = normalized,
            lowTripsThreshold = normalized.maxOrNull() ?: 0,
        )
    }

    override suspend fun setLowDaysThresholds(days: List<Int>) {
        val normalized = days.filter { it > 0 }.distinct().sortedDescending()
        mutableState.value = mutableState.value.copy(
            lowDaysThresholds = normalized,
            lowDaysThreshold = normalized.maxOrNull() ?: 0,
        )
    }

    override suspend fun markNotified(cardId: String, token: String) = Unit

    override suspend fun clearNotified(cardId: String) = Unit
}
