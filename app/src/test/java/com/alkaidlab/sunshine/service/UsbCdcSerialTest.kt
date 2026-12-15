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
    @Test fun onlyKnownCdcDataInterfacesCanBeDetached() {
        assertEquals(3, UsbCdcSerial.dataInterface(0xfaed, 0x4874))
        assertEquals(1, UsbCdcSerial.dataInterface(0x303a, 0x1001))
        assertNull(UsbCdcSerial.dataInterface(0x303a, 0x1002))
    }

    @Test fun authenticatedSerialRoundTripAndCloseRelease() {
        val closed = CountDownLatch(1)
        var sent = byteArrayOf()
        UsbPeerSession().use { peer ->
            peer.allowSerial { identity ->
                assertEquals("/dev/bus/usb/001/003", identity.deviceName)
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
