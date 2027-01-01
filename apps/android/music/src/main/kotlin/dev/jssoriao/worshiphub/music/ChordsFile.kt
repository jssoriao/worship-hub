package dev.jssoriao.worshiphub.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToLong

/** What a chords file gave: chords on the timeline (whole milliseconds, spelled for the song's key), and how many were left out past the song's end. */
data class ChordsFileResult(val chords: List<Chord>, val key: String, val trimmed: Int = 0) {
    /** The chord at the three detail levels (root and quality); "N" at all three for no chord. */
    data class Chord(val start: Long, val end: Long, val basic: String, val simple: String, val complex: String)

    /** "42 chords · key G" */
    val summary: String
        get() {
            val count = chords.count { it.simple != "N" }
            return "$count chord${if (count == 1) "" else "s"}" + if (key.isEmpty()) "" else " · key $key"
        }

    /** The same chords with the ones that start after `seconds` (the song's measured length) left out; refused when no chord is left. */
    fun trimmedTo(seconds: Double): ChordsFileResult {
        if (!seconds.isFinite() || seconds <= 0) return this
        val keep = chords.takeWhile { it.start / 1000.0 <= seconds }
        if (keep.size == chords.size) return this
        if (keep.none { it.simple != "N" }) throw ChordsFileException(ChordsFileError.NoChords)
        return copy(chords = keep, trimmed = trimmed + (chords.size - keep.size))
    }
}

/** Why a chords file was refused, in words a person can be shown (the same words as on iOS). */
enum class ChordsFileError(val message: String) {
    TooBig("That file is too big to be a chords file. Try another file."),
    NotAChordsFile("That isn't a chords file this app can read. Try another file."),
    NoChords("That chords file has no usable chords. Try another file."),
    BadRow("That chords file has a mistake in it, so none of it was used. Try another file."),
    BadQualities("That chords file's list of chord types can't be read. Try another file."),
    TooMany("That chords file has too many chords. Try another file."),
}

class ChordsFileException(val error: ChordsFileError) : IllegalArgumentException(error.message)

/**
 * The chords JSON (the one format read so far): `qualities` (names) and `chords`, rows of
 * `[start seconds, end seconds, root 0-11 or -1 for no chord, quality index, confidence?]` in time order. Other keys are ignored.
 * Input is untrusted: size-capped, strict UTF-8 and JSON, and nothing but [ChordsFileException] comes out.
 *
 * Rules (the same on both apps, see docs/native-apps.md):
 * - A row with fewer than 4 values, a start or end that is not a finite non-negative number, a start that is not after the one
 *   before it or an end that is not after its own start (in whole milliseconds), a root outside -1..11, or (with a root) a quality
 *   index outside the list, refuses the whole file. Nothing is dropped silently.
 * - Chords that start after the song's length are trimmed, the one exception.
 * - Spelling: the key file's key (`summary.key.pitchClass`, `mode`) decides sharps or flats, else the song's own key, else sharps.
 *   Flats are used for F, Bb, Eb, Ab, Db and Gb major and their relative minors.
 * - Names: the root, then the quality's full name (simple and complex) or its triad (basic); an unknown quality name is the bare root.
 */
object ChordsFile {
    const val MAX_BYTES = BeatFile.MAX_BYTES
    const val MAX_CHORDS = 20_000
    const val MAX_QUALITIES = 64

    /** File names tried first in a folder or zip (lower case); any other .json there is told apart by its content. */
    val PREFERRED_NAMES = listOf("chords.json")
    val KEY_NAMES = listOf("key_analysis.json")

    /** full name, then the triad (basic) */
    private val QUALITY_NAMES: Map<String, Pair<String, String>> = mapOf(
        "maj" to ("" to ""), "min" to ("m" to "m"), "dim" to ("dim" to "dim"), "aug" to ("aug" to "aug"), "maj6" to ("6" to ""),
        "min6" to ("m6" to "m"), "7" to ("7" to ""), "maj7" to ("maj7" to ""), "min7" to ("m7" to "m"), "minmaj7" to ("m(maj7)" to "m"),
        "dim7" to ("dim7" to "dim"), "hdim7" to ("m7b5" to "dim"), "sus2" to ("sus2" to "sus2"), "sus4" to ("sus4" to "sus4"),
    )
    private val SHARPS = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val FLATS = listOf("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")

    /** Whether a key is written with flats: F major and the flat keys, and their relative minors. */
    private fun flatKey(pitchClass: Int, minor: Boolean) = (if (minor) (pitchClass + 3) % 12 else pitchClass) in setOf(5, 10, 3, 8, 1, 6)

    /** What a key file says: its name and where it sits. */
    data class KeyInfo(val name: String, val pitchClass: Int, val minor: Boolean)

    /** The key of a key file (`summary.key`), or null when the data is not a key file or its key can't be used. */
    fun keyInfo(bytes: ByteArray): KeyInfo? {
        if (bytes.size > MAX_BYTES) return null
        val key = ((BeatGridJson.parse(bytes) as? JsonObject)?.get("summary") as? JsonObject)?.get("key") as? JsonObject ?: return null
        val pitch = BeatGridJson.number(key["pitchClass"]) ?: return null
        if (pitch != Math.rint(pitch) || pitch < 0 || pitch > 11) return null
        val mode = (key["mode"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val name = (key["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.take(24).orEmpty()
        return KeyInfo(name, pitch.toInt(), mode == "minor")
    }

    private val KEY_TEXT = Regex("""\s*([A-Ga-g])([#b]?)\s*([mM](?:[iI][nN](?:[oO][rR])?)?|[mM][aA][jJ](?:[oO][rR])?)?\s*""")

    /** A key as the song has it typed ("G", "Ebm", "D minor"): its tonic and mode; null when it is not a key. */
    fun parseKey(raw: String): Pair<Int, Boolean>? {
        val m = KEY_TEXT.matchEntire(raw.replace('♯', '#').replace('♭', 'b')) ?: return null
        val base = mapOf('C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11)[m.groupValues[1].uppercase()[0]] ?: return null
        val shift = when (m.groupValues[2]) { "#" -> 1; "b" -> -1; else -> 0 }
        val mode = m.groupValues[3].lowercase()
        return ((base + shift + 12) % 12) to (mode.startsWith("m") && !mode.startsWith("maj"))
    }

    /** Whether `bytes` is a chords file by its content (an object with a `chords` list). */
    fun recognises(bytes: ByteArray): Boolean = bytes.size <= MAX_BYTES && (BeatGridJson.parse(bytes) as? JsonObject)?.get("chords") is JsonArray

    /**
     * `keyFile`: the bytes of a key file, when there is one. `songKey`: the song's own typed key. `durationSeconds`: the song's
     * length when known (chords after it are left out); `useFileDuration` false (a scan) ignores the file's own `audio.durationSeconds`.
     */
    fun read(
        bytes: ByteArray,
        keyFile: ByteArray? = null,
        songKey: String? = null,
        durationSeconds: Double? = null,
        useFileDuration: Boolean = true,
    ): ChordsFileResult {
        if (bytes.size > MAX_BYTES) throw ChordsFileException(ChordsFileError.TooBig)
        val root = BeatGridJson.parse(bytes) as? JsonObject ?: throw ChordsFileException(ChordsFileError.NotAChordsFile)
        val rows = root["chords"] as? JsonArray ?: throw ChordsFileException(ChordsFileError.NotAChordsFile)
        root["schemaVersion"]?.let { if (BeatGridJson.number(it) != 1.0) throw ChordsFileException(ChordsFileError.NotAChordsFile) }
        if (rows.size > MAX_CHORDS) throw ChordsFileException(ChordsFileError.TooMany)
        val qualities = ArrayList<String>()
        root["qualities"]?.let { raw ->
            val list = raw as? JsonArray ?: throw ChordsFileException(ChordsFileError.BadQualities)
            if (list.size > MAX_QUALITIES) throw ChordsFileException(ChordsFileError.BadQualities)
            for (item in list) {
                val p = item as? JsonPrimitive
                if (p == null || p is JsonNull || !p.isString) throw ChordsFileException(ChordsFileError.BadQualities)
                qualities.add(p.content)
            }
        }
        var cap: Double? = null
        if (durationSeconds != null && durationSeconds.isFinite() && durationSeconds > 0) {
            cap = durationSeconds
        } else if (useFileDuration) {
            val seconds = BeatGridJson.number((root["audio"] as? JsonObject)?.get("durationSeconds"))
            if (seconds != null && seconds > 0) cap = seconds
        }
        // the key: its file, else the song's own, else sharps
        val info = keyFile?.let(::keyInfo)
        val typed = songKey?.let(::parseKey)
        val flats = when {
            info != null -> flatKey(info.pitchClass, info.minor)
            typed != null -> flatKey(typed.first, typed.second)
            else -> false
        }
        val names = if (flats) FLATS else SHARPS
        var chords = ArrayList<ChordsFileResult.Chord>(rows.size)
        var lastStart = -1L
        for (row in rows) {
            val cells = row as? JsonArray ?: throw ChordsFileException(ChordsFileError.BadRow)
            if (cells.size < 4) throw ChordsFileException(ChordsFileError.BadRow)
            val start = BeatGridJson.number(cells[0])
            val end = BeatGridJson.number(cells[1])
            val rootValue = BeatGridJson.number(cells[2])
            val index = BeatGridJson.number(cells[3])
            if (start == null || end == null || start < 0 || end < 0 || start >= 1e9 || end >= 1e9 ||
                rootValue == null || rootValue != Math.rint(rootValue) || rootValue < -1 || rootValue > 11 ||
                index == null || index != Math.rint(index)
            ) throw ChordsFileException(ChordsFileError.BadRow)
            val s = (start * 1000).roundToLong()
            val e = (end * 1000).roundToLong()
            if (s <= lastStart || e <= s) throw ChordsFileException(ChordsFileError.BadRow)
            lastStart = s
            val note = rootValue.toInt()
            if (note < 0) {
                chords.add(ChordsFileResult.Chord(s, e, "N", "N", "N"))
                continue
            }
            if (index < 0 || index >= qualities.size) throw ChordsFileException(ChordsFileError.BadRow)
            val (full, basic) = QUALITY_NAMES[qualities[index.toInt()]] ?: ("" to "")
            chords.add(ChordsFileResult.Chord(s, e, names[note] + basic, names[note] + full, names[note] + full))
        }
        if (rows.isEmpty()) throw ChordsFileException(ChordsFileError.NoChords)
        var late = 0
        if (cap != null) {
            val keep = chords.takeWhile { it.start / 1000.0 <= cap }.size
            late = chords.size - keep
            chords = ArrayList(chords.subList(0, keep))
        }
        if (chords.none { it.simple != "N" }) throw ChordsFileException(ChordsFileError.NoChords)
        val keyName = info?.name ?: if (typed == null) "" else songKey?.trim().orEmpty()
        return ChordsFileResult(chords, keyName, late)
    }
}

/**
 * The analysis a device song keeps beside `song.json` (`analysis.json`): the stored shape church songs have (`v`, `key`, `bpm`,
 * `beats` as [ms, beat in the bar], `chords` as [start ms, end ms, basic, simple, complex, bass], empty `sections` and `lines`),
 * so the chart and the chords view read it as they read a church song's.
 */
object DeviceAnalysis {
    const val FILE_NAME = "analysis.json"

    fun json(chords: ChordsFileResult, bpm: Double?, grid: BeatGrid.Grid?, meter: Int?): String {
        val counts = if (grid != null && meter != null) BeatGrid.barCounts(grid.beats, grid.downbeats, meter) else emptyList()
        val element = buildJsonObject {
            put("v", 1)
            put("key", chords.key)
            put("bpm", bpm ?: 0.0)
            put("beats", beats(grid, counts))
            put("chords", buildJsonArray {
                for (c in chords.chords) add(buildJsonArray { add(JsonPrimitive(c.start)); add(JsonPrimitive(c.end)); add(JsonPrimitive(c.basic)); add(JsonPrimitive(c.simple)); add(JsonPrimitive(c.complex)); add(JsonPrimitive("")) })
            })
            put("sections", JsonArray(emptyList()))
            put("lines", JsonArray(emptyList()))
        }
        return Json.encodeToString(JsonObject.serializer(), element)
    }

    /** A stored analysis with the song's beats as they are now (the beats can change after the chords were added). */
    fun withBeats(stored: String, bpm: Double?, grid: BeatGrid.Grid?, meter: Int?): String {
        val root = runCatching { Json.parseToJsonElement(stored) as? JsonObject }.getOrNull() ?: return stored
        val counts = if (grid != null && meter != null) BeatGrid.barCounts(grid.beats, grid.downbeats, meter) else emptyList()
        val updated = JsonObject(root + mapOf("bpm" to JsonPrimitive(bpm ?: 0.0), "beats" to beats(grid, counts)))
        return Json.encodeToString(JsonObject.serializer(), updated)
    }

    private fun beats(grid: BeatGrid.Grid?, counts: List<Int>): JsonArray = buildJsonArray {
        if (grid != null) grid.beats.forEachIndexed { i, ms -> add(buildJsonArray { add(JsonPrimitive(ms)); add(JsonPrimitive(counts.getOrElse(i) { 1 })) }) }
    }
}

/** What the scan kept of a chords file: its bytes and the key file's, read again after the stems are copied (with the song's key and length). */
class ChordsSource(val chords: ByteArray, val key: ByteArray?)

/** The chords file found among the candidates: its name, what it reads as now, the bytes to read again, and a warning when one was refused. */
class ChordsChoice(val name: String?, val result: ChordsFileResult?, val source: ChordsSource?, val warnings: List<String>) {
    companion object {
        val NONE = ChordsChoice(null, null, null, emptyList())
    }
}

/** Picks the chords file (and its key file) among the .json candidates of a folder or zip, told apart by content. */
object ChordsFileChoice {
    private fun rank(path: List<String>, names: List<String>): Int {
        val name = path.lastOrNull().orEmpty().lowercase()
        val preferred = names.indexOf(name).let { if (it < 0) names.size else it }
        return (if (path.size == 1) 0 else 10) + preferred
    }

    /**
     * The first candidate that reads as a chords file; a key file beside it (`key_analysis.json` first) spells it. At most
     * [BeatFileChoice.MAX_LOOKED_AT] files are looked at. One that is recognised but refused is not used, and a warning says why
     * (the song is still added).
     */
    fun choose(candidates: List<BeatCandidate>, songKey: String? = null, durationSeconds: Double? = null, useFileDuration: Boolean = false): ChordsChoice {
        val looked = candidates.filter { it.size <= BeatFile.MAX_BYTES }.take(BeatFileChoice.MAX_LOOKED_AT * 4)
        val chordNames = looked.sortedWith(compareBy<BeatCandidate> { rank(it.path, ChordsFile.PREFERRED_NAMES) }.thenBy { it.path.joinToString("/") }).take(BeatFileChoice.MAX_LOOKED_AT)
        val keyNames = looked.sortedWith(compareBy<BeatCandidate> { rank(it.path, ChordsFile.KEY_NAMES) }.thenBy { it.path.joinToString("/") }).take(BeatFileChoice.MAX_LOOKED_AT)
        val key = keyNames.firstNotNullOfOrNull { c -> c.read()?.takeIf { ChordsFile.keyInfo(it) != null } }
        val warnings = ArrayList<String>()
        for (candidate in chordNames) {
            val bytes = candidate.read() ?: continue
            if (!ChordsFile.recognises(bytes)) continue
            try {
                return ChordsChoice(candidate.path.last(), ChordsFile.read(bytes, key, songKey, durationSeconds, useFileDuration), ChordsSource(bytes, key), warnings)
            } catch (e: ChordsFileException) {
                warnings.add("${candidate.path.last()}: ${e.error.message.replace(" Try another file.", "")} The song was added without it.")
            }
        }
        return ChordsChoice(null, null, null, warnings)
    }
}
