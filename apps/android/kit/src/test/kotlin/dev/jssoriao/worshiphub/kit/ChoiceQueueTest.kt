package dev.jssoriao.worshiphub.kit

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ChoiceQueue, LibraryToken and ScopeTracker claims: the vectors of the iOS LibrarySwitchTests and SerialAndDraftTests. */
class ChoiceQueueTest {
    @Test
    fun switchingAsksOnlyWhenTheOpenSongDoesNotBelongToTheDestination() {
        val a = Library.Church("org_a")
        assertFalse(LibrarySwitch.needsConfirmation(null, Library.Device))
        assertTrue(LibrarySwitch.needsConfirmation(a, Library.Device))
        assertTrue(LibrarySwitch.needsConfirmation(a, Library.Church("org_b")))
        assertFalse(LibrarySwitch.needsConfirmation(a, a))
        assertTrue(LibrarySwitch.needsConfirmation(Library.Device, a))
        assertFalse(LibrarySwitch.needsConfirmation(Library.Device, Library.Device))
        // signing in closes an open device song, so it asks
        assertTrue(LibrarySwitch.needsConfirmation(Library.Device, Library.Church(null)))
    }

    @Test
    fun aSlowAnswerFromChurchAIsNotKeptAfterASwitchToB() {
        val tracker = ScopeTracker()
        val scopeA = tracker.advance("org_a")
        tracker.advance("org_b")
        assertFalse(tracker.isCurrent(scopeA))
        // same church, newer generation (switched away and back): the old answer is dropped
        tracker.advance("org_a")
        assertFalse(tracker.isCurrent(scopeA))
    }

    @Test
    fun aClaimStaysUntilANewerChoiceAndLandsOnlyWhileCurrent() {
        val tracker = ScopeTracker()
        tracker.advance("org_a")
        val first = tracker.claim()
        assertEquals("org_a", tracker.capture().churchId) // the church on screen stays until the choice lands
        val second = tracker.claim()
        assertFalse(tracker.isClaimCurrent(first))
        assertNull(tracker.land(first, "org_b")) // overtaken: nothing changes
        assertEquals("org_a", tracker.capture().churchId)
        assertEquals("org_c", tracker.land(second, "org_c")?.churchId)
        assertEquals("org_c", tracker.capture().churchId)
    }

    /** A -> B (blocked on the network) -> device -> A: B must finish before A's job runs, and B must write nothing. */
    @Test
    fun aChoiceOfTheCurrentChurchRunsAfterAnOvertakenSwitchAndOnlyItWrites() = runTest {
        val queue = ChoiceQueue()
        var token = LibraryToken()
        val log = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        token = token.advanced()
        val b = token
        val current = { token }
        val jobB = launch {
            queue.run(b, current) {
                log += "B starts"
                gate.await()
                log += "B ends"
            }
        }
        testScheduler.runCurrent()
        token = token.advanced() // On This Device
        token = token.advanced() // back to A (cancels the pending B)
        val a = token
        val jobA = launch(start = CoroutineStart.UNDISPATCHED) { queue.run(a, current) { log += "A shows" } }
        testScheduler.runCurrent()
        assertEquals(listOf("B starts"), log) // A waits for B's activation to finish
        gate.complete(Unit)
        jobB.join()
        jobA.join()
        assertEquals(listOf("B starts", "B ends", "A shows"), log)
    }

    @Test
    fun aSwitchStillWaitingWritesNothingOnceTheCurrentChurchIsChosen() = runTest {
        val queue = ChoiceQueue()
        var token = LibraryToken()
        val log = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val current = { token }
        val first = launch { queue.run(token, current) { gate.await() } }
        testScheduler.runCurrent()
        token = token.advanced()
        val c = token
        val second = launch { queue.run(c, current) { log += "current church" } }
        testScheduler.runCurrent()
        token = token.advanced() // a third choice before the second gets its turn
        val c3 = token
        val third = launch { queue.run(c3, current) { log += "third" } }
        testScheduler.runCurrent()
        gate.complete(Unit)
        first.join(); second.join(); third.join()
        assertEquals(listOf("third"), log)
    }

    @Test
    fun onlyTheNewestChoiceWritesWhateverOrderTheTasksStart() = runTest {
        val queue = ChoiceQueue()
        var token = LibraryToken()
        val log = mutableListOf<String>()
        token = token.advanced()
        val first = token // church B
        token = token.advanced()
        val second = token // On This Device, asked a moment later
        val current = { token }
        // the later choice's task happens to be created first
        val b = launch { queue.run(second, current) { log += "device" } }
        val a = launch { queue.run(first, current) { log += "church B" } }
        a.join(); b.join()
        assertEquals(listOf("device"), log)
    }

    private class Sim {
        val queue = ChoiceQueue()
        val log = mutableListOf<String>()
        var token = LibraryToken()
        var screen = "start"
        suspend fun ask(name: String, wait: Long) {
            token = token.advanced()
            val captured = token
            queue.run(captured, { token }) {
                log += "$name start"
                delay(wait)
                if (!token.isCurrent(captured)) return@run
                screen = name
                log += "$name wrote"
            }
        }
    }

    @Test
    fun overlappingSwitchesRunInOrderAndTheNewestEndsLast() = runTest {
        val queue = ChoiceQueue()
        val log = mutableListOf<String>()
        val token = LibraryToken()
        val first = async { queue.run(token, { token }) { log += "B start"; delay(80); log += "B end" } }
        delay(10)
        val second = async { queue.run(token, { token }) { log += "C start"; log += "C end" } }
        first.await(); second.await()
        assertEquals(listOf("B start", "B end", "C start", "C end"), log)
    }

    @Test
    fun churchBChurchCThenTheDeviceShowsOnlyTheDeviceAndWritesNothingOfBOrC() = runTest {
        val sim = Sim()
        val b = launch { sim.ask("B", 80) }
        delay(10)
        val c = launch { sim.ask("C", 10) }
        delay(10)
        // "On This Device": advanced at once, applied at once
        sim.token = sim.token.advanced()
        sim.screen = "device"
        b.join(); c.join()
        assertEquals("device", sim.screen)
        assertFalse(sim.log.contains("B wrote"))
        assertFalse(sim.log.contains("C wrote"))
        // C never even started: it was overtaken while it waited behind B
        assertFalse(sim.log.contains("C start"))
    }

    @Test
    fun aNewerChurchChoiceSkipsAnOlderOneThatHasNotStarted() = runTest {
        val sim = Sim()
        val b = launch { sim.ask("B", 60) }
        delay(10)
        val c = launch { sim.ask("C", 5) }
        b.join(); c.join()
        // B started before C was asked; C then runs after B, and B wrote nothing because C overtook it
        assertEquals(listOf("B start", "C start", "C wrote"), sim.log)
        assertEquals("C", sim.screen)
    }
    @Test
    fun signOutTakesTheTokenAtOnceAndNeedsNoTurnInTheQueue() = runTest {
        val queue = ChoiceQueue()
        val tracker = ScopeTracker()
        val log = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val first = tracker.claim()
        val running = launch { queue.run(LibraryToken(first.generation), tracker::token) { gate.await(); log += "running wrote" } }
        testScheduler.runCurrent()
        val second = tracker.claim()
        val queued = launch { queue.run(LibraryToken(second.generation), tracker::token) { log += "queued switch" } }
        testScheduler.runCurrent()
        // Sign Out: takes the token and clears at once, while the switch still waits on the server
        tracker.claim()
        log += "signed out"
        assertEquals(listOf("signed out"), log)
        gate.complete(Unit)
        running.join(); queued.join()
        // the queued switch never started
        assertFalse(log.contains("queued switch"))
    }
}
