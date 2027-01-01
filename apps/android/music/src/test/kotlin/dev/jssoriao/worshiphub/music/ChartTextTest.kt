package dev.jssoriao.worshiphub.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartTextTest {
    @Test
    fun cueRoundsToATenthAndNeverShowsSixtySeconds() {
        assertEquals("{cue: 0:00.0}", ChartText.cue(0.0))
        assertEquals("{cue: 0:00.0}", ChartText.cue(-3.0))
        assertEquals("{cue: 1:05.3}", ChartText.cue(65.3))
        assertEquals("{cue: 60:00.0}", ChartText.cue(3599.96))
        assertEquals("{cue: 0:59.9}", ChartText.cue(59.94))
        assertEquals("{cue: 1:00.0}", ChartText.cue(59.96))
    }

    @Test
    fun keysAreTwelveMajorsThenTwelveMinors() {
        assertEquals(24, ChartText.keys.size)
        assertEquals("C", ChartText.keys.first())
        assertEquals("Cm", ChartText.keys[12])
        assertTrue("Bb" in ChartText.keys && "F#m" in ChartText.keys)
        assertEquals("{key: A}", ChartText.keyChange("A"))
    }

    @Test
    fun onlyVersesAreNumbered() {
        assertEquals("{comment: Chorus}", ChartText.heading("Chorus", "{c: Verse 1}"))
        assertEquals("{comment: Verse 1}", ChartText.heading("Verse", ""))
        assertEquals("{comment: Verse 2}", ChartText.heading("Verse", "{c: Verse 1}\n[C]x"))
        assertEquals("{comment: Verse 3}", ChartText.heading("Verse", "{sov: Verse 1}\n{end_of_verse}\n{start_of_verse: Verse 2}"))
        assertEquals("{comment: Verse 2}", ChartText.heading("Verse", "{comment : verse 1}"))
        assertEquals("{comment: Verse 1}", ChartText.heading("Verse", "{comment: Verses of old}"))
    }

    @Test
    fun insertsALineOnItsOwnLine() {
        // at the start of the text and of a line: no break before
        assertEquals(ChartText.Edit("X\nabc", 2), ChartText.insertLine("X", "abc", 0, 0))
        assertEquals(ChartText.Edit("ab\nX\ncd", 5), ChartText.insertLine("X", "ab\ncd", 3, 3))
        // in the middle of a line: a break before
        assertEquals(ChartText.Edit("a\nX\nbc", 4), ChartText.insertLine("X", "abc", 1, 1))
        // at the end
        assertEquals(ChartText.Edit("abc\nX\n", 6), ChartText.insertLine("X", "abc", 3, 3))
        // a selection is replaced, also a backwards one
        assertEquals(ChartText.Edit("a\nX\nc", 4), ChartText.insertLine("X", "abc", 2, 1))
        // out-of-range offsets are clamped
        assertEquals(ChartText.Edit("abc\nX\n", 6), ChartText.insertLine("X", "abc", 9, 9))
    }

    @Test
    fun insertsAChord() {
        assertEquals(ChartText.Edit("a[]bc", 2), ChartText.insertChord("abc", 1, 1))
        assertEquals(ChartText.Edit("a[bc]", 5), ChartText.insertChord("abc", 1, 3))
    }

    @Test
    fun theTemplateIsTheWebAndIosText() {
        // copied from the iOS ChartText.template (and the web's TEMPLATE): blank lines between the parts, one line break at the end
        val golden = "{title: }\n{artist: }\n{key: }\n\n{comment: Intro}\n[C] [G] [Am] [F]\n\n{start_of_verse: Verse 1}\n" +
            "[C]Lyrics with [G]chords in brackets\n{end_of_verse}\n\n{start_of_chorus: Chorus}\n" +
            "[F]Lyrics with [C]chords in brackets\n{end_of_chorus}\n"
        assertEquals(golden, ChartText.template)
    }

    @Test
    fun theTemplateReadsAsAChart() {
        val chart = Chart.parse(ChartText.template)
        assertEquals(listOf("Intro", "Verse 1", "Chorus"), chart.sections.map { it.label })
    }

    @Test
    fun anInsertedKeyChangeAndCueAreRead() {
        val text = "{key: G}\n[G]one\n"
        val edit = ChartText.insertLine(ChartText.keyChange("A"), text + "[D]two", text.length, text.length)
        val chart = Chart.parse(edit.text)
        val chords = chart.sections.flatMap { it.lines }.flatten().filter { it.chord.isNotEmpty() }
        assertEquals(true, chords.last().change)
        assertEquals("A", chords.last().key)
        val cue = ChartText.insertLine(ChartText.cue(65.3), "{comment: Verse 1}\n", 19, 19)
        assertEquals(65.3, Chart.parse(cue.text).sections.single().t!!, 0.0001)
    }
    @Test
    fun manyShortLinesParseQuicklyAndKeepTheirOrder() {
        val n = 100_000
        val source = "{c: Verse}\n" + (0 until n).joinToString("\n") { "[C]a$it" }
        val start = System.nanoTime()
        val chart = Chart.parse(source)
        assertEquals(n, chart.sections.single().lines.size)
        assertEquals("a${n - 1}", chart.sections.single().lines.last().last().text)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 5_000)
    }
}
