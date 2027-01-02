package dev.jssoriao.worshiphub.kit

import kotlinx.serialization.Serializable

/** The signed-in person, and the church their session is in now (null until a church is chosen). */
@Serializable
data class Account(
    val id: String,
    val name: String,
    val email: String,
    val activeChurchId: String?,
    /** when the server says the session ends (milliseconds since 1970); null in accounts saved by older builds */
    val sessionExpiresAt: Long? = null,
)

/** A church the person belongs to. */
@Serializable
data class Church(val id: String, val name: String, val slug: String)

/** A song of the active church. `hasStems` is false for a song that has a chart but no stems (yet). */
@Serializable
data class Song(
    val id: String,
    val title: String,
    val artist: String? = null,
    val key: String? = null,
    val bpm: Double? = null,
    val meter: Int? = null,
    val hasStems: Boolean = false,
)

/**
 * A service of the active church: one gathering on a date, with an optional time. Dates and times are wall-clock values
 * ("2027-01-03", "09:30"), no time zone. `songs`: how many songs its setlist has.
 */
@Serializable
data class ServiceSummary(val id: String, val date: String, val time: String?, val title: String?, val notes: String?, val songs: Int)

/**
 * A line of a service: a song (in the key the service plays it), a plain item (prayer, offering), a header that groups the
 * lines under it, or an assignment (who serves where). Assignments are not part of the order.
 */
@Serializable
data class ServiceItem(
    val id: String,
    val kind: Kind,
    val songId: String?,
    val title: String,
    /** the day's key; null for the song's own */
    val key: String?,
    val songKey: String?,
    /** the song is archived: the line keeps its name, but nothing of the song can be opened */
    val archived: Boolean,
    val notes: String?,
    val links: List<Link>,
    /** who serves (an assignment), by name */
    val people: List<String>,
    /** the member id of each person in [people] (null: a name typed in); empty in a copy saved by an older app */
    val peopleIds: List<String?> = emptyList(),
) {
    @Serializable
    enum class Kind { Song, Item, Header, Assignment }

    @Serializable
    data class Link(val url: String, val label: String)
}

@Serializable
data class Service(val id: String, val date: String, val time: String?, val title: String?, val notes: String?, val items: List<ServiceItem>) {
    /** the order of the service (songs, items, headers), without the assignments */
    val order: List<ServiceItem> get() = items.filter { it.kind != ServiceItem.Kind.Assignment }
    val assignments: List<ServiceItem> get() = items.filter { it.kind == ServiceItem.Kind.Assignment }
}

/** Why a call did not work, in words a person can be shown. */
sealed class ApiError(message: String) : Exception(message) {
    /** The session has ended (signed out elsewhere, removed from the church, expired): sign in again. */
    data object SignedOut : ApiError("You're signed out. Sign in again.")

    /** The session has no church yet: choose one. */
    data object NoActiveChurch : ApiError("Choose a church first.")
    data object WrongCode : ApiError("That code is wrong, expired or already used. Check it, or ask for a new code.")
    data object TooManyTries : ApiError("Too many tries. Wait a few minutes and try again.")
    data object Offline : ApiError("You're offline.")
    /**
     * The server (or something in between) did not give a usable answer: a 5xx, a timeout, a page that is not ours, a body
     * that cannot be read. Treated like offline: the saved copy shows, the session stays.
     */
    data object Unreachable : ApiError("You're offline.")
    /** The server said the person may not plan services in this church (a 403 on a write): the edit controls go. */
    data object NotAllowedToPlan : ApiError("You can't plan services here.")
    /** The library changed (a church switch) between the tap and the write: nothing was sent. */
    data object ChurchChanged : ApiError("The church changed before this was saved. Nothing was saved.")
    /** The person is no longer in the church (the server refused to make it the session's church). */
    data object NotInChurch : ApiError("You're not in that church.")
    /** The server could not be put on the church the person chose (no network): nothing church-related is asked meanwhile. */
    data object ChurchNotSynced : ApiError("You're offline.")

    /** The server's own message (already written for people). */
    class Refused(message: String) : ApiError(message)
    class Unexpected(val status: Int) : ApiError("Something went wrong. Try again.")
}

/** The words to show for any failure. */
val Throwable.shownMessage: String
    get() = when {
        this is ApiError -> message!!
        isUnreachable -> ApiError.Offline.message!!
        else -> "Something went wrong. Try again."
    }
