package dev.jssoriao.worshiphub.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.roundToLong

class BeatGridTest {
    private fun refused(run: () -> Unit) =
        try {
            run()
            fail("expected a refusal")
        } catch (_: IllegalArgumentException) {
        }

    @Test
    fun steady120In4() {
        val g = BeatGrid.steady(120.0, 4, 0, 4200)
        assertEquals(listOf(0L, 500, 1000, 1500, 2000, 2500, 3000, 3500, 4000), g.beats)
        assertEquals(listOf(0, 4, 8), g.downbeats)
        assertEquals(120.0, g.bpm()!!, 0.0)
    }

    @Test
    fun noDriftAfterManyBeats() {
        val bpm = 93.7
        val g = BeatGrid.steady(bpm, 4, 0, 400_000)
        assertTrue(g.beats.size > 600)
        for (i in listOf(1, 100, 599, 600)) assertEquals((i * 60000.0 / bpm).roundToLong(), g.beats[i])
    }

    @Test
    fun theFirstBeatOffsetsEverything() {
        val g = BeatGrid.steady(60.0, 4, 750, 4000)
        assertEquals(listOf(750L, 1750, 2750, 3750), g.beats)
        assertEquals(listOf(0), g.downbeats)
    }

    @Test
    fun otherMeters() {
        assertEquals(listOf(0, 3, 6), BeatGrid.steady(120.0, 3, 0, 4200).downbeats)
        assertEquals(listOf(0, 6), BeatGrid.steady(120.0, 6, 0, 4200).downbeats)
    }

    @Test
    fun boundsThrow() {
        refused { BeatGrid.steady(29.9, 4, 0, 1000) }
        refused { BeatGrid.steady(300.1, 4, 0, 1000) }
        refused { BeatGrid.steady(120.0, 1, 0, 1000) }
        refused { BeatGrid.steady(120.0, 13, 0, 1000) }
        refused { BeatGrid.steady(120.0, 4, -1, 1000) }
        refused { BeatGrid.steady(120.0, 4, 1000, 1000) }
        // 300 bpm over two hours is more than 20000 beats
        refused { BeatGrid.steady(300.0, 4, 0, 2 * 3600_000L) }
        BeatGrid.steady(30.0, 2, 0, 1000)
        BeatGrid.steady(300.0, 12, 0, 1000)
    }

    @Test
    fun tapTempoSteady() {
        assertEquals(120.0, TapTempo.bpm(listOf(0, 500, 1000, 1500))!!, 0.0)
        assertEquals(92.3, TapTempo.bpm(listOf(0, 650, 1300, 1950, 2600))!!, 0.0)
    }

    @Test
    fun tapTempoUsesTheMedianSoOneSlipDoesNotMatter() {
        assertEquals(120.0, TapTempo.bpm(listOf(0, 500, 1000, 1700, 2200, 2700))!!, 0.0)
    }

    @Test
    fun tapTempoNeedsThreeTapsAndAnOutOfOrderTapStartsOver() {
        assertNull(TapTempo.bpm(listOf(0, 500)))
        assertNull(TapTempo.bpm(emptyList()))
        assertEquals(120.0, TapTempo.bpm(listOf(0, 500, 1000))!!, 0.0)
        assertNull(TapTempo.bpm(listOf(0, 500, 1000, 1000)))
    }
    @Test
    fun sharedTapTempoVectors() {
        assertEquals(120.0, TapTempo.bpm(listOf(0, 500, 1000, 1500))!!, 0.0)
        // a 2.5 s gap starts over: one tap is left, no tempo
        assertNull(TapTempo.bpm(listOf(0, 500, 1000, 3500)))
        // gaps .5 .5 .6 .6: median .55 = 109.1 bpm
        assertEquals(109.1, TapTempo.bpm(listOf(0, 500, 1000, 1600, 2200))!!, 0.0)
    }
    @Test
    fun sharedBeatGridVector() {
        val g = BeatGrid.steady(120.0, 4, 1500, 4000)
        assertEquals(listOf(1500L, 2000, 2500, 3000, 3500), g.beats)
        assertEquals(listOf(0, 4), g.downbeats)
    }
    @Test
    fun sharedTapAlongVector() {
        // 8 taps at 0.5 s, 4 beats a bar: downbeats at taps 0 and 4, then at 8; the grid goes on at 0.5 s to the duration
        val taps = (0 until 8).map { it * 500L }
        val g = BeatGrid.fromTaps(taps, 4, 6000)
        assertEquals((0 until 12).map { it * 500L }, g.beats)
        assertEquals(listOf(0, 4, 8), g.downbeats)
    }
    @Test
    fun metersAreLabelledInQuartersAndEighths() {
        assertEquals("4/4", BeatGrid.meterLabel(4))
        assertEquals("3/4", BeatGrid.meterLabel(3))
        assertEquals("6/8", BeatGrid.meterLabel(6))
        assertEquals("12/8", BeatGrid.meterLabel(12))
        assertTrue(BeatGrid.METERS.all { it in BeatGrid.MIN_METER..BeatGrid.MAX_METER })
    }
    @Test
    fun aLongGapStartsOver() {
        assertEquals(120.0, TapTempo.bpm(listOf(0, 1000, 2000, 10_000, 10_500, 11_000, 11_500))!!, 0.0)
        // after the restart there are too few taps
        assertNull(TapTempo.bpm(listOf(0, 500, 1000, 1500, 9000, 9500)))
    }
    @Test
    fun tapTempoIsClamped() {
        assertEquals(300.0, TapTempo.bpm(listOf(0, 150, 300, 450))!!, 0.0)
        assertEquals(30.0, TapTempo.bpm(listOf(0, 2000, 4000, 6000))!!, 0.0)
    }

    @Test
    fun fromTapsFollowsTheTapsAndExtendsAtTheEnd() {
        val g = BeatGrid.fromTaps(listOf(1000, 1500, 2000, 2500, 3000), 4, 5000)
        assertEquals(listOf(1000L, 1500, 2000, 2500, 3000, 3500, 4000, 4500), g.beats)
        assertEquals(listOf(0, 4), g.downbeats)
    }

    @Test
    fun fromTapsFollowsATempoChangeAndTheLastTempoContinues() {
        // 500 ms apart, then 400 ms apart: the tail uses the last intervals
        val g = BeatGrid.fromTaps(listOf(0, 500, 1000, 1400, 1800, 2200, 2600), 4, 3600)
        assertEquals(listOf(0L, 500, 1000, 1400, 1800, 2200, 2600, 3000, 3400), g.beats)
    }

    @Test
    fun fromTapsSortsAndMerges() {
        val g = BeatGrid.fromTaps(listOf(1000, 0, 0, 500), 2, 1800)
        assertEquals(listOf(0L, 500, 1000, 1500), g.beats)
        assertEquals(listOf(0, 2), g.downbeats)
    }

    @Test
    fun fromTapsNeedsTwoTapsInsideTheSong() {
        refused { BeatGrid.fromTaps(listOf(100), 4, 5000) }
        refused { BeatGrid.fromTaps(listOf(100, 120), 4, 5000) }
        refused { BeatGrid.fromTaps(listOf(100, 600), 4, 300) }
        refused { BeatGrid.fromTaps(listOf(0, 500), 1, 5000) }
    }

    @Test
    fun theJsonIsTheManifestShape() {
        val g = BeatGrid.steady(120.0, 4, 0, 2100)
        assertEquals("""{"bpm":120.0,"meter":4,"beats":[0,500,1000,1500,2000],"downbeats":[0,4]}""", BeatGrid.toMusicJson(120.0, 4, g))
        refused { BeatGrid.toMusicJson(10.0, 4, g) }
        refused { BeatGrid.toMusicJson(120.0, 4, BeatGrid.Grid(List(20001) { it.toLong() }, listOf(0))) }
    }
    @Test
    fun fromTapsRefusesTemposOutsideTheBounds() {
        // 100 ms apart is 600 bpm (the 150 ms merge leaves one tap); 3 s apart is 20 bpm
        refused { BeatGrid.fromTaps(listOf(0, 3000, 6000, 9000), 4, 20_000) }
        refused { BeatGrid.fromTaps(listOf(0, 160, 320, 480), 4, 5000) }
        BeatGrid.fromTaps(listOf(0, 200, 400, 600), 4, 2000)
        BeatGrid.fromTaps(listOf(0, 2000, 4000, 6000), 4, 20_000)
    }
    @Test
    fun fromTapsBeatsAreStrictlyIncreasingWithBarsEveryMeter() {
        val g = BeatGrid.fromTaps(listOf(100, 620, 1130, 1640, 2150, 2660, 3170, 3680, 4190), 4, 8000)
        g.check()
        assertEquals(listOf(0, 4, 8, 12), g.downbeats.take(4))
        assertTrue(g.beats.zipWithNext().all { (a, b) -> a < b })
        assertEquals(100L, g.beats.first())
    }
    @Test
    fun jitterInTheTapsDoesNotMoveTheTail() {
        // intervals 500, 520, 480, 500: the median of the last four is 500
        val g = BeatGrid.fromTaps(listOf(0, 500, 1020, 1500, 2000), 4, 3600)
        assertEquals(listOf(2500L, 3000, 3500), g.beats.takeLast(3))
    }
    @Test
    fun aGridThatIsNotInOrderIsRefused() {
        refused { BeatGrid.Grid(listOf(0L, 500, 500), listOf(0)).check() }
        refused { BeatGrid.Grid(listOf(0L, 500, 400), listOf(0)).check() }
        refused { BeatGrid.Grid(listOf(-5L, 500), listOf(0)).check() }
        refused { BeatGrid.Grid(listOf(0L, 500), listOf(2)).check() }
        refused { BeatGrid.Grid(emptyList(), emptyList()).check() }
        refused { BeatGrid.toMusicJson(120.0, 4, BeatGrid.Grid(listOf(0L, 500, 500), listOf(0))) }
    }
    @Test
    fun oneWrongTapDoesNotMoveTheMedianAndSlowTapsKeepTheirTempo() {
        assertEquals(120.0, TapTempo.bpm(listOf(0, 500, 1000, 1500, 2200, 2700, 3200))!!, 0.0)
        assertEquals(31.6, TapTempo.bpm(listOf(0, 1900, 3800))!!, 0.0)
    }

    @Test
    fun aNudgeNeverGoesBeforeZeroAndKeepsTheSpacing() {
        val set = BeatGrid.steady(120.0, 4, 100, 2000)
        val back = BeatGrid.nudge(set, -500, 2000)!!
        assertEquals(100L, back.beats.first())
        assertEquals(set.beats.size - 1, back.beats.size)
        assertTrue(back.beats.zipWithNext().all { (a, b) -> b - a == 500L })
        assertEquals(110L, BeatGrid.nudge(set, 10, 2000)!!.beats.first())
    }

    @Test
    fun aFastGridNudgedBackKeepsDistinctBeatsAndBarLines() {
        val set = BeatGrid.steady(300.0, 4, 0, 3000)
        val back = BeatGrid.nudge(set, -500, 3000)!!
        assertEquals(100L, back.beats.first())
        assertEquals(back.beats.size, back.beats.toSet().size)
        assertTrue(back.beats.all { it >= 0 })
        assertEquals(1, back.downbeats.first())
        assertTrue(back.downbeats.all { it in back.beats.indices })
        assertEquals(null, BeatGrid.nudge(set, -1_000_000, 3000))
    }
}
