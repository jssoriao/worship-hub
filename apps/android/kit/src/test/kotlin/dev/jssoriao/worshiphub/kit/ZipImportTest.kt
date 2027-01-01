package dev.jssoriao.worshiphub.kit

import dev.jssoriao.worshiphub.kit.ZipBuilder.Entry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Zips built in memory and byte by byte, including hostile ones: nothing in a zip is trusted, and a refused one leaves no folder. */
class ZipImportTest {
    private lateinit var dir: File
    private lateinit var library: DeviceLibrary

    @Before
    fun start() {
        dir = Files.createTempDirectory("wh-zip").toFile()
        library = DeviceLibrary(File(dir, "library"))
    }

    @After
    fun stop() {
        dir.deleteRecursively()
    }

    @Test
    fun aCopyStopsAtTheZipCapWhileCopying() {
        val data = ByteArray(5_000_000) { 1 }
        val target = File(dir, "incoming/x.zip")
        val limits = ImportRules.Limits(maxZipBytes = 2_500_000, freeSpace = { Long.MAX_VALUE })
        var read = 0L
        val source = object : java.io.InputStream() {
            val inner = data.inputStream()
            override fun read() = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int) = inner.read(b, off, len).also { if (it > 0) read += it }
        }
        try {
            library.copyBounded({ source }, target, limits)
            fail("should refuse")
        } catch (e: ApiError.Refused) {
            assertEquals(unreadable, e.message)
        }
        assertFalse(target.exists())
        assertTrue("read $read", read < 5_000_000)
        // exactly the cap still copies
        assertEquals(2_500_000L, library.copyBounded({ data.copyOf(2_500_000).inputStream() }, target, limits))
    }
    private fun audio(name: String, extra: String = "") = (Audio.head(name) + extra).toByteArray(Charsets.ISO_8859_1)

    /** a zip made by the JDK (deflated entries with data descriptors) */
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun limits(maxStems: Int = 64, maxFile: Long = 1L shl 30, maxTotal: Long = 1L shl 30, maxEntries: Int = 5000, free: Long = 1L shl 40, margin: Long = 0) =
        ImportRules.Limits(maxStems, maxFile, maxTotal, maxEntries, margin) { free }

    private fun import(bytes: ByteArray, limits: ImportRules.Limits = limits()) = library.importZip({ bytes.inputStream() }, "Zip Song", limits)

    private fun refused(bytes: ByteArray, limits: ImportRules.Limits = limits(), message: String? = null) {
        try {
            import(bytes, limits)
            fail("expected a refusal")
        } catch (e: ApiError.Refused) {
            if (message != null) assertEquals(message, e.message)
        }
        // nothing is left: no song, no half folder, no staged copy
        assertTrue(library.list().isEmpty())
        assertTrue(library.broken().isEmpty())
        assertTrue(File(dir, "library").listFiles().orEmpty().none { it.name != DeviceLibrary.STAGING })
        assertTrue(File(dir, "library/${DeviceLibrary.STAGING}").listFiles().orEmpty().isEmpty())
    }

    private val unreadable = "This zip can't be read."

    @Test
    fun `the copy of the zip and its inflated bytes share one total`() {
        val bytes = zip("a.mp3" to audio("a.mp3", "x".repeat(4000)))
        // each phase alone fits under the total; both together do not
        val total = bytes.size.toLong() + 3000
        assertTrue(total > bytes.size && total < bytes.size + 4000)
        refused(bytes, limits(maxTotal = total))
        import(bytes, limits(maxTotal = 1L shl 30))
    }
    @Test
    fun `a zip file over the compressed cap is refused`() {
        val bytes = zip("a.mp3" to audio("a.mp3", "x".repeat(400)))
        refused(bytes, limits().copy(maxZipBytes = bytes.size - 1L), unreadable)
        import(bytes, limits().copy(maxZipBytes = bytes.size.toLong()))
    }

    @Test
    fun importsStemsAtTheTopWithGeneratedNames() {
        val e = import(zip("Bass.mp3" to audio("a.mp3"), "Lead_Vocals.wav" to audio("a.wav")))
        assertEquals("Zip Song", e.title)
        assertEquals(listOf("01.mp3", "02.wav"), e.stems.map { it.file })
        val stems = library.audio(e.id)!!.stems
        assertEquals(listOf("Lead Vocals", "Bass"), stems.map { it.name })
        assertTrue(stems.all { it.group == "" && !it.mix })
        assertEquals(audio("a.mp3").toList(), library.fileOf(e.id, stems.first { it.name == "Bass" }).readBytes().toList())
    }

    @Test
    fun aWrapperFolderIsRemovedAndTheFirstFolderIsTheGroup() {
        val e = import(
            zip(
                "My Song/Bass.mp3" to audio("a.mp3"),
                "My Song/guitar/guitar.mp3" to audio("a.mp3"),
                "My Song/guitar/Acoustic.m4a" to audio("a.m4a"),
            ),
        )
        val stems = library.audio(e.id)!!.stems
        assertTrue(stems.first { it.name == "guitar" }.mix)
        assertEquals("guitar", stems.first { it.name == "Acoustic" }.group)
        assertEquals("", stems.first { it.name == "Bass" }.group)
        assertTrue(File(dir, "library/${e.id}/stems").listFiles()!!.all { it.isFile })
    }

    @Test
    fun deeperFoldersStillGroupByTheFirstLevel() {
        val e = import(zip("Band/Guitars/Electric/Lead.mp3" to audio("a.mp3"), "Band/Bass.mp3" to audio("a.mp3"), "Drums.mp3" to audio("a.mp3")))
        assertEquals("Band", e.stems.first { it.name == "Lead" }.group)
        assertEquals("Band", e.stems.first { it.name == "Bass" }.group)
    }

    @Test
    fun aTopLevelChartBecomesTheChartAndABadOneIsIgnored() {
        val e = import(zip("Song/Bass.mp3" to audio("a.mp3"), "Song/Song.pro" to "{title: X}\r\n[G]Hi".toByteArray(), "Song/notes.txt" to "x".toByteArray()))
        assertEquals("{title: X}\n[G]Hi", library.chart(e.id))
        val bad = import(zip("Bass.mp3" to audio("a.mp3"), "chart.pro" to "a\u0000b".toByteArray()))
        assertNull(library.chart(bad.id))
    }

    @Test
    fun aZipChartWithAKeyGivesTheSongItsKey() {
        val keyed = import(zip("Bass.mp3" to audio("a.mp3"), "chart.pro" to "{key: Bb}\n[Bb]Hi".toByteArray()))
        assertEquals("Bb", library.entry(keyed.id)?.key)
        val plain = import(zip("Bass.mp3" to audio("a.mp3"), "chart.pro" to "[G]Hi".toByteArray()))
        assertNull(library.entry(plain.id)?.key)
    }
    private val beatText = "{\"schemaVersion\":1,\"summary\":{\"displayBpm\":120,\"meter\":{\"numerator\":4}},\"beats\":[[0.5,1],[1.0,0],[1.5,0],[2.0,0],[2.5,1]]}"

    @Test
    fun aBeatFileAtTheTopLevelOrInStemsIsTakenAndGivesTheSongItsBeats() {
        val top = import(zip("Song/Bass.mp3" to audio("a.mp3"), "Song/beats.json" to beatText.toByteArray(), "Song/notes.txt" to "x".toByteArray()))
        val entry = library.entry(top.id)!!
        assertEquals(listOf(500L, 1000, 1500, 2000, 2500), entry.beats)
        assertEquals(listOf(0, 4), entry.downbeats)
        assertEquals(120.0, entry.bpm!!, 0.0)
        assertEquals(4, entry.meter)
        // in a top-level stems folder, under any name (it is told apart by what it holds), and with the audio beside it
        val inStems = import(zip("stems/Bass.mp3" to audio("a.mp3"), "stems/Whatever.JSON" to beatText.toByteArray()))
        assertEquals(5, library.entry(inStems.id)!!.beats!!.size)
        assertTrue(library.audio(inStems.id)!!.beats.isNotEmpty())
        // never treated as audio: the only stem is the mp3
        assertEquals(1, library.entry(inStems.id)!!.stems.size)
    }

    @Test
    fun aJsonInAnotherFolderOrThatIsNotABeatFileIsNotUsed() {
        val deep = import(zip("Bass.mp3" to audio("a.mp3"), "extra/beats.json" to beatText.toByteArray()))
        assertNull(library.entry(deep.id)!!.beats)
        assertEquals(1, deep.skipped)
        val other = import(zip("Bass.mp3" to audio("a.mp3"), "chords.json" to "{\"chords\":[]}".toByteArray()))
        assertNull(library.entry(other.id)!!.beats)
        // a refused beat file never stops the import: the song is added without beats
        val broken = import(zip("Bass.mp3" to audio("a.mp3"), "beat.json" to "{\"beats\":[[1,0],[0.5,0]]}".toByteArray()))
        assertNull(library.entry(broken.id)!!.beats)
        assertNull(library.entry(broken.id)!!.bpm)
    }

    @Test
    fun theScanSaysABeatFileWasFoundAndWhyARefusedOneWasNot() {
        val found = File(dir, "a.zip").apply { writeBytes(zip("Song/Bass.mp3" to audio("a.mp3"), "Song/beat_grid.json" to beatText.toByteArray(), "Song/chart.pro" to "[G]Hi".toByteArray())) }
        val summary = library.scanZip(found)
        assertEquals("120 bpm · 4/4 · 5 beats", summary.beat?.summary)
        assertTrue(summary.chart)
        assertEquals(1, summary.stems)
        val refused = File(dir, "b.zip").apply { writeBytes(zip("Bass.mp3" to audio("a.mp3"), "beat.json" to "{\"beats\":[[1,0],[0.5,0]]}".toByteArray())) }
        val second = library.scanZip(refused)
        assertNull(second.beat)
        assertEquals(1, second.warnings.size)
        assertTrue(second.warnings[0].startsWith("beat.json: "))
        assertTrue(second.warnings[0].endsWith("The song was added without it."))
        assertFalse(second.chart)
    }

    @Test
    fun aBeatFileOutsideTheWrapperOrInAnAudioGroupIsNotUsed() {
        // drums is an audio group (not a wrapper) because another .json sits in another folder
        val group = import(zip("drums/a.mp3" to audio("a.mp3"), "drums/beats.json" to beatText.toByteArray(), "other/x.json" to "{}".toByteArray()))
        assertNull(library.entry(group.id)!!.beats)
        assertEquals(listOf("drums"), library.entry(group.id)!!.stems.map { it.group }.distinct())
        // the beat file is not beside the stems
        val apart = import(zip("Song/a.mp3" to audio("a.mp3"), "Other/beats.json" to beatText.toByteArray()))
        assertNull(library.entry(apart.id)!!.beats)
        // scan and extraction agree
        val file = java.io.File.createTempFile("whzip", ".zip").also { it.writeBytes(zip("Song/a.mp3" to audio("a.mp3"), "Other/beats.json" to beatText.toByteArray())) }
        try {
            assertNull(ZipImport.scan(file, ImportRules.Limits()).beat)
        } finally { file.delete() }
    }

    @Test
    fun aBeatFileOverTheCapIsLeftOutAndCounted() {
        val big = ("{\"beats\":[" + "[0.5,0],".repeat(400_000) + "[1,0]]}").toByteArray()
        assertTrue(big.size > dev.jssoriao.worshiphub.music.BeatFile.MAX_BYTES)
        val e = import(zip("Bass.mp3" to audio("a.mp3"), "beats.json" to big))
        assertNull(library.entry(e.id)!!.beats)
        assertEquals(1, e.skipped)
    }

    @Test
    fun macJunkHiddenFilesAndNonAudioAreSkipped() {
        val e = import(
            zip(
                "__MACOSX/._Bass.mp3" to audio("a.mp3"),
                "__MACOSX/x/Bass.mp3" to audio("a.mp3"),
                ".hidden.mp3" to audio("a.mp3"),
                "d/.DS_Store" to ByteArray(3),
                "notes.txt" to "hi".toByteArray(),
                "cover.jpg" to ByteArray(10),
                "Bass.mp3" to audio("a.mp3"),
                "empty/" to ByteArray(0),
            ),
        )
        assertEquals(listOf("01.mp3"), e.stems.map { it.file })
        assertEquals(listOf("Bass"), e.stems.map { it.name })
    }

    @Test
    fun aStoredEntryAndADescriptorEntryAreRead() {
        val data = audio("a.mp3", "x".repeat(2000))
        val e = import(ZipBuilder.build(listOf(Entry("a.mp3", data, method = 0, hostByte = 0), Entry("b.mp3", data, descriptor = true, hostByte = 0))).bytes)
        assertEquals(2, e.stems.size)
        assertEquals(data.toList(), File(dir, "library/${e.id}/stems/01.mp3").readBytes().toList())
        assertEquals(data.toList(), File(dir, "library/${e.id}/stems/02.mp3").readBytes().toList())
    }

    @Test
    fun namesThatDifferOnlyInCaseKeepTheFirst() {
        val e = import(zip("a.mp3" to audio("a.mp3", "1"), "A.MP3" to audio("a.mp3", "2")))
        assertEquals(1, e.stems.size)
    }

    @Test
    fun backslashIsASeparator() {
        val e = import(zip("Song\\guitar\\guitar.mp3" to audio("a.mp3"), "Song\\Bass.mp3" to audio("a.mp3")))
        assertEquals("guitar", e.stems.first { it.name == "guitar" }.group)
    }

    @Test
    fun zipSlipAndUnusableNamesAreSkippedAndCounted() {
        val names = listOf("../x.mp3", "a/../../x.mp3", "/abs/x.mp3", "..\\x.mp3", "C:/x.mp3", "C:x.mp3", "a/..", "a\u0000b.mp3", "a\u202Eb.mp3",
            "../notes.txt", "x".repeat(256) + ".mp3", "__MACOSX/y.mp3", ".hidden.mp3", "readme.txt")
        for (name in names) {
            val bytes = ZipBuilder.build(listOf(Entry("Good.mp3", audio("a.mp3"), hostByte = 0), Entry(name, audio("a.mp3"), hostByte = 0))).bytes
            val e = import(bytes)
            assertEquals(name, 1, e.stems.size)
            assertEquals(name, 1, e.skipped)
        }
        assertFalse(File(dir, "x.mp3").exists())
        assertFalse(File(dir, "library/x.mp3").exists())
    }
    @Test
    fun nonAudioBytesWithAnAudioNameAreRefused() {
        refused(zip("Good.mp3" to audio("a.mp3"), "Bad.wav" to "<html>".toByteArray()))
    }

    @Test
    fun tooManyEntriesAndTooManyStemsAreRefused() {
        val many = zip(*(1..6).map { "d$it/" to ByteArray(0) }.toTypedArray(), "a.mp3" to audio("a.mp3"))
        refused(many, limits(maxEntries = 5), "This zip has too many files.")
        refused(zip("a.mp3" to audio("a.mp3"), "b.mp3" to audio("a.mp3"), "c.mp3" to audio("a.mp3")), limits(maxStems = 2))
    }

    @Test
    fun emptyOrAudioFreeZipsHaveNoAudio() {
        refused(zip(), message = DeviceLibrary.NO_AUDIO)
        refused(zip("notes.txt" to "x".toByteArray()), message = DeviceLibrary.NO_AUDIO)
        refused(zip("__MACOSX/a.mp3" to audio("a.mp3")), message = DeviceLibrary.NO_AUDIO)
    }

    @Test
    fun notAZipAtAll() {
        refused("this is not a zip at all".toByteArray(), message = unreadable)
        refused(ByteArray(0), message = unreadable)
    }

    // Hostile fixtures

    private fun good(name: String = "a.mp3", extra: Int = 5000) = Entry(name, audio(name, "x".repeat(extra)), hostByte = 0)

    @Test
    fun aTruncatedCentralDirectoryIsRefused() {
        val z = ZipBuilder.build(listOf(good("a.mp3"), good("b.mp3")))
        // cut ten bytes out of the middle of the directory: its end record no longer sits where the directory ends
        val cut = z.bytes.copyOfRange(0, z.directoryStart + 20) + z.bytes.copyOfRange(z.directoryStart + 30, z.bytes.size)
        refused(cut, message = unreadable)
        // the same, with the end record cut off
        refused(z.bytes.copyOf(z.eocdStart), message = unreadable)
        refused(z.bytes.copyOf(z.bytes.size / 2), message = unreadable)
    }

    @Test
    fun forgedSizesAreRefused() {
        val real = audio("a.mp3", "x".repeat(5000)).size.toLong()
        // the central directory alone disagrees with the local header
        refused(ZipBuilder.build(listOf(Entry("a.mp3", audio("a.mp3", "x".repeat(5000)), hostByte = 0, usize = 10))).bytes, message = unreadable)
        // both agree on a size that is too small: the real data runs past it
        refused(ZipBuilder.build(listOf(Entry("a.mp3", audio("a.mp3", "x".repeat(5000)), hostByte = 0, usize = 10, localUsize = 10))).bytes, message = unreadable)
        // both agree on a size that is too big: the data stops short
        refused(ZipBuilder.build(listOf(Entry("a.mp3", audio("a.mp3", "x".repeat(5000)), hostByte = 0, usize = real + 100, localUsize = real + 100))).bytes, message = unreadable)
        // a compressed size that runs past the directory
        refused(ZipBuilder.build(listOf(Entry("a.mp3", audio("a.mp3", "x".repeat(5000)), hostByte = 0, csize = 1L shl 30))).bytes, message = unreadable)
    }

    @Test
    fun aBadCrcIsRefused() {
        refused(ZipBuilder.build(listOf(Entry("a.mp3", audio("a.mp3", "x".repeat(500)), hostByte = 0, crc = 12345, localCrc = 12345))).bytes, message = unreadable)
        refused(ZipBuilder.build(listOf(Entry("a.mp3", audio("a.mp3", "x".repeat(500)), method = 0, hostByte = 0, crc = 1, localCrc = 1))).bytes, message = unreadable)
    }

    @Test
    fun encryptedEntriesAreRefused() {
        for (flag in listOf(1, 1 shl 6, 1 shl 13)) refused(ZipBuilder.build(listOf(good().let { Entry(it.name, it.data, flags = flag, hostByte = 0) })).bytes, message = unreadable)
    }

    @Test
    fun aSymlinkEntryIsSkippedWhateverItsBytes() {
        val mode = 0xA1FFL shl 16
        val e = import(ZipBuilder.build(listOf(good(), Entry("link.mp3", audio("a.mp3"), hostByte = 3, attributes = mode))).bytes)
        assertEquals(1, e.stems.size)
        assertEquals(1, e.skipped)
        // a plain file mode is fine
        import(ZipBuilder.build(listOf(Entry("a.mp3", audio("a.mp3"), hostByte = 3, attributes = 0x81A4L shl 16))).bytes)
    }

    @Test
    fun overlappingEntriesAreRefused() {
        // two directory entries that start at the same place
        val one = ZipBuilder.build(listOf(good("a.mp3"))).bytes
        val two = ZipBuilder.build(listOf(Entry("a.mp3", audio("a.mp3", "x".repeat(5000)), hostByte = 0), Entry("a.mp3", audio("a.mp3", "x".repeat(5000)), hostByte = 0, offset = 0)))
        refused(two.bytes, message = unreadable)
        assertTrue(one.isNotEmpty())
    }

    @Test
    fun junkAfterTheEndRecordIsRefused() {
        val z = ZipBuilder.build(listOf(good()))
        refused(z.bytes + ByteArray(7), message = unreadable)
        // a comment that is longer than it says
        refused(ZipBuilder.build(listOf(good()), comment = "hi".toByteArray()).bytes + byteArrayOf(0), message = unreadable)
        // and a real comment is fine
        import(ZipBuilder.build(listOf(good()), comment = "made by a tool".toByteArray()).bytes)
    }

    @Test
    fun zip64MultipleDisksAndOtherMethodsAreRefused() {
        val z = ZipBuilder.build(listOf(good()))
        val sentinel = z.bytes.copyOf().also { it[z.eocdStart + 10] = 0xFF.toByte(); it[z.eocdStart + 11] = 0xFF.toByte() }
        refused(sentinel, message = unreadable)
        val disks = z.bytes.copyOf().also { it[z.eocdStart + 4] = 1 }
        refused(disks, message = unreadable)
        refused(ZipBuilder.build(listOf(Entry("a.mp3", audio("a.mp3"), method = 9, hostByte = 0))).bytes, message = unreadable)
    }

    @Test
    fun aFakeEndRecordInsideTheCommentIsIgnored() {
        // a fake end-of-directory record in the comment, claiming 1000 entries
        val fake = byteArrayOf(0x50, 0x4B, 5, 6) + ByteArray(16).also { it[4] = 0xE8.toByte(); it[5] = 3; it[6] = 0xE8.toByte(); it[7] = 3 } + byteArrayOf(0, 0)
        import(ZipBuilder.build(listOf(good()), comment = fake).bytes)
    }

    @Test
    fun aSilentStemWithAHugeRatioIsAccepted() {
        assertEquals(1, import(zip("silence.mp3" to audio("a.mp3", "\u0000".repeat(3_000_000))), limits(maxFile = 4_000_000, maxTotal = 8_000_000)).stems.size)
    }

    @Test
    fun aDescriptorThatDisagreesIsRefused() {
        val data = audio("a.mp3", "x".repeat(3000))
        // the local header claims a CRC the directory does not have
        refused(ZipBuilder.build(listOf(Entry("a.mp3", data, descriptor = true, hostByte = 0, localCrc = 99))).bytes, message = unreadable)
        // sizes in the directory differ from the ones after the data
        refused(ZipBuilder.build(listOf(Entry("a.mp3", data, descriptor = true, hostByte = 0, usize = 5, localUsize = 5))).bytes, message = unreadable)
    }

    @Test
    fun aBombIsStoppedByWhatIsWrittenNotByTheHeader() {
        // one file over the per-file cap, highly compressible
        refused(zip("Big.mp3" to audio("a.mp3", "\u0000".repeat(5000))), limits(maxFile = 1000))
        // a header that says small while the data inflates big
        refused(ZipBuilder.build(listOf(Entry("a.mp3", audio("a.mp3", "x".repeat(5000)), hostByte = 0, usize = 100, localUsize = 100))).bytes, limits(maxFile = 1000), unreadable)
    }

    @Test
    fun junkPlusAudioOverTheTotalIsRefused() {
        val small = limits(maxTotal = 1500)
        // many files that together pass the total
        refused(zip("a.mp3" to audio("a.mp3", "x".repeat(900)), "b.mp3" to audio("a.mp3", "x".repeat(900))), small)
        // a file that is not audio counts too
        refused(zip("a.mp3" to audio("a.mp3"), "junk.bin" to ByteArray(10_000)), small)
        // and so do both together, each under the cap
        refused(zip("a.mp3" to audio("a.mp3", "x".repeat(700)), "junk.bin" to ByteArray(1000)), small)
    }

    @Test
    fun theFreeSpaceIsCheckedWhileCopying() {
        val bytes = zip("a.mp3" to audio("a.mp3", "x".repeat(5000)))
        // the zip itself does not fit
        refused(bytes, limits(free = 100, margin = 0))
        // unknown space refuses
        refused(bytes, limits(free = 0, margin = 0))
        // the margin must stay
        refused(bytes, limits(free = bytes.size + 10L, margin = 1000))
    }

    @Test
    fun aFailedImportDoesNotTouchAnotherSong() {
        val ok = import(zip("a.mp3" to audio("a.mp3")))
        refused2(zip("../x.mp3" to audio("a.mp3")))
        assertEquals(listOf(ok.id), library.list().map { it.id })
        assertTrue(library.audio(ok.id) != null)
    }

    private fun refused2(bytes: ByteArray) {
        try {
            import(bytes)
            fail("expected a refusal")
        } catch (_: ApiError.Refused) {
        }
    }
}
