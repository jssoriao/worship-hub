package dev.jssoriao.worshiphub.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

/** A made-up MP3: an ID3 tag, an Info frame with a LAME tag, then frames of different sizes (VBR). */
class Mp3IndexTest {
    // MPEG-1 Layer III, 44.1 kHz, stereo; bitrate index 9 = 128 kbps (417/418 bytes), 13 = 256 kbps (835/836 bytes)
    private fun frame(bitrateIndex: Int, pad: Int, body: (ByteArray) -> Unit = {}): ByteArray {
        val bitrate = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)[bitrateIndex] * 1000
        val length = 144 * bitrate / 44100 + pad
        return ByteArray(length).also {
            it[0] = 0xff.toByte()
            it[1] = 0xfb.toByte()
            it[2] = ((bitrateIndex shl 4) or (0 shl 2) or (pad shl 1)).toByte()
            it[3] = 0x00
            body(it)
        }
    }

    private fun file(delay: Int, padding: Int, sizes: List<Int>): ByteArray {
        val out = ByteArrayOutputStream()
        // ID3v2 with 20 bytes of tag data
        out.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0, 0, 0, 0, 20))
        out.write(ByteArray(20))
        out.write(
            frame(9, 0) { f ->
                val t = 4 + 32
                "Info".toByteArray().copyInto(f, t)
                // flags: none, so the LAME tag follows at once
                "LAME".toByteArray().copyInto(f, t + 8)
                val o = t + 8
                f[o + 21] = (delay shr 4).toByte()
                f[o + 22] = (((delay and 0x0f) shl 4) or (padding shr 8)).toByte()
                f[o + 23] = (padding and 0xff).toByte()
            },
        )
        for (s in sizes) out.write(frame(s, 0))
        return out.toByteArray()
    }

    @Test
    fun findsEveryFrameOfAVbrFile() {
        val sizes = listOf(9, 13, 9, 13, 13, 9)
        val bytes = file(delay = 576, padding = 1000, sizes = sizes)
        val ix = Mp3Index.of(bytes)!!
        assertEquals(6, ix.count)
        assertEquals(44_100, ix.sampleRate)
        assertEquals(1152, ix.spf)
        assertEquals(2, ix.channels)
        assertEquals(576 + Mp3Index.DECODER_DELAY, ix.delay)
        assertEquals(1000, ix.padding)
        // the first audio frame starts after the ID3 tag and the Info frame
        assertEquals(30 + 417, ix.start(0))
        assertEquals(listOf(417, 835, 417, 835, 835, 417), (0 until 6).map { ix.size(it) })
        assertEquals(bytes.size, ix.offsets.last())
        assertEquals(6L * 1152 - ix.delay - 1000, ix.frames)
    }

    @Test
    fun aSampleIsInTheFrameAfterTheDelay() {
        val ix = Mp3Index.of(file(576, 0, List(10) { 9 }))!!
        // song sample 0 is decoder sample 1105, in frame 0; song sample 1152 is decoder sample 2257, in frame 1
        assertEquals(0, ix.frameOf(0))
        assertEquals(0, ix.frameOf(1152 - 1105 - 1))
        assertEquals(1, ix.frameOf(1152 - 1105))
        assertEquals(1, ix.frameOf(1152))
        assertEquals(9, ix.frameOf(1_000_000))
    }

    @Test
    fun notAnMp3() {
        assertNull(Mp3Index.of("RIFF....WAVEfmt ".toByteArray() + ByteArray(2000)))
    }
}
