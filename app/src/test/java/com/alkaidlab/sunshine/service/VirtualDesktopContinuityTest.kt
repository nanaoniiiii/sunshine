package com.alkaidlab.sunshine.service

import org.junit.Assert.*
import org.junit.Test

class VirtualDesktopContinuityTest {
    private val independent = VirtualScreenState(active = true, displayId = 3, mode = "desktop", sunshineDesktop = true, retainedDisplayId = 3)

    @Test fun independentSecondaryDoesNotRequirePrimaryProjection() {
        assertTrue(VirtualDesktopContinuity.independentDesktop(independent, true, true))
        assertFalse(VirtualDesktopContinuity.independentDesktop(independent.copy(active = false), true, true))
        assertFalse(VirtualDesktopContinuity.independentDesktop(independent.copy(displayId = 0), true, true))
        assertFalse(VirtualDesktopContinuity.independentDesktop(independent.copy(mode = "screen_off"), true, true))
        assertFalse(VirtualDesktopContinuity.independentDesktop(independent.copy(systemDexMirror = true), true, true))
        assertFalse(VirtualDesktopContinuity.independentDesktop(independent, false, true))
        assertFalse(VirtualDesktopContinuity.independentDesktop(independent, true, false))
    }

    @Test fun queuedCallbackMustTargetCurrentOwnedDisplay() {
        assertTrue(VirtualDesktopContinuity.sameDisplay(independent, independent.copy(width = 1920, busy = true)))
        assertFalse(VirtualDesktopContinuity.sameDisplay(independent, independent.copy(displayId = 4)))
        assertFalse(VirtualDesktopContinuity.sameDisplay(independent, independent.copy(mode = "screen_off")))
        assertFalse(VirtualDesktopContinuity.sameDisplay(independent, VirtualScreenState()))
        assertFalse(VirtualDesktopContinuity.sameDisplay(independent, independent.copy(retainedDisplayId = 4)))
    }

    @Test fun unexpectedIndependentFailureNeverRestoresTheMainScreen() {
        val reason = VirtualDesktopContinuity.ExitReason.DISPLAY_REMOVED
        assertTrue(VirtualDesktopContinuity.unexpectedIndependentLoss(independent, reason))
        assertTrue(VirtualDesktopContinuity.unexpectedIndependentLoss(independent, VirtualDesktopContinuity.ExitReason.DISPLAY_SERVICE_LOST))
        assertFalse(VirtualDesktopContinuity.unexpectedIndependentLoss(independent, VirtualDesktopContinuity.ExitReason.EXPLICIT))
        assertFalse(VirtualDesktopContinuity.unexpectedIndependentLoss(independent, VirtualDesktopContinuity.ExitReason.LAST_STREAM_ENDED))
        assertFalse(VirtualDesktopContinuity.unexpectedIndependentLoss(independent.copy(systemDexMirror = true), reason))
    }

    @Test fun staleLastClientCallbackDoesNotCloseResumedStream() {
        assertTrue(VirtualDesktopContinuity.closeAfterLastStream(0))
        assertFalse(VirtualDesktopContinuity.closeAfterLastStream(1))
        assertFalse(VirtualDesktopContinuity.closeAfterLastStream(2))
    }
}
