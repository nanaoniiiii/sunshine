package com.alkaidlab.sunshine.service

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager

/** Read-only CMSIS-DAP v2 probe discovery, using an exact approved hardware match. */
internal object UsbDapProbe {
    private const val VENDOR_ID = 0xfaed
    private const val PRODUCT_ID = 0x4874
    private const val INFO_COMMAND = 0
    private const val INFO_FIRMWARE = 4

    fun find(manager: UsbManager): UsbDevice? = manager.deviceList.values.singleOrNull {
        it.vendorId == VENDOR_ID && it.productId == PRODUCT_ID
    }

    fun parseInfo(packet: ByteArray, received: Int): String? {
        if (received !in 2..packet.size || packet[0].toInt() != INFO_COMMAND) return null
        val size = packet[1].toInt() and 0xff
        if (size == 0 || size > received - 2) return null
        return packet.copyOfRange(2, 2 + size).takeWhile { it.toInt() != 0 }
            .takeIf { it.isNotEmpty() && it.all { n -> n.toInt() in 32..126 } }
            ?.toByteArray()?.toString(Charsets.US_ASCII)
    }

    fun firmware(manager: UsbManager, device: UsbDevice): String? {
        if (find(manager)?.deviceName != device.deviceName || !manager.hasPermission(device)) return null
        val iface = (0 until device.interfaceCount).map(device::getInterface).singleOrNull {
            it.id == 0 && it.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC
        } ?: return null
        val bulk = (0 until iface.endpointCount).map(iface::getEndpoint)
            .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        val input = bulk.singleOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: return null
        val output = bulk.singleOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: return null
        if (input.maxPacketSize !in 2..1024 || output.maxPacketSize !in 2..1024) return null
        val connection = manager.openDevice(device) ?: return null
        try {
            if (!connection.claimInterface(iface, false)) return null
            try {
                val command = byteArrayOf(INFO_COMMAND.toByte(), INFO_FIRMWARE.toByte())
                if (connection.bulkTransfer(output, command, command.size, 500) != command.size) return null
                val packet = ByteArray(input.maxPacketSize)
                return parseInfo(packet, connection.bulkTransfer(input, packet, packet.size, 500))
            } finally { connection.releaseInterface(iface) }
        } finally { connection.close() }
    }
}
