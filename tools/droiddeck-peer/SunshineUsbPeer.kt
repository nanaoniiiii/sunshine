package com.droiddeck.launcher.input

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Explicit, one-shot local transfer. No clipboard or Android lifecycle access in this transport. */
internal class SunshineUsbPeer(private val port: Int, private val token: String) {
    init {
        require(port in 1..65535 && token.matches(Regex("[0-9a-f]{32}")))
    }

    fun sendText(text: String) = request(1, text.toByteArray(Charsets.UTF_8))
    fun sendClipboard(text: String) = request(2, text.toByteArray(Charsets.UTF_8))
    fun receiveClipboard() = decode(request(3))
    fun dap(packet: ByteArray): ByteArray {
        require(packet.size in 1..1024)
        return request(4, packet)
    }
    fun receiveText() = decode(request(5))

    private fun decode(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()

    private fun request(command: Int, bytes: ByteArray = byteArrayOf()): ByteArray {
        require(bytes.size <= 65_536)
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 1500)
            socket.soTimeout = 4000
            DataOutputStream(socket.getOutputStream()).apply {
                write(token.toByteArray(Charsets.US_ASCII)); writeByte(command)
                writeInt(bytes.size); write(bytes); flush()
            }
            val stream = DataInputStream(socket.getInputStream())
            val length = stream.readInt()
            check(length in 0..65_536) { "No transfer available, session closed or not authorized" }
            return ByteArray(length).also(stream::readFully)
        }
    }
}
