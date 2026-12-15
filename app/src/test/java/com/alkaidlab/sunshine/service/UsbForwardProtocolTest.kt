package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.usb.UsbForwardPeer
import com.alkaidlab.sunshine.usb.UsbForwardProtocol
import com.alkaidlab.sunshine.usb.UsbForwardReply
import com.alkaidlab.sunshine.usb.UsbPeerSession
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class UsbForwardProtocolTest {
    @Test fun descriptorUsesExactIdentityAndReturnsOnlyDeviceDescriptor() {
        val identity = request(0x81, 1).dropLast(4).toByteArray()
        val descriptor = ByteArray(18).apply { this[0] = 18; this[1] = 1 }
        assertEquals(UsbForwardProtocol.Identity(1003, "/dev/bus/usb/001/003"),
            UsbForwardProtocol.parseIdentity(identity))
        assertNull(UsbForwardProtocol.parseIdentity(identity + byteArrayOf(0)))
        assertArrayEquals(descriptor, UsbForwardProtocol.deviceDescriptor(descriptor + byteArrayOf(4, 3, 9, 2)))
        assertNull(UsbForwardProtocol.deviceDescriptor(descriptor.copyOf(17)))
        assertNull(UsbForwardProtocol.deviceDescriptor(descriptor.clone().apply { this[1] = 3 }))
        UsbPeerSession().use { session ->
            var granted = false
            session.allowUsb(object : UsbForwardPeer {
                override fun listResponse() = "[]".toByteArray()
                override fun transfer(request: UsbForwardProtocol.Request): UsbForwardReply? = null
                override fun descriptor(identity: UsbForwardProtocol.Identity) = UsbForwardReply(descriptor) { write ->
                    if (!granted) false else { write(); true }
                }
            })
            assertNull(exchange(session, session.token, 8, identity))
            granted = true
            assertNull(exchange(session, "0".repeat(32), 8, identity))
            assertArrayEquals(descriptor, exchange(session, session.token, 8, identity))
        }
    }

    private fun request(endpoint: Int, length: Int, output: ByteArray = byteArrayOf()): ByteArray {
        val name = "/dev/bus/usb/001/003".toByteArray()
        return ByteBuffer.allocate(10 + name.size + output.size)
            .putInt(1003).putShort(name.size.toShort()).put(name).put(3)
            .put(endpoint.toByte()).putShort(length.toShort()).put(output).array()
    }

    @Test fun parsesExactInAndOutAndRejectsControlOrMalformedFrames() {
        val incoming = requireNotNull(UsbForwardProtocol.parse(request(0x81, 4096)))
        assertTrue(incoming.isIn)
        assertEquals("/dev/bus/usb/001/003", incoming.deviceName)
        assertEquals(1003, incoming.deviceId)
        assertEquals(3, incoming.interfaceId)
        assertArrayEquals(byteArrayOf(0, 2, 11, 12),
            UsbForwardProtocol.response(incoming, 2, byteArrayOf(11, 12)))
        val outgoing = requireNotNull(UsbForwardProtocol.parse(request(1, 2, byteArrayOf(7, 9))))
        assertFalse(outgoing.isIn)
        assertArrayEquals(byteArrayOf(7, 9), outgoing.out)
        assertArrayEquals(byteArrayOf(0, 2), UsbForwardProtocol.response(outgoing, 2, outgoing.out))
        assertNull(UsbForwardProtocol.response(outgoing, 3, outgoing.out))
        assertNull(UsbForwardProtocol.parse(request(0x80, 1)))
        assertNull(UsbForwardProtocol.parse(request(0x91, 1)))
        assertNull(UsbForwardProtocol.parse(request(0x81, 4097)))
        assertNull(UsbForwardProtocol.parse(request(0x81, 1, byteArrayOf(1))))
        assertNull(UsbForwardProtocol.parse(request(1, 2, byteArrayOf(1))))
        assertNull(UsbForwardProtocol.parse(request(0x81, 1).apply { this[6] = 0xc3.toByte() }))
    }

    @Test fun excludesProtectedClassesAndDedicatedDapAndRecognizesCdcAcm() {
        fun allowed(vararg classes: Pair<Int, Int>) = UsbForwardProtocol.interfaceAllowed(
            0, classes.map { Triple(it.first, it.second, 0) }, classes.lastIndex,
        )
        assertTrue(allowed(255 to 0))
        assertTrue(allowed(2 to 2, 10 to 0))
        assertTrue(allowed(2 to 2, 255 to 255, 10 to 2))
        assertFalse(allowed(2 to 6, 10 to 2))
        assertFalse(allowed(10 to 0))
        assertFalse(allowed(3 to 1))
        assertFalse(allowed(8 to 6))
        assertFalse(allowed(2 to 6, 255 to 0))
        assertFalse(allowed(0xe0 to 1, 255 to 0))
        assertTrue(UsbForwardProtocol.deviceBlocked(0xfaed, 0x4874, null))
        assertTrue(UsbForwardProtocol.deviceBlocked(0x0b95, 0x1790, null))
        assertFalse(UsbForwardProtocol.deviceBlocked(0x303a, 0x1001, "USB JTAG/serial debug unit"))
    }

    @Test fun loopbackListAndTransferRequireTokenAndEnabledForwarder() {
        UsbPeerSession().use { session ->
            var transfers = 0
            val forwarder = object : UsbForwardPeer {
                override fun listResponse() = "[]".toByteArray()
                override fun transfer(request: UsbForwardProtocol.Request): UsbForwardReply? {
                    transfers++
                    return UsbForwardProtocol.response(request, 1, byteArrayOf(7))?.let { UsbForwardReply(it) }
                }
            }
            val packet = request(0x81, 32)
            assertNull(exchange(session, session.token, 6, byteArrayOf()))
            session.allowUsb(forwarder)
            assertNull(exchange(session, "0".repeat(32), 7, packet))
            assertArrayEquals("[]".toByteArray(), exchange(session, session.token, 6, byteArrayOf()))
            assertNull(exchange(session, session.token, 7, request(0, 1)))
            assertArrayEquals(byteArrayOf(0, 1, 7), exchange(session, session.token, 7, packet))
            session.allowUsb(null)
            assertNull(exchange(session, session.token, 7, packet))
            assertEquals(1, transfers)
        }
    }

    private fun exchange(session: UsbPeerSession, token: String, command: Int, bytes: ByteArray): ByteArray? =
        Socket("127.0.0.1", session.port).use { socket ->
            socket.soTimeout = 3000
            DataOutputStream(socket.getOutputStream()).apply {
                write(token.toByteArray(Charsets.US_ASCII)); writeByte(command); writeInt(bytes.size); write(bytes); flush()
            }
            val input = DataInputStream(socket.getInputStream())
            val size = try { input.readInt() } catch (_: java.io.EOFException) { -1 }
                catch (_: java.net.SocketException) { -1 }
            if (size < 0) null else ByteArray(size).also(input::readFully)
        }
}
