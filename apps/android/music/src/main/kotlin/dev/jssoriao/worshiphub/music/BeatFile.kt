package dev.jssoriao.worshiphub.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** What a beat file gave: the song's beats in the stored shape (ms, downbeat indices), and how many were left out past the song's end. */
data class BeatFileResult(val bpm: Double, val meter: Int, val grid: BeatGrid.Grid, val trimmed: Int = 0) {
    /** "130 bpm · 4/4 · 696 beats" */
    val summary: String get() = BeatFile.describe(bpm, meter) + " · ${grid.beats.size} beat" + if (grid.beats.size == 1) "" else "s"

    /**
     * The same beats with the ones after `seconds` (the song's measured length) left out. Throws [BeatFileException] when fewer
     * than 2 are left. A length that is not a positive number, or one the beats all fit in, changes nothing.
     */
    fun trimmedTo(seconds: Double): BeatFileResult {
        if (!seconds.isFinite() || seconds <= 0) return this
        val keep = grid.beats.takeWhile { it / 1000.0 <= seconds }.size
        if (keep == grid.beats.size) return this
        if (keep < 2) throw BeatFileException(BeatFileError.NoBeats)
        return copy(grid = BeatGrid.Grid(grid.beats.subList(0, keep), grid.downbeats.filter { it < keep }), trimmed = trimmed + (grid.beats.size - keep))
    }
}

/** Why a beat file was refused, in words a person can be shown (the same words as on iOS). */
enum class BeatFileError(val message: String) {
    TooBig("That file is too big to be a beat file. Try another file."),
    NotABeatFile("That isn't a beat file this app can read. Try another file."),
    NoBeats("That beat file has no usable beats. Try another file."),
    BadMeter("That beat file has a number of beats per bar this app can't use. Try another file."),
    BadTempo("That beat file has a tempo this app can't use. Try another file."),
    TooMany("That beat file has too many beats. Try another file."),
    BadRow("That beat file has a mistake in it, so none of it was used. Try another file."),
}

class BeatFileException(val error: BeatFileError) : IllegalArgumentException(error.message)

/** One kind of beat file. A new format is a new object here, listed in [BeatFile.formats]. */
interface BeatFileFormat {
    /** The beats of `bytes` in this format; null when the bytes are not in this format (another one may read it). Throws [BeatFileException] for a file that is this format but unusable. */
    fun read(bytes: ByteArray, durationSeconds: Double?, useFileDuration: Boolean): BeatFileResult?
}

/**
 * The one place that reads beat files from outside (a picked file, or one inside an imported folder or zip). Input is
 * untrusted: size-capped, strict UTF-8, strict JSON, and it never throws anything but [BeatFileException].
 */
object BeatFile {
    /** bytes a beat file may have (20,000 rows are about 0.6 MB) */
    const val MAX_BYTES = 2 * 1024 * 1024

    /** the formats read so far, tried in order */
    val formats: List<BeatFileFormat> = listOf(BeatGridJson)

    /** File names tried first in a folder or zip (lower case); any other .json there is tried after them. */
    val PREFERRED_NAMES = listOf("beat_grid.json", "beats.json", "beat.json")

    fun isCandidate(name: String) = name.substringAfterLast('.', "").lowercase() == "json"

    /** `durationSeconds`: the song's length when known (beats after it are left out). `useFileDuration` false (a scan) ignores the file's own `audio.durationSeconds`. */
    fun read(bytes: ByteArray, durationSeconds: Double? = null, useFileDuration: Boolean = true): BeatFileResult {
        if (bytes.size > MAX_BYTES) throw BeatFileException(BeatFileError.TooBig)
        for (format in formats) {
            format.read(bytes, durationSeconds, useFileDuration)?.let { return it }
        }
        throw BeatFileException(BeatFileError.NotABeatFile)
    }

    /** "120 bpm · 4/4" */
    fun describe(bpm: Double, meter: Int) = "${formatBpm(bpm)} bpm · ${BeatGrid.meterLabel(meter)}"

    private fun formatBpm(bpm: Double): String {
        val tenth = (bpm * 10).roundToLong() / 10.0
        return if (tenth == tenth.toLong().toDouble()) tenth.toLong().toString() else tenth.toString()
    }
}

/**
 * The beat-grid JSON (the one format read so far): `schemaVersion` 1, `audio.durationSeconds`, `summary.displayBpm`,
 * `summary.meter.numerator` and `beats`, rows of `[seconds, downbeat (1 or 0), confidence?]` in time order. Other keys are ignored.
 *
 * Rules (the same on both apps, see docs/native-apps.md):
 * - A row that is not a finite non-negative time with a 0 or 1 flag, or whose time (in whole milliseconds) is not after the one
 *   before it, refuses the whole file. Nothing is dropped silently.
 * - Beats after the song's length are trimmed, the one exception (the song's own length when known, else `audio.durationSeconds`).
 * - Rows before the first downbeat are a pickup: counted as the last beats of the bar before it (the same rule as the server's
 *   reader, `splitterAnalysis`). A file with no downbeat at all starts a bar on its first beat and every `meter` beats after it.
 * - The time signature is `summary.meter.numerator` (1 to 16, 4 when missing; anything else refuses); the tempo is
 *   `summary.displayBpm` (30 to 300; anything else refuses), or the median gap of the beats when it is missing.
 * - At least 2 usable beats and at most 20,000 rows.
 */
object BeatGridJson : BeatFileFormat {
    override fun read(bytes: ByteArray, durationSeconds: Double?, useFileDuration: Boolean): BeatFileResult? {
        val root = parse(bytes) as? JsonObject ?: return null
        val rows = root["beats"] as? JsonArray ?: return null
        root["schemaVersion"]?.let { if (number(it) != 1.0) return null }
        if (rows.size > BeatGrid.MAX_BEATS) throw BeatFileException(BeatFileError.TooMany)
        // the song's own length wins; else the file's
        var cap: Double? = null
        if (durationSeconds != null && durationSeconds.isFinite() && durationSeconds > 0) {
            cap = durationSeconds
        } else if (useFileDuration) {
            val seconds = number((root["audio"] as? JsonObject)?.get("durationSeconds"))
            if (seconds != null && seconds > 0) cap = seconds
        }
        var times = ArrayList<Long>(rows.size)
        var flags = ArrayList<Boolean>(rows.size)
        for (row in rows) {
            val cells = row as? JsonArray ?: throw BeatFileException(BeatFileError.BadRow)
            if (cells.size < 2) throw BeatFileException(BeatFileError.BadRow)
            val t = number(cells[0])
            val flag = number(cells[1])
            if (t == null || t < 0 || t >= 1e9 || flag == null || (flag != 0.0 && flag != 1.0)) throw BeatFileException(BeatFileError.BadRow)
            val ms = (t * 1000).roundToLong()
            if (times.isNotEmpty() && ms <= times.last()) throw BeatFileException(BeatFileError.BadRow)
            times.add(ms)
            flags.add(flag == 1.0)
        }
        if (rows.isEmpty()) throw BeatFileException(BeatFileError.NoBeats)
        // every row is checked first; only then are the beats after the song's end left out
        var late = 0
        if (cap != null) {
            val keep = times.takeWhile { it / 1000.0 <= cap }.size
            late = times.size - keep
            times = ArrayList(times.subList(0, keep))
            flags = ArrayList(flags.subList(0, keep))
        }
        if (times.size < 2) throw BeatFileException(BeatFileError.NoBeats)
        // a field that is present must be valid (null included); only an absent one takes its default
        val summary: JsonObject? = root["summary"]?.let { it as? JsonObject ?: throw BeatFileException(BeatFileError.BadMeter) }
        var meter = 4
        val meterObject: JsonObject? = summary?.get("meter")?.let { it as? JsonObject ?: throw BeatFileException(BeatFileError.BadMeter) }
        val rawMeter = meterObject?.get("numerator")
        if (rawMeter != null) {
            val n = number(rawMeter)
            if (n == null || n != Math.rint(n) || abs(n) > 1e6 || n.roundToInt() !in BeatGrid.MIN_METER..BeatGrid.MAX_METER) throw BeatFileException(BeatFileError.BadMeter)
            meter = n.roundToInt()
        }
        val rawBpm = summary?.get("displayBpm")
        val tempo: Double = if (rawBpm != null) {
            number(rawBpm)?.takeIf { it in BeatGrid.MIN_BPM..BeatGrid.MAX_BPM } ?: throw BeatFileException(BeatFileError.BadTempo)
        } else {
            val gaps = times.zipWithNext { a, b -> (b - a).toDouble() }.sorted()
            val median = if (gaps.size % 2 == 1) gaps[gaps.size / 2] else (gaps[gaps.size / 2 - 1] + gaps[gaps.size / 2]) / 2
            60_000 / median
        }
        if (tempo !in BeatGrid.MIN_BPM..BeatGrid.MAX_BPM) throw BeatFileException(BeatFileError.BadTempo)
        // counting, as the server's reader does: beats before the first downbeat are the last beats of the bar before it
        val downbeats = ArrayList<Int>()
        val first = flags.indexOf(true)
        if (first >= 0) {
            for (i in times.indices) {
                if (i < first) {
                    if ((meter - first % meter + i) % meter == 0) downbeats.add(i)
                } else if (flags[i]) {
                    downbeats.add(i)
                }
            }
        } else {
            for (i in times.indices step meter) downbeats.add(i)
        }
        val grid = BeatGrid.Grid(times, downbeats)
        return BeatFileResult(Math.round(tempo * 100) / 100.0, meter, grid, late)
    }

    /** The bytes as a JSON value, or null when they are not strict UTF-8 JSON (a leading byte-order mark is allowed). */
    internal fun parse(bytes: ByteArray): JsonElement? {
        val start = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        return try {
            Json.parseToJsonElement(text)
        } catch (_: Exception) {
            null
        } catch (_: StackOverflowError) {
            // a file of nothing but opening brackets
            null
        }
    }

    /** A JSON number as a finite Double; not a boolean, string or null. */
    internal fun number(value: JsonElement?): Double? {
        val p = value as? JsonPrimitive ?: return null
        if (p is JsonNull || p.isString) return null
        val d = p.content.toDoubleOrNull() ?: return null
        return d.takeIf { it.isFinite() }
    }
}

/** A .json file of a folder or zip that might be a beat file: where it is, its size, and a way to read its bytes (null when it can't be read). */
class BeatCandidate(val path: List<String>, val size: Long, val read: () -> ByteArray?)

/** What the look at a folder's or zip's .json files found. */
class BeatChoice(val name: String?, val result: BeatFileResult?, val warnings: List<String>)

/** Picks the beat file of a folder or zip: the files at the top level or in a `stems` folder, told apart by content. */
object BeatFileChoice {
    /** At most this many .json files are looked at. */
    const val MAX_LOOKED_AT = 12

    /** Whether a .json file in these folders (after any wrapper folder) can be the song's beat file. */
    fun isPlace(folders: List<String>) = folders.isEmpty() || (folders.size == 1 && folders[0].equals("stems", ignoreCase = true))

    private fun rank(path: List<String>): Int {
        val name = path.lastOrNull().orEmpty().lowercase()
        val preferred = BeatFile.PREFERRED_NAMES.indexOf(name).let { if (it < 0) BeatFile.PREFERRED_NAMES.size else it }
        return (if (path.size == 1) 0 else 10) + preferred
    }

    /** The first candidate that reads as a beat grid. One that is recognised but refused is not used, and a warning says why (the song is still added). */
    fun choose(candidates: List<BeatCandidate>, durationSeconds: Double? = null, useFileDuration: Boolean = true): BeatChoice {
        val ordered = candidates.filter { it.size <= BeatFile.MAX_BYTES }
            .sortedWith(compareBy<BeatCandidate> { rank(it.path) }.thenBy { it.path.joinToString("/") })
        val warnings = ArrayList<String>()
        for (candidate in ordered.take(MAX_LOOKED_AT)) {
            val bytes = candidate.read() ?: continue
            try {
                return BeatChoice(candidate.path.last(), BeatFile.read(bytes, durationSeconds, useFileDuration), warnings)
            } catch (e: BeatFileException) {
                if (e.error != BeatFileError.NotABeatFile) warnings.add("${candidate.path.last()}: ${skipped(e.error)}")
            }
        }
        return BeatChoice(null, null, warnings)
    }

    /** A refusal as an import warning: the song is still added, so not "Try another file." */
    fun skipped(error: BeatFileError) = error.message.replace(" Try another file.", "") + " The song was added without it."
}
