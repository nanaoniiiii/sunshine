package com.alkaidlab.sunshine.service

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager

/** Authorized CMSIS-DAP v2 transport, using an exact approved hardware match. */
internal object UsbDapProbe {
    private const val VENDOR_ID = 0xfaed
    private const val PRODUCT_ID = 0x4874
    private const val INFO_COMMAND = 0
    private const val INFO_FIRMWARE = 4
    @Volatile private var lastVisibleIds: String? = null

    fun manager(context: Context): UsbManager? =
        context.getSystemService(UsbManager::class.java) ?: context.getSystemService(Context.USB_SERVICE) as? UsbManager

    fun find(manager: UsbManager): UsbDevice? {
        val devices = manager.deviceList.values.toList()
        val ids = devices.map { "%04x:%04x".format(it.vendorId and 0xffff, it.productId and 0xffff) }
            .sorted().joinToString(",")
        if (ids != lastVisibleIds) {
            lastVisibleIds = ids
            android.util.Log.i("SunshineUsb", "Visible USB devices: " + ids)
        }
        return devices.singleOrNull { matchesId(it.vendorId, it.productId) }
    }

    internal fun matchesId(vid: Int, pid: Int): Boolean =
        (vid and 0xffff) == VENDOR_ID && (pid and 0xffff) == PRODUCT_ID

    fun parseInfo(packet: ByteArray, received: Int): String? {
        if (received !in 2..packet.size || packet[0].toInt() != INFO_COMMAND) return null
        val size = packet[1].toInt() and 0xff
        if (size == 0 || size > received - 2) return null
        return packet.copyOfRange(2, 2 + size).takeWhile { it.toInt() != 0 }
            .takeIf { it.isNotEmpty() && it.all { n -> n.toInt() in 32..126 } }
            ?.toByteArray()?.toString(Charsets.US_ASCII)
    }

    fun firmware(manager: UsbManager, device: UsbDevice): String? {
        val response = exchange(manager, device, byteArrayOf(INFO_COMMAND.toByte(), INFO_FIRMWARE.toByte()))
            ?: return null
        return parseInfo(response, response.size)
    }

    // Standard CMSIS-DAP commands only, no vendor or nested command batches.
    internal fun validCommand(command: ByteArray): Boolean =
        command.size in 1..1024 && (command[0].toInt() and 0xff) in 0..0x1e

    fun exchange(manager: UsbManager, device: UsbDevice, command: ByteArray): ByteArray? {
        if (!validCommand(command)) return null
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
                if (command.size > output.maxPacketSize ||
                    connection.bulkTransfer(output, command, command.size, 1000) != command.size) return null
                val packet = ByteArray(input.maxPacketSize)
                val size = connection.bulkTransfer(input, packet, packet.size, 1500)
                return if (size in 1..packet.size && packet[0] == command[0]) packet.copyOf(size) else null
            } finally { connection.releaseInterface(iface) }
        } finally { connection.close() }
    }
}
