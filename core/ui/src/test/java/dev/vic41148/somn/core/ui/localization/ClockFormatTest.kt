package dev.vic41148.somn.core.ui.localization

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ClockFormatTest {
    @Test
    fun russianUses24HourClockIncludingMidnight() {
        val russian = Locale.forLanguageTag("ru-RU")
        assertEquals("00:00", formatClock(0, 0, russian))
        assertEquals("06:30", formatClock(6, 30, russian))
        assertEquals("12:00", formatClock(12, 0, russian))
        assertEquals("22:15", formatClock(22, 15, russian))
    }

    @Test
    fun englishKeeps12HourClock() {
        assertEquals("12:00 AM", formatClock(0, 0, Locale.ENGLISH))
        assertEquals("10:15 PM", formatClock(22, 15, Locale.ENGLISH))
    }
}
