package com.alkaidlab.sunshine.usb

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Binder
import android.os.IBinder
import android.os.Bundle
import android.os.Process
import android.util.Log
import com.alkaidlab.sunshine.service.IUsbPermissionService

/** The ephemeral shell process only grants temporary permission to the installed Sunshine UID. */
class UsbPermissionUserService(private val context: Context) : IUsbPermissionService.Stub() {
    private companion object {
        const val SUNSHINE = "com.alkaidlab.sunshine"
        const val SHELL_UID = 2000
    }

    private fun sunshineUid(): Int = context.packageManager.getApplicationInfo(SUNSHINE, 0).uid

    override fun grant(deviceName: String, deviceId: Int, vendorId: Int, productId: Int, expectedUid: Int): Boolean =
        grantChecked(deviceName, deviceId, vendorId, productId, expectedUid)

    private fun grantChecked(deviceName: String, deviceId: Int, vendorId: Int, productId: Int, expectedUid: Int): Boolean {
        var stage = "validate-caller"
        val caller = Binder.getCallingUid()
        val identity = Binder.clearCallingIdentity()
        return try {
            if (Process.myUid() != SHELL_UID || caller != expectedUid || caller != sunshineUid()) return false
            stage = "resolve-usb-binder"
            val raw = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, Context.USB_SERVICE) as? IBinder ?: return false
            val usb = UsbPermissionReflection(raw)
            // App-context UsbManager may attach Sunshine's package attribution to a shell
            // call. Enumerate with the platform binder directly; this method accepts no package.
            fun list() = usb.devicesInShell()
            fun current(devices: Map<String, UsbDevice>) = devices[deviceName]?.takeIf {
                it.deviceId == deviceId && it.vendorId == vendorId && it.productId == productId
            }
            stage = "list-live-usb-devices"
            val devices = list()
            val attached = current(devices) ?: return false
            stage = "check-device-policy"
            val dap = vendorId == 0xfaed && productId == 0x4874 &&
                devices.values.count { it.vendorId == vendorId && it.productId == productId } == 1
            if (!dap && !GenericUsbForwarder.supportsDevice(attached)) return false
            stage = "resolve-grant-signature"
            usb.grant(SUNSHINE, caller) {
                stage = "recheck-live-attachment"
                current(list()).also { stage = "invoke-temporary-grant" }
            }
        } catch (error: Exception) {
            val cause = error.cause ?: error
            Log.i("SunshineUsb", "Shell USB grant unavailable at $stage: ${cause.javaClass.simpleName}", error)
            false
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    override fun destroy() {
        val caller = Binder.getCallingUid()
        if (caller == SHELL_UID || runCatching { caller == sunshineUid() }.getOrDefault(false)) {
            Process.killProcess(Process.myPid())
        }
    }
}

internal class UsbPermissionReflection(binder: IBinder) {
    private val api = Class.forName("android.hardware.usb.IUsbManager")
    private val proxy = Class.forName("android.hardware.usb.IUsbManager\$Stub")
        .getMethod("asInterface", IBinder::class.java).invoke(null, binder) ?: error("No USB service")

    // This compatibility path runs only in the authorized shell user service, not the Android app process.
    @android.annotation.SuppressLint("SoonBlockedPrivateApi")
    fun devicesInShell(): Map<String, UsbDevice> {
        check(Process.myUid() == 2000)
        val devices = Bundle()
        api.getMethod("getDeviceList", Bundle::class.java).invoke(proxy, devices)
        return synchronized(shellUsbDecodeLock) {
            val activityThread = Class.forName("android.app.ActivityThread")
            val thread = activityThread.getMethod("currentActivityThread").invoke(null)
            val systemFlag = if (thread != null && activityThread.getMethod("isSystem").invoke(null) == true) {
                activityThread.getDeclaredField("mSystemThread").apply { isAccessible = true }
            } else null
            // Shizuku starts its dedicated client via ActivityThread.systemMain().
            // UsbDevice expects a remote serial-reader binder everywhere except
            // system_server. Temporarily identify this shell as a client only
            // while unparceling the service's reply; never read its serial number.
            systemFlag?.setBoolean(thread, false)
            try {
                @Suppress("DEPRECATION")
                devices.keySet().mapNotNull { key ->
                    devices.getParcelable<UsbDevice>(key)?.let { key to it }
                }.toMap()
            } finally {
                systemFlag?.setBoolean(thread, true)
            }
        }
    }

    fun grant(packageName: String, uid: Int, verifiedDevice: () -> UsbDevice?): Boolean {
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

    private companion object {
        val shellUsbDecodeLock = Any()
    }
}
