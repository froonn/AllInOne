package org.froonn.all_in_one.feature.bridge.webdav

sealed interface ByteRangeResult {
    data object None : ByteRangeResult
    data class Satisfiable(val start: Long, val endInclusive: Long) : ByteRangeResult {
        val length: Long get() = endInclusive - start + 1L
    }

    data object Unsatisfiable : ByteRangeResult
}

object WebDavRangeParser {

    /**
     * Parses a single HTTP `Range: bytes=...` header per RFC 9110 §14.1.2.
     * - Absent header or multi-range -> [ByteRangeResult.None] (serve full 200 OK).
     * - Valid single byte range -> [ByteRangeResult.Satisfiable].
     * - Out-of-bounds or malformed byte range -> [ByteRangeResult.Unsatisfiable] (416).
     */
    fun parse(rangeHeader: String?, contentLength: Long): ByteRangeResult {
        if (rangeHeader.isNullOrBlank()) return ByteRangeResult.None
        val trimmed = rangeHeader.trim()
        if (!trimmed.startsWith("bytes=", ignoreCase = true)) {
            return ByteRangeResult.None
        }

        val spec = trimmed.substring(6).trim()
        if (spec.isEmpty()) return ByteRangeResult.Unsatisfiable
        // RFC 9110 permits serving full 200 OK when multi-range is not implemented.
        if (',' in spec) return ByteRangeResult.None

        if (contentLength <= 0L) return ByteRangeResult.Unsatisfiable

        val dashIndex = spec.indexOf('-')
        if (dashIndex < 0) return ByteRangeResult.Unsatisfiable

        val startPart = spec.substring(0, dashIndex).trim()
        val endPart = spec.substring(dashIndex + 1).trim()

        return when {
            // Suffix range: bytes=-500 (last 500 bytes)
            startPart.isEmpty() -> {
                val suffixLength = endPart.toLongOrNull() ?: return ByteRangeResult.Unsatisfiable
                if (suffixLength <= 0L) return ByteRangeResult.Unsatisfiable
                val start = (contentLength - suffixLength).coerceAtLeast(0L)
                ByteRangeResult.Satisfiable(start = start, endInclusive = contentLength - 1L)
            }

            // Open-ended range: bytes=500-
            endPart.isEmpty() -> {
                val start = startPart.toLongOrNull() ?: return ByteRangeResult.Unsatisfiable
                if (start < 0L || start >= contentLength) return ByteRangeResult.Unsatisfiable
                ByteRangeResult.Satisfiable(start = start, endInclusive = contentLength - 1L)
            }

            // Closed range: bytes=0-499
            else -> {
                val start = startPart.toLongOrNull() ?: return ByteRangeResult.Unsatisfiable
                val rawEnd = endPart.toLongOrNull() ?: return ByteRangeResult.Unsatisfiable
                if (start < 0L || rawEnd < start || start >= contentLength) {
                    return ByteRangeResult.Unsatisfiable
                }
                val clampedEnd = rawEnd.coerceAtMost(contentLength - 1L)
                ByteRangeResult.Satisfiable(start = start, endInclusive = clampedEnd)
            }
        }
    }
}
