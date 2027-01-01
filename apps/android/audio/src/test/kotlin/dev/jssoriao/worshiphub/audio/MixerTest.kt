package dev.jssoriao.worshiphub.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** A stem whose every sample says which frame it is (frame / 1e6), so the test sees exactly where each stem reads from. */
private class Ramp(override val frames: Long, val scale: Float = 1f) : StemSource {
    var next = 0L
    var seeks = 0
    override fun seek(frame: Long) {
        next = frame
        seeks++
    }

    override fun read(out: FloatArray, frames: Int): Int {
        val got = minOf(frames.toLong(), this.frames - next).toInt().coerceAtLeast(0)
        for (f in 0 until got) {
            val v = (next + f) / 1e6f * scale
            out[2 * f] = v
            out[2 * f + 1] = v
        }
        next += got
        return got
    }

    override fun close() {}
}

class MixerTest {
    private fun mixer(vararg stems: StemSource?) = Mixer(1_000).apply {
        load(stems.toList(), emptyList())
        setGains(List(stems.size) { 1f })
    }

    private fun render(m: Mixer, frames: Int): FloatArray = FloatArray(frames * 2).also { m.render(it, frames) }

    @Test
    fun stemsStayOnTheSameSample() {
        val m = mixer(Ramp(10_000), Ramp(10_000, scale = 2f))
        render(m, 64) // the volumes ramp up in the first block
        repeat(20) {
            val start = m.position
            val out = render(m, 128)
            for (f in 0 until 128) assertEquals("frame ${start + f}", 3 * (start + f) / 1e6f, out[2 * f], 1e-7f)
        }
    }

    @Test
    fun aLatePartJoinsAtTheSongsPosition() {
        val part = Ramp(10_000)
        val m = mixer(Ramp(10_000), null)
        render(m, 500)
        m.setSource(1, part)
        render(m, 100) // ramps in
        val start = m.position
        val out = render(m, 100)
        assertEquals(2 * start / 1e6f, out[0], 1e-7f)
        assertEquals(1, part.seeks)
    }

    @Test
    fun muteAndSoloOnlyChangeTheVolume() {
        // a vocals, b drums, c bass: played for a while, b muted, c soloed, both undone, b muted again
        val stems = listOf(Ramp(100_000), Ramp(100_000, scale = 2f), Ramp(100_000, scale = 4f))
        val m = mixer(*stems.toTypedArray())
        fun play(blocks: Int) = repeat(blocks) { render(m, 256) }
        fun allOnTheSongsSample() {
            for ((k, s) in stems.withIndex()) assertEquals("stem $k", m.position, s.next)
            assertEquals(List(3) { m.position }, m.stemPositions())
        }
        play(40)
        allOnTheSongsSample()
        for (gains in listOf(listOf(1f, 0f, 1f), listOf(0f, 0f, 1f), listOf(1f, 1f, 1f), listOf(1f, 0f, 1f), listOf(1f, 1f, 1f))) {
            m.setGains(gains)
            play(37)
            allOnTheSongsSample()
        }
        // each stem was moved only once, at the start: never on its own for a mute
        assertEquals(listOf(1, 1, 1), stems.map { it.seeks })
        // and what is heard is every stem from the same sample: 1 + 2 + 4 times the frame
        val start = m.position
        val out = render(m, 10)
        assertEquals(7 * start / 1e6f, out[0], 1e-6f)
    }

    @Test
    fun volumeChangesRampWithoutAJump() {
        val m = mixer(Ramp(10_000))
        render(m, 100)
        m.setGains(listOf(0f))
        val out = render(m, 100)
        for (f in 1 until 100) assertTrue(abs(out[2 * f] - out[2 * (f - 1)]) < 2e-5f)
        assertEquals(0f, render(m, 10)[0], 0f)
    }

    @Test
    fun theSongEndsWhereTheLongestStemEnds() {
        val m = mixer(Ramp(300), Ramp(1_000))
        assertEquals(1_000, m.duration)
        var total = 0
        while (true) {
            val got = m.render(FloatArray(256), 128)
            if (got == 0) break
            total += got
        }
        assertEquals(1_000, total)
        assertTrue(m.ended)
        m.seek(0)
        assertFalse(m.ended)
    }

    @Test
    fun seekingMovesEveryStem() {
        val m = mixer(Ramp(10_000), Ramp(10_000))
        render(m, 200)
        m.seek(5_000)
        render(m, 50) // ramps in again after the jump
        val start = m.position
        val out = render(m, 10)
        assertEquals(2 * start / 1e6f, out[0], 1e-7f)
        assertEquals(5_060, m.position)
    }

    @Test
    fun theClickSoundsOnTheBeat() {
        val m = Mixer(8_000)
        m.load(listOf(Ramp(20_000)), listOf(0.5 to true, 1.0 to false))
        m.setGains(listOf(0f))
        m.clickOn = true
        val out = FloatArray(16_000)
        m.render(out, 8_000)
        // silence before the beat, a tick from frame 4000 on
        for (f in 0 until 4_000) assertEquals(0f, out[2 * f], 0f)
        assertTrue((4_001 until 4_020).any { abs(out[2 * it]) > 0.1f })
    }
    @Test
    fun aFirstBeatAtOneAndAHalfSecondsSoundsThereAlsoAfterASeek() {
        val m = Mixer(8_000)
        m.load(listOf(Ramp(40_000)), listOf(1.5 to true, 2.1 to false))
        m.setGains(listOf(0f))
        m.clickOn = true
        val out = FloatArray(2_000)
        var frames = 0
        while (frames < 13_000) { m.render(out, 1_000); frames += 1_000 }
        assertEquals(12_000L, m.lastClickOnset)
        assertTrue(m.clickPeak > 0.1f)
        m.seek(15_000)
        m.clickPeak = 0f
        while (m.position < 17_000) m.render(out, 1_000)
        assertEquals(16_800L, m.lastClickOnset)
        assertTrue(m.clickPeak > 0.1f)
    }
}

class MixRulesTest {
    // drums (combined) with kick and snare, and a bass on its own
    private val layout = listOf(StemLayout("drums", true), StemLayout("drums", false), StemLayout("drums", false), StemLayout("", false))
    private val all = listOf(true, true, true, true)
    private val plain = List(4) { MixState() }
    private fun gains(mix: List<MixState>, loaded: List<Boolean> = all) = Mix.compute(layout, mix, loaded).gains

    @Test
    fun familiesAndLazyParts() {
        assertEquals(listOf(Family(0, listOf(1, 2))), Mix.families(layout))
        assertEquals(listOf(false, true, true, false), Mix.lazyFlags(layout))
        assertTrue(Mix.families(listOf(StemLayout("keys", true))).isEmpty())
    }

    @Test
    fun untouchedPartsLetTheCombinedStemPlayAlone() = assertEquals(listOf(1f, 0f, 0f, 1f), gains(plain))

    @Test
    fun touchingAPartPlaysThePartsInstead() {
        val mix = plain.toMutableList()
        mix[2] = MixState(muted = true)
        assertEquals(listOf(0f, 1f, 0f, 1f), gains(mix))
        mix[2] = MixState(volume = 0.5f)
        assertEquals(listOf(0f, 1f, 0.5f, 1f), gains(mix))
    }

    @Test
    fun theCombinedStemKeepsPlayingUntilThePartsArrive() {
        val mix = plain.toMutableList()
        mix[1] = MixState(solo = true)
        val waiting = Mix.compute(layout, mix, listOf(true, false, false, true))
        assertEquals(listOf(1f, 0f, 0f, 0f), waiting.gains)
        assertEquals(listOf(1), waiting.need)
        val arrived = Mix.compute(layout, mix, listOf(true, true, false, true))
        assertEquals(listOf(0f, 1f, 0f, 0f), arrived.gains)
        assertEquals(listOf(2), arrived.warm)
    }

    @Test
    fun muteWinsAndSoloSilencesTheRest() {
        val mix = plain.toMutableList()
        mix[3] = MixState(solo = true)
        assertEquals(listOf(0f, 0f, 0f, 1f), gains(mix))
        mix[3] = MixState(solo = true, muted = true)
        assertEquals(listOf(0f, 0f, 0f, 0f), gains(mix))
        val other = plain.toMutableList()
        other[0] = MixState(muted = true)
        other[1] = MixState(solo = true)
        assertEquals(listOf(0f, 0f, 0f, 0f), gains(other))
    }

    @Test
    fun theCombinedStemsVolumeScalesItsParts() {
        val mix = plain.toMutableList()
        mix[0] = MixState(volume = 0.5f)
        assertEquals(listOf(0.5f, 0f, 0f, 1f), gains(mix))
        mix[1] = MixState(volume = 0.5f)
        assertEquals(listOf(0f, 0.25f, 0.5f, 1f), gains(mix))
    }

    @Test
    fun tempoSteps() {
        // a whole BPM at a time when the tempo is known
        assertEquals(73.0 / 72, KeyTempo.step(1.0, 1, 72.0), 1e-9)
        assertEquals(1.0, KeyTempo.step(73.0 / 72, -1, 72.0), 0.0)
        // else 5 %
        assertEquals(1.05, KeyTempo.step(1.0, 1, null), 1e-9)
        assertEquals(KeyTempo.FASTEST, KeyTempo.step(1.3, 1, null), 1e-9)
        assertEquals("72 bpm", KeyTempo.tempoLabel(1.0, 72.0))
        assertEquals("79 bpm (110 %)", KeyTempo.tempoLabel(1.1, 72.0))
        assertEquals("95 %", KeyTempo.tempoLabel(0.95, null))
        assertEquals("1:05", KeyTempo.clock(65.4))
    }
}
