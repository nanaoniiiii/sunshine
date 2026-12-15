package com.alkaidlab.sunshine.usb

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle

internal object UsbDefaultHandler {
    private fun component(context: Context) = ComponentName(context, UsbDefaultHandlerActivity::class.java)

    /** Pass true only for USB master AND explicit default-handler opt-in. Android owns the actual association. */
    fun setEnabled(context: Context, enabled: Boolean) {
        val manager = context.packageManager
        val component = component(context)
        val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        if (manager.getComponentEnabledSetting(component) != state) {
            manager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
        }
    }

    fun enabled(context: Context): Boolean =
        context.packageManager.getComponentEnabledSetting(component(context)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun matches(device: UsbDevice): Boolean =
        (device.vendorId == 0xfaed && device.productId == 0x4874) ||
            (device.vendorId == 0x303a && device.productId == 0x1001)
}

/** Android may resolve USB attach here if the user selected Sunshine in the system picker. */
class UsbDefaultHandlerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED ||
                !UsbDefaultHandler.enabled(this) ||
                !getSharedPreferences("usb_management", Context.MODE_PRIVATE).getBoolean("enabled", false)) return
            val attached = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            } ?: return
            if (!UsbDefaultHandler.matches(attached)) return
            val manager = getSystemService(UsbManager::class.java) ?: return
            val current = manager.deviceList[attached.deviceName] ?: return
            if (current.deviceId != attached.deviceId || current.vendorId != attached.vendorId ||
                current.productId != attached.productId || !manager.hasPermission(current)) return
            UsbPeerManager.syncIfEnabled(applicationContext)
        } catch (_: RuntimeException) {
            // Malformed intents or an unplug racing the system attach callback never grant access.
        } finally {
            finish()
        }
    }
}
