package dev.jssoriao.worshiphub.kit

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Saved song files with their ETag, the stems manifest, and stems on the device (tidied by idle days and size). */
class OfflineTest {
    private lateinit var server: MockWebServer
    private lateinit var hub: WorshipHub
    private lateinit var dir: File

    @Before
    fun start() {
        server = MockWebServer().apply { start() }
        hub = WorshipHub(server.url("/").toString().trimEnd('/'), MemoryTokenStore("t"))
        dir = Files.createTempDirectory("wh").toFile()
    }

    @After
    fun stop() {
        server.shutdown()
        dir.deleteRecursively()
    }

    @Test
    fun aSongFileIsAskedForWithItsETag() = runTest {
        val saved = SavedStore(File(dir, "saved"))
        server.enqueue(MockResponse().setBody("{title: A}").setHeader("Content-Type", "text/plain").setHeader("ETag", "\"one\""))
        assertEquals("{title: A}", saved.refreshFile(hub, "song_1", "chart.pro")!!.decodeToString())
        assertEquals("/api/songs/song_1/chart.pro", server.takeRequest().path)
        server.enqueue(MockResponse().setResponseCode(304))
        assertEquals("{title: A}", saved.refreshFile(hub, "song_1", "chart.pro")!!.decodeToString())
        assertEquals("\"one\"", server.takeRequest().getHeader("If-None-Match"))
        assertEquals(listOf("chart.pro"), saved.songFiles()["song_1"]!!.map { it.path })
        // gone on the server: gone here
        server.enqueue(MockResponse().setResponseCode(404).setHeader("Content-Type", "text/plain").setBody("Not Found"))
        assertNull(saved.refreshFile(hub, "song_1", "chart.pro"))
        assertNull(saved.file("song_1", "chart.pro"))
    }

    private val manifest = """{"stems":[
        {"file":"Bass.mp3","v":{"standard":"aaaaaaaa11","saver":"bbbbbbbb22"}},
        {"file":"drums/kick.mp3","group":"drums","name":"Kick"},
        {"file":"drums/drums.mp3","group":"drums","mix":true,"name":"Drums"},
        {"file":"Lead_Vocals.mp3"}],
      "tiers":[{"id":"standard","bytes":1000},{"id":"saver","bytes":500},{"id":"original"}],
      "music":{"key":"G","bpm":72,"meter":4,"beats":[0,500,1000],"downbeats":[0]}}"""

    @Test
    fun readsAManifest() {
        val audio = SongAudio.read(manifest.toByteArray(), "song_1", "https://example.test", "saver")
        assertEquals("saver", audio.tier)
        assertEquals(500L, audio.bytes)
        // vocals, then drums (the combined stem before its part), then bass
        assertEquals(listOf("Lead Vocals", "Drums", "Kick", "Bass"), audio.stems.map { it.name })
        val bass = audio.stems.last()
        assertEquals("https://example.test/api/songs/song_1/stems/saver/Bass.mp3?v=bbbbbbbb22", bass.url)
        assertEquals("bbbbbbbb22", bass.version)
        assertEquals(listOf(ClickBeat(0.0, true), ClickBeat(0.5, false), ClickBeat(1.0, false)), audio.beats)
        assertEquals(72.0, audio.bpm)
        // the original sits beside the manifest; a quality the song lacks falls back to standard
        assertEquals("https://example.test/api/songs/song_1/stems/Bass.mp3", SongAudio.read(manifest.toByteArray(), "song_1", "https://example.test", "original").stems.last().url)
        assertEquals("standard", SongAudio.read(manifest.toByteArray(), "song_1", "https://example.test", "high").tier)
    }

    @Test
    fun stemsDownloadOnceAndAreTidied() = runTest {
        val files = StemFiles(hub, File(dir, "stems"))
        val audio = SongAudio.read(manifest.toByteArray(), "song_1", server.url("/").toString().trimEnd('/'), "standard")
        val bass = audio.stems.last()
        server.enqueue(MockResponse().setBody("bass-bytes"))
        val file = files.file(bass, audio)
        assertArrayEquals("bass-bytes".toByteArray(), file.readBytes())
        assertTrue(server.takeRequest().path!!.endsWith("standard/Bass.mp3?v=aaaaaaaa11"))
        // already on the device: no download
        assertEquals(file, files.file(bass, audio))
        assertEquals(1, server.requestCount)

        val day = 86_400_000L
        val now = 100 * day
        files.touch("song_1", now - 6 * day)
        File(dir, "stems/song_2/standard").mkdirs()
        File(dir, "stems/song_2/standard/x").writeBytes(ByteArray(600))
        files.touch("song_2", now - 1 * day)
        File(dir, "stems/song_3/standard").mkdirs()
        File(dir, "stems/song_3/standard/x").writeBytes(ByteArray(600))
        files.touch("song_3", now - 2 * day)
        // song_1 has not been played for 6 days; then song_3 (played less recently) goes to get under 1000 bytes
        assertEquals(listOf("song_1", "song_3"), files.tidy(keep = emptySet(), now = now, limit = 1_000))
        assertEquals(listOf("song_2"), files.report().map { it.songId })
    }

    private fun put(song: String, name: String, bytes: Int, fill: Byte = 0, tier: String = "standard") {
        File(dir, "stems/$song/$tier").mkdirs()
        File(dir, "stems/$song/$tier/$name").writeBytes(ByteArray(bytes) { fill })
    }
    @Test
    fun aStemTwoSongsShareIsOnThePhoneOnce() {
        val files = StemFiles(hub, File(dir, "stems"))
        // the same song saved by two churches, before stems were linked: two copies
        put("church1", "a1b2-bass.mp3", 100)
        put("church2", "a1b2-bass.mp3", 100)
        assertEquals(200L, files.report().sumOf { it.bytes })
        assertEquals(100L, files.dedupe())
        assertEquals(100L, files.total())
        // both songs still have their stem; removing one leaves the other's file
        assertEquals(listOf(100L, 100L), files.report().map { it.bytes })
        files.remove("church1")
        assertEquals(listOf("church2"), files.report().map { it.songId })
        assertEquals(100L, files.total())
        // nothing left to join the second time
        assertEquals(0L, files.dedupe())
    }
    @Test
    fun differentFilesWithTheSameNameAreLeftAlone() {
        val files = StemFiles(hub, File(dir, "stems"))
        put("a", "bass.mp3", 100, fill = 0)
        put("b", "bass.mp3", 100, fill = 7)
        put("c", "bass.mp3", 50, fill = 0)
        assertEquals(0L, files.dedupe())
        assertEquals(250L, files.total())
    }
    @Test
    fun aStemAnotherSongHasIsLinkedNotDownloaded() {
        val files = StemFiles(hub, File(dir, "stems"))
        put("church1", "a1b2-bass.mp3", 100)
        val target = File(dir, "stems/church2/standard/a1b2-bass.mp3")
        assertTrue(files.linkTwin(target))
        assertTrue(target.isFile)
        assertEquals(100L, files.total())
        // another fingerprint is another file, and so is another quality: nothing to link
        assertEquals(false, files.linkTwin(File(dir, "stems/church2/standard/ffff-bass.mp3")))
        assertEquals(false, files.linkTwin(File(dir, "stems/church2/saver/a1b2-bass.mp3")))
    }
    @Test
    fun tidyCountsASharedStemOnce() {
        val files = StemFiles(hub, File(dir, "stems"))
        put("a", "a1b2-bass.mp3", 100)
        put("b", "a1b2-bass.mp3", 100)
        files.dedupe()
        files.touch("a", 98)
        files.touch("b", 99)
        // 100 bytes on the phone, so a 100-byte limit removes nothing (two copies would have removed "a")
        assertEquals(emptyList<String>(), files.tidy(keep = emptySet(), now = 100, limit = 100))
        // over the limit: the least played goes, then the other
        assertEquals(listOf("a", "b"), files.tidy(keep = emptySet(), now = 100, limit = 50))
    }
    @Test
    fun keptSongsStay() {
        val files = StemFiles(hub, File(dir, "stems"))
        File(dir, "stems/song_1/standard").mkdirs()
        File(dir, "stems/song_1/standard/x").writeBytes(ByteArray(10))
        files.touch("song_1", 0)
        assertEquals(emptyList<String>(), files.tidy(keep = setOf("song_1"), now = 30 * 86_400_000L))
    }
    @Test
    fun aDownloadCancelledByALibrarySwitchNeverLandsItsFile() {
        val files = StemFiles(hub, File(dir, "stems"))
        val audio = SongAudio.read(manifest.toByteArray(), "song_1", server.url("/").toString().trimEnd('/'), "standard")
        val bass = audio.stems.last()
        server.enqueue(MockResponse().setBody("x".repeat(2000)).throttleBody(100, 100, java.util.concurrent.TimeUnit.MILLISECONDS))
        kotlinx.coroutines.runBlocking {
            val job = launch(kotlinx.coroutines.Dispatchers.Default) { files.file(bass, audio) }
            Thread.sleep(300)
            // the blocking read cannot be interrupted: the job is only marked cancelled, the bytes keep arriving
            job.cancel()
            job.join()
        }
        assertEquals(emptyList<String>(), File(dir, "stems").walkTopDown().filter { it.isFile && it.name != "used.json" }.map { it.name }.toList())
    }
    /** A download still running when its song (or everything) is removed never leaves a file behind. */
    private fun removedDuringDownload(remove: (StemFiles) -> Unit) {
        val files = StemFiles(hub, File(dir, "stems"))
        val audio = SongAudio.read(manifest.toByteArray(), "song_1", server.url("/").toString().trimEnd('/'), "standard")
        val bass = audio.stems.last()
        server.enqueue(MockResponse().setBody("x".repeat(4000)).throttleBody(100, 200, java.util.concurrent.TimeUnit.MILLISECONDS))
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val worker = Thread { try { kotlinx.coroutines.runBlocking { files.file(bass, audio) } } catch (e: Throwable) { failure.set(e) } }
        worker.start()
        Thread.sleep(400)
        remove(files)
        worker.join(10_000)
        assertTrue(failure.get() is kotlinx.coroutines.CancellationException || failure.get() is java.io.IOException || failure.get() is ApiError)
        assertEquals(emptyList<String>(), File(dir, "stems").walkTopDown().filter { it.isFile && it.name != "used.json" }.map { it.name }.toList())
    }
    @Test
    fun aDownloadOvertakenByRemovingTheSongLeavesNoFile() = removedDuringDownload { it.remove("song_1") }
    @Test
    fun aDownloadOvertakenByRemoveAllLeavesNoFile() = removedDuringDownload { it.removeAll() }
}
