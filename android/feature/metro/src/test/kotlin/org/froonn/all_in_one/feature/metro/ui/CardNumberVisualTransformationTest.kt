package org.froonn.all_in_one.feature.metro.ui

import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Test

class CardNumberVisualTransformationTest {

    private val transformation = CardNumberVisualTransformation()

    @Test
    fun groupsDigitsByFourAndMaintainsValidOffsetMapping() {
        val samples = listOf(
            "" to "",
            "123" to "123",
            "1234" to "1234",
            "12345" to "1234 5",
            "12345678" to "1234 5678",
            "123456789012" to "1234 5678 9012",
            "1234567812345678" to "1234 5678 1234 5678",
        )

        for ((raw, expected) in samples) {
            val result = transformation.filter(AnnotatedString(raw))
            assertEquals(expected, result.text.text)

            for (origOffset in 0..raw.length) {
                val transformedOffset = result.offsetMapping.originalToTransformed(origOffset)
                assertEquals(
                    "Roundtrip failed for raw='$raw' orig=$origOffset transformed=$transformedOffset",
                    origOffset,
                    result.offsetMapping.transformedToOriginal(transformedOffset),
                )
            }

            for (transOffset in 0..expected.length) {
                val back = result.offsetMapping.transformedToOriginal(transOffset)
                assert(back in 0..raw.length)
            }
        }
    }
}
