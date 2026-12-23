package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.i18n.tr
import android.app.ActivityOptions
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import com.alkaidlab.sunshine.ui.BootCaptureActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** Requests coalesce; foreign recording is observed, never stopped or repeatedly replaced. */
class BootCaptureBootstrap(private val context: Context, private val scope: CoroutineScope) {
    enum class Preparation { Idle, Preparing, Finished }
    private enum class Reason { STARTUP, STREAM, ENGINE_RECOVERY, FOREIGN_CAPTURE_ENDED }
    private var request: Deferred<Boolean>? = null // Main dispatcher only.
    private var foreignWatcher: Job? = null
    private var streamRequested = false
    private var retryAfter = 0L

    companion object {
        @Volatile var pending = false
            private set
        private val state = MutableStateFlow(tr("等待服务启动", "Waiting for the service to start"))
        val status = state.asStateFlow()
        private val preparationState = MutableStateFlow(Preparation.Idle)
        val preparation = preparationState.asStateFlow()

        fun authorized(context: Context): Boolean {
            if (!HostRecoveryPolicy.supportsSavedProjectionGrant(Build.VERSION.SDK_INT)) return false
            return try {
                context.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(
                    "android:project_media", Process.myUid(), context.packageName
                ) == AppOpsManager.MODE_ALLOWED
            } catch (_: RuntimeException) { false }
        }

        suspend fun configure(context: Context) = withContext(Dispatchers.IO) {
            check(HostRecoveryPolicy.supportsSavedProjectionGrant(Build.VERSION.SDK_INT)) { tr("需要 Android 10 或更新版本", "Requires Android 10 or later") }
            // Always request a fresh projection token. The system decides
            // whether it honors the user's configured persistent grant.
            if (PrivilegedShell.available()) {
                if (!authorized(context)) {
                    PrivilegedShell.run(arrayOf("cmd", "appops", "set", "--user", "0", context.packageName, "PROJECT_MEDIA", "allow"))
                }
                if (!Settings.canDrawOverlays(context)) {
                    PrivilegedShell.run(arrayOf("cmd", "appops", "set", "--user", "0", context.packageName, "SYSTEM_ALERT_WINDOW", "allow"))
                }
                // An OEM may not implement every optional background AppOp.
                for (op in listOf("RUN_IN_BACKGROUND", "RUN_ANY_IN_BACKGROUND")) {
                    PrivilegedShell.run(arrayOf("cmd", "appops", "set", "--user", "0", context.packageName, op, "allow"))
                }
                PrivilegedShell.run(arrayOf("cmd", "deviceidle", "whitelist", "+${context.packageName}"))
            }
            check(authorized(context) && Settings.canDrawOverlays(context)) {
                tr("请先启动并授权 Shizuku，完成一次后台录屏授权后即可启用", "Start and authorize Shizuku, then grant background screen capture once to enable this")
            }
        }
    }

    private fun enabled() = ServiceStartupSettings.read(context).instantConnect
    private fun runtime() = SunshineRuntimeManager.getInstance()
    private fun report(message: String) {
        state.value = message
        SunshineLogManager.log("AUTO_CAPTURE", message)
    }

    private suspend fun owner(): CaptureOwnership = withContext(Dispatchers.IO) {
        CaptureOwnership.parse(PrivilegedShell.run(arrayOf("dumpsys", "media_projection"), timeoutMs = 1200))
    }

    private fun samsungMirroringActive(): Boolean {
        if (!Build.MANUFACTURER.equals("Samsung", ignoreCase = true)) return false
        return listOf("ltw_smartview_connected", "samsungflow_smartview_connected").any { setting ->
            try { Settings.System.getInt(context.contentResolver, setting, 0) != 0 }
            catch (_: SecurityException) { false }
        }
    }

    private suspend fun resolveOwner(reason: Reason): CaptureOwnership {
        val initial = owner()
        if (initial !== CaptureOwnership.Unknown || reason == Reason.STARTUP) return initial
        // Shizuku and its shell may still be starting when the host comes back.
        return withTimeoutOrNull(2400) {
            var current = initial
            while (current === CaptureOwnership.Unknown) {
                delay(250)
                current = owner()
            }
            current
        } ?: CaptureOwnership.Unknown
    }

    fun prepare(onFinished: () -> Unit = {}) {
        scope.launch(Dispatchers.Main.immediate) {
            try { acquire(Reason.STARTUP) } finally { onFinished() }
        }
    }

    fun onEngineRecovered() {
        scope.launch(Dispatchers.Main.immediate) {
            if (runtime().getMediaProjection() == null) acquire(Reason.ENGINE_RECOVERY)
        }
    }

    /** Runs on the native launch Binder worker, without holding the runtime lock. */
    fun ensureForStream(explicitRequest: Boolean = true): Boolean {
        if (runtime().getMediaProjection() != null) return true
        if (!enabled() || Looper.myLooper() == Looper.getMainLooper()) return false
        return try {
            val reason = if (explicitRequest) Reason.STREAM else Reason.ENGINE_RECOVERY
            runBlocking { withTimeout(10000) { withContext(Dispatchers.Main) { acquire(reason) } } }
        } catch (_: Exception) { false }
    }

    private suspend fun acquire(reason: Reason): Boolean {
        // Do not start a hidden primary capture just because the host UI was
        // reopened while an explicitly selected independent desktop is active.
        // A new client/explicit permission request may still request normal consent.
        if (reason != Reason.STREAM && runtime().hasIndependentDesktopCapture()) return false
        if (runtime().getMediaProjection() != null) {
            if (enabled()) report(tr("录屏已就绪，可直接连接 Moonlight", "Screen capture is ready. Connect from Moonlight."))
            return true
        }
        if (!enabled()) return false
        val existing = request
        if (existing?.isActive == true) {
            if (reason == Reason.STREAM) streamRequested = true
            return existing.await()
        }
        if (SystemClock.elapsedRealtime() < retryAfter) return false
        streamRequested = reason == Reason.STREAM
        val next = scope.async(Dispatchers.Main.immediate) { attempt(reason) }
        request = next
        return next.await()
    }

    private suspend fun attempt(reason: Reason): Boolean {
        pending = true
        preparationState.value = Preparation.Preparing
        try {
            if (!authorized(context) || !Settings.canDrawOverlays(context)) {
                report(tr("服务已运行，开机即连需要重新完成后台录屏授权", "Service is running. Reauthorize background capture to enable connections after boot."))
                return false
            }
            return withTimeout(if (reason == Reason.STARTUP) 60000L else 8000L) {
                runtime().engineReady.first { it }
                if (HostRecoveryPolicy.waitForCooling(context.getSystemService(PowerManager::class.java).currentThermalStatus)) {
                    report(tr("设备温度过高，降温后可重新恢复录屏", "Device is too hot. Capture can resume once it cools down."))
                    return@withTimeout false
                }
                val keyguard = context.getSystemService(KeyguardManager::class.java)
                if (reason != Reason.STARTUP && keyguard.isDeviceLocked) {
                    report(tr("设备已锁定，解锁后可自动恢复录屏", "Device is locked. Capture will resume after you unlock it."))
                    return@withTimeout false
                }
                while (keyguard.isDeviceLocked) delay(500)
                if (!enabled()) return@withTimeout false
                val current = resolveOwner(reason)
                if (samsungMirroringActive() || current is CaptureOwnership.Active && current.packageName != context.packageName) {
                    report(tr("其他投屏工具正在录屏，等待其结束后恢复", "Another app is capturing the screen. Capture will resume when it stops."))
                    watchForeignCapture()
                    return@withTimeout false
                }
                // A paired client's launch is an explicit request to use the
                // saved AppOps grant. An unattended engine retry still waits
                // for a known owner when Shizuku cannot inspect it.
                if (!current.permitsCapture(context.packageName, reason == Reason.STARTUP, streamRequested)) {
                    report(tr("暂时无法确认录屏占用，连接 Moonlight 时会重试", "Screen capture availability is unknown. Sunshine will retry when Moonlight connects."))
                    return@withTimeout false
                }
                if (runtime().getMediaProjection() == null) {
                    report(tr("正在后台准备录屏，无需打开主页", "Preparing screen capture in the background"))
                    context.startActivity(Intent(context, BootCaptureActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    }, ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle())
                    while (runtime().getMediaProjection() == null) delay(100)
                }
                report(tr("录屏已就绪，可直接连接 Moonlight", "Screen capture is ready. Connect from Moonlight."))
                true
            }
        } catch (error: Exception) {
            if (error is CancellationException && error !is TimeoutCancellationException) throw error
            retryAfter = SystemClock.elapsedRealtime() + 5000
            report(tr("服务仍在运行，后台录屏暂未恢复：${error.javaClass.simpleName}", "Service is running, but background capture has not resumed: ${error.javaClass.simpleName}"))
            return false
        } finally {
            streamRequested = false
            pending = false
            preparationState.value = Preparation.Finished
        }
    }

    fun onCaptureLost() {
        scope.launch(Dispatchers.Main) {
            if (!enabled()) return@launch
            report(tr("录屏会话已结束，下次串流时自动重新申请", "Screen capture ended. Sunshine will request it again on the next stream."))
            val current = owner()
            if (samsungMirroringActive() || current is CaptureOwnership.Active && current.packageName != context.packageName) {
                watchForeignCapture()
            }
        }
    }

    private fun watchForeignCapture() {
        if (foreignWatcher?.isActive == true) return
        foreignWatcher = scope.launch(Dispatchers.Main) {
            while (enabled() && runtime().getMediaProjection() == null) {
                delay(2000)
                if (samsungMirroringActive()) continue
                when (val current = owner()) {
                    CaptureOwnership.None -> {
                        acquire(Reason.FOREIGN_CAPTURE_ENDED)
                        return@launch
                    }
                    CaptureOwnership.Unknown -> {
                        report(tr("录屏占用状态暂不可读，下次串流时重试", "Cannot check screen capture availability. Sunshine will retry on the next stream."))
                        return@launch
                    }
                    is CaptureOwnership.Active -> if (current.packageName == context.packageName) return@launch
                }
            }
        }
    }
}
