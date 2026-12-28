package dev.jssoriao.worshiphub.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class ServiceTextTest {
    private val us = Locale.US

    @Test
    fun namesAServiceByItsTitleOrItsDay() {
        assertEquals("Sunday Service", ServiceText.name("Sunday Service", "2027-01-03", us))
        assertEquals("Sunday, Jan 3", ServiceText.name(null, "2027-01-03", us))
        assertEquals("Sunday, Jan 3", ServiceText.name("", "2027-01-03", us))
        assertEquals("not a date", ServiceText.name(null, "not a date", us))
    }

    @Test
    fun datesAService() {
        assertEquals("Sun, Jan 3, 2027", ServiceText.whenText("2027-01-03", null, us))
        // Java writes a narrow no-break space before AM
        assertEquals("Sun, Jan 3, 2027 · 9:30 AM", ServiceText.whenText("2027-01-03", "09:30", us).replace('\u202f', ' '))
        assertEquals("1 song", ServiceText.songs(1))
        assertEquals("3 songs", ServiceText.songs(3))
    }

    @Test
    fun tempo() {
        assertEquals("72", formatBpm(72.0))
    }
}
