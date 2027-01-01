package dev.jssoriao.worshiphub.kit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportRulesTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun text(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    @Test
    fun theLimitsAreTheDecidedOnes() {
        assertEquals(64, ImportRules.MAX_STEMS)
        assertEquals(2_000_000_000L, ImportRules.MAX_FILE_BYTES)
        assertEquals(8_000_000_000L, ImportRules.MAX_TOTAL_BYTES)
        assertEquals(5000, ImportRules.MAX_ZIP_ENTRIES)
        assertEquals(4_000_000_000L, ImportRules.MAX_ZIP_BYTES)
        assertEquals(1_000_000_000L, ImportRules.MIN_FREE_MARGIN)
        assertEquals(120, ImportRules.MAX_NAME)
    }

    @Test
    fun cleanNameKeepsTheLastPart() {
        assertEquals("bass.mp3", ImportRules.cleanName("bass.mp3"))
        assertEquals("bass.mp3", ImportRules.cleanName("a/b/bass.mp3"))
        assertEquals("bass.mp3", ImportRules.cleanName("a\\b\\bass.mp3"))
        assertEquals("bass.mp3", ImportRules.cleanName("../../bass.mp3"))
        assertEquals("Lead Vocals (1).wav", ImportRules.cleanName("Lead Vocals (1).wav"))
    }

    @Test
    fun cleanNameReplacesUnsafeCharactersAndTrims() {
        assertEquals("a_b_c_d_e_f_g_h.mp3", ImportRules.cleanName("a<b>c:d\"e|f?g*h.mp3"))
        assertEquals("a_b.mp3", ImportRules.cleanName("a\u0000b.mp3"))
        assertEquals("a_b.mp3", ImportRules.cleanName("a\nb.mp3"))
        assertEquals("a.mp3", ImportRules.cleanName("a.mp3. . "))
        assertEquals("a", ImportRules.cleanName("a..."))
    }

    @Test
    fun cleanNameRefusesNothingLeft() {
        for (raw in listOf("", ".", "..", "...", " ", "a/", "a/..", "/", "\\", " . ")) assertNull("'$raw'", ImportRules.cleanName(raw))
    }

    @Test
    fun cleanNameCutsLongNamesKeepingTheExtension() {
        val clean = ImportRules.cleanName("x".repeat(300) + ".flac")!!
        assertEquals(120, clean.length)
        assertTrue(clean.endsWith(".flac"))
        assertEquals(120, ImportRules.cleanName("y".repeat(300))!!.length)
        assertEquals(120, ImportRules.cleanName("z".repeat(120))!!.length)
    }

    @Test
    fun uniqueNameIgnoresCase() {
        assertEquals("a.mp3", ImportRules.uniqueName("a.mp3", emptyList()))
        assertEquals("a 2.mp3", ImportRules.uniqueName("a.mp3", listOf("A.MP3")))
        assertEquals("a 3.mp3", ImportRules.uniqueName("a.mp3", listOf("a.mp3", "A 2.mp3")))
        assertEquals("noext 2", ImportRules.uniqueName("noext", listOf("NoExt")))
        assertEquals("b.mp3", ImportRules.uniqueName("b.mp3", listOf("a.mp3")))
    }

    @Test
    fun signaturesMatchTheirExtension() {
        assertTrue(ImportRules.looksLike("wav", text("RIFF\u0001\u0002\u0003\u0004WAVEfmt ")))
        assertTrue(ImportRules.looksLike("WAV", text("RF64\u0001\u0002\u0003\u0004WAVEds64")))
        assertFalse(ImportRules.looksLike("wav", text("RIFF\u0001\u0002\u0003\u0004AVI LIST")))
        assertFalse(ImportRules.looksLike("wav", text("RIFF")))
        assertTrue(ImportRules.looksLike("flac", text("fLaC\u0000")))
        assertFalse(ImportRules.looksLike("flac", text("fLaD")))
        assertTrue(ImportRules.looksLike("m4a", text("\u0000\u0000\u0000\u0020ftypM4A ")))
        assertFalse(ImportRules.looksLike("m4a", text("ftyp")))
        assertTrue(ImportRules.looksLike("mp3", text("ID3\u0004")))
        // MPEG-1 layer III frame, and MPEG-2 layer III
        assertTrue(ImportRules.looksLike("mp3", bytes(0xFF, 0xFB, 0x90, 0x00)))
        assertTrue(ImportRules.looksLike("mp3", bytes(0xFF, 0xE3, 0x00, 0x00)))
        assertFalse(ImportRules.looksLike("mp3", bytes(0xFF, 0xF1, 0x50, 0x80)))
        assertFalse(ImportRules.looksLike("mp3", bytes(0xFF, 0x1B)))
        assertTrue(ImportRules.looksLike("aac", bytes(0xFF, 0xF1, 0x50, 0x80)))
        assertTrue(ImportRules.looksLike("aac", bytes(0xFF, 0xF9, 0x50, 0x80)))
        assertFalse(ImportRules.looksLike("aac", bytes(0xFF, 0xFB, 0x90, 0x00)))
    }

    @Test
    fun wrongOrEmptyOrUnknownIsNotAudio() {
        assertFalse(ImportRules.looksLike("mp3", ByteArray(0)))
        assertFalse(ImportRules.looksLike("mp3", bytes(0xFF)))
        assertFalse(ImportRules.looksLike("mp3", text("<html>")))
        assertFalse(ImportRules.looksLike("wav", text("fLaC")))
        assertFalse(ImportRules.looksLike("ogg", text("OggS")))
        assertFalse(ImportRules.looksLike("", text("ID3")))
    }
}
