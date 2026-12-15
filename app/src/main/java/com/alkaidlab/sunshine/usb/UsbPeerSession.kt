package com.alkaidlab.sunshine.usb

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.Closeable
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
internal class UsbPeerSession(lifetimeMs: Long = 120_000L) : Closeable {
    private val deadline = System.nanoTime() + lifetimeMs.coerceIn(100,120_000) * 1_000_000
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
    private val dap = AtomicReference<((ByteArray) -> ByteArray?)?>()
    private val worker = Thread(::serve, "Sunshine-USB-Peer").apply { isDaemon = true; start() }

    fun isOpen() = active.get() && System.nanoTime() < deadline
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
        dap.set(if (active.get()) exchange else null)
        if (!active.get()) dap.set(null)
    }

    private fun serve() {
        while (isOpen()) {
            try {
                server.accept().use { socket ->
                    client.set(socket)
                    if (!isOpen()) return@use
                    socket.soTimeout = 1500
                    val input = DataInputStream(socket.getInputStream())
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
                        val response = if (isOpen()) runCatching { dap.get()?.invoke(request) }.getOrNull() else null
                        val valid = response?.takeIf { it.size in 1..1024 }
                        output.writeInt(valid?.size ?: -1)
                        if (valid != null) output.write(valid)
                    } else if (command in 1..2 && length > 0) {
                        val bytes = ByteArray(length).also(input::readFully)
                        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
                        val message = Transfer(if (command == 1) Kind.TEXT else Kind.CLIPBOARD, text)
                        output.writeInt(if (isOpen() && incoming.compareAndSet(null, message)) 0 else -1)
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
        dap.set(null)
        incoming.set(null)
        offered.set(null)
        offeredText.set(null)
    }

    companion object { const val LIMIT = 64 * 1024 }
}
