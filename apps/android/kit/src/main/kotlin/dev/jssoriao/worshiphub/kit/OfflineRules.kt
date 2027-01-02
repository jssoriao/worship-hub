package dev.jssoriao.worshiphub.kit
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
/** The keys the app's saved answers use. One place, so what a screen writes and what Storage and the offline switch read cannot drift. */
object SavedKey {
    const val SONGS = "songs"
    const val SERVICES = "services"
    const val NEXT = "next"
    const val ACCOUNT = "account"
    const val CHURCHES = "churches"
    const val LEASE = "lease"
    /** whether the person may plan services in the church (the server's last answer) */
    const val PLAN_SERVICES = "permission.service.plan"
    fun service(id: String) = "service/$id"
    fun songs(church: String) = "$church/$SONGS"
    fun prefix(church: String) = "$church/"
}
/**
 * How long a church library may be opened with no word from the server. A church the person left is gone on the server's
 * side the moment they are removed; this bounds how long a phone that never goes online keeps its copies. Times are
 * milliseconds since 1970 (the wall clock, with a one-day tolerance for a clock set back).
 */
@Serializable
data class SessionLease(
    /** when the server last answered that the session is alive */
    val confirmedAt: Long,
    /** when the server says the session ends (as last reported) */
    val expiresAt: Long? = null,
) {
    /** Church libraries may open (offline) only while the last confirmation is under 14 days old, the session's last known end has not passed, and the clock has not been set back. */
    fun allowsChurches(now: Long = System.currentTimeMillis()): Boolean {
        // a clock corrected by a few hours must not wipe the saved churches: only a clearly earlier clock is refused
        if (now < confirmedAt - DAY) return false
        if (now - confirmedAt >= OFFLINE_CHURCH_LIMIT) return false
        if (expiresAt != null && now >= expiresAt) return false
        return true
    }
    companion object {
        const val DAY = 86_400_000L
        /** 14 days since the server last confirmed the session */
        const val OFFLINE_CHURCH_LIMIT = 14 * DAY
        /** The server just confirmed the session: the 14 days start again. */
        fun confirmed(account: Account, now: Long = System.currentTimeMillis()) = SessionLease(now, account.sessionExpiresAt)
        /**
         * A phone updated from a build with no lease: the first lease starts when the saved account was saved (the last time the
         * server was reached). Null when no account was ever saved: there is nothing to lapse.
         */
        fun migrated(accountSavedAt: Long?, account: Account?): SessionLease? =
            if (accountSavedAt == null || account == null) null else SessionLease(accountSavedAt, account.sessionExpiresAt)
    }
}
/** What a start does, from what is stored and what the server said. */
enum class StartPlan {
    /** the saved church, refreshed (the server confirmed the session) */
    ShowChurch,
    /** the server confirmed the session but the account has no church yet */
    Picker,
    /** the session ended: forget it, show this device's songs */
    SignOut,
    /** no word from the server: the saved church */
    ShowSavedChurch,
    /** no word from the server and nothing saved: this device's songs, the session kept, the offline note shown */
    ShowDevice,
    /** no word from the server for too long (or the session's end passed): church data goes, this device's songs open */
    Lapse;
    sealed interface Outcome {
        data class Confirmed(val hasChurch: Boolean) : Outcome
        data object Ended : Outcome
        data object Unreachable : Outcome
    }
    companion object {
        fun decide(hasSavedChurch: Boolean, leaseAllows: Boolean, outcome: Outcome): StartPlan = when (outcome) {
            is Outcome.Confirmed -> if (outcome.hasChurch) ShowChurch else Picker
            Outcome.Ended -> SignOut
            Outcome.Unreachable -> if (!leaseAllows) Lapse else if (hasSavedChurch) ShowSavedChurch else ShowDevice
        }
    }
}
/** Choosing a church when the server cannot be told. */
sealed interface OfflineSwitch {
    /** show the saved church, and tell the server when it can be reached */
    data object SwitchLocally : OfflineSwitch
    /** stay where the person is, and say why */
    data class Refuse(val message: String) : OfflineSwitch
    /** not an offline matter (the error is shown as it is, or ends the session) */
    data object Propagate : OfflineSwitch
    /** the 14 days are over: church data goes */
    data object Lapse : OfflineSwitch
    companion object {
        fun nothingSaved(churchName: String) = "Nothing saved for $churchName yet. Connect once to open it."
        fun plan(churchName: String, hasSavedSongs: Boolean, leaseAllows: Boolean, error: Throwable): OfflineSwitch = when {
            !error.isUnreachable -> Propagate
            !leaseAllows -> Lapse
            hasSavedSongs -> SwitchLocally
            else -> Refuse(nothingSaved(churchName))
        }
        /** Returning to the church already on the account with no signal: its saved list must exist, else the message (null = go ahead). */
        fun returnRefusal(churchName: String, hasSavedSongs: Boolean, offline: Boolean): String? =
            if (offline && !hasSavedSongs) nothingSaved(churchName) else null
        /** The 14-day lease renews only when the server really answered this choice (not a return to the church already on the account, not a local switch). */
        fun renewsLease(askedServer: Boolean, offlineLanding: Boolean) = askedServer && !offlineLanding

        /** Whether the person was removed from the church (the server said so when it was told). */
        fun wasRemoved(error: Throwable) = error is ApiError.NotInChurch
    }
}
/**
 * What a failed or odd answer means for the session. Only a definite answer from our API that the session ended signs the
 * person out; a timeout, no network, a 5xx, a captive portal's page or garbage never does.
 */
enum class SessionVerdict {
    /** the server said the session is over (401 in our JSON shape, or the session answered `null`) */
    Ended,
    /** the network is not there */
    Offline,
    /** the server (or something in between) did not give a usable answer */
    Unavailable;
    companion object {
        /** A plain HTTP answer. `ourJson`: the body is the API's own JSON, not a page from a proxy or portal. */
        fun classify(status: Int, ourJson: Boolean) = if (status == 401 && ourJson) Ended else Unavailable
        fun classify(error: Throwable): SessionVerdict = when {
            error is ApiError.SignedOut -> Ended
            error is ApiError.Offline || error is IOException -> Offline
            else -> Unavailable
        }
        /** Whether a Content-Type header value says the body is JSON. */
        fun isJson(contentType: String?) = contentType.orEmpty().lowercase().contains("json")

        /**
         * Whether an answer is the API's own error shape: a JSON content type and a body that is an object with an `error`
         * string. A header alone is not enough (a proxy can label anything JSON); empty, malformed, array or wrong-shaped
         * bodies are not ours.
         */
        fun isOurs(contentType: String?, body: String?): Boolean {
            if (!isJson(contentType) || body == null) return false
            val obj = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return false
            return (obj["error"] as? JsonPrimitive)?.isString == true
        }
    }
}
/**
 * Offline, or the server could not give a usable answer (5xx, a page that is not ours, garbage, a church that could not be
 * put in step): the screens show what is saved and a calm offline note, never raw text and never a sign-out.
 */
val Throwable.isUnreachable: Boolean
    get() = when (this) {
        is ApiError -> this is ApiError.Offline || this is ApiError.Unreachable || this is ApiError.ChurchNotSynced
        is IOException, is SerializationException -> true
        else -> false
    }
/** Whether a network is usable now: it reaches the internet and the system has checked that it does. */
object UsableNetwork {
    /** The network just became usable (lost then back, or a captive portal cleared): time to try again. */
    fun becameUsable(wasUsable: Boolean, isUsable: Boolean) = !wasUsable && isUsable
}
/** The words of the offline note on Songs and Services. */
object OfflineNote {
    /** the saved list is named by its date once it is over a day old */
    const val STALE_AFTER = 86_400_000L
    /**
     * "Switching to <church>…" while a live switch request runs; "Offline · showing saved copy" when the last request could not
     * reach the server, with "from <date>" when the saved song list is over a day old; null when there is nothing to say.
     */
    fun text(offline: Boolean, switchingTo: String?, savedAt: Long?, now: Long, format: (Long) -> String): String? = when {
        switchingTo != null -> "Switching to $switchingTo…"
        !offline -> null
        savedAt != null && now - savedAt > STALE_AFTER -> "Offline · showing saved copy from ${format(savedAt)}"
        else -> "Offline · showing saved copy"
    }
}

/**
 * What a song file answer (chart, analysis, manifest, stem) must look like before it replaces or deletes the saved copy. A
 * captive portal or proxy can answer any address with a 200 page, a redirect or a 404 page: those are "offline", never data.
 */
object FileAnswer {
    /** The body of a 200 for the song file `path`, when it can be kept. `sameAddress`: no redirect carried it elsewhere. */
    fun keepable(path: String, contentType: String?, body: ByteArray, sameAddress: Boolean): Boolean {
        if (!sameAddress) return false
        val type = contentType.orEmpty().lowercase()
        if (type.contains("html")) return false
        if (path.endsWith(".json")) {
            return runCatching { Json.parseToJsonElement(body.toString(Charsets.UTF_8)) is JsonObject }.getOrDefault(false)
        }
        // a chart is text: a page that starts like a web page is not one
        val head = body.copyOf(minOf(body.size, 64)).toString(Charsets.UTF_8).trimStart().lowercase()
        return !(head.startsWith("<!doctype") || head.startsWith("<html"))
    }
    /** A 200 for a stem: audio, not a page or JSON, from the address asked for, as long as the server said. */
    fun audioKeepable(contentType: String?, sameAddress: Boolean): Boolean {
        val type = contentType.orEmpty().lowercase()
        return sameAddress && !type.contains("html") && !type.contains("json") && !type.startsWith("text/")
    }
    /** Whether a 404 is our Worker saying the file is gone: its own "Not Found" text or its JSON error, not a page from a portal. */
    fun isGone(contentType: String?, body: String?): Boolean {
        val type = contentType.orEmpty().lowercase()
        if (SessionVerdict.isOurs(contentType, body)) return true
        return type.startsWith("text/plain") && body?.trim().equals("Not Found", ignoreCase = true)
    }
}
