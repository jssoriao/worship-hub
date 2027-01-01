package dev.jssoriao.worshiphub.kit

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Storage: the 5 GB limit, what counts once, what Remove All and tidy never touch, and how songs are named and ordered. */
class StorageRulesTest {
    private lateinit var dir: File
    private val hub = WorshipHub("https://x.test", MemoryTokenStore("t"))

    @Before
    fun start() {
        dir = Files.createTempDirectory("wh").toFile()
    }

    @After
    fun stop() {
        dir.deleteRecursively()
    }

    private fun put(root: File, song: String, name: String, bytes: Int, tier: String = "standard") {
        File(root, "$song/$tier").mkdirs()
        File(root, "$song/$tier/$name").writeBytes(ByteArray(bytes) { 1 })
    }

    @Test
    fun theChurchDownloadLimitIsFiveDecimalGigabytes() {
        assertEquals(5_000_000_000L, StemFiles.LIMIT)
        assertFalse(StorageRules.overLimit(5_000_000_000L))
        assertTrue(StorageRules.overLimit(5_000_000_001L))
    }

    @Test
    fun usedAddsStemsAndSavedFiles() {
        assertEquals(350L, StorageRules.used(300, listOf(20, 30)))
        assertEquals(0L, StorageRules.used(0, emptyList()))
    }

    @Test
    fun churchNamesListEveryChurchThatKeepsASong() {
        val names = StorageRules.churchNames(mapOf("Beta" to listOf("s1", "s2"), "Alpha" to listOf("s1")))
        assertEquals(listOf("Alpha", "Beta"), names["s1"])
        assertEquals(listOf("Beta"), names["s2"])
        assertEquals(null, names["s3"])
    }

    @Test
    fun theSameTitleInTwoChurchesIsOrderedByChurch() {
        data class Row(val title: String, val churches: List<String>)
        val rows = listOf(Row("b song", listOf("Zed")), Row("A song", listOf("Zed")), Row("A song", listOf("Alpha")))
        val sorted = StorageRules.order(rows, { it.title }, { it.churches })
        assertEquals(listOf(listOf("Alpha"), listOf("Zed"), listOf("Zed")), sorted.map { it.churches })
        assertEquals(listOf("A song", "A song", "b song"), sorted.map { it.title })
    }

    @Test
    fun aDeviceSongNeverEntersTheStemFolder() = kotlinx.coroutines.test.runTest {
        val root = File(dir, "stems")
        val files = StemFiles(hub, root)
        val id = "dev_" + "a".repeat(24)
        val stem = SongStem("s", "Bass", "", false, "https://x.test/a.mp3", "ab12")
        val audio = SongAudio(id, "standard", emptyList(), listOf(stem), null, null, null, emptyList())
        val refused = runCatching { files.file(stem, audio) }.exceptionOrNull()
        assertTrue(refused is ApiError.Refused)
        assertFalse(File(root, id).exists())
        files.touch(id)
        files.remove(id)
        assertFalse(File(root, "used.json").exists())
    }

    @Test
    fun dedupeTidyAndRemoveAllLeaveTheDeviceLibraryAlone() {
        val device = File(dir, "device-library/dev_" + "b".repeat(24)).apply { mkdirs() }
        File(device, "bass.mp3").writeBytes(ByteArray(50) { 1 })
        val stems = File(dir, "stems")
        put(stems, "c1", "a1b2-bass.mp3", 50)
        put(stems, "c2", "a1b2-bass.mp3", 50)
        val files = StemFiles(hub, stems)
        assertEquals(50L, files.dedupe())
        files.tidy(keep = emptySet())
        files.removeAll()
        assertTrue(File(device, "bass.mp3").exists())
    }

    @Test
    fun aSharedStemIsOneFileOnThePhoneAndRemovingOneSongKeepsIt() {
        val stems = File(dir, "stems")
        val files = StemFiles(hub, stems)
        put(stems, "c1", "a1b2-bass.mp3", 100)
        assertTrue(files.linkTwin(File(stems, "c2/standard/a1b2-bass.mp3")))
        // two folders, one file: the total and the limit see it once
        assertEquals(200L, files.report().sumOf { it.bytes })
        assertEquals(100L, files.total())
        files.remove("c1")
        assertEquals(100L, files.total())
        assertTrue(File(stems, "c2/standard/a1b2-bass.mp3").isFile)
        files.remove("c2")
        assertEquals(0L, files.total())
    }

    @Test
    fun theLimitTrimsOnlyAboveFiveGigabytes() {
        val stems = File(dir, "stems")
        val files = StemFiles(hub, stems)
        put(stems, "a", "x", 600)
        files.touch("a", 99)
        // a few hundred bytes is far under the default limit: nothing goes
        assertEquals(emptyList<String>(), files.tidy(keep = emptySet(), now = 100))
    }

    @Test
    fun aChurchSongThatCannotBeFetchedIsNotDownloaded() {
        val unreachable = listOf(ApiError.Offline, ApiError.Unreachable, ApiError.ChurchNotSynced)
        for (e in unreachable) {
            assertTrue(StorageRules.isNotDownloaded(e, onDevice = false))
            assertFalse(StorageRules.isNotDownloaded(e, onDevice = true))
        }
        // a real refusal is shown as it is
        assertFalse(StorageRules.isNotDownloaded(ApiError.Refused("This song has no stems yet."), onDevice = false))
        assertEquals("This song isn't downloaded yet. Connect once to open it.", StorageRules.NOT_DOWNLOADED)
    }

    @Test
    fun onlyAChurchSongNotDownloadedReopensWhenTheNetworkReturns() {
        assertTrue(StorageRules.reopensOnReturn(notDownloaded = true, onDevice = false))
        assertFalse(StorageRules.reopensOnReturn(notDownloaded = true, onDevice = true))
        assertFalse(StorageRules.reopensOnReturn(notDownloaded = false, onDevice = false))
    }
}
