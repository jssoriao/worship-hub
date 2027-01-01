package dev.jssoriao.worshiphub.kit

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** The chart journal (replace and remove of a device song's chart): the vectors of the iOS ChartJournalTests. */
class ChartJournalTest {
    private lateinit var dir: File
    private lateinit var root: File
    private val oldChart = "[C]Old made-up line"
    private val newChart = "{key: A}\n[A]New made-up line"

    @Before
    fun start() {
        dir = Files.createTempDirectory("wh-journal").toFile()
        root = File(dir, "library")
    }

    @After
    fun stop() {
        dir.deleteRecursively()
    }

    private fun leftovers(id: String) = File(root, id).list().orEmpty().filter { it in setOf("chart.op", "chart.pro.tmp", "chart.pro.trash", "chart.op.tmp") }

    /** A song with the old chart, then an operation that "crashes" at `step`; a new library on the same folder (the next launch) reads it. */
    private fun crash(step: DeviceLibrary.ChartStep, remove: Boolean): Pair<DeviceLibrary, String> {
        val library = DeviceLibrary(root)
        val id = library.createChartOnly("T", oldChart).id
        library.faults = { if (it == step) throw DeviceLibrary.SimulatedCrash() }
        runCatching { if (remove) library.removeChart(id) else library.importChart(id, newChart) }
        return DeviceLibrary(root) to id
    }

    @Test
    fun replaceCrashAtEveryBoundaryLeavesTheOldOrTheNewChartWithItsKey() {
        val steps = listOf(
            DeviceLibrary.ChartStep.ReplaceTempWritten, DeviceLibrary.ChartStep.ReplaceMarkerWritten,
            DeviceLibrary.ChartStep.ReplaceRenamed, DeviceLibrary.ChartStep.ReplaceMetadataSaved,
        )
        for (step in steps) {
            root.deleteRecursively()
            val (next, id) = crash(step, remove = false)
            val text = next.chart(id)
            val key = next.entry(id)?.key
            if (step == DeviceLibrary.ChartStep.ReplaceTempWritten) {
                assertEquals("$step", oldChart, text)
                assertNull("$step", key)
            } else {
                assertEquals("$step", newChart, text)
                assertEquals("$step", "A", key)
            }
            assertTrue("$step", leftovers(id).isEmpty())
            assertTrue(next.entry(id) != null && next.hasChart(id))
        }
    }

    @Test
    fun removeCrashAtEveryBoundaryLeavesTheChartOrNone() {
        val steps = listOf(DeviceLibrary.ChartStep.RemoveMarkerWritten, DeviceLibrary.ChartStep.RemoveRenamed, DeviceLibrary.ChartStep.RemoveTrashDeleted)
        for (step in steps) {
            root.deleteRecursively()
            val (next, id) = crash(step, remove = true)
            // the marker decided the removal: it is finished, never half done
            assertNull("$step", next.chart(id))
            assertFalse("$step", next.hasChart(id))
            assertTrue("$step", leftovers(id).isEmpty())
        }
    }

    @Test
    fun aFailureThatIsNotACrashStillEndsConsistent() {
        val steps = listOf(
            DeviceLibrary.ChartStep.ReplaceTempWritten, DeviceLibrary.ChartStep.ReplaceMarkerWritten,
            DeviceLibrary.ChartStep.ReplaceRenamed, DeviceLibrary.ChartStep.ReplaceMetadataSaved,
        )
        for (step in steps) {
            root.deleteRecursively()
            val library = DeviceLibrary(root)
            val id = library.createChartOnly("T", oldChart).id
            var done = false
            library.faults = { if (it == step && !done) { done = true; throw IOException("failure") } }
            val outcome = runCatching { library.importChart(id, newChart) }
            val text = library.chart(id)
            val key = library.entry(id)?.key
            // reported as done only when it is done, and the key always agrees with the chart
            if (outcome.isSuccess) {
                assertTrue("$step", step != DeviceLibrary.ChartStep.ReplaceTempWritten && step != DeviceLibrary.ChartStep.ReplaceMarkerWritten)
                assertEquals("$step", newChart, text)
                assertEquals("$step", "A", key)
            } else {
                assertEquals("$step", oldChart, text)
                assertNull("$step", key)
            }
            assertTrue("$step", leftovers(id).isEmpty())
        }
    }

    @Test
    fun strayTempFilesAreDiscardedAndTheOnlyChartIsKept() {
        val library = DeviceLibrary(root)
        val id = library.createChartOnly("T", oldChart).id
        val folder = File(root, id)
        File(folder, "chart.pro.tmp").writeText("half")
        File(folder, "chart.pro.trash").writeText("junk")
        File(folder, "chart.op").writeText("not json")
        assertEquals(oldChart, DeviceLibrary(root).chart(id))
        assertTrue(leftovers(id).isEmpty())
        // a trashed chart with no live one and no marker comes back
        Files.move(File(folder, "chart.pro").toPath(), File(folder, "chart.pro.trash").toPath())
        assertEquals(oldChart, DeviceLibrary(root).chart(id))
    }

    @Test
    fun anUnreadableTempFileNeverReplacesTheChart() {
        val library = DeviceLibrary(root)
        val id = library.createChartOnly("T", oldChart).id
        val folder = File(root, id)
        File(folder, "chart.op").writeText("{\"op\":\"replace\"}")
        File(folder, "chart.pro.tmp").writeBytes(byteArrayOf(0, 1, 2, 0xFF.toByte()))
        assertEquals(oldChart, DeviceLibrary(root).chart(id))
        assertTrue(leftovers(id).isEmpty())
    }

    @Test
    fun removingAChartKeepsTheSongsKeyAndReplacingKeepsAnExistingKey() {
        val library = DeviceLibrary(root)
        val id = library.createChartOnly("T", "{key: G}\n[G]x").id
        library.updateFacts(id, "T", null, "G")
        library.removeChart(id)
        assertNull(library.chart(id))
        assertEquals("G", library.entry(id)?.key)
        library.saveChart(id, newChart)
        // the song already has a key: the chart's own key does not overwrite it
        assertEquals("G", library.entry(id)?.key)
    }

    @Test
    fun aBlankTextRemovesThroughTheJournal() {
        val library = DeviceLibrary(root)
        val id = library.createChartOnly("T", oldChart).id
        library.saveChart(id, "  ")
        assertNull(library.chart(id))
        assertTrue(leftovers(id).isEmpty())
    }

    @Test
    fun aFailedRenameOfADeleteLeavesTheSongWhole() {
        val library = DeviceLibrary(root)
        val id = library.createChartOnly("T", oldChart).id
        // `.trash` is a plain file, so the folder cannot be moved into it
        File(root, ".trash").writeText("in the way")
        assertFalse(library.trashSong(id))
        assertNotNull(library.entry(id))
        assertEquals(oldChart, library.chart(id))
    }
    @Test
    fun aRemovalKeepsItsMarkerUntilTheTrashIsReallyDeleted() {
        val library = DeviceLibrary(root)
        val id = library.createChartOnly("T", oldChart).id
        val trash = File(File(root, id), "chart.pro.trash")
        // something that cannot be deleted sits where the removed chart goes (a non-empty folder)
        library.faults = {
            if (it == DeviceLibrary.ChartStep.RemoveRenamed) {
                trash.delete()
                trash.mkdirs()
                File(trash, "x").writeText("x")
            }
        }
        assertTrue(runCatching { library.removeChart(id) }.isFailure)
        assertTrue(File(File(root, id), "chart.op").isFile)
        library.faults = null
        // the chart the person removed is not put back, however often the song is read
        assertNull(DeviceLibrary(root).chart(id))
        assertTrue(File(File(root, id), "chart.op").isFile)
        // once the obstacle is gone the next read finishes the removal and clears the marker
        trash.deleteRecursively()
        assertNull(DeviceLibrary(root).chart(id))
        assertTrue(leftovers(id).isEmpty())
    }
}
