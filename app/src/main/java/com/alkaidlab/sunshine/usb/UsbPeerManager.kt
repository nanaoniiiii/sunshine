package com.alkaidlab.sunshine.usb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.alkaidlab.sunshine.service.UsbDapProbe
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Service/process-owned local peer. A page or foreground transition is not a revocation. */
internal object UsbPeerManager {
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val _session = MutableStateFlow<UsbPeerSession?>(null)
    val session = _session.asStateFlow()
    private val _pending = MutableStateFlow<UsbPeerSession.Transfer?>(null)
    val pending = _pending.asStateFlow()
    private val _dapAllowed = MutableStateFlow(false)
    val dapAllowed = _dapAllowed.asStateFlow()
    private var app: Context? = null
    private var receiverRegistered = false
    private var generic: GenericUsbForwarder? = null
    private data class Grant(val peer: UsbPeerSession, val app: Context, val manager: UsbManager,
                             val device: UsbDevice)
    @Volatile private var grant: Grant? = null

    private fun enabled(context: Context): Boolean =
        context.getSharedPreferences("usb_management", Context.MODE_PRIVATE).getBoolean("enabled", false)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != UsbManager.ACTION_USB_DEVICE_DETACHED &&
                intent.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
            revokeGeneric(device.deviceName, device.deviceId)
            val selected = grant ?: return
            // A newly attached matching probe always needs a fresh explicit grant,
            // even if Android subsequently reuses its device path or permission.
            if (UsbDapProbe.matchesId(device.vendorId, device.productId) &&
                (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED ||
                    device.deviceName == selected.device.deviceName || device.deviceId == selected.device.deviceId)) {
                revokeDap(selected)
            }
        }
    }

    private val monitor = object : Runnable {
        override fun run() {
            synchronized(lock) {
                val current = _session.value ?: return
                val context = app
                if (context == null || !enabled(context) || !current.isOpen()) {
                    closeLocked(); return
                }
                grant?.let { if (!valid(it)) revokeDapLocked() }
                runCatching { generic?.prune() }
                main.postDelayed(this, 1000)
            }
        }
    }

    fun open(context: Context): Boolean = synchronized(lock) {
        val application = context.applicationContext
        if (!enabled(application)) return@synchronized false
        if (_session.value?.isOpen() == true) return@synchronized true
        closeLocked()
        val next = runCatching { UsbPeerSession() }.getOrNull() ?: return@synchronized false
        try {
            val usb = GenericUsbForwarder(application) { enabled(application) }
            next.allowUsb(usb)
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(application, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
            app = application
            generic = usb
            _session.value = next
            main.post(monitor)
            true
        } catch (_: Exception) {
            next.close()
            false
        }
    }

    fun genericDevices(context: Context): List<GenericUsbForwarder.Device> = synchronized(lock) {
        if (!enabled(context)) emptyList()
        else runCatching {
            generic?.list() ?: GenericUsbForwarder(context).use { it.list() }
        }.getOrDefault(emptyList())
    }

    fun authorizeGeneric(name: String, id: Int, expectedPeer: UsbPeerSession? = null): Boolean = synchronized(lock) {
        val context = app ?: return@synchronized false
        val peer = _session.value ?: return@synchronized false
        if (!enabled(context) || !peer.isOpen() || (expectedPeer != null && peer !== expectedPeer)) return@synchronized false
        runCatching { generic?.grant(name, id) == true }.getOrDefault(false)
    }

    fun revokeGeneric(name: String, id: Int) {
        synchronized(lock) { generic?.revoke(name, id) }
    }

    fun authorizeDap(): Boolean = synchronized(lock) {
        val context = app ?: return@synchronized false
        val peer = _session.value ?: return@synchronized false
        if (!enabled(context) || !peer.isOpen()) return@synchronized false
        val manager = UsbDapProbe.manager(context) ?: return@synchronized false
        val device = UsbDapProbe.find(manager) ?: return@synchronized false
        if (!manager.hasPermission(device)) return@synchronized false
        revokeDapLocked()
        val next = Grant(peer, context, manager, device)
        grant = next
        _dapAllowed.value = true
        peer.allowDap { command ->
            if (!valid(next)) {
                revokeDap(next)
                null
            } else {
                // exchange performs its own exact-match and USB permission check.
                val response = runCatching { UsbDapProbe.exchange(manager, device, command) }.getOrNull()
                if (!valid(next)) {
                    revokeDap(next)
                    null
                } else response
            }
        }
        true
    }

    private fun valid(value: Grant): Boolean {
        if (grant !== value || _session.value !== value.peer || !value.peer.isOpen() || !enabled(value.app)) return false
        return runCatching {
            val attached = UsbDapProbe.find(value.manager)
            attached != null && attached.deviceName == value.device.deviceName &&
                attached.deviceId == value.device.deviceId && value.manager.hasPermission(attached)
        }.getOrDefault(false)
    }

    private fun revokeDap(expected: Grant): Unit = synchronized(lock) {
        if (grant === expected) revokeDapLocked()
    }

    fun revokeDap() = synchronized(lock) { revokeDapLocked() }

    private fun revokeDapLocked() {
        val old = grant
        grant = null
        old?.peer?.allowDap(null)
        _dapAllowed.value = false
    }

    /** Only foreground UI calls collect/discard. No background clipboard access or automatic application. */
    fun collectPending(): Unit = synchronized(lock) {
        if (_pending.value == null) _pending.value = _session.value?.take()
    }
    fun discardPending() = synchronized(lock) { _pending.value = null }

    fun close() = synchronized(lock) { closeLocked() }
    private fun closeLocked() {
        main.removeCallbacks(monitor)
        revokeDapLocked()
        generic?.close()
        generic = null
        _session.value?.close()
        _session.value = null
        _pending.value = null
        if (receiverRegistered) runCatching { app?.unregisterReceiver(receiver) }
        receiverRegistered = false
        app = null
    }
}
