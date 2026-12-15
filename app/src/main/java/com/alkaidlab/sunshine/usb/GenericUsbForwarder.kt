package com.alkaidlab.sunshine.usb

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import java.io.Closeable
import java.nio.ByteBuffer
import org.json.JSONArray
import org.json.JSONObject

/** Session-local grants, separate from Android's permission and from CMSIS-DAP. */
internal class GenericUsbForwarder(context: Context, private val enabled: () -> Boolean = { true }) : UsbForwardPeer, Closeable {
    data class Endpoint(val address: Int, val type: Int, val maxPacketSize: Int)
    data class Interface(val id: Int, val interfaceClass: Int, val endpoints: List<Endpoint>)
    data class Device(
        val deviceName: String, val deviceId: Int, val vendorId: Int, val productId: Int,
        val manufacturerName: String?, val productName: String?, val interfaces: List<Interface>,
        val hasPermission: Boolean, val granted: Boolean,
    ) {
        val supported get() = interfaces.isNotEmpty()
    }
    private data class Identity(val name: String, val id: Int)
    private class Grant(val vendorId: Int, val productId: Int)
    private val manager = context.applicationContext.getSystemService(UsbManager::class.java)
    private val lock = Any()
    private val grants = mutableMapOf<Identity, Grant>()
    private var active = true

    private fun lookup(key: Identity): UsbDevice? =
        manager?.deviceList?.get(key.name)?.takeIf { it.deviceId == key.id }

    companion object {
        fun supportsDevice(device: UsbDevice): Boolean = interfaces(device).isNotEmpty()

        private fun interfaces(device: UsbDevice): List<Interface> {
            // This probe has a separate command policy and grant.
            if (UsbForwardProtocol.deviceBlocked(device.vendorId, device.productId, device.productName)) return emptyList()
            val nodes = (0 until device.interfaceCount).map(device::getInterface)
            val classes = nodes.map { Triple(it.interfaceClass, it.interfaceSubclass, it.interfaceProtocol) }
            return nodes.mapIndexedNotNull { index, node ->
                if (node.alternateSetting != 0 || !UsbForwardProtocol.interfaceAllowed(device.deviceClass, classes, index)) return@mapIndexedNotNull null
                val endpoints = (0 until node.endpointCount).map(node::getEndpoint)
                    .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK || it.type == UsbConstants.USB_ENDPOINT_XFER_INT }
                    .map { Endpoint(it.address, it.type, it.maxPacketSize) }
                Interface(node.id, node.interfaceClass, endpoints).takeIf { endpoints.isNotEmpty() }
            }
        }
    }

    fun supports(device: UsbDevice): Boolean = interfaces(device).isNotEmpty()

    fun list(): List<Device> = manager?.deviceList?.values.orEmpty()
        .sortedBy { it.deviceName }.map { device ->
            val permitted = manager?.hasPermission(device) == true
            Device(device.deviceName, device.deviceId, device.vendorId, device.productId,
                device.manufacturerName, device.productName, interfaces(device), permitted,
                isGranted(device.deviceName, device.deviceId))
        }

    fun grant(deviceName: String, deviceId: Int): Boolean = synchronized(lock) {
        val key = Identity(deviceName, deviceId)
        val device = lookup(key)
        if (!active || !enabled() || device == null || manager?.hasPermission(device) != true || interfaces(device).isEmpty()) {
            grants.remove(key)
            false
        } else {
            grants[key] = Grant(device.vendorId, device.productId)
            true
        }
    }

    fun revoke(deviceName: String, deviceId: Int) { synchronized(lock) { grants.remove(Identity(deviceName, deviceId)) } }

    fun prune() = synchronized(lock) {
        grants.toMap().forEach { (key, grant) -> current(key, grant, lookup(key)) }
    }

    private fun current(key: Identity, grant: Grant, device: UsbDevice?): Boolean {
        val valid = active && enabled() && grants[key] === grant && device != null &&
            device.vendorId == grant.vendorId && device.productId == grant.productId && manager?.hasPermission(device) == true
        if (!valid && grants[key] === grant) grants.remove(key)
        return valid
    }

    fun isGranted(deviceName: String, deviceId: Int): Boolean = synchronized(lock) {
        val key = Identity(deviceName, deviceId)
        grants[key]?.let { current(key, it, lookup(key)) } ?: false
    }

    override fun close() { synchronized(lock) { active = false; grants.clear() } }

    override fun listResponse(): ByteArray {
        check(enabled())
        val devices = JSONArray()
        list().take(64).forEach { device ->
            val interfaces = JSONArray()
            device.interfaces.forEach { node ->
                val endpoints = JSONArray()
                node.endpoints.forEach { endpoint ->
                    endpoints.put(JSONObject().put("address", endpoint.address).put("type", endpoint.type)
                        .put("maxPacketSize", endpoint.maxPacketSize))
                }
                interfaces.put(JSONObject().put("id", node.id).put("class", node.interfaceClass).put("endpoints", endpoints))
            }
            val item = JSONObject().put("deviceName", device.deviceName).put("deviceId", device.deviceId)
                .put("vendorId", device.vendorId).put("productId", device.productId)
                .put("manufacturerName", device.manufacturerName?.take(128) ?: JSONObject.NULL)
                .put("productName", device.productName?.take(128) ?: JSONObject.NULL)
                .put("hasPermission", device.hasPermission).put("granted", device.granted)
                .put("supported", device.supported).put("interfaces", interfaces)
            devices.put(item)
        }
        return devices.toString().toByteArray(Charsets.UTF_8)
    }

    private fun authorizedDevice(key: Identity): Pair<Grant, UsbDevice>? =
        synchronized(lock) {
            val grant = grants[key] ?: return null
            val device = lookup(key)
            if (!current(key, grant, device) || device == null) return null
            grant to device
        }

    fun openSerial(request: UsbCdcSerial.Open): UsbCdcSerial.Channel? {
        val identity = request.identity
        val key = Identity(identity.deviceName, identity.deviceId)
        val (grant, device) = authorizedDevice(key) ?: return null
        return UsbCdcSerial.open(manager ?: return null, device, request.coding) {
            synchronized(lock) { current(key, grant, lookup(key)) }
        }
    }

    private fun reply(key: Identity, grant: Grant, bytes: ByteArray) = UsbForwardReply(bytes) { write ->
        synchronized(lock) {
            if (!runCatching { current(key, grant, lookup(key)) }.getOrDefault(false)) false
            else { write(); true }
        }
    }

    override fun descriptor(identity: UsbForwardProtocol.Identity): UsbForwardReply? {
        val key = Identity(identity.deviceName, identity.deviceId)
        val (grant, device) = authorizedDevice(key) ?: return null
        val connection = manager?.openDevice(device) ?: return null
        try {
            val descriptor = connection.rawDescriptors?.let(UsbForwardProtocol::deviceDescriptor) ?: return null
            return synchronized(lock) {
                descriptor.takeIf { current(key, grant, lookup(key)) }?.let { reply(key, grant, it) }
            }
        } finally {
            connection.close()
        }
    }

    override fun transfer(request: UsbForwardProtocol.Request): UsbForwardReply? {
        val key = Identity(request.deviceName, request.deviceId)
        val (grant, device) = authorizedDevice(key) ?: return null
        if (interfaces(device).none { node ->
            node.id == request.interfaceId && node.endpoints.any { it.address == request.endpointAddress }
        }) return null
        val node = (0 until device.interfaceCount).map(device::getInterface)
            .singleOrNull { it.id == request.interfaceId && it.alternateSetting == 0 } ?: return null
        val endpoint = (0 until node.endpointCount).map(node::getEndpoint)
            .singleOrNull { it.address == request.endpointAddress } ?: return null
        val conn = manager?.openDevice(device) ?: return null
        try {
            if (!conn.claimInterface(node, false)) return null
            try {
                val buffer = ByteBuffer.allocateDirect(request.length)
                if (!request.isIn) { buffer.put(request.out); buffer.flip() }
                val io = UsbRequest()
                try {
                    if (!io.initialize(conn, endpoint)) return null
                    // Serialize submission with revoke, not the reply wait.
                    val queued = synchronized(lock) { current(key, grant, lookup(key)) && io.queue(buffer) }
                    if (!queued) return null
                    if (conn.requestWait(750) !== io) return null
                    val size = buffer.position()
                    val bytes = if (request.isIn) ByteArray(size).also { buffer.flip(); buffer.get(it) } else ByteArray(0)
                    return synchronized(lock) {
                        if (current(key, grant, lookup(key))) {
                            UsbForwardProtocol.response(request, size, bytes)?.let { reply(key, grant, it) }
                        } else null
                    }
                } finally {
                    runCatching { io.cancel() }
                    io.close()
                }
            } finally { conn.releaseInterface(node) }
        } finally { conn.close() }
    }
}
