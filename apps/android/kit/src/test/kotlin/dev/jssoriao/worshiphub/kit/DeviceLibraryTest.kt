package dev.jssoriao.worshiphub.kit

import dev.jssoriao.worshiphub.music.BeatGrid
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
        writeText(Audio.head(path) + text)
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
        assertEquals(Audio.head("a.mp3") + "song/guitar/guitar.mp3", library.fileOf(entry.id, guitar).readText())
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
        // a name with a ".." part is refused, nothing is written
        refused { library.import(listOf(DeviceLibrary.Found("../../escape.mp3", "") { (Audio.head("a.mp3") + "x").byteInputStream() }), "Bad") }
        assertFalse(File(dir, "escape.mp3").exists())
        assertTrue(library.list().isEmpty())
        assertTrue(File(dir, "library").listFiles().orEmpty().isEmpty())
        // a stem recorded with a path out of the folder is never opened
        val entry = library.importFiles(listOf(file("x/A.mp3")), "Ok")
        try {
            library.fileOf(entry.id, SongStem("../../song.json", "x", "", false, "", null))
            fail("expected a refusal")
        } catch (_: IllegalArgumentException) {
        }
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

    private fun found(file: String, group: String = "", bytes: String = Audio.head(file) + "x") = DeviceLibrary.Found(file, group) { bytes.byteInputStream() }

    private fun refused(message: String? = null, run: () -> Unit) {
        try {
            run()
            fail("expected a refusal")
        } catch (e: ApiError.Refused) {
            if (message != null) assertEquals(message, e.message)
        }
    }

    @Test
    fun aFileThatIsNotWhatItsNameSaysIsRefusedAndLeavesNothing() {
        refused { library.import(listOf(found("ok.mp3"), found("bad.wav", bytes = "not a wav")), "X") }
        assertTrue(library.list().isEmpty())
        assertTrue(File(dir, "library").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun limitsAreChecked() {
        val small = ImportRules.Limits(maxStems = 2, maxFileBytes = 20, maxTotalBytes = 30)
        refused { library.import(listOf(found("a.mp3"), found("b.mp3"), found("c.mp3")), "X", small) }
        refused { library.import(listOf(found("a.mp3", bytes = "ID3" + "x".repeat(30))), "X", small) }
        refused { library.import(listOf(found("a.mp3", bytes = "ID3" + "x".repeat(15)), found("b.mp3", bytes = "ID3" + "x".repeat(15))), "X", small) }
        refused { library.import(listOf(DeviceLibrary.Found("a.mp3", "", size = 31) { "ID3".byteInputStream() }), "X", small) }
        assertTrue(File(dir, "library").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun namesAreCleanedAndKeptApart() {
        val entry = library.import(listOf(found("a/B.mp3", "a"), found("A\\b.MP3", "a"), found("x<y>.mp3")), "X")
        assertEquals(listOf("B.mp3", "b 2.MP3", "x_y_.mp3"), entry.stems.map { it.file.substringAfterLast('/') })
    }

    @Test
    fun cleanupRemovesHalfWrittenSongsOnly() {
        val good = library.importFiles(listOf(file("x/A.mp3")), "Good")
        val half = File(dir, "library/dev_halfdone/stems").apply { mkdirs() }
        File(half, "a.mp3").writeText("x")
        val other = File(dir, "other/keep.txt").apply { parentFile.mkdirs(); writeText("x") }
        library.cleanup()
        assertFalse(half.exists())
        assertEquals(listOf(good.id), library.list().map { it.id })
        assertTrue(library.audio(good.id) != null)
        assertTrue(other.exists())
    }

    @Test
    fun factsAreTrimmedCappedAndTheKeyChecked() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "First")
        val long = "x".repeat(300)
        val u = library.updateFacts(e.id, "  New  ", "  Ann  ", "Ab")
        assertEquals(Triple("New", "Ann", "Ab"), Triple(u.title, u.artist, u.key))
        val c = library.updateFacts(e.id, long, long, "f#m")
        assertEquals(200, c.title.length)
        assertEquals(200, c.artist!!.length)
        assertEquals("F#m", c.key)
        val n = library.updateFacts(e.id, "T", "  ", "not a key")
        assertNull(n.artist)
        assertNull(n.key)
        assertNull(library.updateFacts(e.id, "T", null, "  ").key)
        refused { library.updateFacts(e.id, "   ", null, null) }
        refused { library.updateFacts("dev_gone", "T", null, null) }
        assertEquals("T", library.entry(e.id)!!.title)
    }

    @Test
    fun chartSizeIsCappedAndSavedAtomically() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "First")
        library.saveChart(e.id, "a".repeat(204800))
        refused("This chart is too long.") { library.saveChart(e.id, "a".repeat(204801)) }
        // the refused save left the stored chart as it was
        assertEquals(204800, library.chart(e.id)!!.length)
        // bytes count, not characters
        refused { library.saveChart(e.id, "é".repeat(102401)) }
        assertTrue(File(dir, "library/${e.id}").listFiles()!!.none { it.name.endsWith(".tmp") })
        library.saveChart(e.id, "")
        assertNull(library.chart(e.id))
    }

    @Test
    fun beatsAreSavedReadAndCleared() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "First")
        assertNull(library.beats(e.id))
        val grid = BeatGrid.steady(120.0, 4, 250, 3000)
        library.saveBeats(e.id, 120.0, 4, grid)
        val saved = File(dir, "library/${e.id}/beats.json").readText()
        assertEquals("""{"bpm":120.0,"meter":4,"beats":[250,750,1250,1750,2250,2750],"downbeats":[0,4]}""", saved)
        assertEquals(120.0, library.entry(e.id)!!.bpm!!, 0.0)
        assertEquals(4, library.entry(e.id)!!.meter)
        val audio = library.audio(e.id)!!
        assertEquals(listOf(0.25, 0.75, 1.25, 1.75, 2.25, 2.75), audio.beats.map { it.time })
        assertEquals(listOf(true, false, false, false, true, false), audio.beats.map { it.downbeat })
        assertEquals(120.0, audio.bpm!!, 0.0)
        library.clearBeats(e.id)
        assertFalse(File(dir, "library/${e.id}/beats.json").exists())
        assertTrue(library.audio(e.id)!!.beats.isEmpty())
        assertNull(library.entry(e.id)!!.bpm)
        assertNull(library.entry(e.id)!!.meter)
    }

    @Test
    fun badBeatsAreRefusedAndADamagedFileIsIgnored() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "First")
        refused { library.saveBeats(e.id, 10.0, 4, BeatGrid.Grid(listOf(0), listOf(0))) }
        refused { library.saveBeats(e.id, 120.0, 4, BeatGrid.Grid(emptyList(), emptyList())) }
        refused { library.saveBeats("dev_gone", 120.0, 4, BeatGrid.Grid(listOf(0), listOf(0))) }
        assertFalse(File(dir, "library/${e.id}/beats.json").exists())
        val f = File(dir, "library/${e.id}/beats.json")
        for (bad in listOf("{", """{"bpm":120,"meter":4,"beats":[5,1],"downbeats":[0]}""", """{"bpm":120,"meter":4,"beats":[1],"downbeats":[3]}""", """{"bpm":5,"meter":4,"beats":[1],"downbeats":[0]}""", """{"bpm":120,"meter":4,"beats":[],"downbeats":[]}""")) {
            f.writeText(bad)
            assertNull(bad, library.beats(e.id))
            assertTrue(library.audio(e.id)!!.beats.isEmpty())
        }
    }

    @Test
    fun aSongIdCannotPointOutsideTheLibrary() {
        try {
            library.chart("../x")
            fail("expected a refusal")
        } catch (_: IllegalArgumentException) {
        }
        assertNull(library.entry("../x"))
        library.remove("dev_/../../x")
    }
}
