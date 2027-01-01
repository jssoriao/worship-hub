package dev.jssoriao.worshiphub.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dev.jssoriao.worshiphub.BuildConfig
import dev.jssoriao.worshiphub.app.audio.PlaybackService
import dev.jssoriao.worshiphub.app.audio.StemEngine
import dev.jssoriao.worshiphub.app.audio.quietly
import dev.jssoriao.worshiphub.audio.KeyTempo
import dev.jssoriao.worshiphub.audio.Mix
import dev.jssoriao.worshiphub.audio.MixState
import dev.jssoriao.worshiphub.audio.StemLayout
import dev.jssoriao.worshiphub.kit.ApiError
import dev.jssoriao.worshiphub.kit.ClickBeat
import dev.jssoriao.worshiphub.kit.DeviceLibrary
import dev.jssoriao.worshiphub.kit.StorageRules
import dev.jssoriao.worshiphub.kit.isOnDevice
import dev.jssoriao.worshiphub.kit.isUnreachable
import dev.jssoriao.worshiphub.kit.SavedStore
import dev.jssoriao.worshiphub.kit.ScopeTracker
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.SongAudio
import dev.jssoriao.worshiphub.kit.SongStem
import dev.jssoriao.worshiphub.kit.StemFiles
import dev.jssoriao.worshiphub.kit.WorshipHub
import dev.jssoriao.worshiphub.kit.shownMessage
import dev.jssoriao.worshiphub.music.BeatGrid
import dev.jssoriao.worshiphub.music.Key
import dev.jssoriao.worshiphub.app.audio.DecodedStem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

/** The open song: its stems on the device, the player, and the system's media controls. One for the whole app. */
class PlayerModel(
    private val context: Context,
    private val api: WorshipHub,
    private val saved: SavedStore,
    val files: StemFiles,
    /** songs on this device only (no account): their stems are files here */
    private val device: DeviceLibrary,
    val prefs: SongPrefs,
    val offline: OfflinePrefs,
    private val connection: Connection,
    /** which library is on screen: a song file is saved or forgotten only for the library that asked for it */
    private val scopes: ScopeTracker,
    /** a request found out the server ended the session: the app signs out (never overtaken by a library choice) */
    private val sessionEnded: () -> Unit,
) {
    sealed interface Phase {
        data object Idle : Phase

        /** downloading what the first play needs */
        data class Loading(val done: Int, val of: Int) : Phase
        data object Ready : Phase
        data class Failed(val message: String, val notDownloaded: Boolean = false) : Phase

        /** on mobile data, the stems wait for a yes (about this many bytes) */
        data class AskingMobileData(val bytes: Long?) : Phase
    }

    private val scope = MainScope()
    private val store = context.getSharedPreferences("player", Context.MODE_PRIVATE)
    val engine = StemEngine()

    var phase by mutableStateOf<Phase>(Phase.Idle)
        private set
    var song by mutableStateOf<Song?>(null)
        private set
    var audio by mutableStateOf<SongAudio?>(null)
        private set
    var stems by mutableStateOf<List<SongStem>>(emptyList())
        private set
    var mix by mutableStateOf<List<MixState>>(emptyList())
        private set
    var gains by mutableStateOf<List<Float>>(emptyList())
        private set
    var loaded by mutableStateOf<List<Boolean>>(emptyList())
        private set
    var isPlaying by mutableStateOf(false)
        private set

    /** seconds; only the parts of the screen that follow the playhead read it */
    var position by mutableStateOf(0.0)
        private set
    var duration by mutableStateOf(0.0)
        private set
    var key by mutableStateOf(0)
        private set
    var tempo by mutableStateOf(1.0)
        private set
    var clickOn by mutableStateOf(false)
        private set

    /** the media session redraws its state when this is called */
    var onChange: (() -> Unit)? = null

    private var layout: List<StemLayout> = emptyList()
    private var startKey: Int? = null
    private var resumeAt: Double? = null
    private var loadJob: Job? = null
    private var partsJob: Job? = null
    private var ticker: Job? = null
    private var need: List<Int> = emptyList()
    private var warm: List<Int> = emptyList()

    /** songs whose stems may come over mobile data this time */
    private val allowedOnMobileData = mutableSetOf<String>()
    private var controller: MediaController? = null

    init {
        engine.onEnd = { ended() }
    }

    /** the song open when the app last closed: it comes back to the dock (not playing) */
    val lastSongId: String? get() = store.getString(LAST_SONG, null)

    /** The key it sounds in now, "E" or "G (+3)". */
    val keyLabel: String?
        get() {
            val base = audio?.key ?: song?.key
            if (base.isNullOrEmpty()) return null
            if (key == 0) return base
            val moved = Key.of(base)?.shifted(key)?.name ?: base
            return "$moved (${if (key > 0) "+" else ""}$key)"
        }

    /** "72 bpm" or "79 bpm (110 %)" */
    val tempoLabel: String get() = KeyTempo.tempoLabel(tempo, audio?.bpm ?: song?.bpm)

    /** What the dock says under the name. */
    val detail: String
        get() = when (val p = phase) {
            is Phase.Loading -> if (p.of > 0) "Downloading stems ${p.done} of ${p.of}" else "Opening…"
            Phase.Idle -> if (song?.hasStems == false) listOfNotNull(song?.key).joinToString() else "Opening…"
            is Phase.Failed -> if (p.notDownloaded) "Not downloaded" else "Can't open the song"
            is Phase.AskingMobileData -> "Download on mobile data?"
            Phase.Ready -> listOfNotNull(keyLabel, tempoLabel).joinToString(" · ")
        }

    // Opening a song

    /** Opens a song, in `key` (semitones from the recording) when given (a service's key), else the key saved for it. */
    fun open(song: Song, key: Int? = null) {
        if (song.id == this.song?.id) {
            if (key != null) changeKey(key)
            return
        }
        close()
        this.song = song
        startKey = key
        store.edit { putString(LAST_SONG, song.id) }
        phase = Phase.Loading(0, 0)
        loadJob = scope.launch { load(song) }
        changed()
    }

    /** The open song's facts changed (its title, artist, key): the dock shows the new ones. */
    fun refreshSong(updated: Song) {
        if (song?.id == updated.id) song = updated
    }

    /** Opens the song again from its (new) manifest, at the same place, paused. */
    fun reopen() {
        val s = song ?: return
        val at = position
        close()
        resumeAt = at
        open(s)
    }

    /** The network is back: a church song that failed to open because it is not downloaded is tried again. */
    fun retryAfterReconnect() {
        val s = song ?: return
        val failed = phase as? Phase.Failed ?: return
        if (!StorageRules.reopensOnReturn(failed.notDownloaded, s.isOnDevice)) return
        reopen()
    }

    /** The answer to "Download on mobile data?": yes (this song, or always), or not now. */
    fun answerMobileData(yes: Boolean, always: Boolean = false) {
        val s = song ?: return
        if (phase !is Phase.AskingMobileData) return
        if (!yes) {
            phase = Phase.Failed("Waiting for Wi-Fi.")
            return
        }
        if (always) offline.stemsOnMobileData = true
        allowedOnMobileData.add(s.id)
        phase = Phase.Loading(0, 0)
        loadJob = scope.launch { load(s) }
    }

    /** Stems may download now: not on mobile data, or it was allowed. */
    private fun mayDownload(songId: String) = !connection.metered || offline.stemsOnMobileData || songId in allowedOnMobileData

    /** The stems the first play needs (combined stems, not their parts). */
    private fun firstStems(audio: SongAudio): List<SongStem> {
        val lazy = Mix.lazyFlags(audio.stems.map { StemLayout(it.group, it.mix) })
        return audio.stems.filterIndexed { i, _ -> !lazy[i] }
    }

    /** The quality to play a song in: the one chosen in Storage; on Auto, one already on the device, else saver on mobile data. */
    private fun pickAudio(manifest: ByteArray, songId: String): SongAudio {
        fun read(q: String) = SongAudio.read(manifest, songId, api.baseUrl, q)
        val chosen = offline.quality
        if (chosen != OfflinePrefs.Quality.Auto) return read(chosen.id)
        val ids = read("standard").tiers.map { it.id }
        for (q in listOf("standard", "saver")) {
            if (q !in ids) continue
            val a = read(q)
            if (files.has(firstStems(a), a)) return a
        }
        return read(if (connection.metered) "saver" else "standard")
    }

    /** The stems manifest: the saved copy at once (checked with the server meanwhile, used next time), else downloaded. */
    private suspend fun manifest(songId: String): ByteArray {
        val path = "stems/manifest.json"
        // the library that asked is captured now: a choice made meanwhile stops every write and removal
        val asked = scopes.capture()
        val guard = { scopes.isCurrent(asked) }
        saved.file(songId, path)?.let {
            scope.launch {
                try {
                    saved.refreshFile(api, songId, path, guard)
                } catch (e: ApiError.SignedOut) {
                    if (guard()) sessionEnded()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
            }
            return it
        }
        return saved.refreshFile(api, songId, path, guard) ?: throw ApiError.Refused("This song has no stems yet.")
    }

    private suspend fun load(song: Song) {
        try {
            val onDevice = song.isOnDevice
            val audio = if (onDevice) {
                withContext(Dispatchers.IO) { device.audio(song.id) } ?: throw ApiError.Refused("This song is no longer on this device.")
            } else {
                pickAudio(manifest(song.id), song.id)
            }
            val first = firstStems(audio)
            if (!onDevice && !mayDownload(song.id) && !files.has(first, audio)) {
                phase = Phase.AskingMobileData(audio.bytes)
                return
            }
            if (!onDevice) files.touch(song.id)
            this.audio = audio
            stems = audio.stems
            layout = audio.stems.map { StemLayout(it.group, it.mix) }
            val lazy = Mix.lazyFlags(layout)
            // a device song's stems are all here already: nothing downloads
            val urls = MutableList<File?>(audio.stems.size) { i ->
                when {
                    onDevice -> device.fileOf(song.id, audio.stems[i])
                    lazy[i] -> files.saved(audio.stems[i], audio)
                    else -> null
                }
            }
            val needed = if (onDevice) emptyList() else audio.stems.indices.filter { !lazy[it] }
            var done = 0
            phase = Phase.Loading(0, needed.size)
            // three at a time: enough to fill the connection, few enough for the first ones to finish soon
            val gate = Semaphore(3)
            needed.map { i ->
                scope.async {
                    gate.withPermit { files.file(audio.stems[i], audio) }.also {
                        urls[i] = it
                        done += 1
                        phase = Phase.Loading(done, needed.size)
                    }
                }
            }.awaitAll()
            // reading the files (their frame index) takes a moment: not on the main thread
            withContext(Dispatchers.IO) { engine.load(urls, audio.beats) }
            engine.clickOn = clickOn
            engine.setKey(startKey ?: prefs.key(song.id))
            engine.setTempo(prefs.tempo(song.id))
            mix = List(stems.size) { MixState() }
            applyMix()
            duration = engine.duration
            resumeAt?.let { engine.seek(it) }
            resumeAt = null
            sync()
            phase = Phase.Ready
            fetchParts()
            note("ready, ${stems.size} stems, ${"%.1f".format(duration)} s")
            DebugLaunch.seek?.let {
                DebugLaunch.seek = null
                seek(it)
            }
            if (DebugLaunch.checkSeek) {
                DebugLaunch.checkSeek = false
                val stemFiles = urls.filterNotNull()
                scope.launch(Dispatchers.IO) {
                    for (f in stemFiles) {
                        val at = 61.3
                        val (diff, peak) = DecodedStem.seekError(f, at)
                        Log.d("player", "seek check ${f.name.substringAfter('-')} at $at s: largest difference $diff, loudest ${"%.3f".format(peak)} at frame ${DecodedStem.lastLoudest}")
                    }
                }
            }
            if (DebugLaunch.autoplay) {
                DebugLaunch.autoplay = false
                play()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "open", e)
            // the server ended the session: church playback is closed by the app's one handler
            if (e is ApiError.SignedOut) sessionEnded()
            // a church song with no saved stems and no server to get them from: not downloaded yet (it reopens when the network returns)
            phase = if (StorageRules.isNotDownloaded(e, song.isOnDevice)) Phase.Failed(StorageRules.NOT_DOWNLOADED, notDownloaded = true) else Phase.Failed(e.shownMessage)
        }
        changed()
    }

    /** Parts of combined stems come after the first play is ready: the ones the mix needs first, then warm ones, then the rest. */
    private fun fetchParts() {
        val audio = audio ?: return
        partsJob?.cancel()
        partsJob = scope.launch {
            while (isActive) {
                val missing = audio.stems.indices.filter { !engine.hasFile(it) }
                val needed = need.firstOrNull { it in missing }
                // on mobile data without a yes, only a part the mix needs now
                val next = needed ?: if (mayDownload(audio.songId)) warm.firstOrNull { it in missing } ?: missing.firstOrNull() else null
                next ?: return@launch
                val file = try {
                    files.file(audio.stems[next], audio)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (e is ApiError.SignedOut) sessionEnded()
                    return@launch
                }
                try {
                    withContext(Dispatchers.IO) { engine.setFile(next, file) }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "part", e)
                }
                applyMix()
                sync()
            }
        }
    }

    /** Closes the song: the dock goes away. */
    fun dismiss() {
        close()
        store.edit { remove(LAST_SONG) }
    }

    fun close() {
        loadJob?.cancel()
        partsJob?.cancel()
        stopTicking()
        engine.release()
        isPlaying = false
        position = 0.0
        duration = 0.0
        stems = emptyList()
        mix = emptyList()
        gains = emptyList()
        loaded = emptyList()
        audio = null
        song = null
        phase = Phase.Idle
        abandonFocus()
        changed()
    }

    /** Signed out: nothing of the songs stays on the device. */
    fun forgetEverything() {
        dismiss()
        allowedOnMobileData.clear()
        files.removeAll()
        // a device song's settings and the chart display settings stay: they are not the church's
        prefs.forgetChurch()
        offline.forget()
        store.edit { clear() }
    }

    // Transport

    fun togglePlay() = if (isPlaying) pause() else play()

    fun play() {
        if (phase != Phase.Ready) return
        if (!requestFocus()) return
        connectSession()
        engine.play()
        song?.takeUnless { it.isOnDevice }?.let { files.touch(it.id) }
        sync()
        note("play")
        startTicking()
        changed()
    }

    fun pause() {
        engine.pause()
        sync()
        note("pause")
        stopTicking()
        changed()
    }

    fun seek(seconds: Double) {
        engine.seek(seconds)
        sync()
        note("seek")
        changed()
    }

    /** Where the song is right now (the shown position updates 10 times a second; a tap needs the exact one). */
    fun playhead(): Double = engine.position
    /** The position heard when a touch happened at `eventNanos` (`System.nanoTime` clock): latency of the output taken off. */
    fun heardPlayhead(eventNanos: Long): Double = engine.heardPosition(eventNanos)

    fun skip(seconds: Double) = seek(engine.position + seconds)

    private fun ended() {
        sync()
        note("ended")
        stopTicking()
        changed()
    }

    // Mix, key, tempo, click

    fun toggleMute(i: Int) = change(i) { it.copy(muted = !it.muted) }
    fun toggleSolo(i: Int) = change(i) { it.copy(solo = !it.solo) }
    fun setVolume(i: Int, volume: Float) = change(i) { it.copy(volume = volume) }

    private fun change(i: Int, edit: (MixState) -> MixState) {
        if (i !in mix.indices) return
        mix = mix.toMutableList().also { it[i] = edit(it[i]) }
        applyMix()
        note("mix ${stems[i].name} ${mix[i]}")
        // a part the new mix needs goes to the front of the downloads
        if (need.isNotEmpty()) fetchParts()
    }

    private fun applyMix() {
        val result = Mix.compute(layout, mix, stems.indices.map { engine.hasFile(it) })
        need = result.need
        warm = result.warm
        gains = result.gains
        loaded = stems.indices.map { engine.hasFile(it) }
        engine.setGains(result.gains)
    }

    /** Back to the mix as recorded: every stem at full volume, nothing muted or soloed. */
    fun resetMix() {
        mix = List(stems.size) { MixState() }
        applyMix()
    }

    fun stepKey(by: Int) = changeKey(engine.key + by)

    /** The key, semitones from the recording; the chart shows the same. */
    fun changeKey(semitones: Int) {
        engine.setKey(semitones)
        song?.let { prefs.setKey(it.id, engine.key) }
        sync()
        note("key")
    }

    /** One step faster (+1) or slower (-1): a whole BPM when the tempo is known, else 5 %. */
    fun stepTempo(dir: Int) {
        engine.setTempo(KeyTempo.step(engine.tempo, dir, audio?.bpm ?: song?.bpm))
        song?.let { prefs.setTempo(it.id, engine.tempo) }
        sync()
        note("tempo")
        changed()
    }

    fun resetKeyAndTempo() {
        engine.setKey(0)
        engine.setTempo(1.0)
        song?.let {
            prefs.setKey(it.id, 0)
            prefs.setTempo(it.id, 1.0)
        }
        sync()
        changed()
    }

    fun toggleClick() = setClick(!engine.clickOn)
    fun setClick(on: Boolean) {
        engine.clickOn = on
        sync()
    }
    /** The song has beats, so the click has something to play (the open song's saved ones). */
    val hasBeats: Boolean get() = audio?.beats?.isNotEmpty() == true
    /** Plays the click on another grid (the beats being set); null puts the song's own beats back. The stems are not touched. */
    fun previewBeats(grid: BeatGrid.Grid?) {
        val downbeats = grid?.downbeats.orEmpty().toSet()
        engine.setBeats(
            if (grid != null) grid.beats.mapIndexed { i, ms -> ClickBeat(ms / 1000.0, i in downbeats) } else audio?.beats.orEmpty(),
        )
    }

    private fun sync() {
        isPlaying = engine.isPlaying
        position = engine.position
        key = engine.key
        tempo = engine.tempo
        clickOn = engine.clickOn
        if (engine.duration > 0) duration = engine.duration
    }

    private fun changed() = onChange?.invoke()

    /** Testing (debug builds): a second later, how far apart the stems' decoders are (frames; it must be 0). */
    private fun checkStep() {
        scope.launch {
            delay(1_000)
            if (!engine.isPlaying) return@launch
            val at = engine.stemPositions
            val known = at.filterNotNull()
            val spread = if (known.isEmpty()) 0 else known.max() - known.min()
            Log.d("player", "[step] ${known.size} of ${at.size} stems, ${spread} frames apart")
        }
    }

    /** Testing (debug builds): what happened, in the log (`adb logcat -s player`). */
    private fun note(what: String) {
        if (!BuildConfig.DEV_TOOLS) return
        if (what == "play" || what == "seek" || what.startsWith("mix")) checkStep()
        val heard = stems.indices.filter { (gains.getOrNull(it) ?: 0f) > 0f }.map { stems[it].name }
        Log.d("player", "$what at ${"%.2f".format(engine.position)} key ${engine.key} tempo ${"%.3f".format(engine.tempo)} playing ${engine.isPlaying} heard $heard")
    }

    private fun startTicking() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                // the end is noticed here too, so the button and the position are right even if the engine's own signal is missed
                engine.checkEnd()
                position = engine.position
                if (isPlaying != engine.isPlaying) {
                    isPlaying = engine.isPlaying
                    changed()
                }
                delay(100)
            }
        }
    }

    private fun stopTicking() {
        ticker?.cancel()
        ticker = null
    }

    // Audio focus, headphones, the media session

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        // a call or another player: pause, and stay paused (the person presses Play again)
        .setOnAudioFocusChangeListener { change -> if (change < 0 && isPlaying) scope.launch { pause() } }
        .build()
    private var noisyRegistered = false
    private val noisy = object : BroadcastReceiver() {
        // headphones out: stop, as every player does, instead of playing out loud
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pause()
        }
    }

    private fun requestFocus(): Boolean {
        val granted = audioManager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted && !noisyRegistered) {
            ContextCompat.registerReceiver(context, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
            noisyRegistered = true
        }
        return granted
    }

    private fun abandonFocus() {
        audioManager.abandonAudioFocusRequest(focus)
        if (noisyRegistered) {
            quietly { context.unregisterReceiver(noisy) }
            noisyRegistered = false
        }
    }

    /** Starts the media session's service (lock screen, notification, headset buttons) the first time a song plays. */
    private fun connectSession() {
        if (controller != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({ controller = runCatching { future.get() }.getOrNull() }, ContextCompat.getMainExecutor(context))
    }

    private companion object {
        const val TAG = "PlayerModel"
        const val LAST_SONG = "lastSong"
    }
}

/** 72 -> "72", 72.5 -> "72.5" */
fun formatBpm(bpm: Double): String = if (bpm == Math.floor(bpm)) bpm.toLong().toString() else "%.1f".format(bpm)
