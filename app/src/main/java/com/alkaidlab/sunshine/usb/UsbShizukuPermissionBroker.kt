package com.alkaidlab.sunshine.usb

import android.content.Context
import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.alkaidlab.sunshine.service.UsbDapProbe
import com.alkaidlab.sunshine.service.IUsbPermissionService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/** Obtains only Sunshine's temporary Android grant for an eligible live USB attachment. */
internal object UsbShizukuPermissionBroker {
    private fun enabled(context: Context): Boolean =
        context.getSharedPreferences("usb_management", Context.MODE_PRIVATE).getBoolean("enabled", false)

    private fun attached(manager: UsbManager, requested: UsbDevice): UsbDevice? =
        manager.deviceList[requested.deviceName]?.takeIf {
            it.deviceId == requested.deviceId && it.vendorId == requested.vendorId &&
                it.productId == requested.productId
        }

    fun ready(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED &&
            Shizuku.getUid() == 2000
    }.getOrDefault(false)

    /** True only when the eligible attachment now has OS permission; false permits the normal UI prompt. */
    fun tryGrant(context: Context, device: UsbDevice): Boolean = try {
        tryGrantChecked(context.applicationContext, device)
    } catch (error: Exception) {
        Log.i("SunshineUsb", "Shizuku USB grant unavailable: " + (error.cause ?: error).javaClass.simpleName)
        false
    } catch (error: LinkageError) {
        Log.i("SunshineUsb", "Shizuku USB API unavailable: " + error.javaClass.simpleName)
        false
    }

    private fun tryGrantChecked(app: Context, device: UsbDevice): Boolean {
        if (!enabled(app)) return false
        val manager = app.getSystemService(UsbManager::class.java) ?: return false
        val current = attached(manager, device) ?: return false
        val dap = UsbDapProbe.find(manager)?.let { it.deviceName == current.deviceName && it.deviceId == current.deviceId } == true
        if (!dap && !GenericUsbForwarder(app).use { it.supports(current) }) return false
        if (manager.hasPermission(current)) return true
        if (!ready()) return false
        val uid = app.applicationInfo.uid
        val direct = runCatching {
            val binder = SystemServiceHelper.getSystemService(Context.USB_SERVICE) ?: error("No USB service binder")
            UsbPermissionReflection(ShizukuBinderWrapper(binder)).grant(app.packageName, uid) {
                if (enabled(app) && ready()) attached(manager, current) else null
            }
        }.onFailure {
            Log.i("SunshineUsb", "App USB reflection unavailable: " + (it.cause ?: it).javaClass.simpleName)
        }
        if (direct.getOrDefault(false) != true || attached(manager, current)?.let(manager::hasPermission) != true) {
            if (!grantInUserService(app, manager, current, uid)) return false
        }
        val granted = enabled(app) && attached(manager, current)?.let(manager::hasPermission) == true
        if (granted) Log.i("SunshineUsb", "Shizuku granted current supported USB attachment")
        return granted
    }

    private fun grantInUserService(app: Context, manager: UsbManager, device: UsbDevice, uid: Int): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper() || !enabled(app) || !ready()) return false
        val main = Handler(Looper.getMainLooper())
        val version = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
        val args = Shizuku.UserServiceArgs(ComponentName(app.packageName, UsbPermissionUserService::class.java.name))
            .daemon(false).processNameSuffix("usb_permission").tag("sunshine-usb-permission")
            .version((version xor (version ushr 32)).toInt())
        val done = AtomicBoolean()
        val started = AtomicBoolean()
        val connected = CountDownLatch(1)
        val service = AtomicReference<IUsbPermissionService?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (!done.get()) service.set(IUsbPermissionService.Stub.asInterface(binder))
                connected.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) {
                service.set(null)
                connected.countDown()
            }
        }
        main.post {
            if (done.get() || !enabled(app) || !ready()) connected.countDown()
            else {
                started.set(true)
                runCatching { Shizuku.bindUserService(args, connection) }.onFailure { connected.countDown() }
            }
        }
        return try {
            if (!connected.await(4, TimeUnit.SECONDS)) {
                Log.i("SunshineUsb", "Shizuku USB permission service bind timed out")
                return false
            }
            val live = attached(manager, device) ?: return false
            if (!enabled(app) || !ready()) return false
            val success = service.get()?.grant(live.deviceName, live.deviceId, live.vendorId, live.productId, uid) == true
            if (!success) Log.i("SunshineUsb", "Shizuku USB permission service did not grant")
            success
        } finally {
            done.set(true)
            main.post {
                if (started.get()) runCatching { Shizuku.unbindUserService(args, connection, true) }
            }
        }
    }
}
