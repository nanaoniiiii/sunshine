package com.alkaidlab.sunshine.usb

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.Closeable
import java.io.FilterInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One explicitly opened local pairing. Any transfer remains private to this session. */
internal class UsbPeerSession(
    lifetimeMs: Long? = null,
    private val nanoTime: () -> Long = System::nanoTime,
) : Closeable {
    private val deadline = lifetimeMs?.let { nanoTime() + it.coerceIn(100, 120_000) * 1_000_000 }
    enum class Kind { TEXT, CLIPBOARD }
    data class Transfer(val kind: Kind, val text: String)

    val token = ByteArray(16).also(SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private val expected = token.toByteArray(Charsets.US_ASCII)
    private val active = AtomicBoolean(true)
    private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 500 }
    val port = server.localPort
    private val client = AtomicReference<Socket?>()
    private val incoming = AtomicReference<Transfer?>()
    private val offered = AtomicReference<ByteArray?>()
    private val offeredText = AtomicReference<ByteArray?>()
    private class DapGrant(val exchange: (ByteArray) -> ByteArray?)
    private val dapLock = Any()
    private var dap: DapGrant? = null
    private class UsbGrant(val peer: UsbForwardPeer)
    private val usbLock = Any()
    private var usb: UsbGrant? = null
    private val worker = Thread(::serve, "Sunshine-USB-Peer").apply { isDaemon = true; start() }

    fun isOpen() = active.get() && (deadline == null || nanoTime() - deadline < 0)
    fun take(): Transfer? = if (isOpen()) incoming.getAndSet(null) else null
    fun offerClipboard(text: String) = offer(offered, text)
    fun offerText(text: String) = text.isNotEmpty() && offer(offeredText, text)
    private fun offer(slot: AtomicReference<ByteArray?>, text: String): Boolean {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (!isOpen() || bytes.size > LIMIT) return false
        slot.set(bytes)
        if (!isOpen()) { slot.set(null); return false }
        return true
    }

    fun allowDap(exchange: ((ByteArray) -> ByteArray?)?) {
        synchronized(dapLock) { dap = if (isOpen()) exchange?.let(::DapGrant) else null }
    }

    fun allowUsb(forwarder: UsbForwardPeer?) {
        synchronized(usbLock) { usb = if (isOpen()) forwarder?.let(::UsbGrant) else null }
    }

    private fun serve() {
        while (isOpen()) {
            try {
                server.accept().use { socket ->
                    client.set(socket)
                    if (!isOpen()) return@use
                    val requestDeadline = System.nanoTime() + 1_500_000_000L
                    val input = DataInputStream(object : FilterInputStream(socket.getInputStream()) {
                        private fun limitRead() {
                            val remaining = requestDeadline - System.nanoTime()
                            if (remaining <= 0) throw SocketTimeoutException("USB peer frame deadline")
                            socket.soTimeout = ((remaining + 999_999) / 1_000_000).toInt()
                        }
                        override fun read(): Int {
                            limitRead()
                            return super.read()
                        }
                        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                            limitRead()
                            return super.read(bytes, offset, length)
                        }
                    })
                    val output = DataOutputStream(socket.getOutputStream())
                    val provided = ByteArray(expected.size).also(input::readFully)
                    if (!MessageDigest.isEqual(provided, expected)) return@use
                    val command = input.readUnsignedByte()
                    val length = input.readInt()
                    if (length !in 0..LIMIT) return@use
                    if (command in setOf(3, 5) && length == 0) {
                        val response = if (isOpen()) (if (command == 3) offered else offeredText).getAndSet(null) else null
                        output.writeInt(response?.size ?: -1)
                        if (response != null) output.write(response)
                    } else if (command == 4 && length in 1..1024) {
                        val request = ByteArray(length).also(input::readFully)
                        val grant = synchronized(dapLock) { if (isOpen()) dap else null }
                        val response = grant?.let { runCatching { it.exchange(request) }.getOrNull() }
                        // Never publish bytes computed by a revoked or replaced grant.
                        synchronized(dapLock) {
                            val valid = response?.takeIf { grant === dap && isOpen() && it.size in 1..1024 }
                            output.writeInt(valid?.size ?: -1)
                            if (valid != null) output.write(valid)
                        }
                    } else if (command in 6..8) {
                        val grant = synchronized(usbLock) { if (isOpen()) usb else null }
                        val response = if (grant == null) null else runCatching {
                            when {
                                command == 6 && length == 0 -> UsbForwardReply(grant.peer.listResponse())
                                command == 7 && length in 1..UsbForwardProtocol.MAX_REQUEST -> {
                                    val packet = ByteArray(length).also(input::readFully)
                                    UsbForwardProtocol.parse(packet)?.let(grant.peer::transfer)
                                }
                                command == 8 && length in 7..UsbForwardProtocol.MAX_IDENTITY -> {
                                    val packet = ByteArray(length).also(input::readFully)
                                    UsbForwardProtocol.parseIdentity(packet)?.let(grant.peer::descriptor)
                                        ?.takeIf { it.bytes.size == 18 && UsbForwardProtocol.deviceDescriptor(it.bytes) != null }
                                }
                                else -> null
                            }
                        }.getOrNull()
                        synchronized(usbLock) {
                            val valid = response?.takeIf { grant === usb && isOpen() && it.bytes.size in 1..LIMIT }
                            val published = valid != null && valid.publish {
                                if (!isOpen()) throw java.io.EOFException()
                                output.writeInt(valid.bytes.size)
                                output.write(valid.bytes)
                            }
                            if (!published) output.writeInt(-1)
                        }
                    } else if (command in 1..2 && length > 0) {
                        val bytes = ByteArray(length).also(input::readFully)
                        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
                        val message = Transfer(if (command == 1) Kind.TEXT else Kind.CLIPBOARD, text)
                        val accepted = isOpen() && incoming.compareAndSet(null, message)
                        if (!isOpen()) incoming.compareAndSet(message, null)
                        output.writeInt(if (accepted && isOpen()) 0 else -1)
                    }
                    output.flush()
                }
            } catch (_: SocketTimeoutException) {
                // Periodically check expiry independently of Android UI lifecycle.
            } catch (_: java.io.IOException) {
                // A bad, disconnected or stalled peer cannot retain the session.
            } finally { client.set(null) }
        }
        close()
    }

    override fun close() {
        active.set(false)
        runCatching { server.close() }
        runCatching { client.getAndSet(null)?.close() }
        synchronized(dapLock) { dap = null }
        synchronized(usbLock) {
            (usb?.peer as? Closeable)?.close()
            usb = null
        }
        incoming.set(null)
        offered.set(null)
        offeredText.set(null)
    }

    companion object { const val LIMIT = 64 * 1024 }
}
