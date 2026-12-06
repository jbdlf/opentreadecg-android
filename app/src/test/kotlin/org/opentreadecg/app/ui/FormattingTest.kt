package org.opentreadecg.app.ui

import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.opentreadecg.app.ui.Formatting.NO_VALUE
import org.opentreadecg.app.ui.screens.parseZones
import org.opentreadecg.core.workout.HrZoneConfig

class FormattingTest {
    private val originalLocale = Locale.getDefault()

    /** A comma locale, so a missing `Locale.US` fails the tests. */
    @Before
    fun useCommaLocale() = Locale.setDefault(Locale.forLanguageTag("pt-BR"))

    @After
    fun restoreLocale() = Locale.setDefault(originalLocale)

    @Test
    fun `duration adds hours only when needed`() {
        assertEquals("00:00", Formatting.duration(0))
        assertEquals("00:00", Formatting.duration(-5_000))
        assertEquals("00:59", Formatting.duration(59_999))
        assertEquals("59:59", Formatting.duration(3_599_999))
        assertEquals("1:00:00", Formatting.duration(3_600_000))
        assertEquals("13:05:09", Formatting.duration(((13 * 60 + 5) * 60 + 9) * 1000L))
    }

    @Test
    fun `pace rounds to whole seconds without ever showing 60`() {
        assertEquals("5:00", Formatting.pace(300.0))
        assertEquals("5:00", Formatting.pace(299.7))
        assertEquals("4:05", Formatting.pace(245.2))
        assertEquals("99:59", Formatting.pace(5999.0))
    }

    @Test
    fun `a stopped or missing belt has no pace`() {
        assertEquals(NO_VALUE, Formatting.pace(null))
        assertEquals(NO_VALUE, Formatting.pace(0.0))
        assertEquals(NO_VALUE, Formatting.pace(-1.0))
        assertEquals(NO_VALUE, Formatting.pace(Double.POSITIVE_INFINITY))
        assertEquals(NO_VALUE, Formatting.pace(Double.NaN))
        assertEquals(NO_VALUE, Formatting.pace(6000.0))
    }

    @Test
    fun `average pace needs time and distance`() {
        assertEquals(300.0, Formatting.averagePaceSecPerKm(1_500_000, 5_000.0)!!, 1e-9)
        assertNull(Formatting.averagePaceSecPerKm(60_000, 0.0))
        assertNull(Formatting.averagePaceSecPerKm(0, 1_000.0))
    }

    @Test
    fun `speed and distance use a decimal point`() {
        assertEquals("0.0", Formatting.speed(0.0))
        assertEquals("12.5", Formatting.speed(12.5))
        assertEquals(NO_VALUE, Formatting.speed(null))
        assertEquals("0.00", Formatting.distanceKm(0.0))
        assertEquals("10.55", Formatting.distanceKm(10_549.0))
    }

    @Test
    fun `incline keeps its sign but never shows minus zero`() {
        assertEquals("2.3", Formatting.incline(2.25001))
        assertEquals("-3.0", Formatting.incline(-3.0))
        assertEquals("0.0", Formatting.incline(-0.04))
        assertEquals(NO_VALUE, Formatting.incline(null))
    }

    @Test
    fun `rr shows whole milliseconds`() {
        assertEquals("812", Formatting.rr(812.4))
        assertEquals(NO_VALUE, Formatting.rr(0.0))
        assertEquals(NO_VALUE, Formatting.rr(null))
    }

    @Test
    fun `counts are grouped`() {
        assertEquals("0", Formatting.count(0))
        assertEquals("1\u202F234\u202F567", Formatting.count(1_234_567))
    }

    @Test
    fun `incline factor accepts both separators within range`() {
        assertEquals(0.15, Formatting.parseInclineFactor("0,15")!!, 0.0)
        assertEquals(0.15, Formatting.parseInclineFactor(" 0.15 ")!!, 0.0)
        assertEquals(5.0, Formatting.parseInclineFactor("5")!!, 0.0)
        listOf("", "0", "0.009", "5.01", "-1", "abc", "NaN").forEach { assertNull(it, Formatting.parseInclineFactor(it)) }
        assertEquals("0.15", Formatting.factor(0.15))
        assertEquals("1", Formatting.factor(1.0))
    }

    @Test
    fun `zones must be ordered and within range`() {
        assertEquals(HrZoneConfig(140, 165), parseZones("140", "165"))
        assertEquals(HrZoneConfig(30, 230), parseZones("30", "230"))
        listOf("29" to "165", "165" to "165", "170" to "165", "140" to "231", "" to "165").forEach { (lt1, lt2) ->
            assertNull("$lt1/$lt2", parseZones(lt1, lt2))
        }
    }

    @Test
    fun `folder label prefers the storage path`() {
        assertEquals("Documents/ECG", folderLabel("primary:Documents/ECG", "ECG"))
        assertEquals("Storage", folderLabel("primary:", "Storage"))
        assertEquals("msf-12", folderLabel("msf-12", null))
    }
}
