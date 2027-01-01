package dev.jssoriao.worshiphub.kit

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Ids, names, the import budget, the church scope, the library switch, and that a device song never reaches the network. */
class ImportGuardsTest {
    private lateinit var dir: File
    private lateinit var server: MockWebServer

    @Before
    fun start() {
        dir = Files.createTempDirectory("wh-guards").toFile()
        server = MockWebServer().also { it.start() }
    }

    @After
    fun stop() {
        server.shutdown()
        dir.deleteRecursively()
    }

    // DeviceId

    @Test
    fun aDeviceIdIsDevAnd24LowercaseAlphanumerics() {
        assertTrue(DeviceId.isValid("dev_" + "a1".repeat(12)))
        assertTrue(DeviceId.isValid(DeviceLibrary.ID_PREFIX + DeviceLibrary.randomId()))
        for (bad in listOf("", "dev_", "dev_" + "a".repeat(23), "dev_" + "a".repeat(25), "dev_" + "A".repeat(24), "dev_" + "a".repeat(23) + "é", "song_" + "a".repeat(24),
            "dev_../" + "a".repeat(18), "dev_" + "a".repeat(23) + "-", " dev_" + "a".repeat(24))) {
            assertFalse(bad, DeviceId.isValid(bad))
        }
        assertTrue(DeviceId.looksLikeDevice("dev_x"))
        assertFalse(DeviceId.looksLikeDevice("song_dev_x"))
    }

    // DisplayName

    @Test
    fun displayNamesAreCleaned() {
        assertEquals("abc", DisplayName.clean("a\u200Bb\u202Ec"))
        assertEquals("Untitled", DisplayName.clean(""))
        assertEquals("Stem 1", DisplayName.clean(" \u200B\t", "Stem 1"))
        assertEquals("a b c", DisplayName.clean("  a \n\t b\u00A0 c  "))
        // NFC: e + combining acute is one character
        assertEquals("\u00E9", DisplayName.clean("e\u0301"))
        assertEquals(100, DisplayName.clean("x".repeat(300)).length)
        // grapheme clusters are not cut: 100 family emoji are 100 clusters (more than 255 bytes: cut by bytes)
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val cut = DisplayName.clean(family.repeat(60))
        assertTrue(cut.toByteArray().size <= 255)
        // a zero-width joiner is a format character, so the family becomes three people, each a cluster; no half characters
        assertFalse(cut.contains('\uFFFD'))
        assertTrue(cut.codePoints().toArray().all { Character.isValidCodePoint(it) })
        assertTrue(DisplayName.clean("é".repeat(200)).toByteArray().size <= 255)
    }

    // ImportBudget

    @Test
    fun theBudgetRefusesTooMuchAndTooLittleSpace() {
        var free = 10_000L
        val b = ImportBudget(1000, 500, dir) { free }
        b.consume(400)
        b.consume(600)
        try {
            b.consume(1)
            fail("over the total")
        } catch (_: ApiError.Refused) {
        }
        free = 600
        try {
            ImportBudget(10_000, 500, dir) { free }.consume(101)
            fail("margin")
        } catch (e: ApiError.Refused) {
            assertEquals(ImportBudget.NO_SPACE, e.message)
        }
        ImportBudget(10_000, 500, dir) { free }.consume(100)
        // unknown free space refuses
        try {
            ImportBudget(10_000, 0, dir) { 0 }.consume(1)
            fail("unknown")
        } catch (_: ApiError.Refused) {
        }
    }

    @Test
    fun theBudgetDoesNotOverflow() {
        val b = ImportBudget(Long.MAX_VALUE, 0, dir) { Long.MAX_VALUE }
        b.consume(Long.MAX_VALUE - 1)
        try {
            b.consume(Long.MAX_VALUE)
            fail("overflow")
        } catch (_: ApiError.Refused) {
        }
        val d = ImportBudget(Long.MAX_VALUE, 0, dir) { Long.MAX_VALUE }
        d.declare(Long.MAX_VALUE)
        try {
            d.declare(Long.MAX_VALUE)
            fail("overflow")
        } catch (_: ApiError.Refused) {
        }
        // a negative size means unknown
        ImportBudget(10, 0, dir) { 100 }.declare(-1)
    }

    // ChurchScope

    @Test
    fun aScopeIsStaleAfterAnyMove() {
        val tracker = ScopeTracker()
        val a = tracker.advance("org_a")
        assertTrue(tracker.isCurrent(a))
        assertEquals("org_a", tracker.capture().churchId)
        val b = tracker.advance("org_b")
        assertFalse(tracker.isCurrent(a))
        assertTrue(tracker.isCurrent(b))
        // the same church again is a new scope: an answer asked before the move is dropped
        val again = tracker.advance("org_b")
        assertFalse(tracker.isCurrent(b))
        // church to device
        val device = tracker.advance(null)
        assertFalse(tracker.isCurrent(again))
        assertNull(device.churchId)
        assertTrue(tracker.isCurrent(device))
    }

    @Test
    fun aSlowAnswerOfChurchAIsNeverKeptAsChurchB() = runTest {
        val tracker = ScopeTracker()
        val kept = mutableMapOf<String?, String>()
        var shown: String? = null
        // what a loader does: capture, wait, check, keep under the captured church
        fun answer(scope: ChurchScope, text: String) {
            if (!tracker.isCurrent(scope)) return
            kept[scope.churchId] = text
            shown = text
        }
        val a = tracker.advance("org_a")
        val b = tracker.advance("org_b")
        answer(b, "B songs")
        answer(a, "A songs")
        assertEquals(mapOf<String?, String>("org_b" to "B songs"), kept)
        assertEquals("B songs", shown)
        val device = tracker.advance(null)
        answer(b, "B again")
        assertEquals(1, kept.size)
        assertTrue(tracker.isCurrent(device))
    }

    @Test
    fun concurrentSwitchesEndOnTheNewest() {
        val tracker = ScopeTracker()
        val threads = (1..8).map { n -> Thread { repeat(100) { tracker.advance("org_$n") } } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(800L, tracker.capture().generation)
    }

    // LibrarySwitch

    @Test
    fun theQuestionIsAskedOnlyAcrossLibraries() {
        val church = Library.Church("org_a")
        assertFalse(LibrarySwitch.needsConfirmation(null, Library.Device))
        assertFalse(LibrarySwitch.needsConfirmation(Library.Device, Library.Device))
        assertFalse(LibrarySwitch.needsConfirmation(church, Library.Church("org_a")))
        assertTrue(LibrarySwitch.needsConfirmation(Library.Device, church))
        assertTrue(LibrarySwitch.needsConfirmation(church, Library.Device))
        assertTrue(LibrarySwitch.needsConfirmation(church, Library.Church("org_b")))
    }

    @Test
    fun theSwitchWaitsIsKeptAndCancelChangesNothing() {
        val sw = LibrarySwitch<String>()
        assertTrue(sw.request(null, Library.Device, "", "now"))
        assertNull(sw.pending)
        assertFalse(sw.request(Library.Church("a"), Library.Device, "Song", "later"))
        assertEquals("Song", sw.pending!!.title)
        // the dialog going away must not lose the switch: confirm takes it once
        val taken = sw.confirm()
        assertEquals("later", taken!!.action)
        assertNull(sw.confirm())
        sw.request(Library.Church("a"), Library.Device, "Song", "x")
        sw.cancel()
        assertNull(sw.pending)
        assertNull(sw.confirm())
    }

    // Prefs

    @Test
    fun signOutKeepsDeviceSongPreferencesAndChartDisplaySettings() {
        val id = "dev_" + "a".repeat(24)
        assertTrue(SongPrefsRules.keepOnSignOut("key.$id"))
        assertTrue(SongPrefsRules.keepOnSignOut("tempo.$id"))
        assertTrue(SongPrefsRules.keepOnSignOut("chart.numbers"))
        assertTrue(SongPrefsRules.keepOnSignOut("chart.scale"))
        assertFalse(SongPrefsRules.keepOnSignOut("key.song_abc"))
        assertFalse(SongPrefsRules.keepOnSignOut("tempo.song_abc"))
        assertFalse(SongPrefsRules.keepOnSignOut("last.song"))
    }

    // Network

    private val hub get() = WorshipHub(server.url("/").toString().trimEnd('/'), MemoryTokenStore("token"))

    private fun devId() = "dev_" + "a".repeat(24)

    @Test
    fun aDeviceIdNeverMakesARequest() = runTest {
        val saved = SavedStore(File(dir, "saved"))
        val hub = hub
        for (id in listOf(devId(), "dev_", "dev_short", "dev_../x")) {
            try {
                hub.songFileUrl(id, "chart.pro")
                fail("url")
            } catch (_: ApiError.Refused) {
            }
            try {
                saved.refreshFile(hub, id, "chart.pro")
                fail("refresh")
            } catch (_: ApiError.Refused) {
            }
            try {
                hub.saveChart(id, "x")
                fail("save")
            } catch (_: ApiError.Refused) {
            }
            try {
                StemFiles(hub, File(dir, "stems")).file(SongStem("a.mp3", "a", "", false, "http://x/a.mp3", null), SongAudio(id, null, emptyList(), emptyList(), null, null, null, emptyList()))
                fail("stem")
            } catch (_: ApiError.Refused) {
            }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun cacheTouchAndRemoveIgnoreDeviceIds() {
        val files = StemFiles(hub, File(dir, "stems"))
        files.touch(devId())
        assertTrue(files.report().isEmpty())
        File(dir, "stems/${devId()}").mkdirs()
        files.remove(devId())
        assertTrue(File(dir, "stems/${devId()}").exists())
        SavedStore(File(dir, "saved")).removeSong(devId())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aChurchSongStillWorksThroughTheGuard() = runTest {
        server.enqueue(MockResponse().setBody("x").setHeader("ETag", "1"))
        assertNotNull(SavedStore(File(dir, "saved")).refreshFile(hub, "song_abc", "chart.pro"))
        assertEquals(1, server.requestCount)
    }

    // Remove All

    @Test
    fun removeAllOnTheChurchCacheNeverTouchesTheDeviceLibrary() {
        val library = DeviceLibrary(File(dir, "device"))
        val e = library.import(listOf(DeviceLibrary.Found("a.mp3", "") { "ID3x".byteInputStream() }), "Mine", ImportRules.Limits(freeMargin = 0))
        library.saveChart(e.id, "[C]x")
        val saved = SavedStore(File(dir, "saved"))
        saved.save("file/song_a/chart.pro", "x".toByteArray())
        val files = StemFiles(hub, File(dir, "stems"))
        files.touch("song_a")
        // what the Storage screen's Remove All and sign-out do
        saved.removeAll()
        files.removeAll()
        assertTrue(saved.songFiles().isEmpty())
        assertEquals(listOf(e.id), library.list().map { it.id })
        assertEquals("[C]x", library.chart(e.id))
        assertTrue(library.audio(e.id) != null)
    }
    @Test
    fun theDecimalImportLimitIsNamedInDecimalGigabytes() {
        val budget = ImportBudget(8_000_000_000L, 0, dir, free = { Long.MAX_VALUE })
        val e = try { budget.declare(8_000_000_001L); null } catch (e: ApiError.Refused) { e }
        assertEquals("This is too big (8 GB at most).", e?.message)
    }
}
