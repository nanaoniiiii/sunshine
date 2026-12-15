package com.alkaidlab.sunshine.ui.components

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.alkaidlab.sunshine.service.UsbDapProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun UsbManagementSettings() {
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { context.getSharedPreferences("usb_management", Context.MODE_PRIVATE) }
    var enabled by remember { mutableStateOf(preferences.getBoolean("enabled", false)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val pointerStatus by com.alkaidlab.sunshine.usb.UsbGlobalPointerAdapter.status.collectAsState()
    val manager = remember(context) { UsbDapProbe.manager(context) }
    val scope = rememberCoroutineScope()
    val action = context.packageName + ".USB_DAP_PERMISSION"

    fun readProbe() {
        val usb = manager ?: return
        val device = UsbDapProbe.find(usb)
        if (!enabled || device == null || !usb.hasPermission(device)) {
            status = "\u672a\u627e\u5230\u5df2\u6388\u6743\u7684 DAPLink"
            return
        }
        busy = true
        scope.launch {
            try {
                val version = withContext(Dispatchers.IO) {
                    runCatching { UsbDapProbe.firmware(usb, device) }.getOrNull()
                }
                if (enabled) status = if (version != null) "DAPLink: " + version
                    else "DAPLink \u672a\u54cd\u5e94\uff0c\u8bf7\u786e\u8ba4 USB \u8fde\u63a5"
            } finally { busy = false }
        }
    }

    DisposableEffect(context, enabled) {
        if (!enabled) onDispose { }
        else {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == action && preferences.getBoolean("enabled", false)) readProbe()
                }
            }
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            onDispose { context.unregisterReceiver(receiver) }
        }
    }

    SectionCard("\u5f00\u53d1\u8005\u9009\u9879", Icons.Default.Build) {
        SettingSwitch("USB \u7ba1\u7406", "手动开启 DAPLink、USB 键鼠／触摸板及中英文文本同步", enabled, !busy) { next ->
            preferences.edit().putBoolean("enabled", next).apply()
            if (!next) com.alkaidlab.sunshine.usb.UsbPeerManager.close()
            com.alkaidlab.sunshine.usb.UsbGlobalPointerAdapter.changed(context)
            enabled = next
            status = ""
        }
        if (enabled) {
            Text(pointerStatus)
            Button(enabled = !busy, onClick = {
                val usb = manager
                val device = usb?.let(UsbDapProbe::find)
                if (usb == null || device == null) {
                    android.util.Log.i("SunshineUsb", "USB manager available: " + (usb != null) +
                        "; USB host feature: " + context.packageManager.hasSystemFeature("android.hardware.usb.host"))
                    status = "\u8bf7\u63a5\u5165\u552f\u4e00\u53d7\u652f\u6301\u7684 DAPLink"
                } else if (usb.hasPermission(device)) {
                    readProbe()
                } else {
                    val request = PendingIntent.getBroadcast(
                        context, 0, Intent(action).setPackage(context.packageName),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                    runCatching { usb.requestPermission(device, request) }.onFailure {
                        status = "USB \u6388\u6743\u8bf7\u6c42\u5931\u8d25"
                    }
                }
            }) { Text("\u8bfb\u53d6 DAPLink \u56fa\u4ef6\u7248\u672c") }
            if (status.isNotBlank()) Text(status)
            UsbHostControls()
            UsbPeerControls()
            GenericUsbControls()
        }
    }
}
