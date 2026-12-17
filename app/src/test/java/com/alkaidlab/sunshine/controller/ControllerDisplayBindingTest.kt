package com.alkaidlab.sunshine.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ControllerDisplayBindingTest {
    @Test fun optOutNeverOverridesExistingRouting() {
        assertNull(ControllerDisplayBinding.target(false, true, false, 19))
        assertNull(ControllerDisplayBinding.target(false, true, true, 19))
    }

    @Test fun onlyAnActiveIndependentDisplayCanBePinned() {
        assertEquals(19, ControllerDisplayBinding.target(true, true, false, 19))
        assertNull(ControllerDisplayBinding.target(true, true, false, 0))
        assertNull(ControllerDisplayBinding.target(true, false, false, 19))
        assertNull(ControllerDisplayBinding.target(true, true, false, -1))
    }

    @Test fun transitionDoesNotSendInputToEitherDisplay() {
        assertEquals(ControllerDisplayBinding.PAUSED, ControllerDisplayBinding.target(true, false, true, 0))
        assertEquals(ControllerDisplayBinding.PAUSED, ControllerDisplayBinding.target(true, true, true, 19))
        assertEquals(ControllerDisplayBinding.PAUSED, ControllerDisplayBinding.target(true, true, true, 0))
    }
}
