package org.froonn.all_in_one.feature.metro.model

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.serialization.Serializable

@Serializable
enum class MetroLanguage(val apiValue: String, val label: String) {
    RU("ru", "Рус"),
    BY("by", "Бел"),
}

@Serializable
data class MetroCardCache(
    val rawSummary: String,
    val detailLines: List<String> = emptyList(),
    val remainingTrips: Int? = null,
    val validUntil: String? = null,
    val cardFound: Boolean = true,
    val updatedAtMillis: Long,
)

@Serializable
data class MetroCard(
    val id: String,
    val name: String,
    val number: String,
    val cache: MetroCardCache? = null,
)

@Serializable
data class MetroStorageState(
    val cards: List<MetroCard> = emptyList(),
    val language: MetroLanguage = MetroLanguage.RU,
    val autoRefreshIntervalHours: Int = 6,
    // Legacy single-threshold fields kept nullable for seamless migration of existing DataStore JSON
    val lowTripsThreshold: Int? = null,
    val lowDaysThreshold: Int? = null,
    val lowTripsThresholds: List<Int>? = null,
    val lowDaysThresholds: List<Int>? = null,
    val lastNotifiedTokens: Map<String, String> = emptyMap(),
) {
    /** Active trip thresholds sorted descending (e.g. [5, 1]). Empty means trip alerts are off. */
    val effectiveTripThresholds: List<Int>
        get() = when {
            lowTripsThresholds != null -> lowTripsThresholds.filter { it > 0 }.distinct().sortedDescending()
            lowTripsThreshold != null -> if (lowTripsThreshold > 0) listOf(lowTripsThreshold) else emptyList()
            else -> DEFAULT_TRIP_THRESHOLDS
        }

    /** Active day thresholds sorted descending (e.g. [3, 1]). Empty means expiry-day alerts are off. */
    val effectiveDayThresholds: List<Int>
        get() = when {
            lowDaysThresholds != null -> lowDaysThresholds.filter { it > 0 }.distinct().sortedDescending()
            lowDaysThreshold != null -> if (lowDaysThreshold > 0) listOf(lowDaysThreshold) else emptyList()
            else -> DEFAULT_DAY_THRESHOLDS
        }

    companion object {
        val DEFAULT_TRIP_THRESHOLDS = listOf(5, 1)
        val DEFAULT_DAY_THRESHOLDS = listOf(3, 1)
    }
}

data class ParsedMetroResponse(
    val rawSummary: String,
    val detailLines: List<String>,
    val remainingTrips: Int?,
    val validUntil: String?,
    val cardFound: Boolean,
)

sealed interface MetroCardAlert {
    data object None : MetroCardAlert
    data class Expired(val validUntil: String) : MetroCardAlert
    data class LowTrips(
        val remainingTrips: Int,
        val validUntil: String?,
        val triggeredThreshold: Int = remainingTrips,
    ) : MetroCardAlert

    data class ExpiringSoon(
        val daysLeft: Int,
        val validUntil: String,
        val triggeredThreshold: Int = daysLeft,
    ) : MetroCardAlert
}

object MetroExpiryCalculator {

    private val dateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    fun parseDate(validUntil: String?): LocalDate? {
        if (validUntil.isNullOrBlank()) return null
        return runCatching { LocalDate.parse(validUntil.trim(), dateFormatter) }.getOrNull()
    }

    fun daysRemaining(
        validUntil: String?,
        today: LocalDate = LocalDate.now(),
    ): Int? {
        val expiry = parseDate(validUntil) ?: return null
        return ChronoUnit.DAYS.between(today, expiry).toInt()
    }

    /**
     * Evaluates the most urgent alert for [cache] against multiple configurable thresholds.
     *
     * When multiple thresholds are enabled (e.g. `[5, 1]` trips), [MetroCardAlert.LowTrips.triggeredThreshold]
     * is the lowest threshold that is still `>= remainingTrips`:
     * - `5..2` trips -> `triggeredThreshold = 5` (one notification at the 5-trip milestone)
     * - `1..0` trips -> `triggeredThreshold = 1` (a second notification at the 1-trip milestone)
     */
    fun evaluateAlert(
        cache: MetroCardCache?,
        lowTripsThresholds: Collection<Int>,
        lowDaysThresholds: Collection<Int>,
        today: LocalDate = LocalDate.now(),
    ): MetroCardAlert {
        if (cache == null || !cache.cardFound) return MetroCardAlert.None

        val validUntil = cache.validUntil
        val daysLeft = daysRemaining(validUntil, today)

        if (daysLeft != null && daysLeft < 0 && validUntil != null) {
            return MetroCardAlert.Expired(validUntil)
        }

        val trips = cache.remainingTrips
        if (trips != null) {
            val triggeredTripThreshold = lowTripsThresholds
                .asSequence()
                .filter { it > 0 && trips <= it }
                .minOrNull()
            if (triggeredTripThreshold != null) {
                return MetroCardAlert.LowTrips(
                    remainingTrips = trips,
                    validUntil = validUntil,
                    triggeredThreshold = triggeredTripThreshold,
                )
            }
        }

        if (daysLeft != null && validUntil != null) {
            val triggeredDayThreshold = lowDaysThresholds
                .asSequence()
                .filter { it > 0 && daysLeft <= it }
                .minOrNull()
            if (triggeredDayThreshold != null) {
                return MetroCardAlert.ExpiringSoon(
                    daysLeft = daysLeft,
                    validUntil = validUntil,
                    triggeredThreshold = triggeredDayThreshold,
                )
            }
        }

        return MetroCardAlert.None
    }

    /** Convenience overload for single-threshold callers. */
    fun evaluateAlert(
        cache: MetroCardCache?,
        lowTripsThreshold: Int,
        lowDaysThreshold: Int,
        today: LocalDate = LocalDate.now(),
    ): MetroCardAlert = evaluateAlert(
        cache = cache,
        lowTripsThresholds = if (lowTripsThreshold > 0) listOf(lowTripsThreshold) else emptyList(),
        lowDaysThresholds = if (lowDaysThreshold > 0) listOf(lowDaysThreshold) else emptyList(),
        today = today,
    )

    /**
     * Produces a stable notification deduplication token keyed by the crossed milestone threshold
     * (not the raw remaining count), so each selected threshold notifies once without spamming
     * intermediate counts.
     */
    fun notificationToken(alert: MetroCardAlert): String? = when (alert) {
        MetroCardAlert.None -> null
        is MetroCardAlert.LowTrips -> "trips_t${alert.triggeredThreshold}_${alert.validUntil.orEmpty()}"
        is MetroCardAlert.ExpiringSoon -> "days_t${alert.triggeredThreshold}_${alert.validUntil}"
        is MetroCardAlert.Expired -> "expired_${alert.validUntil}"
    }
}

fun formatTripsCountRu(trips: Int): String {
    val mod100 = kotlin.math.abs(trips) % 100
    val mod10 = kotlin.math.abs(trips) % 10
    val word = when {
        mod100 in 11..14 -> "поездок"
        mod10 == 1 -> "поездка"
        mod10 in 2..4 -> "поездки"
        else -> "поездок"
    }
    return "$trips $word"
}
