package dev.jssoriao.worshiphub.music
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
class PlainTextChartTest {
    @Test
    fun aChartWithNoChordsAndNoDirectivesIsPlainText() {
        assertTrue(Chart.isPlainText("Verse\nSome words here\n\n[Chorus]\nMore words"))
        assertTrue(Chart.isPlainText("[Verse 1]\n[Intro]\n[Bridge]\n[2x]"))
    }
    @Test
    fun aStrictChordInBracketsOrADirectiveIsNotPlain() {
        assertFalse(Chart.isPlainText("[G]Some [D/F#]words"))
        assertFalse(Chart.isPlainText("{title: Made Up}\nwords"))
        assertFalse(Chart.isPlainText("[Cmaj7]x"))
        assertFalse(Chart.isPlainText("[5m]x"))
    }
    @Test
    fun bracketWordsAreNotChords() {
        for (w in listOf("Chorus", "Verse 1", "Bridge", "Coda", "Amen", "Bass", "Intro")) assertFalse(w, Chords.looksLikeChord(w))
        for (c in listOf("C", "Am", "F#m7b5", "Dsus4", "G/B", "Bb", "Cadd9", "E7(#9)")) assertTrue(c, Chords.looksLikeChord(c))
    }
    @Test
    fun theCueAtAMinuteBoundaryRollsOver() {
        assertEquals("{cue: 1:00.0}", ChartText.cue(59.96))
        assertEquals("{cue: 0:59.9}", ChartText.cue(59.94))
    }
}
