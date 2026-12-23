package com.alkaidlab.sunshine.ui.screens

import com.alkaidlab.sunshine.i18n.tr
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.alkaidlab.sunshine.BuildConfig
import com.alkaidlab.sunshine.service.StreamDisplayMode
import com.alkaidlab.sunshine.ui.components.*
import com.alkaidlab.sunshine.ui.theme.*
import com.alkaidlab.sunshine.ui.viewmodel.SunshineViewModel
import com.alkaidlab.sunshine.ui.viewmodel.CaptureUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(viewModel: SunshineViewModel, onRequestMediaProjection: () -> Unit,
    onRequestShizuku: () -> Unit, onRequestBatteryOptimization: () -> Unit,
    onOpenPairing: () -> Unit = {}, onToggleTheme: () -> Unit = {}, darkTheme: Boolean = false, onVersionTap: () -> Unit = {}, onExitKeepingService: () -> Unit = {}) {
    val running by viewModel.isServiceRunning.collectAsState()
    val startup by viewModel.serviceStartup.collectAsState()
    val ip by viewModel.serviceIp.collectAsState()
    val vpn by viewModel.serviceVpnIp.collectAsState()
    val ipv6 by viewModel.serviceIpv6.collectAsState()
    val config by viewModel.config.collectAsState()
    val sessions by viewModel.runtimeSessions.collectAsState()
    val fullscreenBusy by viewModel.fullscreenBusy.collectAsState()
    val streamDisplayMode by viewModel.streamDisplayMode.collectAsState()
    val virtualScreen by viewModel.virtualScreenState.collectAsState()
    val perf by viewModel.perf.collectAsState()
    val diagnostics by viewModel.diagnostics.collectAsState()
    val captureState by viewModel.captureUiState.collectAsState()
    val capture = captureState == CaptureUiState.Ready
    val needsConsent = captureState == CaptureUiState.NeedsConsent
    val shizuku by viewModel.isShizukuGranted.collectAsState()
    val audio by viewModel.isAudioRecordGranted.collectAsState()
    val battery by viewModel.isBatteryOptimizedIgnored.collectAsState()
    var moreNetwork by rememberSaveable { mutableStateOf(false) }
    var moreMetrics by rememberSaveable { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PagePadding,
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item { PageHeader("Sunshine", tr("将这台 Android 设备连接到 Moonlight", "Stream this Android device to Moonlight")) {
            FilledTonalIconButton(onClick = onToggleTheme, modifier = Modifier.size(48.dp)) {
                Icon(if (darkTheme) Icons.Default.LightMode else Icons.Default.DarkMode,
                    if (darkTheme) tr("切换为浅色", "Switch to light theme") else tr("切换为深色", "Switch to dark theme"), tint = PrimaryCyan)
            }
        } }
        item {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(if (sessions.isNotEmpty()) tr("正在串流", "Streaming") else if (running && capture) tr("准备好连接了", "Ready to connect") else tr("准备串流", "Get ready to stream"),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.weight(1f))
                        StatusTag(if (running) tr("服务运行中", "Service running") else tr("服务未运行", "Service stopped"),
                            if (running) AccentGreen else AccentOrange)
                    }
                    Text(if (sessions.isNotEmpty()) tr("${sessions.size} 个客户端已连接", "${sessions.size} clients connected")
                        else if (capture) tr("在 Moonlight 中添加下方地址，然后输入配对码。", "Add an address below in Moonlight, then enter the pairing PIN.")
                        else if (needsConsent) tr("先允许屏幕录制，再连接 Moonlight。", "Allow screen recording before connecting from Moonlight.")
                        else tr("正在准备屏幕录制…", "Preparing screen recording…"),
                        color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodyLarge)
                    if (needsConsent) PrimaryButton(onClick = onRequestMediaProjection, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Default.ScreenShare, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp)); Text(tr("允许屏幕录制", "Allow screen recording"))
                    } else if (!capture && !virtualScreen.active) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    // An independent desktop can keep streaming even after
                    // display-0 MediaProjection has ended. Preserve its close
                    // control alongside any fresh capture-consent action.
                    if (virtualScreen.active || (capture && sessions.isNotEmpty())) {
                        PrimaryButton(onClick = viewModel::toggleVirtualScreen,
                            enabled = !virtualScreen.busy && !fullscreenBusy && (virtualScreen.active || shizuku),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Icon(if (virtualScreen.active) Icons.Default.Close else Icons.Default.DesktopWindows, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp)); Text(if (virtualScreen.busy) tr("切换显示中…", "Switching displays…") else if (virtualScreen.active) {
                                if (virtualScreen.mode == "screen_off") tr("恢复主屏", "Restore main screen") else tr("退出虚拟屏", "Close virtual display")
                            } else tr("开启虚拟屏", "Start virtual display"))
                        }
                        if (virtualScreen.active) Text(if (virtualScreen.mode == "screen_off") tr("主屏息屏串流 · 原主屏画面与操作", "Main screen off · Stream and control the main screen")
                            else tr("虚拟屏 ${virtualScreen.width} × ${virtualScreen.height} · ${virtualScreen.launcher}", "Virtual display ${virtualScreen.width} × ${virtualScreen.height} · ${virtualScreen.launcher}"),
                            color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodyMedium)
                        else Text(if (config?.virtualScreenMode == "desktop") tr("第二屏桌面模式已开启 · ${if (config?.virtualScreenDesktop == "system") "设备自带桌面" else "Sunshine 桌面"}", "Second-screen desktop is on · ${if (config?.virtualScreenDesktop == "system") "Device desktop" else "Sunshine desktop"}")
                            else tr("默认息屏串流 · 继续显示手机原有内容", "Default screen-off streaming · Keep the phone's original content"), color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodyMedium)
                        if (virtualScreen.busy && virtualScreen.detail.isNotBlank())
                            Text(virtualScreen.detail, color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodyMedium)
                        if (virtualScreen.error != null)
                            Text(virtualScreen.error.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        if (virtualScreen.error?.contains("Shizuku 显示服务未能启动") == true)
                            TextButton(onClick = {
                                val manager = com.alkaidlab.sunshine.service.ShizukuServiceBootstrap.managerPackage
                                    ?: "moe.shizuku.privileged.api"
                                val launch = context.packageManager.getLaunchIntentForPackage(manager)
                                try { checkNotNull(launch); context.startActivity(launch) } catch (_: Exception) {
                                    android.widget.Toast.makeText(context, tr("请打开正在提供授权的 Shizuku／Stellar 管理器", "Open the Shizuku or Stellar manager currently providing authorization"), android.widget.Toast.LENGTH_LONG).show()
                                }
                            }) { Text(tr("打开授权管理器后重试", "Open permission manager and retry")) }
                    } else if (capture) PrimaryButton(onClick = onOpenPairing, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Default.AddLink, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp)); Text(tr("配对新设备", "Pair a new device"))
                    }
                    if (running && startup.keepAlive) {
                        OutlinedButton(onClick = onExitKeepingService, modifier = Modifier.fillMaxWidth()) {
                            Text(tr("退出界面，保留串流", "Close UI, keep streaming"))
                        }
                    }
                    if (!virtualScreen.active && virtualScreen.error != null && (!capture || sessions.isEmpty()))
                        Text(virtualScreen.error.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        item { SectionCard(tr("连接地址", "Connection addresses"), Icons.Default.Wifi) {
            AddressRow(tr("局域网", "Local network"), ip.takeUnless { it == "127.0.0.1" }, tr("请连接 Wi-Fi 或以太网", "Connect to Wi-Fi or Ethernet"))
            TextButton(onClick = { moreNetwork = !moreNetwork }, contentPadding = PaddingValues(0.dp)) {
                Text(if (moreNetwork) tr("收起其他连接方式", "Hide more connection options") else tr("其他连接方式", "More connection options"))
                Icon(if (moreNetwork) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            }
            if (moreNetwork) {
                AddressRow("VPN / Tailscale", vpn, tr("未检测到虚拟网卡", "No virtual network interface detected"))
                AddressRow("IPv6", ipv6 ?: config?.ipv6Address, tr("未分配公网 IPv6", "No public IPv6 address assigned"))
                Text(tr("跨网连接需要双方网络可达，并允许相应端口通过防火墙。也可使用 Tailscale 地址连接。", "Both devices must be reachable across networks, and the firewall must allow the relevant ports. You can also connect with a Tailscale address."),
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                Text(tr("串流端口 ${config?.port ?: "47989"} · 管理端口 ${config?.webPort ?: "47990"}", "Streaming port ${config?.port ?: "47989"} · Management port ${config?.webPort ?: "47990"}"),
                    style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
        } }
        item { SectionCard(tr("串流状态", "Stream status"), Icons.Default.ShowChart, action = {
            StreamDisplayModeToggle(streamDisplayMode, !fullscreenBusy && !virtualScreen.busy, viewModel::setStreamDisplayMode)
        }) {
            Text(if (virtualScreen.active && virtualScreen.sunshineDesktop)
                    tr("Sunshine 桌面 · 始终跟随 Moonlight 请求；此开关仅影响主屏模式", "Sunshine desktop always uses the Moonlight request. This toggle affects the main screen.")
                else if (streamDisplayMode == StreamDisplayMode.DEFAULT) tr("默认 · 使用主机当前分辨率", "Default · Use the host's current resolution")
                else tr("全屏 · 跟随 Moonlight 请求的尺寸和比例", "Fullscreen · Match the size and aspect ratio Moonlight requests"),
                color = TextSecondary, style = MaterialTheme.typography.bodySmall)
            if (sessions.isEmpty()) {
                Text(tr("等待客户端连接", "Waiting for a client"), style = MaterialTheme.typography.titleMedium)
                Text(tr("连接后显示画面规格、送帧率和延迟数据。", "Resolution, frame rate, and latency appear after a client connects."), color = TextSecondary,
                    style = MaterialTheme.typography.bodyMedium)
            } else {
                sessions.forEach { session ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(session.clientName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            StatusTag(session.codec)
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("${session.width} × ${session.height} · ${session.fps} FPS",
                                color = TextSecondary, modifier = Modifier.weight(1f))
                        }
                        val target = diagnostics?.frames?.targets?.firstOrNull { it.threadId == session.videoThreadId }
                        val native = diagnostics?.video?.firstOrNull { it.threadId == session.videoThreadId }
                        if (native != null && native.requestedWidth > 0 && native.requestedHeight > 0) {
                            val differs = session.width != native.requestedWidth || session.height != native.requestedHeight
                            val note = if (streamDisplayMode == StreamDisplayMode.FULLSCREEN && differs)
                                tr(" · 当前尺寸未匹配", " · Current size does not match") else ""
                            Text(tr("Moonlight 请求：${native.requestedWidth} × ${native.requestedHeight}$note", "Moonlight request: ${native.requestedWidth} × ${native.requestedHeight}$note"),
                                color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(tr("送帧 ${target?.let { "%.1f".format(it.measuredFps) } ?: "—"} FPS", "Output ${target?.let { "%.1f".format(it.measuredFps) } ?: "—"} FPS"), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                            Text(tr("GPU送帧 ${target?.gpuHandoffMs?.let { "%.2f".format(it) } ?: "—"} ms", "GPU handoff ${target?.gpuHandoffMs?.let { "%.2f".format(it) } ?: "—"} ms"), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                            Text("RTT ${native?.controlRttMs?.toString() ?: "—"} ms", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                            Text(tr("请求 ${native?.requestedBitrateKbps?.takeIf { it > 0 }?.let { "%.1f".format(it / 1000.0) } ?: "—"} Mbps", "Requested ${native?.requestedBitrateKbps?.takeIf { it > 0 }?.let { "%.1f".format(it / 1000.0) } ?: "—"} Mbps"), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                        }
                        session.appName?.let { Text(it, color = TextSecondary, style = MaterialTheme.typography.bodySmall) }

                    }
                }
                TextButton(onClick = { moreMetrics = !moreMetrics }, contentPadding = PaddingValues(0.dp)) {
                    Text(if (moreMetrics) tr("收起诊断数据", "Hide diagnostics") else tr("查看诊断数据", "Show diagnostics"))
                    Icon(if (moreMetrics) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                }
                if (moreMetrics) diagnostics?.let { d ->
                    Text(tr("各路 RTT 来自各自的串流控制通道，不包含画面捕获、编码和显示耗时。", "Each RTT comes from its stream's control channel and excludes capture, encoding, and display time."),
                        color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                    Text(tr("ICMP 探测 RTT：", "ICMP probe RTT: ") + (perf.networkLatencyMs?.let { "%.1f ms".format(it) }
                        ?: if (perf.networkProbeIp == null) tr("未取得可用的客户端地址或回应", "No usable client address or response") else tr("未取得新回应，样本已过期", "No new response; sample expired")),
                        color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                    d.frames.targets.forEachIndexed { index, target ->
                        Text(tr("第 ${index + 1} 路 · ${target.width} × ${target.height} · 实际送帧 ${"%.1f".format(target.measuredFps)} FPS · 上限 ${target.effectiveFps} FPS", "Stream ${index + 1} · ${target.width} × ${target.height} · output ${"%.1f".format(target.measuredFps)} FPS · cap ${target.effectiveFps} FPS"),
                            color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(tr("各路送帧合计 ${"%.1f".format(d.frames.targets.sumOf { it.measuredFps })} 帧/秒", "Combined output ${"%.1f".format(d.frames.targets.sumOf { it.measuredFps })} FPS"),
                        color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                    Text(tr("GPU P95 ${"%.2f".format(d.frames.handoffP95Ms)} ms · 合并帧 ${d.frames.coalescedFrames}", "GPU P95 ${"%.2f".format(d.frames.handoffP95Ms)} ms · coalesced frames ${d.frames.coalescedFrames}"),
                        color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                    Text(tr("音频排队 ${"%.1f".format(d.audio.queuedMs)} ms · 总发送 ${"%.1f".format(d.perf.bitrateKbps / 1000.0)} Mbps", "Audio queue ${"%.1f".format(d.audio.queuedMs)} ms · total sent ${"%.1f".format(d.perf.bitrateKbps / 1000.0)} Mbps"),
                        color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                    d.video.forEach { v ->
                        Text(v.encoder, style = MaterialTheme.typography.bodyMedium)
                        Text(tr("发送队列 ${v.queueFrames} 帧 · 丢弃 ${v.queueDroppedFrames} 帧 · FEC ${v.fecPercentage}%", "Send queue ${v.queueFrames} frames · dropped ${v.queueDroppedFrames} frames · FEC ${v.fecPercentage}%"),
                            color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                        Text(tr("编码→输出 P95 ${v.submitToOutputP95Ms?.let { "%.1f".format(it) } ?: "—"} ms · 发送 P95 ${v.frameSendP95Ms?.let { "%.1f".format(it) } ?: "—"} ms", "Encode → output P95 ${v.submitToOutputP95Ms?.let { "%.1f".format(it) } ?: "—"} ms · send P95 ${v.frameSendP95Ms?.let { "%.1f".format(it) } ?: "—"} ms"),
                            color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        } }
        item { SectionCard(tr("设备准备", "Device setup"), Icons.Default.VerifiedUser) {
            PermissionRow(tr("屏幕录制", "Screen recording"), tr("捕获并传输设备画面", "Capture and stream this device's screen"), capture, onRequestMediaProjection)
            Divider(color = CardBorder)
            PermissionRow(tr("远程控制", "Remote control"), tr("Shizuku 授权后自动准备输入与虚拟屏后台服务", "Shizuku authorization prepares input and virtual display background services"), shizuku, onRequestShizuku)
            Divider(color = CardBorder)
            PermissionRow(tr("后台运行", "Background operation"), tr("允许 Sunshine 忽略电池优化", "Allow Sunshine to ignore battery optimization"), battery, onRequestBatteryOptimization)
            Divider(color = CardBorder)
            PermissionRow(tr("音频录制", "Audio recording"), tr("用于传输应用媒体声音", "Stream media audio from apps"), audio, null)
        } }
        item { Text(BuildConfig.VERSION_NAME, modifier = Modifier.clickable(onClick = onVersionTap), color = TextSecondary, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun AddressRow(title: String, value: String?, unavailable: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(value) { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(1800); copied = false } }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            Text(value ?: unavailable, style = MaterialTheme.typography.titleMedium,
                fontFamily = if (value != null) FontFamily.Monospace else FontFamily.Default)
        }
        if (value != null) IconButton(onClick = { clipboard.setText(AnnotatedString(value)); copied = true }) {
            Icon(if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                if (copied) tr("已复制$title 地址", "Copied $title address") else tr("复制$title 地址", "Copy $title address"), tint = PrimaryCyan)
        }
    }
}

@Composable
private fun Metric(label: String, value: String, unit: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Monospace)
        Text(unit, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PermissionRow(title: String, description: String, granted: Boolean, onAction: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(if (granted) Icons.Default.CheckCircleOutline else Icons.Default.RadioButtonUnchecked,
            null, tint = if (granted) AccentGreen else AccentOrange, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
        }
        if (granted) Text(tr("已就绪", "Ready"), color = AccentGreen, style = MaterialTheme.typography.labelMedium)
        else if (onAction != null) TextButton(onClick = onAction) { Text(tr("设置", "Settings")) }
        else Text(tr("未授权", "Not granted"), color = AccentOrange, style = MaterialTheme.typography.labelMedium)
    }
}
