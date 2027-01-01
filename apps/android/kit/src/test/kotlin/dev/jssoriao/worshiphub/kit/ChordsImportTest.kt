package dev.jssoriao.worshiphub.kit

import dev.jssoriao.worshiphub.music.ChordsFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A chords file beside the stems: found by content, spelled by the key file, cut at the measured length, kept as analysis.json. */
class ChordsImportTest {
    private lateinit var dir: File

    @Before
    fun start() {
        dir = Files.createTempDirectory("wh-chords").toFile()
    }

    @After
    fun stop() {
        dir.deleteRecursively()
    }

    private val chordsText = "{\"qualities\":[\"maj\",\"min\",\"7\"],\"chords\":[[0,2,7,0],[2,4,10,2],[4,6,9,1],[6,8,0,0]]}"
    private val keyText = "{\"summary\":{\"key\":{\"name\":\"F major\",\"pitchClass\":5,\"mode\":\"major\"}}}"

    private fun folder(withKey: Boolean = true): File {
        val f = File(dir, "song")
        File(f, "Bass.mp3").apply { parentFile.mkdirs(); writeText(Audio.head("Bass.mp3") + "x") }
        File(f, "chords.json").writeText(chordsText)
        if (withKey) File(f, "key_analysis.json").writeText(keyText)
        return f
    }

    @Test
    fun aFolderScanFindsTheChordsAndTheKeyFile() {
        val scan = DeviceLibrary.scanFolder(folder())
        assertEquals("4 chords · key F major", scan.summary.chords?.summary)
        // neither file is audio nor "left out"
        assertEquals(0, scan.skipped)
        assertEquals("chords.json", scan.chords.name)
    }

    @Test
    fun theImportKeepsTheChordsAsAnAnalysisBesideSongJson() {
        val library = DeviceLibrary(File(dir, "library"), measure = { 5.0 })
        val entry = library.importFolder(folder(), "Song")
        assertTrue(library.hasChords(entry.id))
        assertEquals("3 chords · key F major", library.chordsSummary(entry.id))
        val text = library.analysisText(entry.id)!!
        // flats for F major, cut at the measured 5 s (the chord at 6 s is left out)
        assertTrue(text, text.contains("\"Bb7\"") && !text.contains("\"C\",\"C\",\"C\""))
        assertTrue(File(dir, "library/${entry.id}/analysis.json").isFile)
    }

    @Test
    fun withNoKeyFileTheChartsKeySpellsTheChords() {
        val zip = File(dir, "chart.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            fun add(name: String, text: String) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
            add("Song/Bass.mp3", Audio.head("Bass.mp3") + "x")
            add("Song/chart.pro", "{key: F}\n[F]Words")
            add("Song/chords.json", chordsText)
        }
        val library = DeviceLibrary(File(dir, "library"))
        val entry = library.importZip(zip, "Song")
        assertEquals("F", library.entry(entry.id)!!.key)
        assertTrue(library.analysisText(entry.id)!!.contains("\"Bb7\""))
        assertEquals("4 chords · key F", library.chordsSummary(entry.id))
    }

    @Test
    fun aRefusedChordsFileAddsTheSongWithoutChords() {
        val f = folder()
        File(f, "chords.json").writeText("{\"qualities\":[\"maj\"],\"chords\":[[1,2,7,0],[0,3,9,0]]}")
        val scan = DeviceLibrary.scanFolder(f)
        assertNull(scan.summary.chords)
        assertEquals(1, scan.summary.warnings.size)
        val library = DeviceLibrary(File(dir, "library"))
        val entry = library.importFolder(f, "Song")
        assertFalse(library.hasChords(entry.id))
    }

    @Test
    fun savingReplacingAndRemovingChordsAndTheBeatsFollowTheSong() {
        val library = DeviceLibrary(File(dir, "library"))
        val entry = library.importFolder(folder(withKey = false), "Song")
        val again = ChordsFile.read(chordsText.toByteArray(), songKey = "F")
        library.saveChords(entry.id, again)
        assertTrue(library.hasChords(entry.id))
        // beats added later show up in the analysis as it is read
        library.saveBeats(entry.id, 120.0, 4, dev.jssoriao.worshiphub.music.BeatGrid.Grid(listOf(0L, 500, 1000, 1500), listOf(0)))
        assertTrue(library.analysisText(entry.id)!!.contains("\"beats\":[[0,1],[500,2],[1000,3],[1500,4]]"))
        library.removeChords(entry.id)
        assertFalse(library.hasChords(entry.id))
        assertNull(library.analysisText(entry.id))
        assertNull(library.chordsSummary(entry.id))
    }

    @Test
    fun aZipWithChordsAndAKeyFileIsScannedAndImported() {
        val zip = File(dir, "song.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            fun add(name: String, text: String) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
            add("Song/Bass.mp3", Audio.head("Bass.mp3") + "x")
            add("Song/stems/chords.json", chordsText)
            add("Song/key_analysis.json", keyText)
        }
        val library = DeviceLibrary(File(dir, "library"))
        assertEquals("4 chords · key F major", library.scanZip(zip).chords?.summary)
        val entry = library.importZip(zip, "Song")
        assertEquals("4 chords · key F major", library.chordsSummary(entry.id))
    }
}
