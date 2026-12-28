package dev.jssoriao.worshiphub.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jssoriao.worshiphub.kit.Account
import dev.jssoriao.worshiphub.kit.ApiError
import dev.jssoriao.worshiphub.kit.Church
import dev.jssoriao.worshiphub.kit.SavedStore
import dev.jssoriao.worshiphub.kit.StemFiles
import java.io.File
import dev.jssoriao.worshiphub.kit.Service
import dev.jssoriao.worshiphub.kit.ServiceItem
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.WorshipHub
import dev.jssoriao.worshiphub.kit.shownMessage

/** What the app shows, and the calls behind it. One for the whole app. */
class AppModel(val api: WorshipHub, context: Context) {
    enum class Phase {
        Starting,
        SignedOut,

        /** signed in, but the session has no church yet (or the one it had is gone) */
        ChoosingChurch,
        Ready,
    }

    var phase by mutableStateOf(Phase.Starting)
        private set
    var account by mutableStateOf<Account?>(null)
        private set
    var churches by mutableStateOf<List<Church>>(emptyList())
        private set
    var songs by mutableStateOf<List<Song>>(emptyList())
        private set
    var loadingSongs by mutableStateOf(false)
        private set

    /** The last failure, shown where it happened; cleared by the next try. */
    var problem by mutableStateOf<String?>(null)

    /** the full player is open over the screens (the docked bar opens it) */
    var showingPlayer by mutableStateOf(false)

    /** the next service (its songs are kept on the device) */
    var nextService by mutableStateOf<Service?>(null)
        private set

    /** the API's small answers and song files, kept for showing at once and offline */
    val saved = SavedStore(File(context.filesDir, "saved"))

    /** the open song, docked on every screen */
    val player = PlayerModel(
        context, api, saved, StemFiles(api, File(context.cacheDir, "stems")), SongPrefs(context), OfflinePrefs(context), Connection(context),
    )

    private var lastLoad = 0L

    val activeChurch: Church? get() = churches.firstOrNull { it.id == account?.activeChurchId }

    // Start and sign-in

    suspend fun start() {
        problem = null
        lastLoad = System.currentTimeMillis()
        try {
            val found = api.account()
            if (found == null) {
                forget()
                phase = Phase.SignedOut
                return
            }
            account = found
            churches = api.churches()
            if (activeChurch == null) {
                phase = Phase.ChoosingChurch
            } else {
                phase = Phase.Ready
                loadSongs()
            }
        } catch (_: ApiError.SignedOut) {
            forget()
            phase = Phase.SignedOut
        } catch (e: Exception) {
            // offline at launch with a stored session: show the library, which says what is wrong
            problem = e.shownMessage
            phase = if (api.hasSession) Phase.Ready else Phase.SignedOut
        }
    }

    /** The app came back to the screen: check what changed (at most every 30 s). */
    suspend fun refresh() {
        if (phase != Phase.Ready || loadingSongs || System.currentTimeMillis() - lastLoad < 30_000) return
        loadSongs()
    }

    suspend fun requestCode(email: String): Boolean {
        problem = null
        return try {
            api.requestCode(email.trim())
            true
        } catch (e: Exception) {
            problem = e.shownMessage
            false
        }
    }

    suspend fun signIn(email: String, code: String) {
        problem = null
        try {
            api.signIn(email.trim(), code)
            start()
        } catch (e: Exception) {
            problem = e.shownMessage
        }
    }

    suspend fun signOut() {
        showingPlayer = false
        player.forgetEverything()
        api.signOut()
        forget()
        phase = Phase.SignedOut
    }

    /** Nothing of the church stays on the device. */
    private fun forget() {
        saved.removeAll()
        account = null
        churches = emptyList()
        songs = emptyList()
        nextService = null
    }

    // Church and songs

    suspend fun choose(church: Church) {
        problem = null
        try {
            api.setActiveChurch(church.id)
            // songs belong to a church: the open one closes
            player.close()
            showingPlayer = false
            account = api.account()
            songs = emptyList()
            nextService = null
            phase = Phase.Ready
            loadSongs()
        } catch (_: ApiError.SignedOut) {
            phase = Phase.SignedOut
        } catch (e: Exception) {
            problem = e.shownMessage
        }
    }

    suspend fun loadSongs() {
        loadingSongs = true
        lastLoad = System.currentTimeMillis()
        try {
            songs = api.songs()
            problem = null
        } catch (_: ApiError.SignedOut) {
            signOut()
            return
        } catch (_: ApiError.NoActiveChurch) {
            phase = Phase.ChoosingChurch
            return
        } catch (e: Exception) {
            problem = e.shownMessage
        } finally {
            loadingSongs = false
        }
        DebugLaunch.practice?.let { id ->
            DebugLaunch.practice = null
            songs.firstOrNull { it.id == id || (id == "first" && it.hasStems) }?.let {
                player.open(it)
                showingPlayer = DebugLaunch.sheet
            }
        }
        // the song that was open last time comes back to the dock, not playing
        if (player.song == null) player.lastSongId?.let { last -> songs.firstOrNull { it.id == last && it.hasStems }?.let { player.open(it) } }
        loadNextService()
    }

    private suspend fun loadNextService() {
        nextService = runCatching { api.nextService() }.getOrElse { nextService }
    }

    // One song, checked again

    /** Charts redraw when this goes up for their song. */
    var chartRevision by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    /**
     * Asks the server again for a song's chart, analysis and stems manifest; what changed is shown at once (an open song
     * reopens at the same place, paused). Says what happened, in a few words.
     */
    suspend fun refreshSong(song: Song): String {
        val before = listOf("chart.pro", "analysis.json", "stems/manifest.json").map { saved.file(song.id, it)?.contentHashCode() }
        return try {
            val chart = saved.refreshFile(api, song.id, "chart.pro")?.contentHashCode()
            val analysis = saved.refreshFile(api, song.id, "analysis.json")?.contentHashCode()
            val manifest = if (song.hasStems) saved.refreshFile(api, song.id, "stems/manifest.json")?.contentHashCode() else before[2]
            val chartChanged = chart != before[0] || analysis != before[1]
            if (chartChanged) chartRevision = chartRevision + (song.id to (chartRevision[song.id] ?: 0) + 1)
            if (manifest != before[2] && player.song?.id == song.id) player.reopen()
            if (chartChanged || manifest != before[2]) "Updated" else "Up to date"
        } catch (e: Exception) {
            e.shownMessage
        }
    }

    /** Songs of the next service (their charts and analyses will be kept on the device). */
    val serviceSongIds: Set<String>
        get() = nextService?.items.orEmpty().filter { it.kind == ServiceItem.Kind.Song && !it.archived }.mapNotNull { it.songId }.toSet()
}
