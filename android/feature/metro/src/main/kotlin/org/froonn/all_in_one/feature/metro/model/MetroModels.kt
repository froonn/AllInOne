package org.froonn.all_in_one.feature.metro.model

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
    val lowTripsThreshold: Int = 3,
    val lastNotifiedTokens: Map<String, String> = emptyMap(),
)

data class ParsedMetroResponse(
    val rawSummary: String,
    val detailLines: List<String>,
    val remainingTrips: Int?,
    val validUntil: String?,
    val cardFound: Boolean,
)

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
