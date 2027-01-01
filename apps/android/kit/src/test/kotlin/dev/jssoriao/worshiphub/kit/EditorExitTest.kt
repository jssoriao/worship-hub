package dev.jssoriao.worshiphub.kit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorExitTest {
    @Test
    fun noEditorOrNothingUnsavedGoesAheadAtOnce() {
        val exit = EditorExit<String>()
        assertTrue(exit.request("back"))
        exit.opened()
        assertTrue(exit.request("back"))
        assertNull(exit.pending)
    }

    @Test
    fun unsavedChangesHoldTheActionUntilTheAnswer() {
        val exit = EditorExit<String>()
        exit.opened()
        exit.changed(true)
        assertFalse(exit.request("switch"))
        assertEquals("switch", exit.pending)
        assertEquals("switch", exit.saved())
        assertNull(exit.pending)
        assertFalse(exit.dirty)
    }

    @Test
    fun dontSaveRunsTheActionAndCancelDropsIt() {
        val exit = EditorExit<String>()
        exit.opened()
        exit.changed(true)
        exit.request("close")
        assertEquals("close", exit.discarded())
        exit.changed(true)
        exit.request("share")
        exit.cancelled()
        assertNull(exit.pending)
        assertTrue(exit.dirty)
        assertFalse(exit.request("again").also { assertEquals("again", exit.pending) })
    }

    @Test
    fun aFailedSaveKeepsTheDraftAndTheAction() {
        val exit = EditorExit<String>()
        exit.opened()
        exit.changed(true)
        exit.request("sign-in")
        // the save failed: the editor calls neither saved() nor discarded()
        assertTrue(exit.dirty)
        assertEquals("sign-in", exit.pending)
    }

    @Test
    fun closingTheEditorForgetsEverything() {
        val exit = EditorExit<String>()
        exit.opened()
        exit.changed(true)
        exit.request("x")
        exit.closed()
        assertFalse(exit.open)
        assertNull(exit.pending)
        assertTrue(exit.request("y"))
    }
}
