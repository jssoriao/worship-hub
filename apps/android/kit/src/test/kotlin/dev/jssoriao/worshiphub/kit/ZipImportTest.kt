package dev.jssoriao.worshiphub.kit

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Zips built in memory, including the hostile kinds: nothing in a zip is trusted, and a refused one leaves no folder. */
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

    private fun audio(name: String, extra: String = "") = (Audio.head(name) + extra).toByteArray(Charsets.ISO_8859_1)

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

    private fun import(bytes: ByteArray, limits: ImportRules.Limits = ImportRules.Limits()) =
        library.importZip({ bytes.inputStream() }, "Zip Song", limits)

    private fun refused(bytes: ByteArray, limits: ImportRules.Limits = ImportRules.Limits(), message: String? = null) {
        try {
            import(bytes, limits)
            fail("expected a refusal")
        } catch (e: ApiError.Refused) {
            if (message != null) assertEquals(message, e.message)
        }
        // nothing is left: no song, no half folder
        assertTrue(library.list().isEmpty())
        assertTrue(File(dir, "library").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun importsStemsAtTheTop() {
        val e = import(zip("Bass.mp3" to audio("a.mp3"), "Lead_Vocals.wav" to audio("a.wav")))
        assertEquals("Zip Song", e.title)
        val stems = library.audio(e.id)!!.stems
        assertEquals(listOf("Lead Vocals", "Bass"), stems.map { it.name })
        assertTrue(stems.all { it.group == "" && !it.mix })
        assertEquals(audio("a.mp3").toList(), library.fileOf(e.id, stems.first { it.name == "Bass" }).readBytes().toList())
    }

    @Test
    fun aWrapperFolderIsRemoved() {
        val e = import(
            zip(
                "My Song/Bass.mp3" to audio("a.mp3"),
                "My Song/guitar/guitar.mp3" to audio("a.mp3"),
                "My Song/guitar/Acoustic.m4a" to audio("a.m4a"),
            ),
        )
        val stems = library.audio(e.id)!!.stems
        assertEquals(setOf("Bass.mp3", "guitar/guitar.mp3", "guitar/Acoustic.m4a"), e.stems.map { it.file }.toSet())
        assertTrue(stems.first { it.name == "guitar" }.mix)
        assertEquals("guitar", stems.first { it.name == "Acoustic" }.group)
        assertFalse(File(dir, "library/${e.id}/stems/My Song").exists())
        assertFalse(File(dir, "library/${e.id}/wrapper").exists())
    }

    @Test
    fun aWrapperFolderNamedLikeAFolderInsideIsStillRemoved() {
        val e = import(zip("guitar/guitar/guitar.mp3" to audio("a.mp3"), "guitar/guitar/Acoustic.mp3" to audio("a.mp3")))
        assertEquals(setOf("guitar/guitar.mp3", "guitar/Acoustic.mp3"), e.stems.map { it.file }.toSet())
        assertEquals(audio("a.mp3").toList(), File(dir, "library/${e.id}/stems/guitar/guitar.mp3").readBytes().toList())
    }

    @Test
    fun nestedFoldersBecomeAGroupJoinedByASlash() {
        val e = import(
            zip(
                "Band/Guitars/Electric/Lead.mp3" to audio("a.mp3"),
                "Band/Guitars/Electric/Electric.mp3" to audio("a.mp3"),
                "Band/Bass.mp3" to audio("a.mp3"),
                "Drums.mp3" to audio("a.mp3"),
            ),
        )
        // not every file is under Band/, so nothing is removed
        assertEquals("Band / Guitars / Electric", e.stems.first { it.name == "Lead" }.group)
        assertTrue(e.stems.first { it.name == "Electric" }.mix)
        assertEquals("Band", e.stems.first { it.name == "Bass" }.group)
    }

    @Test
    fun foldersDeeperThanThreeAreSkipped() {
        val e = import(zip("a/b/c/d/Deep.mp3" to audio("a.mp3"), "a/b/c/Ok.mp3" to audio("a.mp3"), "Top.mp3" to audio("a.mp3")))
        assertEquals(setOf("Ok", "Top"), e.stems.map { it.name }.toSet())
        assertFalse(File(dir, "library/${e.id}/stems/a/b/c/d").exists())
        // one wrapper makes room: the same depth below the wrapper is kept
        val w = import(zip("W/a/b/c/Ok.mp3" to audio("a.mp3"), "W/a/b/c/d/Deep.mp3" to audio("a.mp3")))
        assertEquals(listOf("Ok"), w.stems.map { it.name })
        assertEquals("a / b / c", w.stems.single().group)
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
        assertEquals(listOf("Bass.mp3"), e.stems.map { it.file })
    }

    @Test
    fun zipSlipAndUnusableNamesAbortTheWholeImport() {
        val names = listOf("../x.mp3", "a/../../x.mp3", "/abs/x.mp3", "\\x.mp3", "a\\b.mp3", "C:/x.mp3", "C:x.mp3", "a/..", "a\u0000b.mp3", "../notes.txt")
        for (name in names) {
            refused(zip("Good.mp3" to audio("a.mp3"), name to audio("a.mp3")), message = "This zip has a file name that isn't allowed.")
        }
        assertFalse(File(dir, "x.mp3").exists())
        assertFalse(File(dir, "library/x.mp3").exists())
    }

    @Test
    fun aLinkEntryIsOnlyPlainBytesAndFailsTheSignatureCheck() {
        // a "symlink" in a zip is an entry whose bytes are the target path; it is never followed
        refused(zip("link.mp3" to "/etc/passwd".toByteArray()))
        refused(zip("link.mp3" to "../../../etc/passwd".toByteArray()))
    }

    @Test
    fun nonAudioBytesWithAnAudioNameAreRefused() {
        refused(zip("Good.mp3" to audio("a.mp3"), "Bad.wav" to "<html>".toByteArray()))
    }

    @Test
    fun aBombIsStoppedByWhatIsWrittenNotByTheHeader() {
        val small = ImportRules.Limits(maxFileBytes = 1000, maxTotalBytes = 1500)
        // one file over the per-file cap, highly compressible
        refused(zip("Big.mp3" to audio("a.mp3", "\u0000".repeat(5000))), small)
        // many files that together pass the total
        refused(zip("a.mp3" to audio("a.mp3", "x".repeat(900)), "b.mp3" to audio("a.mp3", "x".repeat(900))), small)
        // a bomb that is not audio is stopped too
        refused(zip("a.mp3" to audio("a.mp3"), "junk.bin" to ByteArray(10_000)), small)
    }

    @Test
    fun tooManyEntriesAndTooManyStemsAreRefused() {
        val many = zip(*(1..6).map { "d$it/" to ByteArray(0) }.toTypedArray(), "a.mp3" to audio("a.mp3"))
        refused(many, ImportRules.Limits(maxZipEntries = 5), "This zip has too many files.")
        refused(zip("a.mp3" to audio("a.mp3"), "b.mp3" to audio("a.mp3"), "c.mp3" to audio("a.mp3")), ImportRules.Limits(maxStems = 2))
    }

    @Test
    fun aTruncatedOrBrokenZipIsRefused() {
        val whole = zip("a.mp3" to audio("a.mp3", "x".repeat(5000)), "b.mp3" to audio("a.mp3", "y".repeat(5000)))
        refused(whole.copyOf(whole.size / 2), message = "This zip can't be read.")
        refused("this is not a zip at all".toByteArray())
        refused(ByteArray(0))
    }

    @Test
    fun anEmptyZipOrOneWithoutAudioHasNoAudio() {
        refused(zip(), message = DeviceLibrary.NO_AUDIO)
        refused(zip("notes.txt" to "x".toByteArray()), message = DeviceLibrary.NO_AUDIO)
        refused(zip("__MACOSX/a.mp3" to audio("a.mp3")), message = DeviceLibrary.NO_AUDIO)
    }

    @Test
    fun namesThatDifferOnlyInCaseKeepBoth() {
        val e = import(zip("a.mp3" to audio("a.mp3", "1"), "A.MP3" to audio("a.mp3", "2")))
        assertEquals(listOf("a.mp3", "A 2.MP3"), e.stems.map { it.file })
        assertEquals(2, File(dir, "library/${e.id}/stems").listFiles()!!.size)
    }

    @Test
    fun unsafeCharactersInNamesAreCleaned() {
        val e = import(zip("Lead?*.mp3" to audio("a.mp3")))
        assertEquals(listOf("Lead__.mp3"), e.stems.map { it.file })
    }

    @Test
    fun aFailedImportDoesNotTouchAnotherSong() {
        val ok = import(zip("a.mp3" to audio("a.mp3")))
        try {
            import(zip("../x.mp3" to audio("a.mp3")))
            fail("expected a refusal")
        } catch (_: ApiError.Refused) {
        }
        assertEquals(listOf(ok.id), library.list().map { it.id })
        assertTrue(library.audio(ok.id) != null)
    }
}
