package com.alkaidlab.sunshine.usb

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.util.Log
import com.alkaidlab.sunshine.service.IUsbPermissionService
import com.alkaidlab.sunshine.service.UsbDapProbe

/** The ephemeral shell process only grants temporary permission to the installed Sunshine UID. */
class UsbPermissionUserService(private val context: Context) : IUsbPermissionService.Stub() {
    private companion object {
        const val SUNSHINE = "com.alkaidlab.sunshine"
        const val SHELL_UID = 2000
    }

    private fun sunshineUid(): Int = context.packageManager.getApplicationInfo(SUNSHINE, 0).uid

    override fun grant(deviceName: String, deviceId: Int, vendorId: Int, productId: Int, expectedUid: Int): Boolean =
        runCatching {
            val caller = Binder.getCallingUid()
            if (Process.myUid() != SHELL_UID || caller != expectedUid || caller != sunshineUid()) return false
            val manager = context.getSystemService(UsbManager::class.java) ?: return false
            fun current() = manager.deviceList[deviceName]?.takeIf {
                it.deviceId == deviceId && it.vendorId == vendorId && it.productId == productId
            }
            val attached = current() ?: return false
            val dap = UsbDapProbe.find(manager)?.let { it.deviceName == deviceName && it.deviceId == deviceId } == true
            if (!dap && !GenericUsbForwarder(context).use { it.supports(attached) }) return false
            val raw = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, Context.USB_SERVICE) as? IBinder ?: return false
            UsbPermissionReflection.grant(raw, SUNSHINE, caller, ::current)
        }.onFailure {
            Log.i("SunshineUsb", "Shell USB grant unavailable: " + (it.cause ?: it).javaClass.simpleName)
        }.getOrDefault(false)

    override fun destroy() {
        val caller = Binder.getCallingUid()
        if (caller == SHELL_UID || runCatching { caller == sunshineUid() }.getOrDefault(false)) {
            Process.killProcess(Process.myPid())
        }
    }
}

internal object UsbPermissionReflection {
    fun grant(binder: IBinder, packageName: String, uid: Int, verifiedDevice: () -> UsbDevice?): Boolean {
        val api = Class.forName("android.hardware.usb.IUsbManager")
        val proxy = Class.forName("android.hardware.usb.IUsbManager\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder) ?: error("No USB service")
        val intType = Int::class.javaPrimitiveType!!
        val boolType = Boolean::class.javaPrimitiveType!!
        val extended = api.methods.firstOrNull {
            it.name == "grantDevicePermission" && it.parameterTypes.contentEquals(
                arrayOf(UsbDevice::class.java, String::class.java, intType, boolType),
            )
        }
        val legacy = if (extended == null) api.getMethod("grantDevicePermission", UsbDevice::class.java, intType) else null
        val device = verifiedDevice() ?: return false
        if (extended != null) extended.invoke(proxy, device, packageName, uid, false)
        else legacy!!.invoke(proxy, device, uid)
        return true
    }
}
