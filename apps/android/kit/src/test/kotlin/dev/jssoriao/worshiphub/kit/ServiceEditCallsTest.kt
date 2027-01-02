package dev.jssoriao.worshiphub.kit
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
/** Planning services against a fake server: the permission question, what each write sends, the words of refusals, and where the answer is kept. */
class ServiceEditCallsTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val seen = mutableListOf<RecordedRequest>()
    @Volatile private var answer: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(404) }
    @Volatile private var during: () -> Unit = {}
    private lateinit var tokens: MemoryTokenStore
    private lateinit var hub: WorshipHub
    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(seen) { seen += request }
                during()
                return answer(request)
            }
        }
        server.start()
        tokens = MemoryTokenStore("tok")
        hub = WorshipHub(server.url("/").toString().trimEnd('/'), tokens)
    }
    @After
    fun stop() = server.shutdown()
    private fun json(body: String, status: Int = 200) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun body(r: RecordedRequest) = Json.parseToJsonElement(r.body.readUtf8()) as JsonObject
    private fun serviceJson(id: String = "svc_1", date: String = "2027-01-03", time: String? = "09:30", people: String = "[]") =
        """{"service":{"id":"$id","date":"$date","time":${time?.let { "\"$it\"" }},"title":"Sample Service","notes":null,"items":[
        {"id":"i1","kind":"assignment","songId":null,"title":"Drums","key":null,"songKey":null,"archived":false,"notes":null,"links":[],"people":$people}]}}"""
    private suspend fun thrown(run: suspend () -> Unit): Throwable {
        try {
            run()
        } catch (e: Throwable) {
            return e
        }
        fail("should throw")
        throw IllegalStateException()
    }
    @Test
    fun asksTheServerWhetherThePersonMayPlan() = runTest {
        answer = { json("""{"error":null,"success":true}""") }
        assertTrue(hub.canPlanServices())
        val sent = seen.single()
        assertEquals("POST", sent.method)
        assertEquals("/api/auth/organization/has-permission", sent.path)
        assertEquals("""{"permissions":{"service":["plan"]}}""", sent.body.readUtf8())
        answer = { json("""{"error":null,"success":false}""") }
        assertFalse(hub.canPlanServices())
        for (status in listOf(400, 403, 404)) {
            answer = { json("""{"error":"x"}""", status) }
            assertFalse("$status", hub.canPlanServices())
        }
        answer = { json("""{"error":"x"}""", 401) }
        assertTrue(thrown { hub.canPlanServices() } is ApiError.SignedOut)
    }
    @Test
    fun createsAServiceWithOnlyWhatWasFilledIn() = runTest {
        answer = { json(serviceJson(), 201) }
        val made = hub.createService(ServiceDetails("2027-01-03", "09:30", "  Sample Service ", "  "))
        assertEquals("svc_1", made.id)
        val sent = seen.single()
        assertEquals("POST", sent.method)
        assertEquals("/api/church/services", sent.path)
        assertEquals("Bearer tok", sent.getHeader("Authorization"))
        val b = body(sent)
        assertEquals(setOf("date", "time", "title"), b.keys)
        assertEquals("Sample Service", (b["title"] as JsonPrimitive).content)
        assertTrue(thrown { hub.createService(ServiceDetails("2027-02-30", null, "", "")) } is ApiError.Refused)
        assertEquals(1, seen.size)
    }
    @Test
    fun aDuplicateServiceShowsTheServersWords() = runTest {
        answer = { json("""{"error":"There is already a service at that date and time"}""", 409) }
        val e = thrown { hub.createService(ServiceDetails("2027-01-03", "09:30", "", "")) }
        assertTrue("$e", e is ApiError.Refused)
        assertEquals("There is already a service at that date and time", e.message)
        answer = { json("""{"error":"no"}""", 403) }
        assertTrue(thrown { hub.createService(ServiceDetails("2027-01-03", null, "", "")) } is ApiError.NotAllowedToPlan)
        answer = { MockResponse().setResponseCode(403).setHeader("Content-Type", "text/html").setBody("<html>portal</html>") }
        assertTrue(thrown { hub.createService(ServiceDetails("2027-01-03", null, "", "")) }.isUnreachable)
        answer = { json("{}", 500) }
        assertTrue(thrown { hub.createService(ServiceDetails("2027-01-03", null, "", "")) }.isUnreachable)
    }
    @Test
    fun anUpdateSendsOnlyTheChangedFieldsAndCanRemoveTheTime() = runTest {
        answer = { json(serviceJson(time = null)) }
        hub.updateService("svc_1", ServicePatch(timeChanged = true, time = null, notes = ""))
        val sent = seen.single()
        assertEquals("PATCH", sent.method)
        assertEquals("/api/church/services/svc_1", sent.path)
        val b = body(sent)
        assertEquals(JsonNull, b["time"])
        assertEquals("", (b["notes"] as JsonPrimitive).content)
        assertEquals(setOf("time", "notes"), b.keys)
        answer = { json("""{"error":"not found"}""", 404) }
        assertNull(hub.updateService("svc_1", ServicePatch(title = "x")))
        assertEquals("Use a time like 09:30.", thrown { hub.updateService("svc_1", ServicePatch(timeChanged = true, time = "9")) }.message)
    }
    @Test
    fun savesTheWholeListWithPersonIds() = runTest {
        answer = { json(serviceJson(people = """[{"userId":"user_1","name":"Ann"}]""")) }
        val lines = listOf(
            ServiceLine("a", "i1", ServiceItem.Kind.Assignment, null, "Drums", "", null, false, "", emptyList(), listOf(ServiceLinePerson("user_1", "Ann"), ServiceLinePerson(null, "Sam"))),
        )
        val saved = hub.saveServiceItems("svc_1", lines)!!
        val sent = seen.single()
        assertEquals("PUT", sent.method)
        assertEquals("/api/church/services/svc_1/items", sent.path)
        assertEquals(
            """{"items":[{"id":"i1","kind":"assignment","title":"Drums","links":[],"people":[{"userId":"user_1"},{"name":"Sam"}]}]}""",
            sent.body.readUtf8(),
        )
        // the answer keeps the member ids
        assertEquals(listOf("user_1"), saved.items[0].peopleIds)
        assertEquals(listOf("Ann"), saved.items[0].people)
    }
    @Test
    fun listsThePeopleToPick() = runTest {
        answer = { json("""{"people":[{"id":"user_1","name":"Ann"},{"id":"user_2","name":"Bo"}]}""") }
        assertEquals(listOf(ServicePerson("user_1", "Ann"), ServicePerson("user_2", "Bo")), hub.servicePeople())
        assertEquals("/api/church/services/people", seen.single().path)
        answer = { json("""{"error":"no"}""", 403) }
        assertTrue(thrown { hub.servicePeople() } is ApiError.NotAllowedToPlan)
    }
    // Where the answer is kept
    private val summaries = ListSerializer(ServiceSummary.serializer())
    private fun routes(request: RecordedRequest): MockResponse = when {
        request.method == "PATCH" -> json(serviceJson(id = "svc_1", date = "2027-01-10"))
        request.path == "/api/church/services" -> json("""{"services":[{"id":"svc_1","date":"2027-01-10","time":"09:30","title":"Sample Service","notes":null,"songs":0}]}""")
        request.path!!.startsWith("/api/church/services/next") -> json(serviceJson(id = "svc_1", date = "2027-01-10"))
        else -> MockResponse().setResponseCode(404)
    }
    @Test
    fun theAnswerIsKeptUnderTheChurchTheWriteWasMadeFor() = runTest {
        val saved = SavedStore(temp.newFolder())
        val scopes = ScopeTracker()
        val scope = scopes.advance("org_a")
        answer = ::routes
        val result = ServiceWrite.run(hub, saved, scopes, scope, today = "2027-01-01") { it.updateService("svc_1", ServicePatch(date = "2027-01-10")) }
        assertTrue(result.current)
        assertEquals("svc_1", result.next?.id)
        assertEquals("2027-01-10", saved.value(Service.serializer(), "org_a/service/svc_1")!!.date)
        assertEquals("svc_1", saved.value(Service.serializer(), "org_a/next")!!.id)
        assertEquals(1, saved.value(summaries, "org_a/services")!!.size)
    }
    @Test
    fun aWriteAnsweredAfterAChurchSwitchSavesNothingUnderTheNewChurch() = runTest {
        val saved = SavedStore(temp.newFolder())
        val scopes = ScopeTracker()
        val scope = scopes.advance("org_a")
        // the person switches while the PATCH is on its way
        during = { if (seen.any { it.method == "PATCH" }) scopes.advance("org_b") }
        answer = ::routes
        val result = ServiceWrite.run(hub, saved, scopes, scope, today = "2027-01-01") { it.updateService("svc_1", ServicePatch(date = "2027-01-10")) }
        assertFalse(result.current)
        assertNotNull(result.service)
        assertFalse(result.nextKnown)
        for (church in listOf("org_a", "org_b")) {
            assertNull(saved.data("$church/service/svc_1"))
            assertNull(saved.data("$church/next"))
            assertNull(saved.data("$church/services"))
        }
        // nothing but the write itself was asked
        assertEquals(1, seen.size)
    }
    @Test
    fun aSwitchDuringTheRefreshStopsTheSaving() = runTest {
        val saved = SavedStore(temp.newFolder())
        val scopes = ScopeTracker()
        val scope = scopes.advance("org_a")
        during = { if (seen.any { it.path == "/api/church/services" && it.method == "GET" }) scopes.advance("org_b") }
        answer = ::routes
        val result = ServiceWrite.run(hub, saved, scopes, scope, today = "2027-01-01") { it.updateService("svc_1", ServicePatch(date = "2027-01-10")) }
        assertFalse(result.current)
        // the service's own copy was kept under the church it was made for, nothing under the other one
        assertNotNull(saved.data("org_a/service/svc_1"))
        assertNull(saved.data("org_a/services"))
        assertNull(saved.data("org_a/next"))
        assertNull(saved.data("org_b/service/svc_1"))
    }
    @Test
    fun aRefusedWriteSavesNothing() = runTest {
        val saved = SavedStore(temp.newFolder())
        val scopes = ScopeTracker()
        val scope = scopes.advance("org_a")
        answer = { json("""{"error":"no"}""", 403) }
        assertTrue(thrown { ServiceWrite.run(hub, saved, scopes, scope) { it.updateService("svc_1", ServicePatch(title = "x")) } } is ApiError.NotAllowedToPlan)
        assertNull(saved.data("org_a/service/svc_1"))
    }
}
