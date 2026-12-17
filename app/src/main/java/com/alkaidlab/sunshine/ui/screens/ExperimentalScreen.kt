package com.alkaidlab.sunshine.ui.screens

import com.alkaidlab.sunshine.i18n.tr
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.alkaidlab.sunshine.ui.components.*
import com.alkaidlab.sunshine.ui.theme.*
import com.alkaidlab.sunshine.ui.viewmodel.SunshineViewModel

@Composable
fun ExperimentalScreen(viewModel: SunshineViewModel, onBack: () -> Unit = {}) {
    var testingController by remember { mutableStateOf(false) }
    if (testingController) { ControllerTestScreen { testingController = false }; return }
    val draft by viewModel.settingsDraft.collectAsState()
    val state by viewModel.virtualScreenState.collectAsState()
    val saveError by viewModel.settingsSaveError.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PagePadding, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item {
            TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
                Icon(Icons.Default.ArrowBack, null); Spacer(Modifier.width(8.dp)); Text(tr("返回设置", "Back to settings"))
            }
            PageHeader(tr("实验性功能", "Experimental features"), tr("全局手柄 / 遥控适配器与第二屏", "Global controller and remote adapter, and second screen"))
        }
        if (saveError != null) item { SectionCard(tr("设置未保存", "Settings not saved"), Icons.Default.ErrorOutline) {
            Text(saveError.orEmpty(), color = AccentRed)
            TextButton(onClick = viewModel::retrySettingsSave) { Text(tr("重试", "Retry")) }
        } }
        item { UsbManagementSettings() }
        item { ControllerSettings { testingController = true } }
        item { SectionCard(tr("三星 DeX", "Samsung DeX"), Icons.Default.DesktopWindows) {
            val enabled = draft?.get("virtual_screen_desktop") == "system"
            SettingSwitch(tr("使用设备原生 DeX", "Use native DeX"), "", enabled, draft != null) {
                viewModel.editSetting("virtual_screen_desktop", if (it) "system" else "sunshine")
            }
            if (enabled) {
            Text(tr("在设置 → 虚拟屏打开“第二屏桌面模式”，再选择设备自带桌面（DeX 等）。默认开启虚拟屏只进行主屏息屏串流。", "Under Settings → Virtual display, enable Second-screen desktop mode and select Device desktop (DeX, etc.). By default, starting a virtual display only streams the main screen with its panel off."),
                color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
            Text(tr("支持 DeX for PC 的手机使用 Sunshine Local DeX，请确认连接。独立 DeX 第二屏按创建时 Moonlight 请求的分辨率运行，保留三星原生主页和任务栏。平板可直接打开系统 DeX 后串流主屏，无需创建第二屏。普通第二屏使用 Sunshine 主页。", "Phones that support DeX for PC use Sunshine Local DeX; confirm the connection when prompted. The separate DeX display uses the resolution Moonlight requests at creation and keeps Samsung's native home and taskbar. Tablets can start system DeX and stream the main display without making a second display. Regular second displays use the Sunshine home screen."),
                color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
            }
        } }
        item { SectionCard(tr("第二屏刷新率", "Second-screen refresh rate"), Icons.Default.Speed) {
            val enabled = draft?.get("experimental_desktop_high_refresh") == "true"
            SettingSwitch(tr("请求高刷新率", "Request high refresh rate"), if (enabled) tr("按 Moonlight 请求帧率配置第二屏，无需更改接收端程序", "Configure the second screen for Moonlight's requested frame rate without changing the client") else "", enabled, draft != null) {
                viewModel.editSetting("experimental_desktop_high_refresh", it.toString())
            }
            if (enabled) {
            Text(tr("例如接收端请求 120 FPS 时，尝试创建 120 Hz 第二屏。显示刷新率与串流帧率分别记录，便于确认实际效果。", "For example, a client request for 120 FPS attempts to create a 120 Hz second screen. Display refresh rate and streaming frame rate are reported separately."),
                color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
            Text(tr("部分较旧系统固定虚拟屏为 60 Hz。此开关请求系统支持的刷新率；串流补帧不会计为桌面刷新率提升。", "Some older systems fix virtual displays at 60 Hz. This asks the system for the supported refresh rate. Repeated streaming frames do not count as a higher desktop refresh rate."),
                color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
            }
        } }
        if (state.active && state.mode == "desktop" && (draft?.get("virtual_screen_desktop") == "system" ||
            draft?.get("experimental_desktop_high_refresh") == "true")) item { SectionCard(tr("当前第二屏", "Current second screen"), Icons.Default.Info) {
            if (state.active && state.mode == "desktop") {
                Text(state.launcher, style = MaterialTheme.typography.titleMedium)
                Text("${state.width} × ${state.height} · ${state.actualRefreshRate} Hz", color = PrimaryCyan)
                Text(tr("请求刷新率：${state.requestedRefreshRate} Hz", "Requested refresh rate: ${state.requestedRefreshRate} Hz"), color = TextSecondary)
                SettingSwitch(tr("关闭主屏面板", "Turn off main display panel"), tr("保留第二屏渲染，退出第二屏时恢复主屏", "Keep the second screen rendering. The main screen comes back when you close the second screen."), state.mainPanelOff, !state.busy) {
                    viewModel.setVirtualScreenPanelOff(it)
                }
                if (state.systemDexMirror && state.displayId == 0)
                    Text(tr("当前串流的是平板主屏 DeX，不是独立第二屏。", "This is the tablet's main-screen DeX session, not a separate second screen."), color = TextSecondary)
                if (state.detail.isNotBlank()) Text(state.detail, color = TextSecondary)
            } else Text(tr("先在设置中打开第二屏桌面模式并连接 Moonlight，再点击首页“开启虚拟屏”。配置在下次开启时生效。", "Enable Second-screen desktop mode in Settings and connect Moonlight, then select Start virtual display on Home. Changes apply the next time you start the virtual display."), color = TextSecondary)
        } }
    }
}
