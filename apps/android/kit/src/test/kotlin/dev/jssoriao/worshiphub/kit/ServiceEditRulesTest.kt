package dev.jssoriao.worshiphub.kit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
/** The planning rules: what is valid, what is sent, and that lines nobody touched come out the way they went in. */
class ServiceEditRulesTest {
    private fun item(
        id: String, kind: ServiceItem.Kind, title: String, songId: String? = null, key: String? = null, notes: String? = null,
        links: List<ServiceItem.Link> = emptyList(), people: List<String> = emptyList(), ids: List<String?> = emptyList(), archived: Boolean = false,
    ) = ServiceItem(id, kind, songId, title, key, if (songId != null) "G" else null, archived, notes, links, people, ids)
    private val service = Service(
        "svc_1", "2027-01-03", "09:30", "Sample Service", "Bring capos",
        listOf(
            item("i1", ServiceItem.Kind.Header, "Opening"),
            item("i2", ServiceItem.Kind.Song, "Sample Song", songId = "song_1", key = "A", notes = "soft", links = listOf(ServiceItem.Link("https://example.com/v", "video"))),
            item("i3", ServiceItem.Kind.Song, "Old Song", songId = "song_2", archived = true),
            item("i4", ServiceItem.Kind.Item, "Prayer", notes = "two minutes"),
            item("i5", ServiceItem.Kind.Assignment, "Drums", people = listOf("Ann", "Guest"), ids = listOf("user_1", null)),
            item("i6", ServiceItem.Kind.Assignment, "Audio"),
        ),
    )
    private fun sent(lines: List<ServiceLine>) = ServiceEditRules.wire(lines).map { it as JsonObject }
    @Test
    fun datesAndTimesMustBeReal() {
        assertTrue(ServiceEditRules.isRealDate("2028-02-29"))
        assertFalse(ServiceEditRules.isRealDate("2027-02-29"))
        assertFalse(ServiceEditRules.isRealDate("2027-1-3"))
        assertFalse(ServiceEditRules.isRealDate(""))
        assertTrue(ServiceEditRules.isTime("00:00"))
        assertTrue(ServiceEditRules.isTime("23:59"))
        assertFalse(ServiceEditRules.isTime("24:00"))
        assertFalse(ServiceEditRules.isTime("9:30"))
        assertEquals("Pick a real date.", ServiceEditRules.problem(ServiceDetails("2027-13-01", null, "", "")))
        assertEquals("Use a time like 09:30.", ServiceEditRules.problem(ServiceDetails("2027-01-03", "9am", "", "")))
        assertNotNull(ServiceEditRules.problem(ServiceDetails("2027-01-03", null, "x".repeat(121), "")))
        assertNotNull(ServiceEditRules.problem(ServiceDetails("2027-01-03", null, "", "x".repeat(1001))))
        assertNull(ServiceEditRules.problem(ServiceDetails("2027-01-03", "09:30", " Title ", "")))
    }
    @Test
    fun aPatchHasOnlyWhatChanged() {
        assertTrue(ServiceEditRules.patch(service, ServiceDetails(service)).isEmpty)
        // spaces around the same text are not a change
        assertTrue(ServiceEditRules.patch(service, ServiceDetails("2027-01-03", "09:30", " Sample Service ", "Bring capos ")).isEmpty)
        val p = ServiceEditRules.patch(service, ServiceDetails("2027-01-10", null, "Sample Service", ""))
        assertEquals("2027-01-10", p.date)
        assertTrue(p.timeChanged)
        assertNull(p.time)
        assertNull(p.title)
        assertEquals("", p.notes)
    }
    @Test
    fun untouchedLinesComeOutTheWayTheyWentIn() {
        val lines = ServiceEditRules.lines(service)!!
        val out = sent(lines)
        assertEquals(6, out.size)
        // a song keeps its id, song, key, notes and links; its title is the song's
        val song = out[1]
        assertEquals("i2", (song["id"] as JsonPrimitive).content)
        assertEquals("song", (song["kind"] as JsonPrimitive).content)
        assertEquals("song_1", (song["songId"] as JsonPrimitive).content)
        assertEquals("A", (song["key"] as JsonPrimitive).content)
        assertEquals("soft", (song["notes"] as JsonPrimitive).content)
        assertNull(song["title"])
        assertEquals("https://example.com/v", ((song["links"] as JsonArray)[0] as JsonObject)["url"]!!.let { (it as JsonPrimitive).content })
        // an archived song keeps its song id
        assertEquals("song_2", (out[2]["songId"] as JsonPrimitive).content)
        // a header carries no key, notes or links
        assertEquals("Opening", (out[0]["title"] as JsonPrimitive).content)
        assertNull(out[0]["notes"])
        assertEquals(0, (out[0]["links"] as JsonArray).size)
        // members stay members (by id), typed names stay names
        val people = out[4]["people"] as JsonArray
        assertEquals("user_1", ((people[0] as JsonObject)["userId"] as JsonPrimitive).content)
        assertNull((people[0] as JsonObject)["name"])
        assertEquals("Guest", ((people[1] as JsonObject)["name"] as JsonPrimitive).content)
        assertNull((people[1] as JsonObject)["userId"])
        assertNull(ServiceEditRules.problem(lines))
    }
    @Test
    fun aCopyWithoutPersonIdsIsNotEdited() {
        val old = service.copy(items = service.items.map { it.copy(peopleIds = emptyList()) })
        assertNull(ServiceEditRules.lines(old))
        // no people, no ids needed
        assertNotNull(ServiceEditRules.lines(service.copy(items = service.items.filter { it.people.isEmpty() })))
    }
    @Test
    fun aServiceSavedByAnOlderAppStillDecodes() {
        val old = """{"id":"svc_1","date":"2027-01-03","time":null,"title":null,"notes":null,"items":[{"id":"i","kind":"Assignment","songId":null,"title":"Drums","key":null,"songKey":null,"archived":false,"notes":null,"links":[],"people":["Ann"]}]}"""
        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString(Service.serializer(), old)
        assertEquals(listOf("Ann"), decoded.items[0].people)
        assertTrue(decoded.items[0].peopleIds.isEmpty())
    }
    @Test
    fun movesStayInsideTheirOwnList() {
        val lines = ServiceEditRules.lines(service)!!
        // Prayer (i4) down: nothing below it in the order (the assignments are not part of it)
        assertEquals(lines, ServiceEditRules.move(lines, "i4", 1))
        // Prayer up swaps with Old Song
        assertEquals(listOf("i1", "i2", "i4", "i3", "i5", "i6"), ServiceEditRules.move(lines, "i4", -1).map { it.id })
        // an assignment moves past the next assignment
        assertEquals(listOf("i1", "i2", "i3", "i4", "i6", "i5"), ServiceEditRules.move(lines, "i5", 1).map { it.id })
        assertEquals(lines, ServiceEditRules.move(lines, "i5", -1))
        assertEquals(lines, ServiceEditRules.move(lines, "nope", 1))
    }
    @Test
    fun newLinesGoToTheirOwnList() {
        val lines = ServiceEditRules.lines(service)!!
        val prayer = ServiceEditRules.newLine(ServiceItem.Kind.Item, "  Offering ")
        assertEquals(listOf("i1", "i2", "i3", "i4", prayer.id, "i5", "i6"), ServiceEditRules.adding(prayer, lines).map { it.id })
        val bass = ServiceEditRules.newLine(ServiceItem.Kind.Assignment, "Bass Guitar")
        assertEquals(bass.id, ServiceEditRules.adding(bass, lines).last().id)
        assertEquals("Offering", prayer.title)
        assertEquals(listOf("i1", "i2", "i3", "i4", "i5", "i6").minus("i2"), ServiceEditRules.remove(lines, "i2").map { it.id })
        // a new line has no server id; the wire leaves the id out
        assertNull(sent(listOf(prayer))[0]["id"])
    }
    @Test
    fun aLineNeedsANameAndKeysAreShort() {
        assertEquals("Give every line a name.", ServiceEditRules.problem(listOf(ServiceEditRules.newLine(ServiceItem.Kind.Item, " "))))
        val song = ServiceEditRules.newLine(ServiceItem.Kind.Song, song = Song("song_1", "Sample Song", null, "G"))
        assertNull(ServiceEditRules.problem(listOf(song)))
        assertEquals("A key is 12 letters at most.", ServiceEditRules.problem(listOf(song.copy(key = "x".repeat(13)))))
        assertEquals("The same line is listed twice.", ServiceEditRules.problem(listOf(song.copy(serverId = "a"), song.copy(id = "b", serverId = "a"))))
        // a song's own key is left out
        assertNull(sent(listOf(song.copy(key = "  ")))[0]["key"])
        assertEquals("Bb", (sent(listOf(song.copy(key = " Bb ")))[0]["key"] as JsonPrimitive).content)
    }
    @Test
    fun aLineHasAtMostEightPeopleAndNoOneTwice() {
        var people = emptyList<ServiceLinePerson>()
        for (i in 1..9) people = ServiceEditRules.adding(ServiceLinePerson("user_$i", "P$i"), people)
        assertEquals(8, people.size)
        assertEquals(people, ServiceEditRules.adding(ServiceLinePerson("user_9", "P9"), people))
        val one = ServiceEditRules.adding(ServiceLinePerson("user_1", "Ann"), emptyList())
        assertEquals(one, ServiceEditRules.adding(ServiceLinePerson("user_1", "Ann"), one))
        val guest = ServiceEditRules.adding(ServiceLinePerson(null, "  Sam "), one)
        assertEquals("Sam", guest[1].name)
        assertEquals(guest, ServiceEditRules.adding(ServiceLinePerson(null, "sam"), guest))
        assertEquals(one, ServiceEditRules.adding(ServiceLinePerson(null, "   "), one))
    }
    @Test
    fun suggestionsHideThePlacesInUse() {
        assertEquals(13, ServiceEditRules.suggestions(emptyList()).size)
        val left = ServiceEditRules.suggestions(listOf("drums", "  Lead   VOCALS "))
        assertEquals(11, left.size)
        assertFalse("Drums" in left)
        assertFalse("Lead Vocals" in left)
    }
}
