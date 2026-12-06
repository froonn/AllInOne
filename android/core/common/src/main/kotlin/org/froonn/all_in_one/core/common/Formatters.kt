package org.froonn.all_in_one.core.common

/**
 * Formats a 16-digit metro card number or hex fingerprint into readable 4-character groups.
 */
fun formatGroupedDigits(raw: String, groupSize: Int = 4): String {
    val cleaned = raw.filter { it.isDigit() }
    return cleaned.chunked(groupSize).joinToString(" ")
}

fun formatFingerprint(hexSha256: String, groupSize: Int = 4): String {
    val cleaned = hexSha256.filter { it.isLetterOrDigit() }.uppercase()
    return cleaned.chunked(groupSize).joinToString(" ")
}
