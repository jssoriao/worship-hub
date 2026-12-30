package dev.jssoriao.worshiphub.kit

import dev.jssoriao.worshiphub.music.BeatGrid
import dev.jssoriao.worshiphub.music.ChartFile
import dev.jssoriao.worshiphub.music.Key
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.security.SecureRandom

/**
 * Songs that live on this device only (no account, outside every church; see docs/native-apps.md, "Where songs come
 * from"): stems the person imported, and later their chart and beats. Kept in the app's own files folder, which the
 * system does not clear and tidying never touches, one folder per song (`<id>/song.json`, `<id>/stems/...`,
 * `<id>/chart.pro`). Never uploaded.
 */
class DeviceLibrary(private val root: File) {
    /** What is kept about a device song besides its files. */
    @Serializable
    data class Entry(
        val id: String,
        val title: String,
        val artist: String? = null,
        val key: String? = null,
        val bpm: Double? = null,
        val meter: Int? = null,
        /** milliseconds since 1970 */
        val addedAt: Long,
        /** the stems, in the order they were found (shown in band order) */
        val stems: List<Stem>,
    ) {
        /** `file`: path inside the song's `stems/` folder */
        @Serializable
        data class Stem(val file: String, val name: String, val group: String, val mix: Boolean)

        val song: Song get() = Song(id, title, artist, key, bpm, meter, hasStems = stems.isNotEmpty())
    }

    /**
     * One audio file to import: where it goes in the song (`bass.mp3`, `guitar/guitar.mp3`), its group, its bytes, and its
     * size when known (-1 when not), to check the free space before copying.
     */
    class Found(val file: String, val group: String, val size: Long = -1, val open: () -> InputStream)

    /** What `beats.json` holds: the click's grid and the tempo and meter it was made from. */
    data class Beats(val bpm: Double, val meter: Int, val grid: BeatGrid.Grid)

    @Serializable
    private class BeatsFile(val bpm: Double, val meter: Int, val beats: List<Long>, val downbeats: List<Int>)

    private val json = Json { ignoreUnknownKeys = true }

    private fun folder(id: String): File {
        val dir = File(root, id)
        require(dir.canonicalPath.startsWith(root.canonicalPath + File.separator)) { "bad song id" }
        return dir
    }

    /** Every device song, newest first. */
    @Synchronized
    fun list(): List<Entry> = root.listFiles().orEmpty().mapNotNull { entry(it.name) }.sortedByDescending { it.addedAt }

    @Synchronized
    fun entry(id: String): Entry? =
        runCatching { json.decodeFromString(Entry.serializer(), File(folder(id), "song.json").readText()) }.getOrNull()

    /** Writes through a temporary file, so a crash leaves the old file or the new one, never half of it. */
    private fun writeAtomic(file: File, text: String) {
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(text)
        if (!temp.renameTo(file)) {
            file.delete()
            if (!temp.renameTo(file)) throw java.io.IOException("could not write ${file.name}")
        }
    }

    private fun write(entry: Entry) {
        folder(entry.id).mkdirs()
        writeAtomic(File(folder(entry.id), "song.json"), json.encodeToString(Entry.serializer(), entry))
    }

    /**
     * Imports a folder of stems (a plain folder, for tests and debug launches) as one song: audio at the top are single
     * stems; a subfolder is a group (its combined stem is the file named like the folder, `guitar/guitar.mp3`, the rest
     * its parts), as in a published song's folder.
     */
    fun importFolder(source: File, title: String): Entry = import(foundIn(source), title)

    /** Imports audio files picked one by one as one song (single stems, no groups). */
    fun importFiles(files: List<File>, title: String): Entry =
        import(files.filter { isAudio(it.name) }.map { f -> Found(f.name, "", f.length()) { f.inputStream() } }, title)

    /** Imports what was found (from a folder or picked files, wherever they come from) as one song. */
    fun import(found: List<Found>, title: String, limits: ImportRules.Limits = ImportRules.Limits()): Entry {
        val audio = found.filter { isAudio(it.file) }
        if (audio.isEmpty()) throw ApiError.Refused(NO_AUDIO)
        if (audio.size > limits.maxStems) throw ApiError.Refused("Too many files (${limits.maxStems} at most).")
        val known = audio.sumOf { maxOf(it.size, 0L) }
        if (known > limits.maxTotalBytes) throw ApiError.Refused("This song is too big (${limits.maxTotalBytes / MIB} MB at most).")
        return build(title, known) { stems ->
            val writer = StemWriter(stems, limits)
            audio.map { item ->
                val parts = item.file.split('/', '\\').filter { it.isNotEmpty() }
                val cleaned = parts.map { ImportRules.cleanName(it) ?: throw ApiError.Refused("That file name can't be used.") }
                val w = item.open().use { writer.write(cleaned.dropLast(1), cleaned.last(), it) }
                stemOf(w)
            }
        }
    }

    /** Imports the audio of a zip as one song (see [ZipImport]); folders in it become groups. */
    fun importZip(open: () -> InputStream, title: String, limits: ImportRules.Limits = ImportRules.Limits()): Entry =
        build(title, 0) { stems ->
            val written = open().use { ZipImport.extract(it, stems, limits) }
            if (written.isEmpty()) throw ApiError.Refused(NO_AUDIO)
            written.map(::stemOf)
        }

    private fun stemOf(w: StemWriter.Written): Entry.Stem {
        val group = w.dirs.joinToString(" / ")
        val stem = w.name.substringBeforeLast('.')
        // a group's combined stem is the file named like its (last) folder
        return Entry.Stem(w.path, SongAudio.prettyName(w.name), group, w.dirs.isNotEmpty() && stem.equals(w.dirs.last(), ignoreCase = true))
    }

    /** Makes the song's folder, lets `fill` write the stems, and writes `song.json` last; any failure removes the folder. */
    @Synchronized
    private fun build(title: String, needed: Long, fill: (File) -> List<Entry.Stem>): Entry {
        root.mkdirs()
        if (needed > 0 && root.usableSpace < needed + ImportRules.MIN_FREE_MARGIN) throw ApiError.Refused("There isn't enough space on this device.")
        val id = ID_PREFIX + randomId()
        val stems = File(folder(id), "stems")
        try {
            stems.mkdirs()
            val list = fill(stems)
            val clean = title.trim().take(MAX_TEXT)
            val entry = Entry(id, clean.ifEmpty { "New Song" }, addedAt = System.currentTimeMillis(), stems = list)
            write(entry)
            return entry
        } catch (e: Throwable) {
            folder(id).deleteRecursively()
            throw e
        }
    }

    /** Removes what a crash left: folders without a `song.json` (an import is written last). Run at app start. */
    @Synchronized
    fun cleanup() {
        for (f in root.listFiles().orEmpty()) if (f.isDirectory && !File(f, "song.json").isFile) f.deleteRecursively()
    }

    /** The song's audio as the player reads it: its stems as files on this device, in band order, and its beats. */
    @Synchronized
    fun audio(id: String): SongAudio? {
        val entry = entry(id) ?: return null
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

    @Synchronized
    fun rename(id: String, title: String) {
        val entry = entry(id) ?: return
        val clean = title.trim().take(MAX_TEXT)
        if (clean.isNotEmpty()) write(entry.copy(title = clean))
    }

    /**
     * Changes what the person typed about the song: title (required), artist (optional), key (a key name, else none). Text is
     * trimmed and cut at 200 characters. Gives the song as it is now.
     */
    @Synchronized
    fun updateFacts(id: String, title: String, artist: String?, key: String?): Entry {
        val entry = entry(id) ?: throw ApiError.Refused(GONE)
        val clean = title.trim().take(MAX_TEXT)
        if (clean.isEmpty()) throw ApiError.Refused("Give the song a name.")
        val updated = entry.copy(title = clean, artist = artist?.trim()?.take(MAX_TEXT)?.ifEmpty { null }, key = key?.let { Key.of(it) }?.name)
        write(updated)
        return updated
    }

    /** The song's chart (ChordPro), if it has one. */
    fun chart(id: String): String? = File(folder(id), "chart.pro").takeIf { it.exists() }?.readText()

    /** Saves the chart (blank removes it). Over the server's size limit is refused, so it can be uploaded unchanged later. */
    @Synchronized
    fun saveChart(id: String, text: String?) {
        val file = File(folder(id), "chart.pro")
        if (text.isNullOrBlank()) {
            file.delete()
            return
        }
        if (text.toByteArray().size > ChartFile.MAX_BYTES) throw ApiError.Refused("This chart is too long.")
        if (!File(folder(id), "song.json").isFile) throw ApiError.Refused(GONE)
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
        require(f.beats.zipWithNext().all { (a, b) -> a <= b } && f.downbeats.all { it in f.beats.indices })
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

    /** Bytes the song takes on the device. */
    fun size(id: String): Long = folder(id).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    @Synchronized
    fun remove(id: String) {
        if (!id.startsWith(ID_PREFIX)) return
        // an id that points outside the library is not a song: nothing to remove
        runCatching { folder(id) }.getOrNull()?.deleteRecursively()
    }

    companion object {
        const val ID_PREFIX = "dev_"

        /** The audio Android decodes (AIFF and CAF, which iOS takes too, have no Android decoder). */
        val AUDIO_EXTENSIONS = setOf("wav", "mp3", "m4a", "aac", "flac")
        private const val MAX_TEXT = 200
        private const val MAX_BEATS_BYTES = 1024 * 1024
        private const val MIB = 1024L * 1024
        private const val GONE = "This song is no longer on this device."
        const val NO_AUDIO = "No audio files there (WAV, MP3, M4A, FLAC)."

        fun isAudio(name: String) = name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS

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
val Song.isOnDevice: Boolean get() = id.startsWith(DeviceLibrary.ID_PREFIX)
