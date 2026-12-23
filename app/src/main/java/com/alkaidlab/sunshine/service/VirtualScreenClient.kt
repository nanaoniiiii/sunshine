package com.alkaidlab.sunshine.service

import android.content.*
import android.os.*
import android.view.*
import rikka.shizuku.Shizuku
import com.alkaidlab.sunshine.i18n.SunshineLanguage
import com.alkaidlab.sunshine.i18n.tr
import kotlinx.coroutines.*

data class VirtualScreenState(val active: Boolean = false, val busy: Boolean = false, val displayId: Int = -1,
    val width: Int = 0, val height: Int = 0, val mode: String = "desktop", val launcher: String = "", val error: String? = null,
    val requestedRefreshRate: Int = 0, val actualRefreshRate: Float = 0f, val refreshRateRequestSupported: Boolean = false,
    val dexRequested: Boolean = false, val dexActive: Boolean = false, val detail: String = "", val systemDexMirror: Boolean = false,
    val mainPanelOff: Boolean = false, val desktopControls: Boolean = false, val retainedDisplayId: Int = -1, val sunshineDesktop: Boolean = false)

private class DisplayServiceRegistration(
    private val callback: VerifiedServiceBinding.Callback<ISunshineDisplayController>
) : ServiceConnection {
    private var closed = false
    private var death: Pair<IBinder, IBinder.DeathRecipient>? = null
    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        try {
            synchronized(this) {
                if (closed || death != null) return
                val recipient = IBinder.DeathRecipient { callback.disconnected() }
                service.linkToDeath(recipient, 0)
                death = service to recipient
            }
            callback.connected(ISunshineDisplayController.Stub.asInterface(service))
        } catch (_: Exception) { callback.disconnected() }
    }
    override fun onServiceDisconnected(name: ComponentName) { callback.disconnected() }
    @Synchronized fun close() {
        closed = true
        death?.let { (binder, recipient) -> runCatching { binder.unlinkToDeath(recipient, 0) } }
        death = null
    }
}

class VirtualScreenClient(private val context: Context, private val disconnected: () -> Unit) {
    private val owner = Binder()
    private val installVersion = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
    // Stellar one-shot services die with its UI process (HyperOS umms_selfcheck).
    // This worker is owner-scoped instead: attachOwner links the actual Sunshine
    // Binder and destroy releases displays/power on owner death or explicit teardown.
    private val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, VirtualDisplayUserService::class.java.name))
        .daemon(true).processNameSuffix("virtualdisplay").tag("sunshine-virtualdisplay")
        .version((installVersion xor (installVersion ushr 32)).toInt())
    private val binding = VerifiedServiceBinding(
        object : VerifiedServiceBinding.Transport<ISunshineDisplayController> {
            private val registrations = java.util.IdentityHashMap<VerifiedServiceBinding.Callback<ISunshineDisplayController>, DisplayServiceRegistration>()
            override suspend fun prepare() {
                check(PrivilegedShell.available()) { tr("创建虚拟屏需要 Shizuku 授权", "Virtual displays require Shizuku permission.") }
                ShizukuServiceBootstrap.prepare(context)
            }
            override fun bind(callback: VerifiedServiceBinding.Callback<ISunshineDisplayController>) {
                val connection = DisplayServiceRegistration(callback)
                synchronized(registrations) { registrations[callback] = connection }
                Shizuku.bindUserService(args, connection)
            }
            override fun unbind(callback: VerifiedServiceBinding.Callback<ISunshineDisplayController>) {
                val connection = synchronized(registrations) { registrations.remove(callback) } ?: return
                connection.close()
                Shizuku.unbindUserService(args, connection, true)
            }
        },
        alive = { it.asBinder().isBinderAlive },
        verify = { service ->
            check(org.json.JSONObject(service.snapshot()).optInt("protocol_version") == 12) { tr("显示服务版本过旧，请重新绑定", "The display service is out of date. Update Sunshine.") }
            service.setUiLanguage(SunshineLanguage.isEnglish())
            service.attachOwner(owner)
        },
        onLost = disconnected
    )
    private val remote get() = binding.current
    private val languageScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    init {
        languageScope.launch {
            SunshineLanguage.state.collect { language ->
                // Updating message text must not restart the live virtual screen.
                runCatching { remote?.setUiLanguage(language.english) }
            }
        }
    }
    suspend fun connect(): ISunshineDisplayController {
        return try {
            binding.connect()
        } catch (error: ServiceBindingTimeout) {
            ShizukuServiceBootstrap.invalidate()
            throw IllegalStateException(tr("Shizuku 显示服务未能启动。请打开 Shizuku／Stellar 管理器，取消其休眠或后台限制，返回 Sunshine 后重试；应用授权无需重置。", "The Shizuku display service could not start. In Shizuku (Stellar), remove sleep or background restrictions, then return to Sunshine and try again. No need to grant permission again."), error)
        }
    }
    suspend fun create(width: Int, height: Int, density: Int, surface: Surface, mode: String, fps: Int, systemDesktop: Boolean, highRefresh: Boolean): Int =
        connect().createDisplay(width, height, density, surface, mode, owner, fps, systemDesktop, highRefresh)
    suspend fun blankMain(): Boolean = connect().blankMainScreen(owner)
    suspend fun prepareLocalDex(): Boolean = connect().prepareLocalDex(owner)
    suspend fun configureDesktop(width: Int, height: Int, samsungDex: Boolean, fullscreen: Boolean): String =
        connect().configureDesktop(width, height, samsungDex, owner, fullscreen)
    suspend fun reconfigureDisplay(width: Int, height: Int, surface: Surface, fullscreen: Boolean): String =
        connect().reconfigureDisplay(width, height, surface, fullscreen)
    suspend fun setMainPanelOff(off: Boolean): Boolean = connect().setMainPanelOff(off)
    fun close() { remote?.closeDisplay() }
    fun startVirtualAudio(displayId: Int): Boolean = remote?.startVirtualAudio(displayId) == true
    fun readVirtualAudio(displayId: Int, samples: Int): IntArray = remote?.readVirtualAudio(displayId, samples) ?: intArrayOf(-1, -1)
    fun stopVirtualAudio() { remote?.stopVirtualAudio() }
    fun snapshot(): String = remote?.snapshot().orEmpty()
    fun launch(component: String): Boolean = remote?.launchApp(component) == true
    fun tasks(): String = remote?.desktopTasks() ?: "[]"
    fun action(action: String, taskId: Int = -1): Boolean = remote?.desktopAction(action, taskId) == true
    fun motion(event: MotionEvent): Boolean = remote?.injectMotion(event) == true
    fun key(code: Int, down: Boolean, modifiers: Int): Boolean = remote?.injectKey(code, down, modifiers) == true
    fun release() {
        languageScope.cancel()
        binding.close { service ->
            try { service.closeDisplay() } catch (_: Exception) {}
            try { service.destroy() } catch (_: Exception) {}
        }
    }
}
