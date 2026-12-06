package org.froonn.all_in_one.feature.metro.data

import org.froonn.all_in_one.feature.metro.model.ParsedMetroResponse

/**
 * Pure Kotlin port of check_card.py HTML extraction for metropoliten.by responses.
 */
object MetroHtmlParser {

    private val scriptStyleRegex = Regex("(?is)<(script|style)\\b[^>]*>.*?</\\1>")
    private val containerItemsRegex = Regex("(?is)<div[^>]*class=\"[^\"]*container-items[^\"]*\"[^>]*>(.*)")
    private val paragraphRegex = Regex("(?is)<p\\b[^>]*>(.*?)</p>")
    private val statusLineRegex = Regex("(?iu)(по\\s+состоянию\\s+на|па\\s+стане\\s+на)")
    private val tagRegex = Regex("<[^>]+>")
    private val whitespaceRegex = Regex("\\s+")
    private val spaceBeforePunctRegex = Regex("\\s+([,.;:])")
    private val numericEntityRegex = Regex("&#(\\d+);")
    private val hexEntityRegex = Regex("(?i)&#x([0-9a-f]+);")

    private val tripsPatterns = listOf(
        Regex("(?iu)(?:осталось|засталося)\\s+(\\d+)\\s+(?:поезд|паезд)"),
        Regex("(?iu)(?:остаток|количество\\s+(?:оставшихся\\s+)?|колькасць\\s+(?:пакінутых\\s+)?)?(?:поездок|паездак)\\s*[:\\-–—]?\\s*(\\d+)"),
        Regex("(?iu)(\\d+)\\s+(?:поезд(?:ка|ки|ок)|паезд(?:ка|кі|ак))"),
    )

    private val validUntilExplicitRegex = Regex("(?iu)(?:до|по|да)\\s+(\\d{2}\\.\\d{2}\\.\\d{4})")
    private val dateFallbackRegex = Regex("\\b(\\d{2}\\.\\d{2}\\.\\d{4})\\b")
    private val notFoundRegex = Regex("(?iu)(не\\s+найден|не\\s+знойдзен|сведений\\s+нет|нет\\s+данных|няма\\s+даных|отсутств|адсутн)")

    fun parse(html: String): ParsedMetroResponse {
        val withoutScripts = scriptStyleRegex.replace(html, "")
        val scope = containerItemsRegex.find(withoutScripts)?.groupValues?.getOrNull(1) ?: withoutScripts

        val detailLines = paragraphRegex.findAll(scope)
            .mapNotNull { match ->
                val fullParagraph = match.value
                val rawParagraph = match.groupValues[1]
                if (fullParagraph.contains("message-state", ignoreCase = true) ||
                    statusLineRegex.containsMatchIn(rawParagraph)
                ) {
                    null
                } else {
                    cleanHtml(rawParagraph).takeIf { it.isNotEmpty() }
                }
            }
            .toList()

        val summary = if (detailLines.isNotEmpty()) {
            detailLines.joinToString(" ")
        } else {
            cleanHtml(withoutScripts)
        }

        val cardFound = summary.isNotBlank() && !notFoundRegex.containsMatchIn(summary)
        val remainingTrips = if (cardFound) extractTrips(summary) else null
        val validUntil = if (cardFound) extractValidUntil(summary) else null

        return ParsedMetroResponse(
            rawSummary = summary,
            detailLines = if (detailLines.isNotEmpty()) detailLines else listOfNotNull(summary.takeIf { it.isNotBlank() }),
            remainingTrips = remainingTrips,
            validUntil = validUntil,
            cardFound = cardFound,
        )
    }

    internal fun cleanHtml(fragment: String): String {
        var text = tagRegex.replace(fragment, " ")
        text = text
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&laquo;", "«")
            .replace("&raquo;", "»")
            .replace("&ndash;", "–")
            .replace("&mdash;", "—")
        text = numericEntityRegex.replace(text) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
        }
        text = hexEntityRegex.replace(text) { m ->
            m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: m.value
        }
        text = whitespaceRegex.replace(text, " ")
        text = spaceBeforePunctRegex.replace(text, "$1")
        return text.trim()
    }

    private fun extractTrips(summary: String): Int? {
        for (pattern in tripsPatterns) {
            val match = pattern.find(summary)
            val parsed = match?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun extractValidUntil(summary: String): String? {
        validUntilExplicitRegex.find(summary)?.groupValues?.getOrNull(1)?.let { return it }
        return dateFallbackRegex.findAll(summary).lastOrNull()?.groupValues?.getOrNull(1)
    }
}
