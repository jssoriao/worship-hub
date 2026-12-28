package dev.jssoriao.worshiphub.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/**
 * A song's analysis (`analysis.json`): chords on the beat grid, sections, and lyrics with a time per word, as the web's
 * `src/web/lib/analysis.ts` reads it. Times here are seconds (the file stores milliseconds).
 */
data class Analysis(
    val key: String = "",
    val bpm: Double = 0.0,
    val beats: List<Beat> = emptyList(),
    val chords: List<Chord> = emptyList(),
    val sections: List<Section> = emptyList(),
    val lines: List<Line> = emptyList(),
    /** bars of chords with no words on one row (2 when not set) */
    val barsPerLine: Int? = null,
    val layout: List<LayoutRow>? = null,
    val keys: List<KeyMarker>? = null,
    /** an editor marked it finished: the chart is drawn from it, not from chart.pro */
    val chartReady: Boolean = false,
) {
    enum class Level { Basic, Simple, Complex }

    data class Chord(
        val t: Double,
        val end: Double,
        val basic: String,
        val simple: String,
        val complex: String,
        /** the bass note when it is not the root ("" otherwise) */
        val bass: String,
    )

    /** `n`: beat in the bar, 1 starts a bar */
    data class Beat(val t: Double, val n: Int)

    data class Word(val w: String, val t: Double, val end: Double, val doubt: Double? = null)

    /** A chord placed by hand over letter `c` of word `w` (it starts at `t`). */
    data class Place(val t: Double, val w: Int, val c: Int)

    data class Line(val t: Double, val end: Double, val words: List<Word>, val places: List<Place>? = null)

    data class Section(val t: Double, val end: Double, val label: String)

    /** One row as the song's editors laid it out (the web's LayoutRow). */
    sealed interface LayoutRow {
        /** `section`: the start of the section it stands for; [OwnHeading]: a heading of its own; null: saved before headings were tied */
        data class Heading(val label: String, val section: HeadingLink?) : LayoutRow
        data class Chords(val starts: List<Double>) : LayoutRow
        data class Line(val index: Int, val spots: List<Place>) : LayoutRow
    }

    sealed interface HeadingLink
    data class TiedTo(val t: Double) : HeadingLink
    data object OwnHeading : HeadingLink

    data class KeyMarker(val t: Double, val key: String)

    /** Whether there are lyric lines (else there is little to follow by word). */
    val hasLyrics: Boolean get() = lines.any { it.words.isNotEmpty() }

    companion object {
        /** How close a marker's time must be to a chord's start to belong to it. */
        internal const val KEY_EPS = 0.05
        private val NO_CHORD = Regex("^(N|N\\.C\\.?|X)?$", RegexOption.IGNORE_CASE)
        private val ROOT = Regex("^[A-G][#b]?")

        /** The analysis from its stored JSON (as the web's parseAnalysis: anything that does not make sense is left out). */
        fun parse(text: String): Analysis? = runCatching { Json.parseToJsonElement(text) }.getOrNull()?.let { it as? JsonObject }?.let(::parse)

        fun parse(raw: JsonObject): Analysis {
            fun rows(v: JsonElement?): List<JsonArray> = (v as? JsonArray)?.mapNotNull { it as? JsonArray } ?: emptyList()
            fun num(v: JsonElement?): Double? {
                val p = v as? JsonPrimitive ?: return null
                if (p is JsonNull || p.isString || p.content == "true" || p.content == "false") return null
                return p.doubleOrNull?.takeIf { it.isFinite() }
            }
            fun sec(v: JsonElement?) = (num(v) ?: 0.0) / 1000
            fun str(v: JsonElement?) = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""
            fun count(v: JsonElement?): Int? {
                val d = num(v) ?: return null
                return if (d >= 0 && d == floor(d)) d.toInt() else null
            }
            fun JsonArray.at(i: Int) = getOrNull(i)

            val beats = rows(raw["beats"]).map { b -> Beat(sec(b.at(0)), num(b.at(1))?.toInt()?.takeIf { it != 0 } ?: 1) }
            val chords = rows(raw["chords"]).map { c ->
                Chord(sec(c.at(0)), sec(c.at(1)), str(c.at(2)), str(c.at(3)), str(c.at(4)), str(c.at(5)))
            }
            val sections = rows(raw["sections"]).map { s ->
                Section(sec(s.at(0)), sec(s.at(1)), str(s.at(2)).ifEmpty { "Section" })
            }
            val lines = rows(raw["lines"]).map { l ->
                val words = rows(l.at(2)).map { w -> Word(str(w.at(0)), sec(w.at(1)), sec(w.at(2)), num(w.at(3))?.let { it / 100 }) }
                val places = rows(l.at(3)).mapNotNull { p ->
                    if (p.size < 3) return@mapNotNull null
                    val t = num(p[0]) ?: return@mapNotNull null
                    val w = num(p[1]) ?: return@mapNotNull null
                    val c = num(p[2]) ?: return@mapNotNull null
                    Place(t / 1000, max(0, floor(w).toInt()), max(0, floor(c).toInt()))
                }
                Line(sec(l.at(0)), sec(l.at(1)), words, places.ifEmpty { null })
            }
            val barsPerLine = num(raw["barsPerLine"])?.takeIf { it == 1.0 || it == 2.0 || it == 4.0 }?.toInt()
            val layout = (raw["layout"] as? JsonArray)?.let { all ->
                val out = mutableListOf<LayoutRow>()
                for (r in all.take(2000)) {
                    if (r !is JsonArray) continue
                    val kind = str(r.at(0))
                    if (kind == "h" && r.size > 1 && (r[1] as? JsonPrimitive)?.isString == true) {
                        val label = str(r[1])
                        val third = r.at(2)
                        val s = num(third)
                        out.add(
                            when {
                                s != null -> LayoutRow.Heading(label, TiedTo(s / 1000))
                                third is JsonPrimitive && !third.isString && third.content == "false" -> LayoutRow.Heading(label, OwnHeading)
                                else -> LayoutRow.Heading(label, null)
                            },
                        )
                    } else if (kind == "c" && r.size > 1 && r[1] is JsonArray) {
                        val starts = r[1] as JsonArray
                        val times = starts.mapNotNull(::num)
                        if (times.size == starts.size) out.add(LayoutRow.Chords(times.map { it / 1000 }))
                    } else if (kind == "l" && r.size > 2 && r[2] is JsonArray) {
                        val line = count(r[1]) ?: continue
                        val places = (r[2] as JsonArray).take(20).mapNotNull { s ->
                            val p = s as? JsonArray ?: return@mapNotNull null
                            if (p.size <= 2) return@mapNotNull null
                            val t = num(p[0]) ?: return@mapNotNull null
                            val w = count(p[1]) ?: return@mapNotNull null
                            val c = count(p[2]) ?: return@mapNotNull null
                            Place(t / 1000, w, c)
                        }
                        out.add(LayoutRow.Line(line, places))
                    }
                }
                out.ifEmpty { null }
            }
            val keys = (raw["keys"] as? JsonArray)?.let { all ->
                all.take(100).mapIndexedNotNull { i, k ->
                    val a = k as? JsonArray ?: return@mapIndexedNotNull null
                    if (a.size <= 1) return@mapIndexedNotNull null
                    val t = num(a[0]) ?: return@mapIndexedNotNull null
                    val name = (a[1] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapIndexedNotNull null
                    val key = Key.of(name) ?: return@mapIndexedNotNull null
                    i to KeyMarker(t / 1000, key.name)
                    // in time order, the stored order among equal times
                }.sortedWith(compareBy({ it.second.t }, { it.first })).map { it.second }.ifEmpty { null }
            }
            val ready = (raw["chartReady"] as? JsonPrimitive)?.takeIf { !it.isString }?.content == "true"
            return Analysis(str(raw["key"]), num(raw["bpm"]) ?: 0.0, beats, chords, sections, lines, barsPerLine, layout, keys, ready)
        }

        /** A chord's name at a detail level, with its bass (G/B) except at the basic level; "" = no chord. */
        fun name(c: Chord?, level: Level): String {
            if (c == null) return ""
            val own = when (level) {
                Level.Basic -> c.basic
                Level.Simple -> c.simple
                Level.Complex -> c.complex
            }
            val name = own.ifEmpty { c.simple.ifEmpty { c.basic } }
            if (NO_CHORD.containsMatchIn(name)) return ""
            if (level == Level.Basic || c.bass.isEmpty()) return name
            val root = ROOT.find(name)?.value ?: return name
            return if (root != c.bass) "$name/${c.bass}" else name
        }

        /** Index of the last item whose time is at or before `time` (-1 before the first); items sorted by time. */
        internal fun index(time: Double, times: List<Double>): Int {
            var lo = 0
            var hi = times.size - 1
            var found = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (times[mid] <= time + 1e-3) {
                    found = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            return found
        }

        /** Bars: the beats grouped from each beat 1 to the next. */
        internal fun bars(beats: List<Beat>): List<List<Beat>> {
            val bars = mutableListOf<MutableList<Beat>>()
            for (b in beats) {
                if (b.n == 1 || bars.isEmpty()) bars.add(mutableListOf(b)) else bars.last().add(b)
            }
            return bars
        }

        private fun movedKey(name: String, semitones: Int) = Key.of(name)?.shifted(semitones)?.name ?: name
    }

    /** The marker that starts at the chord starting at `t`. */
    fun keyMarker(t: Double): KeyMarker? = keys?.firstOrNull { abs(it.t - t) < KEY_EPS }

    /** The key in force for the chord starting at `t`. */
    fun keyAt(t: Double): String {
        var found = key
        for (k in keys ?: emptyList()) if (k.t <= t + KEY_EPS) found = k.key
        return found
    }

    /** The analysis as it reads when the song is played `semitones` higher (or lower): key, markers and chords moved. */
    fun transposed(semitones: Int): Analysis {
        if (semitones == 0) return this
        val target = Key.of(key)?.shifted(semitones)
        fun move(name: String) = if (name.isEmpty()) name else Chords.transpose(name, semitones, Chords.prefersFlats(target, name))
        return copy(
            key = target?.name ?: key,
            keys = if (!keys.isNullOrEmpty()) keys.map { KeyMarker(it.t, movedKey(it.key, semitones)) } else keys,
            chords = chords.map { Chord(it.t, it.end, move(it.basic), move(it.simple), move(it.complex), move(it.bass)) },
        )
    }

    /** The chords as Nashville numbers, each counted from the key in force where it starts; the bass folded into the name. */
    fun numbered(): Analysis {
        val songKey = Key.of(key) ?: return this
        return copy(
            chords = chords.map { c ->
                val k = Key.of(keyAt(c.t)) ?: songKey
                fun num(level: Level): String {
                    val name = name(c, level)
                    return if (name.isEmpty()) "" else Chords.number(name, k)
                }
                Chord(c.t, c.end, num(Level.Basic), num(Level.Simple), num(Level.Complex), "")
            },
        )
    }
}
