package com.alkaidlab.sunshine.service

import org.junit.Assert.*
import org.junit.Test

class UsbDapProbeTest {
    @Test fun parsesOnlyACompletePrintableInfoReply() {
        assertEquals("2.1", UsbDapProbe.parseInfo(byteArrayOf(0, 4, 50, 46, 49, 0), 6))
        assertNull(UsbDapProbe.parseInfo(byteArrayOf(0, 4, 50, 46, 49, 0), 5))
        assertNull(UsbDapProbe.parseInfo(byteArrayOf(1, 1, 50), 3))
        assertNull(UsbDapProbe.parseInfo(byteArrayOf(0, 1, 31), 3))
    }
}
