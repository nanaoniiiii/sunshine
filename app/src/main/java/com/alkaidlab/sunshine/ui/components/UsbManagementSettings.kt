package com.alkaidlab.sunshine.ui.components

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import com.alkaidlab.sunshine.usb.UsbGlobalPointerAdapter
import com.alkaidlab.sunshine.usb.UsbPeerManager
import kotlinx.coroutines.delay
import rikka.shizuku.Shizuku

@Composable
internal fun UsbManagementSettings() {
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { context.getSharedPreferences("usb_management", Context.MODE_PRIVATE) }
    var enabled by remember { mutableStateOf(preferences.getBoolean("enabled", false)) }
    val pointerStatus by UsbGlobalPointerAdapter.status.collectAsState()
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current

    LaunchedEffect(enabled) {
        UsbPeerManager.syncIfEnabled(context)
        if (enabled) {
            // Existing Shizuku grant is reused. If unavailable, the normal Android USB
            // prompt can be requested only while the settings window really has focus.
            delay(800)
            while (true) {
                UsbPeerManager.requestNextPermission(
                    owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && view.hasWindowFocus())
                delay(750)
            }
        }
    }

    SectionCard("开发者选项", Icons.Default.Build) {
        SettingSwitch("USB 管理",
            "开启即长期授权当前可信本机对端使用受支持的 USB 设备；优先使用已授权 Shizuku。关闭即停止转发。", enabled, true) { next ->
            preferences.edit().putBoolean("enabled", next).apply()
            UsbPeerManager.syncIfEnabled(context)
            UsbGlobalPointerAdapter.changed(context)
            enabled = next
            if (next) runCatching {
                if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED &&
                    !Shizuku.shouldShowRequestPermissionRationale()) Shizuku.requestPermission(1001)
            }
        }
        if (enabled) {
            Text("支持的外设会自动授权，Android 不允许时才显示系统许可提示；对端只能在本机使用配对令牌访问。")
            Text("DAPLink／通用 USB 可改变目标设备状态，仅向可信对端提供令牌。不会自动执行调试或烧录命令。")
            Text(pointerStatus)
            UsbHostControls()
            UsbPeerControls()
            GenericUsbControls()
        }
    }
}
