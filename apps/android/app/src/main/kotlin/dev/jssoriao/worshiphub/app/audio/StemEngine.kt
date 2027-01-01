package dev.jssoriao.worshiphub.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import dev.jssoriao.worshiphub.audio.Mixer
import dev.jssoriao.worshiphub.kit.ClickBeat
import java.io.File
import kotlin.math.pow

/**
 * Plays a song's stems from files on the device. One thread mixes every stem at one sample position ([Mixer]) and writes
 * the mix to one AudioTrack; the track's playback parameters change the key (pitch) and the tempo (speed, pitch kept) of
 * the whole mix. So the stems cannot drift apart, and a part that arrives late joins on the exact sample.
 *
 * The song's position is where the track's playhead is (content frames since the last start) plus where that start was.
 * Called from the main thread; [onEnd] comes on the main thread.
 */
class StemEngine {
    private var mixer = Mixer(44_100)
    private var track: AudioTrack? = null
    private var thread: Thread? = null
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var running = false

    /** the song frame the track's playhead 0 stands for */
    private var startFrame = 0L

    /** the frames written since the start (the end is noticed when the playhead reaches them) */
    @Volatile
    private var written = 0L

    @Volatile
    private var drained = false

    var isPlaying = false
        private set
    var key = 0
        private set
    var tempo = 1.0
        private set

    /** Called when the song plays to its end (it is then back at the start, paused). */
    var onEnd: (() -> Unit)? = null

    val sampleRate get() = mixer.sampleRate

    /** The longest stem on the device, in seconds. */
    val duration: Double get() = mixer.duration.toDouble() / mixer.sampleRate

    /** Where the song is, in seconds. */
    val position: Double
        get() {
            val t = track
            val frame = if (isPlaying && t != null) startFrame + (t.playbackHeadPosition.toLong() and 0xffffffffL) else mixer.position
            return frame.coerceAtMost(mixer.duration).toDouble() / mixer.sampleRate
        }

    /**
     * The song position that is being heard at `atNanos` (the `System.nanoTime` clock, which is also the clock of touch events
     * and of the track's timestamp): the last frame the output presented plus the time since, so it is the position the
     * engine reports minus the output latency and the I/O buffer. Falls back to [position] while there is no timestamp.
     */
    fun heardPosition(atNanos: Long): Double {
        val t = track
        if (!isPlaying || t == null) return position
        val stamp = android.media.AudioTimestamp()
        if (!t.getTimestamp(stamp)) return position
        val frames = startFrame + stamp.framePosition + (atNanos - stamp.nanoTime) * mixer.sampleRate / 1_000_000_000.0
        return frames.coerceIn(0.0, mixer.duration.toDouble()) / mixer.sampleRate
    }
    var clickOn: Boolean
        get() = mixer.clickOn
        set(value) {
            mixer.clickOn = value
        }

    var master: Float
        get() = mixer.master
        set(value) {
            mixer.master = value
        }

    /** The stems (null: not on the device yet) and the beats of the click. */
    fun load(files: List<File?>, beats: List<ClickBeat>) {
        stop()
        val sources = files.map { f -> f?.let { runCatching { DecodedStem(it) }.onFailure { e -> Log.w(TAG, "can't read ${it.name}", e) }.getOrNull() } }
        val rate = sources.firstNotNullOfOrNull { it?.sampleRate } ?: 44_100
        mixer.close()
        mixer = Mixer(rate).also { it.load(sources, beats.map { b -> b.time to b.downbeat }) }
        releaseTrack()
    }

    /** Another grid for the click, now (the song's beats while they are being set); the stems are not touched. */
    fun setBeats(beats: List<ClickBeat>) = mixer.setClick(beats.map { b -> b.time to b.downbeat })
    /** A part arrived: it plays from the song's position the next time the mix needs it. */
    fun setFile(index: Int, file: File) {
        val source = DecodedStem(file)
        if (source.sampleRate != mixer.sampleRate) Log.w(TAG, "${file.name} is ${source.sampleRate} Hz, the song ${mixer.sampleRate} Hz")
        mixer.setSource(index, source)
    }

    fun hasFile(index: Int) = mixer.hasSource(index)

    /** Where each stem's decoder is, in frames (testing: they must all be the same while playing). */
    val stemPositions: List<Long?> get() = mixer.stemPositions()
    /** Testing: where the latest click began (seconds) and how loud it was, read from the rendered output. */
    fun clickProbe(): Pair<Double, Float> {
        val peak = mixer.clickPeak
        mixer.clickPeak = 0f
        return mixer.lastClickOnset.toDouble() / mixer.sampleRate to peak
    }

    fun setGains(gains: List<Float>) = mixer.setGains(gains)

    fun play() {
        if (isPlaying) return
        if (mixer.duration <= 0) return
        if (mixer.ended) mixer.seek(0)
        val t = track ?: makeTrack().also { track = it }
        startFrame = mixer.position
        written = 0
        drained = false
        running = true
        t.play()
        isPlaying = true
        thread = Thread({ pump(t) }, "stem-mixer").apply { start() }
    }

    fun pause() {
        if (!isPlaying) return
        val heard = (position * mixer.sampleRate).toLong()
        halt()
        // the mixer ran ahead of what was heard: the next start is where it stopped being heard
        mixer.seek(heard)
    }

    fun seek(seconds: Double) {
        val frame = (seconds.coerceIn(0.0, duration) * mixer.sampleRate).toLong()
        if (isPlaying) {
            halt()
            mixer.seek(frame)
            play()
        } else {
            mixer.seek(frame)
        }
    }

    /** Stops where it is heard and goes back to the start. */
    fun stop() {
        halt()
        mixer.seek(0)
    }

    /** Checks for the end (the playhead tick calls this too, so a missed end cannot leave it "playing"). True when it ended. */
    fun checkEnd(): Boolean {
        val t = track ?: return false
        if (!isPlaying || !drained) return false
        if ((t.playbackHeadPosition.toLong() and 0xffffffffL) < written) return false
        halt()
        mixer.seek(0)
        onEnd?.invoke()
        return true
    }

    /** Key: semitones up or down, the tempo kept. */
    fun setKey(semitones: Int) {
        key = semitones.coerceIn(-6, 6)
        applyParams()
    }

    /** Tempo: 0.7 to 1.3 of the recording's, the key kept. */
    fun setTempo(rate: Double) {
        tempo = rate.coerceIn(0.7, 1.3)
        applyParams()
    }

    private fun applyParams() {
        val t = track ?: return
        runCatching { t.playbackParams = params() }.onFailure { Log.w(TAG, "playback params", it) }
    }

    private fun params() = PlaybackParams().setSpeed(tempo.toFloat()).setPitch(2.0.pow(key / 12.0).toFloat())

    fun release() {
        halt()
        releaseTrack()
        mixer.close()
    }

    private fun halt() {
        running = false
        thread?.join(500)
        thread = null
        track?.let {
            quietly { it.pause() }
            quietly { it.flush() }
        }
        isPlaying = false
    }

    private fun releaseTrack() {
        track?.release()
        track = null
    }

    private fun makeTrack(): AudioTrack {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(mixer.sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val min = AudioTrack.getMinBufferSize(mixer.sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(format)
            // a small buffer: a mute or a solo is heard within about a tenth of a second
            .setBufferSizeInBytes(maxOf(min * 2, mixer.sampleRate / 10 * 8))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        runCatching { t.playbackParams = params() }.onFailure { Log.w(TAG, "playback params", it) }
        return t
    }

    /** The mixing thread: blocks of the mix into the track until paused or the song ends. */
    private fun pump(t: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val block = 1_024
        val out = FloatArray(block * 2)
        while (running) {
            val got = mixer.render(out, block)
            if (got == 0) {
                // the end: once the track has played what it was given, checkEnd stops it
                drained = true
                main.post { checkEnd() }
                return
            }
            var off = 0
            while (off < got * 2 && running) {
                val n = t.write(out, off, got * 2 - off, AudioTrack.WRITE_BLOCKING)
                if (n < 0) {
                    Log.w(TAG, "track write $n")
                    running = false
                    break
                }
                off += n
            }
            written += off / 2
        }
    }

    private companion object {
        const val TAG = "StemEngine"
    }
}
