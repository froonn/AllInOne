package org.froonn.all_in_one.feature.metro.data

import org.froonn.all_in_one.feature.metro.model.formatTripsCountRu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetroHtmlParserTest {

    @Test
    fun parsesRussianTripsPassAndStripsStatusLineAndScripts() {
        val html = """
            <script>console.log("ignore me");</script>
            <div class="wrapper">
                <p>Инструкция формы</p>
                <div class="container-items">
                    <p class="message-state">По состоянию на 06.12.2026 08:40 сведения по карте:</p>
                    <p>Билет на 30 поездок&nbsp;(Метро)</p>
                    <p>Осталось <b>14</b> поездок , действует до 24.01.2027 .</p>
                </div>
            </div>
        """.trimIndent()

        val parsed = MetroHtmlParser.parse(html)

        assertTrue(parsed.cardFound)
        assertEquals(14, parsed.remainingTrips)
        assertEquals("24.01.2027", parsed.validUntil)
        assertEquals(2, parsed.detailLines.size)
        assertFalse(parsed.rawSummary.contains("По состоянию на"))
        assertFalse(parsed.rawSummary.contains("Инструкция формы"))
        assertEquals(
            "Билет на 30 поездок (Метро) Осталось 14 поездок, действует до 24.01.2027.",
            parsed.rawSummary,
        )
    }

    @Test
    fun parsesUnlimitedDatePassWithoutTripCount() {
        val html = """
            <div class="container-items">
                <p class="message-state">По состоянию на 06.12.2026:</p>
                <p>Проездной билет на 30 суток (метро) действителен по 31.12.2026</p>
            </div>
        """.trimIndent()

        val parsed = MetroHtmlParser.parse(html)

        assertTrue(parsed.cardFound)
        assertNull(parsed.remainingTrips)
        assertEquals("31.12.2026", parsed.validUntil)
    }

    @Test
    fun parsesBelarusianResponse() {
        val html = """
            <div class="container-items">
                <p class="message-state">Па стане на 06.12.2026 звесткі па карце:</p>
                <p>Засталося 2 паездкі да 15.01.2027</p>
            </div>
        """.trimIndent()

        val parsed = MetroHtmlParser.parse(html)

        assertTrue(parsed.cardFound)
        assertEquals(2, parsed.remainingTrips)
        assertEquals("15.01.2027", parsed.validUntil)
    }

    @Test
    fun detectsNotFoundAndEmptyHtml() {
        val notFound = MetroHtmlParser.parse("<p>Сведения по карте не найдены.</p>")
        assertFalse(notFound.cardFound)
        assertNull(notFound.remainingTrips)

        val empty = MetroHtmlParser.parse("   ")
        assertFalse(empty.cardFound)
        assertEquals("", empty.rawSummary)
    }

    @Test
    fun pluralizesRussianTripsCorrectly() {
        assertEquals("0 поездок", formatTripsCountRu(0))
        assertEquals("1 поездка", formatTripsCountRu(1))
        assertEquals("2 поездки", formatTripsCountRu(2))
        assertEquals("4 поездки", formatTripsCountRu(4))
        assertEquals("5 поездок", formatTripsCountRu(5))
        assertEquals("11 поездок", formatTripsCountRu(11))
        assertEquals("14 поездок", formatTripsCountRu(14))
        assertEquals("21 поездка", formatTripsCountRu(21))
        assertEquals("23 поездки", formatTripsCountRu(23))
    }
}
