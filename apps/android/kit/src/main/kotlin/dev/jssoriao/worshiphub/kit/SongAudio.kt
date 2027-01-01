package dev.jssoriao.worshiphub.kit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.net.URLDecoder

/** One stem of a song, as its manifest lists it. `id` is the manifest's `file` (unique within the song). */
data class SongStem(
    val id: String,
    val name: String,
    val group: String,
    /** the combined stem of its group */
    val mix: Boolean,
    /** where to download it, with its fingerprint when the manifest has one */
    val url: String,
    /** the fingerprint of the file's content (`?v=`): with it a saved copy can never be out of date */
    val version: String?,
)

/** A download quality of a song: standard, saver, original. `bytes`: all its stems together, when known. */
data class StemTier(val id: String, val bytes: Long?)

/** A beat of the click: its time in the song (seconds) and whether it starts a bar. */
data class ClickBeat(val time: Double, val downbeat: Boolean)

/** What the player needs of a song's audio: its stems, the quality they come in, and the beats for the click. */
data class SongAudio(
    val songId: String,
    /** the download quality (standard, saver, original), null for a song published with one quality only */
    val tier: String?,
    val tiers: List<StemTier>,
    val stems: List<SongStem>,
    val key: String?,
    val bpm: Double?,
    val meter: Int?,
    val beats: List<ClickBeat>,
) {
    /** About how many bytes this quality's stems are (all of them), when the manifest says. */
    val bytes: Long? get() = tiers.firstOrNull { it.id == tier }?.bytes

    companion object {
        private val VERSION = Regex("^[0-9a-f]{8,64}$")
        private val EXTENSION = Regex("""\.(mp3|wav|m4a|aac|ogg|flac)$""", RegexOption.IGNORE_CASE)

        /** The quality to use: `wanted`, else "standard", else the first the song has. */
        fun pick(wanted: String, tiers: List<String>): String? =
            if (tiers.isEmpty()) null else tiers.firstOrNull { it == wanted } ?: tiers.firstOrNull { it == "standard" } ?: tiers[0]

        /** Reads a stems manifest (the file's bytes) into what the player needs, in quality `quality`. */
        fun read(manifest: ByteArray, songId: String, baseUrl: String, quality: String): SongAudio {
            val m = Json.parseToJsonElement(manifest.decodeToString()) as? JsonObject ?: throw ApiError.Refused("This song's stems can't be read.")
            fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
            val tiers = (m["tiers"] as? JsonArray).orEmpty().mapNotNull { t ->
                val o = t as? JsonObject ?: return@mapNotNull null
                val id = o.str("id")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                StemTier(id, o.num("bytes")?.toLong())
            }
            val tier = pick(quality, tiers.map { it.id })
            val folder = "${baseUrl.trimEnd('/')}/api/songs/$songId/stems/"
            val stems = (m["stems"] as? JsonArray).orEmpty().mapNotNull { s ->
                val o = s as? JsonObject ?: return@mapNotNull null
                val file = o.str("file")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                // a tier's files are at <tier>/<file> next to the manifest; "original" sits beside it. `file` may be URL-encoded
                val relative = tier?.let { if (it == "original") file else "$it/$file" } ?: file
                val version = tier?.let { (o["v"] as? JsonObject)?.str(it) }?.takeIf { VERSION.matches(it) }
                val url = runCatching {
                    folder.toHttpUrl().resolve(relative)!!.newBuilder().apply { version?.let { setQueryParameter("v", it) } }.build().toString()
                }.getOrNull() ?: return@mapNotNull null
                val fileName = runCatching { URLDecoder.decode(file, "UTF-8") }.getOrDefault(file).substringAfterLast('/')
                SongStem(file, o.str("name") ?: prettyName(fileName), o.str("group") ?: "", (o["mix"] as? JsonPrimitive)?.content == "true", url, version)
            }
            val music = m["music"] as? JsonObject
            val beatTimes = (music?.get("beats") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.div(1000) }
            val downbeats = (music?.get("downbeats") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.takeIf { d -> d == Math.floor(d) }?.toInt() }.toSet()
            return SongAudio(
                songId, tier, tiers, stems.sortedWith(BAND_ORDER), music?.str("key"), music?.num("bpm"), music?.num("meter")?.toInt(),
                beatTimes.mapIndexed { i, t -> ClickBeat(t, i in downbeats) },
            )
        }

        /** "lead_vocals.mp3" -> "lead vocals" */
        fun prettyName(file: String) = file.replace(EXTENSION, "").replace(Regex("_+"), " ").trim()

        private val RANKS = listOf(
            Regex("^(metronome|click)") to 0, Regex("vocal|vox") to 1, Regex("drum|perc|kick|snare|tom|cymbal|hat") to 2,
            Regex("bass") to 3, Regex("guitar|gtr") to 4, Regex("piano|keys|keyboard") to 5, Regex("^other") to 9,
        )

        private fun rank(unit: String) = RANKS.firstOrNull { it.first.containsMatchIn(unit.lowercase()) }?.second ?: 6

        /** Compares like Finder: "Part 2" before "Part 10". */
        internal fun numeric(a: String, b: String): Int {
            val re = Regex("""\d+|\D+""")
            val x = re.findAll(a).map { it.value }.toList()
            val y = re.findAll(b).map { it.value }.toList()
            for (i in 0 until minOf(x.size, y.size)) {
                val p = x[i]
                val q = y[i]
                val c = if (p[0].isDigit() && q[0].isDigit()) p.toBigInteger().compareTo(q.toBigInteger()) else p.compareTo(q)
                if (c != 0) return c
            }
            return x.size - y.size
        }

        /**
         * The order a band reads a mix in (as on the web): click, vocals, drums, bass, guitars, keys, anything else, "other"
         * last. By the top-level folder when there is one, else the stem's name; a group's combined stem comes before its parts.
         */
        val BAND_ORDER = Comparator<SongStem> { a, b ->
            fun unit(s: SongStem) = if (s.group.isEmpty()) s.name else s.group.split(" / ")[0]
            val ua = unit(a)
            val ub = unit(b)
            when {
                rank(ua) != rank(ub) -> rank(ua) - rank(ub)
                numeric(ua, ub) != 0 -> numeric(ua, ub)
                a.group != b.group -> a.group.compareTo(b.group)
                a.mix != b.mix -> if (a.mix) -1 else 1
                else -> numeric(a.name, b.name)
            }
        }
    }
}

/** A song's stems on the device, for the storage screen. Dates are milliseconds since 1970. */
data class SongStorage(val songId: String, val bytes: Long, val files: Int, val tiers: List<String>, val lastUsed: Long?, val downloaded: Long?)

/**
 * Song stems on the device, in the app's cache folder (the system may clear it when the phone runs out of space): one folder
 * per song and quality, a file per stem and fingerprint, so a changed stem is downloaded again. It remembers when each song
 * was last played, and tidies up: songs not played for [IDLE_DAYS] go, then the least played while over [LIMIT] bytes. Songs
 * in `keep` (the next service's, the open one) stay.
 */
class StemFiles(private val api: WorshipHub, private val root: File) {
    private val usedFile = File(root, "used.json")
    private val usedSerializer = MapSerializer(String.serializer(), Long.serializer())
    private var used: MutableMap<String, Long> =
        runCatching { Json.decodeFromString(usedSerializer, usedFile.readText()).toMutableMap() }.getOrDefault(mutableMapOf())

    /** Where a stem is kept on the device (whether or not it is there yet). */
    fun place(stem: SongStem, audio: SongAudio): File {
        val safe = stem.id.replace("/", "__")
        return File(File(File(root, audio.songId), audio.tier ?: "single"), stem.version?.let { "$it-$safe" } ?: safe)
    }

    fun saved(stem: SongStem, audio: SongAudio): File? = place(stem, audio).takeIf { it.exists() }

    /** Whether every one of `stems` is on the device in this quality. */
    fun has(stems: List<SongStem>, audio: SongAudio) = stems.all { saved(it, audio) != null }

    /** The same stem (its name starts with the content's fingerprint) under another song, if one is on the device. */
    private fun twin(target: File): File? {
        val tier = target.parentFile.name
        val own = target.parentFile.parentFile
        return root.listFiles().orEmpty().filter { it.isDirectory && it != own }.map { File(File(it, tier), target.name) }.firstOrNull { it.isFile }
    }
    /**
     * Makes [target] a hard link to the same stem under another song, when there is one: both songs keep their own folder, the bytes
     * are on the phone once, and removing one song never takes the file from the other. False: nothing to link (or no link possible).
     */
    internal fun linkTwin(target: File): Boolean {
        val other = twin(target) ?: return false
        target.parentFile.mkdirs()
        return runCatching { Files.createLink(target.toPath(), other.toPath()) }.isSuccess
    }
    /** Which file on the disk this is (two hard links of one file have the same identity). */
    private fun identity(f: File): String =
        runCatching { Files.readAttributes(f.toPath(), BasicFileAttributes::class.java).fileKey()?.toString() }.getOrNull() ?: f.path
    private fun sameBytes(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        a.inputStream().buffered().use { x ->
            b.inputStream().buffered().use { y ->
                val bx = ByteArray(65536)
                val by = ByteArray(65536)
                while (true) {
                    val n = x.read(bx)
                    if (n < 0) return true
                    var got = 0
                    while (got < n) {
                        val m = y.read(by, got, n - got)
                        if (m < 0) return false
                        got += m
                    }
                    if (!bx.copyOf(n).contentEquals(by.copyOf(n))) return false
                }
            }
        }
    }
    /** Every stem file under the root: quality folder and file (the song is its parent's parent). */
    private fun allFiles(): List<File> = root.listFiles().orEmpty().filter { it.isDirectory }.flatMap { song ->
        song.listFiles().orEmpty().filter { it.isDirectory }.flatMap { tier -> tier.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".part") } }
    }
    /**
     * Stems that are on the phone twice (the same song in two churches, saved before they were linked) become one file again. Only
     * files of the same quality and name, the same size and the same bytes are joined. Returns the bytes given back.
     */
    @Synchronized
    fun dedupe(): Long {
        val first = mutableMapOf<String, File>()
        var freed = 0L
        for (f in allFiles().sortedBy { it.path }) {
            val key = "${f.parentFile.name}/${f.name}"
            val kept = first[key]
            if (kept == null) {
                first[key] = f
                continue
            }
            if (identity(kept) == identity(f) || !sameBytes(kept, f)) continue
            // link beside it first, then swap, so a failure never leaves the song without its file
            val swap = File(f.parentFile, f.name + ".link")
            swap.delete()
            if (runCatching { Files.createLink(swap.toPath(), kept.toPath()) }.isFailure) continue
            val size = f.length()
            if (f.delete() && swap.renameTo(f)) freed += size else swap.delete()
        }
        return freed
    }
    /** Goes up when a song's stems (or all of them) are removed: a download that began before never lands its file afterwards. */
    private var allGeneration = 0L
    private val songGeneration = mutableMapOf<String, Long>()
    private val running = mutableMapOf<Call, String>()
    @Synchronized
    private fun generationOf(songId: String): Pair<Long, Long> = allGeneration to (songGeneration[songId] ?: 0L)
    @Synchronized
    private fun begin(call: Call, songId: String) { running[call] = songId }
    @Synchronized
    private fun end(call: Call) { running.remove(call) }
    /** Runs `write` only if the song's stems were not removed since `generation`, with removal held off meanwhile. */
    @Synchronized
    private fun <T> ifStill(songId: String, generation: Pair<Long, Long>, write: () -> T): T {
        if (generationOf(songId) != generation) throw CancellationException("The song's downloads were removed")
        return write()
    }
    @Synchronized
    private fun invalidate(songId: String?) {
        if (songId == null) allGeneration++ else songGeneration[songId] = (songGeneration[songId] ?: 0L) + 1
        running.filter { songId == null || it.value == songId }.keys.forEach { it.cancel() }
    }
    /** The stem on the device, downloaded first when it is not there. */
    suspend fun file(stem: SongStem, audio: SongAudio): File = withContext(Dispatchers.IO) {
        DeviceId.refuseNetwork(audio.songId)
        saved(stem, audio)?.let { return@withContext it }
        val target = place(stem, audio)
        val generation = generationOf(audio.songId)
        // the same stem is here already under another song (a song two churches share): one file on the phone, linked, nothing downloaded
        ensureActive()
        if (stem.version != null && ifStill(audio.songId, generation) { linkTwin(target) }) return@withContext target
        target.parentFile.mkdirs()
        val temp = File(target.parentFile, target.name + ".part")
        val asked = Request.Builder().url(stem.url).build()
        val call = api.http.newCall(asked)
        val seen = api.sessionEpoch()
        begin(call, audio.songId)
        try {
            val response = try {
                call.execute()
            } catch (e: IOException) {
                if (generationOf(audio.songId) != generation) throw CancellationException("The song's downloads were removed")
                throw e.asApiError()
            }
            response.use {
                if (it.code != 200) throw api.fileFailure(it.code, it.header("Content-Type"), it.peekBody(4096).string(), seen)
                // a portal's page or a redirect is not the stem
                if (!FileAnswer.audioKeepable(it.header("Content-Type"), it.request.url == asked.url)) throw ApiError.Unreachable
                try {
                    val copied = temp.outputStream().use { out -> it.body.byteStream().copyTo(out) }
                    val promised = it.body.contentLength()
                    if (promised >= 0 && copied != promised) throw IOException("short body")
                } catch (_: IOException) {
                    temp.delete()
                    if (generationOf(audio.songId) != generation) throw CancellationException("The song's downloads were removed")
                    throw ApiError.Offline
                }
            }
            // a download its caller gave up on (a library switch cancelled the job while the blocking read went on) never lands
            if (!isActive) {
                temp.delete()
                throw CancellationException("The download was cancelled")
            }
            // the last step is atomic with removal: a removal before it deletes the part file, after it deletes the finished file
            try {
                ifStill(audio.songId, generation) {
                    target.delete()
                    if (!temp.renameTo(target)) throw ApiError.Refused("Can't save the stems on this phone.")
                }
            } catch (e: CancellationException) {
                temp.delete()
                throw e
            }
        } finally {
            end(call)
        }
        target
    }
    /** The song was played (or opened) now: it is the last to go. */
    @Synchronized
    fun touch(songId: String, at: Long = System.currentTimeMillis()) {
        // a device song is not a download: it is never recorded here
        if (DeviceId.looksLikeDevice(songId)) return
        used[songId] = at
        writeIndex()
    }

    private fun writeIndex() {
        root.mkdirs()
        usedFile.writeText(Json.encodeToString(usedSerializer, used))
    }

    /** What each song has on the device, most recently played first. */
    @Synchronized
    fun report(): List<SongStorage> = root.listFiles().orEmpty().filter { it.isDirectory }.map { folder ->
        var bytes = 0L
        var files = 0
        var newest: Long? = null
        val tiers = mutableListOf<String>()
        for (tier in folder.listFiles().orEmpty().filter { it.isDirectory }) {
            tiers.add(tier.name)
            for (f in tier.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".part") }) {
                bytes += f.length()
                files += 1
                if (f.lastModified() > (newest ?: 0)) newest = f.lastModified()
            }
        }
        SongStorage(folder.name, bytes, files, tiers.sorted(), used[folder.name], newest)
    }.sortedByDescending { it.lastUsed ?: 0 }

    /** All songs' stems together, in bytes: a stem two songs share counts once. */
    @Synchronized
    fun total(): Long = allFiles().distinctBy { identity(it) }.sumOf { it.length() }

    /**
     * Removes songs not played for `idleDays`, then the least recently played while the total is over `limit`. Never one in
     * `keep`. Returns the songs removed.
     */
    @Synchronized
    fun tidy(keep: Set<String>, now: Long = System.currentTimeMillis(), limit: Long = LIMIT, idleDays: Double = IDLE_DAYS): List<String> {
        val songs = report().toMutableList()
        val removed = mutableListOf<String>()
        for (song in songs) {
            if (song.songId in keep) continue
            // a song never played here (downloaded for a service, say) counts from when it arrived
            val last = song.lastUsed ?: song.downloaded ?: now
            if (now - last > idleDays * 86_400_000) {
                remove(song.songId)
                removed.add(song.songId)
            }
        }
        songs.removeAll { it.songId in removed }
        // a stem two songs share is on the phone once, so removing one of them may free nothing: look again after each
        for (song in songs.asReversed()) {
            if (total() <= limit) break
            if (song.songId in keep) continue
            remove(song.songId)
            removed.add(song.songId)
        }
        return removed
    }

    /** One song's stems, gone from the device. */
    @Synchronized
    fun remove(songId: String) {
        if (DeviceId.looksLikeDevice(songId)) return
        invalidate(songId)
        File(root, songId).deleteRecursively()
        used.remove(songId)
        writeIndex()
    }

    /** Everything of every song, gone (sign-out). */
    @Synchronized
    fun removeAll() {
        invalidate(null)
        root.deleteRecursively()
        used = mutableMapOf()
    }

    companion object {
        /** What church downloads may take on the phone (decimal bytes, the same 5 GB on iOS). Device songs never count. */
        const val LIMIT = 5_000_000_000L
        const val IDLE_DAYS = 5.0
    }
}
