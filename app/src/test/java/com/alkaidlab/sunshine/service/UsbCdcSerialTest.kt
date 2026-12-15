package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.usb.UsbCdcSerial
import com.alkaidlab.sunshine.usb.UsbPeerSession
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class UsbCdcSerialTest {
    @Test fun claimsControlFirstAndReleasesItLastEvenWithoutLineCoding() {
        val steps = mutableListOf<String>()
        val claims = UsbCdcSerial.Claims(
            claim = { control, force -> steps += "claim:$control:$force"; true },
            release = { control -> steps += "release:$control" },
        )
        assertTrue(claims.acquire())
        claims.release()
        claims.release()
        assertEquals(listOf("claim:true:true", "claim:false:true", "release:false", "release:true"), steps)
    }

    @Test fun failedForcedDataClaimRecoversOnlyForRollback() {
        val steps = mutableListOf<String>()
        val claims = UsbCdcSerial.Claims(
            claim = { control, force -> steps += "claim:$control:$force"; control || !force },
            release = { control -> steps += "release:$control" },
        )
        assertFalse(claims.acquire())
        claims.release()
        assertEquals(listOf("claim:true:true", "claim:false:true", "claim:false:false", "release:false", "release:true"), steps)
    }

    @Test fun failingDataReleaseDoesNotSkipControlRelease() {
        val released = mutableListOf<Boolean>()
        val claims = UsbCdcSerial.Claims(
            claim = { _, _ -> true },
            release = { control -> released += control; check(control) },
        )
        assertTrue(claims.acquire())
        assertTrue(runCatching { claims.release() }.isFailure)
        assertEquals(listOf(false, true), released)
    }

    @Test fun onlyKnownCdcDataInterfacesCanBeDetached() {
        assertEquals(3, UsbCdcSerial.dataInterface(0xfaed, 0x4874))
        assertEquals(1, UsbCdcSerial.dataInterface(0x303a, 0x1001))
        assertNull(UsbCdcSerial.dataInterface(0x303a, 0x1002))
    }

    @Test fun lineCodingIsOptionalExactAndNeverAllowsTouchBaud() {
        val name = "/dev/bus/usb/001/003".toByteArray()
        val identity = ByteBuffer.allocate(6 + name.size).putInt(1003).putShort(name.size.toShort()).put(name).array()
        assertNull(requireNotNull(UsbCdcSerial.parseOpen(identity)).coding)
        val coding = UsbCdcSerial.Coding(115200, 7, 2, 2)
        assertArrayEquals(byteArrayOf(0, 0xc2.toByte(), 1, 0, 2, 2, 7), coding.bytes())
        assertEquals(coding, UsbCdcSerial.parseOpen(identity + coding.bytes())?.coding)
        assertNull(UsbCdcSerial.parseOpen(identity + coding.copy(baud = 1200).bytes()))
        assertNull(UsbCdcSerial.parseOpen(identity + coding.copy(stop = 1).bytes()))
        assertNull(UsbCdcSerial.parseOpen(identity + coding.bytes() + byteArrayOf(0)))
    }

    @Test fun authenticatedSerialRoundTripAndCloseRelease() {
        val closed = CountDownLatch(1)
        var sent = byteArrayOf()
        UsbPeerSession().use { peer ->
            peer.allowSerial { request ->
                assertEquals("/dev/bus/usb/001/003", request.identity.deviceName)
                assertNull(request.coding)
                object : UsbCdcSerial.Channel {
                    override fun valid() = true
                    override fun transfer(read: Boolean, buffer: ByteArray): Int {
                        if (read) sent.copyInto(buffer) else sent = buffer.copyOf()
                        return sent.size
                    }
                    override fun close() { closed.countDown() }
                }
            }
            Socket("127.0.0.1", peer.port).use { socket ->
                socket.soTimeout = 3000
                val output = DataOutputStream(socket.getOutputStream())
                val input = DataInputStream(socket.getInputStream())
                val name = "/dev/bus/usb/001/003".toByteArray()
                val identity = ByteBuffer.allocate(6 + name.size).putInt(1003).putShort(name.size.toShort()).put(name).array()
                output.write(peer.token.toByteArray())
                output.writeByte(9); output.writeInt(identity.size); output.write(identity)
                assertEquals(0, input.readInt())
                output.writeByte(2); output.writeShort(2); output.write(byteArrayOf(42, 7))
                assertEquals(2, input.readInt())
                output.writeByte(1); output.writeShort(10)
                assertEquals(2, input.readInt())
                assertArrayEquals(byteArrayOf(42, 7), ByteArray(2).also(input::readFully))
                output.writeByte(0)
                assertTrue(closed.await(2, TimeUnit.SECONDS))
            }
        }
    }
}
