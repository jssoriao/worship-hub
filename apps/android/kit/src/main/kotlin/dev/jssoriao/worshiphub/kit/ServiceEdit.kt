package dev.jssoriao.worshiphub.kit
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.util.UUID
/*
 * Planning services (editors and up): the pure rules the editor screens use. They mirror the web's (`apps/web/src/api/services.ts`,
 * `shared/assignments.ts`) and the iOS app's `ServiceEditRules`; the server stays the authority and says no with its own message.
 */
/** A member of the church, to pick who serves. */
data class ServicePerson(val id: String, val name: String)
/** Who serves in a line: a member of the church (`userId`, shown by their current `name`) or anyone else (`userId` null, the name typed). */
@Serializable
data class ServiceLinePerson(val userId: String?, val name: String)
/** A line of a service being edited. `serverId` is the line's id on the server (null for a line added here); `id` is stable on screen. */
@Serializable
data class ServiceLine(
    val id: String,
    val serverId: String?,
    val kind: ServiceItem.Kind,
    val songId: String?,
    val title: String,
    /** the day's key; empty is the song's own */
    val key: String,
    val songKey: String?,
    val archived: Boolean,
    val notes: String,
    val links: List<ServiceItem.Link>,
    val people: List<ServiceLinePerson>,
)
/** The details of a service as the form holds them. `date` is "2027-01-03", `time` "09:30" or null for no time. */
data class ServiceDetails(val date: String, val time: String?, val title: String, val notes: String) {
    constructor(service: Service) : this(service.date, service.time, service.title.orEmpty(), service.notes.orEmpty())
}
/** What changed in a service's details: only the fields that differ are sent. `timeChanged` with a null `time` removes the time; an empty title or notes removes it. */
data class ServicePatch(
    val date: String? = null,
    val timeChanged: Boolean = false,
    val time: String? = null,
    val title: String? = null,
    val notes: String? = null,
) {
    val isEmpty: Boolean get() = date == null && !timeChanged && title == null && notes == null
}
object ServiceEditRules {
    const val TITLE_MAX = 120
    const val NOTES_MAX = 1000
    const val LINE_NOTES_MAX = 4000
    const val KEY_MAX = 12
    const val MAX_LINES = 100
    const val MAX_LINKS = 10
    const val PEOPLE_MAX = 8
    const val NAME_MAX = 120
    /** The places people serve, offered first. Copied from `apps/web/src/shared/assignments.ts` (`DEFAULT_ASSIGNMENTS`): keep the lists the same. */
    val DEFAULT_ASSIGNMENTS = listOf(
        "Lead Vocals", "Backing Vocals", "Main Keyboard", "Aux Keyboard", "Acoustic Guitar", "Rhythm Guitar", "Lead Guitar", "Drums", "Bass Guitar",
        "Audio", "Multimedia", "Livestream Audio", "IEM Audio",
    )
    /** "lead  vocals" is "Lead Vocals": trimmed, spaces collapsed, case ignored. */
    fun normalized(name: String): String = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").lowercase()
    fun sameName(a: String, b: String) = normalized(a) == normalized(b)
    /** The suggestions that no assignment uses yet. */
    fun suggestions(used: List<String>): List<String> = DEFAULT_ASSIGNMENTS.filter { name -> used.none { sameName(it, name) } }
    // Details
    /** A real calendar date written "2027-01-03". */
    fun isRealDate(text: String): Boolean {
        if (!Regex("\\d{4}-\\d{2}-\\d{2}").matches(text)) return false
        return runCatching { LocalDate.parse(text) }.isSuccess
    }
    /** "09:30" (24 hours). */
    fun isTime(text: String): Boolean = Regex("([01]\\d|2[0-3]):[0-5]\\d").matches(text)
    /** What is wrong with the details, in words for the person; null when they can be sent. */
    fun problem(details: ServiceDetails): String? {
        if (!isRealDate(details.date)) return "Pick a real date."
        if (details.time != null && !isTime(details.time)) return "Use a time like 09:30."
        if (details.title.trim().length > TITLE_MAX) return "The title is too long ($TITLE_MAX letters at most)."
        if (details.notes.trim().length > NOTES_MAX) return "The notes are too long ($NOTES_MAX letters at most)."
        return null
    }
    /** The fields of `edited` that differ from the service (texts are compared trimmed, as the server stores them). */
    fun patch(from: Service, to: ServiceDetails): ServicePatch {
        val old = ServiceDetails(from)
        val title = to.title.trim()
        val notes = to.notes.trim()
        return ServicePatch(
            date = to.date.takeIf { it != old.date },
            timeChanged = to.time != old.time,
            time = to.time,
            title = title.takeIf { it != old.title.trim() },
            notes = notes.takeIf { it != old.notes.trim() },
        )
    }
    /** A text field as sent: trimmed, and nothing when empty (the server stores no text as null). */
    internal fun sent(text: String): String? = text.trim().ifEmpty { null }
    // Lines
    /**
     * The lines of a service to edit. Null when an assignment's people come without their ids (a copy saved by an older app):
     * editing from it would turn members into plain names, so the editor waits for a fresh answer.
     */
    fun lines(of: Service): List<ServiceLine>? = of.items.map { item ->
        val people = if (item.kind == ServiceItem.Kind.Assignment && item.people.isNotEmpty()) {
            if (item.peopleIds.size != item.people.size) return null
            item.people.zip(item.peopleIds) { name, id -> ServiceLinePerson(id, name) }
        } else {
            emptyList()
        }
        ServiceLine(
            item.id, item.id, item.kind, item.songId, item.title, item.key.orEmpty(), item.songKey, item.archived, item.notes.orEmpty(), item.links, people,
        )
    }
    fun newLine(kind: ServiceItem.Kind, title: String = "", song: Song? = null): ServiceLine = ServiceLine(
        "new-" + UUID.randomUUID(), null, kind, song?.id, song?.title ?: title.trim(), "", song?.key, false, "", emptyList(), emptyList(),
    )
    /** What is wrong with the list, in words for the person; null when it can be sent. */
    fun problem(lines: List<ServiceLine>): String? {
        if (lines.size > MAX_LINES) return "That is a long setlist ($MAX_LINES lines at most)."
        val seen = HashSet<String>()
        for (line in lines) {
            line.serverId?.let { if (!seen.add(it)) return "The same line is listed twice." }
            val title = line.title.trim()
            when (line.kind) {
                ServiceItem.Kind.Song -> {
                    if (line.songId == null && title.isEmpty()) return "Give every line a name or a song."
                    if (line.key.trim().length > KEY_MAX) return "A key is $KEY_MAX letters at most."
                }
                else -> {
                    if (title.isEmpty()) return "Give every line a name."
                    if (title.length > TITLE_MAX) return "A name is $TITLE_MAX letters at most."
                }
            }
            if (line.notes.trim().length > LINE_NOTES_MAX) return "A line's notes are too long."
            if (line.links.size > MAX_LINKS) return "A song has $MAX_LINKS links at most."
            if (line.people.size > PEOPLE_MAX) return "An assignment has $PEOPLE_MAX people at most."
            if (line.people.any { it.userId == null && it.name.isBlank() }) return "Give every person a name."
            if (line.people.any { it.name.length > NAME_MAX }) return "A name is $NAME_MAX letters at most."
        }
        return null
    }
    /** A line past the next one of the same list (the order, or the assignments), up (-1) or down (1). The lines of the other list stay put. */
    fun move(lines: List<ServiceLine>, id: String, by: Int): List<ServiceLine> {
        val i = lines.indexOfFirst { it.id == id }
        if (i < 0 || (by != 1 && by != -1)) return lines
        val assignment = lines[i].kind == ServiceItem.Kind.Assignment
        var j = i + by
        while (j in lines.indices && (lines[j].kind == ServiceItem.Kind.Assignment) != assignment) j += by
        if (j !in lines.indices) return lines
        return lines.toMutableList().also { val a = it[i]; it[i] = it[j]; it[j] = a }
    }
    fun remove(lines: List<ServiceLine>, id: String): List<ServiceLine> = lines.filter { it.id != id }
    /** Adds a line to its list: the order gets it after the last line of the order, the assignments at the end. */
    fun adding(line: ServiceLine, to: List<ServiceLine>): List<ServiceLine> {
        val last = to.indexOfLast { it.kind != ServiceItem.Kind.Assignment }
        if (line.kind == ServiceItem.Kind.Assignment || last < 0) return to + line
        return to.toMutableList().also { it.add(last + 1, line) }
    }
    /** `person` joins the line's people unless it is full or the same person is there already. */
    fun adding(person: ServiceLinePerson, to: List<ServiceLinePerson>): List<ServiceLinePerson> {
        val name = person.name.trim()
        if (to.size >= PEOPLE_MAX) return to
        if (person.userId != null) {
            if (to.any { it.userId == person.userId }) return to
        } else if (name.isEmpty() || to.any { it.userId == null && sameName(it.name, name) }) {
            return to
        }
        return to + ServiceLinePerson(person.userId, name)
    }
    /** The `key` to send: trimmed, null for the song's own. */
    internal fun sentKey(line: ServiceLine): String? = if (line.kind == ServiceItem.Kind.Song) sent(line.key) else null
    /**
     * The items of the PUT: every line with what it keeps (a header has no key, notes or links; an assignment no key or links).
     * Fields that are null are left out, as in the iOS app.
     */
    internal fun wire(lines: List<ServiceLine>): JsonArray = buildJsonArray {
        for (line in lines) {
            val notes = line.notes.trim()
            val title = line.title.trim()
            add(
                buildJsonObject {
                    line.serverId?.let { put("id", it) }
                    put("kind", line.kind.name.lowercase())
                    if (line.kind == ServiceItem.Kind.Song) line.songId?.let { put("songId", it) }
                    if (!(line.kind == ServiceItem.Kind.Song && line.songId != null)) put("title", title)
                    sentKey(line)?.let { put("key", it) }
                    if (line.kind != ServiceItem.Kind.Header && notes.isNotEmpty()) put("notes", notes)
                    put(
                        "links",
                        buildJsonArray {
                            if (line.kind == ServiceItem.Kind.Song) {
                                line.links.forEach { add(buildJsonObject { put("url", it.url); put("label", it.label) }) }
                            }
                        },
                    )
                    put(
                        "people",
                        buildJsonArray {
                            if (line.kind == ServiceItem.Kind.Assignment) {
                                for (p in line.people) add(
                                    buildJsonObject {
                                        if (p.userId != null) put("userId", p.userId) else put("name", p.name.trim())
                                    },
                                )
                            }
                        },
                    )
                },
            )
        }
    }
}
/** What a saved write leaves behind. */
class ServiceWriteResult(
    /** the service as the server now has it; null when it is gone */
    val service: Service?,
    /** the church the write was made for is still the one on screen (else nothing was saved, and nothing here is for the screen) */
    val current: Boolean,
    /** the next service after the write (null when there is none); only meaningful when [current] and [nextKnown] */
    val next: Service?,
    val nextKnown: Boolean,
)
object ServiceWrite {
    /**
     * Runs a write, then keeps the server's answer: the service's own saved copy, the list of services and the next service. All of it is
     * saved under the church `scope` the write was made for, and only while that scope is still current (asked before the write's answer
     * is kept, before each refreshing call and before each save), so a switch in between saves nothing under the new church.
     */
    suspend fun run(
        api: WorshipHub,
        saved: SavedStore,
        scopes: ScopeTracker,
        scope: ChurchScope,
        today: String = WorshipHub.today(),
        work: suspend (WorshipHub) -> Service?,
    ): ServiceWriteResult {
        val church = scope.churchId
        fun holds() = church != null && scopes.isCurrent(scope)
        fun key(name: String) = SavedKey.prefix(church!!) + name
        val written = work(api)
        if (!holds()) return ServiceWriteResult(written, false, null, false)
        if (written != null) saved.save(Service.serializer(), key(SavedKey.service(written.id)), written)
        var next: Service? = null
        var nextKnown = false
        // the list and the next service follow the change; a failure here leaves the old copies (the write itself worked)
        try {
            val list = api.services()
            if (holds()) saved.save(ListSerializer(ServiceSummary.serializer()), key(SavedKey.SERVICES), list)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        if (holds()) {
            try {
                val upcoming = api.nextService(today)
                if (holds()) {
                    next = upcoming
                    nextKnown = true
                    if (upcoming != null) {
                        saved.save(Service.serializer(), key(SavedKey.NEXT), upcoming)
                        saved.save(Service.serializer(), key(SavedKey.service(upcoming.id)), upcoming)
                    } else {
                        saved.remove(key(SavedKey.NEXT))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        return ServiceWriteResult(written, holds(), next, nextKnown)
    }
}
