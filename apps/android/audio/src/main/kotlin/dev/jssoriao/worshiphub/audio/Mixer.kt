package dev.jssoriao.worshiphub.audio

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

/** A stem's audio, decoded on demand: stereo floats at the song's sample rate. */
interface StemSource {
    /** how long it is, in frames */
    val frames: Long

    /** The next read starts at `frame`. */
    fun seek(frame: Long)

    /** Fills `out` with up to `frames` frames (interleaved left, right); returns how many it gave (fewer at its end). */
    fun read(out: FloatArray, frames: Int): Int

    fun close()
}

/**
 * Every stem of a song, mixed at one sample position into one output. There is one position for the whole song, and
 * every block every stem on the device is read from it, also a muted one: mute and solo only change a stem's volume
 * (to 0), never pause, stop or move one stem on its own, so the stems cannot drift apart. A stem is only moved on its own
 * when its file arrives (a part that downloads after the song started): it joins at the song's position, on the exact
 * sample. Seeking moves every stem together. Volume changes ramp over one block, so they never click.
 *
 * The song ends where its longest stem ends. The app calls [render] from its audio thread and the rest from anywhere.
 */
class Mixer(val sampleRate: Int) {
    private var sources: Array<StemSource?> = emptyArray()

    /** where each source's next read is (-1: unknown, seek first) */
    private var at = LongArray(0)
    private var target = FloatArray(0)
    private var current = FloatArray(0)
    private var scratch = FloatArray(0)
    /** the click's beats (frames) and which are downbeats: swapped as one piece, so the audio thread never sees half of a change */
    private class Click(val beats: LongArray, val downbeats: BooleanArray)
    @Volatile
    private var click = Click(LongArray(0), BooleanArray(0))
    private val beatSound = tone(1_000.0)
    private val accentSound = tone(1_500.0)

    /** the song's position, in frames */
    @Volatile
    var position: Long = 0
        private set

    /** the longest stem on the device, in frames */
    @Volatile
    var duration: Long = 0
        private set

    @Volatile
    var clickOn = false

    @Volatile
    var clickVolume = 0.8f

    /** Testing: the frame where the latest click began in the rendered output, and the loudest click sample since it was last read. */
    @Volatile
    var lastClickOnset = -1L
        private set
    @Volatile
    var clickPeak = 0f
    /** the whole mix's volume, 0..1 */
    @Volatile
    var master = 1f

    val ended: Boolean get() = duration > 0 && position >= duration

    @Synchronized
    fun load(stems: List<StemSource?>, clickBeats: List<Pair<Double, Boolean>>) {
        sources.forEach { it?.close() }
        sources = stems.toTypedArray()
        at = LongArray(stems.size) { -1 }
        target = FloatArray(stems.size)
        current = FloatArray(stems.size)
        setClick(clickBeats)
        position = 0
        measure()
    }
    /** Another grid for the click, at once (the beats of a song being edited). Seconds and whether each is a downbeat. */
    fun setClick(clickBeats: List<Pair<Double, Boolean>>) {
        click = Click(
            LongArray(clickBeats.size) { (clickBeats[it].first * sampleRate).roundToLong() },
            BooleanArray(clickBeats.size) { clickBeats[it].second },
        )
    }

    /** A stem's file arrived (a part): it joins at the song's position the next time it is heard. */
    @Synchronized
    fun setSource(index: Int, source: StemSource) {
        if (index !in sources.indices) return
        sources[index]?.close()
        sources[index] = source
        at[index] = -1
        measure()
    }

    fun hasSource(index: Int) = sources.getOrNull(index) != null

    /** Where each stem's next read is, in frames (null: no file yet, or not read since it arrived or since a seek). */
    @Synchronized
    fun stemPositions(): List<Long?> = sources.indices.map { i -> at[i].takeIf { sources[i] != null && it >= 0 } }

    private fun measure() {
        duration = sources.maxOfOrNull { it?.frames ?: 0 } ?: 0
    }

    @Synchronized
    fun setGains(gains: List<Float>) {
        for (i in target.indices) target[i] = gains.getOrElse(i) { 0f }
    }

    @Synchronized
    fun seek(frame: Long) {
        position = frame.coerceIn(0, max(0, duration))
        // every stem moves there before its next read; the volumes start again from silence so the jump does not click
        at.fill(-1)
        current.fill(0f)
    }

    /**
     * Mixes the next `frames` frames into `out` (interleaved stereo) and moves the position on. Returns the frames given:
     * fewer at the end of the song, 0 once it has ended.
     */
    @Synchronized
    fun render(out: FloatArray, frames: Int): Int {
        val count = min(frames.toLong(), max(0, duration - position)).toInt()
        out.fill(0f, 0, frames * 2)
        if (count <= 0) return 0
        if (scratch.size < count * 2) scratch = FloatArray(count * 2)
        for (i in sources.indices) {
            val source = sources[i] ?: continue
            val from = current[i]
            val to = target[i]
            if (source.frames in 1..position) {
                // a shorter stem that has ended: silence until the song ends
                current[i] = to
                continue
            }
            if (at[i] != position) source.seek(position)
            // every stem is read, heard or not, so each one stays where the song is
            val got = source.read(scratch, count)
            at[i] = position + got
            if (from == 0f && to == 0f) continue
            val step = (to - from) / count
            for (f in 0 until got) {
                val g = from + step * f
                out[2 * f] += scratch[2 * f] * g
                out[2 * f + 1] += scratch[2 * f + 1] * g
            }
            current[i] = to
        }
        if (clickOn) addClicks(out, count)
        val m = master
        if (m != 1f) for (k in 0 until count * 2) out[k] *= m
        position += count
        return count
    }

    private fun addClicks(out: FloatArray, count: Int) {
        val start = position
        val end = position + count
        val beats = click.beats
        val downbeats = click.downbeats
        for (b in beats.indices) {
            val sound = if (downbeats[b]) accentSound else beatSound
            val first = beats[b]
            if (first >= end) break
            if (first + sound.size <= start) continue
            val from = max(start, first)
            val to = min(end, first + sound.size)
            if (first >= start) lastClickOnset = first
            for (f in from until to) {
                val v = sound[(f - first).toInt()] * clickVolume
                if (abs(v) > clickPeak) clickPeak = abs(v)
                val k = (f - start).toInt() * 2
                out[k] += v
                out[k + 1] += v
            }
        }
    }

    @Synchronized
    fun close() {
        sources.forEach { it?.close() }
        sources = emptyArray()
        duration = 0
        position = 0
    }

    /** A short tick: a sine that dies away in about 30 ms. */
    private fun tone(hertz: Double): FloatArray {
        val n = (sampleRate * 0.03).toInt()
        return FloatArray(n) { (sin(2 * PI * hertz * it / sampleRate) * exp(-it / (sampleRate * 0.006)) * 0.9).toFloat() }
    }
}
