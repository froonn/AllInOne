package org.froonn.all_in_one.feature.metro.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import org.froonn.all_in_one.core.common.AppResult
import org.froonn.all_in_one.feature.metro.data.MetroRepository
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

interface MetroSyncScheduler {
    fun schedule(intervalHours: Int)
}

class WorkManagerMetroSyncScheduler(
    private val context: Context,
) : MetroSyncScheduler {

    override fun schedule(intervalHours: Int) {
        val workManager = WorkManager.getInstance(context)
        if (intervalHours <= 0) {
            workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<MetroSyncWorker>(
            intervalHours.toLong(),
            TimeUnit.HOURS,
        )
            .setConstraints(constraints)
            .build()

        workManager.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    companion object {
        const val UNIQUE_WORK_NAME = "all_in_one_metro_sync"
    }
}

class MetroSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params), KoinComponent {

    private val repository: MetroRepository by inject()
    private val notifier: MetroNotifier by inject()

    override suspend fun doWork(): Result {
        val result = repository.refreshAllCards()
        val state = repository.state.first()

        if (state.lowTripsThreshold > 0) {
            for (card in state.cards) {
                val trips = card.cache?.remainingTrips ?: continue
                if (trips <= state.lowTripsThreshold) {
                    val token = "${trips}_${card.cache.validUntil.orEmpty()}"
                    if (state.lastNotifiedTokens[card.id] != token) {
                        notifier.notifyLowTrips(card, trips)
                        repository.markNotified(card.id, token)
                    }
                }
            }
        }

        return when (result) {
            is AppResult.Success -> Result.success()
            is AppResult.Failure -> Result.retry()
        }
    }
}
