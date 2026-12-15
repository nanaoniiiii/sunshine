package com.alkaidlab.sunshine.ui.components

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.alkaidlab.sunshine.usb.GenericUsbForwarder
import com.alkaidlab.sunshine.usb.UsbPeerManager
import com.alkaidlab.sunshine.usb.UsbPeerSession
import kotlinx.coroutines.delay

/** Enumeration is read-only; each supported attachment requires a separate user grant. */
@Composable
internal fun GenericUsbControls() {
    val context = LocalContext.current.applicationContext
    val peer by UsbPeerManager.session.collectAsState()
    val action = context.packageName + ".GENERIC_USB_PERMISSION"
    var devices by remember { mutableStateOf(UsbPeerManager.genericDevices(context)) }
    var selected by remember(peer) { mutableStateOf<GenericUsbForwarder.Device?>(null) }
    var pendingPermission by remember(peer) { mutableStateOf<GenericUsbForwarder.Device?>(null) }
    var status by remember { mutableStateOf("") }
    val usb = remember(context) { context.getSystemService(UsbManager::class.java) }

    fun refresh() { devices = UsbPeerManager.genericDevices(context) }

    fun grant(device: GenericUsbForwarder.Device, expected: UsbPeerSession) {
        status = if (UsbPeerManager.authorizeGeneric(device.deviceName, device.deviceId, expected))
            "已长期授权该设备，拔出或关闭会话时撤销"
        else "设备已断开、没有系统权限或接口不支持转发"
        refresh()
    }

    LaunchedEffect(peer) {
        while (true) {
            refresh()
            delay(1000)
        }
    }

    DisposableEffect(context, peer) {
        val expected = peer
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != action) return
                val device = pendingPermission ?: return
                pendingPermission = null
                if (expected != null && UsbPeerManager.session.value === expected &&
                    usb?.deviceList?.get(device.deviceName)?.let {
                        it.deviceId == device.deviceId && usb.hasPermission(it)
                    } == true) {
                    grant(device, expected)
                } else {
                    status = "系统未授权，或设备／会话已更换"
                    refresh()
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            context.unregisterReceiver(receiver)
        }
    }

    Text("通用 USB 外设（" + devices.size + "）")
    Text("显示 Android 已识别的 USB 外设。仅支持的接口可逐一授权；不强制卸载系统驱动。")
    if (peer == null) Text("开启本机／USB ADB 会话后，可向当前可信对端授权。")
    if (devices.isEmpty()) Text("未发现已连接的 USB 外设")
    devices.forEach { device ->
        key(device.deviceName, device.deviceId) {
            val label = listOfNotNull(device.manufacturerName, device.productName)
                .distinct().joinToString(" ").ifBlank { "USB 外设" }
            val id = "%04x:%04x".format(device.vendorId and 0xffff, device.productId and 0xffff)
            Text("$label ($id)")
            val dap = (device.vendorId and 0xffff) == 0xfaed && (device.productId and 0xffff) == 0x4874
            if (dap) {
                Text("DAPLink 使用上方专用授权")
            } else if (!device.supported) {
                Text("仅枚举：由系统管理或暂不支持的设备／接口")
            } else {
                Text(if (device.granted) "已授权当前对端" else "未授权转发")
                Button(enabled = peer != null && pendingPermission == null, onClick = {
                    if (device.granted) {
                        UsbPeerManager.revokeGeneric(device.deviceName, device.deviceId)
                        status = "已停止转发 $label"
                        refresh()
                    } else selected = device
                }) { Text(if (device.granted) "停止转发 $id" else "授权转发 $id") }
            }
        }
    }

    selected?.let { device ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text("授权当前 USB 设备？") },
            text = { Text("对端将能够向该设备的受支持接口发送和读取 USB 数据，可能改变设备状态。仅授权可信对端；不会自动连接、烧录或卸载系统驱动。") },
            dismissButton = { Button(onClick = { selected = null }) { Text("取消") } },
            confirmButton = {
                Button(onClick = {
                    selected = null
                    val expected = peer
                    val manager = usb
                    val attached = manager?.deviceList?.get(device.deviceName)
                    if (expected == null || manager == null || attached == null ||
                        attached.deviceId != device.deviceId) {
                        status = "设备或会话已断开"
                    } else if (manager.hasPermission(attached)) {
                        grant(device, expected)
                    } else {
                        pendingPermission = device
                        val intent = Intent(action).setPackage(context.packageName)
                        val request = PendingIntent.getBroadcast(context, device.deviceId, intent,
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                        runCatching { manager.requestPermission(attached, request) }.onFailure {
                            pendingPermission = null
                            status = "无法请求系统 USB 权限"
                        }
                    }
                }) { Text("长期授权选中设备") }
            }
        )
    }
    if (status.isNotBlank()) Text(status)
}