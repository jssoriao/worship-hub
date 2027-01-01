package dev.jssoriao.worshiphub.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class BeatTrimmedToTest {
    private val result = BeatFileResult(100.0, 3, BeatGrid.Grid(listOf(500L, 1100, 1700, 2300, 2900), listOf(0, 3)))

    @Test
    fun leavesOutTheBeatsAfterTheEndAndTheirDownbeats() {
        val cut = result.trimmedTo(1.8)
        assertEquals(listOf(500L, 1100, 1700), cut.grid.beats)
        assertEquals(listOf(0), cut.grid.downbeats)
        assertEquals(2, cut.trimmed)
        // a beat exactly at the end stays
        assertEquals(4, result.trimmedTo(2.3).grid.beats.size)
    }

    @Test
    fun aLengthThatChangesNothingGivesTheSameResult() {
        assertSame(result, result.trimmedTo(10.0))
        assertSame(result, result.trimmedTo(0.0))
        assertSame(result, result.trimmedTo(Double.NaN))
    }

    @Test
    fun fewerThanTwoBeatsLeftIsRefused() {
        try {
            result.trimmedTo(0.9)
            fail()
        } catch (e: BeatFileException) {
            assertEquals(BeatFileError.NoBeats, e.error)
        }
    }
}
