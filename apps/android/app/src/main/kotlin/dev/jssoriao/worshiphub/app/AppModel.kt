package dev.jssoriao.worshiphub.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jssoriao.worshiphub.app.audio.StemLength
import dev.jssoriao.worshiphub.app.screens.StemImport
import dev.jssoriao.worshiphub.kit.Account
import dev.jssoriao.worshiphub.kit.ApiError
import dev.jssoriao.worshiphub.kit.ChartEditPolicy
import dev.jssoriao.worshiphub.kit.Church
import dev.jssoriao.worshiphub.kit.ChurchScope
import dev.jssoriao.worshiphub.kit.DeviceLibrary
import dev.jssoriao.worshiphub.kit.DisplayName
import dev.jssoriao.worshiphub.kit.EditorExit
import dev.jssoriao.worshiphub.kit.ImportRules
import dev.jssoriao.worshiphub.kit.Library
import dev.jssoriao.worshiphub.kit.ChoiceQueue
import dev.jssoriao.worshiphub.kit.LibraryToken
import dev.jssoriao.worshiphub.kit.LibrarySwitch
import dev.jssoriao.worshiphub.kit.OfflineSwitch
import dev.jssoriao.worshiphub.kit.SavedKey
import dev.jssoriao.worshiphub.kit.SessionLease
import dev.jssoriao.worshiphub.kit.StartPlan
import dev.jssoriao.worshiphub.kit.isUnreachable
import dev.jssoriao.worshiphub.kit.SavedStore
import dev.jssoriao.worshiphub.kit.ScopeTracker
import dev.jssoriao.worshiphub.kit.Service
import dev.jssoriao.worshiphub.kit.ServiceItem
import dev.jssoriao.worshiphub.kit.ServiceSummary
import dev.jssoriao.worshiphub.kit.ServiceWrite
import dev.jssoriao.worshiphub.kit.ServiceWriteResult
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.StemFiles
import dev.jssoriao.worshiphub.kit.StorageRules
import dev.jssoriao.worshiphub.kit.WorshipHub
import dev.jssoriao.worshiphub.kit.isOnDevice
import dev.jssoriao.worshiphub.music.BeatFileResult
import dev.jssoriao.worshiphub.music.ChordsFileResult
import dev.jssoriao.worshiphub.music.ChordsSource
import dev.jssoriao.worshiphub.kit.shownMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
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

    /** A message for the person, shown as an alert on whatever screen is up (a removal, a lapse, a session the server ended). */
    class Notice(val title: String, val text: String)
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

    /** the alert to show, if any */
    var notice by mutableStateOf<Notice?>(null)
        private set
    fun dismissNotice() {
        notice = null
    }
    /** The last request could not reach the server: the screens show the saved copy and the offline note. */
    var offline by mutableStateOf(false)
        private set
    /** The name of the church a live switch request is running for ("Switching to …"). */
    var switchingTo by mutableStateOf<String?>(null)
        private set
    /** the full player is open over the screens (the docked bar opens it) */
    var showingPlayer by mutableStateOf(false)

    /** the next service (its songs are kept on the device) */
    var nextService by mutableStateOf<Service?>(null)
        private set

    /** the API's small answers and song files, kept for showing at once and offline */
    val saved = SavedStore(File(context.filesDir, "saved"))

    /** songs on this device only: no account, outside every church */
    val device = DeviceLibrary(File(context.filesDir, "device"), measure = StemLength::seconds)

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

    /** The server said the person may edit charts in the active church (false on any doubt, offline, or on the device). Asked only while [ChartEditPolicy.CHURCH_EDITING] is on. */
    var canEditCharts by mutableStateOf(false)
        private set

    /** Whether the person may plan services, by church (what the server last said; unknown is no). Only shows or hides the controls: the server decides on every write. */
    private var planAllowed by mutableStateOf<Map<String, Boolean>>(emptyMap())
    /** The edit controls for services show: a church is on screen and the server said this person may plan services in it. */
    val canPlanServices: Boolean get() = !showingDevice && planAllowed[account?.activeChurchId] == true
    /** The device's songs are on screen: nobody is signed in, or the person chose them. */
    val showingDevice: Boolean get() = phase == Phase.SignedOut || onDevice
    val isSignedIn: Boolean get() = account != null

    /** Whether the song can be edited here: only a device song today (church songs are read-only, see [ChartEditPolicy]). */
    fun mayEdit(song: Song): Boolean = ChartEditPolicy.canEdit(song, !showingDevice && canEditCharts)

    /** Which library answers belong to; every church loader checks it after each wait. */
    val scopes = ScopeTracker()
    /** the open song, docked on every screen */
    val player = PlayerModel(
        context, api, saved, StemFiles(api, File(context.cacheDir, "stems")), device, SongPrefs(context), OfflinePrefs(context), Connection(context),
        scopes, { sessionEnded() },
    )
    private var lastLoad = 0L
    val activeChurch: Church? get() = churches.firstOrNull { it.id == account?.activeChurchId }
    private val scope = MainScope()
    private val connection = Connection(context)
    private var preparing: Job? = null
    private var preparingScope: ChurchScope? = null

    /** Library choices run one after another, in the order they were asked; a choice overtaken by a newer one never starts. */
    private val queue = ChoiceQueue()
    /** Takes the token when the choice is asked (tap or confirm), then runs `work` in turn, if no newer choice came meanwhile. */
    private suspend fun asked(work: suspend (ChurchScope) -> Unit): Boolean {
        val claim = scopes.claim()
        preparing?.cancel()
        return queue.run(LibraryToken(claim.generation), scopes::token) { work(claim) }
    }
    /**
     * A loader found out the server ended the session (the API's own 401). One handler for all of them: church playback
     * closes, every church answer and stem goes, "Signed Out" shows. It is not a library choice, so nothing overtakes it.
     */
    fun sessionEnded() {
        scope.launch { endSession(serverEnded = true) }
    }
    /**
     * A song file of the church on screen, asked again and saved. The library is captured now; a choice made meanwhile stops
     * the request's write or removal. A session the server ended goes through [sessionEnded].
     */
    suspend fun refreshChurchFile(songId: String, path: String): ByteArray? {
        val asked = scopes.capture()
        val guard = { scopes.isCurrent(asked) }
        try {
            return saved.refreshFile(api, songId, path, guard)
        } catch (e: ApiError.SignedOut) {
            if (guard()) sessionEnded()
            throw e
        }
    }
    private val startLock = Mutex()
    private val libraryPrefs = LibraryPrefs(context)
    /** The churches opened last, newest first (the account menu's short list). */
    val recentChurches: List<String> get() = libraryPrefs.recentChurches
    private var lastRemoved: Pair<String, Long>? = null
    private val watcher: AutoCloseable
    init {
        api.onChurchRemoved { id -> scope.launch { churchRemoved(id) } }
        // the network came back (or a captive portal was cleared): tell the server, check the session, refresh
        watcher = connection.watch { scope.launch { delay(1_000); reconnect() } }
    }
    /** Stops watching the network (the model is done). */
    fun stop() {
        runCatching { watcher.close() }
    }

    /** The launch sweep (stale import folders, `.staging`, `.trash`, shared copies) runs off the main thread; imports and deletes wait for it. */
    private val sweeping: Job = scope.launch(Dispatchers.IO) {
        device.cleanup()
        File(context.cacheDir, INCOMING).deleteRecursively()
    }

    /** Debug only: `impulse <folder>` is read by the activity after this model exists, so the check runs from there, once the sweep is done. */
    fun checkImpulse() {
        val path = DebugLaunch.impulsePath ?: return
        DebugLaunch.impulsePath = null
        scope.launch(Dispatchers.IO) {
            sweeping.join()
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

    /** A church's song list is saved on this device (it can open with no network). */
    fun hasSavedSongs(churchId: String): Boolean = saved.data(savedKey(SavedKey.SONGS, churchId)) != null
    /** When the church on screen's song list was last saved (milliseconds since 1970), null when never. */
    fun songsSavedAt(): Long? = scopes.capture().churchId?.let { saved.savedAt(savedKey(SavedKey.SONGS, it)) }
    /** A screen's own request could not reach the server / did reach it. */
    fun reachedServer() {
        offline = false
    }
    fun couldNotReachServer() {
        offline = true
    }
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

    /** The names of the churches whose saved list holds each song (Storage says whose copy a row is). */
    suspend fun savedSongChurchNames(): Map<String, List<String>> {
        val onChurches = churches
        return withContext(Dispatchers.IO) {
            // two churches may share a name: their lists are joined
            val lists = mutableMapOf<String, List<String>>()
            for (c in onChurches) lists[c.name] = lists[c.name].orEmpty() + saved.value(SONGS, "${c.id}/songs").orEmpty().map { it.id }
            StorageRules.churchNames(lists)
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
            // a question still waiting is replaced by this one: what it held (a shared file's copy) is let go
            val replaced = onCancelSwitch
            onCancelSwitch = cancelled
            replaced?.invoke()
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

    suspend fun requestChoose(church: Church) = requestEditorExit { switchTo(Library.Church(church.id)) { asked { choose(church, it) } } }

    suspend fun requestSignIn() = requestEditorExit {
        switchTo(Library.Church(null)) {
            asked {
                problem = null
                showingSignIn = true
            }
        }
    }

    /** Sign Out asks once; the dialog is on the root. */
    var confirmingSignOut by mutableStateOf(false)
        private set
    /** Read from the system when the question opens, so a network lost a moment ago still counts. */
    var signOutOffline by mutableStateOf(false)
    suspend fun requestSignOut() = requestEditorExit {
        signOutOffline = offline || !connection.online
        confirmingSignOut = true
    }
    fun cancelSignOut() {
        confirmingSignOut = false
    }
    suspend fun confirmSignOut() {
        confirmingSignOut = false
        signOut()
    }

    // This device's songs

    /** Shows the device's songs (and closes a church's open song). */
    suspend fun openDevice(claim: ChurchScope? = null) {
        // On This Device applies at once (it advances the token itself): a church switch running or waiting writes nothing.
        // A choice that already holds a claim (a shared zip) lands it instead of taking another one.
        val landed = if (claim != null) scopes.land(claim, null) ?: return else scopes.advance(null)
        canEditCharts = false
        loadingSongs = false
        if (player.song?.isOnDevice == false) {
            player.close()
            showingPlayer = false
        }
        if (isSignedIn) {
            onDevice = true
            // a person's own choice is remembered across launches
            libraryPrefs.onDevice = true
        }
        reloadDevice(landed)
        debugImport()
    }

    /** No network and no saved church: this device's songs, the session kept. Not remembered as the person's choice. */
    private suspend fun showDeviceFallback() {
        scopes.advance(null)
        canEditCharts = false
        loadingSongs = false
        onDevice = true
        phase = Phase.Ready
        reloadDevice()
    }

    /** Reads the device's songs; the answer is written only if no library choice was made since `asked` (by default: since now). */
    private suspend fun reloadDevice(asked: ChurchScope = scopes.capture()) {
        sweeping.join()
        val (list, broken) = withContext(Dispatchers.IO) { device.list().map { it.song } to device.broken() }
        if (!scopes.isCurrent(asked)) return
        songs = list
        brokenSongs = broken
        reopenSongs()
    }

    /** Imports stems as one song of this device (a folder's audio, its subfolders groups; or picked files). */
    suspend fun importSong(found: List<DeviceLibrary.Found>, title: String, beat: BeatFileResult? = null, chords: ChordsSource? = null) = runImport { device.import(found, title, beat = beat, chords = chords) }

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
        val asked = scopes.capture()
        try {
            sweeping.join()
            val entry = withContext(Dispatchers.IO) { run() }
            skippedFiles = entry.skipped
            reloadDevice(asked)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            problem = e.shownMessage
        } finally {
            importing = false
        }
    }

    /** A zip somebody shared to the app: copied to the cache (bounded), then the library switch is confirmed, then the name is asked. */
    /**
     * The choice of a shared zip, taken the moment it arrives (before the session check or the copy): a library the person taps
     * afterwards overtakes it. Null when nothing is to be imported now (the import itself then says why).
     */
    fun claimShared(uri: Uri?): ChurchScope? =
        if (uri == null || uri.scheme != "content" || importing || importState.zip != null) null else scopes.claim()
    suspend fun receiveShared(uri: Uri?, arrived: ChurchScope? = null) {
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
        if (importing || importState.zip != null) {
            problem = "Another import is running."
            return
        }
        // the choice is claimed when the share arrives: a library chosen during a long copy overtakes this import
        val claim = arrived ?: scopes.claim()
        preparing?.cancel()
        val copy = copyToCache(uri) ?: return
        if (!scopes.isClaimCurrent(claim)) {
            copy.delete()
            return
        }
        // the copy is deleted however this ends: refused, cancelled at "Stop playing?", overtaken by a later choice, or failed
        val ready: suspend () -> Unit = {
            val ran = try {
                queue.run(LibraryToken(claim.generation), scopes::token) {
                    openDevice(claim)
                    importState.title = title
                    importState.zip = copy
                }
            } catch (e: Throwable) {
                copy.delete()
                throw e
            }
            if (!ran) copy.delete()
        }
        try {
            requestEditorExit(cancelled = { copy.delete() }) { switchTo(Library.Device, cancelled = { copy.delete() }, action = ready) }
        } catch (e: Throwable) {
            copy.delete()
            throw e
        }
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

    /** Saves the details on the model's own scope, so closing the dialog never cancels the write; a failure goes to [failed]. */
    fun saveDeviceFacts(song: Song, title: String, artist: String?, key: String?, failed: (String) -> Unit) {
        scope.launch {
            try {
                updateDeviceFacts(song, title, artist, key)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                failed(e.shownMessage)
            }
        }
    }

    /** The beats a beat file gave a device song: written (checked first, one rename), then the open song is opened again so the click and bars are live. */
    /** The chords a chords file gave a device song: written (checked first, one rename); the page draws them when the song has no chart. */
    suspend fun saveChordsFile(song: Song, chords: ChordsFileResult) {
        require(song.isOnDevice)
        withContext(Dispatchers.IO) { device.saveChords(song.id, chords) }
        bump(song.id)
    }

    /** Removes the chords of a device song (the person confirmed). */
    suspend fun removeChords(song: Song) {
        require(song.isOnDevice)
        withContext(Dispatchers.IO) { device.removeChords(song.id) }
        bump(song.id)
    }

    suspend fun saveBeatFile(song: Song, beats: BeatFileResult) {
        require(song.isOnDevice)
        withContext(Dispatchers.IO) { device.saveBeats(song.id, beats.bpm, beats.meter, beats.grid) }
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
        offline = false
        switchingTo = null
        libraryPrefs.forget()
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
    /**
     * Checks the session and shows the person's library. Only a definite answer that the session ended signs out; with no word
     * from the server the saved church (or this device's songs) shows, for up to 14 days since the last confirmation.
     */
    suspend fun start() = startLock.withLock { startOnce() }

    private suspend fun startOnce() {
        problem = null
        lastLoad = System.currentTimeMillis()
        val hadSession = api.hasSession
        // a loader cleared the token (a definite end) but church state is still here: clean it and say so
        if (!hadSession && (account != null || saved.data(SavedKey.ACCOUNT) != null)) {
            endSession(serverEnded = true)
            return
        }
        if (hadSession && account == null) restoreSaved()
        // the last library the person chose (an automatic fallback to the device is not remembered)
        onDevice = hadSession && libraryPrefs.onDevice
        if (onDevice && phase == Phase.Starting && account != null) {
            scopes.advance(null)
            phase = Phase.Ready
            reloadDevice()
        }
        var found: Account? = null
        var fresh: List<Church> = emptyList()
        var unreachable = false
        // a library chosen while this waits for the server wins: its answers are not written
        val asked = scopes.capture()
        try {
            reconcileWanted()
            found = api.account()
            if (found != null) fresh = api.churches()
        } catch (_: ApiError.SignedOut) {
            found = null
        } catch (e: ApiError.NoActiveChurch) {
            // the session is alive but has no church yet
            // only a list that was really read counts: a failed fetch is "no word from the server", never an empty list
            try {
                fresh = api.churches()
                found = account?.copy(activeChurchId = null)
                if (found == null) unreachable = true
            } catch (_: ApiError.SignedOut) {
                found = null
            } catch (e2: Exception) {
                if (e2 is CancellationException) throw e2
                unreachable = true
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // anything but a definite end of the session is "no word from the server"
            unreachable = true
        }
        // a definite end of the session is not a library choice: it always goes through
        if (found == null && !unreachable) {
            if (hadSession) endSession(serverEnded = true) else showSignedOut()
            return
        }
        if (!scopes.isCurrent(asked)) return
        if (unreachable) return startUnreachable()
        found ?: return
        offline = false
        val before = churches
        saveLease(found)
        // churches the fresh list no longer has: their saved songs go
        val freshIds = fresh.map { it.id }.toSet()
        for (gone in before.filter { it.id !in freshIds }) dropChurch(gone.id)
        churches = fresh
        saved.save(ListSerializer(Church.serializer()), SavedKey.CHURCHES, fresh)
        val active = found.activeChurchId?.takeIf { it in freshIds }
        val confirmed = found.copy(activeChurchId = active)
        account = confirmed
        saved.save(Account.serializer(), SavedKey.ACCOUNT, confirmed)
        when (StartPlan.decide(hasSavedChurch = active != null, leaseAllows = true, outcome = StartPlan.Outcome.Confirmed(hasChurch = active != null))) {
            StartPlan.Picker -> {
                scopes.advance(null)
                canEditCharts = false
                songs = emptyList()
                nextService = null
                phase = Phase.ChoosingChurch
                // a start that finds the person on the device's list keeps it there
                if (onDevice) reloadDevice()
            }
            else -> if (onDevice) {
                reloadDevice()
            } else {
                if (scopes.capture().churchId != active) {
                    scopes.advance(active)
                    songs = saved.value(SONGS, savedKey(SavedKey.SONGS, active)).orEmpty()
                }
                phase = Phase.Ready
                loadSongs()
            }
        }
    }

    /** The server could not be asked: the saved church, this device's songs, or (after 14 days) neither. */
    private suspend fun startUnreachable() {
        offline = true
        when (StartPlan.decide(hasSavedChurch = activeChurch?.let { hasSavedSongs(it.id) } == true, leaseAllows = leaseAllows(), outcome = StartPlan.Outcome.Unreachable)) {
            StartPlan.Lapse -> lapse()
            StartPlan.ShowSavedChurch -> if (onDevice) reloadDevice() else {
                val church = account?.activeChurchId
                if (scopes.capture().churchId != church) {
                    scopes.advance(church)
                    songs = saved.value(SONGS, savedKey(SavedKey.SONGS, church)).orEmpty()
                }
                phase = Phase.Ready
                loadSongs()
            }
            else -> if (!onDevice) showDeviceFallback()
        }
    }

    /** The saved account and church list, shown at once (also offline) while the session is checked; only inside the lease. */
    private fun restoreSaved() {
        account = saved.value(Account.serializer(), SavedKey.ACCOUNT)
        churches = saved.value(ListSerializer(Church.serializer()), SavedKey.CHURCHES).orEmpty()
        if (account != null && !libraryPrefs.onDevice && activeChurch?.let { hasSavedSongs(it.id) } == true && leaseAllows()) {
            val scope = scopes.advance(account?.activeChurchId)
            songs = saved.value(SONGS, savedKey(SavedKey.SONGS, scope.churchId)).orEmpty()
            phase = Phase.Ready
        }
    }

    /** A church chosen offline is told to the server first (the gate does it for church requests; this is for the start). */
    private suspend fun reconcileWanted() {
        val wanted = api.wantedChurch ?: return
        try {
            api.ensureChurch()
        } catch (_: ApiError.NotInChurch) {
            dropChurch(wanted)
        }
    }

    // The 14-day lease
    /** The lease, or the one an older build's saved account implies; null when no account was ever saved (nothing to lapse). */
    private fun lease(): SessionLease? = saved.value(SessionLease.serializer(), SavedKey.LEASE) ?: SessionLease.migrated(
        saved.savedAt(SavedKey.ACCOUNT), saved.value(Account.serializer(), SavedKey.ACCOUNT),
    )?.also { saved.save(SessionLease.serializer(), SavedKey.LEASE, it) }
    private fun leaseAllows(): Boolean = lease()?.allowsChurches() ?: true
    /** The server just confirmed the session: the 14 days start again. */
    private fun saveLease(account: Account) = saved.save(SessionLease.serializer(), SavedKey.LEASE, SessionLease.confirmed(account))

    /** The 14 days are over with no word from the server: church data goes like Sign Out, and this device's songs open. */
    private suspend fun lapse() {
        endLocally()
        notice = Notice(
            "Signed Out of Churches",
            "This phone has not reached Worship Hub for 14 days. Saved church songs were removed. Songs on This Device are kept. Sign in again when you are online.",
        )
    }

    /** The network returned (or the person pulled to refresh): tell the server, check the session, refresh. */
    suspend fun reconnect() {
        if (phase == Phase.Starting) return
        // a church song that could not open for lack of network tries again
        player.retryAfterReconnect()
        start()
    }

    /** The app came back to the screen: check what changed (at most every 30 s). */
    suspend fun refresh() {
        if (phase == Phase.Starting || loadingSongs || System.currentTimeMillis() - lastLoad < 30_000) return
        // signed in: the session, the church list and the lease are checked again, then the library reloads
        if (isSignedIn) start() else if (phase == Phase.Ready) loadSongs()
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
            libraryPrefs.onDevice = false
            showingSignIn = false
            start()
        } catch (e: Exception) {
            problem = e.shownMessage
        }
    }

    /**
     * Sign Out overtakes everything: it takes the token at once (queued switches never start, a running one writes nothing)
     * and clears the session and church data without waiting in the queue.
     */
    suspend fun signOut() {
        scopes.claim()
        preparing?.cancel()
        endSession()
    }

    /**
     * The session is over: church data goes, the device's songs stay. Signing out ends here at once and the server is told in
     * the background (best effort, with the old token only). `serverEnded`: the server said the session ended, so the person is
     * told ("Signed Out"); never for their own Sign Out.
     */
    private suspend fun endSession(serverEnded: Boolean = false) {
        // several loaders can find the same ended session
        if (serverEnded && phase == Phase.SignedOut && account == null) return
        val old = endLocally()
        if (serverEnded) {
            notice = Notice(
                "Signed Out",
                "Your session ended. Saved church songs were removed from this phone. Songs on This Device are kept. Sign in again to open a church.",
            )
        } else if (old != null) {
            scope.launch { api.endOnServer(old) }
        }
    }

    /** Forgets the session and everything of the churches here, and shows the device's songs. Returns the token it had. */
    private suspend fun endLocally(): String? {
        showingPlayer = false
        val old = api.takeSession()
        forget()
        showSignedOut()
        return old
    }

    /** Nothing of the person's church stays on the device: saved answers, church stems, church settings. Device songs stay. */
    private fun forget() {
        preparing?.cancel()
        scopes.advance(null)
        canEditCharts = false
        planAllowed = emptyMap()
        player.forgetEverything()
        saved.removeAll()
        account = null
        churches = emptyList()
        songs = emptyList()
        nextService = null
    }

    // A church the person is no longer in
    /**
     * The server (or a fresh church list) says the person is no longer in the church: its saved answers and the stems of its
     * songs go, the church leaves the list, and the person is told. Nothing of another church is touched.
     */
    private suspend fun dropChurch(id: String) {
        val name = churches.firstOrNull { it.id == id }?.name ?: "that church"
        val ids = buildSet {
            saved.value(SONGS, SavedKey.songs(id)).orEmpty().forEach { add(it.id) }
            if (scopes.capture().churchId == id) songs.forEach { add(it.id) }
        }
        preparing?.cancel()
        if (scopes.capture().churchId == id) {
            // the church on screen is gone: loaders of its scope stop writing and its rows leave before anything is deleted
            scopes.advance(null)
            canEditCharts = false
            songs = emptyList()
            nextService = null
        }
        if (player.song?.id?.let { it in ids } == true) {
            player.close()
            showingPlayer = false
        }
        withContext(Dispatchers.IO) {
            saved.removeChurch(id, ids)
            ids.forEach { player.files.remove(it) }
        }
        ids.forEach { player.prefs.forgetSong(it) }
        if (api.wantedChurch == id) api.clearWantedChurch()
        churches = churches.filter { it.id != id }
        saved.save(ListSerializer(Church.serializer()), SavedKey.CHURCHES, churches)
        notice = Notice("Removed From Church", "You're no longer in $name. Its saved songs were removed from this phone.")
    }

    /** A request found out the person was removed from a church (the same news arrives from several loaders: handled once in 5 s). */
    private suspend fun churchRemoved(id: String) {
        val last = lastRemoved
        val now = System.currentTimeMillis()
        if (last != null && last.first == id && now - last.second < 5_000) return
        lastRemoved = id to now
        val wasActive = account?.activeChurchId == id
        dropChurch(id)
        if (!wasActive) return
        // the church on screen is gone: the server's own church, or the picker
        scopes.advance(null)
        account = account?.copy(activeChurchId = null)?.also { saved.save(Account.serializer(), SavedKey.ACCOUNT, it) }
        if (!onDevice) phase = Phase.ChoosingChurch
        start()
    }

    // Church and songs
    /**
     * Opens a church's library. The church already on the account shows its saved songs at once, with or without signal (a quiet
     * refresh follows). Another church is set on the server and the account fetched before the screen leaves its library; with no
     * word from the server the church opens from its saved songs (and the server is told when it can be reached), or the switch is
     * refused when nothing is saved. A failed account fetch after the server was told puts the wish back on the previous church.
     */
    suspend fun choose(church: Church, claim: ChurchScope) {
        problem = null
        val previous = account?.activeChurchId
        // the session this choice belongs to: a rollback after Sign Out (or a new sign-in) must not write a wish
        val session = api.sessionEpoch()
        val hasSaved = saved.data(savedKey(SavedKey.SONGS, church.id)) != null
        var offlineLanding = false
        var askedServer = false
        try {
            val current = account
            val found: Account = if (church.id == previous && current != null) {
                val refusal = OfflineSwitch.returnRefusal(church.name, hasSaved, offline = offline || !connection.online)
                if (refusal != null) {
                    notice = Notice(church.name, refusal)
                    return
                }
                // the church the account is already in: the server is still told first (a crash between a switch and its rollback
                // can leave it on another church), and nothing church-related is asked or saved before that is done
                api.wantChurch(church.id, session)
                try {
                    api.ensureChurch()
                    askedServer = true
                } catch (_: ApiError.NotInChurch) {
                    dropChurch(church.id)
                    return
                } catch (e: ApiError) {
                    if (e is ApiError.SignedOut || !e.isUnreachable) throw e
                    // no word from the server: the saved list opens, the wish stays for the gate, the lease is not renewed
                    if (!hasSaved) {
                        notice = Notice(church.name, OfflineSwitch.returnRefusal(church.name, false, offline = true).orEmpty())
                        return
                    }
                    offlineLanding = true
                }
                if (overtaken(claim, previous, session)) return
                current
            } else {
                switchingTo = church.name
                try {
                    api.setActiveChurch(church.id)
                    askedServer = true
                    api.clearWantedChurch(session)
                    if (overtaken(claim, previous, session)) return
                    try {
                        (api.account() ?: throw ApiError.SignedOut).also { if (overtaken(claim, previous, session)) return }
                    } catch (e: Exception) {
                        if (e is CancellationException || e is ApiError.SignedOut) throw e
                        // all or nothing, whatever failed: the server is put back on the church the person was in, then the
                        // outer handler decides (an unreachable server lands only a church with a saved list, with the wish set)
                        previous?.let { api.wantChurch(it, session) }
                        throw e
                    }
                } catch (_: ApiError.NotInChurch) {
                    // refused: the person stays where they are, and that church's saved songs go
                    dropChurch(church.id)
                    return
                } catch (e: Exception) {
                    if (e is CancellationException || e is ApiError.SignedOut) throw e
                    when (val plan = OfflineSwitch.plan(church.name, hasSaved, leaseAllows(), e)) {
                        OfflineSwitch.SwitchLocally -> {
                            api.wantChurch(church.id, session)
                            offlineLanding = true
                            localAccount(church)
                        }
                        is OfflineSwitch.Refuse -> {
                            notice = Notice(church.name, plan.message)
                            return
                        }
                        OfflineSwitch.Lapse -> {
                            lapse()
                            return
                        }
                        OfflineSwitch.Propagate -> throw e
                    }
                }
            }
            // landing: only while no newer choice was made; an overtaken switch writes nothing
            val scope = scopes.land(claim, found.activeChurchId)
            if (scope == null) {
                previous?.takeIf { it != found.activeChurchId }?.let { api.wantChurch(it, session) }
                return
            }
            // a church's library has no device song open
            if (found.activeChurchId != previous || player.song?.isOnDevice == true) {
                player.close()
                showingPlayer = false
            }
            onDevice = false
            libraryPrefs.onDevice = false
            found.activeChurchId?.let { libraryPrefs.opened(it) }
            canEditCharts = false
            if (found !== account) {
                account = found
                saved.save(Account.serializer(), SavedKey.ACCOUNT, found)
            }
            if (OfflineSwitch.renewsLease(askedServer, offlineLanding)) {
                offline = false
                saveLease(found)
            } else if (offlineLanding) {
                offline = true
            }
            // the other library's rows never show: the new church's saved list, or nothing
            songs = saved.value(SONGS, savedKey(SavedKey.SONGS, scope.churchId)).orEmpty()
            brokenSongs = emptyList()
            nextService = null
            phase = Phase.Ready
            switchingTo = null
            loadSongs()
        } catch (_: ApiError.SignedOut) {
            endSession(serverEnded = true)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            problem = e.shownMessage
        } finally {
            switchingTo = null
        }
    }

    /** A newer choice was made while this one waited on the server: the server is put back on the church it had, nothing is written. */
    private suspend fun overtaken(claim: ChurchScope, previous: String?, session: Long): Boolean {
        if (scopes.isClaimCurrent(claim)) return false
        previous?.let { api.wantChurch(it, session) }
        return true
    }
    /** The account as it is when the person chose `church` while the server could not be asked. */
    private fun localAccount(church: Church): Account = (account ?: throw ApiError.SignedOut).copy(activeChurchId = church.id)

    suspend fun loadSongs() {
        if (showingDevice) {
            reloadDevice()
            return
        }
        val scope = scopes.capture()
        if (scope.churchId == null) return
        loadingSongs = true
        lastLoad = System.currentTimeMillis()
        val key = savedKey(SavedKey.SONGS, scope.churchId)
        if (songs.isEmpty()) songs = saved.value(SONGS, key).orEmpty()
        try {
            val list = api.songs()
            if (!scopes.isCurrent(scope)) return
            songs = list
            saved.save(SONGS, key, list)
            problem = null
            offline = false
        } catch (_: ApiError.SignedOut) {
            if (scopes.isCurrent(scope)) endSession(serverEnded = true)
            return
        } catch (_: ApiError.NoActiveChurch) {
            if (scopes.isCurrent(scope)) phase = Phase.ChoosingChurch
            return
        } catch (_: ApiError.NotInChurch) {
            // the gate told the removal to everyone who asked (churchRemoved handles it once)
            return
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (!scopes.isCurrent(scope)) return
            if (e.isUnreachable) {
                offline = true
                // no word from the server for 14 days: the churches go
                if (!leaseAllows()) {
                    loadingSongs = false
                    lapse()
                    return
                }
                // a saved list shows quietly; only a church never saved says so
                problem = if (songs.isNotEmpty() || saved.data(key) != null) null else "Not saved yet. Connect once to open it."
            } else {
                problem = e.shownMessage
            }
        } finally {
            if (scopes.isCurrent(scope)) loadingSongs = false
        }
        reopenSongs()
        refreshPermission(scope)
        refreshPlanPermission(scope)
        loadNextService(scope)
    }

    /** Asks the server whether this person may edit charts here; only the answer for the church still on screen counts. */
    private suspend fun refreshPermission(scope: ChurchScope) {
        // church songs are read-only in the apps: nothing asks the server who may edit
        if (!ChartEditPolicy.CHURCH_EDITING) return
        val allowed = try {
            api.canEditContent()
        } catch (_: ApiError.SignedOut) {
            if (scopes.isCurrent(scope)) endSession(serverEnded = true)
            return
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            false
        }
        if (scopes.isCurrent(scope)) canEditCharts = allowed
    }

    /**
     * Reads the saved answer about planning services, then asks the server (online); the answer is saved for the church the question
     * was about, and counts only while that church is still on screen.
     */
    suspend fun refreshPlanPermission(scope: ChurchScope) {
        val church = scope.churchId ?: return
        if (planAllowed[church] == null) {
            saved.value(Boolean.serializer(), savedKey(SavedKey.PLAN_SERVICES, church))?.let {
                if (scopes.isCurrent(scope)) planAllowed = planAllowed + (church to it)
            }
        }
        val answer = try {
            api.canPlanServices()
        } catch (_: ApiError.SignedOut) {
            if (scopes.isCurrent(scope)) endSession(serverEnded = true)
            return
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return
        }
        if (!scopes.isCurrent(scope)) return
        planAllowed = planAllowed + (church to answer)
        saved.save(Boolean.serializer(), savedKey(SavedKey.PLAN_SERVICES, church), answer)
    }
    /**
     * Starts a change to a service on the app's own scope, so it finishes (and its answer is saved) even when the editor that asked
     * has gone. The answer (the service, the list, the next service) is kept under the church the change was made for, only while
     * that church is still on screen. A "no" from the server takes the edit controls away.
     */
    fun writeService(work: suspend (WorshipHub) -> Service?): Deferred<ServiceWriteResult> = scope.async {
        val church = scopes.capture()
        val churchId = church.churchId
        if (churchId == null || showingDevice) throw ApiError.NoActiveChurch
        try {
            // in the church switches' queue: a switch asked for before it runs first (then this is skipped, nothing is sent), one asked
            // for during it waits until it is done, so the server's active church can't change under the write
            var written: ServiceWriteResult? = null
            queue.run(LibraryToken(church.generation), scopes::token) { written = ServiceWrite.run(api, saved, scopes, church, work = work) }
            val result = written ?: throw ApiError.ChurchChanged
            if (result.current) {
                reachedServer()
                if (result.nextKnown) {
                    nextService = result.next
                    prepareNextService(church)
                }
            }
            result
        } catch (e: ApiError.NotAllowedToPlan) {
            if (scopes.isCurrent(church)) {
                planAllowed = planAllowed + (churchId to false)
                saved.save(Boolean.serializer(), savedKey(SavedKey.PLAN_SERVICES, churchId), false)
            }
            throw e
        } catch (e: ApiError.SignedOut) {
            if (scopes.isCurrent(church)) endSession(serverEnded = true)
            throw e
        } catch (e: Exception) {
            if (e !is CancellationException && e.isUnreachable && scopes.isCurrent(church)) couldNotReachServer()
            throw e
        }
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
        } catch (_: ApiError.SignedOut) {
            if (scopes.isCurrent(scope)) endSession(serverEnded = true)
            return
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
        if (nextService == null || !connection.online) return
        if (preparing?.isActive == true) {
            // a job for the same library keeps going; one for another library is replaced
            if (preparingScope == scope) return
            preparing?.cancel()
        }
        preparingScope = scope
        val ids = serviceSongIds
        val list = songs.filter { it.id in ids && !it.isOnDevice }
        preparing = this.scope.launch {
            for (song in list) {
                if (!scopes.isCurrent(scope)) return@launch
                for (path in listOfNotNull("chart.pro", "analysis.json", if (song.hasStems) "stems/manifest.json" else null)) {
                    try {
                        // the library this was asked for is checked before the request and before the write
                        saved.refreshFile(api, song.id, path) { scopes.isCurrent(scope) }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (e is ApiError.SignedOut) {
                            if (scopes.isCurrent(scope)) endSession(serverEnded = true)
                            return@launch
                        }
                        if (e.isUnreachable || e is ApiError.NotInChurch) return@launch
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
            val chart = refreshChurchFile(song.id, "chart.pro")?.contentHashCode()
            val analysis = refreshChurchFile(song.id, "analysis.json")?.contentHashCode()
            val manifest = if (song.hasStems) refreshChurchFile(song.id, "stems/manifest.json")?.contentHashCode() else before[2]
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
            refreshChurchFile(song.id, "chart.pro")?.decodeToString()
        } catch (e: Exception) {
            if (e is CancellationException || !e.isUnreachable) throw e
            offline = true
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
            if (!ChartEditPolicy.canEdit(song, canEditCharts)) throw ApiError.Refused("Songs of a church can't be edited in the app.")
            val scope = scopes.capture()
            try {
                api.saveChart(song.id, text)
            } catch (_: ApiError.SignedOut) {
                if (scopes.isCurrent(scope)) endSession(serverEnded = true)
                throw ApiError.SignedOut
            }
            // signed out, removed from the church or another library chosen while the request ran: the server has the chart, but
            // nothing is written to this phone under a library that is gone
            if (!scopes.isCurrent(scope)) return
            saved.save(SavedStore.fileKey(song.id, "chart.pro"), text.toByteArray(), null)
        }
        bump(song.id)
    }

    /** Removes a device song's chart (the person confirmed): the same journalled write as a replace, so a crash leaves the old chart or none. */
    suspend fun removeDeviceChart(song: Song) {
        if (!song.isOnDevice) throw ApiError.Refused("Songs of a church can't be edited in the app.")
        withContext(Dispatchers.IO) { device.saveChart(song.id, null) }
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
