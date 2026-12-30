package dev.jssoriao.worshiphub.kit

import dev.jssoriao.worshiphub.music.BeatGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BeatDraftTest {
    private val saved = DeviceLibrary.Beats(120.0, 4, BeatGrid.steady(120.0, 4, 0, 10_000))
    private fun ok(d: BeatDraft) = (d.build() as BeatDraft.Built.Ok).beats

    @Test
    fun aFreshDraftOfASongWithoutBeatsHasNothingToSave() {
        val d = BeatDraft.start(null, 10_000)
        assertFalse(d.dirty)
        assertNull(d.preview)
        assertEquals(BeatDraft.Built.No(null), d.build())
    }

    @Test
    fun typedTempoBuildsASteadyGridFromTheFirstBeat() {
        val d = BeatDraft.start(null, 10_000).typeBpm("120").withFirst(250)
        assertTrue(d.dirty)
        val b = ok(d)
        assertEquals(250L, b.grid.beats.first())
        assertEquals(500L, b.grid.beats[1] - b.grid.beats[0])
        assertEquals(listOf(0, 4, 8, 12, 16), b.grid.downbeats.take(5))
    }

    @Test
    fun anUnchangedDraftOfSavedBeatsIsNotDirtyAndEditingMakesItDirty() {
        val d = BeatDraft.start(saved, 10_000)
        assertFalse(d.dirty)
        assertTrue(d.withMeter(3).dirty)
        assertTrue(d.typeBpm("90").dirty)
        assertTrue(d.withFirst(100).dirty)
        assertFalse(d.withMeter(3).withMeter(4).dirty)
    }

    @Test
    fun tempoOutOfBoundsOrNotANumberCannotBeBuilt() {
        val d = BeatDraft.start(null, 10_000)
        assertTrue(d.typeBpm("29").build() is BeatDraft.Built.No)
        assertTrue(d.typeBpm("301").build() is BeatDraft.Built.No)
        assertTrue(d.typeBpm("1.2.3").build() is BeatDraft.Built.No)
        assertEquals("120", d.typeBpm("12a0").bpmText)
        assertTrue(d.typeBpm("120").withFirst(10_000).build() is BeatDraft.Built.No)
    }

    @Test
    fun tapTempoFillsTheTempoFromTheFourthTapAndAGapStartsOver() {
        var d = BeatDraft.start(null, 10_000)
        for (t in listOf(0L, 500, 1000)) d = d.tapTempo(t)
        assertEquals("", d.bpmText)
        d = d.tapTempo(1500)
        assertEquals("120", d.bpmText)
        // a pause over 2.5 s starts a new run: three more taps change nothing
        for (t in listOf(10_000L, 10_650, 11_300)) d = d.tapTempo(t)
        assertEquals("120", d.bpmText)
        d = d.tapTempo(11_950)
        assertEquals("92.3", d.bpmText)
    }

    @Test
    fun tapAlongNeedsEightTapsAndKeepsEveryOne() {
        var d = BeatDraft.start(saved, 10_000).startTapAlong()
        for (i in 0 until 7) d = d.tapAlong(1000L + i * 500)
        assertEquals(7, d.taps.size)
        assertEquals(BeatDraft.Built.No("Tap at least 8 times."), d.build())
        assertNull(d.preview)
        assertTrue(d.dirty)
        d = d.tapAlong(4500)
        val b = ok(d)
        assertEquals(1000L, b.grid.beats.first())
        assertEquals(120.0, b.bpm, 0.0)
        assertEquals(listOf(0, 4, 8, 12, 16), b.grid.downbeats.take(5).also { assertTrue(it.size == 5) })
        assertTrue(b.grid.beats.last() < 10_000)
    }

    @Test
    fun tapsOnlyCountWhileTapAlongIsOnAndChangingTheTempoDropsThem() {
        var d = BeatDraft.start(null, 10_000).tapAlong(100)
        assertTrue(d.taps.isEmpty())
        d = d.startTapAlong().tapAlong(100).tapAlong(600)
        assertEquals(2, d.taps.size)
        assertTrue(d.typeBpm("100").taps.isEmpty())
        assertTrue(d.withMeter(3).taps.isEmpty())
        assertTrue(d.withFirst(5).taps.isEmpty())
        assertTrue(d.clearTaps().taps.isEmpty())
    }

    @Test
    fun tapsAtAnImpossibleTempoCannotBeBuilt() {
        var d = BeatDraft.start(null, 60_000).startTapAlong()
        for (i in 0 until 8) d = d.tapAlong(i * 3000L)
        assertTrue(d.build() is BeatDraft.Built.No)
    }

    @Test
    fun cancelGivesBackTheSavedBeatsWhateverTheDraftHolds() {
        val d = BeatDraft.start(saved, 10_000).typeBpm("90").withMeter(3)
        assertSame(saved, d.cancel())
        assertNull(BeatDraft.start(null, 10_000).typeBpm("90").cancel())
        // the draft never changes what was saved
        assertEquals(BeatGrid.steady(120.0, 4, 0, 10_000), saved.grid)
    }

    @Test
    fun cancelPausesOnlyWhatTheSheetStarted() {
        assertTrue(BeatDraft.pauseOnCancel(wasPlaying = false, playingNow = true))
        assertFalse(BeatDraft.pauseOnCancel(wasPlaying = true, playingNow = true))
        assertFalse(BeatDraft.pauseOnCancel(wasPlaying = false, playingNow = false))
    }
}
