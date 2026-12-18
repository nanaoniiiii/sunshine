package com.alkaidlab.sunshine.usb

import com.alkaidlab.sunshine.usb.DroidDeckKeyboardRouting.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DroidDeckKeyboardRoutingTest {
    @Test fun bothCommandKeysGoToGuestWhileDedicatedHomeDoesNot() {
        val route = DroidDeckKeyboardRouting()
        for (key in listOf(125, 126)) {
            assertEquals(Route.GUEST, route.edge(key, 1))
            assertNull(route.edge(key, 2))
            assertEquals(Route.GUEST, route.edge(key, 0))
        }
        for (key in listOf(102, 172, 30)) {
            assertEquals(Route.ANDROID, route.edge(key, 1))
            assertEquals(Route.ANDROID, route.edge(key, 0))
        }
    }

    @Test fun chordRemainsGuestOwnedWhenCommandIsReleasedFirst() {
        val route = DroidDeckKeyboardRouting()
        assertEquals(Route.GUEST, route.edge(125, 1))
        assertEquals(Route.GUEST, route.edge(46, 1))
        assertEquals(Route.GUEST, route.edge(125, 0))
        assertEquals(Route.GUEST, route.edge(46, 0))
        assertEquals(Route.ANDROID, route.edge(30, 1))
    }

    @Test fun existingPressAndRepeatStayOnOriginalRouteAndDrainInReverse() {
        val route = DroidDeckKeyboardRouting()
        route.edge(42, 1)
        route.edge(125, 1)
        route.edge(46, 1)
        assertEquals(Route.ANDROID, route.edge(42, 2))
        assertNull(route.edge(46, 1))
        assertEquals(listOf(46 to Route.GUEST, 125 to Route.GUEST, 42 to Route.ANDROID), route.drain())
        assertNull(route.edge(46, 0))
    }
}
