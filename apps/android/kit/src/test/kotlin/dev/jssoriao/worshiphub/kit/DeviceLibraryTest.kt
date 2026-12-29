package dev.jssoriao.worshiphub.kit

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Songs on this device: a folder with groups in band order, picked files, no audio, rename, chart, remove. */
class DeviceLibraryTest {
    private lateinit var dir: File
    private lateinit var library: DeviceLibrary

    @Before
    fun start() {
        dir = Files.createTempDirectory("wh-device").toFile()
        library = DeviceLibrary(File(dir, "library"))
    }

    @After
    fun stop() {
        dir.deleteRecursively()
    }

    private fun file(path: String, text: String = path) = File(dir, path).apply {
        parentFile.mkdirs()
        writeText(text)
    }

    @Test
    fun importsAFolderWithGroupsInBandOrder() {
        file("song/Bass.mp3")
        file("song/guitar/guitar.mp3")
        file("song/guitar/Acoustic.m4a")
        file("song/Lead_Vocals.wav")
        file("song/notes.txt")
        file("song/.hidden.mp3")
        val entry = library.importFolder(File(dir, "song"), "  My Song ")
        assertTrue(entry.id.startsWith("dev_"))
        assertEquals("My Song", entry.title)
        assertTrue(entry.song.isOnDevice)
        assertTrue(entry.song.hasStems)
        val audio = library.audio(entry.id)!!
        // vocals, bass, then the guitar group: its combined stem before its part
        assertEquals(listOf("Lead Vocals", "Bass", "guitar", "Acoustic"), audio.stems.map { it.name })
        val guitar = audio.stems.first { it.name == "guitar" }
        assertTrue(guitar.mix)
        assertEquals("guitar", guitar.group)
        assertFalse(audio.stems.first { it.name == "Acoustic" }.mix)
        // the stems are copied: they stay when the original goes
        File(dir, "song").deleteRecursively()
        assertEquals("song/guitar/guitar.mp3", library.fileOf(entry.id, guitar).readText())
        assertTrue(audio.beats.isEmpty())
        assertNull(audio.tier)
    }

    @Test
    fun importsPickedFiles() {
        val entry = library.importFiles(listOf(file("a/Keys.flac"), file("b/Drums.mp3"), file("c/readme.md")), "")
        assertEquals("New Song", entry.title)
        assertEquals(listOf("Drums", "Keys"), library.audio(entry.id)!!.stems.map { it.name })
        assertEquals(listOf(entry.id), library.list().map { it.id })
    }

    @Test
    fun noAudioIsRefused() {
        file("empty/notes.txt")
        try {
            library.importFolder(File(dir, "empty"), "Nothing")
            fail("expected a refusal")
        } catch (e: ApiError.Refused) {
            assertEquals(DeviceLibrary.NO_AUDIO, e.message)
        }
        assertTrue(library.list().isEmpty())
    }

    @Test
    fun aFileNameCannotLeaveTheSongsFolder() {
        try {
            library.import(listOf(DeviceLibrary.Found("../../escape.mp3", "") { "x".byteInputStream() }), "Bad")
            fail("expected a refusal")
        } catch (_: IllegalArgumentException) {
        }
        assertFalse(File(dir, "escape.mp3").exists())
        assertTrue(library.list().isEmpty())
    }

    @Test
    fun renameChartAndRemove() {
        val entry = library.importFiles(listOf(file("x/Click.mp3")), "First")
        library.rename(entry.id, "Second")
        library.rename(entry.id, "   ")
        assertEquals("Second", library.entry(entry.id)!!.title)
        assertNull(library.chart(entry.id))
        library.saveChart(entry.id, "{title: Second}\n[G]Words")
        assertEquals("{title: Second}\n[G]Words", library.chart(entry.id))
        library.saveChart(entry.id, "  ")
        assertNull(library.chart(entry.id))
        assertTrue(library.size(entry.id) > 0)
        // only device songs can be removed this way
        library.remove("song_abc")
        library.remove(entry.id)
        assertTrue(library.list().isEmpty())
        assertNull(library.audio(entry.id))
    }
}
