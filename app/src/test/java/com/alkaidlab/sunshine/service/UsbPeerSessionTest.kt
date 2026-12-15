package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.usb.UsbPeerSession
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import org.junit.Assert.*
import org.junit.Test

class UsbPeerSessionTest {
    @Test fun realLoopbackRequiresPairingAndTransfersUtf8Once() {
        UsbPeerSession().use { session ->
            assertEquals(-1, send(session.port, "0".repeat(32), 1, "ignored").first)
            assertNull(session.take())
            val text = "USB " + '\u4e2d' + '\u6587'
            assertEquals(0, send(session.port, session.token, 1, text).first)
            assertEquals(UsbPeerSession.Transfer(UsbPeerSession.Kind.TEXT, text), session.take())
            assertNull(session.take())
            assertTrue(session.offerClipboard(text))
            assertEquals(text, send(session.port, session.token, 3, "").second)
            assertEquals(-1, send(session.port, session.token, 3, "").first)
            assertEquals(-1, send(session.port, session.token, 4, "dap").first)
            session.allowDap { if (it.toString(Charsets.UTF_8) == "dap") "ok".toByteArray() else null }
            assertEquals(2 to "ok", send(session.port, session.token, 4, "dap"))
            assertTrue(session.offerText(text))
            assertEquals(text, send(session.port, session.token, 5, "").second)
            assertEquals(-1, send(session.port, session.token, 5, "").first)
            session.allowDap(null)
            assertEquals(-1, send(session.port, session.token, 4, "dap").first)
        }
    }

    @Test fun expiryInvalidatesOffersEvenWithoutForegroundUi() {
        UsbPeerSession(lifetimeMs = 250).use { session ->
            assertTrue(session.offerText("test"))
            val deadline = System.nanoTime() + 2_000_000_000L
            while (session.isOpen() && System.nanoTime() < deadline) Thread.sleep(10)
            assertFalse(session.isOpen())
            assertFalse(session.offerClipboard("closed"))
        }
    }

    private fun send(port: Int, token: String, command: Int, text: String): Pair<Int, String> =
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 2000
            val bytes = text.toByteArray(Charsets.UTF_8)
            DataOutputStream(socket.getOutputStream()).apply {
                write(token.toByteArray(Charsets.US_ASCII)); writeByte(command); writeInt(bytes.size); write(bytes); flush()
            }
            val stream = DataInputStream(socket.getInputStream())
            val size = try { stream.readInt() } catch (_: java.io.EOFException) { -1 }
            size to if (size <= 0) "" else ByteArray(size).also(stream::readFully).toString(Charsets.UTF_8)
        }
}
