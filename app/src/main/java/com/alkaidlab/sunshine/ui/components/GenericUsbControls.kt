package com.alkaidlab.sunshine.ui.components

import com.alkaidlab.sunshine.i18n.tr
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

    Text(tr("通用 USB 外设（${devices.size}）", "USB peripherals (${devices.size})"))
    Text(if (shizukuReady) tr("Shizuku 已授权，自动恢复系统允许的外设权限。", "Shizuku is authorized. Android-permitted device access is restored automatically.")
        else tr("Shizuku 尚未就绪；等待服务恢复，或由 Android 系统许可。", "Shizuku is not ready. Wait for it to recover or grant permission through Android."))
    if (peer == null) Text(tr("正在等待本机 USB 会话", "Waiting for a local USB session"))
    if (devices.isEmpty()) Text(tr("未发现已连接的 USB 外设", "No connected USB peripherals found"))
    devices.forEach { device ->
        key(device.deviceName, device.deviceId) {
            val label = listOfNotNull(device.manufacturerName, device.productName)
                .distinct().joinToString(" ").ifBlank { tr("USB 外设", "USB peripheral") }
            val id = "%04x:%04x".format(device.vendorId and 0xffff, device.productId and 0xffff)
            Text("$label ($id)")
            val dap = (device.vendorId and 0xffff) == 0xfaed && (device.productId and 0xffff) == 0x4874
            val authorized = if (dap) dapAllowed else device.granted
            Text(when {
                !dap && !device.supported -> tr("仅枚举：系统管理或暂不支持，不强制接管", "Listed only: system-managed or unsupported, so it is not taken over")
                authorized -> tr("已自动长期授权", "Persistent access granted automatically")
                !device.hasPermission -> tr("等待 Android 或 Shizuku 系统许可", "Waiting for Android or Shizuku permission")
                else -> tr("等待自动授权", "Waiting for automatic authorization")
            })
        }
    }
}
