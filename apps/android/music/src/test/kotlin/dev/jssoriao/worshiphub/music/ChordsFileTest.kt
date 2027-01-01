package dev.jssoriao.worshiphub.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

/** Made-up chords files (the same vectors as iOS). Qualities are the names the reader knows, in a made-up order. */
class ChordsFileTest {
    private val testQualities = "[\"maj\",\"min\",\"7\",\"maj7\",\"min7\",\"hdim7\",\"foo\"]"

    private fun chordsFile(rows: List<String>, qualities: String? = testQualities, duration: Double? = null, extra: String = ""): ByteArray {
        val top = ArrayList<String>()
        if (qualities != null) top.add("\"qualities\": $qualities")
        if (duration != null) top.add("\"audio\": {\"durationSeconds\": $duration}")
        top.add("\"chords\": [${rows.joinToString(",")}]")
        if (extra.isNotEmpty()) top.add(extra)
        return "{${top.joinToString(",")}}".toByteArray()
    }

    private fun keyFile(name: String = "G major", pitchClass: Int = 7, mode: String = "major") =
        "{\"summary\": {\"key\": {\"name\": \"$name\", \"pitchClass\": $pitchClass, \"mode\": \"$mode\"}}}".toByteArray()

    private val rows = listOf("[0, 2, 7, 0, 0.9]", "[2, 4, 6, 1]", "[4, 6, 10, 2]", "[6, 8, -1, 0]", "[8, 10, 0, 4]", "[10, 12, 11, 5]", "[12, 14, 1, 6]", "[14, 16, 3, 3]")

    private fun refused(error: ChordsFileError, block: () -> Unit) {
        try {
            block()
            fail("expected $error")
        } catch (e: ChordsFileException) {
            assertEquals(error, e.error)
        }
    }

    @Test
    fun sharpsWithoutAKey() {
        val result = ChordsFile.read(chordsFile(rows))
        assertEquals(listOf("G", "F#m", "A#7", "N", "Cm7", "Bm7b5", "C#", "D#maj7"), result.chords.map { it.simple })
        assertEquals(listOf("G", "F#m", "A#", "N", "Cm", "Bdim", "C#", "D#"), result.chords.map { it.basic })
        assertEquals(result.chords.map { it.simple }, result.chords.map { it.complex })
        assertTrue(result.chords[0].start == 0L && result.chords[0].end == 2000L && result.chords[1].start == 2000L)
        assertEquals("", result.key)
        assertEquals("7 chords", result.summary)
    }

    @Test
    fun spellingFollowsTheKeyFileThenTheSongsKey() {
        val f = ChordsFile.read(chordsFile(rows), keyFile = keyFile("F major", 5))
        assertEquals(listOf("G", "Gbm", "Bb7", "N", "Cm7", "Bm7b5", "Db", "Ebmaj7"), f.chords.map { it.simple })
        assertEquals("F major", f.key)
        assertEquals("7 chords · key F major", f.summary)
        // D minor is F major's relative: flats. E minor is G major's relative: sharps
        assertEquals("Bb7", ChordsFile.read(chordsFile(rows), keyFile = keyFile("D minor", 2, "minor")).chords[2].simple)
        assertEquals("A#7", ChordsFile.read(chordsFile(rows), keyFile = keyFile("E minor", 4, "minor")).chords[2].simple)
        // the key file beats the song's key; the song's key beats nothing
        assertEquals("A#7", ChordsFile.read(chordsFile(rows), keyFile = keyFile(pitchClass = 7), songKey = "F").chords[2].simple)
        val typed = ChordsFile.read(chordsFile(rows), songKey = "Eb")
        assertEquals("Bb7", typed.chords[2].simple)
        assertEquals("Eb", typed.key)
        assertEquals("Bb7", ChordsFile.read(chordsFile(rows), songKey = "Ebm").chords[2].simple)
        assertEquals("A#7", ChordsFile.read(chordsFile(rows), songKey = "not a key").chords[2].simple)
        // a key file that can't be used is ignored
        val bad = "{\"summary\":{\"key\":{\"pitchClass\":14,\"mode\":\"major\"}}}".toByteArray()
        assertEquals("Bb7", ChordsFile.read(chordsFile(rows), keyFile = bad, songKey = "F").chords[2].simple)
        // the flat keys of the server's rule
        for ((pitch, flat) in listOf(5 to true, 10 to true, 3 to true, 8 to true, 1 to true, 6 to true, 0 to false, 2 to false, 7 to false, 9 to false, 4 to false, 11 to false)) {
            val r = ChordsFile.read(chordsFile(listOf("[0, 1, 10, 0]")), keyFile = keyFile(pitchClass = pitch))
            assertEquals("$pitch", if (flat) "Bb" else "A#", r.chords[0].simple)
        }
    }

    @Test
    fun unknownQualityIsTheBareRootAndNoChordNeedsNoQuality() {
        val r = ChordsFile.read(chordsFile(listOf("[0, 1, 2, 6]", "[1, 2, -1, 99]", "[2, 3, 2, 0]")))
        assertEquals(listOf("D", "N", "D"), r.chords.map { it.simple })
    }

    @Test
    fun chordsAfterTheEndAreTrimmedNotAnError() {
        val r = ChordsFile.read(chordsFile(rows, duration = 9.0))
        assertEquals(5, r.chords.size)
        assertEquals(3, r.trimmed)
        // the song's own length wins over the file's; a scan does not use the file's
        assertEquals(3, ChordsFile.read(chordsFile(rows, duration = 100.0), durationSeconds = 5.0).chords.size)
        assertEquals(8, ChordsFile.read(chordsFile(rows, duration = 9.0), useFileDuration = false).chords.size)
        refused(ChordsFileError.BadRow) { ChordsFile.read(chordsFile(rows + "[20, 10, 0, 0]", duration = 9.0)) }
        // the same cut after the copy
        val whole = ChordsFile.read(chordsFile(rows), useFileDuration = false)
        assertEquals(5, whole.trimmedTo(9.0).chords.size)
        assertEquals(whole, whole.trimmedTo(100.0))
        refused(ChordsFileError.NoChords) { ChordsFile.read(chordsFile(listOf("[0, 1, -1, 0]", "[2, 3, 0, 0]")), useFileDuration = false).trimmedTo(1.5) }
    }

    @Test
    fun everyKindOfBadRowRefusesTheWholeFile() {
        val bad = listOf(
            "[-1, 2, 0, 0]", "[5, -2, 0, 0]", "[\"a\", 2, 0, 0]", "[null, 2, 0, 0]", "[true, 2, 0, 0]", "[5, 7, 12, 0]", "[5, 7, -2, 0]", "[5, 7, 0.5, 0]", "[5, 7, \"x\", 0]",
            "[5, 7, 0, 7]", "[5, 7, 0, -1]", "[5, 7, 0, 1.5]", "[5, 7, 0, \"m\"]", "[5, 7, 0]", "[0, 2]", "[]", "7", "null", "{}",
            "[3, 3, 0, 0]", "[3, 2, 0, 0]", "[3, 3.0004, 0, 0]",
        )
        val good = listOf("[0, 1, 0, 0]", "[1, 2, 2, 1]")
        for (row in bad) refused(ChordsFileError.BadRow) { ChordsFile.read(chordsFile(good + row)) }
        for (row in listOf("[-1, 2, 0, 0]", "[5, 7, 12, 0]", "[5, 7, 0, 7]")) refused(ChordsFileError.BadRow) { ChordsFile.read(chordsFile(listOf(row) + good)) }
        // starts that do not increase
        refused(ChordsFileError.BadRow) { ChordsFile.read(chordsFile(good + "[1, 3, 0, 0]")) }
        refused(ChordsFileError.BadRow) { ChordsFile.read(chordsFile(good + "[0.5, 3, 0, 0]")) }
        // a root with no quality list
        refused(ChordsFileError.BadRow) { ChordsFile.read(chordsFile(good, qualities = null)) }
    }

    @Test
    fun badQualitiesNoChordsAndNotChordsFiles() {
        val tooMany = "[" + (0 until 65).joinToString(",") { "\"maj\"" } + "]"
        for (q in listOf("5", "\"x\"", "[1, 2]", "[\"maj\", null]", "{}", tooMany)) {
            refused(ChordsFileError.BadQualities) { ChordsFile.read(chordsFile(listOf("[0, 1, 0, 0]"), qualities = q)) }
        }
        refused(ChordsFileError.NoChords) { ChordsFile.read(chordsFile(emptyList())) }
        refused(ChordsFileError.NoChords) { ChordsFile.read(chordsFile(listOf("[0, 1, -1, 0]", "[1, 2, -1, 0]"))) }
        refused(ChordsFileError.NoChords) { ChordsFile.read(chordsFile(listOf("[10, 11, 0, 0]"), duration = 5.0)) }
        refused(ChordsFileError.NotAChordsFile) { ChordsFile.read(ByteArray(0)) }
        refused(ChordsFileError.NotAChordsFile) { ChordsFile.read("[]".toByteArray()) }
        refused(ChordsFileError.NotAChordsFile) { ChordsFile.read("{\"chords\": 3}".toByteArray()) }
        refused(ChordsFileError.NotAChordsFile) { ChordsFile.read("{\"schemaVersion\":1,\"beats\":[[0.5,1],[1.0,0]]}".toByteArray()) }
        refused(ChordsFileError.NotAChordsFile) { ChordsFile.read(chordsFile(listOf("[0, 1, 0, 0]"), extra = "\"schemaVersion\": 2")) }
    }

    @Test
    fun capsAndRecognition() {
        refused(ChordsFileError.TooBig) { ChordsFile.read(ByteArray(ChordsFile.MAX_BYTES + 1)) }
        val many = (0..ChordsFile.MAX_CHORDS).map { "[$it, ${it + 1}, 0, 0]" }
        refused(ChordsFileError.TooMany) { ChordsFile.read(chordsFile(many)) }
        assertTrue(ChordsFile.recognises(chordsFile(listOf("[0, 1, 0, 0]"))) && ChordsFile.recognises(chordsFile(emptyList())))
        assertFalse(ChordsFile.recognises("{\"schemaVersion\":1,\"beats\":[[0.5,1],[1.0,0]]}".toByteArray()))
        assertFalse(ChordsFile.recognises(keyFile()) || ChordsFile.recognises("x".toByteArray()))
        assertEquals(ChordsFile.KeyInfo("G major", 3, true), ChordsFile.keyInfo(keyFile(pitchClass = 3, mode = "minor")))
        assertNull(ChordsFile.keyInfo(chordsFile(emptyList())))
        assertNull(ChordsFile.keyInfo(keyFile(pitchClass = -1)))
        assertNull(ChordsFile.keyInfo("{".toByteArray()))
    }

    @Test
    fun nothingCrashes() {
        val inputs = ArrayList<ByteArray>()
        for (text in listOf(
            "", "{", "{\"chords\": [[[[[[[[[[[[[[[[]]]]]]]]]]]]]]]]}", "{\"chords\": [[0,1,0,0]], \"qualities\": [[]]}", "{\"chords\": [[1e308,1e309,0,0]]}",
            "{\"chords\": [[0,1,9007199254740993,0]], \"qualities\": [\"maj\"]}", "{\"chords\": [[0,1,0,9e18]], \"qualities\": [\"maj\"]}", "{\"summary\": {\"key\": 5}}",
            "[".repeat(100_000),
        )) inputs.add(text.toByteArray())
        val random = Random(7)
        repeat(120) { inputs.add(ByteArray(random.nextInt(200)).also { random.nextBytes(it) }) }
        val tokens = listOf("{", "}", "[", "]", ",", ":", "\"chords\"", "\"qualities\"", "\"maj\"", "1", "0", "-1", "11", "12", "null", "true", "\"x\"", "0.5")
        repeat(120) { inputs.add((0 until 1 + random.nextInt(59)).joinToString("") { tokens[random.nextInt(tokens.size)] }.toByteArray()) }
        for (data in inputs) {
            try {
                ChordsFile.read(data, keyFile = data, songKey = String(data), durationSeconds = 10.0)
            } catch (_: ChordsFileException) {
            }
            ChordsFile.keyInfo(data)
            ChordsFile.recognises(data)
        }
    }

    @Test
    fun theStoredAnalysisHasTheChurchShape() {
        val chords = ChordsFile.read(chordsFile(listOf("[0, 2, 7, 0]", "[2, 4, -1, 0]", "[4, 6, 0, 4]")), keyFile = keyFile())
        val grid = BeatGrid.Grid(listOf(0L, 500, 1000, 1500, 2000), listOf(1))
        val obj = Json.parseToJsonElement(DeviceAnalysis.json(chords, 120.0, grid, 4)).jsonObject
        assertEquals(1, obj["v"]!!.jsonPrimitive.int)
        assertEquals("G major", obj["key"]!!.jsonPrimitive.content)
        assertEquals(120.0, obj["bpm"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(listOf(4, 1, 2, 3, 4), obj["beats"]!!.jsonArray.map { it.jsonArray[1].jsonPrimitive.int })
        assertEquals(listOf(0, 500, 1000, 1500, 2000), obj["beats"]!!.jsonArray.map { it.jsonArray[0].jsonPrimitive.int })
        val list = obj["chords"]!!.jsonArray
        assertEquals(3, list.size)
        val first = list[0].jsonArray
        assertEquals(listOf("0", "2000", "G", "G", "G", ""), first.map { it.jsonPrimitive.content })
        assertTrue(obj["sections"]!!.jsonArray.isEmpty() && obj["lines"]!!.jsonArray.isEmpty())
        val without = Json.parseToJsonElement(DeviceAnalysis.json(chords, null, null, null)).jsonObject
        assertTrue(without["beats"]!!.jsonArray.isEmpty())
        assertEquals(0.0, without["bpm"]!!.jsonPrimitive.content.toDouble(), 0.0)
        // beats that changed after the chords were added are refreshed in the stored text
        val refreshed = Json.parseToJsonElement(DeviceAnalysis.withBeats(DeviceAnalysis.json(chords, null, null, null), 90.0, grid, 4)).jsonObject
        assertEquals(5, refreshed["beats"]!!.jsonArray.size)
        assertEquals(3, refreshed["chords"]!!.jsonArray.size)
        assertEquals("junk", DeviceAnalysis.withBeats("junk", 90.0, grid, 4))
    }

    @Test
    fun barCountsStartThePickupInTheBarBefore() {
        assertEquals(listOf(4, 1, 2, 3, 4), BeatGrid.barCounts(listOf(0L, 500, 1000, 1500, 2000), listOf(1), 4))
        assertEquals(listOf(3, 4, 1, 2, 3, 4, 1, 2, 3, 4), BeatGrid.barCounts((0 until 10).map { it * 500L }, listOf(2, 6), 4))
        assertEquals(listOf(1, 1), BeatGrid.barCounts(listOf(0L, 500), emptyList(), 4))
    }
}
