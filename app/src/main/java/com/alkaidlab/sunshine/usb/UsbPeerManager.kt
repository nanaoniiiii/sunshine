package com.alkaidlab.sunshine.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.security.SecureRandom
import java.util.concurrent.Executors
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
    private val attempted = mutableSetOf<UsbAutoGrantPlan.Key>()
    private val shizukuAttempted = mutableSetOf<UsbAutoGrantPlan.Key>()
    private var shizukuPending: UsbAutoGrantPlan.Key? = null
    private val worker = Executors.newSingleThreadExecutor()
    private data class PendingPermission(val key: UsbAutoGrantPlan.Key, val nonce: Long,
                                         val peer: UsbPeerSession, val requestedAt: Long, val request: PendingIntent)
    private var pendingPermission: PendingPermission? = null
    private val random = SecureRandom()
    private const val NONCE = "usb_auto_permission_nonce"
    private data class Grant(val peer: UsbPeerSession, val app: Context, val manager: UsbManager,
                             val device: UsbDevice)
    @Volatile private var grant: Grant? = null

    private fun enabled(context: Context): Boolean =
        context.getSharedPreferences("usb_management", Context.MODE_PRIVATE).getBoolean("enabled", false)

    private fun permissionAction(context: Context) = context.packageName + ".USB_AUTO_PERMISSION"

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            synchronized(lock) {
                if (intent.action == permissionAction(context)) {
                    val request = pendingPermission ?: return
                    if (intent.getLongExtra(NONCE, 0L) != request.nonce) return
                    pendingPermission = null
                    // Callback is a wake-up only. Recheck current attachment and permission.
                    if (_session.value === request.peer && enabled(context)) syncGrantsLocked()
                    return
                }
                if (intent.action != UsbManager.ACTION_USB_DEVICE_DETACHED &&
                    intent.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
                @Suppress("DEPRECATION")
                val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
                val key = UsbAutoGrantPlan.Key(device.deviceName, device.deviceId)
                generic?.revoke(key.name, key.id)
                attempted.remove(key)
                shizukuAttempted.remove(key)
                if (pendingPermission?.key == key) {
                    pendingPermission?.request?.cancel()
                    pendingPermission = null
                }
                grant?.let { selected ->
                    if (UsbDapProbe.matchesId(device.vendorId, device.productId) &&
                        (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED ||
                         device.deviceName == selected.device.deviceName || device.deviceId == selected.device.deviceId)) {
                        revokeDapLocked()
                    }
                }
                if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) syncGrantsLocked()
            }
        }
    }

    private fun plansLocked(): List<UsbAutoGrantPlan.Device> {
        val context = app ?: return emptyList()
        val dap = UsbDapProbe.manager(context)?.let(UsbDapProbe::find)
        return generic?.list().orEmpty().map { device ->
            val key = UsbAutoGrantPlan.Key(device.deviceName, device.deviceId)
            val dedicatedDap = dap != null && dap.deviceName == key.name && dap.deviceId == key.id
            UsbAutoGrantPlan.Device(key, device.supported || dedicatedDap, device.hasPermission,
                if (dedicatedDap) _dapAllowed.value else device.granted)
        }
    }

    private fun syncGrantsLocked() {
        val context = app ?: return
        val peer = _session.value ?: return
        if (!enabled(context) || !peer.isOpen()) return
        grant?.let { if (!valid(it)) revokeDapLocked() }
        runCatching {
            generic?.prune()
            val devices = plansLocked()
            val keys = devices.mapTo(mutableSetOf()) { it.key }
            attempted.retainAll(keys)
            shizukuAttempted.retainAll(keys)
            // No repeated system prompt or privileged regrant after permission withdrawal.
            devices.filter { it.supported && it.permitted }.forEach { attempted.add(it.key) }
            val dap = UsbDapProbe.manager(context)?.let(UsbDapProbe::find)
            UsbAutoGrantPlan.grants(true, devices).forEach { key ->
                if (dap != null && dap.deviceName == key.name && dap.deviceId == key.id) authorizeDap()
                else generic?.grant(key.name, key.id)
            }
            if (pendingPermission == null && shizukuPending == null && UsbShizukuPermissionBroker.ready()) {
                val key = devices.firstOrNull {
                    it.supported && !it.permitted && it.key !in attempted && it.key !in shizukuAttempted
                }?.key
                if (key != null) {
                    val attached = UsbDapProbe.manager(context)?.deviceList?.get(key.name)
                        ?.takeIf { it.deviceId == key.id }
                    if (attached != null) {
                        shizukuAttempted.add(key)
                        shizukuPending = key
                        worker.execute {
                            val current = synchronized(lock) {
                                _session.value === peer && enabled(context) && shizukuPending == key
                            }
                            if (current) runCatching { UsbShizukuPermissionBroker.tryGrant(context, attached) }
                            main.post {
                                synchronized(lock) {
                                    if (_session.value === peer && shizukuPending == key) {
                                        shizukuPending = null
                                        syncGrantsLocked()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Only foreground settings ask Android when Shizuku isn't available or couldn't grant. */
    fun requestNextPermission(foreground: Boolean) = synchronized(lock) {
        val context = app ?: return@synchronized
        val peer = _session.value ?: return@synchronized
        if (!foreground || !enabled(context) || !peer.isOpen()) return@synchronized
        syncGrantsLocked()
        val devices = runCatching { plansLocked() }.getOrDefault(emptyList())
        pendingPermission?.let { request ->
            val current = devices.firstOrNull { it.key == request.key }
            if (current == null || current.permitted ||
                SystemClock.uptimeMillis() - request.requestedAt >= 60_000L) {
                request.request.cancel()
                pendingPermission = null
            }
        }
        val key = UsbAutoGrantPlan.nextPermission(true, foreground, devices, attempted,
            pendingPermission?.key ?: shizukuPending) ?: return@synchronized
        val manager = UsbDapProbe.manager(context) ?: return@synchronized
        val attached = manager.deviceList[key.name]?.takeIf { it.deviceId == key.id } ?: return@synchronized
        attempted.add(key)
        if (manager.hasPermission(attached)) { syncGrantsLocked(); return@synchronized }
        val nonce = random.nextLong().let { if (it == 0L) 1L else it }
        val intent = Intent(permissionAction(context)).setPackage(context.packageName).putExtra(NONCE, nonce)
        val request = PendingIntent.getBroadcast(context, nonce.toInt(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_CANCEL_CURRENT)
        pendingPermission = PendingPermission(key, nonce, peer, SystemClock.uptimeMillis(), request)
        runCatching { manager.requestPermission(attached, request) }.onFailure {
            request.cancel()
            pendingPermission = null
        }
    }

    /** Master is the sole app-side grant, and each OS grant remains attachment-specific. */
    fun syncIfEnabled(context: Context): Boolean = synchronized(lock) {
        val application = context.applicationContext
        val on = enabled(application)
        runCatching { UsbDefaultHandler.setEnabled(application, on) }
        if (!on) {
            closeLocked()
            return@synchronized false
        }
        val opened = open(application)
        if (opened) syncGrantsLocked()
        opened
    }

    private val monitor = object : Runnable {
        override fun run() {
            synchronized(lock) {
                val current = _session.value ?: return
                val context = app
                if (context == null || !enabled(context) || !current.isOpen()) {
                    closeLocked(); return
                }
                syncGrantsLocked()
                main.postDelayed(this, 1000)
            }
        }
    }

    fun open(context: Context): Boolean = synchronized(lock) {
        val application = context.applicationContext
        if (!enabled(application)) return@synchronized false
        if (_session.value?.isOpen() == true) return@synchronized true
        closeLocked()
        val next = runCatching { UsbPeerSession(listenPort = UsbPeerSession.LOCAL_PORT) }.getOrNull() ?: return@synchronized false
        try {
            val usb = GenericUsbForwarder(application) { enabled(application) }
            next.allowUsb(usb)
            next.allowSerial { request ->
                val id = request.identity
                val dap = grant
                if (dap != null && dap.peer === next && dap.device.deviceName == id.deviceName &&
                    dap.device.deviceId == id.deviceId && valid(dap)) {
                    UsbCdcSerial.open(dap.manager, dap.device, request.coding) { valid(dap) }
                } else usb.openSerial(request)
            }
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                addAction(permissionAction(application))
            }
            ContextCompat.registerReceiver(application, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
            app = application
            generic = usb
            _session.value = next
            syncGrantsLocked()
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
        pendingPermission?.request?.cancel()
        pendingPermission = null
        attempted.clear()
        shizukuAttempted.clear()
        shizukuPending = null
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
