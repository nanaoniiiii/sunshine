package com.alkaidlab.sunshine.service

import android.view.KeyEvent
import com.alkaidlab.sunshine.usb.EvdevKeys
import com.alkaidlab.sunshine.usb.UsbInputPolicy
import org.junit.Assert.*
import org.junit.Test

class UsbInputPolicyTest {
    @Test fun onlyOptedInFocusedUiMayRouteToDifferentSecondaryDisplay() {
        assertFalse(UsbInputPolicy.mayRoute(false, true, 0, 2))
        assertFalse(UsbInputPolicy.mayRoute(true, false, 0, 2))
        assertFalse(UsbInputPolicy.mayRoute(true, true, 2, 2))
        assertFalse(UsbInputPolicy.mayRoute(true, true, 2, 0))
        assertTrue(UsbInputPolicy.mayRoute(true, true, 0, 2))
    }

    @Test fun requiresAttachedPhysicalUsbIdentityAndMappedKey() {
        val attached = setOf(123 to 456)
        assertTrue(UsbInputPolicy.mayForwardDevice(true, false, 123, 456, attached))
        assertFalse(UsbInputPolicy.mayForwardDevice(true, false, 123, 999, attached))
        assertFalse(UsbInputPolicy.mayForwardDevice(true, true, 123, 456, attached))
        assertFalse(UsbInputPolicy.mayForwardDevice(false, false, 123, 456, attached))
        assertEquals(30, EvdevKeys.fromKeyCode(KeyEvent.KEYCODE_A))
    }
}
