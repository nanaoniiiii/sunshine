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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.alkaidlab.sunshine.BuildConfig
import com.alkaidlab.sunshine.ui.components.*
import com.alkaidlab.sunshine.ui.theme.*

private const val WEBSITE = "https://nanaoni.tech"
private const val REPOSITORY = "https://github.com/nanaoniiiii/sunshine"
private const val SHIZUKU_RELEASES = "https://github.com/RikkaApps/Shizuku/releases"
private const val SHIZUKU_GUIDE = "https://shizuku.rikka.app/zh-hans/guide/setup/"
private const val SHIZUKU_PLAY = "https://play.google.com/store/apps/details?id=moe.shizuku.privileged.api"

@Composable
fun AboutSection(onVersionTap: () -> Unit = {}) {
    SectionCard(tr("关于", "About"), Icons.Default.Info) {
        Text("Sunshine for Android", style = MaterialTheme.typography.titleLarge)
        Text(BuildConfig.VERSION_NAME, modifier = Modifier.clickable(onClick = onVersionTap), color = PrimaryCyan, style = MaterialTheme.typography.bodyMedium)
        Text(tr("把 Android 手机或平板作为串流主机，在另一块屏幕上接收画面与声音，并通过 Shizuku 实现远程输入。支持 H.264 / HEVC 硬件编码、主屏息屏串流、独立第二屏桌面、设备配对、应用管理与连接诊断。可使用 Moonlight，也可开发兼容串流协议的自定义接收端。", "Use an Android phone or tablet as a streaming host. Receive video and audio on another screen, and control the host through Shizuku. Supports H.264 / HEVC hardware encoding, streaming with the main panel off, a separate second-screen desktop, device pairing, app management, and connection diagnostics. Use Moonlight or build a client that supports the streaming protocol."),
            color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
        Text(tr("作者：七鬼 · nanaoniiiii", "Author: Qigui · nanaoniiiii"), style = MaterialTheme.typography.bodyLarge)
        HelpLink(tr("项目官网 · nanaoni.tech", "Official website · nanaoni.tech"), WEBSITE)
        HelpLink("GitHub · nanaoniiiii/sunshine", REPOSITORY)
        HelpLink(tr("作者 GitHub", "Author's GitHub"), "https://github.com/nanaoniiiii")
    }
}

@Composable
fun FaqScreen(onBack: () -> Unit = {}) {
    var expanded by rememberSaveable { mutableStateOf<String?>("fullscreen") }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PagePadding,
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
                Icon(Icons.Default.ArrowBack, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp)); Text(tr("返回设置", "Back to settings"))
            }
            PageHeader(tr("常见问题", "Frequently asked questions"), tr("全屏、横屏、配对与 Shizuku 授权", "Fullscreen, orientation, pairing, and Shizuku permissions"))
        }
        item { FaqTopic(tr("主屏息屏与第二屏桌面", "Main screen off and second-screen desktop"), expanded == "virtual", { expanded = if (expanded == "virtual") null else "virtual" }) {
            HelpText(tr("先连接 Moonlight，再点击首页“开启虚拟屏”。默认只关闭手机物理面板，接收端继续显示手机原有内容。需要独立桌面时，在设置 → 虚拟屏打开“第二屏桌面模式”，下方才会展开两个桌面选项。点击恢复主屏即可重新亮屏。", "Connect Moonlight first, then tap Start virtual display on Home. By default, only the phone's physical panel turns off; the client still shows the original phone screen. For a separate desktop, go to Settings → Virtual display and enable Second-screen desktop mode. Two desktop options will then appear. Select Restore main screen to turn the panel back on."))
            HelpText(tr("第二屏桌面模式有两项选择：默认全屏 Sunshine，临时作为虚拟屏主页，返回和主页键不会退出；设备系统桌面使用三星 DeX 或设备提供的次级主页，保留系统桌面。分辨率按创建时 Moonlight 的请求设置。平板可以自行开启 DeX 后直接串流主屏。", "Second-screen desktop mode offers two options. The default fullscreen Sunshine desktop becomes the temporary home for the virtual display; Back and Home won't exit it. Device desktop uses Samsung DeX or the device's secondary home and preserves its system desktop. The new display uses Moonlight's requested resolution. Tablets can turn on DeX directly and stream the main screen."))
            HelpText(tr("Sunshine 桌面的“退出桌面”返回手机主屏主页，按当前尺寸维持全屏，保留虚拟屏资源并关闭手机面板继续串流。要关闭整个虚拟屏并恢复面板，请使用主机主页、通知或 Ctrl+Alt+Esc。最后一个接收端断开时自动退出并恢复显示设置。", "Exit desktop in the Sunshine desktop goes to the phone's main home screen, keeps the current fullscreen size and virtual display resources, and turns off the phone's panel while streaming. To close the virtual display entirely and restore the panel, use the host's Home page, its notification, or Ctrl+Alt+Esc. The last client disconnect automatically restores display settings."))
            HelpText(tr("S20+ 当前 Android 13 固件的原生 DeX 竖屏会隐藏部分任务栏按钮。这项未修复，保留三星原生任务栏。", "On the S20+ Android 13 firmware, native DeX in portrait hides some taskbar buttons. This is a known limitation; Sunshine preserves Samsung's original taskbar."))
        } }
        item { FaqTopic(tr("Moonlight 画面不全屏或竖屏变成小块", "Moonlight does not fill the screen, or portrait video appears as a small image"), expanded == "fullscreen", { expanded = if (expanded == "fullscreen") null else "fullscreen" }) {
            HelpText(tr("1. 先核对 Sunshine 主页中该连接的请求分辨率。竖屏内容应请求竖屏宽高（例如 1440×3168），横屏应请求横屏宽高；仅旋转客户端页面不会重新协商视频尺寸。修改 Moonlight 分辨率后退出并重新连接。", "1. Check the connection's requested resolution on Sunshine Home. Request a portrait width and height for portrait content (for example, 1440×3168) and landscape dimensions for landscape content. Simply rotating the client does not renegotiate video size. Reconnect after changing Moonlight's resolution."))
            HelpText(tr("2. 检查客户端的自定义分辨率、交换宽高／自动反转分辨率、屏幕方向／跟随设备旋转、填充刘海区域、视频缩放模式。各 Moonlight 分支的名称与位置可能不同。", "2. Check the client's custom resolution, width/height swapping, auto-reversed resolution, orientation or device rotation, cutout filling, and video scaling. Names and locations vary by Moonlight version."))
            HelpText(tr("3. 手机横竖屏全屏切换：开启 Sunshine“固定画布旋转兼容”，Moonlight 使用与主机匹配的竖屏分辨率（例如 1440×3168），关闭自由旋转／横竖屏自由切换，开启填充刘海区域。将接收端固定为竖屏；阿西西版可开启“竖屏显示模式”，或在串流菜单点“旋转屏幕”切到竖屏。主机视频进入横屏后，随画面转动接收手机即可，触控会同步映射。", "3. For fullscreen rotation on a phone, enable Fixed canvas rotation compatibility in Sunshine. Set Moonlight to a portrait resolution matching the host (for example, 1440×3168), disable free rotation or automatic orientation switching, and enable cutout filling. Keep the client in portrait. The AXIXI build offers a Portrait display mode, or use Rotate screen in the stream menu. If the host rotates to landscape, turn the client phone to match; touch coordinates rotate with the video."))
            HelpText(tr("4. Sunshine 默认按主机显示尺寸采集。主页连接旁的“全屏”按钮会按该连接请求的尺寸调整主机画布；它不能替客户端修改显示选项。同一主机画布只能匹配一个比例，其他比例的连接可能留边。", "4. By default, Sunshine captures at the host display size. Fullscreen on the Home connection card adjusts the host canvas to the requested size; it cannot change client display options. The host has a single canvas aspect ratio, so other clients may see black bars."))
            HelpText(tr("“填充”可能裁掉边缘，“拉伸至全屏”可能使画面变形；保留完整画面时允许黑边。提高码率不能解决宽高比例不匹配。", "Fill can crop the edges, and Stretch to fullscreen can distort the image. Keep black bars to preserve the full image. A higher bitrate does not fix an aspect-ratio mismatch."))
        } }
        item { FaqTopic(tr("横屏异常、方向锁定或退出后恢复", "Landscape issues, orientation lock, or restoring the display"), expanded == "rotation", { expanded = if (expanded == "rotation") null else "rotation" }) {
            HelpText(tr("手机接收端先按上方步骤开启固定画布旋转兼容；电脑接收端可关闭此模式，开启自动旋转，让视频画布直接交换宽高。", "On a phone client, follow the steps above for fixed canvas rotation compatibility. On a desktop client, you can turn it off and enable auto-rotate so the video canvas switches width and height."))
            HelpText(tr("先在 Sunshine“设置 → 画面与流畅度”尝试修改“自动旋转”，设置会自动保存。再检查手机系统中的自动旋转／方向锁定；部分系统另有“允许系统旋转”或类似开关，可尝试切换。选项是否存在取决于系统版本。", "First try changing Auto-rotate in Sunshine → Settings → Video and smoothness. This saves automatically. Then check the phone's system rotation lock. Some systems also offer an Allow system rotation setting; availability depends on system version."))
            HelpText(tr("若找不到对应系统选项，或全屏后方向不正常，先退出所有 Moonlight 串流连接，让 Sunshine 恢复全屏前保存的显示尺寸与旋转设置，再重新连接。只退出其中一路时，其他连接仍在使用主机画布，通常不会恢复。", "If there is no matching system setting, or orientation looks wrong after switching to Fullscreen, disconnect all Moonlight streams. Sunshine can then restore the saved display size and rotation before you reconnect. Disconnecting only one stream usually does not restore settings while other clients still use the host canvas."))
            HelpText(tr("某些桌面或应用本身只支持竖屏（例如部分 OPPO 桌面），强制横屏仍可能居中留白或图标错位。可回到竖屏，或进入支持横屏的应用；全屏按钮不能为这些应用补出横屏布局。", "Some launchers and apps only support portrait, including some OPPO launchers. Forced landscape may leave blank space or misposition icons. Return to portrait or open an app that supports landscape; Fullscreen cannot add a landscape layout to an app."))
        } }
        item { FaqTopic(tr("下载、启动 Shizuku 与授权 Sunshine", "Download, start, and authorize Shizuku"), expanded == "shizuku", { expanded = if (expanded == "shizuku") null else "shizuku" }) {
            HelpLink(tr("Shizuku GitHub 下载与历史版本", "Shizuku downloads and older releases on GitHub"), SHIZUKU_RELEASES)
            HelpLink("Shizuku Google Play", SHIZUKU_PLAY)
            HelpLink(tr("Shizuku 官方启动手册", "Official Shizuku startup guide"), SHIZUKU_GUIDE)
            HelpText(tr("Android 11 及以上：手机连接 Wi-Fi，开启开发者选项、USB 调试与无线调试。在 Shizuku 点击配对，进入系统“无线调试 → 使用配对码配对设备”，保持配对窗口打开，在 Shizuku 通知中输入该配对码，完成后回到 Shizuku 点击启动。", "Android 11 and later: Connect the phone to Wi-Fi, enable Developer options, USB debugging, and Wireless debugging. Tap Pairing in Shizuku. In Android, choose Wireless debugging → Pair device with pairing code. Keep that screen open while entering the code in the Shizuku notification. Then go back to Shizuku and tap Start."))
            HelpText(tr("Android 10 及以下通常需要电脑通过 USB 启动：开启 USB 调试、连接电脑并允许调试授权，然后按 Shizuku 当前版本显示的启动命令操作。本项目要求 Android 10 及以上。", "Android 10 and earlier usually require a computer and USB. Enable USB debugging, connect and authorize your computer, then follow the start command shown in your installed Shizuku version. Sunshine requires Android 10 or later."))
            HelpText(tr("确认 Shizuku 显示服务运行后，回到 Sunshine 主页申请 Shizuku 权限，并在授权弹窗中允许；也可在 Shizuku 的授权应用管理中检查 Sunshine 是否已允许。Shizuku 正在运行不代表 Sunshine 已获得授权。", "Once Shizuku shows that it is running, return to Sunshine Home and grant Shizuku access in the permission dialog. You can also check Sunshine in Shizuku's authorized app list. A running Shizuku service does not mean Sunshine has been authorized."))
            HelpText(tr("授权后，Sunshine 会在输入／显示服务启动前自动准备当前 Shizuku／Stellar 管理器与自身的后台运行：精确识别正在提供服务的管理器，解除其 Android 后台限制并添加电池优化豁免。无需先连接 Moonlight；安装多个管理器时只处理当前一个，未知管理器保留原设置。首次原生 DeX 仍需接受三星的系统确认。", "After authorization, Sunshine prepares itself and the active Shizuku or Stellar manager for background operation before starting input and display services. It removes background restrictions and requests a battery optimization exemption. No Moonlight connection is required. If several managers are installed, only the current one is handled; unknown managers keep their existing settings. Native DeX still needs Samsung's confirmation on first use."))
            HelpText(tr("免 Root 模式重启手机后要重新启动 Shizuku，配对通常不用重做。删除配对记录、撤销调试授权或恢复设置后，可能需要重新配对。", "Without root, start Shizuku again after restarting the phone. You usually do not need to pair again. Removing pairing records, revoking debugging trust, or resetting settings can require a new pairing."))
        } }
        item { FaqTopic(tr("开发者选项：通用设置", "Developer options: General setup"), expanded == "general", { expanded = if (expanded == "general") null else "general" }) {
            HelpEntry(tr("开发者选项", "Developer options"), tr("开启总开关。入口常见于关于手机连续点击版本号，具体以机型为准。", "Turn on the main switch. On most phones, tap the build number several times in About phone. This can vary by device."))
            HelpEntry(tr("USB 调试", "USB debugging"), tr("开启，并允许自己电脑的调试授权。", "Turn it on and approve debugging only for your own computer."))
            HelpEntry(tr("无线调试", "Wireless debugging"), tr("Android 11 及以上用手机本机启动时开启；配对时连接 Wi-Fi。", "Enable this to start Shizuku on the phone without a PC on Android 11 or later. Connect to Wi-Fi to pair."))
            HelpEntry(tr("停用／禁止 ADB 授权超时", "Disable ADB authorization timeout"), tr("如果有，建议开启，减少授权过期。", "If available, turn this on so authorization expires less often."))
            HelpEntry(tr("默认 USB 配置", "Default USB configuration"), tr("插拔线后服务停止时，尝试“无数据传输／仅充电”。", "If the service stops after plugging or unplugging the cable, try No data transfer or Charging only."))
            HelpEntry(tr("后台运行", "Background operation"), tr("允许 Shizuku 和 Sunshine 后台运行；按需开启自启动、取消电池限制，避免清理工具关闭开发者选项或终止服务。", "Allow Shizuku and Sunshine to run in the background. Enable startup or remove battery restrictions as needed. Do not let cleanup tools disable Developer options or stop the service."))
        } }
        item { FaqTopic(tr("各手机系统额外需要注意的设置", "Additional settings by phone manufacturer"), expanded == "brands", { expanded = if (expanded == "brands") null else "brands" }) {
            HelpText(tr("同品牌不同版本的名称、入口和可用开关可能不同。先做通用设置，再按实际问题检查以下项目。", "Names, menus, and available options vary. Start with the general setup, then check the relevant items below."))
            HelpEntry(tr("小米 / Redmi / POCO · MIUI / HyperOS", "Xiaomi / Redmi / POCO · MIUI / HyperOS"), tr("MIUI 检查“USB 调试（安全设置）”，它与普通 USB 调试是两个开关；HyperOS 若仍有此项也优先检查。已启动但执行操作提示权限不足时尤其要核对。旧 MIUI 配对通知异常，可尝试把通知样式改为“Android／原生样式”。", "In MIUI, check USB debugging (Security settings), which is separate from ordinary USB debugging. Check it in HyperOS too if available, especially if Shizuku starts but operations report insufficient permission. On older MIUI, Android-style notifications may help if pairing notifications do not work."))
            HelpEntry(tr("OPPO / 一加 · ColorOS", "OPPO / OnePlus · ColorOS"), tr("ADB 权限受限时，检查并关闭开发者选项中的“权限监控”（如果提供）。若中文界面没有该项，部分版本可尝试通过系统设置或语音助手进入语言设置，临时将本机语言改为英文，再搜索“Permission monitoring”，操作后恢复原语言。这是部分版本的排查办法，不能保证显示该项；仍找不到时按当前系统与 Shizuku 版本说明排查。", "If ADB permissions are limited, look for Permission monitoring under Developer options and turn it off if available. Some builds hide it in Chinese. Try temporarily switching the system language to English and searching for Permission monitoring, then restore the original language. This option is not available on every version; consult your system and Shizuku documentation if needed."))
            HelpEntry(tr("魅族 · Flyme", "Meizu · Flyme"), tr("权限受限时，检查并关闭“Flyme 支付保护”（如果存在）；它可能拦截部分 ADB 操作。", "If permissions are limited, check Flyme payment protection and turn it off if available. It can block some ADB actions."))
            HelpEntry(tr("华为 · EMUI", "Huawei · EMUI"), tr("检查“仅充电模式下允许 ADB 调试”，避免拔掉数据线或切换为仅充电后服务停止。", "Check Allow ADB debugging in charge-only mode so the service does not stop after unplugging or switching to charge-only mode."))
            HelpEntry(tr("三星 · One UI", "Samsung · One UI"), tr("USB 调试灰色或无法开启时，检查“设置 → 安全和隐私 → 自动拦截器（Auto Blocker）”，按需关闭对应阻拦。它可能禁用 USB 调试，也可能阻止安装下载的 APK。", "If USB debugging is disabled or unavailable, check Settings → Security and privacy → Auto Blocker and disable the blocking feature only if needed. It can block USB debugging or installation of downloaded APKs."))
            HelpEntry("vivo / iQOO · OriginOS / Funtouch OS", tr("先按通用设置配置，没有适用于所有版本的统一额外开关。切到系统设置后搜不到配对服务时，检查 Shizuku 后台与网络限制；不要直接照搬 ColorOS 的“关闭权限监控”教程。", "Start with the general setup. There is no single additional setting for all versions. If pairing cannot be found after opening system settings, check Shizuku's background and network restrictions. Do not assume ColorOS instructions to turn off Permission monitoring apply."))
            HelpEntry(tr("Pixel / 原生 Android 等", "Pixel / Stock Android and others"), tr("先按通用设置配置，重点排查无线调试发现、配对、授权及后台运行。", "Follow the general setup, focusing on wireless debugging discovery, pairing, authorization, and background operation."))
        } }
        item { FaqTopic(tr("授权后立即掉权、服务停止或搜不到配对", "Permissions disappear immediately, service stops, or pairing cannot be found"), expanded == "permission", { expanded = if (expanded == "permission") null else "permission" }) {
            HelpText(tr("先区分：Shizuku 服务是否停止、Sunshine 是否未被授权、还是服务已运行但系统拦截某项操作。分别检查 Shizuku 状态、授权应用列表及对应厂商设置；录屏、录音和通知权限还需按 Sunshine 提示单独授予。", "First check whether the Shizuku service stopped, Sunshine is unauthorized, or the system is blocking a specific operation despite a running service. Check Shizuku status, the authorized app list, and manufacturer settings separately. Screen recording, audio capture, and notifications need their own Sunshine permissions."))
            HelpText(tr("配对时一直搜索：允许 Shizuku 后台运行和本地网络访问，保持 Wi-Fi 与无线调试开启，保持系统配对码窗口可见，必要时使用分屏。配对端口与无线调试连接端口不同；配对码过期后重新生成。", "If pairing keeps searching, allow Shizuku to run in the background and access the local network. Keep Wi-Fi, wireless debugging, and the Android pairing code visible. Use split screen if needed. The pairing port is different from the wireless debugging connection port. Generate a new code if it expires."))
            HelpText(tr("授权后立刻失效：检查后台限制、开发者选项是否被清理工具关闭、ADB 授权超时和厂商额外开关。重启 Shizuku 后重新检查 Sunshine 授权。仍失败可从官方 GitHub 或 Google Play 更新 Shizuku；若新版与本机系统不兼容，可按发布说明尝试官方其他版本，并重新启动与授权。", "If authorization immediately stops working, check background restrictions, Developer options, ADB authorization timeout, and manufacturer switches. Restart Shizuku and check Sunshine's authorization again. If this still fails, update Shizuku from its official GitHub or Google Play. If the latest release is incompatible, use the release notes to choose another official version, then restart Shizuku and grant access again."))
            HelpText(tr("换版本不保证解决所有厂商限制。记录手机型号、Android／系统版本、Shizuku 版本和 Sunshine 运行日志，便于定位。", "Changing versions does not fix all manufacturer restrictions. Keep a record of the device model, Android or system version, Shizuku version, and Sunshine logs for troubleshooting."))
        } }
        item { FaqTopic(tr("Sunshine 与 Moonlight 怎么配对", "Pairing Sunshine with Moonlight"), expanded == "pairing", { expanded = if (expanded == "pairing") null else "pairing" }) {
            HelpText(tr("1. 主机与客户端连接同一可互通的局域网，启动 Sunshine，在主页确认服务运行并记下主机 IP。访客 Wi-Fi／AP 隔离可能阻止两端互访。", "1. Connect both devices to a local network where they can reach each other. Start Sunshine and check the service status and host IP shown on Home. Guest Wi-Fi or AP isolation can block connections between devices."))
            HelpText(tr("2. 在 Moonlight 添加该 IP 并点击主机。Moonlight 显示 4 位 PIN 后，在 Sunshine 的配对弹窗或“配对”页输入这 4 位 PIN，确认配对，再选择桌面或应用开始串流。", "2. Add that IP in Moonlight and select the host. When Moonlight displays a 4-digit PIN, enter it in the Sunshine pairing prompt or Devices page. Confirm, then select a desktop or app to start streaming."))
            HelpText(tr("3. 不要把系统无线调试的配对码填到 Sunshine。无线调试配对用于启动 Shizuku；Moonlight 的 4 位 PIN 用于连接 Sunshine，是两个独立流程。", "3. Do not enter Android's wireless debugging pairing code in Sunshine. Wireless debugging pairing starts Shizuku. Moonlight's 4-digit PIN pairs with Sunshine. These are separate steps."))
            HelpText(tr("配对失败时先检查 IP、两端网络、主机服务和待处理配对请求；必要时在客户端删除旧主机记录后重新配对。免 Root 重启后先启动 Shizuku，已有 Moonlight 配对通常无需重做。", "If pairing fails, check the IP, both devices' network access, the host service, and any pending pairing request. Remove the stale host entry in Moonlight before pairing again if needed. Without root, start Shizuku after rebooting. Existing Moonlight pairings usually remain valid."))
        } }
        item { SectionCard(tr("参考与反馈", "References and feedback"), Icons.Default.Link) {
            HelpLink(tr("Shizuku 官方手册", "Official Shizuku guide"), SHIZUKU_GUIDE)
            HelpLink(tr("项目问题反馈 · GitHub Issues", "Report a project issue · GitHub Issues"), "$REPOSITORY/issues")
            Text(tr("厂商设置以本机版本为准。文档更新：2026-10-14。", "Manufacturer settings vary by system version. Documentation updated October 14, 2026."), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        } }
    }
}

@Composable
private fun FaqTopic(title: String, expanded: Boolean, onToggle: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    SectionCard {
        TextButton(onClick = onToggle, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), contentPadding = PaddingValues(0.dp)) {
            Text(title, modifier = Modifier.weight(1f), textAlign = TextAlign.Start, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(12.dp))
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) tr("收起 $title", "Collapse $title") else tr("展开 $title", "Expand $title"), modifier = Modifier.size(24.dp))
        }
        if (expanded) content()
    }
}

@Composable
private fun HelpText(text: String) {
    Text(text, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun HelpEntry(title: String, description: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        HelpText(description)
    }
}

@Composable
private fun HelpLink(title: String, url: String) {
    val uriHandler = LocalUriHandler.current
    TextButton(onClick = { uriHandler.openUri(url) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        contentPadding = PaddingValues(0.dp)) {
        Text(title, modifier = Modifier.weight(1f), textAlign = TextAlign.Start)
        Spacer(Modifier.width(12.dp))
        Icon(Icons.Default.OpenInNew, contentDescription = tr("在浏览器打开", "Open in browser"), modifier = Modifier.size(20.dp))
    }
}
