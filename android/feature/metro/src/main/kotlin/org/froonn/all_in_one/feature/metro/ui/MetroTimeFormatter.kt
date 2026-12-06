package org.froonn.all_in_one.feature.metro.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object MetroTimeFormatter {

    private val timeOnly = DateTimeFormatter.ofPattern("HH:mm")
    private val dayMonthTime = DateTimeFormatter.ofPattern("dd.MM 'в' HH:mm")

    fun formatShort(epochMillis: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(epochMillis).atZone(zoneId).format(timeOnly)

    fun formatRelative(
        epochMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val target = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
        val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val targetDate: LocalDate = target.toLocalDate()

        return when (targetDate) {
            today -> "сегодня в ${target.format(timeOnly)}"
            today.minusDays(1) -> "вчера в ${target.format(timeOnly)}"
            else -> target.format(dayMonthTime)
        }
    }
}
