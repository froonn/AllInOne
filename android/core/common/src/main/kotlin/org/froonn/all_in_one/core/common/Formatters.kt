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

fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    if (safe < 1024L) return "$safe B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = safe.toDouble()
    var idx = -1
    while (value >= 1024.0 && idx < units.lastIndex) {
        value /= 1024.0
        idx++
    }
    return String.format(java.util.Locale.US, "%.1f %s", value, units[idx])
}
