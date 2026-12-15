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
    @Test fun deniesVendorAndNestedTransportCommands() {
        assertTrue(UsbDapProbe.validCommand(byteArrayOf(0, 4)))
        assertTrue(UsbDapProbe.validCommand(byteArrayOf(0x05, 0, 1, 2)))
        assertFalse(UsbDapProbe.validCommand(byteArrayOf()))
        assertFalse(UsbDapProbe.validCommand(byteArrayOf(0x7f, 1, 0)))
        assertFalse(UsbDapProbe.validCommand(byteArrayOf(0x80.toByte())))
        assertFalse(UsbDapProbe.validCommand(ByteArray(1025)))
    }

    @Test fun normalizesUsbDescriptorIdsWithoutMatchingOtherDebugProbes() {
        assertTrue(UsbDapProbe.matchesId(0xfaed, 0x4874))
        assertTrue(UsbDapProbe.matchesId(0xfaed.toShort().toInt(), 0x4874))
        assertFalse(UsbDapProbe.matchesId(0x303a, 0x1001))
        assertFalse(UsbDapProbe.matchesId(0xfaed, 0x4875))
    }
}
