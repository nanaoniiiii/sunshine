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
    @Test fun mapsDroidDeckEscapeScanCodeAndPreservesRecognizedSpecialKeys() {
        val limit = 350
        val resolve = com.alkaidlab.sunshine.usb.UsbAndroidKeys::resolve
        assertEquals(KeyEvent.KEYCODE_ESCAPE, resolve(KeyEvent.KEYCODE_BACK, 1, 0, limit))
        assertEquals(KeyEvent.KEYCODE_META_LEFT, resolve(0, 125, 0, limit))
        assertEquals(KeyEvent.KEYCODE_NUMPAD_ENTER, resolve(0, 96, 0, limit))
        assertEquals(KeyEvent.KEYCODE_F12, resolve(0, 88, 0, limit))
        assertEquals(KeyEvent.KEYCODE_VOLUME_MUTE, resolve(KeyEvent.KEYCODE_VOLUME_MUTE, 0, 0, limit))
        assertNull(resolve(0, 0, 0, limit))
    }

    @Test fun matchesSignedLinuxUsbVendorIdsToUnsignedAndroidDescriptors() {
        assertTrue(UsbInputPolicy.mayForwardDevice(true, false, 0xa8a5.toShort().toInt(), 0x2255, setOf(0xa8a5 to 0x2255)))
        assertFalse(UsbInputPolicy.mayForwardDevice(true, false, 0xa8a5.toShort().toInt(), 0x2255, setOf(0xa8a5 to 0x2256)))
    }
}
