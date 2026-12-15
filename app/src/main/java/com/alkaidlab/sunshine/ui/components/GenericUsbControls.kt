package com.alkaidlab.sunshine.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.alkaidlab.sunshine.usb.UsbPeerManager
import com.alkaidlab.sunshine.usb.UsbShizukuPermissionBroker
import kotlinx.coroutines.delay

/** Read-only status for the master-switch-owned authorization flow. */
@Composable
internal fun GenericUsbControls() {
    val context = LocalContext.current.applicationContext
    val peer by UsbPeerManager.session.collectAsState()
    val dapAllowed by UsbPeerManager.dapAllowed.collectAsState()
    var devices by remember { mutableStateOf(UsbPeerManager.genericDevices(context)) }
    var shizukuReady by remember { mutableStateOf(UsbShizukuPermissionBroker.ready()) }
    LaunchedEffect(peer) {
        while (true) {
            devices = UsbPeerManager.genericDevices(context)
            shizukuReady = UsbShizukuPermissionBroker.ready()
            delay(1000)
        }
    }

    Text("通用 USB 外设（" + devices.size + "）")
    Text(if (shizukuReady) "Shizuku 已授权，自动恢复系统允许的外设权限。"
        else "Shizuku 尚未就绪；等待服务恢复，或由 Android 系统许可。")
    if (peer == null) Text("正在等待本机 USB 会话")
    if (devices.isEmpty()) Text("未发现已连接的 USB 外设")
    devices.forEach { device ->
        key(device.deviceName, device.deviceId) {
            val label = listOfNotNull(device.manufacturerName, device.productName)
                .distinct().joinToString(" ").ifBlank { "USB 外设" }
            val id = "%04x:%04x".format(device.vendorId and 0xffff, device.productId and 0xffff)
            Text("$label ($id)")
            val dap = (device.vendorId and 0xffff) == 0xfaed && (device.productId and 0xffff) == 0x4874
            val authorized = if (dap) dapAllowed else device.granted
            Text(when {
                !dap && !device.supported -> "仅枚举：系统管理或暂不支持，不强制接管"
                authorized -> "已自动长期授权"
                !device.hasPermission -> "等待 Android 或 Shizuku 系统许可"
                else -> "等待自动授权"
            })
        }
    }
}
