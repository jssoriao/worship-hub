package dev.jssoriao.worshiphub.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jssoriao.worshiphub.app.screens.StemImport
import dev.jssoriao.worshiphub.kit.Account
import dev.jssoriao.worshiphub.kit.ApiError
import dev.jssoriao.worshiphub.kit.Church
import dev.jssoriao.worshiphub.kit.ChurchScope
import dev.jssoriao.worshiphub.kit.DeviceLibrary
import dev.jssoriao.worshiphub.kit.DisplayName
import dev.jssoriao.worshiphub.kit.EditorExit
import dev.jssoriao.worshiphub.kit.ImportRules
import dev.jssoriao.worshiphub.kit.Library
import dev.jssoriao.worshiphub.kit.LibrarySwitch
import dev.jssoriao.worshiphub.kit.SavedStore
import dev.jssoriao.worshiphub.kit.ScopeTracker
import dev.jssoriao.worshiphub.kit.Service
import dev.jssoriao.worshiphub.kit.ServiceItem
import dev.jssoriao.worshiphub.kit.ServiceSummary
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.StemFiles
import dev.jssoriao.worshiphub.kit.WorshipHub
import dev.jssoriao.worshiphub.kit.isOnDevice
import dev.jssoriao.worshiphub.music.BeatGrid
import dev.jssoriao.worshiphub.kit.shownMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.util.UUID

/** What the app shows, and the calls behind it. One for the whole app. */
class AppModel(val api: WorshipHub, private val context: Context) {
    enum class Phase {
        Starting,
        SignedOut,

        /** signed in, but the session has no church yet (or the one it had is gone) */
        ChoosingChurch,
        Ready,
    }

    /** An answer arrived after the person moved to another library: it is dropped, not shown or saved. */
    class Superseded : Exception("The library changed")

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

    /** The import sheet and the Name the Song dialog: they show on any screen (a share can arrive on any of them). */
    val importState = StemImport()

    /** Device songs that do not open (damaged, or written by a newer app): only Delete is offered. */
    var brokenSongs by mutableStateOf<List<DeviceLibrary.Broken>>(emptyList())
        private set

    /** The person may edit charts in the active church (the server said so; false on any doubt, offline, or on the device). */
    var canEditCharts by mutableStateOf(false)
        private set

    /** The device's songs are on screen: nobody is signed in, or the person chose them. */
    val showingDevice: Boolean get() = phase == Phase.SignedOut || onDevice
    val isSignedIn: Boolean get() = account != null

    /** Whether the song's chart can be edited by this person here: a device song always; a church song when the server allows. */
    fun mayEdit(song: Song): Boolean = song.isOnDevice || (!showingDevice && canEditCharts)

    /** the open song, docked on every screen */
    val player = PlayerModel(
        context, api, saved, StemFiles(api, File(context.cacheDir, "stems")), device, SongPrefs(context), OfflinePrefs(context), Connection(context),
    )
    private var lastLoad = 0L
    val activeChurch: Church? get() = churches.firstOrNull { it.id == account?.activeChurchId }
    private val scope = MainScope()
    private val connection = Connection(context)
    private var preparing: Job? = null

    /** Which library answers belong to; every church loader checks it after each wait. */
    val scopes = ScopeTracker()
    private val switchLock = Mutex()

    /** The launch sweep (stale import folders, `.staging`, `.trash`, shared copies) runs off the main thread; imports and deletes wait for it. */
    private val sweeping: Job = scope.launch(Dispatchers.IO) {
        device.cleanup()
        File(context.cacheDir, INCOMING).deleteRecursively()
        DebugLaunch.impulsePath?.let { path ->
            DebugLaunch.impulsePath = null
            val wav = dev.jssoriao.worshiphub.app.audio.DecodedStem.impulseFrame(File(path, "impulse.wav"))
            val m4a = dev.jssoriao.worshiphub.app.audio.DecodedStem.impulseFrame(File(path, "impulse.m4a"))
            android.util.Log.d("player", "impulse check wav $wav m4a $m4a difference ${kotlin.math.abs(wav - m4a)} frames")
        }
    }
    /**
     * Runs a model action on the model's own scope, so it is not cancelled when the dialog or screen that started it leaves
     * the screen because of the action itself (a confirmed switch, a delete, the first church choice).
     */
    fun run(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    // Saved answers

    /** Where an answer about a church is saved (a church switch never shows another church's copy). Defaults to the church on screen. */
    fun savedKey(name: String, churchId: String? = scopes.capture().churchId) = "${churchId ?: "none"}/$name"

    /** The saved copy of an answer about the church on screen, if any. */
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

    /**
     * Asks the server, and saves what it answers under the church it was asked for. If the person moved to another
     * library meanwhile the answer is dropped ([Superseded]): nothing is shown or saved.
     */
    suspend fun <T> fresh(serializer: KSerializer<T>, name: String, fetch: suspend () -> T): T {
        val scope = scopes.capture()
        if (scope.churchId == null) throw Superseded()
        val value = fetch()
        keep(scope, serializer, name, value)
        return value
    }

    /** Saves `value` for the church of `scope`, or throws [Superseded] when the person has moved. */
    fun <T> keep(scope: ChurchScope, serializer: KSerializer<T>, name: String, value: T) {
        if (!scopes.isCurrent(scope) || scope.churchId == null) throw Superseded()
        saved.save(serializer, savedKey(name, scope.churchId), value)
    }

    // The chart editor: every way out asks first while there are unsaved changes
    private class Exit(val action: suspend () -> Unit, val cancelled: (() -> Unit)?)
    private val exits = EditorExit<Exit>()
    /** The chart editor is on screen: the tab bar and the dock are hidden, the editor's own transport is the only one. */
    var editing by mutableStateOf(false)
        private set
    /** "Save your changes?" is waiting for an answer (the editor shows it). */
    var exitQuestion by mutableStateOf(false)
        private set
    fun editorOpened() {
        exits.opened()
        editing = true
        exitQuestion = false
    }
    fun editorClosed() {
        exits.pending?.cancelled?.invoke()
        exits.closed()
        editing = false
        exitQuestion = false
    }
    fun editorChanged(dirty: Boolean) = exits.changed(dirty)
    /**
     * Runs `action` (a way out of the editor, or a switch of library, a sign-in, a shared file) at once when nothing is
     * unsaved; else keeps it while "Save your changes?" shows. `cancelled` runs if the person cancels.
     */
    suspend fun requestEditorExit(cancelled: (() -> Unit)? = null, action: suspend () -> Unit) {
        val exit = Exit(action, cancelled)
        if (exits.request(exit)) action() else exitQuestion = true
    }
    /** The editor saved: the waiting way out goes ahead. */
    fun exitSaved() = resolve(exits.saved())
    /** Don't Save: the waiting way out goes ahead and the changes are given up. */
    fun exitDiscarded() = resolve(exits.discarded())
    fun exitCancelled() {
        val waiting = exits.pending
        exits.cancelled()
        exitQuestion = false
        waiting?.cancelled?.invoke()
    }
    private fun resolve(exit: Exit?) {
        exitQuestion = false
        if (exit != null) scope.launch { exit.action() }
    }
    // Library switches: asked first when the open song would close

    private val switches = LibrarySwitch<suspend () -> Unit>()
    private var onCancelSwitch: (() -> Unit)? = null

    /** The title in the "Stop playing …?" question, while one is waiting. */
    var switchQuestion by mutableStateOf<String?>(null)
        private set

    private fun openLibrary(): Library? = player.song?.let { if (it.isOnDevice) Library.Device else Library.Church(account?.activeChurchId) }

    private suspend fun switchTo(destination: Library, cancelled: (() -> Unit)? = null, action: suspend () -> Unit) {
        val open = openLibrary()
        if (switches.request(open, destination, player.song?.title.orEmpty(), action)) {
            action()
        } else {
            onCancelSwitch = cancelled
            switchQuestion = player.song?.title ?: ""
        }
    }

    /**
     * The person said Stop: takes the waiting switch at once, in the button's own action (before the dialog's dismissal can
     * cancel it), and clears the question. Run the result with [run].
     */
    fun takePendingSwitch(): (suspend () -> Unit)? {
        val pending = switches.confirm()
        switchQuestion = null
        onCancelSwitch = null
        return pending?.action
    }

    fun cancelSwitch() {
        switches.cancel()
        switchQuestion = null
        onCancelSwitch?.invoke()
        onCancelSwitch = null
    }

    suspend fun requestOpenDevice() = requestEditorExit { switchTo(Library.Device) { openDevice() } }

    suspend fun requestChoose(church: Church) = requestEditorExit { switchTo(Library.Church(church.id)) { choose(church) } }

    suspend fun requestSignIn() = requestEditorExit {
        switchTo(Library.Church(null)) {
            problem = null
            showingSignIn = true
        }
    }

    suspend fun requestSignOut() = requestEditorExit { signOut() }

    // This device's songs

    /** Shows the device's songs (and closes a church's open song). */
    suspend fun openDevice() = switchLock.withLock {
        scopes.advance(null)
        canEditCharts = false
        loadingSongs = false
        if (player.song?.isOnDevice == false) {
            player.close()
            showingPlayer = false
        }
        if (isSignedIn) onDevice = true
        reloadDevice()
        debugImport()
    }

    private suspend fun reloadDevice() {
        sweeping.join()
        val (list, broken) = withContext(Dispatchers.IO) { device.list().map { it.song } to device.broken() }
        songs = list
        brokenSongs = broken
        reopenSongs()
    }

    /** Imports stems as one song of this device (a folder's audio, its subfolders groups; or picked files). */
    suspend fun importSong(found: List<DeviceLibrary.Found>, title: String) = runImport { device.import(found, title) }

    /** A song with a title and a chart and no stems (stems can't be added to it later). */
    suspend fun createChartOnly(title: String, chart: String) = runImport { device.createChartOnly(title, chart) }
    /** Imports a zip that is already a file in the app's cache (the file is deleted afterwards, whatever happens). */
    suspend fun importZip(zip: File, title: String) = runImport {
        try {
            device.importZip(zip, title, copiedBytes = zip.length())
        } finally {
            zip.delete()
        }
    }

    /** How many files the last import left out (links, hidden files, other kinds): "N files weren't imported". */
    var skippedFiles by mutableStateOf(0)
    private suspend fun runImport(run: () -> DeviceLibrary.Entry) {
        problem = null
        skippedFiles = 0
        importing = true
        try {
            sweeping.join()
            val entry = withContext(Dispatchers.IO) { run() }
            skippedFiles = entry.skipped
            reloadDevice()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            problem = e.shownMessage
        } finally {
            importing = false
        }
    }

    /** A zip somebody shared to the app: copied to the cache (bounded), then the library switch is confirmed, then the name is asked. */
    suspend fun receiveShared(uri: Uri?) {
        if (uri == null) return
        // only a content address is read: nothing else is trusted or opened
        if (uri.scheme != "content") {
            problem = "Can't open that file."
            return
        }
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull().orEmpty()
        val title = DisplayName.clean(name.substringBeforeLast('.', name), "Untitled")
        val copy = copyToCache(uri) ?: return
        val ready: suspend () -> Unit = {
            openDevice()
            importState.title = title
            importState.zip = copy
        }
        requestEditorExit(cancelled = { copy.delete() }) { switchTo(Library.Device, cancelled = { copy.delete() }, action = ready) }
    }

    /** A picked or shared zip, copied into the app's cache with the import's limits (null, with `problem` set, when it could not be). */
    suspend fun copyToCache(uri: Uri): File? {
        problem = null
        importing = true
        val target = File(File(context.cacheDir, INCOMING), UUID.randomUUID().toString() + ".zip")
        return try {
            sweeping.join()
            withContext(Dispatchers.IO) {
                device.copyBounded({ context.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException() }, target, ImportRules.Limits())
            }
            target
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            target.delete()
            problem = if (e is ApiError) e.message else "Can't read that file."
            null
        } finally {
            importing = false
        }
    }

    /**
     * Deletes a device song (the person confirmed). The folder is renamed into `.trash` first; only when that worked does the
     * player close, the song's settings go and the trash get emptied. Returns whether the song is gone.
     */
    suspend fun removeDeviceSong(song: Song): Boolean {
        sweeping.join()
        val gone = withContext(Dispatchers.IO) { device.trashSong(song.id) }
        if (!gone) {
            problem = "Couldn't delete the song."
            return false
        }
        if (player.song?.id == song.id) player.dismiss()
        player.prefs.forgetSong(song.id)
        withContext(Dispatchers.IO) { device.emptyTrash() }
        reloadDevice()
        return true
    }
    /** Deletes a folder that does not open (the person confirmed), the same way. */
    suspend fun removeBroken(id: String) {
        sweeping.join()
        if (!withContext(Dispatchers.IO) { device.trashSong(id) }) {
            problem = "Couldn't delete the song."
            return
        }
        withContext(Dispatchers.IO) { device.emptyTrash() }
        reloadDevice()
    }
    /** Title, artist and key of a device song, as typed. */
    suspend fun updateDeviceFacts(song: Song, title: String, artist: String?, key: String?) {
        require(song.isOnDevice)
        val entry = withContext(Dispatchers.IO) { device.updateFacts(song.id, title, artist, key) }
        player.refreshSong(entry.song)
        reloadDevice()
    }

    /** The beats of a device song, as set in the Beats sheet: written (checked first), then the open song is opened again so the click and bars are live. */
    suspend fun saveBeats(song: Song, bpm: Double, meter: Int, grid: BeatGrid.Grid) {
        require(song.isOnDevice)
        withContext(Dispatchers.IO) { device.saveBeats(song.id, bpm, meter, grid) }
        beatsChanged(song)
    }

    /** Beats off for a device song: the click has nothing to play. */
    suspend fun clearBeats(song: Song) {
        require(song.isOnDevice)
        withContext(Dispatchers.IO) { device.clearBeats(song.id) }
        beatsChanged(song)
    }

    private suspend fun beatsChanged(song: Song) {
        reloadDevice()
        songs.firstOrNull { it.id == song.id }?.let { player.refreshSong(it) }
        if (player.song?.id == song.id) player.reopen()
    }

    /** Nobody is signed in: the device's songs. */
    private suspend fun showSignedOut() {
        scopes.advance(null)
        canEditCharts = false
        onDevice = false
        phase = Phase.SignedOut
        loadingSongs = false
        reloadDevice()
        debugImport()
    }
    /** A debug launch's import (zip or folder path), once, when the device's songs are on screen. */
    private suspend fun debugImport() {
        val path = DebugLaunch.importPath ?: return
        DebugLaunch.importPath = null
        val source = File(path)
        runImport { if (source.isDirectory) device.importFolder(source, source.name) else device.importZip(source, source.nameWithoutExtension) }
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
                val scope = scopes.advance(account?.activeChurchId)
                songs = saved.value(SONGS, savedKey("songs", scope.churchId)).orEmpty()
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
                scopes.advance(null)
                canEditCharts = false
                phase = Phase.ChoosingChurch
            } else if (onDevice) {
                // a start that finds the person on the device's list keeps it there
                reloadDevice()
            } else {
                if (scopes.capture().churchId != found.activeChurchId) scopes.advance(found.activeChurchId)
                phase = Phase.Ready
                loadSongs()
            }
        } catch (_: ApiError.SignedOut) {
            forget()
            showSignedOut()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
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

    suspend fun signOut() = switchLock.withLock { endSession() }

    /** The session is over (signed out, or the server ended it): church data goes, the device's songs stay. */
    private suspend fun endSession() {
        showingPlayer = false
        try {
            api.signOut()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
        forget()
        showSignedOut()
    }

    /** Nothing of the person's church stays on the device: saved answers, church stems, church settings. Device songs stay. */
    private fun forget() {
        preparing?.cancel()
        scopes.advance(null)
        canEditCharts = false
        player.forgetEverything()
        saved.removeAll()
        account = null
        churches = emptyList()
        songs = emptyList()
        nextService = null
    }

    // Church and songs

    /**
     * Opens a church's library. The church already on the account shows its saved songs at once, with or without signal
     * (a quiet refresh follows). Another church needs the network: the new church is set on the server and its account
     * fetched before the screen leaves its library. If that fails the server is put back on the previous church (best
     * effort) and the screen and the cached account stay as they were, with the message shown. A failed put-back leaves
     * the server on the new church, so the next launch opens that one; that is the accepted outcome.
     */
    suspend fun choose(church: Church) = switchLock.withLock {
        problem = null
        try {
            val previous = account?.activeChurchId
            val found = if (church.id == previous && account != null) {
                account!!
            } else {
                api.setActiveChurch(church.id)
                try {
                    api.account() ?: throw ApiError.SignedOut
                } catch (e: Exception) {
                    if (e !is ApiError.SignedOut) {
                        if (previous != null) withContext(NonCancellable) { runCatching { api.setActiveChurch(previous) } }
                    }
                    throw e
                }
            }
            // a church's library has no device song open
            if (found.activeChurchId != previous || player.song?.isOnDevice == true) {
                player.close()
                showingPlayer = false
            }
            onDevice = false
            val scope = scopes.advance(found.activeChurchId)
            canEditCharts = false
            if (found !== account) {
                account = found
                saved.save(Account.serializer(), "account", found)
            }
            // the other library's rows never show: the new church's saved list, or nothing
            songs = saved.value(SONGS, savedKey("songs", scope.churchId)).orEmpty()
            brokenSongs = emptyList()
            nextService = null
            phase = Phase.Ready
            loadSongs()
        } catch (_: ApiError.SignedOut) {
            endSession()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            problem = e.shownMessage
        }
    }
    suspend fun loadSongs() {
        if (showingDevice) {
            reloadDevice()
            return
        }
        val scope = scopes.capture()
        if (scope.churchId == null) return
        loadingSongs = true
        lastLoad = System.currentTimeMillis()
        if (songs.isEmpty()) songs = saved.value(SONGS, savedKey("songs", scope.churchId)).orEmpty()
        try {
            val list = api.songs()
            if (!scopes.isCurrent(scope)) return
            songs = list
            saved.save(SONGS, savedKey("songs", scope.churchId), list)
            problem = null
        } catch (_: ApiError.SignedOut) {
            if (scopes.isCurrent(scope)) endSession()
            return
        } catch (_: ApiError.NoActiveChurch) {
            if (scopes.isCurrent(scope)) phase = Phase.ChoosingChurch
            return
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (!scopes.isCurrent(scope)) return
            // offline with a saved list: show it, quietly
            problem = if (e is ApiError.Offline && songs.isNotEmpty()) null else e.shownMessage
        } finally {
            if (scopes.isCurrent(scope)) loadingSongs = false
        }
        reopenSongs()
        refreshPermission(scope)
        loadNextService(scope)
    }

    /** Asks the server whether this person may edit charts here; only the answer for the church still on screen counts. */
    private suspend fun refreshPermission(scope: ChurchScope) {
        val allowed = try {
            api.canEditContent()
        } catch (_: ApiError.SignedOut) {
            if (scopes.isCurrent(scope)) endSession()
            return
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            false
        }
        if (scopes.isCurrent(scope)) canEditCharts = allowed
    }

    // The next service, ready on the device

    private suspend fun loadNextService(scope: ChurchScope) {
        if (nextService == null) nextService = saved.value(Service.serializer(), savedKey("next", scope.churchId))
        try {
            val found = api.nextService()
            if (!scopes.isCurrent(scope)) return
            nextService = found
            if (found != null) {
                saved.save(Service.serializer(), savedKey("next", scope.churchId), found)
                // its page opens offline too
                saved.save(Service.serializer(), savedKey("service/${found.id}", scope.churchId), found)
            } else {
                saved.remove(savedKey("next", scope.churchId))
            }
            // the services list opens offline too
            val list = api.services()
            if (!scopes.isCurrent(scope)) return
            saved.save(ListSerializer(ServiceSummary.serializer()), savedKey("services", scope.churchId), list)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // offline: the saved copies stay
        }
        if (!scopes.isCurrent(scope)) return
        tidy()
        prepareNextService(scope)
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
    private fun prepareNextService(scope: ChurchScope) {
        if (nextService == null || preparing?.isActive == true || !connection.online) return
        val ids = serviceSongIds
        val list = songs.filter { it.id in ids && !it.isOnDevice }
        preparing = this.scope.launch {
            for (song in list) {
                if (!scopes.isCurrent(scope)) return@launch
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

    private fun bump(songId: String) {
        chartRevision = chartRevision + (songId to (chartRevision[songId] ?: 0) + 1)
    }

    /**
     * Asks the server again for a song's chart, analysis and stems manifest; what changed is shown at once (an open song
     * reopens at the same place, paused). Says what happened, in a few words.
     */
    suspend fun refreshSong(song: Song): String {
        if (song.isOnDevice) return "Up to date"
        val before = listOf("chart.pro", "analysis.json", "stems/manifest.json").map { saved.file(song.id, it)?.contentHashCode() }
        return try {
            val chart = saved.refreshFile(api, song.id, "chart.pro")?.contentHashCode()
            val analysis = saved.refreshFile(api, song.id, "analysis.json")?.contentHashCode()
            val manifest = if (song.hasStems) saved.refreshFile(api, song.id, "stems/manifest.json")?.contentHashCode() else before[2]
            val chartChanged = chart != before[0] || analysis != before[1]
            if (chartChanged) bump(song.id)
            if (manifest != before[2] && player.song?.id == song.id) player.reopen()
            if (chartChanged || manifest != before[2]) "Updated" else "Up to date"
        } catch (e: Exception) {
            e.shownMessage
        }
    }

    // Charts

    /** The song's chart text as stored (a device song's file, or a church song's saved copy), null when it has none. */
    suspend fun chartText(song: Song): String? =
        if (song.isOnDevice) withContext(Dispatchers.IO) { device.chart(song.id) } else saved.file(song.id, "chart.pro")?.decodeToString()

    /**
     * The chart text to edit. A church song's is asked of the server first (so an edit never starts from a stale or missing
     * copy); offline it falls back to the saved copy, and null with a saved copy missing throws. Null result: no chart yet.
     */
    suspend fun chartTextForEdit(song: Song): String? {
        if (song.isOnDevice) return chartText(song)
        return try {
            saved.refreshFile(api, song.id, "chart.pro")?.decodeToString()
        } catch (e: ApiError.Offline) {
            saved.file(song.id, "chart.pro")?.decodeToString() ?: throw e
        }
    }
    /**
     * Saves a song's chart: a device song's to its folder, a church song's to the server (editors) and then to the saved
     * copy, so the page and offline agree. Throws the failure for the caller to show.
     */
    suspend fun saveChart(song: Song, text: String) {
        if (song.isOnDevice) {
            withContext(Dispatchers.IO) { device.saveChart(song.id, text) }
        } else {
            // the session ended or the library changed under the editor: the text stays on its screen, nothing is sent
            if (showingDevice) throw ApiError.Refused("Sign in to save this chart.")
            if (!canEditCharts) throw ApiError.Refused("Only editors can change charts.")
            val scope = scopes.capture()
            try {
                api.saveChart(song.id, text)
            } catch (_: ApiError.SignedOut) {
                if (scopes.isCurrent(scope)) endSession()
                throw ApiError.SignedOut
            }
            saved.save(SavedStore.fileKey(song.id, "chart.pro"), text.toByteArray(), null)
        }
        bump(song.id)
    }

    /** Songs of the next service (their charts and analyses will be kept on the device). */
    val serviceSongIds: Set<String>
        get() = nextService?.items.orEmpty().filter { it.kind == ServiceItem.Kind.Song && !it.archived }.mapNotNull { it.songId }.toSet()

    private companion object {
        const val INCOMING = "incoming"
    }
}

private val SONGS = ListSerializer(Song.serializer())
