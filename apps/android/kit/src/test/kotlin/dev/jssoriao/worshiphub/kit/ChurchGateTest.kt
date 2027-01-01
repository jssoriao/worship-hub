package dev.jssoriao.worshiphub.kit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
/** The session verdict (what signs out and what is only offline) and the church gate, against a fake server. */
class ChurchGateTest {
    private lateinit var server: MockWebServer
    private val seen = CopyOnWriteArrayList<RecordedRequest>()
    @Volatile private var answer: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("[]") }
    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen.add(request)
                return answer(request)
            }
        }
        server.start()
    }
    @After
    fun stop() = server.shutdown()
    private fun hub(token: String? = "t", pending: PendingStore = MemoryPendingStore(), tokens: MemoryTokenStore = MemoryTokenStore(token)) =
        WorshipHub(server.url("/").toString().trimEnd('/'), tokens, pending = pending)
    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun html(status: Int, body: String = "<html>Log in to the Wi-Fi</html>") = MockResponse().setResponseCode(status).setHeader("Content-Type", "text/html").setBody(body)
    private val sessionJson = """{"session":{"id":"s","expiresAt":"2027-01-26T16:58:10.288Z","token":"raw","createdAt":"2026-12-27T16:58:10.289Z",
        "updatedAt":"2026-12-27T16:58:10.289Z","userId":"u","activeOrganizationId":"org_a"},
        "user":{"id":"u","name":"N","email":"n@example.com","emailVerified":true,"createdAt":"2026-12-27T16:58:10.289Z","updatedAt":"2026-12-27T16:58:10.289Z"}}"""
    private val setActiveJson = """{"id":"org_b","name":"B","slug":"b","logo":null,"createdAt":"2026-12-27T16:58:10.232Z","metadata":null}"""
    private fun paths() = seen.map { it.path!! }
    private suspend fun thrown(run: suspend () -> Unit): Throwable {
        try {
            run()
        } catch (e: Throwable) {
            return e
        }
        fail("should throw")
        throw IllegalStateException()
    }
    // the session verdict
    @Test
    fun aJsonFourOhOneEndsTheSessionAndForgetsTheToken() = runTest {
        answer = { json(401, """{"error":"unauthorized"}""") }
        val tokens = MemoryTokenStore("t")
        assertTrue(thrown { hub(tokens = tokens).songs() } is ApiError.SignedOut)
        assertNull(tokens.read())
        tokens.save("t")
        assertNull(hub(tokens = tokens).account())
        assertNull(tokens.read())
    }
    @Test
    fun aPageThatIsNotOursNeverSignsOut() = runTest {
        answer = { html(401) }
        val tokens = MemoryTokenStore("t")
        val api = hub(tokens = tokens)
        listOf<suspend () -> Unit>({ api.account() }, { api.songs() }, { api.churches() }, { api.services() }, { api.canEditContent() }, { api.saveChart("song_a", "x") }).forEach {
            val e = thrown(it)
            assertTrue("$e", e.isUnreachable)
            assertTrue("$e", e !is ApiError.SignedOut)
        }
        assertEquals("t", tokens.read())
    }
    @Test
    fun aFileJsonFourOhOneSignsOut() {
        val tokens = MemoryTokenStore("t")
        val api = hub(tokens = tokens)
        assertTrue(api.fileFailure(401, "application/json", """{"error":"unauthorized"}""") is ApiError.SignedOut)
        assertNull(tokens.read())
        tokens.save("t")
        assertTrue(api.fileFailure(401, "text/html", "<html></html>") is ApiError.Unreachable)
        assertEquals("t", tokens.read())
        for (body in listOf("", "not json", "[]", """{"error":5}""", """{"message":"x"}""", "null")) {
            assertTrue(body, api.fileFailure(401, "application/json", body) is ApiError.Unreachable)
            assertTrue(body, api.fileFailure(401, "application/json", null) is ApiError.Unreachable)
        }
        assertEquals("t", tokens.read())
    }
    @Test
    fun aJsonLabelWithoutOurErrorShapeNeverSignsOut() = runTest {
        for (body in listOf("", "garbage", "[]", """{"error":5}""", """{"msg":"x"}""")) {
            answer = { json(401, body) }
            val tokens = MemoryTokenStore("t")
            val api = hub(tokens = tokens)
            listOf<suspend () -> Unit>({ api.account() }, { api.songs() }, { api.services() }, { api.saveChart("song_a", "x") }, { api.setActiveChurch("org_b") }).forEach {
                val e = thrown(it)
                assertTrue("$body $e", e.isUnreachable)
                assertEquals("t", tokens.read())
            }
        }
    }
    @Test
    fun serverTroubleKeepsTheSession() = runTest {
        for (status in listOf(500, 502, 503, 429, 418)) {
            answer = { json(status, """{"error":"x"}""") }
            val tokens = MemoryTokenStore("t")
            val e = thrown { hub(tokens = tokens).account() }
            assertTrue("$status $e", e !is ApiError.SignedOut)
            assertTrue("$status $e", e.isUnreachable)
            assertEquals("t", tokens.read())
        }
    }
    @Test
    fun garbageAnswersKeepTheSession() = runTest {
        val garbage = listOf(html(200), MockResponse().setResponseCode(200), MockResponse().setResponseCode(200).setBody("{not json"), json(200, """{"wrong":1}"""))
        for (g in garbage) {
            answer = { g.clone() }
            val tokens = MemoryTokenStore("t")
            val e = thrown { hub(tokens = tokens).account() }
            assertTrue("$e", e.isUnreachable)
            assertTrue(SessionVerdict.classify(e) != SessionVerdict.Ended)
            assertEquals("t", tokens.read())
        }
        // a list that is not a list, on a generated call
        answer = { html(200, "<html>portal</html>") }
        assertTrue(thrown { hub().songs() }.isUnreachable)
    }
    @Test
    fun aDeadServerIsOfflineNotSignedOut() = runTest {
        val tokens = MemoryTokenStore("t")
        val dead = WorshipHub("http://127.0.0.1:1", tokens)
        assertTrue(thrown { dead.account() } is ApiError.Offline)
        assertTrue(thrown { dead.songs() }.isUnreachable)
        assertEquals("t", tokens.read())
    }
    @Test
    fun theSessionAnsweringNullIsSignedOut() = runTest {
        answer = { json(200, "null") }
        val tokens = MemoryTokenStore("t")
        assertNull(hub(tokens = tokens).account())
        assertNull(tokens.read())
    }
    @Test
    fun theSessionsEndComesFromTheSessionAnswer() = runTest {
        answer = { json(200, sessionJson) }
        val found = hub().account()!!
        assertEquals("org_a", found.activeChurchId)
        assertEquals(java.time.Instant.parse("2027-01-26T16:58:10.288Z").toEpochMilli(), found.sessionExpiresAt)
    }
    @Test
    fun theOperationsKeepTheirOwnRefusals() = runTest {
        answer = { json(409, """{"error":"no-active-church"}""") }
        assertTrue(thrown { hub().songs() } is ApiError.NoActiveChurch)
        assertTrue(thrown { hub().account() } is ApiError.NoActiveChurch)
        answer = { json(429, """{"error":"Too many"}""") }
        assertTrue(thrown { hub().requestCode("a@example.com") } is ApiError.TooManyTries)
        answer = { json(403, """{"error":"Only editors"}""") }
        assertEquals("Only editors can change charts.", thrown { hub().saveChart("song_a", "x") }.message)
    }
    @Test
    fun aNetworkThatNeverAnswersGivesUpInAboutEightSeconds() {
        assertTrue(ChurchGate.NETWORK_WAIT in 1..10)
    }
    // the gate
    private fun answerChurch(request: RecordedRequest): MockResponse = when {
        request.path!!.endsWith("set-active") -> json(200, setActiveJson).setHeader("set-auth-token", "renewed")
        request.path!!.endsWith("get-session") -> json(200, sessionJson)
        else -> json(200, "[]")
    }
    @Test
    fun churchRequestsWaitForTheServerToBeToldFirst() = runTest {
        answer = ::answerChurch
        val tokens = MemoryTokenStore("t")
        val pending = MemoryPendingStore("org_b")
        val api = hub(pending = pending, tokens = tokens)
        api.songs()
        assertEquals("/api/auth/organization/set-active", paths().first())
        assertEquals(2, paths().size)
        assertTrue(paths()[1].contains("songs"))
        assertNull(pending.read())
        // the renewed token replaced the stored one and the held request carries it
        assertEquals("renewed", tokens.read())
        assertEquals("Bearer renewed", seen.last().getHeader("Authorization"))
        api.songs()
        assertEquals(1, paths().count { it.contains("set-active") })
    }
    @Test
    fun withNoNetworkNoChurchRequestIsSent() = runTest {
        val pending = MemoryPendingStore("org_b")
        val dead = WorshipHub("http://127.0.0.1:1", MemoryTokenStore("t"), pending = pending)
        listOf<suspend () -> Unit>({ dead.songs() }, { dead.services() }, { dead.nextService() }, { dead.ensureChurch() }).forEach {
            val e = thrown(it)
            assertTrue("$e", e is ApiError.ChurchNotSynced)
            assertTrue(e.isUnreachable)
        }
        assertEquals("org_b", pending.read())
    }
    @Test
    fun fiveCallsShareOneSetActive() = runTest {
        answer = ::answerChurch
        val api = hub(pending = MemoryPendingStore("org_b"))
        (1..5).map { async { api.songs() } }.awaitAll()
        assertEquals(1, paths().count { it.contains("set-active") })
        assertEquals(6, paths().size)
    }
    @Test
    fun removedFromTheChurchStopsTheRequestAndKeepsTheWish() = runTest {
        answer = { if (it.path!!.contains("set-active")) json(403, """{"message":"not a member"}""") else json(200, "[]") }
        val pending = MemoryPendingStore("org_b")
        val api = hub(pending = pending)
        val told = mutableListOf<String>()
        api.onChurchRemoved { told.add(it) }
        val e = thrown { api.songs() }
        assertTrue(OfflineSwitch.wasRemoved(e))
        assertTrue(paths().all { it.contains("set-active") })
        assertEquals("org_b", pending.read())
        assertEquals(listOf("org_b"), told)
        assertTrue(thrown { api.ensureChurch() } is ApiError.NotInChurch)
    }
    @Test
    fun theRemovalNamesTheChurchThatFailedNotTheOneWantedFirst() = runTest {
        val pending = MemoryPendingStore("org_b")
        var calls = 0
        answer = {
            if (!it.path!!.contains("set-active")) json(200, "[]")
            else if (++calls == 1) {
                pending.write("org_c")
                json(200, setActiveJson)
            } else json(403, """{"message":"not a member"}""")
        }
        val api = hub(pending = pending)
        val told = mutableListOf<String>()
        api.onChurchRemoved { told.add(it) }
        assertTrue(thrown { api.songs() } is ApiError.NotInChurch)
        assertEquals(listOf("org_c"), told)
    }
    @Test
    fun accountCallsAreNotGated() = runTest {
        answer = ::answerChurch
        val api = hub(pending = MemoryPendingStore("org_b"))
        api.account()
        assertTrue(paths().none { it.contains("set-active") })
    }
    @Test
    fun aSessionThatEndsDuringTheCatchUpSignsOut() = runTest {
        answer = { json(401, """{"error":"unauthorized"}""") }
        val tokens = MemoryTokenStore("t")
        val pending = MemoryPendingStore("org_b")
        assertTrue(thrown { hub(pending = pending, tokens = tokens).songs() } is ApiError.SignedOut)
        assertNull(tokens.read())
    }
    @Test
    fun signingOutForgetsTheWishAtOnceAndTellsTheServerWithTheOldToken() = runTest {
        answer = ::answerChurch
        val tokens = MemoryTokenStore("old")
        val pending = MemoryPendingStore("org_b")
        val api = hub(pending = pending, tokens = tokens)
        val old = api.takeSession()
        assertEquals("old", old)
        assertNull(tokens.read())
        assertNull(pending.read())
        // the person signs in again before the old session's end reaches the server
        tokens.save("new")
        api.endOnServer(old)
        assertEquals("/api/auth/sign-out", seen.last().path)
        assertEquals("Bearer old", seen.last().getHeader("Authorization"))
        assertEquals("new", tokens.read())
    }
    @Test
    fun aRenewedTokenFromARequestThatStartedBeforeSignOutIsNotKept() = runTest {
        val tokens = MemoryTokenStore("old")
        answer = { tokens.save(null); json(200, "[]").setHeader("set-auth-token", "renewed") }
        hub(tokens = tokens).songs()
        assertNull(tokens.read())
        // nor over a newer sign-in
        answer = { tokens.save("new"); json(200, "[]").setHeader("set-auth-token", "renewed") }
        tokens.save("old")
        hub(tokens = tokens).songs()
        assertEquals("new", tokens.read())
        // an ordinary renewal still lands
        answer = { json(200, "[]").setHeader("set-auth-token", "renewed") }
        hub(tokens = tokens).songs()
        assertEquals("renewed", tokens.read())
    }

    @Test
    fun aSlowServerDoesNotDelayTheLocalSignOut() = runTest {
        val tokens = MemoryTokenStore("old")
        val api = hub(tokens = tokens)
        api.takeSession()
        // the local side is done before any network call
        assertNull(tokens.read())
        assertTrue(seen.isEmpty())
    }
    @Test
    fun aRefusedSetActiveIsNotInChurchOnlyForOurJson() = runTest {
        answer = { json(403, """{"error":"x"}""") }
        assertTrue(thrown { hub().setActiveChurch("org_b") } is ApiError.NotInChurch)
        answer = { html(403) }
        assertTrue(thrown { hub().setActiveChurch("org_b") } is ApiError.Unreachable)
        answer = { json(503, "{}") }
        assertTrue(thrown { hub().setActiveChurch("org_b") }.isUnreachable)
    }
    @Test
    fun aFileAnswerForAnotherLibraryNeverWritesOrRemoves() = runTest {
        val dir = java.nio.file.Files.createTempDirectory("wh-saved").toFile()
        try {
            val store = SavedStore(dir)
            store.save(SavedStore.fileKey("song_a", "chart.pro"), "old".toByteArray(), null)
            val api = hub()
            var current = true
            // a 404 arriving after the person moved on removes nothing
            answer = { json(404, """{"error":"not found"}""") }
            val late = { current }
            val gone = async { runCatching { store.refreshFile(api, "song_a", "chart.pro") { late().also { current = false } } } }
            gone.await()
            assertTrue(store.file("song_a", "chart.pro") != null)
            // a 200 after the move writes nothing
            current = true
            answer = { MockResponse().setResponseCode(200).setHeader("Content-Type", "text/plain").setBody("new") }
            var calls = 0
            runCatching { store.refreshFile(api, "song_a", "chart.pro") { calls++ == 0 } }
            assertEquals("old", store.file("song_a", "chart.pro")!!.decodeToString())
        } finally {
            dir.deleteRecursively()
        }
    }
}
