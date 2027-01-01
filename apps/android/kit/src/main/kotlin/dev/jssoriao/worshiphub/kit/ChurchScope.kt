package dev.jssoriao.worshiphub.kit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    /**
     * A library choice was asked for (tapped or confirmed): every answer asked before is stale from now on, the church on
     * screen stays until the choice lands. The claim is what [ChoiceQueue] and [land] check later.
     */
    @Synchronized
    fun claim(): ChurchScope = ChurchScope(current.churchId, current.generation + 1).also { current = it }
    /** True while no newer choice has been made since `claim`. */
    @Synchronized
    fun isClaimCurrent(claim: ChurchScope): Boolean = claim.generation == current.generation
    /** The choice lands: the person is in `churchId` now. Null (nothing changes) when a newer choice was made meanwhile. */
    @Synchronized
    fun land(claim: ChurchScope, churchId: String?): ChurchScope? =
        if (claim.generation == current.generation) ChurchScope(churchId, claim.generation).also { current = it } else null
    /** The token as it is now, for [ChoiceQueue.run]. */
    @Synchronized
    fun token(): LibraryToken = LibraryToken(current.generation)
}
/**
 * Which library's answers an async loader may still write: a number that goes up with every library choice (a church, this
 * device, signing in or out) when it is asked for. Capture it before the first wait, ask [isCurrent] after.
 */
data class LibraryToken(val generation: Long = 0) {
    fun advanced() = LibraryToken(generation + 1)
    fun isCurrent(captured: LibraryToken) = captured.generation == generation
}
/**
 * Library choices in one order. Each choice takes its token when it is asked for; a job runs in its turn, but only if no newer
 * choice has been made since, so a church switch still waiting can never override a later "On This Device" or a later
 * church, and the job that is running checks the token itself before it writes anything.
 */
class ChoiceQueue {
    private val lock = Mutex() // fair: first asked, first served
    /** True when `work` ran; false when a newer choice overtook this one while it waited. */
    suspend fun run(captured: LibraryToken, current: () -> LibraryToken, work: suspend () -> Unit): Boolean = lock.withLock {
        if (!current().isCurrent(captured)) return@withLock false
        work()
        true
    }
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
