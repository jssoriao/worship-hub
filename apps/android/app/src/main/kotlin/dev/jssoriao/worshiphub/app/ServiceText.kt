package dev.jssoriao.worshiphub.app

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** How a service is named and dated on screen. Dates and times are wall-clock values ("2027-01-03", "09:30"). */
object ServiceText {
    private fun date(text: String): LocalDate? = runCatching { LocalDate.parse(text) }.getOrNull()

    /** Its title, or the day: "Sunday, Jan 3". */
    fun name(title: String?, date: String, locale: Locale = Locale.getDefault()): String {
        if (!title.isNullOrEmpty()) return title
        return date(date)?.format(DateTimeFormatter.ofPattern("EEEE, MMM d", locale)) ?: date
    }

    /** "Sun, Jan 3, 2027 · 9:30 AM" */
    fun whenText(date: String, time: String?, locale: Locale = Locale.getDefault()): String {
        val day = date(date)?.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", locale)) ?: date
        val at = time?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: return day
        return "$day · ${at.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))}"
    }

    /** "1 song", "3 songs" */
    fun songs(count: Int) = if (count == 1) "1 song" else "$count songs"
}
