package com.alkaidlab.sunshine.ui.screens

import com.alkaidlab.sunshine.i18n.tr
import com.alkaidlab.sunshine.i18n.AppLanguage
import com.alkaidlab.sunshine.i18n.SunshineLanguage
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.alkaidlab.sunshine.data.EncoderCapability
import com.alkaidlab.sunshine.service.HostMediaMuteStatus
import com.alkaidlab.sunshine.ui.components.*
import com.alkaidlab.sunshine.ui.theme.*
import com.alkaidlab.sunshine.ui.viewmodel.SunshineViewModel

@Composable
fun SettingsScreen(viewModel: SunshineViewModel, onOpenLogs: () -> Unit = {}, onFollowSystemTheme: () -> Unit = {},
    onOpenFaq: () -> Unit = {}, onOpenExperimental: () -> Unit = {},
    experimentalUnlocked: Boolean = false, onVersionTap: () -> Unit = {}) {
    val context = LocalContext.current
    val language by SunshineLanguage.state.collectAsState()
    var languageMenu by remember { mutableStateOf(false) }
    fun languageName(option: AppLanguage): String = when (option) {
        AppLanguage.SYSTEM -> tr("跟随系统", "System default")
        AppLanguage.CHINESE -> "简体中文"
        AppLanguage.ENGLISH -> "English"
    }
    val config by viewModel.config.collectAsState()
    val draft by viewModel.settingsDraft.collectAsState()
    val saving by viewModel.configSaving.collectAsState()
    val saveError by viewModel.settingsSaveError.collectAsState()
    val startup by viewModel.serviceStartup.collectAsState()
    val hostMute by viewModel.hostMediaMuteEnabled.collectAsState()
    val hostMuteSaving by viewModel.hostMediaMuteSaving.collectAsState()
    val hostMuteError by viewModel.hostMediaMuteSaveError.collectAsState()
    val hostMuteStatus by viewModel.hostMediaMuteStatus.collectAsState()

    val startupSaving by viewModel.instantConnectSaving.collectAsState()
    val startupError by viewModel.instantConnectError.collectAsState()
    val captureStatus by viewModel.captureStartupStatus.collectAsState()
    var advanced by rememberSaveable { mutableStateOf(false) }
    var restart by remember { mutableStateOf(false) }
    val current = draft
    val errors = current?.errors().orEmpty()
    val focusManager = LocalFocusManager.current
    var focusedInputBounds by remember { mutableStateOf<Rect?>(null) }
    var pageOrigin by remember { mutableStateOf(Offset.Zero) }
    fun edit(key: String, value: String) = viewModel.editSetting(key, value)
    @Composable fun number(label: String, hint: String, key: String) {
        NumberSetting(label, hint, current?.get(key).orEmpty(), errors[key], onChange = { edit(key, it) },
            onCommit = { viewModel.finishSettingEdit(key) }, onFocusBounds = { focusedInputBounds = it })
    }

    Column(Modifier.fillMaxSize().onGloballyPositioned { pageOrigin = it.boundsInRoot().topLeft }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                focusedInputBounds?.let { bounds ->
                    if (!bounds.contains(down.position + pageOrigin)) focusManager.clearFocus()
                }
            }
        }) {
        LazyColumn(Modifier.weight(1f), contentPadding = PagePadding,
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            item { PageHeader(tr("设置", "Settings"), tr("调整画面、编码器与连接策略", "Manage video, encoders, and connections")) }
            item { SectionCard(tr("语言", "Language"), Icons.Default.Language) {
                Box {
                    OutlinedButton(onClick = { languageMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(languageName(language.choice), modifier = Modifier.weight(1f))
                        Icon(Icons.Default.ExpandMore, contentDescription = tr("选择语言", "Choose language"))
                    }
                    DropdownMenu(expanded = languageMenu, onDismissRequest = { languageMenu = false }) {
                        AppLanguage.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(languageName(option)) }, onClick = {
                                languageMenu = false
                                if (SunshineLanguage.select(context, option))
                                    (context as? android.app.Activity)?.recreate()
                            })
                        }
                    }
                }
            } }
            item { SectionCard(tr("服务与启动", "Service and startup"), Icons.Default.PowerSettingsNew) {
                SettingSwitch(tr("开机即连", "Start at boot"), tr("开机首次解锁后自动运行服务并准备录屏，无需打开 Sunshine 主页", "Start the service and prepare screen capture after the first unlock. No need to open Sunshine."), startup.instantConnect, !startupSaving) {
                    viewModel.setInstantConnect(it)
                }
                if (startupSaving) Text(tr("正在保存并准备后台授权…", "Saving and preparing background permissions…"), color = TextSecondary)
                if (startupError != null) Text(startupError.orEmpty(), color = AccentRed)
                if (startup.instantConnect) {
                    Text(captureStatus, color = PrimaryCyan, style = MaterialTheme.typography.bodyMedium)
                    Text(tr("录屏失效时按串流请求恢复；其他投屏工具使用期间等待，结束后重新准备。", "Recover screen capture on the next stream request. If another app is casting, wait until it stops."), color = TextSecondary,
                        style = MaterialTheme.typography.bodyMedium)
                }
                SettingSwitch(tr("服务常驻与异常恢复", "Keep service running"), tr("保留运行通知并隐藏 Sunshine 主界面的最近任务卡片，避免部分系统划掉任务时杀死串流；仍可从启动器或通知打开。主动停止服务时不自行重开", "Keep the service notification and hide the Sunshine UI card from Recents to avoid vendor-specific swipe-to-kill behavior. Reopen from the launcher or notification. Manually stopping it disables recovery."),
                    startup.keepAlive, !startupSaving && !startup.instantConnect) { viewModel.setServiceStartup(keepAlive = it) }
                Text(tr("开机即连包含服务常驻。首次启用需完成后台录屏与悬浮窗授权；每次录屏都向系统申请新会话，新版 Android 或厂商系统可能仍需确认。小米等设备还需允许自启动及后台运行。远程操作仍需 Shizuku 可用。", "Start at boot also keeps the service running. Grant background screen capture and overlay permissions on first use. Android may require consent again for a new capture session. On Xiaomi and some other devices, allow autostart and background activity. Remote input still requires Shizuku."),
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
            } }
            item { SectionCard(tr("音频", "Audio"), Icons.Default.VolumeOff) {
                SettingSwitch(tr("串流时主机静音", "Mute host during streaming"),
                    tr("主屏串流开始采集声音后静音本机媒体，最后一个连接断开时恢复。独立桌面不改变主屏媒体音量。手动取消静音将覆盖本次自动静音。",
                        "Mute local media when main-display audio capture starts; restore after the last client leaves. Independent desktop does not change main-display media volume. Manually unmuting overrides automatic mute for this stream."),
                    hostMute, !hostMuteSaving) { viewModel.setHostMediaMute(it) }
                val note = when (hostMuteStatus) {
                    HostMediaMuteStatus.IDLE -> null
                    HostMediaMuteStatus.MUTED -> tr("本机媒体已静音", "Local media muted")
                    HostMediaMuteStatus.ALREADY_MUTED -> tr("本机原已静音，不会修改", "Media was already silent; left unchanged")
                    HostMediaMuteStatus.USER_OVERRIDE -> tr("已检测到手动取消静音，本次串流不再自动静音", "Manual unmute detected; automatic mute is suspended for this stream")
                    HostMediaMuteStatus.ROUTE_CHANGED -> tr("检测到音频设备变化，为避免影响其他设备，未继续自动调整。请检查媒体音量。", "Audio output changed. No further automatic adjustment was made to avoid affecting another device. Check media volume.")
                    HostMediaMuteStatus.UNAVAILABLE -> tr("当前系统或音频设备不支持自动静音，请手动调整。", "Automatic mute is unavailable on this system or audio device. Adjust media volume manually.")
                    HostMediaMuteStatus.RESTORE_FAILED -> tr("未能确认媒体静音已恢复，请检查音量。", "Could not confirm media mute restoration. Check media volume.")
                }
                if (hostMuteError != null) Text(hostMuteError.orEmpty(), color = AccentRed)
                if (note != null) Text(note, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
            } }
            if (saveError != null) item { SectionCard(tr("设置未保存", "Settings not saved"), Icons.Default.ErrorOutline) {
                Text(saveError.orEmpty(), color = AccentRed, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { viewModel.retrySettingsSave() }, enabled = !saving) { Text(tr("重试", "Retry")) }
            } }
            if (current == null) item { SectionCard {
                Text(tr("正在读取设备设置…", "Loading device settings…"), color = TextSecondary)
                TextButton(onClick = { viewModel.fetchAll() }) { Text(tr("重新读取", "Reload")) }
            } } else {
                item { SectionCard(tr("视频编码", "Video encoding"), Icons.Default.Memory) {
                    EncoderChoice(tr("H.264 编码器", "H.264 encoder"), current["encoder_h264"], config?.encoderOptions.orEmpty().filter { it.mime == "video/avc" }, true) { edit("encoder_h264", it) }
                    EncoderChoice(tr("H.265 / HEVC 编码器", "H.265 / HEVC encoder"), current["encoder_hevc"], config?.encoderOptions.orEmpty().filter { it.mime == "video/hevc" }, true) { edit("encoder_hevc", it) }
                    Text(tr("自动：优先使用系统默认编码器，启动失败后尝试其他编码器。指定编码器失败时提示切换。", "Auto uses the system default encoder first and tries others if it fails. If a manually selected encoder fails, Sunshine prompts you to switch."),
                        style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    SettingSwitch(tr("允许 HEVC", "Allow HEVC"), tr("客户端可以请求 H.265 编码", "Allow clients to request H.265 encoding"), current["hevc_mode"] != "disabled") { edit("hevc_mode", if (it) "enabled" else "disabled") }
                } }
                item { SectionCard(tr("画面与流畅度", "Display and frame rate"), Icons.Default.SlowMotionVideo) {
                    number(tr("帧率上限", "Frame rate limit"), "FPS · 15–240", "max_stream_fps")
                    Text(tr("主屏分辨率与比例在首页“串流状态”右侧选择：默认跟随手机，全屏跟随 Moonlight。独立 Sunshine 桌面始终跟随 Moonlight 请求。", "Choose Default or Fullscreen under Streaming status for the main display. The independent Sunshine desktop always uses the Moonlight request."),
                        style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    SettingSwitch(tr("静态画面持续补帧", "Repeat frames on static content"), tr("关闭可减少静止画面的送帧；遇到停顿时请开启", "Turn off to send fewer frames for static content. Turn on if playback stutters."), current.checked("repeat_frames"), true) { edit("repeat_frames", it.toString()) }
                    SettingSwitch(tr("串流内显示鼠标指针", "Draw remote cursor in stream"), tr("适合 Quest 等不显示本地光标的客户端；若出现双指针请关闭。触摸操作时隐藏。", "Use for clients such as Quest that do not display a local cursor. Turn off if you see two cursors. Hidden during touch input."), current["remote_cursor_overlay"] == "true") { edit("remote_cursor_overlay", it.toString()) }
                } }
                item { SectionCard(tr("虚拟屏", "Virtual display"), Icons.Default.DesktopWindows) {
                    val mode = current["virtual_screen_mode"]
                    SettingSwitch(tr("第二屏桌面模式", "Independent desktop"), tr("默认关闭：开启虚拟屏只关闭手机面板，继续显示主机内容；打开此项才使用独立桌面", "Off by default. The phone panel turns off while streaming the host display. Turn this option on to use a separate desktop."), mode == "desktop", true) {
                        edit("virtual_screen_mode", if (it) "desktop" else "screen_off")
                    }
                    if (mode == "desktop") {
                        val systemDesktop = current["virtual_screen_desktop"] == "system"
                        Column(Modifier.fillMaxWidth().padding(start = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(tr("桌面模式选项", "Desktop mode"), style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                RadioButton(selected = !systemDesktop, onClick = { edit("virtual_screen_desktop", "sunshine") })
                                Text(tr("全屏 Sunshine 桌面（默认）", "Fullscreen Sunshine desktop (default)"))
                            }
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                RadioButton(selected = systemDesktop, onClick = { edit("virtual_screen_desktop", "system") })
                                Text(tr("设备自带桌面（DeX 等）", "Device desktop (DeX and others)"))
                            }
                            Text(if (systemDesktop) tr("使用三星 DeX 或本机提供的系统次级桌面，保留系统主页和任务栏。设备必须提供对应能力。", "Use Samsung DeX or your device's secondary desktop, with its home screen and taskbar. Requires device support.")
                                else tr("Sunshine 临时作为虚拟屏主页，返回和主页键不会退出。“退出桌面”返回手机主屏，保留虚拟屏与全屏息屏串流。", "Sunshine acts as the virtual display's home screen. Back and Home won't exit it. Use Exit desktop to return to the phone display and continue streaming with the panel off."),
                                color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                            number(tr("虚拟屏显示密度", "Virtual display density"), "DPI · 120–640", "virtual_screen_density")
                        }
                    } else Text(tr("主屏息屏串流：Moonlight 显示手机原有主页与应用，只关闭手机物理屏幕面板。", "Screen-off streaming shows the phone's home screen and apps in Moonlight while turning off only the physical panel."), color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                    Text(tr("配置在下次点击首页“开启虚拟屏”时应用。第二屏按 Moonlight 请求的分辨率创建；最后一个连接结束时恢复显示。", "Changes apply the next time you start the virtual display. It uses the resolution requested by Moonlight. The display is restored after the last client disconnects."), color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                } }
                item { SectionCard(tr("码率与缓冲", "Bitrate and buffering"), Icons.Default.Speed) {
                    number(tr("最小码率", "Minimum bitrate"), "Kbps · 1000–150000", "min_bitrate")
                    number(tr("最大码率", "Maximum bitrate"), "Kbps · 1000–150000", "max_bitrate")
                    number(tr("音频缓冲", "Audio buffer"), "ms · 20–100", "audio_buffer_ms")
                    SettingSwitch(tr("Wi-Fi 低延迟模式", "Low-latency Wi-Fi"), tr("连接期间请求低延迟模式，可能增加耗电", "Request low latency while connected. May increase power use."), current.checked("wifi_low_latency"), true) { edit("wifi_low_latency", it.toString()) }
                } }
                item { SectionCard(tr("网络与服务", "Network and service"), Icons.Default.SettingsEthernet) {
                    SettingSwitch(tr("IPv4 + IPv6 双栈", "IPv4 and IPv6 dual stack"), tr("允许通过可达的 IPv6 地址连接", "Allow incoming connections over reachable IPv6 addresses"), current["address_family"] == "both", true) { edit("address_family", if (it) "both" else "ipv4") }
                    TextButton(onClick = { advanced = !advanced }, contentPadding = PaddingValues(0.dp)) {
                        Text(if (advanced) tr("收起高级选项", "Hide advanced options") else tr("高级选项", "Advanced options"))
                        Icon(if (advanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                    }
                    if (advanced) {
                        number(tr("串流端口", "Streaming port"), tr("更改后需要重启服务", "Requires a service restart"), "port")
                        number(tr("管理端口", "Management port"), tr("更改后需要重启服务", "Requires a service restart"), "web_port")
                        OutlinedButton(onClick = { restart = true }, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Icon(Icons.Default.RestartAlt, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp)); Text(tr("重启服务", "Restart service"))
                        }
                    }
                } }
                item { SectionCard(tr("外观", "Appearance"), Icons.Default.Palette) {
                    TextButton(onClick = onFollowSystemTheme) { Text(tr("恢复跟随系统外观", "Follow system theme")) }
                } }
            }
                item { SectionCard(tr("维护", "Maintenance"), Icons.Default.Build) {
                    TextButton(onClick = onOpenFaq, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Default.HelpOutline, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(12.dp)); Text(tr("常见问题", "FAQ"), modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Start)
                        Icon(Icons.Default.ChevronRight, null)
                    }
                    TextButton(onClick = onOpenLogs, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Terminal, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(12.dp)); Text(tr("运行日志", "Logs"), modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Start)
                        Icon(Icons.Default.ChevronRight, null)
                    }
                } }
                item { AboutSection(onVersionTap) }
                item { AppUpdateCard() }
                if (experimentalUnlocked) item { SectionCard(tr("实验性功能", "Experimental features"), Icons.Default.Science) {
                    TextButton(onClick = onOpenExperimental, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Science, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(12.dp)); Text(tr("实验性功能", "Experimental features"), modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Start)
                        Icon(Icons.Default.ChevronRight, null)
                    }
                } }
        }
    }
    if (restart) AlertDialog(onDismissRequest = { restart = false }, title = { Text(tr("重启 Sunshine 服务？", "Restart the Sunshine service?")) },
        text = { Text(tr("正在连接的客户端会断开。重启后应用当前设置。", "Connected clients will disconnect. Current settings take effect after the restart.")) },
        confirmButton = { TextButton(onClick = { viewModel.restartServer(); restart = false }) { Text(tr("重启", "Restart")) } },
        dismissButton = { TextButton(onClick = { restart = false }) { Text(tr("取消", "Cancel")) } })
}

@Composable
private fun NumberSetting(label: String, hint: String, value: String, error: String?, onChange: (String) -> Unit,
    onCommit: () -> Unit, onFocusBounds: (Rect?) -> Unit) {
    val focusManager = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    var bounds by remember { mutableStateOf(Rect.Zero) }
    DisposableEffect(Unit) {
        onDispose { if (focused) { onFocusBounds(null); onCommit() } }
    }
    OutlinedTextField(value, onChange, modifier = Modifier.fillMaxWidth()
        .onGloballyPositioned { bounds = it.boundsInRoot(); if (focused) onFocusBounds(bounds) }
        .onFocusChanged { state ->
            if (state.isFocused) { focused = true; onFocusBounds(bounds) }
            else if (focused) { focused = false; onFocusBounds(null); onCommit() }
        }, label = { Text(label) },
        singleLine = true, isError = error != null,
        supportingText = { Text(error ?: hint) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        shape = MaterialTheme.shapes.small)
}

@Composable
private fun EncoderChoice(label: String, selected: String, options: List<EncoderCapability>, enabled: Boolean, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Box(Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { expanded = true }, enabled = enabled,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) {
                Text(if (selected == "auto") tr("自动 · 系统默认优先", "Auto · Prefer system default") else selected, modifier = Modifier.weight(1f),
                    color = if (enabled) TextPrimary else TextSecondary, style = MaterialTheme.typography.bodyMedium)
                Icon(Icons.Default.ExpandMore, null)
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.widthIn(max = 360.dp)) {
                DropdownMenuItem(text = { Text(tr("自动 · 系统默认优先", "Auto · Prefer system default")) }, onClick = { onSelect("auto"); expanded = false })
                options.distinctBy { it.name }.forEach { option ->
                    DropdownMenuItem(text = { Column { Text(option.name, style = MaterialTheme.typography.bodyMedium)
                        Text(if (option.hardware) tr("硬件编码器", "Hardware encoder") else tr("软件编码器", "Software encoder"), color = TextSecondary, style = MaterialTheme.typography.bodySmall) } },
                        onClick = { onSelect(option.name); expanded = false })
                }
            }
        }
        if (selected != "auto" && options.none { it.name == selected })
            Text(tr("此设备未列出该编码器，请切换选项。", "This encoder is not listed on this device. Choose another option."), color = AccentOrange, style = MaterialTheme.typography.bodyMedium)
    }
}
