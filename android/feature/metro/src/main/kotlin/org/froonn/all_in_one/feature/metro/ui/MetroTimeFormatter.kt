package org.froonn.all_in_one.feature.metro.ui

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.froonn.all_in_one.feature.metro.R

object MetroTimeFormatter {

    private val timeOnly = DateTimeFormatter.ofPattern("HH:mm")
    private val dayMonth = DateTimeFormatter.ofPattern("dd.MM")

    fun formatShort(epochMillis: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(epochMillis).atZone(zoneId).format(timeOnly)

    fun formatRelative(
        context: Context,
        epochMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val target = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
        val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val targetDate: LocalDate = target.toLocalDate()
        val time = target.format(timeOnly)

        return when (targetDate) {
            today -> context.getString(R.string.metro_time_today, time)
            today.minusDays(1) -> context.getString(R.string.metro_time_yesterday, time)
            else -> context.getString(R.string.metro_time_date, target.format(dayMonth), time)
        }
    }
}
