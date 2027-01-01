package dev.jssoriao.worshiphub.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChordsChoiceTest {
    private val chords = "{\"qualities\":[\"maj\",\"min\"],\"chords\":[[0,2,7,0],[2,4,9,1]]}".toByteArray()
    private val beats = "{\"schemaVersion\":1,\"beats\":[[0.5,1],[1.0,0]]}".toByteArray()
    private val key = "{\"summary\":{\"key\":{\"name\":\"F major\",\"pitchClass\":5,\"mode\":\"major\"}}}".toByteArray()
    private fun cand(path: String, bytes: ByteArray) = BeatCandidate(path.split('/'), bytes.size.toLong()) { bytes }

    @Test
    fun findsTheChordsFileByContentAndSpellsItByTheKeyFile() {
        val choice = ChordsFileChoice.choose(listOf(cand("beat_grid.json", beats), cand("whatever.json", chords), cand("key_analysis.json", key)))
        assertEquals("whatever.json", choice.name)
        assertEquals("G Am".split(' ').size, choice.result!!.chords.size)
        assertEquals("F major", choice.result!!.key)
        assertEquals("2 chords · key F major", choice.result!!.summary)
        assertTrue(choice.source!!.key != null)
        // read again after the copy with the song's length: the scan kept the bytes
        assertEquals(1, ChordsFile.read(choice.source!!.chords, choice.source!!.key, null, 1.0, true).chords.size)
    }

    @Test
    fun theUsualNameWinsAndAScanIgnoresTheFilesOwnLength() {
        val short = "{\"audio\":{\"durationSeconds\":1},\"qualities\":[\"maj\"],\"chords\":[[0,2,7,0],[2,4,9,0]]}".toByteArray()
        val choice = ChordsFileChoice.choose(listOf(cand("a.json", chords), cand("chords.json", short)))
        assertEquals("chords.json", choice.name)
        assertEquals(2, choice.result!!.chords.size)
    }

    @Test
    fun nothingWhenThereIsNoChordsFileAndAWarningWhenItIsRefused() {
        assertNull(ChordsFileChoice.choose(listOf(cand("beats.json", beats), cand("key_analysis.json", key))).result)
        val bad = "{\"qualities\":[\"maj\"],\"chords\":[[1,2,7,0],[0,3,9,0]]}".toByteArray()
        val choice = ChordsFileChoice.choose(listOf(cand("chords.json", bad)))
        assertNull(choice.result)
        assertEquals(listOf("chords.json: That chords file has a mistake in it, so none of it was used. The song was added without it."), choice.warnings)
    }
}
