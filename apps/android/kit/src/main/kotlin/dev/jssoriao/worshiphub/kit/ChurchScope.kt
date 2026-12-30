package dev.jssoriao.worshiphub.kit

/**
 * Which library an answer was asked for: the church (null: none, or the device) and a number that goes up whenever the
 * person's place changes (sign-in, sign-out, the device list, another church, a lost session). A loader captures the scope
 * before its first wait and keeps what it got only while the scope is still the current one, under the captured church's
 * key. A slow answer for church A is therefore never shown or saved as church B's, or the device's.
 */
data class ChurchScope(val churchId: String?, val generation: Long)

/** Holds the current [ChurchScope]. One for the whole app. */
class ScopeTracker {
    private var current = ChurchScope(null, 0)

    @Synchronized
    fun capture(): ChurchScope = current

    /** The person moved (to `churchId`, or to no church): everything asked before is stale. */
    @Synchronized
    fun advance(churchId: String?): ChurchScope = ChurchScope(churchId, current.generation + 1).also { current = it }

    @Synchronized
    fun isCurrent(scope: ChurchScope): Boolean = scope == current
}

/** A library the person can look at: this device's songs or a church's. */
sealed interface Library {
    data object Device : Library
    data class Church(val id: String?) : Library
}

/**
 * Switching between libraries closes the open song, so it asks first, and only when the open song belongs to another
 * library than the destination ("Stop playing <title>?"). The switch asked for is kept here before the question shows, so
 * the dialog going away cannot lose it; Cancel drops it and changes nothing.
 */
class LibrarySwitch<A> {
    class Pending<A>(val title: String, val destination: Library, val action: A)

    var pending: Pending<A>? = null
        private set

    /** True when the switch can go ahead now; false when it waits for an answer ([pending] holds it). */
    fun request(open: Library?, destination: Library, openTitle: String, action: A): Boolean {
        if (!needsConfirmation(open, destination)) return true
        pending = Pending(openTitle, destination, action)
        return false
    }

    /** The person said Stop: gives the waiting switch (once). */
    fun confirm(): Pending<A>? = pending.also { pending = null }

    fun cancel() {
        pending = null
    }

    companion object {
        fun needsConfirmation(open: Library?, destination: Library) = open != null && open != destination
    }
}

/** Which remembered per-song settings survive a sign-out: a device song's, and the chart display settings (not tied to any song). */
object SongPrefsRules {
    fun keepOnSignOut(key: String): Boolean {
        if (key.startsWith("chart.")) return true
        val id = key.substringAfter('.', "")
        return (key.startsWith("key.") || key.startsWith("tempo.")) && DeviceId.looksLikeDevice(id)
    }
}
