package dev.jssoriao.worshiphub.kit

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** The API calls against a fake server: the token from the header, 401 signs out, 409, 429, the server's words. */
class WorshipHubTest {
    private lateinit var server: MockWebServer
    private lateinit var tokens: MemoryTokenStore
    private lateinit var hub: WorshipHub

    @Before
    fun start() {
        server = MockWebServer()
        server.start()
        tokens = MemoryTokenStore()
        hub = WorshipHub(server.url("/").toString().trimEnd('/'), tokens)
    }

    @After
    fun stop() = server.shutdown()

    private fun json(body: String, status: Int = 200) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)

    private suspend fun expect(error: ApiError, run: suspend () -> Unit) {
        try {
            run()
            fail("expected $error")
        } catch (e: ApiError) {
            assertEquals(error.message, e.message)
        }
    }

    private val session = """{"session":{"id":"sess_1","expiresAt":"2027-01-03T10:00:00.289Z","token":"t","createdAt":"2026-12-27T16:58:10.289Z",
        "updatedAt":"2026-12-27T16:58:10.289Z","userId":"user_1","activeOrganizationId":"org_1"},
        "user":{"id":"user_1","name":"Ann","email":"ann@example.com","emailVerified":true,"createdAt":"2026-12-27T16:58:10.289Z",
        "updatedAt":"2026-12-27T16:58:10.289Z"}}"""

    @Test
    fun aRefusedSignInIsNotAWrongCode() = runTest {
        server.enqueue(json("""{"error":"forbidden"}""", status = 403))
        expect(ApiError.Unexpected(403)) { hub.signIn("ann@example.com", "123456") }
    }

    @Test
    fun choosesAChurchByIdAlone() = runTest {
        server.enqueue(json("""{"name":"A Church","slug":"a","logo":null,"createdAt":"2026-11-12T03:16:40.616Z","metadata":"{}","id":"org_1"}"""))
        hub.setActiveChurch("org_1")
        assertEquals("""{"organizationId":"org_1"}""", server.takeRequest().body.readUtf8())
    }

    @Test
    fun asksForACodeWithoutACaptcha() = runTest {
        server.enqueue(json("""{"success":true}"""))
        hub.requestCode("ann@example.com")
        val sent = server.takeRequest()
        assertEquals("/api/auth/app/request-code", sent.path)
        assertTrue(sent.body.readUtf8().contains("ann@example.com"))
    }

    @Test
    fun keepsTheTokenFromTheHeaderAndSendsItAsBearer() = runTest {
        tokens.save("old")
        server.enqueue(json("""{"token":"x","user":{"id":"user_1","name":"Ann","email":"ann@example.com","emailVerified":true,
            "createdAt":"2026-12-27T16:58:10.289Z","updatedAt":"2026-12-27T16:58:10.289Z"}}""").setHeader("set-auth-token", "signed.token"))
        hub.signIn("ann@example.com", "123456")
        // the old token is not sent with the sign-in
        assertNull(server.takeRequest().getHeader("Authorization"))
        assertEquals("signed.token", tokens.read())
        server.enqueue(json(session))
        val account = hub.account()!!
        assertEquals("Bearer signed.token", server.takeRequest().getHeader("Authorization"))
        assertEquals("org_1", account.activeChurchId)
        assertEquals("ann@example.com", account.email)
    }

    @Test
    fun aWrongCodeSaysSo() = runTest {
        server.enqueue(json("""{"message":"Invalid OTP","code":"INVALID_OTP"}""", 400))
        expect(ApiError.WrongCode) { hub.signIn("ann@example.com", "000000") }
        assertNull(tokens.read())
    }

    @Test
    fun anEndedSessionSignsOut() = runTest {
        tokens.save("t")
        server.enqueue(json("""{"error":"Sign in first."}""", 401))
        expect(ApiError.SignedOut) { hub.songs() }
        assertNull(tokens.read())
    }

    @Test
    fun aSessionAnsweredAsNullIsNoAccount() = runTest {
        tokens.save("t")
        server.enqueue(json("null"))
        assertNull(hub.account())
        assertNull(tokens.read())
    }

    @Test
    fun noChurchAndTooManyTries() = runTest {
        tokens.save("t")
        server.enqueue(json("""{"error":"no-active-church"}""", 409))
        expect(ApiError.NoActiveChurch) { hub.songs() }
        server.enqueue(json("""{"error":"Too many"}""", 429))
        expect(ApiError.TooManyTries) { hub.requestCode("ann@example.com") }
        assertEquals("t", tokens.read())
    }

    @Test
    fun switchingChurchKeepsTheRenewedToken() = runTest {
        tokens.save("t")
        server.enqueue(json("""{"id":"org_2","name":"Church","slug":"church","createdAt":"2026-12-27T16:58:10.289Z","metadata":null}""")
            .setHeader("set-auth-token", "renewed"))
        hub.setActiveChurch("org_2")
        assertEquals("renewed", tokens.read())
        server.enqueue(json("""{"error":"You are not a member"}""", 403))
        expect(ApiError.Refused("You're not in that church.")) { hub.setActiveChurch("org_3") }
    }

    @Test
    fun readsSongsAndServices() = runTest {
        tokens.save("t")
        server.enqueue(json("""[{"id":"song_1","title":"Morning Song","artist":null,"key":"G","bpm":72.5,"meter":4,"stems":true}]"""))
        assertEquals(listOf(Song("song_1", "Morning Song", null, "G", 72.5, 4, true)), hub.songs())
        server.enqueue(json("""{"services":[{"id":"svc_1","date":"2027-01-03","time":"09:30","title":null,"notes":null,"songs":3}]}"""))
        assertEquals(3, hub.services().single().songs)
        server.enqueue(json("""{"service":{"id":"svc_1","date":"2027-01-03","time":null,"title":"Sunday","notes":null,"items":[
            {"id":"i1","kind":"song","songId":"song_1","title":"Morning Song","key":"A","songKey":"G","archived":false,"notes":null,"links":[],"people":[]},
            {"id":"i2","kind":"assignment","songId":null,"title":"Keys","key":null,"songKey":null,"archived":false,"notes":null,"links":[],
             "people":[{"userId":null,"name":"Sam"}]}]}}"""))
        val service = hub.service("svc_1")!!
        assertEquals(listOf("Morning Song"), service.order.map { it.title })
        assertEquals(listOf("Sam"), service.assignments.single().people)
        server.enqueue(json("""{"error":"not found"}""", 404))
        assertNull(hub.service("svc_2"))
    }

    @Test
    fun noNetworkIsOffline() = runTest {
        tokens.save("t")
        server.shutdown()
        expect(ApiError.Offline) { hub.songs() }
    }

    private val editBody = """{"permissions":{"content":["edit"]}}"""

    @Test
    fun asksTheServerWhetherThePersonMayEditContent() = runTest {
        tokens.save("tok")
        server.enqueue(json("""{"error":null,"success":true}"""))
        assertTrue(hub.canEditContent())
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/api/auth/organization/has-permission", sent.path)
        assertEquals("Bearer tok", sent.getHeader("Authorization"))
        assertEquals(editBody, sent.body.readUtf8())
        server.enqueue(json("""{"error":null,"success":false}"""))
        assertFalse(hub.canEditContent())
        server.enqueue(json("""{"success":"yes"}"""))
        assertFalse(hub.canEditContent())
        server.enqueue(MockResponse().setResponseCode(200).setBody("not json"))
        assertFalse(hub.canEditContent())
    }

    @Test
    fun noPermissionAnswersAreNo() = runTest {
        for (status in listOf(400, 403, 404)) {
            server.enqueue(json("""{"error":"x"}""", status = status))
            assertFalse("$status", hub.canEditContent())
        }
    }

    @Test
    fun anEndedSessionIsSignedOutWhenAskingForPermission() = runTest {
        tokens.save("tok")
        server.enqueue(json("""{"error":"x"}""", status = 401))
        expect(ApiError.SignedOut) { hub.canEditContent() }
        assertNull(tokens.read())
        server.enqueue(json("""{}""", status = 429))
        expect(ApiError.TooManyTries) { hub.canEditContent() }
        server.enqueue(json("""{}""", status = 500))
        expect(ApiError.Unexpected(500)) { hub.canEditContent() }
    }

    @Test
    fun savesAChartAsPlainText() = runTest {
        tokens.save("tok")
        server.enqueue(MockResponse().setResponseCode(204))
        hub.saveChart("song_abc", "[C]café")
        val sent = server.takeRequest()
        assertEquals("PUT", sent.method)
        assertEquals("/api/songs/song_abc/chart.pro", sent.path)
        assertEquals("text/plain; charset=utf-8", sent.getHeader("Content-Type"))
        assertEquals("Bearer tok", sent.getHeader("Authorization"))
        assertEquals("[C]café", sent.body.readUtf8())
    }

    @Test
    fun chartSaveAnswersHaveTheirWords() = runTest {
        tokens.save("tok")
        server.enqueue(json("""{"error":"x"}""", status = 401))
        expect(ApiError.SignedOut) { hub.saveChart("song_abc", "x") }
        assertNull(tokens.read())
        server.enqueue(json("""{"error":"server words"}""", status = 403))
        expect(ApiError.Refused("Only editors can change charts.")) { hub.saveChart("song_abc", "x") }
        server.enqueue(json("""{}""", status = 404))
        expect(ApiError.Refused("This song is no longer in the church.")) { hub.saveChart("song_abc", "x") }
        server.enqueue(json("""{}""", status = 409))
        expect(ApiError.NoActiveChurch) { hub.saveChart("song_abc", "x") }
        server.enqueue(json("""{}""", status = 413))
        expect(ApiError.Refused("This chart is too long.")) { hub.saveChart("song_abc", "x") }
        server.enqueue(json("""{}""", status = 429))
        expect(ApiError.TooManyTries) { hub.saveChart("song_abc", "x") }
        server.enqueue(json("""{"error":"Bad chart."}""", status = 400))
        expect(ApiError.Refused("Bad chart.")) { hub.saveChart("song_abc", "x") }
        server.enqueue(json("""{}""", status = 500))
        expect(ApiError.Unexpected(500)) { hub.saveChart("song_abc", "x") }
    }

    @Test
    fun aTooLongChartIsNotSent() = runTest {
        val before = server.requestCount
        expect(ApiError.Refused("This chart is too long.")) { hub.saveChart("song_abc", "a".repeat(204801)) }
        assertEquals(before, server.requestCount)
    }

    @Test
    fun noNetworkIsOfflineForPermissionAndSave() = runTest {
        val dead = WorshipHub("http://127.0.0.1:1", MemoryTokenStore("tok"))
        expect(ApiError.Offline) { dead.canEditContent() }
        expect(ApiError.Offline) { dead.saveChart("song_abc", "x") }
    }
}
