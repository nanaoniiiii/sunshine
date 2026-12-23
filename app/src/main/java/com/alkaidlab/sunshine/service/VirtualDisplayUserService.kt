package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.i18n.tr
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.*
import android.view.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Shell-owned display adapter, launched by Sunshine's existing Shizuku authorization. */
class VirtualDisplayUserService(context: Context) : ISunshineDisplayController.Stub() {
    // Shizuku 12.x instantiates user services with Class.newInstance(), while
    // newer starters can supply Context. Both paths use the same shell adapter.
    constructor() : this(legacySystemContext())

    companion object {
        private fun legacySystemContext(): Context {
            val type = Class.forName("android.app.ActivityThread")
            val activityThread = type.getMethod("currentActivityThread").invoke(null)
                ?: type.getMethod("systemMain").invoke(null)
            return type.getMethod("getSystemContext").invoke(activityThread) as Context
        }
    }

    private val shell = context.createPackageContext("com.android.shell", Context.CONTEXT_IGNORE_SECURITY)
    private val thread = HandlerThread("Sunshine-Virtual-Display").apply { start() }
    private val handler = Handler(thread.looper)
    private val virtualAudio = VirtualPlaybackAudio(shell)
    private var display: VirtualDisplay? = null
    private var nativeDexMirror: NativeDexMirror? = null
    private var localDex: SamsungLocalDex? = null
    private var standaloneDex: SamsungStandaloneDex? = null
    private var dexRouteDetail = ""
    private var dexSize: DexResolutionOverride? = null
    private var dexDefaultSize: FullscreenDisplay.Size? = null
    private var desktopDensity = 240
    private val desktopComponent = ComponentName("com.alkaidlab.sunshine", "com.alkaidlab.sunshine.ui.VirtualDesktopActivity")
    private var guardedDisplayId = -1
    private var homeComponents = emptySet<String>()
    private var lastHomeFailure = 0L
    private var homeSuppressedUntil = 0L
    private var owner: IBinder? = null
    private val died = IBinder.DeathRecipient { destroy() }
    private val platformPanel = AndroidMainPanelPower(shell)
    private val mainPanel = MainPanelPower {
        val capturedDisplayId = nativeDexMirror?.source?.displayId ?: display?.display?.displayId
        platformPanel.resolve(allowLogicalPower = mode == "desktop" && capturedDisplayId != null && capturedDisplayId > 0)
    }
    private var wake: PowerManager.WakeLock? = null
    private var virtualWake: PowerManager.WakeLock? = null
    private var desktopBefore: String? = null
    private var settingsChanged = false
    private var launcher = ""
    private var mode = ""
    private var input: Any? = null
    private var inject: java.lang.reflect.Method? = null
    private var requestedRefreshRate = 60
    private var refreshRateRequestSupported = false
    private var dexRequested = false
    private var dexActive = false
    private var displayOptions: VirtualDisplayOptions.Selection? = null
    private val details = mutableListOf<String>()

    @Synchronized override fun attachOwner(owner: IBinder) {
        if (this.owner == owner) return
        owner.linkToDeath(died, 0)
        try { this.owner?.unlinkToDeath(died, 0) } catch (_: Exception) {}
        this.owner = owner
    }

    override fun setUiLanguage(english: Boolean) {
        com.alkaidlab.sunshine.i18n.SunshineLanguage.setServiceLanguage(english)
    }

    @Synchronized override fun createDisplay(width: Int, height: Int, density: Int, surface: Surface, mode: String, owner: IBinder,
        fps: Int, systemDesktop: Boolean, highRefresh: Boolean): Int {
        require(width in 240..8192 && height in 240..8192 && density in 120..640)
        require(fps in 15..240)
        require(mode == "desktop")
        check(surface.isValid)
        val nativeSamsung = systemDesktop && Build.MANUFACTURER.equals("samsung", true)
        try {
            if (!(nativeSamsung && NativeDexMirror.activeDisplay(shell) != null))
                requireDisplayUserUnlocked(shell, tr("请先解锁主机，再创建虚拟屏", "Unlock the host before creating a virtual display"))
        } catch (error: Exception) {
            android.util.Log.e("SunshineVirtualScreen", "Desktop unlock/display preflight failed", error)
            throw error
        }
        // A prepared local receiver must survive the switch from primary capture to its DeX mirror.
        val preparedLocal = localDex
        val preparedStandalone = standaloneDex
        val preparedSize = dexSize
        val preparedDefaultSize = dexDefaultSize
        val preparedSettings = settingsChanged
        localDex = null
        standaloneDex = null
        dexSize = null
        settingsChanged = false
        val preparedDetail = dexRouteDetail
        try { closeDisplay() } catch (error: Exception) {
            android.util.Log.e("SunshineVirtualScreen", "Desktop previous-display cleanup failed", error)
            throw error
        } finally {
            localDex = preparedLocal; standaloneDex = preparedStandalone; dexSize = preparedSize
            settingsChanged = preparedSettings; dexRouteDetail = preparedDetail; dexDefaultSize = preparedDefaultSize
        }
        var stage = "prepare"
        try {
            this.mode = mode
            desktopDensity = density
            disableAndroidDesktop()
            details.clear()
            if (nativeSamsung && dexRouteDetail.isNotBlank()) details.add(dexRouteDetail)
            dexRequested = nativeSamsung
            dexActive = false
            requestedRefreshRate = if (highRefresh) fps else 60
            if (nativeSamsung) {
                var nativeDisplay = NativeDexMirror.activeDisplay(shell)
                if (nativeDisplay == null && NativeDexMirror.hasExternalConnection(shell)) {
                    try {
                        nativeDexRequest(1)
                        for (attempt in 0 until 30) {
                            nativeDisplay = NativeDexMirror.activeDisplay(shell)
                            if (nativeDisplay != null) break
                            Thread.sleep(100)
                        }
                        if (nativeDisplay == null) { nativeDexRequest(2); details.add(tr("系统尚未进入 DeX，继续尝试第二屏桌面", "Android has not entered DeX. Trying the secondary desktop.")) }
                    } catch (e: Exception) { details.add(tr("系统 DeX 进入请求未完成：${(e.cause ?: e).message}", "Android did not enter DeX: ${(e.cause ?: e).message}")) }
                }
                if (nativeDisplay != null) {
                    // Fail rather than silently scaling a fixed-size desktop or substituting
                    // a plain virtual display after a native DeX size request was rejected.
                    if (nativeDisplay.displayId > 0 && displaySize(nativeDisplay) != FullscreenDisplay.Size(width, height))
                        applyDexSize(nativeDisplay, width, height)
                    try {
                        nativeDexMirror = NativeDexMirror.create(nativeDisplay, width, height, surface)
                        attachOwner(owner)
                        if (nativeDisplay.displayId == Display.DEFAULT_DISPLAY)
                            wake = (shell.getSystemService(Context.POWER_SERVICE) as PowerManager)
                                .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "Sunshine:TabletDexAwake").apply { acquire() }
                        dexActive = true
                        launcher = if (nativeDisplay.displayId == Display.DEFAULT_DISPLAY) tr("三星原生 DeX（平板主屏）", "Native Samsung DeX (tablet screen)") else tr("三星原生 DeX", "Native Samsung DeX")
                        refreshRateRequestSupported = false
                        details.add(if (standaloneDex != null) tr("使用平板主屏原生 DeX，并非独立第二屏；退出恢复本次切换", "Using native DeX on the tablet screen, not a separate display. Exiting restores the previous mode.")
                            else if (nativeDisplay.displayId == Display.DEFAULT_DISPLAY) tr("串流已开启的平板主屏 DeX；退出保留原有模式", "Streaming the existing tablet DeX screen. Exiting keeps its current mode.")
                            else if (localDex != null) tr("正在串流无 HDMI 的本机原生 DeX；退出将关闭本次本机接收端", "Streaming local native DeX without HDMI. Exiting closes this local receiver.")
                            else tr("正在串流系统 DeX 第二屏；退出串流不会关闭原有 DeX 会话", "Streaming the secondary DeX display. Ending the stream does not close the existing DeX session."))
                        return nativeDisplay.displayId
                    } catch (e: Exception) {
                        try { nativeDexMirror?.close() } catch (_: Exception) {}
                        nativeDexMirror = null
                        throw IllegalStateException(tr("系统 DeX 采集未连接：${(e.cause ?: e).message}", "Could not connect DeX capture: ${(e.cause ?: e).message}"), e)
                    }
                }
            }
            val options = VirtualDisplayOptions.select(
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
                Build.VERSION.SDK_INT, ::flag,
                { Process.myUid() == 0 || shell.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
            )
            displayOptions = options
            if (!options.trusted) details.add(tr("当前系统已使用兼容虚拟屏模式", "Using virtual display compatibility mode"))
            stage = "virtual display allocation"
            display = createSurfaceDisplay(width, height, density, surface, options.flags)
                ?: error(tr("系统未创建虚拟屏", "Android did not create a virtual display"))
            stage = "wake-lock and owner setup"
            attachOwner(owner)
            wake = (shell.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "Sunshine:VirtualScreen").apply { acquire() }
            virtualWake = (shell.createDisplayContext(display!!.display).getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "Sunshine:VirtualDisplayAwake").apply { acquire() }
            val id = display!!.display.displayId
            stage = "launch secondary home"
            if (systemDesktop) {
                check(startSystemDesktop(id)) { tr("本机没有可用的系统第二屏桌面，请选择全屏 Sunshine 模式", "No system desktop is available for the secondary display. Choose Fullscreen Sunshine mode.") }
                if (dexRequested) details.add(tr("使用系统次级主页，当前不是原生 DeX", "Using Android’s secondary home, not native DeX"))
            } else {
                check(startDesktop(id)) { tr("无法启动虚拟屏桌面", "Could not start the virtual desktop") }
                guardHome(id)
            }
            if (requestedRefreshRate > 60 && !refreshRateRequestSupported)
                details.add(tr("此系统未提供虚拟屏刷新率请求接口，保留系统显示模式", "This system does not accept virtual display refresh-rate requests. Using the system display mode."))
            return id
        } catch (e: Throwable) {
            android.util.Log.e("SunshineVirtualScreen", "Desktop creation failed during " + stage, e)
            try { closeDisplay() } catch (cleanup: Exception) { e.addSuppressed(cleanup) }
            throw IllegalStateException(DisplayFailureMessage.from(e), e)
        }
    }

    private fun flag(name: String): Int = try { DisplayManager::class.java.getDeclaredField(name).getInt(null) } catch (_: Exception) { 0 }

    private fun createSurfaceDisplay(width: Int, height: Int, density: Int, surface: Surface, flags: Int): VirtualDisplay? {
        val manager = shell.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        refreshRateRequestSupported = false
        // Android 14+ exposes a requested refresh rate. Older adapters may only
        // advertise a fixed 60 Hz mode; changing encoder FPS cannot change that.
        try {
            val configType = Class.forName("android.hardware.display.VirtualDisplayConfig")
            val builderType = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")
            val builder = builderType.getConstructor(String::class.java, Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).newInstance("Sunshine Virtual Screen", width, height, density)
            builderType.getMethod("setFlags", Int::class.javaPrimitiveType).invoke(builder, flags)
            builderType.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
            builderType.getMethod("setRequestedRefreshRate", Float::class.javaPrimitiveType).invoke(builder, requestedRefreshRate.toFloat())
            val config = builderType.getMethod("build").invoke(builder)
            val result = manager.javaClass.getMethod("createVirtualDisplay", configType)
                .invoke(manager, config) as? VirtualDisplay
            if (result != null) { refreshRateRequestSupported = true; return result }
        } catch (_: NoSuchMethodException) {
            // Preserve the normal desktop on Android versions without this API.
        } catch (_: ClassNotFoundException) {
        } catch (e: Exception) { details.add(tr("高刷新率请求未应用：${(e.cause ?: e).message}", "High refresh rate was not applied: ${(e.cause ?: e).message}")) }
        return manager.createVirtualDisplay("Sunshine Virtual Screen", width, height, density, surface, flags, null, handler)
    }

    @Synchronized override fun blankMainScreen(owner: IBinder): Boolean {
        requireDisplayUserUnlocked(shell, tr("请先解锁主机", "Unlock the host first"))
        closeDisplay()
        try {
            mode = "screen_off"
            launcher = tr("原主屏画面", "Main screen")
            attachOwner(owner)
            disableAndroidDesktop()
            wake = (shell.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "Sunshine:MainScreenStreaming").apply { acquire() }
            mainPanel.blank()
            return true
        } catch (e: Exception) {
            try { closeDisplay() } catch (cleanup: Exception) { e.addSuppressed(cleanup) }
            throw IllegalStateException(DisplayFailureMessage.from(e), e)
        }
    }

    @Synchronized override fun setMainPanelOff(off: Boolean): Boolean {
        check(mode == "desktop" && (display != null || nativeDexMirror != null)) { tr("请先创建独立第二屏", "Create an independent secondary display first") }
        check(owner?.isBinderAlive == true) { tr("串流宿主已退出", "Streaming host has exited") }
        if (off) requireDisplayUserUnlocked(shell, tr("请先解锁主机", "Unlock the host first"))
        val primaryDex = nativeDexMirror?.takeIf { it.source.displayId == Display.DEFAULT_DISPLAY }
        if (off && primaryDex != null && !(shell.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive) {
            val power = shell.getSystemService(Context.POWER_SERVICE) as PowerManager
            try {
                PowerManager::class.java.getMethod("wakeUp", Long::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java)
                    .invoke(power, SystemClock.uptimeMillis(), 2, "Sunshine:DesktopStream")
            } catch (_: Exception) { command("input", "keyevent", "KEYCODE_WAKEUP") }
        }
        // Preserve the virtual display, owner watch and wake resources. Putting
        // display 0 to sleep would let OEM policies demote active stream workers.
        if (off) mainPanel.blank() else mainPanel.restore()
        if (off && primaryDex != null) handler.postDelayed({
            synchronized(this) {
                if (mainPanel.isBlanked && nativeDexMirror === primaryDex && owner?.isBinderAlive == true)
                    try { mainPanel.reapplyBlank() } catch (e: Exception) { android.util.Log.e("SunshineDesktopControls", "Cannot reapply panel blanking", e) }
            }
        }, 250)
        return true
    }

    // A Shizuku UserService has no registered Android application process. The
    // platform shell commands use the supported external-provider/activity path.
    private fun command(vararg args: String, timeoutSeconds: Long = 3): String {
        val process = ProcessBuilder(*args).redirectErrorStream(true).start()
        try {
            check(process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) { tr("${args.take(2).joinToString(" ")} 系统操作超时", "Android command timed out: ${args.take(2).joinToString(" ")}") }
            val output = process.inputStream.bufferedReader().readText().take(8192)
            check(process.exitValue() == 0 && !output.contains("SecurityException")) { output }
            return output.trim()
        } finally { process.destroy() }
    }
    private fun setting(key: String): String? = command("settings", "get", "global", key).takeUnless { it == "null" }
    private fun nativeDexRequest(state: Int) {
        command("am", "broadcast", "--user", "0", "-a", "com.samsung.android.desktopmode.action.DESKTOP_MODE_UPDATE_REQUEST",
            "--ei", "com.samsung.android.desktopmode.extra.DESKTOP_MODE_STATE", state.toString(),
            "--ei", "com.samsung.android.desktopmode.extra.DESKTOP_MODE_SOURCE", "3", timeoutSeconds = 10)
    }
    private fun putSetting(key: String, value: String?) {
        if (value == null) command("settings", "delete", "global", key)
        else command("settings", "put", "global", key, value)
    }

    private fun disableAndroidDesktop() {
        if (!settingsChanged) {
            desktopBefore = setting("force_desktop_mode_on_external_displays")
            settingsChanged = true
        }
        putSetting("force_desktop_mode_on_external_displays", "0")
    }

    @Synchronized override fun configureDesktop(width: Int, height: Int, samsungDex: Boolean, owner: IBinder, fullscreen: Boolean): String {
        require(width in 240..8192 && height in 240..8192)
        attachOwner(owner)
        disableAndroidDesktop()
        val source = if (samsungDex) NativeDexMirror.activeDisplay(shell) else null
        if (source != null && source.displayId > 0 && fullscreen) applyDexSize(source, width, height)
        return snapshot()
    }

    private fun applyDexSize(source: Display, width: Int, height: Int) {
        if (dexSize != null) {
            if (displaySize(source) == FullscreenDisplay.Size(width, height)) return
            dexSize?.close()
            dexSize = null
        }
        if (dexDefaultSize == null) dexDefaultSize = displaySize(source)
        val manager = shell.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val id = source.displayId
        val unique = Display::class.java.getMethod("getUniqueId").invoke(source)
        val change = DexResolutionOverride(id, object : DexResolutionOverride.Backend {
            override fun snapshot() = checkNotNull(FullscreenDisplay.parseOverride(command("wm", "size", "-d", id.toString()))) {
                tr("无法读取 DeX 第二屏原分辨率", "Could not read the original resolution of the secondary DeX display")
            }
            override fun rotation() = manager.getDisplay(id)?.rotation ?: error(tr("DeX 显示已断开", "The DeX display disconnected"))
            override fun sameDisplay(): Boolean = manager.getDisplay(id)?.let {
                Display::class.java.getMethod("getUniqueId").invoke(it) == unique
            } == true
            override fun setSize(size: FullscreenDisplay.Size?) {
                check(sameDisplay()) { tr("DeX 显示已断开", "The DeX display disconnected") }
                val result = command("wm", "size", size?.toString() ?: "reset", "-d", id.toString())
                check(!result.contains("Error", true) && !result.contains("Exception")) { result }
            }
            override fun awaitSize(size: FullscreenDisplay.Size): Boolean {
                repeat(25) {
                    if (!sameDisplay()) return false
                    if (manager.getDisplay(id)?.let { displaySize(it) } == size) return true
                    Thread.sleep(80)
                }
                return false
            }
        })
        dexSize = change // Keep restoration reachable even after a partial platform failure.
        change.apply(width, height)
    }

    @Suppress("DEPRECATION")
    private fun displaySize(source: Display): FullscreenDisplay.Size {
        val metrics = android.util.DisplayMetrics()
        source.getRealMetrics(metrics)
        return FullscreenDisplay.Size(metrics.widthPixels, metrics.heightPixels)
    }

    @Synchronized override fun reconfigureDisplay(width: Int, height: Int, surface: Surface, fullscreen: Boolean): String {
        require(width in 240..8192 && height in 240..8192 && surface.isValid)
        check(mode == "desktop" && owner?.isBinderAlive == true) { tr("独立桌面未连接", "Independent desktop is not connected") }
        val mirror = nativeDexMirror
        if (mirror != null) {
            val source = mirror.source
            if (source.displayId > 0) {
                if (fullscreen) applyDexSize(source, width, height)
                else { dexSize?.close(); dexSize = null }
                repeat(25) {
                    if (displaySize(source) == FullscreenDisplay.Size(width, height)) return@repeat
                    Thread.sleep(40)
                }
                check(displaySize(source) == FullscreenDisplay.Size(width, height)) { tr("系统未应用桌面分辨率", "Android did not apply the desktop resolution") }
            }
            val next = NativeDexMirror.create(source, width, height, surface)
            nativeDexMirror = next
            mirror.close()
        } else {
            val current = checkNotNull(display) { tr("虚拟屏未创建", "Virtual display has not been created") }
            current.surface = null
            current.resize(width, height, desktopDensity)
            current.surface = surface
        }
        return snapshot()
    }

    /** Keep the owned display's HOME task alive, without changing the phone's HOME preference. */
    private fun guardHome(id: Int) {
        check(id > 0)
        guardedDisplayId = id
        homeComponents = listOf(Intent.CATEGORY_HOME, Intent.CATEGORY_SECONDARY_HOME).flatMap { category ->
            shell.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)
                .map { ComponentName(it.activityInfo.packageName, it.activityInfo.name).flattenToString() }
        }.toSet()
        handler.removeCallbacks(homeWatch)
        handler.postDelayed(homeWatch, 400)
    }

    private val homeWatch = object : Runnable {
        override fun run() = synchronized(this@VirtualDisplayUserService) {
            val id = guardedDisplayId
            if (id <= 0 || mode != "desktop" || owner?.isBinderAlive != true || inputDisplayId() != id) return@synchronized
            if (SystemClock.uptimeMillis() < homeSuppressedUntil) {
                handler.postDelayed(this, 400)
                return@synchronized
            }
            try {
                @Suppress("DEPRECATION")
                val tasks = (shell.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getRunningTasks(100)
                val top = tasks.firstOrNull { it.javaClass.getField("displayId").getInt(it) == id }
                val homeTask = top?.let { task -> runCatching {
                    val config = task.javaClass.getField("configuration").get(task)
                    val window = config.javaClass.getField("windowConfiguration").get(config)
                    window.javaClass.getMethod("getActivityType").invoke(window) == 2
                }.getOrDefault(false) } ?: false
                if (SecondaryHomePolicy.restore(id, top?.topActivity?.flattenToString(), desktopComponent.flattenToString(), homeComponents, homeTask)) {
                    android.util.Log.i("SunshineDesktop", "Restoring secondary HOME display=$id top=${top?.topActivity} homeTask=$homeTask")
                    check(startDesktop(id)) { tr("第二屏桌面未能恢复", "Could not restore the secondary desktop") }
                }
            } catch (error: Exception) {
                val now = SystemClock.uptimeMillis()
                if (now - lastHomeFailure > 5000) {
                    android.util.Log.e("SunshineDesktop", "Cannot restore secondary HOME", error)
                    lastHomeFailure = now
                }
            }
            handler.postDelayed(this, 400)
        }
    }

    private fun startDesktop(id: Int): Boolean {
        val samsung = Build.MANUFACTURER.equals("samsung", true)
        if (dexRequested && !dexActive) details.add(if (samsung) tr("当前没有可采集的原生 DeX，已使用 Sunshine 兼容桌面", "Native DeX is not available for capture. Using Sunshine’s compatibility desktop.")
            else tr("此主机不是三星设备，已使用普通第二屏桌面", "Host is not a Samsung device. Using the standard secondary desktop."))
        launcher = if (dexActive) tr("Sunshine 桌面（三星 DeX）", "Sunshine desktop (Samsung DeX)") else tr("Sunshine 桌面", "Sunshine desktop")
        return startDesktopPage(id, "resume")
    }

    private fun startDesktopPage(id: Int, page: String): Boolean {
        if (id <= 0 || nativeDexMirror != null) return false
        return (start(desktopComponent, id, false, home = true, page = page) && awaitForeground(desktopComponent, id)) ||
            (start(desktopComponent, id, false, page = page) && awaitForeground(desktopComponent, id))
    }

    private fun startSystemDesktop(id: Int): Boolean {
        if (id <= 0) return false
        val primary = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).resolveActivity(shell.packageManager)?.packageName
        val homes = shell.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_SECONDARY_HOME), 0)
            .filter { it.activityInfo.enabled && it.activityInfo.packageName != desktopComponent.packageName }
            .sortedWith(compareByDescending<android.content.pm.ResolveInfo> { it.activityInfo.packageName == primary }.thenByDescending { it.priority })
        for (home in homes) {
            val component = ComponentName(home.activityInfo.packageName, home.activityInfo.name)
            if (start(component, id, false, home = true) && awaitForeground(component, id)) {
                launcher = tr("系统桌面 · ${home.loadLabel(shell.packageManager)}", "System desktop · ${home.loadLabel(shell.packageManager)}")
                return true
            }
        }
        return false
    }

    private fun leaveDesktop(id: Int): Boolean {
        if (nativeDexMirror != null || guardedDisplayId != id) return false
        requireDisplayUserUnlocked(shell, tr("请先解锁主机", "Unlock the host first"))
        val retained = display ?: return false
        val panelControl = mainPanel.prepare()
        guardedDisplayId = -1
        handler.removeCallbacks(homeWatch)
        // Keep this owned display and its death watch alive. The host switches
        // its MediaProjection capture to display 0; do not release the session.
        try {
            retained.surface = null
            mode = "screen_off"
            launcher = tr("手机主屏（保留虚拟屏）", "Phone screen (virtual display kept)")
            val down = injectKey(KeyEvent.KEYCODE_HOME, true, 0)
            val up = injectKey(KeyEvent.KEYCODE_HOME, false, 0)
            check(down && up) { tr("未能切回手机主屏主页", "Could not return to the phone’s home screen") }
            mainPanel.blank(panelControl)
            return true
        } catch (error: Exception) {
            mode = "desktop"
            try { mainPanel.restore() } catch (cleanup: Exception) { error.addSuppressed(cleanup) }
            guardHome(id)
            throw error
        }
    }

    private fun start(component: ComponentName, id: Int, freeform: Boolean, home: Boolean = false, page: String = "apps"): Boolean = try {
        // A secondary HOME return must reuse its task. MULTIPLE_TASK recreated
        // the activity on every HOME request, losing focus and rebuilding icons.
        val desktop = component == desktopComponent
        val args = mutableListOf("am", "start", "--display", id.toString(), "--windowingMode", if (freeform) "5" else "1", "-f",
            if (desktop) "0x30000000" else if (home) "0x18000000" else "0x10200000",
            "-a", Intent.ACTION_MAIN, "-c", if (home) Intent.CATEGORY_SECONDARY_HOME else Intent.CATEGORY_LAUNCHER)
        if (home) args.addAll(listOf("--activityType", "2"))
        if (component.className == "com.alkaidlab.sunshine.ui.VirtualDesktopActivity") args.addAll(listOf("--es", "desktop_page", page,
            "--ei", "desktop_display_id", id.toString()))
        args.addAll(listOf("-n", component.flattenToString()))
        val result = command(*args.toTypedArray())
        !result.contains("Error:") && !result.contains("Error type")
    } catch (_: Exception) { false }

    private fun awaitForeground(component: ComponentName, displayId: Int): Boolean {
        repeat(15) {
            @Suppress("DEPRECATION")
            val tasks = (shell.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getRunningTasks(100)
            val first = tasks.firstOrNull { task -> runCatching { task.javaClass.getField("displayId").getInt(task) == displayId }.getOrDefault(false) }
            if (first?.topActivity == component) return true
            Thread.sleep(100)
        }
        return false
    }

    @Synchronized override fun launchApp(component: String): Boolean {
        val value = ComponentName.unflattenFromString(component) ?: return false
        val id = inputDisplayId() ?: return false
        // A native HOME can briefly become top while DeX restores a minimized app.
        // Do not treat that transition as a user request to return to our desktop.
        homeSuppressedUntil = SystemClock.uptimeMillis() + 2000
        // Ordinary second displays do not reliably support OEM freeform. Launch fullscreen
        // first so an unsupported windowing mode cannot strand the user on an empty wallpaper.
        if (!start(value, id, nativeDexMirror != null) && !start(value, id, false)) return false
        // am start may succeed while an OEM redirects the activity to another display.
        repeat(12) {
            @Suppress("DEPRECATION")
            val tasks = (shell.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getRunningTasks(100)
            if (tasks.any { task ->
                task.topActivity?.packageName == value.packageName && runCatching { task.javaClass.getField("displayId").getInt(task) == id }.getOrDefault(false)
            }) return true
            Thread.sleep(100)
        }
        return false
    }

    @Synchronized override fun desktopTasks(): String {
        val id = inputDisplayId() ?: return "[]"
        return try {
            @Suppress("DEPRECATION")
            val tasks = (shell.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getRunningTasks(100)
            val result = org.json.JSONArray()
            val homes = listOf(Intent.CATEGORY_HOME, Intent.CATEGORY_SECONDARY_HOME).flatMap { category ->
                shell.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)
                    .map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
            }.toSet()
            for (task in tasks.filterNotNull()) {
                val type = task.javaClass
                if (type.getField("displayId").getInt(task) != id) continue
                val component = type.getField("topActivity").get(task) as? ComponentName ?: continue
                if (component.packageName == "com.alkaidlab.sunshine") continue
                if (component in homes) continue
                result.put(JSONObject().put("id", type.getField("taskId").getInt(task)).put("component", component.flattenToString()))
            }
            result.toString()
        } catch (_: Exception) { "[]" }
    }

    @Synchronized override fun desktopAction(action: String, taskId: Int): Boolean {
        val id = inputDisplayId() ?: return false
        return when (action) {
            "leave" -> leaveDesktop(id)
            "back" -> injectKey(KeyEvent.KEYCODE_BACK, true, 0) && injectKey(KeyEvent.KEYCODE_BACK, false, 0)
            "home" -> if (nativeDexMirror != null) injectKey(KeyEvent.KEYCODE_HOME, true, 0) && injectKey(KeyEvent.KEYCODE_HOME, false, 0)
                else startDesktopPage(id, "resume")
            "apps" -> startDesktopPage(id, "apps")
            "tasks" -> if (nativeDexMirror != null) injectKey(KeyEvent.KEYCODE_APP_SWITCH, true, 0) && injectKey(KeyEvent.KEYCODE_APP_SWITCH, false, 0)
                else startDesktopPage(id, "tasks")
            "quick" -> startDesktopPage(id, "quick")
            "settings_wifi", "settings_sound", "settings_display" -> {
                val setting = when (action) {
                    "settings_wifi" -> android.provider.Settings.ACTION_WIFI_SETTINGS
                    "settings_sound" -> android.provider.Settings.ACTION_SOUND_SETTINGS
                    else -> android.provider.Settings.ACTION_DISPLAY_SETTINGS
                }
                Intent(setting).resolveActivity(shell.packageManager)?.let { launchApp(it.flattenToString()) } ?: false
            }
            "focus" -> {
                val tasks = org.json.JSONArray(desktopTasks())
                if ((0 until tasks.length()).none { tasks.getJSONObject(it).optInt("id", -1) == taskId }) false
                else try {
                    homeSuppressedUntil = SystemClock.uptimeMillis() + 2000
                    !command("am", "task", "focus", taskId.toString()).contains("Error")
                } catch (_: Exception) { false }
            }
            else -> when {
                action.startsWith("focus:") -> action.removePrefix("focus:").toIntOrNull()?.let { desktopAction("focus", it) } ?: false
                action.startsWith("launch:") -> launchApp(action.removePrefix("launch:"))
                else -> false
            }
        }
    }

    @Synchronized override fun showDesktopControls(callback: ISunshineDesktopCallback): Boolean {
        // Retain this Binder transaction for compatibility; no overlay is created.
        return false
    }

    private inline fun <T> shellIdentity(action: () -> T): T {
        val calling = Binder.clearCallingIdentity()
        return try { action() } finally { Binder.restoreCallingIdentity(calling) }
    }
    override fun startVirtualAudio(displayId: Int): Boolean = shellIdentity {
        synchronized(this) {
            if (mode != "desktop" || displayId <= 0 || inputDisplayId() != displayId || owner?.isBinderAlive != true) false
            else virtualAudio.start(displayId)
        }
    }
    override fun readVirtualAudio(displayId: Int, samples: Int): IntArray = shellIdentity {
        // Audio reads must not hold the display/input service monitor.
        virtualAudio.read(displayId, samples)
    }
    override fun stopVirtualAudio() = shellIdentity { virtualAudio.stop() }

    @Synchronized override fun closeDisplay() {
        stopVirtualAudio()
        var restoreError: Exception? = null
        fun remember(error: Exception) {
            val first = restoreError
            if (first == null) restoreError = error else first.addSuppressed(error)
        }
        mode = ""
        guardedDisplayId = -1
        handler.removeCallbacks(homeWatch)
        try { mainPanel.restore() } catch (e: Exception) { remember(e) }
        try { nativeDexMirror?.close() } catch (e: Exception) { remember(e) } finally { nativeDexMirror = null }
        try { dexSize?.close(); dexSize = null } catch (e: Exception) { remember(e) }
        dexDefaultSize = null
        try { localDex?.close() } catch (e: Exception) { remember(e) } finally { localDex = null }
        try { standaloneDex?.close() } catch (e: Exception) { remember(e) } finally { standaloneDex = null }
        try { virtualWake?.release() } catch (_: Exception) {}; virtualWake = null
        try { wake?.release() } catch (_: Exception) {}; wake = null
        try { display?.release() } catch (_: Exception) {}; display = null
        // Keep the host death watch while idle, including across display changes.
        if (settingsChanged) {
            try {
                putSetting("force_desktop_mode_on_external_displays", desktopBefore)
                settingsChanged = false
            } catch (e: Exception) { remember(e) }
        }
        dexActive = false
        displayOptions = null
        launcher = ""
        details.clear()
        dexRouteDetail = ""
        restoreError?.let { throw IllegalStateException(tr("显示恢复失败：${DisplayFailureMessage.from(it)}", "Could not restore the display: ${DisplayFailureMessage.from(it)}"), it) }
    }

    private fun inputDisplayId(): Int? = if (mode == "screen_off") Display.DEFAULT_DISPLAY
        else nativeDexMirror?.source?.displayId ?: display?.display?.displayId

    private fun send(event: InputEvent): Boolean { return try {
        val id = inputDisplayId() ?: return false
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType).invoke(event, id)
        if (input == null) {
            val manager = shell.getSystemService(Context.INPUT_SERVICE)
            input = manager
            inject = manager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        }
        inject!!.invoke(input, event, 0) == true
    } catch (_: Exception) { false } }
    @Synchronized override fun injectMotion(event: MotionEvent): Boolean = try {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) homeSuppressedUntil = SystemClock.uptimeMillis() + 1500
        send(event)
    } finally { event.recycle() }
    @Synchronized override fun injectKey(keyCode: Int, down: Boolean, modifiers: Int): Boolean {
        // Only our owned ordinary display uses the temporary Sunshine HOME.
        if (guardedDisplayId > 0 && inputDisplayId() == guardedDisplayId && keyCode == KeyEvent.KEYCODE_HOME)
            return if (down) true else startDesktopPage(guardedDisplayId, "resume")
        val now = SystemClock.uptimeMillis()
        return send(KeyEvent(now, now, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
            keyCode, 0, modifiers, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
    }
    @Synchronized override fun snapshot(): String {
        val nativeDisplay = nativeDexMirror?.source ?: NativeDexMirror.activeDisplay(shell)
        val nativeMetrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        nativeDisplay?.getRealMetrics(nativeMetrics)
        return JSONObject().put("display_id", inputDisplayId() ?: -1)
        .put("protocol_version", 12).put("build_code", com.alkaidlab.sunshine.BuildConfig.VERSION_CODE)
        .put("service_uid", Process.myUid()).put("service_pid", Process.myPid())
        .put("virtual_display_flags", displayOptions?.flags ?: 0)
        .put("trusted_virtual_display_requested", displayOptions?.trusted ?: false)
        .put("local_dex_pending", (localDex != null || standaloneDex != null) && nativeDexMirror == null)
        .put("local_dex_ready", (localDex != null || standaloneDex != null) && nativeDisplay != null)
        .put("dex_route_detail", dexRouteDetail).put("desktop_controls", false)
        .put("secondary_home", if (guardedDisplayId > 0) desktopComponent.flattenToString() else "")
        .put("retained_display_id", display?.display?.displayId ?: -1)
        .put("native_dex_width", nativeMetrics.widthPixels).put("native_dex_height", nativeMetrics.heightPixels)
        .put("default_dex_width", dexDefaultSize?.width ?: nativeMetrics.widthPixels)
        .put("default_dex_height", dexDefaultSize?.height ?: nativeMetrics.heightPixels)
        .put("local_dex_stage", localDex?.stage ?: "idle").put("local_dex_error", localDex?.failure?.message ?: "")
        .put("launcher", launcher).put("mode", mode).put("panel_off", mainPanel.isBlanked)
        .put("requested_refresh_rate", requestedRefreshRate).put("actual_refresh_rate", (nativeDexMirror?.source ?: display?.display)?.refreshRate ?: 0f)
        .put("system_dex_mirror", nativeDexMirror != null)
        .put("refresh_rate_request_supported", refreshRateRequestSupported).put("dex_requested", dexRequested)
        .put("dex_active", dexActive).put("detail", details.joinToString("；")).toString()
    }
    override fun destroy() { try { closeDisplay() } finally { thread.quitSafely(); System.exit(0) } }

    @Synchronized override fun prepareLocalDex(owner: IBinder): Boolean {
        // Discovery/consent cannot be completed behind a secure keyguard.
        // An already-running native DeX remains capturable while the phone locks.
        if (Build.MANUFACTURER.equals("samsung", true) && NativeDexMirror.activeDisplay(shell) == null)
            requireDisplayUserUnlocked(shell, tr("请先解锁主机，再确认三星 DeX 启动；无需重置 Sunshine 授权", "Unlock the host and confirm Samsung DeX startup. No need to reset Sunshine permissions."))
        attachOwner(owner)
        disableAndroidDesktop()
        if (!Build.MANUFACTURER.equals("samsung", true) || NativeDexMirror.activeDisplay(shell) != null ||
            NativeDexMirror.hasExternalConnection(shell)) return false
        if (localDex != null || standaloneDex != null) return true
        val route = SamsungDexPolicy.route(true, false, false, SamsungLocalDex.supported(shell), false)
        if (route == SamsungDexPolicy.Route.COMPATIBLE) {
            dexRouteDetail = tr("此固件没有可用的手机 DeX 入口，将尝试系统次级主页；平板可直接开启系统 DeX 后串流主屏", "Phone DeX is unavailable on this firmware. Trying Android’s secondary home. On a tablet, open system DeX to stream its main screen.")
            return false
        }
        val manager = shell.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val wifi = DisplayManager::class.java.getMethod("getWifiDisplayStatus").invoke(manager)
        check(wifi.javaClass.getMethod("getActiveDisplayState").invoke(wifi) == 0) { tr("请先结束现有无线投屏", "End the current wireless casting session first") }
        val receiver = SamsungLocalDex(shell)
        try {
            receiver.start()
            attachOwner(owner)
            localDex = receiver
            command("am", "broadcast", "--user", "0", "-a", "com.samsung.android.desktopmode.action.DESKTOP_MODE_UPDATE_REQUEST",
                "--ei", "com.samsung.android.desktopmode.extra.DESKTOP_MODE_STATE", "1",
                "--ei", "com.samsung.android.desktopmode.extra.DESKTOP_MODE_SOURCE", "0", timeoutSeconds = 10)
            // Samsung's service owns its non-exported discovery activity; the
            // system request above is the supported entry, never direct start.
            dexRouteDetail = tr("请在三星 DeX 列表选择 Sunshine Local DeX，再确认立即开始；首次使用还可能需要接受三星的 DeX 使用说明", "Choose Sunshine Local DeX from the Samsung DeX list, then confirm Start now. Samsung may show a first-use notice.")
            return true
        } catch (error: Exception) {
            receiver.close(); localDex = null
            throw error
        }
    }
}
