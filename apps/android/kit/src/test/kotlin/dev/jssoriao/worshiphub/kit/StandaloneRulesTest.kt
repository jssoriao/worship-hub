package dev.jssoriao.worshiphub.kit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
/** Rules of the shared standalone section: fallback names, chart-only songs, delete order, folder scan, zip scan. */
class StandaloneRulesTest {
    private lateinit var dir: File
    private lateinit var library: DeviceLibrary
    @Before
    fun start() {
        dir = Files.createTempDirectory("wh-rules").toFile()
        library = DeviceLibrary(File(dir, "library"))
    }
    @After
    fun stop() {
        dir.deleteRecursively()
    }
    private fun file(path: String) = File(dir, path).apply {
        parentFile.mkdirs()
        writeText(Audio.head(path) + path)
    }
    @Test
    fun displayNameVectors() {
        assertEquals("abc", DisplayName.clean("a\u200Bb\u202Ec"))
        assertEquals("Untitled", DisplayName.clean(""))
        assertEquals("Untitled", DisplayName.clean(" \u200B "))
        assertEquals("a b", DisplayName.clean("  a \n\t b  "))
        assertEquals(100, DisplayName.clean("a".repeat(120)).length)
        assertTrue(DisplayName.clean("\uD83C\uDFB5".repeat(120)).toByteArray().size <= 255)
        assertEquals("", DisplayName.clean("", ""))
        assertEquals("Stem 1", DisplayName.clean("\u200B\u0007", "Stem 1"))
        assertEquals("Caf\u00E9", DisplayName.clean("Cafe\u0301"))
        assertTrue(DisplayName.clean("\u00E9".repeat(200)).toByteArray().size <= 255)
    }
    @Test
    fun anEmptyStemNameIsNumbered() {
        assertEquals("Stem 2", DeviceLibrary.stem("02.mp3", "\u200B.mp3", "").name)
    }
    @Test
    fun aChartOnlySongHasNoStemsAndAChart() {
        val e = library.createChartOnly("Made Up", "[C]x")
        assertTrue(e.stems.isEmpty())
        assertFalse(e.song.hasStems)
        assertEquals("[C]x", library.chart(e.id))
        assertNull(library.audio(e.id))
        assertEquals(listOf(e.id), library.list().map { it.id })
    }
    @Test
    fun deleteRenamesIntoTrashFirstThenEmpties() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "One")
        assertTrue(library.trashSong(e.id))
        assertNull(library.entry(e.id))
        assertTrue(File(dir, "library/.trash").list()!!.isNotEmpty())
        library.emptyTrash()
        assertFalse(File(dir, "library/.trash").exists())
    }
    @Test
    fun aFailedRenameLeavesTheSongWhereItWas() {
        val e = library.importFiles(listOf(file("x/A.mp3")), "One")
        val root = File(dir, "library")
        // a library folder that cannot be written to makes the move into .trash fail
        org.junit.Assume.assumeTrue(root.setWritable(false) && !File(root, "probe").mkdir())
        try {
            assertFalse(library.trashSong(e.id))
            library.emptyTrash()
        } finally {
            root.setWritable(true)
        }
        assertEquals("One", library.entry(e.id)?.song?.title)
        assertTrue(File(root, "${e.id}/song.json").isFile)
    }
    @Test
    fun aFolderScanSkipsHiddenAndOtherFilesAndSymlinks() {
        file("s/A.mp3")
        file("s/.hidden.mp3")
        File(dir, "s/notes.txt").writeText("x")
        val real = file("outside/B.mp3")
        Files.createSymbolicLink(File(dir, "s/link.mp3").toPath(), real.toPath())
        val scan = DeviceLibrary.scanFolder(File(dir, "s"))
        assertEquals(listOf("A.mp3"), scan.found.map { it.file })
        assertEquals(3, scan.skipped)
        assertEquals(1, scan.summary.stems)
    }
    @Test
    fun aZipScanCountsStemsGroupsAndBytes() {
        val zip = File(dir, "a.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z ->
            for (n in listOf("Song/guitar/guitar.mp3", "Song/guitar/lead.mp3", "Song/Bass.mp3", "Song/readme.txt")) {
                z.putNextEntry(java.util.zip.ZipEntry(n))
                z.write((Audio.head("a.mp3") + "x").toByteArray(Charsets.ISO_8859_1))
                z.closeEntry()
            }
        }
        val s = library.scanZip(zip)
        assertEquals(3, s.stems)
        assertEquals(1, s.groups)
        assertEquals(1, s.skipped)
        assertTrue(s.bytes > 0)
    }
}
