package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.usb.UsbAutoGrantPlan
import org.junit.Assert.*
import org.junit.Test

class UsbAutoGrantPlanTest {
    private val dap = UsbAutoGrantPlan.Key("/dev/bus/usb/002/001", 1)
    private val serial = UsbAutoGrantPlan.Key("/dev/bus/usb/002/002", 2)
    private val network = UsbAutoGrantPlan.Key("/dev/bus/usb/002/003", 3)
    private fun device(k: UsbAutoGrantPlan.Key, supported: Boolean, permitted: Boolean, granted: Boolean = false) =
        UsbAutoGrantPlan.Device(k, supported, permitted, granted)

    @Test fun enablingAutomaticallyGrantsOnlyCurrentlyPermittedSupportedAttachments() {
        val list = listOf(device(dap, true, true), device(serial, true, false), device(network, false, true))
        assertEquals(listOf(dap), UsbAutoGrantPlan.grants(true, list))
        assertEquals(emptyList<UsbAutoGrantPlan.Key>(), UsbAutoGrantPlan.grants(false, list))
        assertEquals(emptyList<UsbAutoGrantPlan.Key>(), UsbAutoGrantPlan.grants(true, listOf(device(dap, true, true, true))))
    }

    @Test fun asksOnlyOncePerAttachmentAndOnlyInForeground() {
        val list = listOf(device(dap, true, false), device(serial, true, false), device(network, false, false))
        assertEquals(dap, UsbAutoGrantPlan.nextPermission(true, true, list, emptySet(), null))
        assertNull(UsbAutoGrantPlan.nextPermission(true, false, list, emptySet(), null))
        assertNull(UsbAutoGrantPlan.nextPermission(false, true, list, emptySet(), null))
        assertNull(UsbAutoGrantPlan.nextPermission(true, true, list, emptySet(), dap))
        assertEquals(serial, UsbAutoGrantPlan.nextPermission(true, true, list, setOf(dap), null))
        assertNull(UsbAutoGrantPlan.nextPermission(true, true, list, setOf(dap, serial), null))
        val replacement = UsbAutoGrantPlan.Key("/dev/bus/usb/002/004", 4)
        assertEquals(replacement, UsbAutoGrantPlan.nextPermission(true, true,
            listOf(device(replacement, true, false)), setOf(dap, serial), null))
    }
}