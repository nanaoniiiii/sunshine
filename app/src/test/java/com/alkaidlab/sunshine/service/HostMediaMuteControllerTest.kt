package com.alkaidlab.sunshine.service

import org.junit.Assert.*
import org.junit.Test

class HostMediaMuteControllerTest {
    private class Port : HostMediaMutePort {
        var state: HostMediaSnapshot? = HostMediaSnapshot(3, "speaker", false, 10, true, 1_000L)
        var lease: HostMediaMuteLease? = null
        var saveSucceeds = true
        var muteSucceeds = true
        var afterSave: (() -> Unit)? = null
        val writes = mutableListOf<Boolean>()
        override fun snapshot() = state
        override fun load() = lease
        override fun save(lease: HostMediaMuteLease?): Boolean {
            if (!saveSucceeds) return false
            this.lease = lease
            afterSave?.invoke()
            return true
        }
        override fun setMuted(muted: Boolean): Boolean {
            writes += muted
            if (!muteSucceeds) return false
            state = state?.copy(muted = muted)
            return true
        }
    }

    @Test fun waitsForActualCaptureAndRetainsMuteUntilLastStreamEnds() {
        val p = Port(); val c = HostMediaMuteController(p)
        assertEquals(HostMediaMuteStatus.IDLE, c.update(true, false, false))
        assertEquals(HostMediaMuteStatus.IDLE, c.update(true, true, false))
        assertEquals(HostMediaMuteStatus.MUTED, c.update(true, true, true))
        assertEquals(HostMediaMuteStatus.MUTED, c.update(true, true, true))
        assertEquals(listOf(true), p.writes)
        assertEquals(HostMediaMuteStatus.IDLE, c.update(true, false, false))
        assertEquals(listOf(true, false), p.writes)
        assertEquals(10, p.state!!.volume)
        assertNull(p.lease)
    }

    @Test fun optInDefaultOffNeverTouchesVolume() {
        val p = Port(); val c = HostMediaMuteController(p)
        assertEquals(HostMediaMuteStatus.IDLE, c.update(false, true, true))
        assertTrue(p.writes.isEmpty())
    }

    @Test fun initiallyMutedNeverUnmutesOrRemutesAfterManualChange() {
        val p = Port(); p.state = p.state!!.copy(muted = true)
        val c = HostMediaMuteController(p)
        assertEquals(HostMediaMuteStatus.ALREADY_MUTED, c.update(true, true, true))
        p.state = p.state!!.copy(muted = false)
        assertEquals(HostMediaMuteStatus.ALREADY_MUTED, c.update(true, true, true))
        c.update(true, false, false)
        assertTrue(p.writes.isEmpty())
        assertNull(p.lease)
    }

    @Test fun initialVolumeZeroIsNotOwned() {
        val p = Port(); p.state = p.state!!.copy(volume = 0)
        val c = HostMediaMuteController(p)
        assertEquals(HostMediaMuteStatus.ALREADY_MUTED, c.update(true, true, true))
        c.update(true, false, false)
        assertTrue(p.writes.isEmpty())
    }

    @Test fun detectedManualUnmuteWinsAcrossCaptureRestartAndNewClient() {
        val p = Port(); val c = HostMediaMuteController(p)
        c.update(true, true, true)
        p.state = p.state!!.copy(muted = false, volume = 7)
        assertEquals(HostMediaMuteStatus.USER_OVERRIDE, c.update(true, true, true))
        assertNull(p.lease)
        c.update(true, true, false)
        assertEquals(HostMediaMuteStatus.USER_OVERRIDE, c.update(true, true, true))
        c.update(true, false, false)
        assertEquals(listOf(true), p.writes)
        assertEquals(7, p.state!!.volume)
        c.update(true, true, true)
        assertEquals(listOf(true, true), p.writes)
    }

    @Test fun userUnmuteBetweenPollAndDisconnectIsPreserved() {
        val p = Port(); val c = HostMediaMuteController(p)
        c.update(true, true, true)
        p.state = p.state!!.copy(muted = false, volume = 7)
        assertEquals(HostMediaMuteStatus.USER_OVERRIDE, c.update(true, false, false))
        assertEquals(listOf(true), p.writes)
        assertNull(p.lease)
    }

    @Test fun captureLossOrIndependentDesktopReleasesWithoutForcingLocalVolume() {
        val p = Port(); val c = HostMediaMuteController(p)
        c.update(true, true, true)
        assertEquals(HostMediaMuteStatus.IDLE, c.update(true, true, false))
        assertEquals(listOf(true, false), p.writes)
        c.update(true, true, false)
        c.update(true, true, true) // primary capture returns
        assertEquals(listOf(true, false, true), p.writes)
    }

    @Test fun disablingDuringStreamRestoresAndCanBeExplicitlyReenabled() {
        val p = Port(); val c = HostMediaMuteController(p)
        c.update(true, true, true)
        assertEquals(HostMediaMuteStatus.IDLE, c.update(false, true, true))
        assertEquals(listOf(true, false), p.writes)
        c.update(true, true, true)
        assertEquals(listOf(true, false, true), p.writes)
    }

    @Test fun differentRouteIsNeverChangedOnFinish() {
        val p = Port(); val c = HostMediaMuteController(p)
        c.update(true, true, true)
        p.state = p.state!!.copy(route = "headphones", volume = 3)
        assertEquals(HostMediaMuteStatus.ROUTE_CHANGED, c.update(true, false, false))
        assertEquals(listOf(true), p.writes)
        assertNull(p.lease)
        assertEquals(3, p.state!!.volume)
    }

    @Test fun changedRouteSuppressesRestOfGroupEvenIfOriginalRouteReturns() {
        val p = Port(); val c = HostMediaMuteController(p)
        c.update(true, true, true)
        p.state = p.state!!.copy(route = "headphones")
        assertEquals(HostMediaMuteStatus.ROUTE_CHANGED, c.update(true, true, true))
        p.state = p.state!!.copy(route = "speaker", muted = false)
        assertEquals(HostMediaMuteStatus.ROUTE_CHANGED, c.update(true, true, true))
        assertEquals(listOf(true), p.writes)
        assertNull(p.lease)
    }

    @Test fun abruptHostDeathRecoversSameBootAndRouteOnly() {
        val p = Port()
        HostMediaMuteController(p).update(true, true, true)
        assertEquals(HostMediaMuteStatus.IDLE, HostMediaMuteController(p).recover())
        assertEquals(listOf(true, false), p.writes)
        assertNull(p.lease)
    }

    @Test fun abruptHostDeathDoesNotUnmuteARebootOrChangedRoute() {
        val p = Port()
        HostMediaMuteController(p).update(true, true, true)
        p.state = p.state!!.copy(boot = 4)
        assertEquals(HostMediaMuteStatus.IDLE, HostMediaMuteController(p).recover())
        assertEquals(listOf(true), p.writes)
        assertNull(p.lease)
        val q = Port()
        HostMediaMuteController(q).update(true, true, true)
        q.state = q.state!!.copy(route = "headphones")
        assertEquals(HostMediaMuteStatus.ROUTE_CHANGED, HostMediaMuteController(q).recover())
        assertEquals(listOf(true), q.writes)
        assertNull(q.lease)
    }

    @Test fun journalWriteFailureNeverChangesSystem() {
        val p = Port(); p.saveSucceeds = false
        val c = HostMediaMuteController(p)
        assertEquals(HostMediaMuteStatus.UNAVAILABLE, c.update(true, true, true))
        assertTrue(p.writes.isEmpty())
    }

    @Test fun fixedVolumeAndUnavailableRouteAreNotChanged() {
        val p = Port(); p.state = p.state!!.copy(adjustable = false)
        assertEquals(HostMediaMuteStatus.UNAVAILABLE, HostMediaMuteController(p).update(true, true, true))
        assertTrue(p.writes.isEmpty())
        val q = Port(); q.state = null
        assertEquals(HostMediaMuteStatus.UNAVAILABLE, HostMediaMuteController(q).update(true, true, true))
        assertTrue(q.writes.isEmpty())
    }

    @Test fun muteNotAppliedIsNotOwned() {
        val p = Port(); p.muteSucceeds = false
        val c = HostMediaMuteController(p)
        assertEquals(HostMediaMuteStatus.UNAVAILABLE, c.update(true, true, true))
        assertNull(p.lease)
        c.update(true, false, false)
        assertEquals(listOf(true), p.writes)
    }

    @Test fun releaseFailureCannotLeaveMarkerThatMightUnmuteLaterUserMute() {
        val p = Port(); val c = HostMediaMuteController(p)
        c.update(true, true, true)
        p.muteSucceeds = false
        assertEquals(HostMediaMuteStatus.RESTORE_FAILED, c.update(false, false, false))
        assertNull(p.lease)
        p.muteSucceeds = true
        assertEquals(HostMediaMuteStatus.IDLE, HostMediaMuteController(p).recover())
        assertEquals(listOf(true, false), p.writes)
    }
    @Test fun heartbeatKeepsLongSessionRecoverableButOldJournalCannotUnmuteUser() {
        val p = Port(); val c = HostMediaMuteController(p)
        c.update(true, true, true)
        p.state = p.state!!.copy(now = 120_000L)
        c.update(true, true, true)
        assertEquals(120_000L, p.lease!!.seenAt)
        p.state = p.state!!.copy(now = 121_000L)
        assertEquals(HostMediaMuteStatus.IDLE, HostMediaMuteController(p).recover())
        assertEquals(listOf(true, false), p.writes)

        val q = Port()
        HostMediaMuteController(q).update(true, true, true)
        q.state = q.state!!.copy(now = 180_000L)
        assertEquals(HostMediaMuteStatus.RESTORE_FAILED, HostMediaMuteController(q).recover())
        assertEquals(listOf(true), q.writes)
        assertNull(q.lease)
    }

    @Test fun disownedJournalAfterManualUnmuteCannotUnmuteIfClearInitiallyFails() {
        val p = Port(); val c = HostMediaMuteController(p)
        c.update(true, true, true)
        p.saveSucceeds = false
        p.state = p.state!!.copy(muted = false)
        assertEquals(HostMediaMuteStatus.RESTORE_FAILED, c.update(true, true, true))
        p.state = p.state!!.copy(muted = true)
        p.saveSucceeds = true
        assertEquals(HostMediaMuteStatus.IDLE, c.update(true, false, false))
        assertEquals(listOf(true), p.writes)
        assertNull(p.lease)
    }

    @Test fun routeChangesWhileSavingLeaseSkipMute() {
        val p = Port()
        p.afterSave = { p.state = p.state!!.copy(route = "headphones") }
        val c = HostMediaMuteController(p)
        assertEquals(HostMediaMuteStatus.ROUTE_CHANGED, c.update(true, true, true))
        assertTrue(p.writes.isEmpty())
        assertNull(p.lease)
    }

    @Test fun routeChangesWhileClearingLeaseSkipUnmute() {
        val p = Port(); val c = HostMediaMuteController(p)
        c.update(true, true, true)
        p.afterSave = { p.state = p.state!!.copy(route = "headphones") }
        assertEquals(HostMediaMuteStatus.ROUTE_CHANGED, c.update(false, false, false))
        assertEquals(listOf(true), p.writes)
        assertNull(p.lease)
    }

}
