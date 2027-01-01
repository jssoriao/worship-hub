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
        assertEquals("Untitled", entry.title)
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
    fun filesAreStoredUnderGeneratedNamesAndShownNamesAreClean() {
        val entry = library.import(listOf(found("a/B.mp3", "a"), found("A\\b.MP3", "a"), found("x<y>\u202E.mp3")), "X")
        assertEquals(listOf("01.mp3", "02.MP3".lowercase(), "03.mp3"), entry.stems.map { it.file })
        assertEquals(listOf("B", "b", "x y"), entry.stems.map { it.name })
        assertTrue(File(dir, "library/${entry.id}/stems/01.mp3").isFile)
    }

    @Test
    fun cleanupEmptiesStagingAndTrashAndStaleHalfFolders() {
        val good = library.importFiles(listOf(file("x/A.mp3")), "Good")
        File(dir, "library/.staging/abc/stems").mkdirs()
        File(dir, "library/.staging/abc/stems/a.mp3").writeText("x")
        File(dir, "library/.trash/def").mkdirs()
        // an import that died: a song folder with no song.json
        val fresh = File(dir, "library/dev_${"a".repeat(24)}/stems").apply { mkdirs() }.parentFile
        val stale = File(dir, "library/dev_${"b".repeat(24)}/stems").apply { mkdirs() }.parentFile
        // a folder whose song.json is damaged is never swept, however old
        val damaged = File(dir, "library/dev_${"c".repeat(24)}").apply { mkdirs() }
        File(damaged, "song.json").writeText("{")
        val other = File(dir, "other/keep.txt").apply { parentFile.mkdirs(); writeText("x") }
        val now = System.currentTimeMillis()
        stale.setLastModified(now - 2 * 3600_000L)
        damaged.setLastModified(now - 5 * 3600_000L)
        library.cleanup(now)
        assertFalse(File(dir, "library/.staging").exists())
        assertFalse(File(dir, "library/.trash").exists())
        // under an hour old: left (it may be an import in progress); over an hour: swept
        assertTrue(fresh.exists())
        assertFalse(stale.exists())
        assertTrue(damaged.exists())
        // only a folder with a song.json that does not open is a broken row; one with none is litter
        assertEquals(listOf("dev_${"c".repeat(24)}"), library.broken().map { it.id })
        assertEquals(listOf(good.id), library.list().map { it.id })
        assertTrue(library.audio(good.id) != null)
        assertTrue(other.exists())
    }
    @Test
    fun theFolderIsTheIdentity() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "One")
        // a folder copied under another valid id is not the song it claims to be
        val other = "dev_" + "b".repeat(24)
        File(dir, "library/${e.id}").copyRecursively(File(dir, "library/$other"))
        assertEquals(listOf(e.id), library.list().map { it.id })
        assertEquals(listOf(other), library.broken().map { it.id })
        assertTrue(library.broken().single().bytes > 0)
        // names that are not ids are ignored: not songs, not broken rows
        File(dir, "library/dev_short/stems").mkdirs()
        File(dir, "library/dev_${"A".repeat(24)}").mkdirs()
        File(dir, "library/${DeviceLibrary.STAGING}").mkdirs()
        assertEquals(listOf(other), library.broken().map { it.id })
        library.remove(other)
        assertTrue(library.broken().isEmpty())
        library.remove("dev_short")
        assertTrue(File(dir, "library/dev_short").exists())
    }

    @Test
    fun aNewerOrOlderSongFile() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "One")
        val f = File(dir, "library/${e.id}/song.json")
        val text = f.readText()
        assertTrue(text.contains("\"schemaVersion\":2"))
        assertTrue(text.contains("\"added\":"))
        // a newer file is never read: a broken row, and never rewritten
        val newer = text.replace("\"schemaVersion\":2", "\"schemaVersion\":3")
        f.writeText(newer)
        assertNull(library.entry(e.id))
        assertEquals(listOf(e.id), library.broken().map { it.id })
        refused { library.rename(e.id, "x") ; throw ApiError.Refused("x") }
        assertEquals(newer, f.readText())
        // version 1 (addedAt, no version) is read
        f.writeText("""{"id":"${e.id}","title":"Old","addedAt":1234,"stems":[{"file":"01.mp3","name":"A","group":"","mix":false}]}""")
        val old = library.entry(e.id)!!
        assertEquals(1234L, old.added)
        assertNull(old.addedAt)
        library.rename(e.id, "Renamed")
        assertTrue(f.readText().contains("\"added\":1234"))
        assertFalse(f.readText().contains("addedAt\":1"))
        assertFalse(f.readText().contains("addedAt"))
    }

    @Test
    fun aMissingStemMakesTheSongChartOnly() {
        val e = library.importFiles(listOf(file("x/A.mp3"), file("x/B.mp3")), "One")
        library.saveChart(e.id, "[G]x")
        assertTrue(library.entry(e.id)!!.song.hasStems)
        File(dir, "library/${e.id}/stems/02.mp3").delete()
        val now = library.list().single()
        assertTrue(now.missing)
        assertFalse(now.song.hasStems)
        // never a partial mix
        assertNull(library.audio(e.id))
        assertEquals("[G]x", library.chart(e.id))
    }

    @Test
    fun removeGoesThroughTheTrashAndLeavesNothing() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "One")
        library.remove(e.id)
        assertFalse(File(dir, "library/${e.id}").exists())
        assertTrue(File(dir, "library").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aFailedImportLeavesNoStagingFolder() {
        refused { library.import(listOf(found("ok.mp3"), found("bad.wav", bytes = "not a wav")), "X") }
        assertTrue(File(dir, "library").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun theFreeSpaceMarginHoldsWhileCopying() {
        val bytes = "ID3" + "x".repeat(200_000)
        // plenty of room at first, then the device fills while the file is copied
        var free = 1_000_000L
        val limits = ImportRules.Limits(freeMargin = 900_000, freeSpace = { free.also { free -= 50_000 } })
        refused { library.import(listOf(DeviceLibrary.Found("a.mp3", "") { bytes.byteInputStream() }), "X", limits) }
        assertTrue(File(dir, "library").listFiles().orEmpty().isEmpty())
        // unknown space refuses
        refused { library.import(listOf(found("a.mp3")), "X", ImportRules.Limits(freeSpace = { 0 })) }
    }

    @Test
    fun factsAreTrimmedCappedAndTheKeyChecked() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "First")
        val long = "x".repeat(300)
        val u = library.updateFacts(e.id, "  New  ", "  Ann  ", "Ab")
        assertEquals(Triple("New", "Ann", "Ab"), Triple(u.title, u.artist, u.key))
        val c = library.updateFacts(e.id, long, long, "f#m")
        assertEquals(100, c.title.length)
        assertEquals(100, c.artist!!.length)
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
        library.saveChart(e.id, "a".repeat(524288))
        refused("This chart is too long.") { library.saveChart(e.id, "a".repeat(524289)) }
        // the refused save left the stored chart as it was
        assertEquals(524288, library.chart(e.id)!!.length)
        // bytes count, not characters
        refused { library.saveChart(e.id, "é".repeat(262145)) }
        assertTrue(File(dir, "library/${e.id}").listFiles()!!.none { it.name.endsWith(".tmp") })
        library.saveChart(e.id, "")
        assertNull(library.chart(e.id))
    }

    @Test
    fun beatsAreSavedReadAndCleared() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "First")
        assertNull(library.beats(e.id))
        val grid = BeatGrid.Grid(listOf(250L, 750, 1250, 1750, 2250, 2750), listOf(0, 4))
        library.saveBeats(e.id, 120.0, 4, grid)
        // the beats live in song.json (no beats.json)
        val saved = File(dir, "library/${e.id}/song.json").readText()
        assertTrue(saved, saved.contains(""""beats":[250,750,1250,1750,2250,2750],"downbeats":[0,4]"""))
        assertTrue(saved.contains("\"schemaVersion\":2"))
        assertFalse(File(dir, "library/${e.id}/beats.json").exists())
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
    fun badBeatsAreRefusedAndDamagedBeatsInSongJsonAreIgnored() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "First")
        refused { library.saveBeats(e.id, 10.0, 4, BeatGrid.Grid(listOf(0), listOf(0))) }
        refused { library.saveBeats(e.id, 120.0, 4, BeatGrid.Grid(emptyList(), emptyList())) }
        refused { library.saveBeats("dev_gone", 120.0, 4, BeatGrid.Grid(listOf(0), listOf(0))) }
        assertNull(library.entry(e.id)!!.beats)
        val f = File(dir, "library/${e.id}/song.json")
        val good = f.readText()
        for (bad in listOf("[5,1],\"downbeats\":[0]", "[1],\"downbeats\":[3]", "[],\"downbeats\":[]")) {
            f.writeText(good.dropLast(1) + ""","bpm":120.0,"meter":4,"beats":""" + bad + "}")
            assertNull(bad, library.beats(e.id))
            assertTrue(library.audio(e.id)!!.beats.isEmpty())
            // the song itself still opens
            assertEquals("First", library.entry(e.id)!!.title)
        }
    }
    @Test
    fun aVersionOneSongWithBeatsJsonIsReadAndRewrittenAsVersionTwo() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "First")
        val folder = File(dir, "library/${e.id}")
        File(folder, "song.json").writeText("""{"id":"${e.id}","title":"Old","addedAt":1234,"bpm":120.0,"meter":4,"stems":[{"file":"01.mp3","name":"A","group":"","mix":false}]}""")
        File(folder, "beats.json").writeText("""{"bpm":120,"meter":4,"beats":[250,750],"downbeats":[0]}""")
        val read = library.entry(e.id)!!
        assertEquals(1234L, read.added)
        assertEquals(listOf(250L, 750L), read.beats)
        val text = File(folder, "song.json").readText()
        assertTrue(text, text.contains("\"schemaVersion\":2") && text.contains("\"added\":1234") && !text.contains("addedAt\":1"))
        assertFalse(File(folder, "beats.json").exists())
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
    @Test
    fun aChartOnlySongTakesItsKeyFromTheChart() {
        val keyed = library.createChartOnly("Keyed", "{title: X}\n{key: A}\n[A]Made up")
        assertEquals("A", library.entry(keyed.id)?.key)
        assertNull(library.entry(library.createChartOnly("Plain", "[C]Made up").id)?.key)
    }
    private val beatText = "{\"schemaVersion\":1,\"summary\":{\"displayBpm\":100,\"meter\":{\"numerator\":3}},\"beats\":[[0.5,1],[1.1,0],[1.7,0],[2.3,1],[2.9,0]]}"

    @Test
    fun aFolderWithABeatFileNextToTheStemsGivesTheSongItsBeats() {
        file("song/Bass.mp3")
        File(dir, "song/beats.json").writeText(beatText)
        File(dir, "song/notes.txt").writeText("x")
        val scan = DeviceLibrary.scanFolder(File(dir, "song"))
        assertEquals("100 bpm · 3/4 · 5 beats", scan.summary.beat?.summary)
        // the beat file is not audio and not "left out"; the other file is
        assertEquals(1, scan.skipped)
        val entry = library.importFolder(File(dir, "song"), "Song")
        assertEquals(listOf(500L, 1100, 1700, 2300, 2900), library.entry(entry.id)!!.beats)
        assertEquals(listOf(0, 3), library.entry(entry.id)!!.downbeats)
        assertEquals(3, library.entry(entry.id)!!.meter)
        assertTrue(library.audio(entry.id)!!.beats.isNotEmpty())
        // the beat file itself is not kept beside the song: the beats are in song.json
        assertFalse(File(dir, "library/${entry.id}").walkTopDown().any { it.name == "beats.json" })
        // in a `stems` folder too; a link or a hidden file never
        file("two/stems/Bass.mp3")
        File(dir, "two/stems/beat.json").writeText(beatText)
        assertEquals(5, DeviceLibrary.scanFolder(File(dir, "two")).summary.beat?.grid?.beats?.size)
        file("three/Bass.mp3")
        File(dir, "three/.beats.json").writeText(beatText)
        assertNull(DeviceLibrary.scanFolder(File(dir, "three")).summary.beat)
    }

    @Test
    fun beatsSavedFromABeatFileReplaceAndRemoveAndAnOldToolsBeatsStillLoad() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "First")
        // beats the removed hand-made tools saved (2 to 12 beats a bar, any tempo from 30 to 300) keep working
        val folder = File(dir, "library/${e.id}")
        val good = File(folder, "song.json").readText()
        File(folder, "song.json").writeText(good.dropLast(1) + ""","bpm":92.5,"meter":6,"beats":[0,650,1300,1950],"downbeats":[0]}""")
        assertEquals(listOf(0L, 650, 1300, 1950), library.beats(e.id)!!.grid.beats)
        assertEquals(6, library.beats(e.id)!!.meter)
        assertTrue(library.audio(e.id)!!.beats.isNotEmpty())
        // a beat file's beats replace them, in one checked write
        val result = dev.jssoriao.worshiphub.music.BeatFile.read(beatText.toByteArray())
        library.saveBeats(e.id, result.bpm, result.meter, result.grid)
        assertEquals(result.grid.beats, library.entry(e.id)!!.beats)
        assertEquals(3, library.entry(e.id)!!.meter)
        assertTrue(folder.list().orEmpty().none { it.endsWith(".tmp") })
        // and Remove Beat takes them away again
        library.clearBeats(e.id)
        assertNull(library.beats(e.id))
    }
}
