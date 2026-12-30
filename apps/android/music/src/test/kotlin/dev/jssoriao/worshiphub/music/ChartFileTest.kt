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
    fun theSizeLimitIsTheServers() {
        assertEquals(204800, ChartFile.MAX_BYTES)
        ChartFile.read("a.pro", ByteArray(204800) { 'a'.code.toByte() })
        assertEquals("This chart is too long.", refused("a.pro", ByteArray(204801) { 'a'.code.toByte() }))
    }

    @Test
    fun onlyStrictUtf8WithoutNul() {
        refused("a.pro", byteArrayOf(0x5B, 0xFF.toByte(), 0xFE.toByte()))
        refused("a.pro", byteArrayOf(0xC3.toByte()))
        refused("a.pro", "a\u0000b".toByteArray())
        assertEquals("café ♯", ChartFile.read("a.pro", "café ♯".toByteArray()))
    }

    @Test
    fun aBomIsDroppedAndEmptyIsRefused() {
        assertEquals("[C]", ChartFile.read("a.pro", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "[C]".toByteArray()))
        refused("a.pro", ByteArray(0))
        refused("a.pro", "  \n".toByteArray())
    }
}
