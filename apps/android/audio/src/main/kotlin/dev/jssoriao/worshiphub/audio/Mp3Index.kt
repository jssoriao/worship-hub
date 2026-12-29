package dev.jssoriao.worshiphub.audio

/**
 * Where every frame of an MP3 starts, so a stem can be decoded from any sample exactly. A system's own MP3 seeking
 * guesses where a time is in a VBR file (from a 100-point table) and is off by up to hundreds of milliseconds, a different
 * amount per stem: stems seeked that way play out of step. With this index the player feeds the decoder from the frame
 * before the wanted sample and drops the samples ahead of it. The same reading as the web's `decoders.ts` (Mp3Indexer).
 *
 * A song's sample 0 is the first real sample: decoder sample [delay] (the encoder's delay from the LAME tag plus the
 * decoder's own delay, which depends on the decoder: see [of]). `padding` samples at the end are the encoder's.
 */
class Mp3Index(
    /** byte offset of each audio frame, plus where the last one ends */
    val offsets: IntArray,
    val sampleRate: Int,
    /** samples per frame: 1152 (MPEG-1), 576 (MPEG-2/2.5) */
    val spf: Int,
    val channels: Int,
    val delay: Int,
    val padding: Int,
) {
    val count: Int get() = offsets.size - 1

    /** the song's length in samples */
    val frames: Long get() = maxOf(0L, count.toLong() * spf - delay - padding)

    fun start(frame: Int) = offsets[frame]
    fun size(frame: Int) = offsets[frame + 1] - offsets[frame]

    /** The audio frame that holds song sample `sample`. */
    fun frameOf(sample: Long): Int = ((sample + delay) / spf).toInt().coerceIn(0, maxOf(0, count - 1))

    /** The decoder sample a frame starts at (song sample = decoder sample - delay). */
    fun decoderSample(frame: Int): Long = frame.toLong() * spf

    companion object {
        /** the standard MP3 decoder's (MDCT/filterbank) delay */
        const val DECODER_DELAY = 529

        private val BR_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
        private val BR_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
        private val SR = mapOf(3 to intArrayOf(44100, 48000, 32000), 2 to intArrayOf(22050, 24000, 16000), 0 to intArrayOf(11025, 12000, 8000))

        private class Header(val length: Int, val sampleRate: Int, val spf: Int, val sideInfo: Int, val mono: Boolean)

        private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xff

        private fun header(b: ByteArray, p: Int): Header? {
            if (p + 4 > b.size || u(b, p) != 0xff || (u(b, p + 1) and 0xe0) != 0xe0) return null
            val ver = (u(b, p + 1) shr 3) and 3
            val layer = (u(b, p + 1) shr 1) and 3
            // reserved version, or not Layer III
            if (ver == 1 || layer != 1) return null
            val br = u(b, p + 2) shr 4
            val sr = (u(b, p + 2) shr 2) and 3
            if (br == 0 || br == 15 || sr == 3) return null
            val pad = (u(b, p + 2) shr 1) and 1
            val mono = (u(b, p + 3) shr 6) == 3
            val bitrate = (if (ver == 3) BR_V1 else BR_V2)[br] * 1000
            val rate = SR.getValue(ver)[sr]
            val spf = if (ver == 3) 1152 else 576
            val sideInfo = if (ver == 3) (if (mono) 17 else 32) else (if (mono) 9 else 17)
            return Header(((spf / 8) * bitrate) / rate + pad, rate, spf, sideInfo, mono)
        }

        private fun be32(b: ByteArray, i: Int) = (u(b, i) shl 24) or (u(b, i + 1) shl 16) or (u(b, i + 2) shl 8) or u(b, i + 3)

        /** Encoder delay and padding from a LAME/Lavc tag inside the Xing/Info frame, if there is one. */
        private fun gapless(b: ByteArray, xing: Int): Pair<Int, Int> {
            if (xing + 8 > b.size) return 0 to 0
            val flags = be32(b, xing + 4)
            var o = xing + 8
            if (flags and 1 != 0) o += 4
            if (flags and 2 != 0) o += 4
            if (flags and 4 != 0) o += 100
            if (flags and 8 != 0) o += 4
            if (o + 24 > b.size) return 0 to 0
            val enc = String(b, o, 4, Charsets.ISO_8859_1)
            if (enc != "LAME" && enc != "Lavc" && enc != "Lavf") return 0 to 0
            return ((u(b, o + 21) shl 4) or (u(b, o + 22) shr 4)) to (((u(b, o + 22) and 0x0f) shl 8) or u(b, o + 23))
        }

        /** The index of a whole MP3 file, or null when it is not an MP3 that can be sliced (then the system decoder seeks). */
        /**
         * `decoderDelay`: samples the decoder itself adds in front ([DECODER_DELAY] for a standard decoder; 0 for one that
         * already leaves it out, as Android's does).
         */
        fun of(b: ByteArray, decoderDelay: Int = DECODER_DELAY): Mp3Index? {
            var p = 0
            if (b.size >= 10 && b[0] == 'I'.code.toByte() && b[1] == 'D'.code.toByte() && b[2] == '3'.code.toByte()) {
                val size = ((u(b, 6) and 0x7f) shl 21) or ((u(b, 7) and 0x7f) shl 14) or ((u(b, 8) and 0x7f) shl 7) or (u(b, 9) and 0x7f)
                p = 10 + size + if (u(b, 5) and 0x10 != 0) 10 else 0
            }
            var first: Header? = null
            var delay = 0
            var padding = 0
            var starts = IntArray(8192)
            var n = 0
            var end = p
            while (p + 4 <= b.size) {
                val h = header(b, p)
                var ok = false
                if (h != null && (first == null || h.sampleRate == first.sampleRate)) {
                    // before the first frame is trusted the next one must look like a frame too (a false sync in the tags)
                    ok = n > 0 || p + h.length >= b.size || header(b, p + h.length) != null
                }
                if (h == null || !ok) {
                    p++
                    continue
                }
                if (first == null) {
                    first = h
                    val t = p + 4 + h.sideInfo
                    val tag = if (t + 4 <= b.size) String(b, t, 4, Charsets.ISO_8859_1) else ""
                    val vbri = if (p + 40 <= b.size) String(b, p + 36, 4, Charsets.ISO_8859_1) else ""
                    if (tag == "Xing" || tag == "Info" || vbri == "VBRI") {
                        val g = gapless(b, t)
                        delay = g.first
                        padding = g.second
                        // the tag's frame holds no audio
                        p += h.length
                        continue
                    }
                }
                if (p + h.length > b.size) break
                if (n == starts.size) starts = starts.copyOf(n * 2)
                starts[n++] = p
                p += h.length
                end = p
            }
            val f = first ?: return null
            if (n < 2) return null
            val offsets = starts.copyOf(n + 1).also { it[n] = end }
            return Mp3Index(offsets, f.sampleRate, f.spf, if (f.mono) 1 else 2, delay + decoderDelay, padding)
        }
    }
}
