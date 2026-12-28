package dev.jssoriao.worshiphub.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * contracts/golden/chords.json: what the web app answers for the chord, chart and sheet rules (`pnpm golden` in apps/web).
 * Every case there must come out the same here.
 */
internal object Golden {
    val file: JsonObject by lazy {
        // Gradle runs tests in the module's folder: apps/android/music -> repo root
        val path = File(System.getProperty("golden") ?: "../../../contracts/golden/chords.json")
        Json.parseToJsonElement(path.readText()).jsonObject
    }

    fun cases(name: String): List<JsonObject> = file[name]!!.jsonArray.map { it.jsonObject }
}

private fun JsonObject.str(name: String): String = this[name]!!.jsonPrimitive.content
private fun JsonObject.strOrNull(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
private fun JsonObject.strings(name: String): List<String> = this[name]!!.jsonArray.map { it.jsonPrimitive.content }

class GoldenTest {
    @Test
    fun keys() {
        for (c in Golden.cases("keys")) {
            val key = Key.of(c.str("raw"))
            val want = c["key"] as? JsonObject
            assertEquals(c.str("raw"), want?.let { listOf(it["tonic"]!!.jsonPrimitive.int, if (it["minor"]!!.jsonPrimitive.boolean) 1 else 0) },
                key?.let { listOf(it.tonic, if (it.minor) 1 else 0) })
            assertEquals(c.str("raw"), want?.str("name"), key?.name)
        }
    }

    @Test
    fun transposing() {
        for (c in Golden.cases("transpose")) {
            val flats = c["flats"]!!.jsonPrimitive.boolean
            val by = c["by"]!!.jsonPrimitive.int
            assertEquals("${c.str("chord")} $by $flats", c.str("out"), Chords.transpose(c.str("chord"), by, flats))
        }
        for (c in Golden.cases("respell")) {
            val flats = c["flats"]!!.jsonPrimitive.boolean
            assertEquals("${c.str("chord")} $flats", c.str("out"), Chords.respell(c.str("chord"), flats))
        }
    }

    @Test
    fun numbers() {
        for (c in Golden.cases("numbers")) {
            assertEquals("${c.str("chord")} in ${c.str("key")}", c.str("out"), Chords.number(c.str("chord"), Key.of(c.str("key"))!!))
        }
        for (c in Golden.cases("fromNumbers")) {
            assertEquals("${c.str("text")} in ${c.str("key")}", c.strOrNull("out"), Chords.chordFromNumber(c.str("text"), Key.of(c.str("key"))!!))
        }
    }

    @Test
    fun display() {
        for (c in Golden.cases("display")) {
            val d = ChordDisplay(c.str("chartKey"), c["transpose"]!!.jsonPrimitive.int, c["capo"]!!.jsonPrimitive.int, c["numbers"]!!.jsonPrimitive.boolean)
            val what = "${c.str("chartKey")} ${c["transpose"]} capo ${c["capo"]} numbers ${c["numbers"]}"
            assertEquals(what, c.strings("shown"), listOf("G", "D/F#", "Em7", "C", "5", "6m", "5-G", "N.C.").map { d.show(it) })
            assertEquals(what, c.strings("inA"), listOf("A", "E/G#", "4").map { d.show(it, "A") })
            assertEquals(what, c.str("tag"), d.tag("A"))
        }
    }

    @Test
    fun serviceKeys() {
        for (c in Golden.cases("serviceShift")) {
            val want = (c["shift"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.int
            assertEquals("${c.str("songKey")} -> ${c.str("serviceKey")}", want, Chords.serviceShift(c.strOrNull("songKey"), c.strOrNull("serviceKey")))
        }
    }

    @Test
    fun charts() {
        for (c in Golden.cases("charts")) {
            assertEquals(c.str("name"), chart(c["chart"]!!.jsonObject), Chart.parse(c.str("source")))
        }
    }

    private fun chart(j: JsonObject) = Chart(
        j.str("title"), j.str("artist"), j.str("key"),
        j["sections"]!!.jsonArray.map { s ->
            val so = s.jsonObject
            ChartSection(
                so.str("label"),
                (so["t"] as? JsonPrimitive)?.doubleOrNull,
                so["lines"]!!.jsonArray.map { l ->
                    l.jsonArray.map { seg ->
                        val g = seg.jsonObject
                        ChartSegment(g.str("chord"), g.str("text"), g.strOrNull("key"), (g["change"] as? JsonPrimitive)?.booleanOrNull)
                    }
                },
            )
        },
    )
}

/** The sheets: rows the web's resolveRows makes from made-up analyses, which the port must make the same (times within a microsecond). */
class SheetGoldenTest {
    private fun close(a: Double, b: JsonElement?): Boolean {
        val n = (b as? JsonPrimitive)?.doubleOrNull ?: return false
        return abs(a - n) < 1e-6
    }

    private fun chordsMatch(chords: List<TokenChord>, want: JsonArray?): Boolean {
        val w = want ?: JsonArray(emptyList())
        return chords.size == w.size && chords.zip(w).all { (c, x) ->
            val o = x.jsonObject
            c.name == o.str("name") && c.at == o["at"]!!.jsonPrimitive.int && close(c.t, o["t"]) && c.placed == o["placed"]!!.jsonPrimitive.boolean
        }
    }

    private fun matches(row: SheetRow, want: JsonObject): Boolean = when (row) {
        is SheetRow.Section -> want.str("kind") == "section" && row.label == want.str("label") && close(row.t, want["t"]) &&
            (row.section?.let { close(it, want["section"]) } ?: (want["section"] == null || want["section"] is JsonNull))
        is SheetRow.Chords -> {
            val starts = want["starts"]?.jsonArray ?: JsonArray(emptyList())
            want.str("kind") == "chords" && close(row.t, want["t"]) && row.chords == want.strings("chords") &&
                row.starts.size == starts.size && row.starts.zip(starts).all { (a, b) -> close(a, b) }
        }
        is SheetRow.Line -> {
            val tokens = want["tokens"]?.jsonArray ?: JsonArray(emptyList())
            want.str("kind") == "line" && row.index == want["index"]!!.jsonPrimitive.int && close(row.t, want["t"]) && close(row.end, want["end"]) &&
                row.tokens.size == tokens.size && row.tokens.zip(tokens).all { (tk, x) ->
                    val w = x.jsonObject
                    val segs = w["segments"]?.jsonArray ?: JsonArray(emptyList())
                    tk.w == w.str("w") && close(tk.t, w["t"]) && close(tk.end, w["end"]) && tk.doubt == w["doubt"]!!.jsonPrimitive.boolean &&
                        chordsMatch(tk.chords, w["chords"]?.jsonArray) && tk.segments.size == segs.size &&
                        tk.segments.zip(segs).all { (s, ws) ->
                            val o = ws.jsonObject
                            s.from == o["from"]!!.jsonPrimitive.int && s.text == o.str("text") && chordsMatch(s.chords, o["chords"]?.jsonArray)
                        }
                }
        }
    }

    @Test
    fun makesTheSameRows() {
        val cases = Golden.cases("sheets")
        assertTrue(cases.isNotEmpty())
        for (c in cases) {
            val view = c.str("view")
            var a = Analysis.parse(c["stored"]!!.jsonObject)
            a = when (view) {
                "up2" -> a.transposed(2)
                "numbers" -> a.numbered()
                else -> a
            }
            val rows = a.rows(if (view == "basic") Analysis.Level.Basic else Analysis.Level.Simple)
            val want = c["rows"]!!.jsonArray.map { it.jsonObject }
            assertEquals("${c.str("name")} $view: $rows", want.size, rows.size)
            rows.zip(want).forEachIndexed { k, (row, w) ->
                assertTrue("${c.str("name")} $view row $k: $row vs $w", matches(row, w))
            }
        }
    }

    @Test
    fun readsTheChartMark() {
        val byName = Golden.cases("sheets").associate { it.str("name") to it["stored"]!!.jsonObject }
        assertTrue(Analysis.parse(byName["layout"]!!).chartReady)
        assertFalse(Analysis.parse(byName["timing"]!!).chartReady)
    }
}
