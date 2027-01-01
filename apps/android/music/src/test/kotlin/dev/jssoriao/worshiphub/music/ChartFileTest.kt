package dev.jssoriao.worshiphub.music

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class ChartFileTest {
    private fun refused(name: String, bytes: ByteArray): String =
        try {
            ChartFile.read(name, bytes)
            fail("expected a refusal")
            ""
        } catch (e: IllegalArgumentException) {
            e.message!!
        }

    @Test
    fun readsTheChartExtensionsInAnyCase() {
        for (n in listOf("a.pro", "a.CHO", "a.chordpro", "a.Txt")) assertEquals("[C]x", ChartFile.read(n, "[C]x".toByteArray()))
    }

    @Test
    fun otherExtensionsAreRefused() {
        refused("a.mp3", "x".toByteArray())
        refused("chart", "x".toByteArray())
        refused("a.pro.exe", "x".toByteArray())
    }

    @Test
    fun theDeviceLimitAndTheChurchLimit() {
        assertEquals(204800, ChartFile.CHURCH_MAX)
        assertEquals(524288, ChartFile.DEVICE_MAX)
        ChartFile.read("a.pro", ByteArray(524288) { 'a'.code.toByte() })
        assertEquals("This chart is too long.", refused("a.pro", ByteArray(524289) { 'a'.code.toByte() }))
        try {
            ChartFile.read("a.pro", ByteArray(204801) { 'a'.code.toByte() }, ChartFile.CHURCH_MAX)
            fail("expected a refusal")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun aBoundedReadStopsAfterTheLimit() {
        var served = 0
        val endless = object : java.io.InputStream() {
            override fun read() = 'a'.code.also { served++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                served += len
                java.util.Arrays.fill(b, off, off + len, 'a'.code.toByte())
                return len
            }
        }
        assertEquals(null, ChartFile.readBounded(endless, 1000))
        assertEquals(1001, served)
        assertEquals(3, ChartFile.readBounded("abc".byteInputStream(), 1000)!!.size)
    }

    @Test
    fun lineEndsAreNormalisedAndHiddenMarksRemoved() {
        assertEquals("a\nb\nc", ChartFile.read("a.pro", "a\r\nb\rc".toByteArray()))
        assertEquals("ab", ChartFile.read("a.pro", "a\u202Eb".toByteArray()))
        assertEquals("a\tb", ChartFile.read("a.pro", "a\u200B\tb\u0007".toByteArray()))
    }
    @Test
    fun sharedChartTextVectors() {
        assertEquals("café", ChartFileText.validate("café".toByteArray()))
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "[C]é".toByteArray(Charsets.UTF_16LE)
        assertEquals("[C]é", ChartFileText.validate(utf16))
        val utf16be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "[C]é".toByteArray(Charsets.UTF_16BE)
        assertEquals("[C]é", ChartFileText.validate(utf16be))
        // not UTF-8, no byte order mark: Latin-1
        assertEquals("caf\u00E9", ChartFileText.validate(byteArrayOf('c'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xE9.toByte())))
        refused("a.pro", "a\u0000b".toByteArray())
        assertEquals("This chart is too long.", refused("a.pro", ByteArray(524289) { 'a'.code.toByte() }))
        assertEquals(524288, ChartFileText.validate(ByteArray(524288) { 'a'.code.toByte() }).length)
        assertEquals("ab", ChartFileText.validate("a\u202Eb".toByteArray()))
    }
    @Test
    fun crdIsAChartExtension() {
        assertEquals("[C]x", ChartFile.read("a.CRD", "[C]x".toByteArray()))
    }
    @Test
    fun otherEncodingsAndNul() {
        refused("a.pro", "a\u0000b".toByteArray())
        assertEquals("café ♯", ChartFile.read("a.pro", "café ♯".toByteArray()))
    }
    @Test
    fun aBomIsDroppedAndEmptyIsRefused() {
        assertEquals("[C]", ChartFile.read("a.pro", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "[C]".toByteArray()))
        refused("a.pro", ByteArray(0))
        refused("a.pro", "  \n".toByteArray())
    }
    @Test
    fun iosVectorsForTheOneDecodeRule() {
        assertEquals("[G]La", ChartFileText.validate("[G]La".toByteArray()))
        assertEquals("cé", ChartFileText.validate(byteArrayOf(0x63, 0xE9.toByte())))
        assertEquals("abc\td", ChartFileText.validate("a\u202Eb\u0007c\td".toByteArray()))
        for (bad in listOf(byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x00, 0x01), "   \n ".toByteArray(), ByteArray(0))) {
            try {
                ChartFileText.validate(bad)
                fail("expected a refusal")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun theKeyIsTheFirstKeyLine() {
        assertEquals("Bb", ChartFileText.key("{title: X}\n{key: Bb}\n[Bb]x"))
        assertEquals(null, ChartFileText.key("no key"))
    }
}
