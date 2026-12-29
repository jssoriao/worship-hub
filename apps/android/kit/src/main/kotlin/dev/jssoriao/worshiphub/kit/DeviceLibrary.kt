package dev.jssoriao.worshiphub.kit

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

    /** One audio file to import: where it goes in the song (`bass.mp3`, `guitar/guitar.mp3`), its group, and its bytes. */
    class Found(val file: String, val group: String, val open: () -> InputStream)

    private val json = Json { ignoreUnknownKeys = true }

    private fun folder(id: String) = File(root, id)

    /** Every device song, newest first. */
    @Synchronized
    fun list(): List<Entry> = root.listFiles().orEmpty().mapNotNull { entry(it.name) }.sortedByDescending { it.addedAt }

    @Synchronized
    fun entry(id: String): Entry? =
        runCatching { json.decodeFromString(Entry.serializer(), File(folder(id), "song.json").readText()) }.getOrNull()

    private fun write(entry: Entry) {
        folder(entry.id).mkdirs()
        val file = File(folder(entry.id), "song.json")
        val temp = File(folder(entry.id), "song.json.tmp")
        temp.writeText(json.encodeToString(Entry.serializer(), entry))
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }

    /**
     * Imports a folder of stems (a plain folder, for tests and debug launches) as one song: audio at the top are single
     * stems; a subfolder is a group (its combined stem is the file named like the folder, `guitar/guitar.mp3`, the rest
     * its parts), as in a published song's folder.
     */
    fun importFolder(source: File, title: String): Entry = import(foundIn(source), title)

    /** Imports audio files picked one by one as one song (single stems, no groups). */
    fun importFiles(files: List<File>, title: String): Entry =
        import(files.filter { isAudio(it.name) }.map { f -> Found(f.name, "") { f.inputStream() } }, title)

    /** Imports what was found (from a folder or picked files, wherever they come from) as one song. */
    @Synchronized
    fun import(found: List<Found>, title: String): Entry {
        val audio = found.filter { isAudio(it.file) }
        if (audio.isEmpty()) throw ApiError.Refused(NO_AUDIO)
        val id = ID_PREFIX + randomId()
        val stemsFolder = File(folder(id), "stems")
        try {
            val stems = audio.map { item ->
                val target = File(stemsFolder, item.file)
                // a name with folders in it never leaves the song's folder
                require(target.canonicalPath.startsWith(stemsFolder.canonicalPath + File.separator)) { "bad file name" }
                target.parentFile.mkdirs()
                item.open().use { input -> target.outputStream().use { input.copyTo(it) } }
                val base = item.file.substringAfterLast('/')
                val stem = base.substringBeforeLast('.')
                Entry.Stem(item.file, SongAudio.prettyName(base), item.group, item.group.isNotEmpty() && stem.equals(item.group, ignoreCase = true))
            }
            val clean = title.trim()
            val entry = Entry(id, clean.ifEmpty { "New Song" }, addedAt = System.currentTimeMillis(), stems = stems)
            write(entry)
            return entry
        } catch (e: Exception) {
            folder(id).deleteRecursively()
            throw e
        }
    }

    /** The song's audio as the player reads it: its stems as files on this device, in band order. */
    @Synchronized
    fun audio(id: String): SongAudio? {
        val entry = entry(id) ?: return null
        val stemsFolder = File(folder(id), "stems")
        val stems = entry.stems.map { s -> SongStem(s.file, s.name, s.group, s.mix, File(stemsFolder, s.file).toURI().toString(), version = null) }
        return SongAudio(id, tier = null, tiers = emptyList(), stems = stems.sortedWith(SongAudio.BAND_ORDER), key = entry.key, bpm = entry.bpm, meter = entry.meter, beats = emptyList())
    }

    /** Where a stem of a device song is (the player reads it from there). */
    fun fileOf(id: String, stem: SongStem): File = File(File(folder(id), "stems"), stem.id)

    @Synchronized
    fun rename(id: String, title: String) {
        val entry = entry(id) ?: return
        val clean = title.trim()
        if (clean.isNotEmpty()) write(entry.copy(title = clean))
    }

    /** The song's chart (ChordPro), if it has one. */
    fun chart(id: String): String? = File(folder(id), "chart.pro").takeIf { it.exists() }?.readText()

    @Synchronized
    fun saveChart(id: String, text: String?) {
        val file = File(folder(id), "chart.pro")
        if (text.isNullOrBlank()) file.delete() else file.writeText(text)
    }

    /** Bytes the song takes on the device. */
    fun size(id: String): Long = folder(id).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    @Synchronized
    fun remove(id: String) {
        if (!id.startsWith(ID_PREFIX)) return
        folder(id).deleteRecursively()
    }

    companion object {
        const val ID_PREFIX = "dev_"

        /** The audio Android decodes (AIFF and CAF, which iOS takes too, have no Android decoder). */
        val AUDIO_EXTENSIONS = setOf("wav", "mp3", "m4a", "aac", "flac")
        const val NO_AUDIO = "No audio files there (WAV, MP3, M4A, FLAC)."

        fun isAudio(name: String) = name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS

        /** What a plain folder holds, as the importer reads it: top-level audio, and one level of groups. */
        fun foundIn(source: File): List<Found> {
            val out = mutableListOf<Found>()
            for (item in source.listFiles().orEmpty().filter { !it.name.startsWith(".") }.sortedBy { it.name }) {
                if (item.isDirectory) {
                    for (f in item.listFiles().orEmpty().filter { !it.name.startsWith(".") && it.isFile && isAudio(it.name) }.sortedBy { it.name }) {
                        out.add(Found("${item.name}/${f.name}", item.name) { f.inputStream() })
                    }
                } else if (isAudio(item.name)) {
                    out.add(Found(item.name, "") { item.inputStream() })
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
