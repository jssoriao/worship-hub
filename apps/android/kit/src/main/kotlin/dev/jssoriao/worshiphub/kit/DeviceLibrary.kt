package dev.jssoriao.worshiphub.kit

import dev.jssoriao.worshiphub.music.BeatCandidate
import dev.jssoriao.worshiphub.music.BeatChoice
import dev.jssoriao.worshiphub.music.BeatFile
import dev.jssoriao.worshiphub.music.BeatFileChoice
import dev.jssoriao.worshiphub.music.BeatFileException
import dev.jssoriao.worshiphub.music.BeatFileResult
import dev.jssoriao.worshiphub.music.BeatGrid
import dev.jssoriao.worshiphub.music.ChartFile
import dev.jssoriao.worshiphub.music.ChordsChoice
import dev.jssoriao.worshiphub.music.ChordsFile
import dev.jssoriao.worshiphub.music.ChordsFileChoice
import dev.jssoriao.worshiphub.music.ChordsFileException
import dev.jssoriao.worshiphub.music.ChordsFileResult
import dev.jssoriao.worshiphub.music.ChordsSource
import dev.jssoriao.worshiphub.music.DeviceAnalysis
import dev.jssoriao.worshiphub.music.ChartFileText
import dev.jssoriao.worshiphub.music.Key
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.UUID

/**
 * Songs that live on this device only (no account, outside every church; see docs/native-apps.md, "Where songs come
 * from"): stems the person imported, and their chart and beats. Kept in the app's own files folder, which the system does
 * not clear and tidying never touches, one folder per song named by its id (`<id>/song.json` with the beats in it,
 * `<id>/stems/NN.ext`, `<id>/chart.pro`). Never uploaded.
 *
 * An import is built in `.staging/<uuid>`, checked, and moved into place with one rename, so a song folder is whole or not
 * there. A delete moves the folder into `.trash` first. [cleanup] empties both at app start and removes folders an import left half done.
 */
class DeviceLibrary(
    private val root: File,
    /** The length in seconds of an audio file, or null when it can't be read (the app measures with the system's readers). */
    private val measure: ((File) -> Double?)? = null,
) {
    /**
     * What is kept about a device song besides its files (`song.json`, schema version 2). A file with no version is version 1:
     * it had `addedAt` (epoch ms) for `added` and no beats (they lived in `beats.json`); both are read and rewritten as 2.
     */
    @Serializable
    data class Entry(
        val id: String,
        val title: String,
        val artist: String? = null,
        val key: String? = null,
        val bpm: Double? = null,
        val meter: Int? = null,
        /** the click's beat times in ms, and the indices of the bar starts (set together; null = no beats) */
        val beats: List<Long>? = null,
        val downbeats: List<Int>? = null,
        /** milliseconds since 1970 */
        val added: Long = 0,
        /** the stems, in the order they were found (shown in band order) */
        val stems: List<Stem> = emptyList(),
        val schemaVersion: Int = 1,
        /** version 1's name for `added`; read, never written */
        val addedAt: Long? = null,
        /** a stem file `song.json` lists is not on the device: the song is chart-only until it is removed (not stored) */
        @Transient val missing: Boolean = false,
        /** how many files an import left out (links, hidden, unusable names, other kinds); only set on the result of an import */
        @Transient val skipped: Int = 0,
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

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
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
    fun list(): List<Entry> = root.listFiles().orEmpty().filter { isRealFolder(it) }.mapNotNull { entry(it.name) }.sortedByDescending { it.added }

    /** Folders named like a song with a `song.json` that does not open: shown with their size and a Delete. A folder with no `song.json` is import litter, swept by [cleanup]. */
    @Synchronized
    fun broken(): List<Broken> = root.listFiles().orEmpty()
        .filter { isRealFolder(it) && DeviceId.isValid(it.name) && File(it, "song.json").isFile && entry(it.name) == null }
        .map { Broken(it.name, folderSize(it)) }

    @Synchronized
    fun entry(id: String): Entry? {
        if (!DeviceId.isValid(id)) return null
        // an operation a crash interrupted is finished before anything is read
        recoverChart(folder(id))
        return readEntry(id)
    }
    /** `song.json` of `id` as it is now (no recovery: the chart journal itself reads it). */
    private fun readEntry(id: String): Entry? {
        val dir = folder(id)
        val file = File(dir, "song.json")
        val text = runCatching { if (file.isFile && file.length() <= MAX_JSON_BYTES) file.readText() else null }.getOrNull() ?: return null
        val read = runCatching { json.decodeFromString(Entry.serializer(), text) }.getOrNull() ?: return null
        // the folder is the identity; a newer file is never read or rewritten by this app
        if (read.id != id || read.schemaVersion > SCHEMA || read.schemaVersion < 1) return null
        var current = read.copy(added = if (read.added > 0) read.added else read.addedAt ?: 0, addedAt = null)
        // beats that do not make a usable grid are as if there were none
        if (current.beats != null && !usable(current)) current = current.copy(beats = null, downbeats = null)
        // version 1 kept its beats in `beats.json`: they move into `song.json`
        val old = File(dir, "beats.json")
        if (current.beats == null && old.isFile) readOldBeats(old)?.let { b ->
            current = current.copy(bpm = b.bpm, meter = b.meter, beats = b.grid.beats, downbeats = b.grid.downbeats)
        }
        if (read.schemaVersion < SCHEMA || old.exists()) {
            // best effort: a failed rewrite leaves the old file, which is read the same way next time
            if (runCatching { write(current) }.isSuccess) old.delete()
        }
        val stemsFolder = File(dir, "stems")
        val missing = current.stems.any { !File(stemsFolder, it.file).isFile }
        return current.copy(schemaVersion = SCHEMA, missing = missing)
    }
    private fun usable(e: Entry): Boolean = runCatching {
        val grid = BeatGrid.Grid(e.beats.orEmpty(), e.downbeats.orEmpty())
        grid.check()
        BeatGrid.checkBounds(e.bpm ?: error("no tempo"), e.meter ?: error("no meter"))
    }.isSuccess
    private fun readOldBeats(file: File): Beats? = runCatching {
        if (file.length() > MAX_BEATS_BYTES) return null
        val f = json.decodeFromString(BeatsFile.serializer(), file.readText())
        BeatGrid.checkBounds(f.bpm, f.meter)
        require(f.beats.size <= BeatGrid.MAX_BEATS && f.beats.first() >= 0)
        require(f.beats.zipWithNext().all { (a, b) -> a < b } && f.downbeats.all { it in f.beats.indices })
        Beats(f.bpm, f.meter, BeatGrid.Grid(f.beats, f.downbeats))
    }.getOrNull()
    private fun isRealFolder(f: File) = Files.isDirectory(f.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
    /** Writes through a temporary file that is read back before the one rename, so a crash leaves the old file or the new one, never half of it. */
    private fun writeAtomic(file: File, text: String, verify: (String) -> Boolean = { true }) {
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            temp.writeText(text)
            val back = temp.readText()
            if (back != text || !verify(back)) throw java.io.IOException("read back differs")
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: java.io.IOException) {
            temp.delete()
            throw e
        }
    }
    private fun encode(entry: Entry) = json.encodeToString(Entry.serializer(), entry.copy(addedAt = null, schemaVersion = SCHEMA))
    private fun write(entry: Entry) {
        val want = entry.copy(addedAt = null, schemaVersion = SCHEMA, missing = false, skipped = 0)
        writeAtomic(File(folder(entry.id), "song.json"), encode(entry)) { back ->
            runCatching { json.decodeFromString(Entry.serializer(), back) }.getOrNull() == want
        }
    }
    // Importing

    /**
     * Imports a folder of stems (a plain folder, for tests and debug launches) as one song: audio at the top are single
     * stems; a subfolder is a group (its combined stem is the file named like the folder, `guitar/guitar.mp3`, the rest
     * its parts), as in a published song's folder.
     */
    fun importFolder(source: File, title: String, limits: ImportRules.Limits = ImportRules.Limits()): Entry {
        val scan = scanFolder(source)
        return import(scan.found, title, limits, scan.skipped, scan.beat.result, scan.chords.source)
    }

    /** Imports audio files picked one by one as one song (single stems, no groups). */
    fun importFiles(files: List<File>, title: String, limits: ImportRules.Limits = ImportRules.Limits()): Entry =
        import(files.filter { isAudio(it.name) }.map { f -> Found(f.name, "", f.length()) { f.inputStream() } }, title, limits)

    /** Imports what was found (from a folder or picked files, wherever they come from) as one song. */
    fun import(found: List<Found>, title: String, limits: ImportRules.Limits = ImportRules.Limits(), skipped: Int = 0, beat: BeatFileResult? = null, chords: ChordsSource? = null): Entry {
        val audio = found.filter { isAudio(it.file) }
        val left = skipped + found.size - audio.size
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
            Built(stems, null, left, beat, chords)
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
            Built(result.stems, result.chart, result.skipped, result.beat, result.chords)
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

    private fun chordsAnalysis(source: ChordsSource?, songKey: String?, stems: List<Entry.Stem>, folder: File, beat: BeatFileResult?): String? {
        if (source == null) return null
        val length = measure?.let { m -> stems.mapNotNull { m(File(folder, it.file)) }.maxOrNull() }
        val result = try {
            ChordsFile.read(source.chords, source.key, songKey, length)
        } catch (_: ChordsFileException) {
            // nothing usable inside the song: it is added without chords
            return null
        }
        return DeviceAnalysis.json(result, beat?.bpm, beat?.grid, beat?.meter)
    }

    private fun trimmedToStems(beat: BeatFileResult?, stems: List<Entry.Stem>, folder: File): BeatFileResult? {
        val measure = measure ?: return beat
        if (beat == null) return null
        val length = stems.mapNotNull { measure(File(folder, it.file)) }.maxOrNull() ?: return beat
        return try {
            beat.trimmedTo(length)
        } catch (_: BeatFileException) {
            // nothing of the grid fits inside the song: the song is added without beats
            null
        }
    }

    /** The song's length in seconds: its longest stem, measured. Null when it has no stems, can't be read or nothing measures. */
    fun songLength(id: String): Double? {
        val measure = measure ?: return null
        val entry = entry(id) ?: return null
        return entry.stems.mapNotNull { measure(File(File(root, "$id/stems"), it.file)) }.maxOrNull()
    }

    private class Built(val stems: List<Entry.Stem>, val chart: String?, val skipped: Int = 0, val beat: BeatFileResult? = null, val chords: ChordsSource? = null)

    /**
     * Builds the song in `.staging/<uuid>`, writes `song.json` last and reads it back, then moves the folder to its id with
     * one rename. Any failure leaves nothing behind.
     */
    @Synchronized
    private fun build(title: String, limits: ImportRules.Limits, chartOnly: Boolean = false, fill: (stems: File, staged: File) -> Built): Entry {
        val id = DeviceId.PREFIX + randomId()
        val staged = File(staging, UUID.randomUUID().toString())
        try {
            val stemsFolder = File(staged, "stems")
            stemsFolder.mkdirs()
            val built = fill(stemsFolder, staged)
            if (built.stems.isEmpty() && !chartOnly) throw ApiError.Refused(NO_AUDIO)
            built.chart?.let { writeAtomic(File(staged, "chart.pro"), it) }
            // the song's key is the imported chart's `{key: X}` (the same rule as a chart replace)
            val chartKey = built.chart?.let { ChartFileText.key(it) }?.let { dev.jssoriao.worshiphub.music.Key.of(it) }?.name
            // beats after the end of the song (the measured length of its longest stem) are left out
            val beat = trimmedToStems(built.beat, built.stems, stemsFolder)
            // the chords file is read again now: spelled by the chart's key when there is no key file, and cut at the measured length
            chordsAnalysis(built.chords, chartKey, built.stems, stemsFolder, beat)?.let { writeAtomic(File(staged, DeviceAnalysis.FILE_NAME), it) }
            val entry = Entry(
                id, DisplayName.clean(title), added = System.currentTimeMillis(), key = chartKey, stems = built.stems, schemaVersion = SCHEMA,
                bpm = beat?.bpm, meter = beat?.meter, beats = beat?.grid?.beats, downbeats = beat?.grid?.downbeats,
            )
            // written through a temp file and read back before it counts
            writeAtomic(File(staged, "song.json"), encode(entry)) { back ->
                runCatching { json.decodeFromString(Entry.serializer(), back) }.getOrNull() == entry
            }
            if (built.stems.any { !File(stemsFolder, it.file).isFile }) throw ApiError.Refused("This song couldn't be saved.")
            val target = File(root, id)
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return entry.copy(skipped = built.skipped)
        } catch (e: java.io.IOException) {
            throw ApiError.Refused("This song couldn't be saved.")
        } finally {
            staged.deleteRecursively()
            // `.staging` stays tidy even if it was only used for a copy
            staging.takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
        }
    }

    /** What the zip holds, read from its directory only (nothing is written). */
    fun scanZip(zip: File, limits: ImportRules.Limits = ImportRules.Limits()): ImportSummary = ZipImport.scan(zip, limits)

    /** A song with a title and a chart and no stems (stems can't be added to it later: a new song is imported instead). */
    fun createChartOnly(title: String, chart: String, limits: ImportRules.Limits = ImportRules.Limits()): Entry {
        if (chart.isBlank()) throw ApiError.Refused("That chart is empty.")
        if (chart.toByteArray().size > ChartFile.DEVICE_MAX) throw ApiError.Refused("This chart is too long.")
        root.mkdirs()
        return build(title, limits, chartOnly = true) { _, _ -> Built(emptyList(), chart) }
    }
    /** Copies a zip's bytes to `target`, counting every byte in the budget and stopping at the compressed-zip cap (a file that is too big or does not fit is refused). */
    fun copyBounded(open: () -> InputStream, target: File, limits: ImportRules.Limits): Long {
        target.parentFile?.mkdirs()
        val budget = limits.budget(target.parentFile ?: root)
        try {
            var total = 0L
            open().use { input ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        // a zip over the compressed cap stops here, not after it is all written
                        if (total + n > limits.maxZipBytes) throw ApiError.Refused(ZipImport.UNREADABLE)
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

    /**
     * Removes what an unfinished import or delete left: `.staging`, `.trash`, and song-named folders with no `song.json`
     * that are over an hour old. A folder with a `song.json` that can't be read is never removed (the person may want it
     * back; it shows as a broken row). Run at app start, off the main thread.
     */
    @Synchronized
    fun cleanup(now: Long = System.currentTimeMillis()) {
        staging.deleteRecursively()
        trash.deleteRecursively()
        for (dir in root.listFiles().orEmpty()) {
            if (!isRealFolder(dir) || !DeviceId.isValid(dir.name)) continue
            if (File(dir, "song.json").exists()) continue
            if (now - dir.lastModified() > STALE_MS) dir.deleteRecursively()
        }
    }

    // Playing

    /** The song's audio as the player reads it: its stems as files on this device, in band order, and its beats. Null when a stem is missing. */
    @Synchronized
    fun audio(id: String): SongAudio? {
        val entry = entry(id) ?: return null
        if (entry.missing || entry.stems.isEmpty()) return null
        val stemsFolder = File(folder(id), "stems")
        val stems = entry.stems.map { s -> SongStem(s.file, s.name, s.group, s.mix, File(stemsFolder, s.file).toURI().toString(), version = null) }
        val grid = entry.beats?.let { BeatGrid.Grid(it, entry.downbeats.orEmpty()) }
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
    @Synchronized
    fun chart(id: String): String? {
        val dir = folder(id)
        recoverChart(dir)
        val file = File(dir, CHART)
        if (!file.isFile) return null
        return file.inputStream().use { ChartFile.readBounded(it, ChartFile.DEVICE_MAX) }?.toString(Charsets.UTF_8)
    }
    /** Whether the song has a chart file, without reading it. */
    @Synchronized
    fun hasChart(id: String): Boolean {
        val dir = folder(id)
        recoverChart(dir)
        return File(dir, CHART).isFile
    }
    /** Whether the song has beats set. */
    fun hasBeats(id: String): Boolean = entry(id)?.beats != null
    /** Saves the chart (blank removes it). Over the device limit is refused. */
    @Synchronized
    fun saveChart(id: String, text: String?) {
        if (text.isNullOrBlank()) removeChart(id) else importChart(id, text)
    }
    // Chart journal
    /** What a chart operation decided, written before the first change: `replace` (with the key the new chart names) or `remove`. */
    @Serializable
    internal class ChartJournal(val op: String, val key: String? = null)
    /** The points where a test makes an operation stop, as a crash would (nothing after it runs and nothing is cleaned up). */
    internal enum class ChartStep { ReplaceTempWritten, ReplaceMarkerWritten, ReplaceRenamed, ReplaceMetadataSaved, RemoveMarkerWritten, RemoveRenamed, RemoveTrashDeleted }
    internal class SimulatedCrash : RuntimeException("simulated crash")
    internal var faults: ((ChartStep) -> Unit)? = null
    private fun fault(step: ChartStep) = faults?.invoke(step)
    private fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
    private fun exists(f: File) = Files.exists(f.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
    private fun saveFailed() = ApiError.Refused("This song couldn't be saved.")
    /**
     * Keeps `text` as the song's chart (replacing one), after the one text rule. Journalled, so a crash or a failure at any
     * point leaves the old chart or the new one, never neither, and the song's key and the chart agree: the new text is written
     * to `chart.pro.tmp` and read back, then `chart.op` (the operation and the key to set) is written, then the temporary
     * file is renamed over `chart.pro`, the key is saved, and the marker is removed. A marker found later ([recoverChart],
     * before any read) is finished, never undone.
     */
    @Synchronized
    fun importChart(id: String, text: String): String {
        val dir = folder(id)
        if (entry(id) == null) throw ApiError.Refused(GONE)
        val clean = try {
            ChartFileText.validate(text.toByteArray())
        } catch (e: IllegalArgumentException) {
            throw ApiError.Refused(e.message ?: "That chart can't be used.")
        }
        val bytes = clean.toByteArray()
        val temp = File(dir, CHART_TEMP)
        val marker = File(dir, CHART_MARKER)
        try {
            try {
                temp.writeBytes(bytes)
                if (!temp.readBytes().contentEquals(bytes)) throw java.io.IOException("read back differs")
                fault(ChartStep.ReplaceTempWritten)
            } catch (e: SimulatedCrash) {
                throw e
            } catch (e: Exception) {
                temp.delete()
                throw e
            }
            val journal = ChartJournal("replace", ChartFileText.key(clean))
            try {
                writeAtomic(marker, json.encodeToString(ChartJournal.serializer(), journal))
                fault(ChartStep.ReplaceMarkerWritten)
            } catch (e: SimulatedCrash) {
                throw e
            } catch (e: Exception) {
                marker.delete()
                temp.delete()
                throw e
            }
            try {
                finishChart(dir, journal)
            } catch (e: SimulatedCrash) {
                throw e
            } catch (e: Exception) {
                // decided: before the rename nothing changed, so undo it; after it the new chart is in place, so finish
                if (exists(temp)) {
                    marker.delete()
                    temp.delete()
                    throw e
                }
                recoverChart(dir)
                if (exists(marker)) throw e
            }
            return clean
        } catch (e: java.io.IOException) {
            throw saveFailed()
        }
    }
    /** Removes the song's chart, through the same journal (the chart goes to `chart.pro.trash` first). The song's key stays. */
    @Synchronized
    fun removeChart(id: String) {
        val dir = folder(id)
        if (entry(id) == null) throw ApiError.Refused(GONE)
        val live = File(dir, CHART)
        val marker = File(dir, CHART_MARKER)
        if (!live.isFile) return
        val journal = ChartJournal("remove")
        try {
            try {
                writeAtomic(marker, json.encodeToString(ChartJournal.serializer(), journal))
                fault(ChartStep.RemoveMarkerWritten)
            } catch (e: SimulatedCrash) {
                throw e
            } catch (e: Exception) {
                marker.delete()
                throw e
            }
            try {
                finishChart(dir, journal)
            } catch (e: SimulatedCrash) {
                throw e
            } catch (e: Exception) {
                if (exists(live)) {
                    marker.delete() // still in place: the decision is undone
                    throw e
                }
                recoverChart(dir)
                if (exists(marker)) throw e
            }
        } catch (e: java.io.IOException) {
            throw saveFailed()
        }
    }
    /** Carries a decided operation to its end. Every step can be repeated, so it is also what recovery runs. */
    private fun finishChart(dir: File, journal: ChartJournal) {
        val temp = File(dir, CHART_TEMP)
        val live = File(dir, CHART)
        val trashed = File(dir, CHART_TRASH)
        val marker = File(dir, CHART_MARKER)
        when (journal.op) {
            "replace" -> {
                if (exists(temp)) {
                    // never put an unreadable file in place of the chart
                    val ok = runCatching { ChartFileText.validate(temp.readBytes()) }.isSuccess
                    if (!ok) {
                        temp.delete()
                        marker.delete()
                        return
                    }
                    move(temp, live)
                }
                fault(ChartStep.ReplaceRenamed)
                val key = journal.key?.let { dev.jssoriao.worshiphub.music.Key.of(it) }?.name
                val entry = readEntry(dir.name)
                if (key != null && entry != null && entry.key == null) write(entry.copy(key = key))
                fault(ChartStep.ReplaceMetadataSaved)
            }
            "remove" -> {
                if (exists(live)) {
                    trashed.delete()
                    move(live, trashed)
                }
                fault(ChartStep.RemoveRenamed)
                trashed.delete()
                // the marker stays until the chart is really gone, else recovery would put back a chart the person removed
                if (exists(trashed)) throw java.io.IOException("could not delete the removed chart")
                fault(ChartStep.RemoveTrashDeleted)
            }
            else -> {
                marker.delete() // a marker this app does not know decided nothing
                return
            }
        }
        marker.delete()
    }
    /**
     * Before a song is read: finishes an operation a crash interrupted, and clears what no operation owns. A chart that is
     * the only valid copy is never deleted.
     */
    private fun recoverChart(dir: File) {
        val names = listOf(CHART_MARKER, CHART_TEMP, CHART_TRASH, CHART_MARKER + ".tmp")
        if (names.none { exists(File(dir, it)) }) return
        val marker = File(dir, CHART_MARKER)
        val live = File(dir, CHART)
        val trashed = File(dir, CHART_TRASH)
        if (exists(marker)) {
            val journal = runCatching { json.decodeFromString(ChartJournal.serializer(), marker.readText()) }.getOrNull()
            if (journal != null) {
                // could not finish now: the marker keeps the decision for the next read
                runCatching { finishChart(dir, journal) }
                return
            }
            marker.delete() // an unreadable marker decided nothing
        }
        File(dir, CHART_MARKER + ".tmp").delete()
        File(dir, CHART_TEMP).delete()
        if (exists(trashed)) {
            // a removal's leftover with no marker: the chart goes back if nothing else is there
            if (exists(live)) trashed.delete() else runCatching { move(trashed, live) }
        }
    }
    /** The song's beats, or null when it has none (or they are unusable: then it is as if there were none). */
    @Synchronized
    fun beats(id: String): Beats? {
        val e = entry(id) ?: return null
        val beats = e.beats ?: return null
        return Beats(e.bpm ?: return null, e.meter ?: return null, BeatGrid.Grid(beats, e.downbeats.orEmpty()))
    }
    /** Keeps the beats (from a beat file), and the tempo and meter, in `song.json`: written to a temporary file, read back, one rename. */
    @Synchronized
    fun saveBeats(id: String, bpm: Double, meter: Int, grid: BeatGrid.Grid) {
        val entry = entry(id) ?: throw ApiError.Refused(GONE)
        try {
            BeatGrid.checkBounds(bpm, meter)
            grid.check()
        } catch (e: IllegalArgumentException) {
            throw ApiError.Refused(e.message ?: "These beats can't be used.")
        }
        write(entry.copy(bpm = bpm, meter = meter, beats = grid.beats, downbeats = grid.downbeats))
    }
    /** Whether the song has chords from a chords file (its `analysis.json`). */
    fun hasChords(id: String): Boolean = File(File(root, id), DeviceAnalysis.FILE_NAME).isFile

    /** The song's `analysis.json` (chords from a chords file) with its beats as they are now, or null when it has none. */
    fun analysisText(id: String): String? {
        if (entry(id) == null) return null
        val file = File(File(root, id), DeviceAnalysis.FILE_NAME)
        if (!file.isFile || file.length() > MAX_ANALYSIS_BYTES) return null
        val stored = runCatching { file.readText() }.getOrNull() ?: return null
        val b = beats(id)
        return DeviceAnalysis.withBeats(stored, b?.bpm, b?.grid, b?.meter)
    }

    /** "42 chords · key G" for the About sheet, or null when the song has no chords. */
    fun chordsSummary(id: String): String? {
        val root = runCatching { Json.parseToJsonElement(analysisText(id) ?: return null) as? JsonObject }.getOrNull() ?: return null
        val rows = root["chords"] as? JsonArray ?: return null
        val count = rows.count { ((it as? JsonArray)?.getOrNull(3) as? JsonPrimitive)?.content != "N" }
        val key = (root["key"] as? JsonPrimitive)?.content.orEmpty()
        return "$count chord${if (count == 1) "" else "s"}" + if (key.isEmpty()) "" else " · key $key"
    }

    /** Keeps the chords (from a chords file) as `analysis.json` beside `song.json`: a temporary file, read back, one rename. */
    @Synchronized
    fun saveChords(id: String, chords: ChordsFileResult) {
        if (entry(id) == null) throw ApiError.Refused("This song is no longer on this device.")
        val b = beats(id)
        val text = DeviceAnalysis.json(chords, b?.bpm, b?.grid, b?.meter)
        writeAtomic(File(File(root, id), DeviceAnalysis.FILE_NAME), text) { back -> back == text }
    }

    /** Removes the chords (the song shows its chart, or none). */
    @Synchronized
    fun removeChords(id: String) {
        if (entry(id) == null) return
        File(File(root, id), DeviceAnalysis.FILE_NAME).delete()
    }

    /** Removes the beats (the click goes quiet for this song). */
    @Synchronized
    fun clearBeats(id: String) {
        val entry = entry(id) ?: return
        write(entry.copy(bpm = null, meter = null, beats = null, downbeats = null))
    }
    // Size and removal

    /** Bytes the song takes on the device. */
    fun size(id: String): Long = folderSize(folder(id))

    private fun folderSize(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /**
     * Step one of a delete: the song's folder is renamed into `.trash` (one rename, so the song is whole or gone). True when
     * it is gone from the library. A failed rename leaves the song as it was (false). An id that is not a device song's does nothing.
     */
    @Synchronized
    fun trashSong(id: String): Boolean {
        if (!DeviceId.isValid(id)) return false
        val dir = runCatching { folder(id) }.getOrNull()?.takeIf { it.exists() } ?: return true
        trash.mkdirs()
        val aside = File(trash, UUID.randomUUID().toString())
        // no fallback to deleting in place: a failed rename leaves the song as it was
        return dir.renameTo(aside)
    }
    /** Step two: empties `.trash`. */
    @Synchronized
    fun emptyTrash() {
        trash.deleteRecursively()
    }
    /** Deletes the song: [trashSong], then [emptyTrash]. */
    @Synchronized
    fun remove(id: String) {
        trashSong(id)
        emptyTrash()
    }
    companion object {
        /** the largest `analysis.json` of a device song that is read (20,000 chords and beats are about 1 MB) */
        const val MAX_ANALYSIS_BYTES = 8_000_000L
        const val ID_PREFIX = DeviceId.PREFIX
        const val SCHEMA = 2
        const val STAGING = ".staging"
        const val TRASH = ".trash"

        /** The audio Android decodes (AIFF and CAF, which iOS takes too, have no Android decoder). */
        val AUDIO_EXTENSIONS = setOf("wav", "mp3", "m4a", "aac", "flac")
        const val CHART = "chart.pro"
        const val CHART_TEMP = "chart.pro.tmp"
        const val CHART_TRASH = "chart.pro.trash"
        const val CHART_MARKER = "chart.op"
        private const val MAX_BEATS_BYTES = 1024 * 1024
        private const val STALE_MS = 60L * 60 * 1000
        private const val MAX_JSON_BYTES = 1024 * 1024
        private const val GONE = "This song is no longer on this device."
        const val NO_AUDIO = "No audio files there (WAV, MP3, M4A, FLAC)."

        fun isAudio(name: String) = name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS

        /** One stem as `song.json` keeps it: the generated file, the shown name, the group and whether it is the group's combined stem. */
        internal fun stem(file: String, originalName: String, group: String): Entry.Stem {
            val base = originalName.substringBeforeLast('.')
            val shown = DisplayName.clean(SongAudio.prettyName(originalName), "Stem ${file.substringBefore('.').toIntOrNull() ?: 1}")
            return Entry.Stem(file, shown, group, group.isNotEmpty() && base.equals(group, ignoreCase = true))
        }

        /** What a scan of a folder found, and how many entries were left out (links, hidden, not audio). */
        class Scan(val found: List<Found>, val skipped: Int, val beat: BeatChoice = BeatChoice(null, null, emptyList()), val chords: ChordsChoice = ChordsChoice.NONE) {
            val summary get() = ImportSummary(found.size, found.map { it.group }.filter { it.isNotEmpty() }.toSet().size, found.sumOf { maxOf(it.size, 0L) }, skipped, beat = beat.result, chords = chords.result, warnings = beat.warnings + chords.warnings)
        }
        fun foundIn(source: File): List<Found> = scanFolder(source).found
        /**
         * What a plain folder holds, as the importer reads it: top-level audio, and one level of groups. Symbolic links and
         * hidden files are never followed or read; at most [ImportRules.MAX_ZIP_ENTRIES] entries are looked at.
         */
        fun scanFolder(source: File): Scan {
            val out = mutableListOf<Found>()
            val candidates = mutableListOf<BeatCandidate>()
            var skipped = 0
            var seen = 0
            fun plain(f: File) = Files.isRegularFile(f.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
            fun folder(f: File) = Files.isDirectory(f.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
            fun openNoFollow(f: File): InputStream = Files.newInputStream(f.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
            for (item in source.listFiles().orEmpty().sortedBy { it.name }) {
                if (++seen > ImportRules.MAX_ZIP_ENTRIES) throw ApiError.Refused("This folder has too many files.")
                if (item.name.startsWith(".")) { skipped++; continue }
                if (folder(item)) {
                    for (f in item.listFiles().orEmpty().sortedBy { it.name }) {
                        if (++seen > ImportRules.MAX_ZIP_ENTRIES) throw ApiError.Refused("This folder has too many files.")
                        if (!f.name.startsWith(".") && plain(f) && BeatFile.isCandidate(f.name) && BeatFileChoice.isPlace(listOf(item.name))) {
                            candidates.add(BeatCandidate(listOf(item.name, f.name), f.length()) { readSmall(f) })
                            continue
                        }
                        if (f.name.startsWith(".") || !plain(f) || !isAudio(f.name)) { skipped++; continue }
                        out.add(Found("${item.name}/${f.name}", item.name, f.length()) { openNoFollow(f) })
                    }
                } else if (plain(item) && isAudio(item.name)) {
                    out.add(Found(item.name, "", item.length()) { openNoFollow(item) })
                } else if (plain(item) && BeatFile.isCandidate(item.name)) {
                    candidates.add(BeatCandidate(listOf(item.name), item.length()) { readSmall(item) })
                } else {
                    skipped++
                }
            }
            // a scan never trims by the file's own duration: the measured length of the copied stems does
            return Scan(out, skipped, BeatFileChoice.choose(candidates, useFileDuration = false), ChordsFileChoice.choose(candidates))
        }
        /** A small plain file read into memory (never a link), or null when it is not there or over the beat-file cap. */
        private fun readSmall(f: File): ByteArray? = runCatching {
            Files.newInputStream(f.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(BeatFile.MAX_BYTES + 1) }.takeIf { it.size <= BeatFile.MAX_BYTES }
        }.getOrNull()
        private val random = SecureRandom()
        internal fun randomId(): String {
            val alphabet = "0123456789abcdefghijklmnopqrstuvwxyz"
            return (1..24).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        }
    }
}

/** A song of this device's library (not of a church). */
val Song.isOnDevice: Boolean get() = DeviceId.looksLikeDevice(id)
