package dev.jssoriao.worshiphub.kit
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
/** Answers that arrive after Sign Out or a newer sign-in, and answers that are not from our Worker (a captive page). */
class StaleAnswerTest {
    private lateinit var server: MockWebServer
    @Volatile private var answer: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(200) }
    @Volatile private var during: () -> Unit = {}
    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                during()
                return answer(request)
            }
        }
        server.start()
    }
    @After
    fun stop() = server.shutdown()
    private fun hub(tokens: MemoryTokenStore, pending: PendingStore = MemoryPendingStore()) =
        WorshipHub(server.url("/").toString().trimEnd('/'), tokens, pending = pending)
    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun html(status: Int) = MockResponse().setResponseCode(status).setHeader("Content-Type", "text/html").setBody("<html>Wi-Fi login</html>")
    private suspend fun thrown(run: suspend () -> Unit): Throwable {
        try {
            run()
        } catch (e: Throwable) {
            return e
        }
        fail("should throw")
        throw IllegalStateException()
    }
    private val ended = json(401, """{"error":"unauthorized"}""")
    @Test
    fun aLateSessionEndAfterSignOutChangesNothingAndASignInSurvives() = runTest {
        val tokens = MemoryTokenStore("old")
        val api = hub(tokens)
        // Sign Out, then a new sign-in, while the old request is still on its way
        during = { api.takeSession(); tokens.save("new") }
        answer = { ended }
        listOf<suspend () -> Unit>({ api.songs() }, { api.services() }, { api.account() }, { api.setActiveChurch("org_b") }).forEach {
            tokens.save("old")
            val e = thrown(it)
            assertFalse("$e", e is ApiError.SignedOut)
            assertTrue("$e", e.isUnreachable)
        }
        during = {}
        assertEquals("new", run { tokens.save("new"); tokens.read() })
    }
    @Test
    fun aLateNullSessionAnswerDoesNotClearANewerSignIn() = runTest {
        val tokens = MemoryTokenStore("old")
        val api = hub(tokens)
        during = { api.takeSession(); tokens.save("new") }
        answer = { json(200, "null") }
        assertTrue(thrown { api.account() }.isUnreachable)
        assertEquals("new", tokens.read())
    }
    @Test
    fun aSessionEndOfTheCurrentSessionStillSignsOut() = runTest {
        val tokens = MemoryTokenStore("t")
        answer = { ended }
        assertTrue(thrown { hub(tokens).songs() } is ApiError.SignedOut)
        assertNull(tokens.read())
    }
    @Test
    fun aLateFileAnswerOfAnOldSessionDoesNotEndTheNewOne() = runTest {
        val tokens = MemoryTokenStore("old")
        val api = hub(tokens)
        val dir = kotlin.io.path.createTempDirectory("wh-stale").toFile()
        try {
            during = { api.takeSession(); tokens.save("new") }
            answer = { ended }
            val e = thrown { SavedStore(dir).refreshFile(api, "song_a", "chart.pro") }
            assertTrue("$e", e.isUnreachable && e !is ApiError.SignedOut)
            assertEquals("new", tokens.read())
        } finally {
            dir.deleteRecursively()
        }
    }
    @Test
    fun aRollbackAfterSignOutOrANewSignInWritesNoWish() {
        val pending = MemoryPendingStore(null)
        val tokens = MemoryTokenStore("old")
        val api = hub(tokens, pending)
        val session = api.sessionEpoch()
        api.wantChurch("org_a", session)
        assertEquals("org_a", pending.read())
        api.takeSession()
        assertNull(pending.read())
        // the overtaken switch answers late: its rollback must not bring the wish back
        api.wantChurch("org_a", session)
        assertNull(pending.read())
        api.clearWantedChurch(session)
        // a new person signs in; the old choice still cannot write for them
        val fresh = api.sessionEpoch()
        api.wantChurch("org_x", fresh)
        api.clearWantedChurch(session)
        assertEquals("org_x", pending.read())
    }
    @Test
    fun aPortalNotFoundPageNeverMeansTheServiceWasDeleted() = runTest {
        val api = hub(MemoryTokenStore("t"))
        answer = { html(404) }
        assertTrue(thrown { api.service("svc_a") }.isUnreachable)
        answer = { json(404, """{"error":"not found"}""") }
        assertNull(api.service("svc_a"))
    }
    @Test
    fun aCapturedPageNeverReplacesOrDeletesASavedSongFile() = runTest {
        val dir = kotlin.io.path.createTempDirectory("wh-portal").toFile()
        try {
            val api = hub(MemoryTokenStore("t"))
            val store = SavedStore(dir)
            answer = { MockResponse().setResponseCode(200).setHeader("Content-Type", "text/plain").setBody("{title: A}") }
            assertEquals("{title: A}", store.refreshFile(api, "song_a", "chart.pro")!!.decodeToString())
            answer = { MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("""{"stems":[]}""") }
            assertNotNull(store.refreshFile(api, "song_a", "stems/manifest.json"))
            // a 200 page, a JSON file that is not JSON, a 404 page
            for (r in listOf(
                html(200),
                MockResponse().setResponseCode(200).setHeader("Content-Type", "text/plain").setBody("<!DOCTYPE html><p>login"),
                html(404),
                MockResponse().setResponseCode(404).setHeader("Content-Type", "text/plain").setBody("Sorry, blocked"),
            )) {
                answer = { r }
                assertTrue(thrown { store.refreshFile(api, "song_a", "chart.pro") }.isUnreachable)
            }
            answer = { MockResponse().setResponseCode(200).setHeader("Content-Type", "text/html").setBody("not json") }
            assertTrue(thrown { store.refreshFile(api, "song_a", "stems/manifest.json") }.isUnreachable)
            assertEquals("{title: A}", store.file("song_a", "chart.pro")!!.decodeToString())
            assertNotNull(store.file("song_a", "stems/manifest.json"))
            // our Worker's own not found does delete it
            answer = { MockResponse().setResponseCode(404).setHeader("Content-Type", "text/plain; charset=UTF-8").setBody("Not Found") }
            assertNull(store.refreshFile(api, "song_a", "chart.pro"))
            assertNull(store.file("song_a", "chart.pro"))
        } finally {
            dir.deleteRecursively()
        }
    }
    @Test
    fun fileAnswerVectors() {
        assertTrue(FileAnswer.keepable("chart.pro", "text/plain", "{title: A}".toByteArray(), true))
        assertFalse(FileAnswer.keepable("chart.pro", "text/plain", "{title: A}".toByteArray(), false))
        assertFalse(FileAnswer.keepable("chart.pro", "text/html", "x".toByteArray(), true))
        assertTrue(FileAnswer.keepable("analysis.json", "application/octet-stream", "{\"a\":1}".toByteArray(), true))
        assertFalse(FileAnswer.keepable("analysis.json", "application/json", "[1]".toByteArray(), true))
        assertFalse(FileAnswer.keepable("stems/manifest.json", "application/json", "<html>".toByteArray(), true))
        assertTrue(FileAnswer.audioKeepable("audio/mpeg", true))
        assertTrue(FileAnswer.audioKeepable("application/octet-stream", true))
        assertFalse(FileAnswer.audioKeepable("text/html", true))
        assertFalse(FileAnswer.audioKeepable("audio/mpeg", false))
        assertTrue(FileAnswer.isGone("text/plain;charset=UTF-8", "Not Found"))
        assertTrue(FileAnswer.isGone("application/json", """{"error":"not found"}"""))
        assertFalse(FileAnswer.isGone("text/html", "<h1>Not Found</h1>"))
        assertFalse(FileAnswer.isGone(null, null))
    }
    @Test
    fun aPageInsteadOfAStemIsNotSaved() = runTest {
        val dir = kotlin.io.path.createTempDirectory("wh-stem").toFile()
        try {
            val api = hub(MemoryTokenStore("t"))
            val files = StemFiles(api, dir)
            val stem = SongStem("a.mp3", "A", "g", false, server.url("/api/songs/song_a/stems/a.mp3").toString(), null)
            answer = { html(200) }
            val e = thrown { files.file(stem, SongAudio("song_a", "standard", emptyList(), listOf(stem), null, null, null, emptyList())) }
            assertTrue("$e", e.isUnreachable)
            assertTrue(File(dir, "song_a").let { !it.exists() || it.walkTopDown().none { f -> f.isFile && !f.name.endsWith(".part") } })
        } finally {
            dir.deleteRecursively()
        }
    }
    @Test
    fun removableRows() {
        assertFalse(StorageRules.removable(false, 0, 0))
        assertTrue(StorageRules.removable(true, 0, 0))
        assertTrue(StorageRules.removable(false, 1, 0))
        assertTrue(StorageRules.removable(false, 0, 5))
    }
}
