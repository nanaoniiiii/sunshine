package com.alkaidlab.sunshine.usb

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

internal object UsbForwardProtocol {
    const val MAX_TRANSFER = 4096
    const val MAX_IDENTITY = 4 + 2 + 256
    const val MAX_REQUEST = 4 + 2 + 256 + 1 + 1 + 2 + MAX_TRANSFER
    data class Identity(val deviceId: Int, val deviceName: String)
    data class Request(
        val deviceId: Int, val deviceName: String, val interfaceId: Int,
        val endpointAddress: Int, val length: Int, val out: ByteArray,
    ) {
        val isIn get() = endpointAddress and 128 != 0
    }
    fun parse(bytes: ByteArray): Request? {
        if (bytes.size !in 11..MAX_REQUEST) return null
        val frame = ByteBuffer.wrap(bytes)
        val (id, name) = readIdentity(frame) ?: return null
        if (frame.remaining() < 4) return null
        val iface = frame.get().toInt() and 255
        val endpoint = frame.get().toInt() and 255
        val length = frame.short.toInt() and 65535
        if ((endpoint and 0x70) != 0 || (endpoint and 15) == 0 || length !in 1..MAX_TRANSFER) return null
        if (frame.remaining() != (if (endpoint and 128 != 0) 0 else length)) return null
        return Request(id, name, iface, endpoint, length, ByteArray(frame.remaining()).also { frame.get(it) })
    }

    fun parseIdentity(bytes: ByteArray): Identity? {
        if (bytes.size !in 7..MAX_IDENTITY) return null
        val frame = ByteBuffer.wrap(bytes)
        return readIdentity(frame)?.takeIf { !frame.hasRemaining() }
    }

    private fun readIdentity(frame: ByteBuffer): Identity? {
        val id = frame.int
        val nameLength = frame.short.toInt() and 65535
        if (nameLength !in 1..256 || frame.remaining() < nameLength) return null
        val name = runCatching {
            val raw = ByteArray(nameLength).also { frame.get(it) }
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString()
        }.getOrNull() ?: return null
        if (!name.startsWith("/dev/bus/usb/") || name.any { it.isISOControl() }) return null
        return Identity(id, name)
    }

    fun deviceDescriptor(raw: ByteArray): ByteArray? =
        if (raw.size >= 18 && raw[0] == 18.toByte() && raw[1] == 1.toByte()) raw.copyOf(18) else null

    fun response(request: Request, transferred: Int, bytes: ByteArray): ByteArray? {
        if (transferred !in 0..request.length || (request.isIn && transferred > bytes.size)) return null
        return ByteBuffer.allocate(2 + if (request.isIn) transferred else 0)
            .putShort(transferred.toShort()).apply { if (request.isIn) put(bytes, 0, transferred) }.array()
    }

    fun deviceBlocked(vid: Int, pid: Int, product: String?): Boolean {
        if (vid == 0xfaed && pid == 0x4874) return true // DAP-specific policy applies instead.
        if (vid == 0x0b95 || (vid == 0x0bda && pid in setOf(0x8152, 0x8153, 0x8156, 0x8157))) return true
        val name = product?.lowercase().orEmpty()
        return listOf("ethernet", "network adapter", "wifi", "wi-fi", "wlan", "rndis").any { it in name }
    }

    // Vendor-specific and CDC data interfaces only; never HID, storage or
    // common CDC Ethernet/NCM subclasses, or their associated data interfaces.
    fun interfaceAllowed(deviceClass: Int, interfaces: List<Triple<Int, Int, Int>>, index: Int): Boolean {
        if (deviceClass in setOf(3, 8, 0xe0)) return false
        if (interfaces.any { (cls, sub, _) -> cls == 0xe0 || (cls == 2 && sub != 2) }) return false
        val (cls, sub, _) = interfaces.getOrNull(index) ?: return false
        // ESPressif USB Serial/JTAG reports CDC data subclass 2 rather than 0.
        return cls == 255 || (cls == 10 && sub in setOf(0, 2) && interfaces.any { it.first == 2 && it.second == 2 })
    }
}

internal interface UsbForwardPeer {
    fun listResponse(): ByteArray
    fun transfer(request: UsbForwardProtocol.Request): UsbForwardReply?
    fun descriptor(identity: UsbForwardProtocol.Identity): UsbForwardReply? = null
}

/** The publisher must run [write] only while the producing grant is still valid. */
internal class UsbForwardReply(
    val bytes: ByteArray,
    private val publisher: ((write: () -> Unit) -> Boolean) = { write -> write(); true },
) {
    fun publish(write: () -> Unit): Boolean = publisher(write)
}
