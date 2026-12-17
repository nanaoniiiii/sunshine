package com.alkaidlab.sunshine.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.view.Display
import java.io.File

/** Accessed only inside the already-authorized shell-owned Shizuku user service. */
internal class AndroidMainPanelPower(private val shell: Context) {
    private val surfaceControl by lazy { Class.forName("android.view.SurfaceControl") }
    private val serverDisplayControl by lazy { loadServerDisplayControl() }

    fun resolve(): (Boolean) -> Unit {
        val failures = mutableListOf<Throwable>()
        fun attempt(resolve: () -> ((Boolean) -> Unit)): ((Boolean) -> Unit)? = try {
            resolve()
        } catch (error: Exception) {
            failures.add(error)
            null
        } catch (error: LinkageError) {
            failures.add(error)
            null
        }

        // Android 15+ can request the power state by logical display ID instead of a SurfaceFlinger token.
        if (Build.VERSION.SDK_INT >= 35 &&
            (Process.myUid() == 0 || shell.checkSelfPermission("android.permission.MANAGE_DISPLAYS") ==
                PackageManager.PERMISSION_GRANTED)) {
            attempt(::resolveDisplayManager)?.let { return it }
        }
        // Some OEMs retain the pre-14 entry points, even on newer versions.
        attempt { resolveSurfaceControl(surfaceControl) }?.let { return it }
        if (Build.VERSION.SDK_INT >= 34) {
            attempt { resolveSurfaceControl(serverDisplayControl) }?.let { return it }
        } else if (failures.lastOrNull() is NoSuchMethodException) {
            // Some older OEM builds only expose the default-display token. Do not
            // let a legacy lookup obscure diagnostics on Android 14+.
            attempt(::resolveLegacyDefaultToken)?.let { return it }
        }
        val preferred = failures.lastOrNull()
        throw IllegalStateException("当前系统无法控制主屏面板：${preferred?.let(DisplayFailureMessage::from) ?: "没有兼容接口"}",
            preferred).also { error -> failures.dropLast(1).forEach(error::addSuppressed) }
    }

    private fun resolveDisplayManager(): (Boolean) -> Unit {
        val type = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val manager = checkNotNull(type.getMethod("getInstance").invoke(null))
        // Android 16 replaced the boolean API with an explicit display state. UNKNOWN
        // restores the power state DisplayManager was already managing (not a forced ON).
        val requestState = try {
            type.getMethod("requestDisplayPower", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        } catch (_: NoSuchMethodException) { null }
        if (requestState != null) {
            return { on ->
                val state = if (on) Display.STATE_UNKNOWN else Display.STATE_OFF
                if (requestState.invoke(manager, Display.DEFAULT_DISPLAY, state) != true) throw PanelPowerRequestRejected()
            }
        }
        val request = type.getMethod("requestDisplayPower", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
        return { on -> if (request.invoke(manager, Display.DEFAULT_DISPLAY, on) != true) throw PanelPowerRequestRejected() }
    }

    private fun resolveSurfaceControl(tokens: Class<*>): (Boolean) -> Unit {
        val ids = tokens.getMethod("getPhysicalDisplayIds").invoke(null) as LongArray
        val main = checkNotNull((shell.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .getDisplay(Display.DEFAULT_DISPLAY)) { "未找到本机主屏" }
        val address = runCatching {
            val value = Display::class.java.getMethod("getAddress").invoke(main)
            value?.javaClass?.getMethod("getPhysicalDisplayId")?.invoke(value) as? Long
        }.getOrNull()
        val unique = runCatching { Display::class.java.getMethod("getUniqueId").invoke(main) as? String }.getOrNull()
        val id = checkNotNull(MainPanelPower.physicalId(ids, address, unique)) { "无法唯一确认本机主屏" }
        val token = checkNotNull(tokens.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
            .invoke(null, id) as? IBinder) { "系统没有返回主屏令牌" }
        return controlToken(token)
    }

    private fun resolveLegacyDefaultToken(): (Boolean) -> Unit {
        val token = checkNotNull(surfaceControl.getMethod("getInternalDisplayToken").invoke(null) as? IBinder) {
            "系统没有返回主屏令牌"
        }
        return controlToken(token)
    }

    private fun controlToken(token: IBinder): (Boolean) -> Unit {
        val set = surfaceControl.getMethod("setDisplayPowerMode", IBinder::class.java, Int::class.javaPrimitiveType)
        return { on -> set.invoke(null, token, if (on) 2 else 0) }
    }

    // The Android 14+ physical-display APIs moved into a system-server jar. A regular
    // application or boot classloader cannot see them, and their JNI lives in android_servers.
    // Lint assumes reflection from the targetSdk application. This compatibility branch
    // runs in the already-authorized Shizuku shell/root service and fails closed if unavailable.
    @SuppressLint("BlockedPrivateApi")
    private fun loadServerDisplayControl(): Class<*> {
        check(Process.myUid() == 2000 || Process.myUid() == 0) { "Display compatibility requires the authorized shell service" }
        val classPath = System.getenv("SYSTEMSERVERCLASSPATH")?.takeIf { it.isNotBlank() }
            ?: "/system/framework/services.jar".takeIf { File(it).isFile }
            ?: error("无法读取系统显示服务类路径")
        val factory = Class.forName("com.android.internal.os.ClassLoaderFactory")
        val create = factory.getDeclaredMethod("createClassLoader", String::class.java, String::class.java,
            String::class.java, ClassLoader::class.java, Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
            String::class.java)
        val loader = create.invoke(null, classPath, null, null, ClassLoader.getSystemClassLoader(), 0, true, null) as ClassLoader
        val type = loader.loadClass("com.android.server.display.DisplayControl")
        Runtime::class.java.getDeclaredMethod("loadLibrary0", Class::class.java, String::class.java).apply {
            isAccessible = true
        }.invoke(Runtime.getRuntime(), type, "android_servers")
        return type
    }
}
