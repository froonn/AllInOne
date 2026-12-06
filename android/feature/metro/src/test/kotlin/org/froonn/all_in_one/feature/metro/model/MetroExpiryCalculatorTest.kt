package org.froonn.all_in_one.feature.metro.model

import java.time.LocalDate
import org.junit.Assert.assertEquals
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
            MetroCardAlert.ExpiringSoon(daysLeft = 2, validUntil = "09.12.2026"),
            MetroExpiryCalculator.evaluateAlert(unlimited, lowTripsThreshold = 3, lowDaysThreshold = 3, today = today),
        )

        val expiresToday = unlimited.copy(validUntil = "07.12.2026")
        assertEquals(
            MetroCardAlert.ExpiringSoon(daysLeft = 0, validUntil = "07.12.2026"),
            MetroExpiryCalculator.evaluateAlert(expiresToday, lowTripsThreshold = 3, lowDaysThreshold = 3, today = today),
        )

        val plentyTripsButExpiring = MetroCardCache(
            rawSummary = "Trips",
            remainingTrips = 15,
            validUntil = "10.12.2026",
            updatedAtMillis = 1L,
        )
        assertEquals(
            MetroCardAlert.ExpiringSoon(daysLeft = 3, validUntil = "10.12.2026"),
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
}
