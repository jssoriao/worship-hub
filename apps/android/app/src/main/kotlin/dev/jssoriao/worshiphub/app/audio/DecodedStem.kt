package dev.jssoriao.worshiphub.app.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import dev.jssoriao.worshiphub.audio.Mp3Index
import dev.jssoriao.worshiphub.audio.StemSource
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * One stem file, decoded as the song plays: the system's decoder turns it into stereo floats a block at a time, so memory
 * stays small whatever the song's length.
 *
 * Seeking must land on the exact sample, the same for every stem, or the stems play out of step. The system's own MP3
 * seeking only guesses in a VBR file, so an MP3 is read through its frame index ([Mp3Index]): the decoder is fed whole
 * frames from the file with their exact times, starting a few frames before the wanted sample (to rebuild its state), and
 * the samples ahead of it are dropped. Other formats (WAV and the like) use the system's reader, which seeks them exactly.
 */
class DecodedStem(file: File) : StemSource {
    // Android's MP3 decoder leaves out the standard decoder delay itself (a click track lands on the same sample as
    // ffmpeg's decode only without it): only the encoder's delay is dropped here
    private val index: Mp3Index? = runCatching { Mp3Index.of(file.readBytes(), decoderDelay = 0) }.getOrNull()
    private val mapped: MappedByteBuffer? = index?.let { RandomAccessFile(file, "r").use { f -> f.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length()) } }
    private val extractor: MediaExtractor? = if (index == null) MediaExtractor().apply { setDataSource(file.path) } else null
    private val codec: MediaCodec
    val sampleRate: Int
    private var channels: Int
    private var floatOutput = false
    override val frames: Long


    /** the next MP3 frame to feed the decoder */
    private var nextIn = 0

    /** decoded frames not read yet (stereo), and the song frame the first of them is */
    private var pending = FloatArray(0)
    private var pendingFrom = 0
    private var pendingCount = 0
    private var pendingFrame = 0L

    /** the next frame a read gives; frames before it are dropped */
    private var target = 0L
    private var inputDone = false
    private var outputDone = false
    private val info = MediaCodec.BufferInfo()

    init {
        val format: MediaFormat
        if (index != null) {
            sampleRate = index.sampleRate
            channels = index.channels
            frames = index.frames
            format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_MPEG, sampleRate, channels)
        } else {
            val ex = extractor!!
            val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ex.selectTrack(track)
            format = ex.getTrackFormat(track)
            sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            frames = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) * sampleRate / 1_000_000 else 0
            // An AAC encoder's priming: the extractor's times already leave it out (they follow the file's edit list), and
            // the decoder would trim it again, once at the start and again after every seek, so reading from the start and
            // seeking would not agree. Told there is none, it trims nothing and the blocks' times place every sample.
            if (format.containsKey(MediaFormat.KEY_ENCODER_DELAY)) format.setInteger(MediaFormat.KEY_ENCODER_DELAY, 0)
            if (format.containsKey(MediaFormat.KEY_ENCODER_PADDING)) format.setInteger(MediaFormat.KEY_ENCODER_PADDING, 0)
        }
        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()
    }

    /** The time the decoder is told for MP3 frame `k`: where its first decoder sample is. */
    private fun ptsOf(k: Int): Long = index!!.decoderSample(k) * 1_000_000 / sampleRate

    override fun seek(frame: Long) {
        target = max(0, frame)
        codec.flush()
        pendingCount = 0
        inputDone = false
        outputDone = false
        val ix = index
        if (ix != null) {
            // a few frames ahead of the wanted one rebuild the decoder's state (bit reservoir, overlap); they are dropped
            nextIn = max(0, ix.frameOf(target) - WARM_UP)
        } else {
            // from a little before (an AAC block needs the one before it, its overlap); those samples are dropped
            val from = max(0, target - PRE_ROLL)
            extractor!!.seekTo(from * 1_000_000 / sampleRate, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        }
    }

    override fun read(out: FloatArray, frames: Int): Int {
        var filled = 0
        var idle = 0
        while (filled < frames) {
            if (pendingCount > 0) {
                // samples before the target (just after a seek) are not wanted
                if (pendingFrame < target) {
                    val drop = min(pendingCount.toLong(), target - pendingFrame).toInt()
                    pendingFrom += drop
                    pendingCount -= drop
                    pendingFrame += drop
                    continue
                }
                val n = min(pendingCount, frames - filled)
                System.arraycopy(pending, pendingFrom * 2, out, filled * 2, n * 2)
                pendingFrom += n
                pendingCount -= n
                pendingFrame += n
                filled += n
                target = pendingFrame
                continue
            }
            if (outputDone) break
            if (!decode()) {
                // the decoder had nothing ready yet; it rarely takes more than a few tries
                if (++idle > 200) break
            } else {
                idle = 0
            }
        }
        // past the stem's end: fewer frames, and the mix keeps its place with silence
        return filled
    }

    private fun feed() {
        if (inputDone) return
        val i = codec.dequeueInputBuffer(2_000)
        if (i < 0) return
        val buffer = codec.getInputBuffer(i)!!
        val ix = index
        if (ix != null) {
            if (nextIn >= ix.count) {
                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputDone = true
                return
            }
            val src = mapped!!.duplicate()
            src.position(ix.start(nextIn))
            src.limit(ix.start(nextIn) + ix.size(nextIn))
            buffer.clear()
            buffer.put(src)
            codec.queueInputBuffer(i, 0, ix.size(nextIn), ptsOf(nextIn), 0)
            nextIn++
        } else {
            val ex = extractor!!
            val size = ex.readSampleData(buffer, 0)
            if (size < 0) {
                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputDone = true
            } else {
                codec.queueInputBuffer(i, 0, size, ex.sampleTime, 0)
                ex.advance()
            }
        }
    }

    /** Feeds the decoder and takes one block from it; false when it had none ready. */
    private fun decode(): Boolean {
        feed()
        val o = codec.dequeueOutputBuffer(info, 2_000)
        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            val format = codec.outputFormat
            channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            floatOutput = format.containsKey(MediaFormat.KEY_PCM_ENCODING) && format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            if (format.getInteger(MediaFormat.KEY_SAMPLE_RATE) != sampleRate) Log.w(TAG, "decoder rate ${format.getInteger(MediaFormat.KEY_SAMPLE_RATE)} != $sampleRate")
            return true
        }
        if (o < 0) return false
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
        val buffer = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        val samples = if (floatOutput) info.size / 4 else info.size / 2
        val count = samples / channels
        if (count > 0) {
            if (pending.size < count * 2) pending = FloatArray(count * 2)
            if (floatOutput) {
                val f = buffer.asFloatBuffer()
                for (k in 0 until count) {
                    val l = f.get(k * channels)
                    pending[2 * k] = l
                    pending[2 * k + 1] = if (channels > 1) f.get(k * channels + 1) else l
                }
            } else {
                val s = buffer.asShortBuffer()
                for (k in 0 until count) {
                    val l = s.get(k * channels) / 32768f
                    pending[2 * k] = l
                    pending[2 * k + 1] = if (channels > 1) s.get(k * channels + 1) / 32768f else l
                }
            }
            // every block says where it is: for an MP3 the exact time given with its frame, so a song frame is a decoder
            // sample less the delay
            val decoderSample = (info.presentationTimeUs * sampleRate / 1_000_000.0).roundToLong()
            pendingFrom = 0
            pendingCount = count
            pendingFrame = decoderSample - (index?.delay ?: 0)
        }
        codec.releaseOutputBuffer(o, false)
        return true
    }

    override fun close() {
        quietly { codec.stop() }
        quietly { codec.release() }
        quietly { extractor?.release() }
    }

    companion object {
        private const val TAG = "DecodedStem"
        private const val WARM_UP = 4

        /** samples decoded ahead of a seek in other formats (two AAC blocks) */
        private const val PRE_ROLL = 2048L

        /**
         * Testing (debug builds): decodes `file` straight from the start to `at` seconds, then seeks a second decoder
         * there, and gives the largest difference between the two over a second (0, or nearly, means seeking is exact) and
         * the loudest sample there (so a silent passage does not pass for a match).
         */
        /** the frame of the loudest sample after the last [seekError], read straight and seeked (testing click tracks) */
        var lastLoudest: Pair<Int, Int> = 0 to 0

        private fun loudestFrame(x: FloatArray): Int {
            var best = 0
            for (k in x.indices) if (abs(x[k]) > abs(x[best])) best = k
            return best / 2
        }

        /** Testing (debug builds): the frame of the loudest sample in the first seconds of `file`, decoded from the start (an impulse track gives where the impulse lands). */
        fun impulseFrame(file: File): Int {
            val d = DecodedStem(file)
            try {
                d.seek(0)
                val buf = FloatArray(4096 * 2)
                var frame = 0
                var best = 0f
                var bestFrame = 0
                while (frame < d.sampleRate * 5) {
                    val n = d.read(buf, 4096)
                    if (n <= 0) break
                    for (k in 0 until n * 2) if (abs(buf[k]) > best) { best = abs(buf[k]); bestFrame = frame + k / 2 }
                    frame += n
                }
                return bestFrame
            } finally {
                d.close()
            }
        }
        fun seekError(file: File, at: Double): Pair<Float, Float> {
            val straight = DecodedStem(file)
            val seeked = DecodedStem(file)
            try {
                val start = (at * straight.sampleRate).toLong()
                val n = straight.sampleRate
                val skip = FloatArray(4096 * 2)
                straight.seek(0)
                var left = start
                while (left > 0) left -= straight.read(skip, min(4096L, left).toInt()).also { if (it == 0) return Float.NaN to 0f }
                val a = FloatArray(n * 2)
                val b = FloatArray(n * 2)
                straight.read(a, n)
                seeked.seek(start)
                seeked.read(b, n)
                var worst = 0f
                var peak = 0f
                for (k in a.indices) {
                    worst = max(worst, abs(a[k] - b[k]))
                    peak = max(peak, abs(a[k]))
                }
                lastLoudest = loudestFrame(a) to loudestFrame(b)
                return worst to peak
            } finally {
                straight.close()
                seeked.close()
            }
        }
    }
}

/** Runs `block`, ignoring a failure (releasing things that may already be gone). */
internal inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
    }
}
