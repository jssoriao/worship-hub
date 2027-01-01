package dev.jssoriao.worshiphub.kit

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** A beat file's beats past the end of the song are left out by the measured length of the copied stems, never by the file's own length. */
class BeatTrimTest {
    private lateinit var dir: File

    @Before
    fun start() {
        dir = Files.createTempDirectory("wh-trim").toFile()
    }

    @After
    fun stop() {
        dir.deleteRecursively()
    }

    // the file claims 1.0 s; 5 beats up to 2.9 s; downbeats at rows 0 and 3 (meter 3)
    private val beatText = "{\"schemaVersion\":1,\"audio\":{\"durationSeconds\":1.0},\"summary\":{\"displayBpm\":100,\"meter\":{\"numerator\":3}},\"beats\":[[0.5,1],[1.1,0],[1.7,0],[2.3,1],[2.9,0]]}"

    private fun folder(): File {
        val f = File(dir, "song")
        File(f, "Bass.mp3").apply { parentFile.mkdirs(); writeText(Audio.head("Bass.mp3") + "x") }
        File(f, "Keys.mp3").writeText(Audio.head("Keys.mp3") + "y")
        File(f, "beats.json").writeText(beatText)
        return f
    }

    @Test
    fun aScanNeverUsesTheFilesOwnDuration() {
        assertEquals(5, DeviceLibrary.scanFolder(folder()).summary.beat?.grid?.beats?.size)
    }

    @Test
    fun theImportTrimsByTheMeasuredLongestStem() {
        val library = DeviceLibrary(File(dir, "library"), measure = { if (it.name.startsWith("Bass")) 1.0 else 1.8 })
        val entry = library.importFolder(folder(), "Song")
        val saved = library.entry(entry.id)!!
        assertEquals(listOf(500L, 1100, 1700), saved.beats)
        assertEquals(listOf(0), saved.downbeats)
        assertEquals(1.8, library.songLength(entry.id)!!, 0.0001)
    }

    @Test
    fun withNothingToMeasureNothingIsTrimmed() {
        val library = DeviceLibrary(File(dir, "library"))
        val entry = library.importFolder(folder(), "Song")
        assertEquals(5, library.entry(entry.id)!!.beats?.size)
        assertNull(library.songLength(entry.id))
        // a stem that can't be measured leaves the beats whole
        val unreadable = DeviceLibrary(File(dir, "library2"), measure = { null })
        assertEquals(5, unreadable.entry(unreadable.importFolder(folder(), "Song").id)!!.beats?.size)
    }

    @Test
    fun aLengthThatFitsFewerThanTwoBeatsAddsTheSongWithoutBeats() {
        val library = DeviceLibrary(File(dir, "library"), measure = { 0.6 })
        val entry = library.importFolder(folder(), "Song")
        assertNotNull(library.entry(entry.id))
        assertNull(library.entry(entry.id)!!.beats)
    }
}
