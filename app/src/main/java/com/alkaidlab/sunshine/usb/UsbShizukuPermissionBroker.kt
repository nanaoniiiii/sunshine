package com.alkaidlab.sunshine.usb

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.IBinder
import android.util.Log
import com.alkaidlab.sunshine.service.UsbDapProbe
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
        val binder = SystemServiceHelper.getSystemService(Context.USB_SERVICE) ?: return false
        val iface = Class.forName("android.hardware.usb.IUsbManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, ShizukuBinderWrapper(binder)) ?: return false
        val uid = app.applicationInfo.uid
        val intType = Int::class.javaPrimitiveType!!
        val boolType = Boolean::class.javaPrimitiveType!!
        val api = Class.forName("android.hardware.usb.IUsbManager")
        val extended = api.methods.firstOrNull {
            it.name == "grantDevicePermission" && it.parameterTypes.contentEquals(
                arrayOf(UsbDevice::class.java, String::class.java, intType, boolType),
            )
        }
        // Recheck after reflection and use only the current UsbManager object, never the caller's parcel.
        val live = attached(manager, current) ?: return false
        if (!enabled(app) || !ready()) return false
        if (extended != null) {
            extended.invoke(iface, live, app.packageName, uid, false)
        } else {
            val legacy = api.getMethod("grantDevicePermission", UsbDevice::class.java, intType)
            legacy.invoke(iface, live, uid)
        }
        val granted = enabled(app) && attached(manager, live)?.let(manager::hasPermission) == true
        if (granted) Log.i("SunshineUsb", "Shizuku granted current supported USB attachment")
        return granted
    }
}
