package dev.jssoriao.worshiphub.kit
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
/** The offline rules shared with the iOS app (vectors of its SessionLease, StartPlan and OfflineSwitch tests). */
class OfflineRulesTest {
    private val t0 = 1_800_000_000_000L
    private val day = 86_400_000L
    private val hour = 3_600_000L
    private fun account(expires: Long? = null) = Account("user_1", "Ann", "ann@example.com", "org_a", expires)
    @Test
    fun theLeaseLastsFourteenDays() {
        val lease = SessionLease(t0)
        assertTrue(lease.allowsChurches(t0))
        assertTrue(lease.allowsChurches(t0 + 13 * day + 23 * hour))
        assertFalse(lease.allowsChurches(t0 + 14 * day))
        assertFalse(lease.allowsChurches(t0 + 30 * day))
    }
    @Test
    fun theLeaseNeverOutlivesTheSession() {
        val lease = SessionLease(t0, expiresAt = t0 + 3 * day)
        assertTrue(lease.allowsChurches(t0 + 2 * day))
        assertFalse(lease.allowsChurches(t0 + 3 * day))
        assertFalse(lease.allowsChurches(t0 + 5 * day))
    }
    @Test
    fun aClockSetBackMoreThanADayCountsAsExpired() {
        val lease = SessionLease(t0)
        // a correction of a few hours is not an attack
        assertTrue(lease.allowsChurches(t0 - hour))
        assertFalse(lease.allowsChurches(t0 - 2 * day))
    }
    @Test
    fun aConfirmationRenewsTheLeaseAndKeepsTheSessionsEnd() {
        val lease = SessionLease.confirmed(account(expires = t0 + 40 * day), now = t0 + 10 * day)
        assertEquals(t0 + 10 * day, lease.confirmedAt)
        assertEquals(t0 + 40 * day, lease.expiresAt)
        assertTrue(lease.allowsChurches(t0 + 23 * day))
        assertFalse(lease.allowsChurches(t0 + 24 * day))
        assertNull(SessionLease.confirmed(account(), now = t0).expiresAt)
    }
    @Test
    fun aLeaseFromAnOlderBuildStartsWhenTheAccountWasSaved() {
        assertNull(SessionLease.migrated(null, account()))
        assertNull(SessionLease.migrated(t0, null))
        val threeDays = SessionLease.migrated(t0, account())!!
        assertTrue(threeDays.allowsChurches(t0 + 3 * day))
        assertFalse(threeDays.allowsChurches(t0 + 15 * day))
    }
    @Test
    fun theStartDecides() {
        fun decide(saved: Boolean, lease: Boolean, outcome: StartPlan.Outcome) = StartPlan.decide(saved, lease, outcome)
        assertEquals(StartPlan.ShowChurch, decide(true, true, StartPlan.Outcome.Confirmed(hasChurch = true)))
        assertEquals(StartPlan.Picker, decide(false, true, StartPlan.Outcome.Confirmed(hasChurch = false)))
        assertEquals(StartPlan.SignOut, decide(true, true, StartPlan.Outcome.Ended))
        assertEquals(StartPlan.ShowSavedChurch, decide(true, true, StartPlan.Outcome.Unreachable))
        assertEquals(StartPlan.ShowDevice, decide(false, true, StartPlan.Outcome.Unreachable))
        assertEquals(StartPlan.Lapse, decide(true, false, StartPlan.Outcome.Unreachable))
        assertEquals(StartPlan.Lapse, decide(false, false, StartPlan.Outcome.Unreachable))
        // a server that answered always wins over the lease
        assertEquals(StartPlan.ShowChurch, decide(true, false, StartPlan.Outcome.Confirmed(hasChurch = true)))
    }
    @Test
    fun anOfflineSwitchFollowsWhatIsSaved() {
        val offline = ApiError.Offline
        assertEquals(OfflineSwitch.SwitchLocally, OfflineSwitch.plan("B", hasSavedSongs = true, leaseAllows = true, error = offline))
        assertEquals(
            OfflineSwitch.Refuse("Nothing saved for B yet. Connect once to open it."),
            OfflineSwitch.plan("B", hasSavedSongs = false, leaseAllows = true, error = ApiError.Unreachable),
        )
        assertEquals(OfflineSwitch.Lapse, OfflineSwitch.plan("B", hasSavedSongs = true, leaseAllows = false, error = offline))
        assertEquals(OfflineSwitch.Propagate, OfflineSwitch.plan("B", hasSavedSongs = true, leaseAllows = true, error = ApiError.NotInChurch))
        assertEquals(OfflineSwitch.Propagate, OfflineSwitch.plan("B", hasSavedSongs = true, leaseAllows = true, error = ApiError.SignedOut))
        assertEquals(OfflineSwitch.Propagate, OfflineSwitch.plan("B", hasSavedSongs = true, leaseAllows = true, error = ApiError.Refused("x")))
    }
    @Test
    fun returningToTheChurchOnTheAccountNeedsItsSavedList() {
        assertNull(OfflineSwitch.returnRefusal("A", hasSavedSongs = true, offline = true))
        assertNull(OfflineSwitch.returnRefusal("A", hasSavedSongs = false, offline = false))
        assertEquals("Nothing saved for A yet. Connect once to open it.", OfflineSwitch.returnRefusal("A", hasSavedSongs = false, offline = true))
    }
    @Test
    fun removalIsNamedByTheServersAnswerOnly() {
        assertTrue(OfflineSwitch.wasRemoved(ApiError.NotInChurch))
        assertFalse(OfflineSwitch.wasRemoved(ApiError.Offline))
        assertFalse(OfflineSwitch.wasRemoved(ApiError.SignedOut))
    }
    @Test
    fun unreachableMeansNoUsableAnswer() {
        val unreachable = listOf(
            ApiError.Offline, ApiError.Unreachable, ApiError.ChurchNotSynced, IOException("x"), SocketTimeoutException(), UnknownHostException(),
            SSLException("x"), SerializationException("x"),
        )
        unreachable.forEach { assertTrue("$it", it.isUnreachable) }
        val notUnreachable = listOf(ApiError.SignedOut, ApiError.NotInChurch, ApiError.NoActiveChurch, ApiError.WrongCode, ApiError.TooManyTries, ApiError.Refused("x"), ApiError.Unexpected(403), IllegalStateException())
        notUnreachable.forEach { assertFalse("$it", it.isUnreachable) }
    }
    @Test
    fun rawErrorsAreNeverShown() {
        assertEquals("You're offline.", SocketTimeoutException("raw text").shownMessage)
        assertEquals("You're offline.", ApiError.Unreachable.shownMessage)
        assertEquals("You're offline.", SerializationException("Unexpected JSON token").shownMessage)
        assertEquals("Something went wrong. Try again.", IllegalStateException("boom").shownMessage)
        assertEquals("Something went wrong. Try again.", ApiError.Unexpected(403).shownMessage)
    }
    @Test
    fun classifyByStatusAndError() {
        assertEquals(SessionVerdict.Ended, SessionVerdict.classify(401, ourJson = true))
        assertEquals(SessionVerdict.Unavailable, SessionVerdict.classify(401, ourJson = false))
        assertEquals(SessionVerdict.Unavailable, SessionVerdict.classify(503, ourJson = true))
        assertEquals(SessionVerdict.Ended, SessionVerdict.classify(ApiError.SignedOut))
        assertEquals(SessionVerdict.Offline, SessionVerdict.classify(SocketTimeoutException()))
        assertEquals(SessionVerdict.Unavailable, SessionVerdict.classify(ApiError.Unreachable))
        assertTrue(SessionVerdict.isJson("application/json; charset=utf-8"))
        assertFalse(SessionVerdict.isJson("text/html"))
        assertFalse(SessionVerdict.isJson(null))
    }
    @Test
    fun aNetworkThatBecomesUsableTriggersOnce() {
        assertTrue(UsableNetwork.becameUsable(wasUsable = false, isUsable = true))
        assertFalse(UsableNetwork.becameUsable(wasUsable = true, isUsable = true))
        assertFalse(UsableNetwork.becameUsable(wasUsable = true, isUsable = false))
        assertFalse(UsableNetwork.becameUsable(wasUsable = false, isUsable = false))
    }
    @Test
    fun removingAChurchDropsOnlyItsSavedAnswers() {
        val root = java.nio.file.Files.createTempDirectory("saved").toFile()
        try {
            val saved = SavedStore(root)
            saved.save("org_a/songs", "[]".toByteArray())
            saved.save("org_a/services", "[]".toByteArray())
            saved.save("org_b/songs", "[]".toByteArray())
            saved.save(SavedStore.fileKey("song_a1", "chart.pro"), "a".toByteArray())
            saved.save(SavedStore.fileKey("song_b1", "chart.pro"), "b".toByteArray())
            saved.save("account", "{}".toByteArray())
            saved.removeChurch("org_a", listOf("song_a1"))
            assertNull(saved.data("org_a/songs"))
            assertNull(saved.data("org_a/services"))
            assertNull(saved.file("song_a1", "chart.pro"))
            assertTrue(saved.data("org_b/songs") != null)
            assertEquals("b", saved.file("song_b1", "chart.pro")!!.decodeToString())
            assertTrue(saved.data("account") != null)
        } finally {
            root.deleteRecursively()
        }
    }
}
class OfflineNoteTest {
    private val now = 1_800_000_000_000L
    private val fmt = { at: Long -> "d$at" }
    @Test
    fun theNoteSaysWhatIsShown() {
        assertNull(OfflineNote.text(offline = false, switchingTo = null, savedAt = now, now = now, format = fmt))
        assertEquals("Offline · showing saved copy", OfflineNote.text(true, null, now - 3_600_000, now, fmt))
        assertEquals("Offline · showing saved copy", OfflineNote.text(true, null, null, now, fmt))
        assertEquals("Offline · showing saved copy from d${now - 2 * 86_400_000}", OfflineNote.text(true, null, now - 2 * 86_400_000, now, fmt))
        assertEquals("Switching to Harbor…", OfflineNote.text(true, "Harbor", now, now, fmt))
        assertEquals("Switching to Harbor…", OfflineNote.text(false, "Harbor", null, now, fmt))
    }

    @Test
    fun leaseRenewsOnlyOnARealServerAnswer() {
        assertTrue(OfflineSwitch.renewsLease(askedServer = true, offlineLanding = false))
        assertFalse(OfflineSwitch.renewsLease(askedServer = false, offlineLanding = false))
        assertFalse(OfflineSwitch.renewsLease(askedServer = true, offlineLanding = true))
    }
}
