package com.alkaidlab.sunshine.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import java.io.Closeable

/** Only the tested CDC data interfaces; never claim the control, JTAG, or DAP interface. */
internal object UsbCdcSerial {
    fun dataInterface(vendor: Int, product: Int): Int? = when (vendor to product) {
        0xfaed to 0x4874 -> 3
        0x303a to 0x1001 -> 1
        else -> null
    }

    fun open(manager: UsbManager, device: UsbDevice, valid: () -> Boolean): Channel? {
        val id = dataInterface(device.vendorId, device.productId) ?: return null
        val interfaces = (0 until device.interfaceCount).map(device::getInterface)
        if (interfaces.none { it.id == id - 1 && it.alternateSetting == 0 &&
                it.interfaceClass == UsbConstants.USB_CLASS_COMM && it.interfaceSubclass == 2 }) return null
        val data = interfaces.singleOrNull {
            it.id == id && it.alternateSetting == 0 && it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA
        } ?: return null
        val endpoints = (0 until data.endpointCount).map(data::getEndpoint)
        if (endpoints.size != 2 || endpoints.any { it.type != UsbConstants.USB_ENDPOINT_XFER_BULK }) return null
        val rx = endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: return null
        val tx = endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: return null
        if (!valid()) return null
        val connection = manager.openDevice(device) ?: return null
        try {
            if (!valid() || !connection.claimInterface(data, true)) {
                connection.close()
                return null
            }
        } catch (error: Exception) {
            connection.close()
            throw error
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
                try { connection.releaseInterface(data) } finally { connection.close() }
            }
        }
    }

    interface Channel : Closeable {
        fun valid(): Boolean
        fun transfer(read: Boolean, buffer: ByteArray): Int
    }
}
