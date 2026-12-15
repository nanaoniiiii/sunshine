package com.alkaidlab.sunshine.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Only the tested CDC data interfaces; never claim the control, JTAG, or DAP interface. */
internal object UsbCdcSerial {
    private val rates = setOf(2400, 4800, 9600, 19200, 38400, 57600, 115200, 230400, 460800, 921600)
    data class Coding(val baud: Int, val dataBits: Int, val parity: Int, val stop: Int) {
        fun bytes(): ByteArray = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(baud).put(stop.toByte()).put(parity.toByte()).put(dataBits.toByte()).array()
    }
    data class Open(val identity: UsbForwardProtocol.Identity, val coding: Coding?)

    fun parseOpen(bytes: ByteArray): Open? {
        UsbForwardProtocol.parseIdentity(bytes)?.let { return Open(it, null) }
        if (bytes.size !in 14..UsbForwardProtocol.MAX_IDENTITY + 7) return null
        val identity = UsbForwardProtocol.parseIdentity(bytes.copyOf(bytes.size - 7)) ?: return null
        val frame = ByteBuffer.wrap(bytes, bytes.size - 7, 7).order(ByteOrder.LITTLE_ENDIAN)
        val baud = frame.int
        val stop = frame.get().toInt()
        val parity = frame.get().toInt()
        val bits = frame.get().toInt()
        if (baud !in rates || stop !in setOf(0, 2) || parity !in 0..2 || bits !in 7..8) return null
        return Open(identity, Coding(baud, bits, parity, stop))
    }
    fun dataInterface(vendor: Int, product: Int): Int? = when (vendor to product) {
        0xfaed to 0x4874 -> 3
        0x303a to 0x1001 -> 1
        else -> null
    }

    fun open(manager: UsbManager, device: UsbDevice, coding: Coding? = null, valid: () -> Boolean): Channel? {
        val id = dataInterface(device.vendorId, device.productId) ?: return null
        val interfaces = (0 until device.interfaceCount).map(device::getInterface)
        val control = interfaces.singleOrNull { it.id == id - 1 && it.alternateSetting == 0 &&
            it.interfaceClass == UsbConstants.USB_CLASS_COMM && it.interfaceSubclass == 2 } ?: return null
        val data = interfaces.singleOrNull {
            it.id == id && it.alternateSetting == 0 && it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA
        } ?: return null
        val endpoints = (0 until data.endpointCount).map(data::getEndpoint)
        if (endpoints.size != 2 || endpoints.any { it.type != UsbConstants.USB_ENDPOINT_XFER_BULK }) return null
        val rx = endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: return null
        val tx = endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: return null
        if (!valid()) return null
        val connection = manager.openDevice(device) ?: return null
        var controlClaimed = false
        var dataClaimed = false
        var keep = false
        fun release() {
            try {
                // Reattach the CDC driver after both claims have been released.
                if (dataClaimed) connection.releaseInterface(data)
            } finally {
                try { if (controlClaimed) connection.releaseInterface(control) }
                finally { connection.close() }
            }
        }
        try {
            if (coding != null) {
                if (coding.baud !in rates || coding.dataBits !in 7..8 || coding.parity !in 0..2 ||
                    coding.stop !in setOf(0, 2) || !valid()) return null
                // A CDC control request addresses the ACM control interface. On
                // cdc_acm-bound devices claim precisely that interface only for
                // this explicitly configured session. Never alter modem lines.
                controlClaimed = connection.claimInterface(control, true)
                if (!controlClaimed) return null
            }
            if (!valid()) return null
            dataClaimed = connection.claimInterface(data, true)
            if (!dataClaimed) return null
            if (coding != null) {
                if (!valid()) return null
                val requested = coding.bytes()
                if (connection.controlTransfer(0x21, 0x20, 0, control.id, requested, requested.size, 250) != 7) return null
                val readback = ByteArray(7)
                if (!valid() || connection.controlTransfer(0xa1, 0x21, 0, control.id, readback, readback.size, 250) != 7 ||
                    !readback.contentEquals(requested)) return null
            }
            keep = true
        } finally {
            if (!keep) release()
        }
        return object : Channel {
            override fun valid() = valid.invoke()
            override fun transfer(read: Boolean, buffer: ByteArray): Int {
                if (!valid()) return -1
                val n = connection.bulkTransfer(if (read) rx else tx, buffer, buffer.size, 150)
                if (!valid()) return -1
                return if (read && n < 0) 0 else n
            }
            override fun close() {
                release()
            }
        }
    }

    interface Channel : Closeable {
        fun valid(): Boolean
        fun transfer(read: Boolean, buffer: ByteArray): Int
    }
}
