package dev.jssoriao.worshiphub.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The beat-grid JSON reader, with made-up fixtures and the vectors shared with iOS (docs/native-apps.md, "Beat and chords files"). */
class BeatFileTest {
    /** A beat file with the given rows `[seconds, downbeat]`, and the other fields when given. */
    private fun file(rows: String, bpm: String? = "120", meter: String? = "4", duration: String? = null, version: String? = "1") = buildString {
        append("{")
        if (version != null) append("\"schemaVersion\":$version,")
        if (duration != null) append("\"audio\":{\"durationSeconds\":$duration},")
        val summary = listOfNotNull(bpm?.let { "\"displayBpm\":$it" }, meter?.let { "\"meter\":{\"numerator\":$it}" })
        append("\"summary\":{${summary.joinToString(",")}},")
        append("\"beats\":[$rows]}")
    }.encodeToByteArray()

    /** `count` rows every 0.5 s from `first` seconds, a downbeat where the index is in `downs`. */
    private fun rows(count: Int, first: Double = 1.5, downs: Set<Int> = setOf(0, 4, 8), step: Double = 0.5) =
        (0 until count).joinToString(",") { "[${first + it * step},${if (it in downs) 1 else 0},0.9]" }

    private fun refused(error: BeatFileError, bytes: ByteArray, duration: Double? = null) {
        try {
            BeatFile.read(bytes, duration)
            fail("expected $error")
        } catch (e: BeatFileException) {
            assertEquals(error, e.error)
        }
    }

    @Test
    fun theSharedVectorGivesMillisecondsDownbeatsAndSummary() {
        val r = BeatFile.read(file(rows(9)))
        assertEquals((0 until 9).map { 1500L + it * 500 }, r.grid.beats)
        assertEquals(listOf(0, 4, 8), r.grid.downbeats)
        assertEquals(120.0, r.bpm, 0.0)
        assertEquals(4, r.meter)
        assertEquals("120 bpm · 4/4 · 9 beats", r.summary)
        r.grid.check()
    }

    @Test
    fun aPickupCountsAsTheLastBeatsOfTheBarBeforeTheFirstDownbeat() {
        // downbeats at rows 2 and 6, 4 beats a bar: the file's first two rows are beats 3 and 4 of the bar before
        val a = BeatFile.read(file(rows(10, downs = setOf(2, 6))))
        assertEquals(listOf(2, 6), a.grid.downbeats)
        // downbeats at rows 4 and 8: the first row is itself a bar start (a full bar of pickup)
        val b = BeatFile.read(file(rows(10, downs = setOf(4, 8))))
        assertEquals(listOf(0, 4, 8), b.grid.downbeats)
        // pickup of three beats in 4: the pickup's own first beat is not a bar start, beat 4 of the last bar is
        val c = BeatFile.read(file(rows(8, downs = setOf(3))))
        assertEquals(listOf(3), c.grid.downbeats)
        // a meter of 3 with the first downbeat at row 1: row 0 is beat 3 of the bar before
        val d = BeatFile.read(file(rows(7, downs = setOf(1, 4)), meter = "3"))
        assertEquals(listOf(1, 4), d.grid.downbeats)
    }

    @Test
    fun aFileWithNoDownbeatStartsABarOnItsFirstBeatAndEveryMeterBeatsAfter() {
        val r = BeatFile.read(file(rows(10, downs = emptySet())))
        assertEquals(listOf(0, 4, 8), r.grid.downbeats)
    }

    @Test
    fun beatsAfterTheSongsEndAreTrimmedAndCounted() {
        // 20 rows every 0.5 s from 0.5 s, the song 5 s long: the beats up to 5000 ms stay
        val r = BeatFile.read(file(rows(20, first = 0.5, downs = setOf(0, 4, 8, 12, 16))), durationSeconds = 5.0)
        assertEquals(5000L, r.grid.beats.last())
        assertEquals(10, r.grid.beats.size)
        assertEquals(10, r.trimmed)
        assertEquals(listOf(0, 4, 8), r.grid.downbeats)
        // the file's own length is used when the song's is not known, and the song's own wins when it is
        val own = BeatFile.read(file(rows(20, first = 0.5, downs = setOf(0, 4)), duration = "5"))
        assertEquals(10, own.grid.beats.size)
        assertEquals(20, BeatFile.read(file(rows(20, first = 0.5), duration = "5"), durationSeconds = 100.0).grid.beats.size)
        // a scan does not use the file's own length
        assertEquals(20, BeatFile.read(file(rows(20, first = 0.5), duration = "5"), null, useFileDuration = false).grid.beats.size)
    }

    @Test
    fun anyBadRowRefusesTheWholeFile() {
        refused(BeatFileError.BadRow, file("[-1,0],[1.0,0]"))
        refused(BeatFileError.BadRow, file("[0.5,0],[1.0,0],[0.9,0]"))
        refused(BeatFileError.BadRow, file("[0.5,0],[0.5,0]"))
        // two times that are the same whole millisecond
        refused(BeatFileError.BadRow, file("[0.5,0],[0.5004,0]"))
        refused(BeatFileError.BadRow, file("[0.1,2],[0.6,0]"))
        refused(BeatFileError.BadRow, file("[0.1,true],[0.6,0]"))
        refused(BeatFileError.BadRow, file("[\"0.1\",0],[0.6,0]"))
        refused(BeatFileError.BadRow, file("[null,0],[0.6,0]"))
        refused(BeatFileError.BadRow, file("[0.1],[0.6,0]"))
        refused(BeatFileError.BadRow, file("0.1,0.6"))
        refused(BeatFileError.BadRow, file("[1e999,0],[0.6,0]"))
        refused(BeatFileError.BadRow, file("[0.5,0],[1e9,0]"))
    }

    @Test
    fun aBadMeterOrTempoRefusesTheFile() {
        val ok = rows(6)
        for (meter in listOf("0", "17", "-4", "4.5", "\"4\"", "true", "1e9", "null")) refused(BeatFileError.BadMeter, file(ok, meter = meter))
        for (bpm in listOf("29", "301", "0", "-120", "\"120\"", "true", "1e999", "null")) refused(BeatFileError.BadTempo, file(ok, bpm = bpm))
        BeatFile.read(file(ok, meter = "1"))
        BeatFile.read(file(ok, meter = "16"))
        BeatFile.read(file(ok, bpm = "30"))
        BeatFile.read(file(ok, bpm = "300"))
    }

    @Test
    fun aPresentButWrongShapedSummaryOrMeterRefuses() {
        val ok = rows(6)
        for (summary in listOf("null", "[]", "5", "\"x\"")) {
            refused(BeatFileError.BadMeter, "{\"schemaVersion\":1,\"summary\":$summary,\"beats\":[$ok]}".encodeToByteArray())
        }
        for (meter in listOf("null", "[]", "4", "\"4/4\"")) {
            refused(BeatFileError.BadMeter, "{\"schemaVersion\":1,\"summary\":{\"meter\":$meter},\"beats\":[$ok]}".encodeToByteArray())
        }
        // a meter object without a numerator is the default
        assertEquals(4, BeatFile.read("{\"schemaVersion\":1,\"summary\":{\"meter\":{}},\"beats\":[$ok]}".encodeToByteArray()).meter)
    }

    @Test
    fun aMissingMeterIsFourAndAMissingTempoIsTheMedianGap() {
        val r = BeatFile.read(file("[0.0,1],[0.5,0],[1.0,0],[1.5,0],[2.05,0]", bpm = null, meter = null))
        assertEquals(4, r.meter)
        // gaps 500, 500, 500, 550 -> median 500 -> 120 bpm
        assertEquals(120.0, r.bpm, 0.0)
        // an even number of gaps averages the two in the middle: 500 and 600 -> 550 ms -> 109.09 bpm
        val even = BeatFile.read(file("[0.0,1],[0.5,0],[1.0,0],[1.6,0],[2.2,0]", bpm = null))
        assertEquals(109.09, even.bpm, 0.0)
        // a tempo outside 30-300 from the gaps refuses
        refused(BeatFileError.BadTempo, file("[0.0,1],[0.1,0],[0.2,0]", bpm = null))
    }

    @Test
    fun atLeastTwoBeatsAndAtMostTwentyThousandRows() {
        refused(BeatFileError.NoBeats, file(""))
        refused(BeatFileError.NoBeats, file("[1.0,1]"))
        BeatFile.read(file("[1.0,1],[1.5,0]"))
        BeatFile.read(file(rows(20_000, first = 0.0, step = 0.2)))
        refused(BeatFileError.TooMany, file(rows(20_001, first = 0.0, step = 0.2)))
        // everything after the song's end left out leaves too few
        refused(BeatFileError.NoBeats, file(rows(6, first = 10.0)), duration = 5.0)
    }

    @Test
    fun thingsThatAreNotABeatFileAreNotOne() {
        val bad = listOf(
            "", "not json", "[1,2,3]", "{}", "{\"beats\":5}", "{\"beats\":[]", "\u0000\u0001", "{\"schemaVersion\":2,\"beats\":[[0.5,0],[1,0]]}",
            "{\"schemaVersion\":\"1\",\"beats\":[[0.5,0],[1,0]]}", "{\"chords\":[]}", "[".repeat(100_000),
        )
        for (text in bad) refused(BeatFileError.NotABeatFile, text.encodeToByteArray())
        // not UTF-8
        refused(BeatFileError.NotABeatFile, byteArrayOf(0x7B, 0xFF.toByte(), 0x7D))
        // UTF-8 with a byte-order mark is fine
        val withMark = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + file(rows(4))
        assertEquals(4, BeatFile.read(withMark).grid.beats.size)
        // a file with no schemaVersion is read as version 1
        assertEquals(4, BeatFile.read(file(rows(4), version = null)).grid.beats.size)
    }

    @Test
    fun aFileOverTheSizeCapIsRefusedBeforeItIsRead() {
        refused(BeatFileError.TooBig, ByteArray(BeatFile.MAX_BYTES + 1) { ' '.code.toByte() })
        // at the cap it is read (and here is not a beat file)
        refused(BeatFileError.NotABeatFile, ByteArray(BeatFile.MAX_BYTES) { ' '.code.toByte() })
    }

    @Test
    fun otherKeysAreIgnoredAndConfidenceIsOptional() {
        val text = """{"schemaVersion":1,"vendor":"made up","summary":{"displayBpm":90,"meter":{"numerator":3,"x":1},"other":[1]},"beats":[[0.0,1],[0.6667,0,0.2],[1.3333,0,0.3,"extra"]]}"""
        val r = BeatFile.read(text.encodeToByteArray())
        assertEquals(listOf(0L, 667L, 1333L), r.grid.beats)
        assertEquals(3, r.meter)
        assertEquals(90.0, r.bpm, 0.0)
        assertEquals("90 bpm · 3/4 · 3 beats", r.summary)
    }

    @Test
    fun theTempoKeepsTwoDecimalsAndSixAndTwelveCountInEighths() {
        val r = BeatFile.read(file(rows(6), bpm = "92.456", meter = "6"))
        assertEquals(92.46, r.bpm, 0.0)
        assertEquals("92.5 bpm · 6/8 · 6 beats", r.summary)
        assertEquals("120 bpm · 4/4 · 2 beats", BeatFile.read(file("[0,1],[0.5,0]")).summary)
    }

    @Test
    fun aRecognisedButRefusedFileIsNeverUsedWhenChoosingAndSaysWhy() {
        fun candidate(name: String, bytes: ByteArray, folders: List<String> = emptyList()) = BeatCandidate(folders + name, bytes.size.toLong()) { bytes }
        val good = file(rows(6))
        val broken = file("[1.0,0],[0.5,0]")
        // the usual names first, then any other .json; a file that is another kind of json is passed over silently
        val chords = "{\"chords\":[]}".encodeToByteArray()
        val choice = BeatFileChoice.choose(listOf(candidate("zzz.json", good), candidate("beats.json", good), candidate("chords.json", chords)))
        assertEquals("beats.json", choice.name)
        assertNotNull(choice.result)
        assertTrue(choice.warnings.isEmpty())
        // a broken file warns and the next one is tried
        val second = BeatFileChoice.choose(listOf(candidate("beat.json", broken), candidate("other.json", good)))
        assertEquals("other.json", second.name)
        assertEquals(listOf("beat.json: That beat file has a mistake in it, so none of it was used. The song was added without it."), second.warnings)
        // only a broken one: no beat, the warning stays
        val third = BeatFileChoice.choose(listOf(candidate("beat.json", broken)))
        assertNull(third.result)
        assertEquals(1, third.warnings.size)
        // the top level comes before the stems folder
        val both = BeatFileChoice.choose(listOf(candidate("beats.json", broken, listOf("stems")), candidate("x.json", good)))
        assertEquals("x.json", both.name)
        // over the size cap: not looked at; at most 12 files are looked at
        val big = BeatCandidate(listOf("beats.json"), BeatFile.MAX_BYTES + 1L) { good }
        assertNull(BeatFileChoice.choose(listOf(big)).result)
        val many = (1..12).map { candidate("a$it.json", chords) } + candidate("z.json", good)
        assertNull(BeatFileChoice.choose(many).result)
        assertTrue(BeatFileChoice.isPlace(emptyList()) && BeatFileChoice.isPlace(listOf("Stems")) && !BeatFileChoice.isPlace(listOf("a")) && !BeatFileChoice.isPlace(listOf("stems", "b")))
    }
}
