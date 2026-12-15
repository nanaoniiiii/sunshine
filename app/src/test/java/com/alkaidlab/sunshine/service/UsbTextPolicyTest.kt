package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.usb.UsbTextPolicy
import org.junit.Assert.*
import org.junit.Test

class UsbTextPolicyTest {
    @Test fun requiresUsbOptInAndLiveCurrentStream() {
        val text = "ABC 中文"
        assertTrue(UsbTextPolicy.mayPaste(true, true, true, text, true))
        assertFalse(UsbTextPolicy.mayPaste(false, true, true, text, true))
        assertFalse(UsbTextPolicy.mayPaste(true, false, true, text, true))
        assertFalse(UsbTextPolicy.mayPaste(true, true, false, text, true))
        assertFalse(UsbTextPolicy.mayPaste(true, true, true, text, false))
    }

    @Test fun boundsUtf8Payload() {
        assertFalse(UsbTextPolicy.mayPaste(true, true, true, "", true))
        assertTrue(UsbTextPolicy.mayPaste(true, true, true, "中".repeat(21845), true))
        assertFalse(UsbTextPolicy.mayPaste(true, true, true, "中".repeat(21846), true))
    }
}
