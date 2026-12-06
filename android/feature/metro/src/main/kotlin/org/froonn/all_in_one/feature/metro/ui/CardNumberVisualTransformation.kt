package org.froonn.all_in_one.feature.metro.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/**
 * Formats up to 16 digits into 4-digit groups separated by spaces ("1234 5678 1234 5678")
 * while keeping cursor movement, backspace, and paste offsets exact.
 */
class CardNumberVisualTransformation : VisualTransformation {

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text.take(MAX_CARD_DIGITS)
        val formatted = raw.chunked(GROUP_SIZE).joinToString(" ")

        val offsetMapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int {
                val clamped = offset.coerceIn(0, raw.length)
                val spacesBefore = when {
                    clamped <= 4 -> 0
                    clamped <= 8 -> 1
                    clamped <= 12 -> 2
                    else -> 3
                }
                return (clamped + spacesBefore).coerceIn(0, formatted.length)
            }

            override fun transformedToOriginal(offset: Int): Int {
                val clamped = offset.coerceIn(0, formatted.length)
                val spacesBefore = when {
                    clamped <= 4 -> 0
                    clamped <= 9 -> 1
                    clamped <= 14 -> 2
                    else -> 3
                }
                return (clamped - spacesBefore).coerceIn(0, raw.length)
            }
        }

        return TransformedText(AnnotatedString(formatted), offsetMapping)
    }

    companion object {
        const val MAX_CARD_DIGITS = 16
        const val GROUP_SIZE = 4
    }
}
