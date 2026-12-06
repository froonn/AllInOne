package org.froonn.all_in_one.core.common

import org.junit.Assert.assertEquals
import org.junit.Test

class FormattersTest {
    @Test
    fun formats16DigitCardIntoGroupsOfFour() {
        assertEquals("1234 5678 1234 5678", formatGroupedDigits("1234567812345678"))
        assertEquals("1234 5678 1234 5678", formatGroupedDigits("1234-5678 1234 5678"))
    }

    @Test
    fun formatsSha256FingerprintInUppercaseGroups() {
        assertEquals("A3F9 10C4 BE01", formatFingerprint("a3:f9:10:c4:be:01"))
    }
}
