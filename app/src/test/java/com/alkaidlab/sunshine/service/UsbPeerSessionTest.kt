package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.usb.UsbPeerSession
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test

class UsbPeerSessionTest {
    @Test fun realLoopbackRequiresNoTokenAndTransfersUtf8Once() {
        UsbPeerSession().use { session ->
            assertEquals(-1, send(session.port, 99, "ignored").first)
            assertNull(session.take())
            val text = "USB " + '\u4e2d' + '\u6587'
            assertEquals(0, send(session.port, 1, text).first)
            assertEquals(UsbPeerSession.Transfer(UsbPeerSession.Kind.TEXT, text), session.take())
            assertNull(session.take())
            assertTrue(session.offerClipboard(text))
            assertEquals(text, send(session.port, 3, "").second)
            assertEquals(-1, send(session.port, 3, "").first)
            assertEquals(-1, send(session.port, 4, "dap").first)
            session.allowDap { if (it.toString(Charsets.UTF_8) == "dap") "ok".toByteArray() else null }
            assertEquals(2 to "ok", send(session.port, 4, "dap"))
            assertTrue(session.offerText(text))
            assertEquals(text, send(session.port, 5, "").second)
            assertEquals(-1, send(session.port, 5, "").first)
            session.allowDap(null)
            assertEquals(-1, send(session.port, 4, "dap").first)
        }
    }

    @Test fun fixedLoopbackPortCanReopen() {
        val port = UsbPeerSession().use { it.port }
        repeat(2) {
            UsbPeerSession(listenPort = port).use { session ->
                assertEquals(port, session.port)
                assertEquals(0, send(port, 1, "local").first)
            }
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

    @Test fun sessionSurvivesOldDeadlineAndBadRequestsUntilClosed() {
        val clock = AtomicLong()
        val session = UsbPeerSession(nanoTime = clock::get)
        session.use {
            clock.set(TimeUnit.DAYS.toNanos(2))
            assertTrue(it.isOpen())
            assertEquals(-1, send(it.port, 1, byteArrayOf(0xc3.toByte(), 0x28)).first)
            assertEquals(-1, send(it.port, 1, ByteArray(UsbPeerSession.LIMIT + 1)).first)
            assertEquals(-1, send(it.port, 99, "invalid").first)
            assertNull(it.take())
            assertEquals(0, send(it.port, 1, "still open").first)
            assertEquals(-1, send(it.port, 2, "queue full").first)
            assertEquals("still open", it.take()?.text)
            assertTrue(it.offerClipboard("discard on close"))
        }
        assertFalse(session.isOpen())
        assertFalse(session.offerText("closed"))
        assertNull(session.take())
    }

    @Test fun revokingAndRegrantingWhileExchangeRunsSuppressesOldResponse() {
        UsbPeerSession().use { session ->
            val entered = CountDownLatch(1)
            val finish = CountDownLatch(1)
            session.allowDap {
                entered.countDown()
                check(finish.await(2, TimeUnit.SECONDS))
                "old".toByteArray()
            }
            val pending = FutureTask { send(session.port, 4, "dap") }
            Thread(pending).apply { isDaemon = true; start() }
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS))
                session.allowDap(null)
                session.allowDap { "new".toByteArray() }
            } finally {
                finish.countDown()
            }
            assertEquals(-1, pending.get(2, TimeUnit.SECONDS).first)
            assertEquals(3 to "new", send(session.port, 4, "dap"))
        }
    }

    private fun send(port: Int, command: Int, text: String): Pair<Int, String> =
        send(port, command, text.toByteArray(Charsets.UTF_8))

    private fun send(port: Int, command: Int, bytes: ByteArray): Pair<Int, String> =
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 2000
            DataOutputStream(socket.getOutputStream()).apply {
                writeByte(command); writeInt(bytes.size)
                if (bytes.size <= UsbPeerSession.LIMIT) write(bytes)
                flush()
            }
            val stream = DataInputStream(socket.getInputStream())
            val size = try { stream.readInt() } catch (_: java.io.EOFException) { -1 }
                catch (_: java.net.SocketException) { -1 }
            size to if (size <= 0) "" else ByteArray(size).also(stream::readFully).toString(Charsets.UTF_8)
        }
}
