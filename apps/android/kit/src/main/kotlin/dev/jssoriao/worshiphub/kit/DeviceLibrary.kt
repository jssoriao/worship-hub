package dev.jssoriao.worshiphub.kit

import dev.jssoriao.worshiphub.music.BeatGrid
import dev.jssoriao.worshiphub.music.ChartFile
import dev.jssoriao.worshiphub.music.Key
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.UUID

/**
 * Songs that live on this device only (no account, outside every church; see docs/native-apps.md, "Where songs come
 * from"): stems the person imported, and their chart and beats. Kept in the app's own files folder, which the system does
 * not clear and tidying never touches, one folder per song named by its id (`<id>/song.json`, `<id>/stems/NN.ext`,
 * `<id>/chart.pro`, `<id>/beats.json`). Never uploaded.
 *
 * An import is built in `.staging/<uuid>`, checked, and moved into place with one rename, so a song folder is whole or not
 * there. A delete moves the folder into `.trash` first. [cleanup] empties both at app start.
 */
class DeviceLibrary(private val root: File) {
    /** What is kept about a device song besides its files (`song.json`, schema version 2; version 1 had `addedAt`). */
    @Serializable
    data class Entry(
        val id: String,
        val title: String,
        val artist: String? = null,
        val key: String? = null,
        val bpm: Double? = null,
        val meter: Int? = null,
        /** milliseconds since 1970 */
        val added: Long = 0,
        /** the stems, in the order they were found (shown in band order) */
        val stems: List<Stem> = emptyList(),
        val schemaVersion: Int = SCHEMA,
        /** version 1's name for `added`; read, never written */
        val addedAt: Long? = null,
        /** a stem file `song.json` lists is not on the device: the song is chart-only until it is removed (not stored) */
        @Transient val missing: Boolean = false,
    ) {
        /** `file`: name inside the song's `stems/` folder (`01.mp3`); `name` and `group` are what is shown */
        @Serializable
        data class Stem(val file: String, val name: String, val group: String, val mix: Boolean)

        val song: Song get() = Song(id, title, artist, key, bpm, meter, hasStems = stems.isNotEmpty() && !missing)
    }

    /** A folder that looks like a song but cannot be opened (damaged or from a newer app): only Delete is offered. */
    data class Broken(val id: String, val bytes: Long)

    /**
     * One audio file to import: its path in what the person picked (`bass.mp3`, `guitar/guitar.mp3`: shown names come from
     * it), its group, its size when known (-1 when not), and its bytes.
     */
    class Found(val file: String, val group: String, val size: Long = -1, val open: () -> InputStream)

    /** What `beats.json` holds: the click's grid and the tempo and meter it was made from. */
    data class Beats(val bpm: Double, val meter: Int, val grid: BeatGrid.Grid)

    @Serializable
    private class BeatsFile(val bpm: Double, val meter: Int, val beats: List<Long>, val downbeats: List<Int>)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val staging get() = File(root, STAGING)
    private val trash get() = File(root, TRASH)

    private fun folder(id: String): File {
        require(DeviceId.isValid(id)) { "bad song id" }
        val dir = File(root, id)
        require(dir.canonicalPath.startsWith(root.canonicalPath + File.separator)) { "bad song id" }
        return dir
    }

    // Reading

    /** Every device song that opens, newest first. */
    @Synchronized
    fun list(): List<Entry> = root.listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { entry(it.name) }.sortedByDescending { it.added }

    /** Folders named like a song that do not open: shown with their size and a Delete. */
    @Synchronized
    fun broken(): List<Broken> = root.listFiles().orEmpty()
        .filter { it.isDirectory && DeviceId.isValid(it.name) && entry(it.name) == null }
        .map { Broken(it.name, folderSize(it)) }

    @Synchronized
    fun entry(id: String): Entry? {
        if (!DeviceId.isValid(id)) return null
        val file = File(folder(id), "song.json")
        val text = runCatching { if (file.isFile && file.length() <= MAX_JSON_BYTES) file.readText() else null }.getOrNull() ?: return null
        val read = runCatching { json.decodeFromString(Entry.serializer(), text) }.getOrNull() ?: return null
        // the folder is the identity; a newer file is never read or rewritten by this app
        if (read.id != id || read.schemaVersion > SCHEMA || read.schemaVersion < 1) return null
        val stemsFolder = File(folder(id), "stems")
        val missing = read.stems.any { !File(stemsFolder, it.file).isFile }
        return read.copy(added = if (read.added > 0) read.added else read.addedAt ?: 0, addedAt = null, missing = missing)
    }

    /** Writes through a temporary file, so a crash leaves the old file or the new one, never half of it. */
    private fun writeAtomic(file: File, text: String) {
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(text)
        try {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: java.io.IOException) {
            temp.delete()
            throw e
        }
    }

    private fun encode(entry: Entry) = json.encodeToString(Entry.serializer(), entry.copy(addedAt = null, schemaVersion = SCHEMA))

    private fun write(entry: Entry) {
        writeAtomic(File(folder(entry.id), "song.json"), encode(entry))
    }

    // Importing

    /**
     * Imports a folder of stems (a plain folder, for tests and debug launches) as one song: audio at the top are single
     * stems; a subfolder is a group (its combined stem is the file named like the folder, `guitar/guitar.mp3`, the rest
     * its parts), as in a published song's folder.
     */
    fun importFolder(source: File, title: String, limits: ImportRules.Limits = ImportRules.Limits()): Entry = import(foundIn(source), title, limits)

    /** Imports audio files picked one by one as one song (single stems, no groups). */
    fun importFiles(files: List<File>, title: String, limits: ImportRules.Limits = ImportRules.Limits()): Entry =
        import(files.filter { isAudio(it.name) }.map { f -> Found(f.name, "", f.length()) { f.inputStream() } }, title, limits)

    /** Imports what was found (from a folder or picked files, wherever they come from) as one song. */
    fun import(found: List<Found>, title: String, limits: ImportRules.Limits = ImportRules.Limits()): Entry {
        val audio = found.filter { isAudio(it.file) }
        if (audio.isEmpty()) throw ApiError.Refused(NO_AUDIO)
        if (audio.size > limits.maxStems) throw ApiError.Refused("Too many files (${limits.maxStems} at most).")
        root.mkdirs()
        val budget = limits.budget(root)
        // sizes the source reports are hints: they refuse early, the bytes written are what count
        audio.forEach { budget.declare(it.size) }
        budget.reserve(audio.sumOf { maxOf(it.size, 0L) })
        return build(title, limits) { stemsFolder, _ ->
            val writer = StemWriter(stemsFolder, limits, budget)
            val stems = audio.map { item ->
                val parts = item.file.split('/', '\\').filter { it.isNotEmpty() }
                if (parts.isEmpty() || parts.any { it == ".." }) throw ApiError.Refused("That file name can't be used.")
                val name = ImportRules.cleanName(parts.last()) ?: throw ApiError.Refused("That file name can't be used.")
                val group = item.group.takeIf { it.isNotEmpty() }?.let { ImportRules.cleanName(it) ?: throw ApiError.Refused("That file name can't be used.") }.orEmpty()
                val file = item.open().use { writer.copy(name.substringAfterLast('.'), it) }
                stem(file, name, group)
            }
            Built(stems, null)
        }
    }

    /**
     * Imports the audio of a zip that is already a file (see [ZipImport]): its top-level folder is removed, folders become
     * groups, a chart at the top becomes the chart.
     */
    fun importZip(zip: File, title: String, limits: ImportRules.Limits = ImportRules.Limits(), copiedBytes: Long = 0L): Entry {
        root.mkdirs()
        val budget = limits.budget(root)
        // the copy of the zip and its inflated bytes share one total
        budget.seed(copiedBytes)
        return build(title, limits) { stemsFolder, _ ->
            val result = ZipImport.extract(zip, stemsFolder, limits, budget)
            Built(result.stems, result.chart)
        }
    }

    /** Copies `open()` into a file of this library's staging folder (counted in the budget), imports it, deletes the copy. */
    fun importZip(open: () -> InputStream, title: String, limits: ImportRules.Limits = ImportRules.Limits()): Entry {
        root.mkdirs()
        staging.mkdirs()
        val copy = File(staging, UUID.randomUUID().toString() + ".zip")
        try {
            val copied = copyBounded(open, copy, limits)
            return importZip(copy, title, limits, copied)
        } finally {
            copy.delete()
        }
    }

    private class Built(val stems: List<Entry.Stem>, val chart: String?)

    /**
     * Builds the song in `.staging/<uuid>`, writes `song.json` last and reads it back, then moves the folder to its id with
     * one rename. Any failure leaves nothing behind.
     */
    @Synchronized
    private fun build(title: String, limits: ImportRules.Limits, fill: (stems: File, staged: File) -> Built): Entry {
        val id = DeviceId.PREFIX + randomId()
        val staged = File(staging, UUID.randomUUID().toString())
        try {
            val stemsFolder = File(staged, "stems")
            stemsFolder.mkdirs()
            val built = fill(stemsFolder, staged)
            if (built.stems.isEmpty()) throw ApiError.Refused(NO_AUDIO)
            built.chart?.let { writeAtomic(File(staged, "chart.pro"), it) }
            val entry = Entry(id, DisplayName.clean(title, "New Song"), added = System.currentTimeMillis(), stems = built.stems)
            val text = encode(entry)
            writeAtomic(File(staged, "song.json"), text)
            // read back what was written before it counts
            if (runCatching { json.decodeFromString(Entry.serializer(), File(staged, "song.json").readText()) }.getOrNull() != entry.copy(schemaVersion = SCHEMA)) {
                throw ApiError.Refused("This song couldn't be saved.")
            }
            if (built.stems.any { !File(stemsFolder, it.file).isFile }) throw ApiError.Refused("This song couldn't be saved.")
            val target = File(root, id)
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return entry
        } catch (e: java.io.IOException) {
            throw ApiError.Refused("This song couldn't be saved.")
        } finally {
            staged.deleteRecursively()
            // `.staging` stays tidy even if it was only used for a copy
            staging.takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
        }
    }

    /** Copies a zip's bytes to `target`, counting every byte in the budget (a file that is too big or does not fit is refused). */
    fun copyBounded(open: () -> InputStream, target: File, limits: ImportRules.Limits): Long {
        target.parentFile?.mkdirs()
        val budget = limits.budget(target.parentFile ?: root)
        try {
            var total = 0L
            open().use { input ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        budget.consume(n.toLong())
                        out.write(buffer, 0, n)
                        total += n
                    }
                }
            }
            return total
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    /** Removes what an unfinished import or delete left (`.staging`, `.trash`). Run at app start. */
    @Synchronized
    fun cleanup() {
        staging.deleteRecursively()
        trash.deleteRecursively()
    }

    // Playing

    /** The song's audio as the player reads it: its stems as files on this device, in band order, and its beats. Null when a stem is missing. */
    @Synchronized
    fun audio(id: String): SongAudio? {
        val entry = entry(id) ?: return null
        if (entry.missing || entry.stems.isEmpty()) return null
        val stemsFolder = File(folder(id), "stems")
        val stems = entry.stems.map { s -> SongStem(s.file, s.name, s.group, s.mix, File(stemsFolder, s.file).toURI().toString(), version = null) }
        val grid = beats(id)?.grid
        val downbeats = grid?.downbeats.orEmpty().toSet()
        val clicks = grid?.beats.orEmpty().mapIndexed { i, ms -> ClickBeat(ms / 1000.0, i in downbeats) }
        return SongAudio(id, tier = null, tiers = emptyList(), stems = stems.sortedWith(SongAudio.BAND_ORDER), key = entry.key, bpm = entry.bpm, meter = entry.meter, beats = clicks)
    }

    /** Where a stem of a device song is (the player reads it from there); never outside the song's `stems/` folder. */
    fun fileOf(id: String, stem: SongStem): File {
        val stems = File(folder(id), "stems")
        val file = File(stems, stem.id)
        require(file.canonicalPath.startsWith(stems.canonicalPath + File.separator)) { "bad file name" }
        return file
    }

    // Details

    @Synchronized
    fun rename(id: String, title: String) {
        val entry = entry(id) ?: return
        val clean = DisplayName.clean(title, "")
        if (clean.isNotEmpty()) write(entry.copy(title = clean))
    }

    /**
     * Changes what the person typed about the song: title (required), artist (optional), key (a key name, else none). Text is
     * cleaned like any shown name. Gives the song as it is now.
     */
    @Synchronized
    fun updateFacts(id: String, title: String, artist: String?, key: String?): Entry {
        val entry = entry(id) ?: throw ApiError.Refused(GONE)
        val clean = DisplayName.clean(title, "")
        if (clean.isEmpty()) throw ApiError.Refused("Give the song a name.")
        val updated = entry.copy(title = clean, artist = artist?.let { DisplayName.clean(it, "") }?.ifEmpty { null }, key = key?.let { Key.of(it) }?.name)
        write(updated)
        return updated
    }

    /** The song's chart (ChordPro), if it has one. */
    fun chart(id: String): String? {
        val file = File(folder(id), "chart.pro")
        if (!file.isFile) return null
        return file.inputStream().use { ChartFile.readBounded(it, ChartFile.DEVICE_MAX) }?.toString(Charsets.UTF_8)
    }

    /** Whether the song has a chart file, without reading it. */
    fun hasChart(id: String): Boolean = File(folder(id), "chart.pro").isFile

    /** Whether the song has beats set, without reading them. */
    fun hasBeats(id: String): Boolean = File(folder(id), "beats.json").isFile

    /** Saves the chart (blank removes it). Over the device limit is refused. */
    @Synchronized
    fun saveChart(id: String, text: String?) {
        val file = File(folder(id), "chart.pro")
        if (text.isNullOrBlank()) {
            file.delete()
            return
        }
        if (text.toByteArray().size > ChartFile.DEVICE_MAX) throw ApiError.Refused("This chart is too long.")
        if (entry(id) == null) throw ApiError.Refused(GONE)
        writeAtomic(file, text)
    }

    /** The song's beats, or null when it has none (or the file is damaged: then it is as if there were none). */
    @Synchronized
    fun beats(id: String): Beats? = runCatching {
        val file = File(folder(id), "beats.json")
        if (!file.isFile || file.length() > MAX_BEATS_BYTES) return null
        val f = json.decodeFromString(BeatsFile.serializer(), file.readText())
        BeatGrid.checkBounds(f.bpm, f.meter)
        require(f.beats.size <= BeatGrid.MAX_BEATS && f.beats.first() >= 0)
        require(f.beats.zipWithNext().all { (a, b) -> a < b } && f.downbeats.all { it in f.beats.indices })
        Beats(f.bpm, f.meter, BeatGrid.Grid(f.beats, f.downbeats))
    }.getOrNull()

    /** Keeps the beats for the click, and the tempo and meter with the song. */
    @Synchronized
    fun saveBeats(id: String, bpm: Double, meter: Int, grid: BeatGrid.Grid) {
        val entry = entry(id) ?: throw ApiError.Refused(GONE)
        val text = try {
            BeatGrid.toMusicJson(bpm, meter, grid)
        } catch (e: IllegalArgumentException) {
            throw ApiError.Refused(e.message ?: "These beats can't be used.")
        }
        if (grid.beats.isEmpty() || text.length > MAX_BEATS_BYTES) throw ApiError.Refused("These beats can't be used.")
        writeAtomic(File(folder(id), "beats.json"), text)
        write(entry.copy(bpm = bpm, meter = meter))
    }

    /** Removes the beats (the click goes quiet for this song). */
    @Synchronized
    fun clearBeats(id: String) {
        val entry = entry(id) ?: return
        File(folder(id), "beats.json").delete()
        write(entry.copy(bpm = null, meter = null))
    }

    // Size and removal

    /** Bytes the song takes on the device. */
    fun size(id: String): Long = folderSize(folder(id))

    private fun folderSize(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Deletes the song: its folder is moved into `.trash` first (one rename), then emptied. An id that is not a device song's does nothing. */
    @Synchronized
    fun remove(id: String) {
        if (!DeviceId.isValid(id)) return
        val dir = runCatching { folder(id) }.getOrNull()?.takeIf { it.exists() } ?: return
        trash.mkdirs()
        val aside = File(trash, UUID.randomUUID().toString())
        if (dir.renameTo(aside)) aside.deleteRecursively() else dir.deleteRecursively()
        trash.takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
    }

    companion object {
        const val ID_PREFIX = DeviceId.PREFIX
        const val SCHEMA = 2
        const val STAGING = ".staging"
        const val TRASH = ".trash"

        /** The audio Android decodes (AIFF and CAF, which iOS takes too, have no Android decoder). */
        val AUDIO_EXTENSIONS = setOf("wav", "mp3", "m4a", "aac", "flac")
        private const val MAX_BEATS_BYTES = 1024 * 1024
        private const val MAX_JSON_BYTES = 1024 * 1024
        private const val GONE = "This song is no longer on this device."
        const val NO_AUDIO = "No audio files there (WAV, MP3, M4A, FLAC)."

        fun isAudio(name: String) = name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS

        /** One stem as `song.json` keeps it: the generated file, the shown name, the group and whether it is the group's combined stem. */
        internal fun stem(file: String, originalName: String, group: String): Entry.Stem {
            val base = originalName.substringBeforeLast('.')
            val shown = DisplayName.clean(SongAudio.prettyName(originalName), "Stem")
            return Entry.Stem(file, shown, group, group.isNotEmpty() && base.equals(group, ignoreCase = true))
        }

        /** What a plain folder holds, as the importer reads it: top-level audio, and one level of groups. */
        fun foundIn(source: File): List<Found> {
            val out = mutableListOf<Found>()
            for (item in source.listFiles().orEmpty().filter { !it.name.startsWith(".") }.sortedBy { it.name }) {
                if (item.isDirectory) {
                    for (f in item.listFiles().orEmpty().filter { !it.name.startsWith(".") && it.isFile && isAudio(it.name) }.sortedBy { it.name }) {
                        out.add(Found("${item.name}/${f.name}", item.name, f.length()) { f.inputStream() })
                    }
                } else if (isAudio(item.name)) {
                    out.add(Found(item.name, "", item.length()) { item.inputStream() })
                }
            }
            return out
        }

        private val random = SecureRandom()
        internal fun randomId(): String {
            val alphabet = "0123456789abcdefghijklmnopqrstuvwxyz"
            return (1..24).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        }
    }
}

/** A song of this device's library (not of a church). */
val Song.isOnDevice: Boolean get() = DeviceId.looksLikeDevice(id)
