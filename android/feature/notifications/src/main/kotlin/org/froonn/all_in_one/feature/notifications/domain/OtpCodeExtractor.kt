package org.froonn.all_in_one.feature.notifications.domain

import org.froonn.all_in_one.feature.notifications.model.OtpMatch

/**
 * Extracts 4-8 digit one-time 2FA/OTP verification codes from incoming SMS and bank/service
 * notifications in Russian, Belarusian, and English while filtering out dates, times,
 * currency amounts, masked card tails, and phone numbers.
 */
object OtpCodeExtractor {

    private const val OWN_PACKAGE = "org.froonn.all_in_one"

    // Use explicit Unicode classes (\p{L}\p{N}) instead of (?U): Android's ICU regex engine
    // rejects inline (?U) with PatternSyntaxException, while JVM's \b/\w are ASCII-only without it.
    private val contextKeywordsRegex = Regex(
        """(?iu)(?<![\p{L}\p{N}_])(код[\p{L}\p{N}_]*|code|otp|парол[\p{L}\p{N}_]*|пацвярдж[\p{L}\p{N}_]*|подтвержд[\p{L}\p{N}_]*|verif[\p{L}\p{N}_]*|passcode|pin|пин|2fa|auth[\p{L}\p{N}_]*|security|одноразов[\p{L}\p{N}_]*|аднаразов[\p{L}\p{N}_]*|вход[\p{L}\p{N}_]*|уваход[\p{L}\p{N}_]*|token|секретн[\p{L}\p{N}_]*|login|sign[\s-]?in|списан[\p{L}\p{N}_]*|оплат[\p{L}\p{N}_]*|аплат[\p{L}\p{N}_]*|confirmation|confirm)(?![\p{L}\p{N}_])""",
    )

    // Strip non-OTP numeric patterns before scanning for the verification code
    private val noisePatterns = listOf(
        // Dates: 11.12.2026, 2026-12-11, 11/12/26
        Regex("""\b\d{1,4}[./-]\d{1,2}[./-]\d{2,4}\b"""),
        // Times: 14:35, 14:35:00
        Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b"""),
        // Phone numbers: +375 29 123-45-67, +48 123 456 789
        Regex("""\+\d[\d\s()-]{6,18}\d"""),
        // Currency amounts: 120.50 BYN, 50 USD, 100 EUR, 250 PLN, $100, €50
        Regex("""(?iu)(?<![\p{L}\p{N}_])\d+(?:[.,]\d{1,2})?\s*(?:byn|usd|eur|pln|руб\.?|р\.|br|\$|€|zł)(?![\p{L}\p{N}_])"""),
        Regex("""(?iu)(?:\$|€)\s*\d+(?:[.,]\d{1,2})?"""),
        // Masked card tails: *1234, **1234, **** 1234, карта 1234
        Regex("""(?iu)(?:\*{1,4}\s*|карт[ауые]\s*\*?\s*|card\s*\*?\s*)\d{4}(?![\p{L}\p{N}_])"""),
    )

    // Matches 4-8 digits, optionally split in half with a dash or single space (e.g. 482-910 or 482 910)
    private val codeCandidateRegex = Regex("""(?<!\d)(\d{3}[\s-]\d{3}|\d{4,8})(?!\d)""")

    fun extract(
        packageName: String,
        title: String?,
        text: String?,
    ): OtpMatch? {
        if (packageName == OWN_PACKAGE) return null

        val cleanTitle = title.orEmpty().trim()
        val cleanText = text.orEmpty().trim()
        val combined = listOf(cleanTitle, cleanText).filter { it.isNotEmpty() }.joinToString(" ")
        if (combined.isEmpty()) return null

        if (!contextKeywordsRegex.containsMatchIn(combined)) {
            return null
        }

        // Prefer searching the body text first, then fall back to combined text
        val searchTargets = listOfNotNull(
            cleanText.takeIf { it.isNotEmpty() },
            combined,
        )

        for (rawTarget in searchTargets) {
            val cleaned = stripNoise(rawTarget)
            val match = findBestCandidate(cleaned)
            if (match != null) {
                return OtpMatch(
                    code = match,
                    sender = cleanTitle.ifBlank { packageName },
                    packageName = packageName,
                    snippet = cleanText.ifBlank { cleanTitle }.take(140),
                )
            }
        }

        return null
    }

    private fun stripNoise(input: String): String {
        var result = input
        for (pattern in noisePatterns) {
            result = pattern.replace(result, " ")
        }
        return result
    }

    private fun findBestCandidate(cleaned: String): String? {
        val candidates = codeCandidateRegex.findAll(cleaned)
            .map { it.groupValues[1].filter(Char::isDigit) }
            .filter { it.length in 4..8 }
            .toList()

        if (candidates.isEmpty()) return null
        // Prefer 6-digit OTPs if multiple numbers exist, otherwise take the first valid 4-8 digit code
        return candidates.firstOrNull { it.length == 6 } ?: candidates.first()
    }
}

class OtpDeduplicator(
    private val windowMillis: Long = 30_000L,
) {
    private val lock = Any()
    private var lastKey: String? = null
    private var lastAtMillis: Long = 0L

    fun shouldEmit(code: String, sender: String, nowMillis: Long): Boolean = synchronized(lock) {
        val key = "$sender|$code"
        if (key == lastKey && (nowMillis - lastAtMillis) in 0..windowMillis) {
            return false
        }
        lastKey = key
        lastAtMillis = nowMillis
        true
    }
}
