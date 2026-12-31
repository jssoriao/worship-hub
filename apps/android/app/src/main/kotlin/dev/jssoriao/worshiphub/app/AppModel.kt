package dev.jssoriao.worshiphub.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jssoriao.worshiphub.kit.Account
import dev.jssoriao.worshiphub.kit.ApiError
import dev.jssoriao.worshiphub.kit.Church
import dev.jssoriao.worshiphub.kit.DeviceLibrary
import dev.jssoriao.worshiphub.kit.isOnDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.jssoriao.worshiphub.kit.ServiceSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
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

    /** songs on this device only: no account, outside every church */
    val device = DeviceLibrary(File(context.filesDir, "device"))

    /** a signed-in person chose this device's songs instead of a church */
    var onDevice by mutableStateOf(false)
        private set

    /** the sign-in screen, over the device's songs */
    var showingSignIn by mutableStateOf(false)

    /** stems are being copied in */
    var importing by mutableStateOf(false)
        private set

    /** The device's songs are on screen: nobody is signed in, or the person chose them. */
    val showingDevice: Boolean get() = phase == Phase.SignedOut || onDevice
    val isSignedIn: Boolean get() = account != null

    /** the open song, docked on every screen */
    val player = PlayerModel(
        context, api, saved, StemFiles(api, File(context.cacheDir, "stems")), device, SongPrefs(context), OfflinePrefs(context), Connection(context),
    )

    private var lastLoad = 0L

    val activeChurch: Church? get() = churches.firstOrNull { it.id == account?.activeChurchId }

    private val scope = MainScope()
    private val connection = Connection(context)
    private var preparing: Job? = null

    // Saved answers

    /** Where an answer about the active church is saved (a church switch never shows another church's copy). */
    fun savedKey(name: String) = "${account?.activeChurchId ?: "none"}/$name"

    /** The saved copy of an answer about the active church, if any. */
    fun <T> savedValue(serializer: KSerializer<T>, name: String): T? = saved.value(serializer, savedKey(name))
    /**
     * Every song title this device can name: the saved song list of each church, this device's own songs, and what is on screen. The storage list
     * uses it, because it shows what is saved for the church while the screen may be showing this device's songs (or the other way round).
     */
    suspend fun knownTitles(): Map<String, String> {
        val onScreen = songs
        val onChurches = churches
        return withContext(Dispatchers.IO) {
            val titles = mutableMapOf<String, String>()
            // the saved song list of every church this person is in: files are kept by song id, whichever church the song belongs to
            for (church in onChurches) saved.value(SONGS, "${church.id}/songs").orEmpty().forEach { titles[it.id] = it.title }
            device.list().forEach { titles[it.song.id] = it.song.title }
            onScreen.forEach { titles[it.id] = it.title }
            titles
        }
    }

    /** Asks the server, and saves what it answers (for showing at once next time, and offline). */
    suspend fun <T> fresh(serializer: KSerializer<T>, name: String, fetch: suspend () -> T): T =
        fetch().also { saved.save(serializer, savedKey(name), it) }

    // This device's songs

    /** Shows the device's songs (and closes a church's open song). */
    suspend fun openDevice() {
        if (player.song?.isOnDevice == false) {
            player.close()
            showingPlayer = false
        }
        if (isSignedIn) onDevice = true
        reloadDevice()
    }

    private suspend fun reloadDevice() {
        songs = withContext(Dispatchers.IO) { device.list().map { it.song } }
        reopenSongs()
    }

    /** Imports stems as one song of this device (a folder's audio, its subfolders groups; or picked files). */
    suspend fun importSong(found: List<DeviceLibrary.Found>, title: String) {
        problem = null
        importing = true
        try {
            withContext(Dispatchers.IO) { device.import(found, title) }
            reloadDevice()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            problem = e.shownMessage
        } finally {
            importing = false
        }
    }

    suspend fun removeDeviceSong(song: Song) {
        if (player.song?.id == song.id) player.dismiss()
        withContext(Dispatchers.IO) { device.remove(song.id) }
        reloadDevice()
    }

    /** Nobody is signed in: the device's songs. */
    private suspend fun showSignedOut() {
        onDevice = false
        phase = Phase.SignedOut
        reloadDevice()
    }

    /** A debug launch's song, else the one open last time, back in the dock (not playing). */
    private fun reopenSongs() {
        DebugLaunch.practice?.let { id ->
            DebugLaunch.practice = null
            songs.firstOrNull { it.id == id || (id == "first" && it.hasStems) }?.let {
                player.open(it)
                showingPlayer = DebugLaunch.sheet
            }
        }
        if (player.song == null) player.lastSongId?.let { last -> songs.firstOrNull { it.id == last && it.hasStems }?.let { player.open(it) } }
    }

    // Start and sign-in

    suspend fun start() {
        problem = null
        lastLoad = System.currentTimeMillis()
        if (api.hasSession && account == null) {
            // shown at once (also offline) while the session is checked
            account = saved.value(Account.serializer(), "account")
            churches = saved.value(ListSerializer(Church.serializer()), "churches").orEmpty()
            if (activeChurch != null) {
                songs = savedValue(SONGS, "songs").orEmpty()
                phase = Phase.Ready
            }
        }
        try {
            val found = api.account()
            if (found == null) {
                forget()
                showSignedOut()
                return
            }
            account = found
            saved.save(Account.serializer(), "account", found)
            churches = api.churches()
            saved.save(ListSerializer(Church.serializer()), "churches", churches)
            if (activeChurch == null) {
                phase = Phase.ChoosingChurch
            } else {
                phase = Phase.Ready
                loadSongs()
            }
        } catch (_: ApiError.SignedOut) {
            forget()
            showSignedOut()
        } catch (e: Exception) {
            if (e is ApiError.Offline && phase == Phase.Ready) {
                // no network: the saved list, and the open song back in the dock
                loadSongs()
                return
            }
            // offline at launch with nothing saved: the library says what is wrong
            if (api.hasSession) {
                problem = e.shownMessage
                phase = Phase.Ready
            } else {
                // nobody signed in: the device's songs need no network
                showSignedOut()
            }
        }
    }

    /** The app came back to the screen: check what changed (at most every 30 s). */
    suspend fun refresh() {
        if (phase != Phase.Ready || onDevice || loadingSongs || System.currentTimeMillis() - lastLoad < 30_000) return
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
            // a device song stays open only on the device's list
            if (player.song?.isOnDevice == true) player.close()
            onDevice = false
            showingSignIn = false
            start()
        } catch (e: Exception) {
            problem = e.shownMessage
        }
    }

    suspend fun signOut() {
        showingPlayer = false
        api.signOut()
        forget()
        showSignedOut()
    }

    /** Nothing of the person stays on the device: saved answers, stems, per-song settings. */
    private fun forget() {
        preparing?.cancel()
        player.forgetEverything()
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
            onDevice = false
            account = api.account()
            account?.let { saved.save(Account.serializer(), "account", it) }
            songs = savedValue(SONGS, "songs").orEmpty()
            nextService = null
            phase = Phase.Ready
            loadSongs()
        } catch (_: ApiError.SignedOut) {
            showSignedOut()
        } catch (e: Exception) {
            problem = e.shownMessage
        }
    }

    suspend fun loadSongs() {
        if (showingDevice) {
            reloadDevice()
            return
        }
        loadingSongs = true
        lastLoad = System.currentTimeMillis()
        if (songs.isEmpty()) songs = savedValue(SONGS, "songs").orEmpty()
        try {
            songs = fresh(SONGS, "songs") { api.songs() }
            problem = null
        } catch (_: ApiError.SignedOut) {
            signOut()
            return
        } catch (_: ApiError.NoActiveChurch) {
            phase = Phase.ChoosingChurch
            return
        } catch (e: Exception) {
            // offline with a saved list: show it, quietly
            problem = if (e is ApiError.Offline && songs.isNotEmpty()) null else e.shownMessage
        } finally {
            loadingSongs = false
        }
        reopenSongs()
        loadNextService()
    }

    // The next service, ready on the device

    private suspend fun loadNextService() {
        if (nextService == null) nextService = savedValue(Service.serializer(), "next")
        try {
            val found = api.nextService()
            nextService = found
            if (found != null) {
                saved.save(Service.serializer(), savedKey("next"), found)
                // its page opens offline too
                saved.save(Service.serializer(), savedKey("service/${found.id}"), found)
            } else {
                saved.remove(savedKey("next"))
            }
            // the services list opens offline too
            fresh(ListSerializer(ServiceSummary.serializer()), "services") { api.services() }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // offline: the saved copies stay
        }
        tidy()
        prepareNextService()
    }

    /** Songs that stay on the device: the next service's and the open one. */
    private val kept: Set<String> get() = serviceSongIds + listOfNotNull(player.song?.id)

    /** Old and least played songs go (5 days unplayed, then the least recently played while over 1 GB). */
    fun tidy() {
        // a stem two songs share (the same song in two churches) is kept once
        player.files.dedupe()
        player.files.tidy(keep = kept)
    }

    /**
     * Saves the next service's charts, analyses and manifests (small), so its songs open at once and on stage with no
     * network. Their stems download when each song is opened.
     */
    private fun prepareNextService() {
        if (nextService == null || preparing?.isActive == true || !connection.online) return
        val ids = serviceSongIds
        val list = songs.filter { it.id in ids }
        preparing = scope.launch {
            for (song in list) {
                for (path in listOfNotNull("chart.pro", "analysis.json", if (song.hasStems) "stems/manifest.json" else null)) {
                    try {
                        saved.refreshFile(api, song.id, path)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (e is ApiError.Offline) return@launch
                    }
                }
            }
        }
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

private val SONGS = ListSerializer(Song.serializer())
