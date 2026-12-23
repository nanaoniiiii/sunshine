package com.alkaidlab.sunshine.controller

import org.junit.Assert.*
import org.junit.Test

class RemotePadRouterTest {
    @Test fun streamingAlwaysTargetsItsDisplay() {
        assertEquals(0, RemotePadRouter.target(false, false, -1))
        assertEquals(21, RemotePadRouter.target(true, false, 21))
        assertEquals(0, RemotePadRouter.target(true, false, 0))
        assertEquals(ControllerDisplayBinding.PAUSED, RemotePadRouter.target(true, true, 21))
        assertEquals(ControllerDisplayBinding.PAUSED, RemotePadRouter.target(true, false, -1))
    }
    @Test fun rawStateSurvivesRegistrationAndIncludesR3AndStartChords() {
        val r = RemotePadRouter()
        val sample = ControllerSample(128 or 16 or 8192, .25f, -.5f, .8f, .9f, .1f, .7f)
        assertTrue(r.update(0, sample))
        assertEquals(sample, r.route(0, 21, 0, true)!!.sample)
        assertNull(r.result(0, 0, 0))
        assertNull(r.route(0, 21, 10, true))
        assertEquals(sample, r.route(0, 21, 32, false)!!.sample)
        assertNotNull(r.result(0, 1, 32))
        assertNull(r.route(0, 21, 33, false))
        assertFalse(r.update(0, ControllerSample()))
        assertEquals(ControllerSample(), r.route(0, 21, 34, true)!!.sample)
    }
    @Test fun neverFallBackFromIndependentDisplayOnBindingFailure() {
        val r = RemotePadRouter(); r.update(0, ControllerSample(4096))
        r.route(0, 21, 0, true); assertNotNull(r.result(0, -1, 0))
        assertNull(r.route(0, 21, 900, true))
        assertFalse(r.route(0, 21, 1000, false)!!.releaseOld)
        assertTrue(r.route(0, ControllerDisplayBinding.PAUSED, 1001, false)!!.releaseOld)
        assertNull(r.route(0, ControllerDisplayBinding.PAUSED, 1002, true))
        assertFalse(r.route(0, 22, 1003, false)!!.releaseOld)
        assertTrue(r.route(0, 0, 1004, false)!!.releaseOld)
    }
    @Test fun reconnectPreservesLatestStateButInvalidatesOldRoutes() {
        val r = RemotePadRouter(); val sample = ControllerSample(4096)
        r.update(1, sample); r.update(2, ControllerSample(8192))
        r.route(1, 21, 0, true); r.result(1, 1, 0)
        r.invalidateRoutes(); assertEquals(sample, r.route(1, 21, 1, false)!!.sample)
        assertTrue(r.remove(1)); assertEquals(listOf(2), r.ids()); r.clear(); assertTrue(r.isEmpty())
    }
}
