package org.froonn.all_in_one.feature.metro.model

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetroExpiryCalculatorTest {

    private val today = LocalDate.of(2026, 12, 7)

    @Test
    fun detectsExpiredPassWithHighestPriority() {
        val cache = MetroCardCache(
            rawSummary = "Expired",
            remainingTrips = 2,
            validUntil = "06.12.2026",
            updatedAtMillis = 1L,
        )

        val alert = MetroExpiryCalculator.evaluateAlert(
            cache = cache,
            lowTripsThreshold = 3,
            lowDaysThreshold = 3,
            today = today,
        )

        assertEquals(MetroCardAlert.Expired("06.12.2026"), alert)
    }

    @Test
    fun detectsExpiringSoonForUnlimitedPassAndTripsPass() {
        val unlimited = MetroCardCache(
            rawSummary = "Unlimited",
            remainingTrips = null,
            validUntil = "09.12.2026",
            updatedAtMillis = 1L,
        )
        assertEquals(
            MetroCardAlert.ExpiringSoon(daysLeft = 2, validUntil = "09.12.2026", triggeredThreshold = 3),
            MetroExpiryCalculator.evaluateAlert(unlimited, lowTripsThreshold = 3, lowDaysThreshold = 3, today = today),
        )

        val expiresToday = unlimited.copy(validUntil = "07.12.2026")
        assertEquals(
            MetroCardAlert.ExpiringSoon(daysLeft = 0, validUntil = "07.12.2026", triggeredThreshold = 3),
            MetroExpiryCalculator.evaluateAlert(expiresToday, lowTripsThreshold = 3, lowDaysThreshold = 3, today = today),
        )

        val plentyTripsButExpiring = MetroCardCache(
            rawSummary = "Trips",
            remainingTrips = 15,
            validUntil = "10.12.2026",
            updatedAtMillis = 1L,
        )
        assertEquals(
            MetroCardAlert.ExpiringSoon(daysLeft = 3, validUntil = "10.12.2026", triggeredThreshold = 3),
            MetroExpiryCalculator.evaluateAlert(plentyTripsButExpiring, lowTripsThreshold = 3, lowDaysThreshold = 3, today = today),
        )
    }

    @Test
    fun respectsDisabledThresholdsAndHealthyPasses() {
        val expiring = MetroCardCache(
            rawSummary = "Unlimited",
            remainingTrips = null,
            validUntil = "08.12.2026",
            updatedAtMillis = 1L,
        )
        assertTrue(
            MetroExpiryCalculator.evaluateAlert(expiring, lowTripsThreshold = 3, lowDaysThreshold = 0, today = today)
                is MetroCardAlert.None,
        )

        val healthy = MetroCardCache(
            rawSummary = "Healthy",
            remainingTrips = 12,
            validUntil = "25.12.2026",
            updatedAtMillis = 1L,
        )
        assertTrue(
            MetroExpiryCalculator.evaluateAlert(healthy, lowTripsThreshold = 3, lowDaysThreshold = 3, today = today)
                is MetroCardAlert.None,
        )
    }

    @Test
    fun notifiesAtEachTripMilestoneWithoutSpammingIntermediateCounts() {
        val thresholds = listOf(5, 1)
        fun eval(trips: Int): Pair<MetroCardAlert, String?> {
            val cache = MetroCardCache(
                rawSummary = "$trips",
                remainingTrips = trips,
                validUntil = "31.12.2026",
                updatedAtMillis = 1L,
            )
            val alert = MetroExpiryCalculator.evaluateAlert(
                cache = cache,
                lowTripsThresholds = thresholds,
                lowDaysThresholds = emptyList(),
                today = today,
            )
            return alert to MetroExpiryCalculator.notificationToken(alert)
        }

        // Above highest threshold -> None
        val (alert6, token6) = eval(6)
        assertEquals(MetroCardAlert.None, alert6)
        assertNull(token6)

        // First milestone crossed (5 trips) -> notifies once
        val (alert5, token5) = eval(5)
        assertEquals(MetroCardAlert.LowTrips(5, "31.12.2026", triggeredThreshold = 5), alert5)
        assertEquals("trips_t5_31.12.2026", token5)

        // Intermediate counts (4, 3, 2) share the same milestone token -> no duplicate spam
        assertEquals(token5, eval(4).second)
        assertEquals(token5, eval(2).second)

        // Second milestone crossed (1 trip) -> new token triggers second notification
        val (alert1, token1) = eval(1)
        assertEquals(MetroCardAlert.LowTrips(1, "31.12.2026", triggeredThreshold = 1), alert1)
        assertEquals("trips_t1_31.12.2026", token1)
        assertNotEquals(token5, token1)
    }

    @Test
    fun notifiesAtEachExpiryDayMilestone() {
        val dayThresholds = listOf(7, 3, 1)
        fun tokenFor(validUntil: String): String? {
            val cache = MetroCardCache(
                rawSummary = "Unlimited",
                remainingTrips = null,
                validUntil = validUntil,
                updatedAtMillis = 1L,
            )
            val alert = MetroExpiryCalculator.evaluateAlert(
                cache = cache,
                lowTripsThresholds = emptyList(),
                lowDaysThresholds = dayThresholds,
                today = today,
            )
            return MetroExpiryCalculator.notificationToken(alert)
        }

        assertNull(tokenFor("16.12.2026")) // 9 days left
        assertEquals("days_t7_12.12.2026", tokenFor("12.12.2026")) // 5 days left -> milestone 7
        assertEquals("days_t3_10.12.2026", tokenFor("10.12.2026")) // 3 days left -> milestone 3
        assertEquals("days_t1_08.12.2026", tokenFor("08.12.2026")) // 1 day left -> milestone 1
        assertEquals("days_t1_07.12.2026", tokenFor("07.12.2026")) // today -> milestone 1
    }

    @Test
    fun migratesLegacySingleThresholdSettingsSeamlessly() {
        val fresh = MetroStorageState()
        assertEquals(listOf(5, 1), fresh.effectiveTripThresholds)
        assertEquals(listOf(3, 1), fresh.effectiveDayThresholds)

        val legacyEnabled = MetroStorageState(lowTripsThreshold = 3, lowDaysThreshold = 5)
        assertEquals(listOf(3), legacyEnabled.effectiveTripThresholds)
        assertEquals(listOf(5), legacyEnabled.effectiveDayThresholds)

        val legacyDisabled = MetroStorageState(lowTripsThreshold = 0, lowDaysThreshold = 0)
        assertEquals(emptyList<Int>(), legacyDisabled.effectiveTripThresholds)
        assertEquals(emptyList<Int>(), legacyDisabled.effectiveDayThresholds)

        val multi = MetroStorageState(lowTripsThresholds = listOf(1, 5, 5, -1), lowDaysThresholds = emptyList())
        assertEquals(listOf(5, 1), multi.effectiveTripThresholds)
        assertEquals(emptyList<Int>(), multi.effectiveDayThresholds)
    }
}
