package dev.jssoriao.worshiphub.music
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
class BeatGridTest {
    private fun refused(run: () -> Unit) =
        try {
            run()
            fail("expected a refusal")
        } catch (_: IllegalArgumentException) {
        }
    @Test
    fun metersAreLabelledInQuartersAndEighths() {
        assertEquals("4/4", BeatGrid.meterLabel(4))
        assertEquals("3/4", BeatGrid.meterLabel(3))
        assertEquals("6/8", BeatGrid.meterLabel(6))
        assertEquals("12/8", BeatGrid.meterLabel(12))
    }
    @Test
    fun aGridIsCheckedForOrderBarsAndSize() {
        BeatGrid.Grid(listOf(0L, 500, 1000), listOf(0)).check()
        refused { BeatGrid.Grid(emptyList(), emptyList()).check() }
        refused { BeatGrid.Grid(listOf(-1L, 5), listOf(0)).check() }
        refused { BeatGrid.Grid(listOf(5L, 5), listOf(0)).check() }
        refused { BeatGrid.Grid(listOf(0L, 5), listOf(2)).check() }
        refused { BeatGrid.Grid(listOf(0L, 5), listOf(1, 0)).check() }
        refused { BeatGrid.Grid((0..BeatGrid.MAX_BEATS).map { it.toLong() }, listOf(0)).check() }
    }
    @Test
    fun boundsCoverWhatEarlierVersionsSavedAndWhatABeatFileMayHold() {
        // the removed hand-made tools saved 30-300 bpm and 2-12 beats a bar: all still readable
        for (meter in 1..16) BeatGrid.checkBounds(120.0, meter)
        BeatGrid.checkBounds(30.0, 2)
        BeatGrid.checkBounds(300.0, 12)
        refused { BeatGrid.checkBounds(29.9, 4) }
        refused { BeatGrid.checkBounds(300.1, 4) }
        refused { BeatGrid.checkBounds(120.0, 0) }
        refused { BeatGrid.checkBounds(120.0, 17) }
        assertTrue(BeatGrid.MIN_METER <= 2 && BeatGrid.MAX_METER >= 12)
    }
}
