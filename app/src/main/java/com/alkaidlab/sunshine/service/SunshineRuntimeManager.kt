package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.i18n.tr
import android.content.Context
import android.content.Intent
import android.hardware.display.VirtualDisplay
import android.hardware.display.DisplayManager
import android.graphics.Point
import android.view.Display
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import com.alkaidlab.sunshine.data.AudioDiagnostics
import com.alkaidlab.sunshine.data.DiagnosticsResponse
import com.alkaidlab.sunshine.data.PerfResponse
import com.alkaidlab.sunshine.data.RuntimeSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SunshineRuntimeManager private constructor() {

    companion object {
        @Volatile
        private var instance: SunshineRuntimeManager? = null

        @JvmStatic
        fun getInstance(): SunshineRuntimeManager {
            return instance ?: synchronized(this) {
                instance ?: SunshineRuntimeManager().also { instance = it }
            }
        }
    }

    private var context: Context? = null
    @Volatile private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile var engineClient: SunshineEngineClient? = null
    private val hostMediaMuteLock = Any()
    private var hostMediaMutePort: AndroidHostMediaMutePort? = null
    private var hostMediaMuteController: HostMediaMuteController? = null
    private val _hostMediaMuteEnabled = MutableStateFlow(false)
    val hostMediaMuteEnabled: StateFlow<Boolean> = _hostMediaMuteEnabled.asStateFlow()
    private val _hostMediaMuteStatus = MutableStateFlow(HostMediaMuteStatus.IDLE)
    val hostMediaMuteStatus: StateFlow<HostMediaMuteStatus> = _hostMediaMuteStatus.asStateFlow()
    @Volatile private var primaryAudioReadyForMute = false
    private val primaryAudioEpochAwaitingDelivery = java.util.concurrent.atomic.AtomicLong(-1L)

    // Only sample while a mute may be owned. The poll observes hardware volume
    // and route changes without changing or repeatedly asserting user volume.
    private val hostMediaMuteCheck = object : Runnable {
        override fun run() {
            synchronized(this@SunshineRuntimeManager) { updateHostMediaMute() }
        }
    }

    @Synchronized
    fun setHostMediaMute(enabled: Boolean): Boolean {
        val port = hostMediaMutePort ?: return false
        if (!port.setEnabled(enabled)) return false
        _hostMediaMuteEnabled.value = enabled
        updateHostMediaMute()
        return true
    }

    private fun updateHostMediaMute(): Unit = synchronized(hostMediaMuteLock) {
        val enabled = _hostMediaMuteEnabled.value
        val hasStreams = activeSessions.isNotEmpty()
        val ready = primaryAudioReadyForMute && audioCapturing
        val controller = hostMediaMuteController ?: return@synchronized
        val status = controller.update(enabled, hasStreams, ready)
        val previousStatus = _hostMediaMuteStatus.value
        // Keep actionable restoration warnings visible until an explicit retry or
        // next eligible stream instead of immediately hiding them on idle.
        if (status != HostMediaMuteStatus.IDLE || enabled && hasStreams ||
            previousStatus != HostMediaMuteStatus.RESTORE_FAILED && previousStatus != HostMediaMuteStatus.ROUTE_CHANGED) {
            _hostMediaMuteStatus.value = status
        }
        captureHandler.removeCallbacks(hostMediaMuteCheck)
        if (enabled && hasStreams && ready && controller.hasOwnedMute())
            captureHandler.postDelayed(hostMediaMuteCheck, 350L)
        Unit
    }

    private val frameDispatcher = SunshineFrameDispatcher()
    private val captureHandler = Handler(Looper.getMainLooper())
    private val _virtualScreenState = MutableStateFlow(VirtualScreenState())
    private val _engineReady = MutableStateFlow(false)
    val engineReady: StateFlow<Boolean> = _engineReady.asStateFlow()
    fun setEngineReady(ready: Boolean) { _engineReady.value = ready }
    val virtualScreenState: StateFlow<VirtualScreenState> = _virtualScreenState.asStateFlow()
    private var virtualScreenClient: VirtualScreenClient? = null
    @Volatile private var preparingLocalDex = false
    val sourceDisplayId: Int get() = _virtualScreenState.value.displayId.takeIf { _virtualScreenState.value.active } ?: Display.DEFAULT_DISPLAY
    val virtualSourceFrameLimit: Int get() = frameDispatcher.virtualSourceFrameLimit
    private var captureDisplayManager: DisplayManager? = null
    private val _fullscreenBusy = MutableStateFlow(false)
    private val fullscreenScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    val fullscreenBusy: StateFlow<Boolean> = _fullscreenBusy.asStateFlow()
    private val _streamDisplayMode = MutableStateFlow(StreamDisplayMode.DEFAULT)
    val streamDisplayMode: StateFlow<StreamDisplayMode> = _streamDisplayMode.asStateFlow()
    private val displayModeMutex = Mutex()
    private val displayModeChanges = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var fullscreenOwner: Long? = null
    private var appliedFullscreen: List<Long>? = null
    private val captureDisplayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {
            val observed = _virtualScreenState.value
            if (displayId == observed.displayId && observed.active && !observed.busy)
                fullscreenScope.launch(Dispatchers.Main) {
                    // The notification is queued; do not close a different display
                    // that may have been created or a display that is still present.
                    if (VirtualDesktopContinuity.sameDisplay(observed, _virtualScreenState.value) &&
                        captureDisplayManager?.getDisplay(displayId) == null) {
                        exitVirtualScreen(VirtualDesktopContinuity.ExitReason.DISPLAY_REMOVED)
                    }
                }
        }
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) syncCaptureSize()
            val current = _virtualScreenState.value
            if (current.active && current.mode == "desktop" && current.displayId == displayId) {
                captureDisplayManager?.getDisplay(displayId)?.let { display ->
                    if (current.systemDexMirror && display.state != Display.STATE_ON && !current.busy) {
                        if (current.displayId == Display.DEFAULT_DISPLAY) {
                            // Closing a tablet cover powers off display 0; it does not
                            // remove the native desktop. Keep logical rendering awake
                            // and blank only the physical panel instead of exiting DeX.
                            SunshineLogManager.log("VIRTUAL_POWER", "Primary DeX slept; recovering with physical panel blanked")
                            fullscreenScope.launch(Dispatchers.Main) { setVirtualScreenPanelOff(true) }
                        } else {
                            SunshineLogManager.log("VIRTUAL_EXIT", "Native secondary display powered off")
                            fullscreenScope.launch(Dispatchers.Main) { exitVirtualScreen(VirtualDesktopContinuity.ExitReason.DEX_POWERED_OFF) }
                        }
                        return
                    }
                    if (_virtualScreenState.compareAndSet(current, current.copy(actualRefreshRate = display.refreshRate)) &&
                        current.actualRefreshRate != display.refreshRate) {
                        frameDispatcher.setVirtualSource(true, display.refreshRate)
                        engineClient?.configureCanvas(current.width, current.height, false, false)
                    }
                }
            }
        }
    }

    init {
        fullscreenScope.launch {
            for (ignored in displayModeChanges) {
                val result = applyStreamDisplayMode()
                if (!result.applied) SunshineLogManager.log("DISPLAY_MODE", result.message)
            }
        }
        frameDispatcher.setOnSourceCadenceRaisedListener { generation ->
            captureHandler.post {
                val state = _virtualScreenState.value
                if (generation == frameDispatcher.sourceGeneration && state.active && state.mode == "desktop") {
                    engineClient?.configureCanvas(state.width, state.height, false, false)
                    SunshineLogManager.log("SOURCE_FPS", "Producer timestamps demonstrate ${frameDispatcher.virtualSourceFrameLimit}fps; display reports ${state.actualRefreshRate}Hz")
                }
            }
        }
    }

    private fun displayCaptureSize(fallbackWidth: Int, fallbackHeight: Int): IntArray {
        _virtualScreenState.value.takeIf { it.active && it.mode == "desktop" }?.let { return intArrayOf(it.width, it.height) }
        val primarySize = Point()
        @Suppress("DEPRECATION") captureDisplayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(primarySize)
        if (primarySize.x > 0 && primarySize.y > 0) return intArrayOf(primarySize.x, primarySize.y)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val manager = context?.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
            val bounds = manager?.maximumWindowMetrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0)
                return intArrayOf(bounds.width(), bounds.height())
        }
        val size = Point()
        captureDisplayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(size)
        return if (size.x > 0 && size.y > 0) intArrayOf(size.x, size.y)
        else intArrayOf(fallbackWidth.coerceAtLeast(1), fallbackHeight.coerceAtLeast(1))
    }

    /** A low-resolution or differently oriented first client must never shrink later clients. */
    private fun syncCaptureSize(): Boolean {
        if ((_virtualScreenState.value.active && _virtualScreenState.value.mode == "desktop") || _virtualScreenState.value.busy) return true
        val display = virtualDisplay ?: return false
        if (!frameDispatcher.isRunning) return false
        frameDispatcher.sourceRotation = captureDisplayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
        val size = displayCaptureSize(frameDispatcher.sourceWidth, frameDispatcher.sourceHeight)
        if (size[0] == frameDispatcher.sourceWidth && size[1] == frameDispatcher.sourceHeight) {
            engineClient?.configureCanvas(size[0], size[1], autoRotateEnabled, rotationCompatEnabled)
            return true
        }
        val oldWidth = frameDispatcher.sourceWidth
        val oldHeight = frameDispatcher.sourceHeight
        try {
            display.surface = null
            val resizedSurface = frameDispatcher.resizeCaptureSync(size[0], size[1])
                ?: throw IllegalStateException("Capture surface resize failed")
            display.resize(size[0], size[1], context?.resources?.displayMetrics?.densityDpi ?: 300)
            display.surface = resizedSurface
            engineClient?.configureCanvas(size[0], size[1], autoRotateEnabled, rotationCompatEnabled)
            SunshineLogManager.log("VD", "Capture resized to ${size[0]}x${size[1]} (display pixels)")
            return true
        } catch (e: Exception) {
            try {
                display.resize(oldWidth, oldHeight, context?.resources?.displayMetrics?.densityDpi ?: 300)
                display.surface = frameDispatcher.captureSurfaceForSize(oldWidth, oldHeight)
                    ?: frameDispatcher.resizeCaptureSync(oldWidth, oldHeight)
            } catch (_: Exception) {}
            SunshineLogManager.log("VD_ERR", "Capture resize failed: ${e.message}")
            return false
        }
    }
    private var appSessionGuard: AppSessionGuard? = null
    private fun ensureAppGuard(): AppSessionGuard? {
        if (appSessionGuard == null) context?.let { ctx ->
            appSessionGuard = AppSessionGuard(ctx) { threadId ->
                val video = engineClient?.videoSessions()?.firstOrNull { it.threadId == threadId }
                video != null && engineClient?.controlVideo(video.sessionId, 3) == true
            }
        }
        return appSessionGuard
    }
    fun nativeAppsJson(): String { return try {
        val ctx = context ?: return "{\"apps\":[]}"
        com.google.gson.Gson().toJson(AppCatalog.read(java.io.File(ctx.filesDir, "apps.json")))
    } catch (_: Exception) { "{\"apps\":[]}" } }
    @Volatile var captureRecovery: BootCaptureBootstrap? = null

    fun prepareApp(appId: Int): Boolean { return try {
        val ctx = context ?: return false
        val app = AppCatalog.read(java.io.File(ctx.filesDir, "apps.json")).apps.firstOrNull { it.id?.toIntOrNull() == appId } ?: return false
        if (app.singleApp && !PrivilegedShell.available()) return false
        if (mediaProjection == null && captureRecovery?.ensureForStream() != true) {
            SunshineLogManager.log("CAPTURE_REQUIRED", "Launch deferred until a screen capture session is available")
            return false
        }
        app.cmd.isNullOrBlank() || launchAppByCommand(app.cmd)
    } catch (_: Exception) { false } }


    // Streaming State
    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _encoderError = MutableStateFlow<String?>(null)
    val encoderError: StateFlow<String?> = _encoderError.asStateFlow()
    fun reportEncoderError(error: String) { _encoderError.value = error; SunshineLogManager.log("ENCODER_ERR", error) }
    fun dismissEncoderError() { _encoderError.value = null }
    @Volatile var encoderH264: String = "auto"
        private set
    @Volatile var encoderHevc: String = "auto"
        private set

    private val pinPairing = PinPairingController(submitToEngine = { pin -> engineClient?.submitPin(pin) == true })
    val pinRequested: StateFlow<String?> = pinPairing.pinRequested

    private val _activeSessionsFlow = MutableStateFlow<List<RuntimeSession>>(emptyList())
    val activeSessionsFlow: StateFlow<List<RuntimeSession>> = _activeSessionsFlow.asStateFlow()

    private val _perfFlow = MutableStateFlow(PerfResponse())
    val perfFlow: StateFlow<PerfResponse> = _perfFlow.asStateFlow()

    private val activeSessions = CopyOnWriteArrayList<RuntimeSession>()
    private var streamStartTime: Long = 0

    @Volatile
    private var lastDiscoveredClient: String? = null

    // Telemetry & Config State
    @Volatile private var lastFps: Double = 0.0
    @Volatile private var lastEncodeTimeMs: Double = 0.0
    @Volatile private var lastNetworkLatencyMs: Double? = null
    @Volatile private var lastNetworkProbeIp: String? = null
    @Volatile private var lastNetworkSampleMs = 0L
    @Volatile private var lastBitrate: Int = 10000
    private var lastWidth: Int = 0
    private var lastHeight: Int = 0
    private val lastCodec = tr("未知（原生未上报）", "Unknown (not reported by the engine)")
    private var clientUuid: String = ""

    @Volatile var hevcEnabled: Boolean = true
        private set
    @Volatile var rotationCompatEnabled: Boolean = false
    @Volatile var autoRotateEnabled: Boolean = true
        private set
    @Volatile var autoScaleEnabled: Boolean = true
        private set
    @Volatile var configuredMaxBitrate: Int = 50000
        private set
    @Volatile var configuredMinBitrate: Int = 5000
        private set

    private val _streamingSettings = MutableStateFlow(StreamingSettings())
    val streamingSettings: StateFlow<StreamingSettings> = _streamingSettings.asStateFlow()

    private var telemetryThread: Thread? = null
    @Volatile private var telemetryEpoch = 0L
    private var prevTxBytes: Long = -1L
    private var prevTxTimeMs: Long = 0L

    // Shizuku Input injection reflection
    private var remoteWake: RemoteInputWakeManager? = null
    fun onRemoteInput() { if (!_virtualScreenState.value.active && !_virtualScreenState.value.busy) remoteWake?.onInput(_isStreaming.value) }
    fun onVideoFrameProgress(threadId: Long, presentationTimeUs: Long, released: Boolean) {
        frameDispatcher.frameProgress(threadId, presentationTimeUs, released)
    }
    private var inputManager: Any? = null
    private var injectInputMethod: Method? = null

    fun initialize(appContext: Context) {
        this.context = appContext.applicationContext
        synchronized(hostMediaMuteLock) {
            if (hostMediaMuteController == null) {
                val port = AndroidHostMediaMutePort(appContext)
                hostMediaMutePort = port
                _hostMediaMuteEnabled.value = port.enabled()
                hostMediaMuteController = HostMediaMuteController(port).also {
                    _hostMediaMuteStatus.value = it.recover()
                }
            }
        }
        _streamDisplayMode.value = StreamDisplayPreferences(appContext).read()
        if (captureDisplayManager == null) {
            captureDisplayManager = appContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            captureDisplayManager?.registerDisplayListener(captureDisplayListener, captureHandler)
        }
        remoteWake = RemoteInputWakeManager(appContext.applicationContext, ::injectWakeKey)
        com.alkaidlab.sunshine.engine.InputBroker.setContext(appContext)
        reloadConfig(this.context)
        initShizukuInput()
        frameDispatcher.setOnSurfaceEvictedListener { _ ->
            // Rendering failure is not proof of native disconnect. Preserve lifecycle identities
            // until the engine reports stop, so a bad surface cannot trigger a global restart.
            SunshineLogManager.log("STREAM", "Client surface evicted; awaiting native disconnect")
        }
    }

    @Synchronized
    fun reloadConfig(ctx: Context? = this.context) {
        val c = ctx ?: return
        try {
            val confFile = java.io.File(c.filesDir, "sunshine.conf")
            if (confFile.exists()) {
                val props = mutableMapOf<String, String>()
                confFile.readLines().forEach { line ->
                    val t = line.trim()
                    if (t.isNotEmpty() && !t.startsWith("#") && t.contains("=")) {
                        val parts = t.split("=", limit = 2)
                        props[parts[0].trim()] = parts[1].trim()
                    }
                }
                encoderH264 = props["encoder_h264"] ?: "auto"
                encoderHevc = props["encoder_hevc"] ?: "auto"
                engineClient?.configureEncoders(encoderH264, encoderHevc)
                hevcEnabled = (props["hevc_mode"] ?: "enabled") != "disabled"
                autoRotateEnabled = (props["auto_rotate"] ?: "true") != "false"
                rotationCompatEnabled = props["rotation_compat"] == "true"
                val capture = if (frameDispatcher.isRunning) intArrayOf(frameDispatcher.sourceWidth, frameDispatcher.sourceHeight)
                    else displayCaptureSize(1, 1)
                engineClient?.configureCanvas(capture[0], capture[1], autoRotateEnabled, rotationCompatEnabled)
                autoScaleEnabled = (props["auto_scale"] ?: "true") != "false"
                configuredMaxBitrate = (props["max_bitrate"]?.toIntOrNull() ?: 50000).coerceIn(1000, 150000)
                configuredMinBitrate = (props["min_bitrate"]?.toIntOrNull() ?: 5000).coerceIn(1000, configuredMaxBitrate)
                val settings = StreamingSettings.from(props)
                _streamingSettings.value = settings
                frameDispatcher.configure(settings)
                com.alkaidlab.sunshine.engine.InputBroker.setRemoteCursorEnabled(settings.remoteCursorOverlay)
                engineClient?.configureRemoteCursor(settings.remoteCursorOverlay)
                engineClient?.configureVideo(configuredMinBitrate, configuredMaxBitrate, settings.maxFps)
                if (audioBufferMs != settings.audioBufferMs) {
                    audioBuffer = PcmAudioBuffer(maxOf(settings.audioBufferMs * 96, audioPacketFloats))
                    audioBufferMs = settings.audioBufferMs
                }
            }
        } catch (e: Exception) {
            SunshineLogManager.log("CONFIG_WARN", "reloadConfig error: ${e.message}")
        }
    }

    fun launchAppByCommand(cmd: String): Boolean {
        val ctx = context ?: return false
        val pkg = cmd.trim()
        if (!pkg.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))) return false
        return try {
            val intent = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return false
            val component = intent.component ?: return false
            if (PrivilegedShell.available()) {
                val output = PrivilegedShell.run(arrayOf("am", "start", "-n", component.flattenToString()), 3000) ?: return false
                if (output.contains("Error:", true) || output.contains("Exception", true)) return false
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(intent)
            }
            SunshineLogManager.log("APP_LAUNCH", "Launched selected application")
            true
        } catch (e: Exception) {
            SunshineLogManager.log("APP_ERR", "Application could not be opened: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun startTelemetryLoop() {
        if (telemetryThread?.isAlive == true) return
        prevTxBytes = android.net.TrafficStats.getUidTxBytes(android.os.Process.myUid())
        prevTxTimeMs = SystemClock.elapsedRealtime()

        val epoch = ++telemetryEpoch
        telemetryThread = Thread({
            val timeRegex = Regex("time=([0-9.]+)")
            while (_isStreaming.value && telemetryEpoch == epoch && !Thread.currentThread().isInterrupted) {
                try {
                    Thread.sleep(1000)
                    if (!_isStreaming.value || telemetryEpoch != epoch) break

                    // 1. Sample real-time FPS & GPU->Hardware Encoder surface latency
                    val (measuredFps, measuredEncodeMs) = frameDispatcher.sampleTelemetry()
                    lastFps = measuredFps
                    lastEncodeTimeMs = measuredEncodeMs

                    // 2. Sample real-time process network TX bitrate via TrafficStats
                    val nowTx = android.net.TrafficStats.getUidTxBytes(android.os.Process.myUid())
                    val nowMs = SystemClock.elapsedRealtime()
                    if (prevTxBytes >= 0 && nowTx >= prevTxBytes && nowMs > prevTxTimeMs) {
                        val deltaBytes = nowTx - prevTxBytes
                        val elapsedSec = (nowMs - prevTxTimeMs) / 1000.0
                        val kbps = ((deltaBytes * 8.0) / elapsedSec / 1000.0).toInt()
                        lastBitrate = kbps
                    }
                    prevTxBytes = nowTx
                    prevTxTimeMs = nowMs

                    // 3. Auto-detect connected peer IPs from /proc/net/tcp & /proc/net/tcp6
                    val peerIps = detectConnectedPeerIps()
                    if (peerIps.isNotEmpty()) {
                        lastDiscoveredClient = peerIps.last()
                    }

                    // ICMP is a peer probe, not a video transport/encode latency measurement.
                    val probeIp = activeSessions.lastOrNull()?.clientIp?.takeIf { it != "127.0.0.1" }
                        ?: peerIps.lastOrNull()
                    if (probeIp != null && probeIp != "127.0.0.1") {
                        val rtt = measurePingRttMs(probeIp, timeRegex)
                        if (rtt != null && rtt > 0.0) {
                            lastNetworkLatencyMs = rtt
                            lastNetworkProbeIp = probeIp
                            lastNetworkSampleMs = SystemClock.elapsedRealtime()
                        }
                    }

                    if (telemetryEpoch != epoch || Thread.currentThread().isInterrupted) break
                    val nativeVideo = engineClient?.videoSessions().orEmpty().associateBy { it.threadId }
                    synchronized(this@SunshineRuntimeManager) {
                        if (activeSessions.isNotEmpty()) {
                            var changed = false
                            val updated = activeSessions.mapIndexed { idx, s ->
                                val resolvedIp = if (s.clientIp == "127.0.0.1" && peerIps.isNotEmpty()) {
                                    peerIps.getOrElse(idx) { peerIps.last() }
                                } else s.clientIp
                                val resolvedName = if (s.clientName.startsWith("Moonlight Client") && s.clientUuid.isNullOrBlank() && resolvedIp != "127.0.0.1") {
                                    "Moonlight ($resolvedIp)"
                                } else s.clientName
                                val video = nativeVideo[s.videoThreadId]
                                if (s.clientIp != resolvedIp || s.clientName != resolvedName ||
                                    (video != null && (s.sessionId != video.sessionId || s.bitrate != video.appliedBitrateKbps || s.codec != video.codec))) {
                                    changed = true
                                    s.copy(clientName = resolvedName, clientIp = resolvedIp,
                                        sessionId = video?.sessionId ?: s.sessionId,
                                        bitrate = video?.appliedBitrateKbps ?: s.bitrate,
                                        codec = video?.codec ?: s.codec)
                                } else s
                            }
                            if (changed) {
                                activeSessions.clear()
                                activeSessions.addAll(updated)
                                _activeSessionsFlow.value = activeSessions.toList()
                            }
                        }
                    }

                    // 6. Keep physical display orientation updated if auto_rotate is enabled
                    if (autoRotateEnabled) {
                        com.alkaidlab.sunshine.engine.InputBroker.updateDisplayDimensions()
                    }

                    // 7. Emit fresh PerfResponse to StateFlow
                    _perfFlow.value = getPerfSnapshot()
                } catch (_: InterruptedException) {
                    break
                } catch (_: Throwable) {}
            }
        }, "Sunshine-Telemetry").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopTelemetryLoop() {
        ++telemetryEpoch
        try {
            telemetryThread?.interrupt()
        } catch (_: Throwable) {}
        telemetryThread = null
    }

    private fun detectConnectedPeerIps(): List<String> {
        val result = linkedSetOf<String>()
        val sunshinePortsHex = setOf("BB70", "BB75", "BB8A", "BB7E") // 47984, 47989, 48010, 47998
        listOf("/proc/net/tcp6", "/proc/net/tcp").forEach { path ->
            try {
                java.io.File(path).forEachLine { line ->
                    val parts = line.trim().split(Regex("\\s+"))
                    if (parts.size >= 4) {
                        val local = parts[1].uppercase()
                        val remote = parts[2].uppercase()
                        val localPort = local.substringAfter(":", "")
                        if (localPort in sunshinePortsHex) {
                            val remHex = remote.substringBefore(":", "")
                            val ip = decodeProcHexIp(remHex)
                            if (ip != null && ip != "127.0.0.1" && ip != "0.0.0.0" && !ip.startsWith("0:")) {
                                result.add(ip)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
        return result.toList()
    }

    private fun decodeProcHexIp(hex: String): String? {
        return try {
            if (hex.length == 8) {
                val b0 = hex.substring(6, 8).toInt(16)
                val b1 = hex.substring(4, 6).toInt(16)
                val b2 = hex.substring(2, 4).toInt(16)
                val b3 = hex.substring(0, 2).toInt(16)
                if (b0 == 0 && b1 == 0 && b2 == 0 && b3 == 0) null else "$b0.$b1.$b2.$b3"
            } else if (hex.length == 32 && hex.startsWith("0000000000000000FFFF0000")) {
                decodeProcHexIp(hex.substring(24, 32))
            } else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun measurePingRttMs(ip: String, timeRegex: Regex): Double? {
        var proc: java.lang.Process? = null
        return try {
            proc = ProcessBuilder("ping", "-c", "1", "-W", "1", ip).redirectErrorStream(true).start()
            if (!proc.waitFor(800, java.util.concurrent.TimeUnit.MILLISECONDS)) return null
            timeRegex.find(proc.inputStream.bufferedReader().readText())?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (_: Exception) {
            null
        } finally {
            proc?.destroy()
        }
    }

    @Synchronized
    fun setMediaProjection(projection: MediaProjection?) {
        if (mediaProjection !== projection) {
            pauseAudioCapture()
            audioRetryCount = 0
        }
        this.mediaProjection = projection
        engineClient?.setCaptureAuthorized(projection != null)
        SunshineLogManager.log("MEDIA_PROJ", if (projection != null) "MediaProjection set" else "MediaProjection cleared")
        if (projection != null && activeSessions.isNotEmpty()) captureHandler.post {
            if (mediaProjection !== projection) return@post
            val sessions = activeSessions.toList()
            sessions.maxOfOrNull { it.audioPacketDurationMs }?.let { startAudioCapture(it) }
            sessions.forEach { attachCurrentStreamSurface(it.videoThreadId, it.startTime) }
        }
    }

    fun getMediaProjection(): MediaProjection? = mediaProjection

    /** An explicitly requested Sunshine-owned display is a different producer from
     * the MediaProjection mirror of display 0. This never authorizes mirroring 0. */
    fun hasIndependentDesktopCapture(): Boolean = VirtualDesktopContinuity.independentDesktop(
        _virtualScreenState.value, frameDispatcher.sourceIsVirtual, frameDispatcher.isRunning)

    fun getCaptureDimensions(width: Int, height: Int): IntArray = displayCaptureSize(width, height)

    private fun displayClient(): VirtualScreenClient {
        return virtualScreenClient ?: VirtualScreenClient(checkNotNull(context)) {
            captureHandler.post {
                val observed = _virtualScreenState.value
                if (observed.active) fullscreenScope.launch(Dispatchers.Main) {
                    if (VirtualDesktopContinuity.sameDisplay(observed, _virtualScreenState.value))
                        exitVirtualScreen(VirtualDesktopContinuity.ExitReason.DISPLAY_SERVICE_LOST)
                }
            }
        }.also { virtualScreenClient = it }
    }

    suspend fun createVirtualScreen(): FullscreenDisplay.Result = withContext(Dispatchers.Main + NonCancellable) {
        if (_virtualScreenState.value.busy || fullscreenBusy.value) return@withContext FullscreenDisplay.Result(false, tr("显示正在切换，请稍后重试", "Display mode is changing. Try again shortly."))
        if (_virtualScreenState.value.active) return@withContext FullscreenDisplay.Result(true, tr("虚拟屏已创建", "Virtual display is already active"))
        val session = activeSessions.firstOrNull { it.videoThreadId == fullscreenOwner } ?: activeSessions.firstOrNull()
            ?: return@withContext FullscreenDisplay.Result(false, tr("先连接 Moonlight，再创建虚拟屏", "Connect Moonlight before creating a virtual display"))
        val ctx = context ?: return@withContext FullscreenDisplay.Result(false, tr("服务未启动", "Service has not started"))
        if (mediaProjection == null || !frameDispatcher.isRunning) return@withContext FullscreenDisplay.Result(false, tr("先允许屏幕录制并建立串流连接", "Allow screen capture and start a stream first"))
        val props = java.io.File(ctx.filesDir, "sunshine.conf").readLines().mapNotNull { line ->
            val parts = line.trim().takeUnless { it.startsWith("#") }?.split('=', limit = 2)
            if (parts?.size == 2) parts[0].trim() to parts[1].trim() else null
        }.toMap()
        val mode = if (props["virtual_screen_mode"] == "desktop") "desktop" else "screen_off"
        val density = props["virtual_screen_density"]?.toIntOrNull()?.coerceIn(120, 640) ?: 240
        val native = engineClient?.videoSessions()?.firstOrNull { it.threadId == session.videoThreadId }
        val systemDesktop = props["virtual_screen_desktop"] == "system"
        val sunshineDesktop = mode == "desktop" && !systemDesktop
        val displayMode = _streamDisplayMode.value
        val nativeRequest = SunshineDesktopResolution.clientSize(native?.requestedWidth, native?.requestedHeight)
        // The runtime session dimensions are the output encoder size, which may
        // already have been replaced by the primary display's portrait size.
        if (sunshineDesktop && nativeRequest == null)
            return@withContext FullscreenDisplay.Result(false, tr("暂未读取到 Moonlight 请求的分辨率，请稍后重试", "The Moonlight request resolution is not ready. Try again shortly."))
        val size = if (SunshineDesktopResolution.followsClient(sunshineDesktop, displayMode))
            nativeRequest ?: FullscreenDisplay.Size(session.width, session.height) else primaryDefaultSize()
        val width = size.width
        val height = size.height
        val refreshRate = minOf(native?.requestedFps?.takeIf { it > 0 } ?: session.fps, streamingSettings.value.maxFps).coerceIn(15, 240)
        val samsungDex = systemDesktop && Build.MANUFACTURER.equals("samsung", true)
        val highRefresh = props["experimental_desktop_high_refresh"] == "true"
        var detachedPhysicalCapture: VirtualDisplay? = null
        var originalPhysicalSurface: Surface? = null
        _virtualScreenState.value = VirtualScreenState(busy = true, width = width, height = height, mode = mode)
        if (mode == "desktop") pauseAudioCapture()
        try {
            val client = displayClient()
            client.connect()
            if (mode == "screen_off") {
                check(withContext(Dispatchers.IO) { client.blankMain() }) { tr("无法关闭主屏显示面板", "Could not turn off the main display panel") }
                check(activeSessions.any { it.videoThreadId == session.videoThreadId }) { tr("连接已结束", "The connection ended") }
                _virtualScreenState.value = VirtualScreenState(active = true, displayId = 0,
                    width = frameDispatcher.sourceWidth, height = frameDispatcher.sourceHeight, mode = mode, launcher = tr("原主屏画面", "Main screen"),
                    mainPanelOff = true)
                SunshineLogManager.log("SCREEN_OFF_STREAM", "Physical panel blanked; original display and input remain active")
                return@withContext FullscreenDisplay.Result(true, tr("已开始主屏息屏串流，继续显示原主屏画面", "Streaming the main screen with the physical panel off"))
            }
            if (samsungDex) {
                val pending = withContext(Dispatchers.IO) { client.prepareLocalDex() }
                if (pending) {
                    preparingLocalDex = true
                    val route = org.json.JSONObject(client.snapshot()).optString("dex_route_detail")
                    _virtualScreenState.value = _virtualScreenState.value.copy(detail = route.ifBlank { tr("请在三星 DeX 列表选择 Sunshine Local DeX，并确认立即开始", "Choose Sunshine Local DeX from the Samsung DeX list and confirm Start now") })
                    var ready = false
                    // This includes human interaction with Samsung's device list,
                    // consent and first-use pages. A one-minute deadline can tear
                    // down the receiver while the user is still confirming it.
                    val confirmationDeadline = android.os.SystemClock.uptimeMillis() + 180_000
                    while (android.os.SystemClock.uptimeMillis() < confirmationDeadline) {
                        check(activeSessions.any { it.videoThreadId == session.videoThreadId }) { tr("连接已结束", "The connection ended") }
                        val status = withContext(Dispatchers.IO) { org.json.JSONObject(client.snapshot()) }
                        val stage = status.optString("local_dex_stage")
                        val hint = when {
                            stage.contains("main_channel") || stage.contains("connection_allowed") -> tr("请确认三星系统弹出的立即开始；正在建立本机 DeX", "Confirm Start now on the Samsung prompt to connect local DeX")
                            stage.startsWith("wfd_") -> tr("三星 DeX 已连接，正在等待系统桌面显示", "Samsung DeX connected. Waiting for the desktop.")
                            else -> route.ifBlank { tr("请在三星 DeX 列表选择 Sunshine Local DeX，再确认立即开始", "Choose Sunshine Local DeX from the Samsung DeX list, then confirm Start now") }
                        }
                        if (_virtualScreenState.value.detail != hint) _virtualScreenState.value = _virtualScreenState.value.copy(detail = hint)
                        check(status.optString("local_dex_error").isEmpty()) { tr("本机 DeX：${status.optString("local_dex_error")}", "Local DeX: ${status.optString("local_dex_error")}") }
                        if (status.optBoolean("local_dex_ready")) { ready = true; break }
                        kotlinx.coroutines.delay(250)
                    }
                    check(ready) { tr("三星 DeX 等待超时：${_virtualScreenState.value.detail}", "Timed out waiting for Samsung DeX: ${_virtualScreenState.value.detail}") }
                    preparingLocalDex = false
                }
            }
            // Resize the real external DeX workspace before allocating the capture
            // surface. Primary/tablet DeX keeps its existing main-screen dimensions.
            val ready = org.json.JSONObject(withContext(Dispatchers.IO) { client.configureDesktop(width, height, samsungDex,
                _streamDisplayMode.value == StreamDisplayMode.FULLSCREEN) })
            val captureWidth = if (samsungDex) ready.optInt("native_dex_width").takeIf { it in 1..8192 } ?: width else width
            val captureHeight = if (samsungDex) ready.optInt("native_dex_height").takeIf { it in 1..8192 } ?: height else height
            val physical = checkNotNull(virtualDisplay) { "Physical capture is not available" }
            originalPhysicalSurface = physical.surface
            detachedPhysicalCapture = physical
            physical.surface = null
            val surface = frameDispatcher.resizeCaptureSync(captureWidth, captureHeight) ?: error(tr("无法切换虚拟屏采集画布", "Could not switch the capture surface to the virtual display"))
            val id = withContext(Dispatchers.IO) { client.create(captureWidth, captureHeight, density, surface, mode, refreshRate, systemDesktop, highRefresh) }
            val created = org.json.JSONObject(client.snapshot())
            check(id > 0 || (id == 0 && created.optBoolean("system_dex_mirror") && created.optBoolean("dex_active"))) { tr("系统没有返回有效的桌面显示 ID", "Android did not return a valid desktop display ID") }
            check(activeSessions.any { it.videoThreadId == session.videoThreadId }) { tr("创建期间连接已结束", "The connection ended while the display was being created") }
            val snapshot = org.json.JSONObject(client.snapshot())
            snapshot.optString("local_dex_stage").takeIf { it.startsWith("wfd_status:") }?.let {
                SunshineLogManager.log("DEX_TRANSPORT", it.removePrefix("wfd_status:"))
            }
            val description = snapshot.optString("launcher", tr("Sunshine 桌面", "Sunshine desktop"))
            _virtualScreenState.value = VirtualScreenState(active = true, displayId = id, width = captureWidth, height = captureHeight,
                mode = mode, launcher = description, requestedRefreshRate = snapshot.optInt("requested_refresh_rate"),
                actualRefreshRate = snapshot.optDouble("actual_refresh_rate", 0.0).toFloat(),
                refreshRateRequestSupported = snapshot.optBoolean("refresh_rate_request_supported"),
                dexRequested = samsungDex, dexActive = snapshot.optBoolean("dex_active"), detail = snapshot.optString("detail"),
                systemDexMirror = snapshot.optBoolean("system_dex_mirror"), desktopControls = false,
                retainedDisplayId = snapshot.optInt("retained_display_id", -1), sunshineDesktop = sunshineDesktop)
            frameDispatcher.setVirtualSource(true, snapshot.optDouble("actual_refresh_rate", 60.0).toFloat())
            frameDispatcher.sourceRotation = 0
            engineClient?.configureCanvas(captureWidth, captureHeight, false, false)
            SunshineLogManager.log("VIRTUAL_SCREEN", "Created display=$id, ${captureWidth}x$captureHeight, mode=$mode, launcher=$description")
            FullscreenDisplay.Result(true, if (snapshot.optBoolean("system_dex_mirror"))
                tr("已开始串流 $captureWidth × $captureHeight · $description", "Streaming at $captureWidth × $captureHeight · $description") else tr("已创建 $captureWidth × $captureHeight 虚拟屏 · $description", "Created a $captureWidth × $captureHeight virtual display · $description"))
        } catch (error: Exception) {
            val message = DisplayFailureMessage.from(error)
            SunshineLogManager.log("VIRTUAL_SCREEN_ERR", message)
            android.util.Log.e("SunshineVirtualScreen", "Desktop/display switch failed", error)
            _virtualScreenState.value = VirtualScreenState(busy = true, error = message)
            val disconnected = withContext(NonCancellable + Dispatchers.IO) {
                runCatching { virtualScreenClient?.close(); Unit }
            }
            detachedPhysicalCapture?.let { recoverPhysicalCapture(disconnected, it, originalPhysicalSurface) }
            FullscreenDisplay.Result(false, tr("虚拟屏未创建：$message", "Could not create the virtual display: $message"))
        } finally {
            preparingLocalDex = false
            _virtualScreenState.value = _virtualScreenState.value.copy(busy = false)
            if (mode == "desktop") restartAudioForDisplay()
        }
    }

    @Synchronized
    private fun restorePhysicalCapture(expected: VirtualDisplay? = null, originalSurface: Surface? = null) {
        // Full projection teardown can run while the secondary-display binder call
        // is suspended. Do not recreate or reauthorize an ended capture session.
        if (activeSessions.isEmpty() || (expected != null && virtualDisplay !== expected)) return
        val projection = checkNotNull(mediaProjection) { "Screen recording permission is no longer available" }
        val physical = virtualDisplay
        val dimensions = displayCaptureSize(lastWidth, lastHeight)
        val width = dimensions[0]
        val height = dimensions[1]
        val surface = PhysicalCaptureSurface.select(
            originalSurface ?: physical?.surface,
            frameDispatcher.captureSurfaceForSize(width, height),
        ) { checkNotNull(frameDispatcher.resizeCaptureSync(width, height)) { "Cannot restore physical capture surface" } }
        val density = context?.resources?.displayMetrics?.densityDpi ?: 300
        if (physical != null) {
            physical.resize(width, height, density)
            physical.surface = surface
        } else {
            // Only a fresh, actually granted MediaProjection is used here. The
            // stopped projection has been cleared and is never reused.
            virtualDisplay = projection.createVirtualDisplay("SunshineVirtualDisplay", width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)
        }
        frameDispatcher.setVirtualSource(false)
        frameDispatcher.sourceRotation = captureDisplayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
        engineClient?.configureCanvas(width, height, autoRotateEnabled, rotationCompatEnabled)
    }

    private fun recoverPhysicalCapture(disconnected: Result<Unit>, expected: VirtualDisplay? = null, original: Surface? = null) {
        val failure = runCatching {
            disconnected.getOrThrow()
            restorePhysicalCapture(expected, original)
        }.exceptionOrNull() ?: return
        SunshineLogManager.log("VIRTUAL_SCREEN_ROLLBACK_ERR", DisplayFailureMessage.from(failure))
        android.util.Log.e("SunshineVirtualScreen", "Physical capture rollback failed", failure)
    }

    suspend fun exitVirtualScreen(): FullscreenDisplay.Result = exitVirtualScreen(VirtualDesktopContinuity.ExitReason.EXPLICIT)

    private suspend fun exitVirtualScreen(reason: VirtualDesktopContinuity.ExitReason): FullscreenDisplay.Result = withContext(Dispatchers.Main + NonCancellable) {
        if (reason == VirtualDesktopContinuity.ExitReason.LAST_STREAM_ENDED && activeSessions.isNotEmpty())
            return@withContext FullscreenDisplay.Result(true, tr("已有串流连接，保留虚拟屏", "Streaming resumed; keeping the virtual display"))
        if (_virtualScreenState.value.busy) return@withContext FullscreenDisplay.Result(false, tr("显示正在切换，请稍后重试", "Display mode is changing. Try again shortly."))
        if (!_virtualScreenState.value.active) return@withContext FullscreenDisplay.Result(true, tr("虚拟屏已退出", "Virtual display is already closed"))
        val previous = _virtualScreenState.value
        _virtualScreenState.value = previous.copy(busy = true)
        if (previous.mode == "desktop") pauseAudioCapture()
        SunshineLogManager.log("VIRTUAL_EXIT", "reason=${reason.name}, display=${previous.displayId}, clients=${activeSessions.size}")
        try {
            withContext(Dispatchers.IO) { virtualScreenClient?.close() }
            _virtualScreenState.value = VirtualScreenState(busy = true)
            if (previous.mode == "desktop") {
                // A vanished independent desktop is not an explicit request to
                // share the native phone screen. Stop the affected connection
                // rather than reveal the user's unrelated local activity.
                if (VirtualDesktopContinuity.unexpectedIndependentLoss(previous, reason)) {
                    stopDesktopOutputWithoutFallback()
                    val message = tr("独立虚拟屏意外断开，已停止串流以保护主屏内容", "The independent desktop was lost. Streaming stopped to protect the main screen.")
                    _virtualScreenState.value = VirtualScreenState(busy = true, error = message)
                    return@withContext FullscreenDisplay.Result(false, message)
                }
                // Closing Sunshine or OEM DeX must restore the primary output,
                // not reuse the just-closed desktop's negotiated canvas.
                if (_streamDisplayMode.value == StreamDisplayMode.DEFAULT) {
                    check(withContext(Dispatchers.IO) { restoreFullscreenDisplay() }) {
                        tr("未能恢复手机原分辨率", "Could not restore the phone's original resolution")
                    }
                }
                if (mediaProjection == null) {
                    // The independent display can outlive a system-stopped primary
                    // projection, but exiting must not expose the physical screen
                    // or pretend to have restored its permission. Disconnect this
                    // stream after the desktop is closed; a later connection can
                    // request a fresh grant through the existing consent flow.
                    stopDesktopOutputWithoutFallback()
                    captureRecovery?.onCaptureLost()
                    val message = tr("虚拟屏已关闭；主屏录制授权已结束，请重新授权后连接", "Virtual display closed. Grant screen capture again before reconnecting.")
                    _virtualScreenState.value = VirtualScreenState(busy = true, error = message)
                    SunshineLogManager.log("VIRTUAL_SCREEN", "Closed desktop without physical projection; no display 0 capture resumed")
                    return@withContext FullscreenDisplay.Result(true, message)
                }
                restorePhysicalCapture()
            }
            SunshineLogManager.log("VIRTUAL_SCREEN", "Released display mode; physical capture restored")
            FullscreenDisplay.Result(true, tr("已退出虚拟屏并恢复主屏", "Closed the virtual display and restored the main screen"))
        } catch (e: Exception) {
            _virtualScreenState.value = if (previous.mode == "screen_off") previous.copy(busy = true, error = e.message)
                else VirtualScreenState(busy = true, error = e.message)
            if (previous.mode == "desktop") {
                val disconnected = withContext(Dispatchers.IO) { runCatching { virtualScreenClient?.close(); Unit } }
                if (VirtualDesktopContinuity.unexpectedIndependentLoss(previous, reason) || mediaProjection == null)
                    stopDesktopOutputWithoutFallback()
                else recoverPhysicalCapture(disconnected)
            }
            FullscreenDisplay.Result(false, tr("虚拟屏退出时出现问题：${e.message}", "Could not close the virtual display: ${e.message}"))
        } finally {
            _virtualScreenState.value = _virtualScreenState.value.copy(busy = false)
            if (activeSessions.isNotEmpty()) displayModeChanges.trySend(Unit)
            if (previous.mode == "desktop" && !VirtualDesktopContinuity.unexpectedIndependentLoss(previous, reason))
                restartAudioForDisplay()
        }
    }

    private fun stopDesktopOutputWithoutFallback() {
        // Keep any still-granted MediaProjection only for future explicitly
        // started streams; detach its producer and avoid reusing the desktop
        // input surface. End the affected clients immediately.
        runCatching { virtualDisplay?.surface = null }
        frameDispatcher.setVirtualSource(false)
        frameDispatcher.stop()
        val video = engineClient?.videoSessions().orEmpty()
        video.forEach { engineClient?.controlVideo(it.sessionId, 3) }
    }

    suspend fun launchVirtualApp(component: String): Boolean = withContext(Dispatchers.IO) {
        if (!_virtualScreenState.value.active) false else virtualScreenClient?.launch(component) == true
    }

    suspend fun virtualDesktopTasks(): String = withContext(Dispatchers.IO) {
        if (!_virtualScreenState.value.active) "[]" else virtualScreenClient?.tasks() ?: "[]"
    }

    suspend fun virtualDesktopAction(action: String, taskId: Int = -1): Boolean = withContext(Dispatchers.IO) {
        if (!_virtualScreenState.value.active) false else virtualScreenClient?.action(action, taskId) == true
    }

    suspend fun leaveSunshineDesktop(): FullscreenDisplay.Result = withContext(Dispatchers.Main + NonCancellable) {
        val previous = _virtualScreenState.value
        if (!previous.active || previous.mode != "desktop" || previous.systemDexMirror)
            return@withContext FullscreenDisplay.Result(false, tr("当前没有 Sunshine 虚拟桌面", "No Sunshine virtual desktop is active"))
        if (previous.busy) return@withContext FullscreenDisplay.Result(false, tr("显示正在切换，请稍后重试", "Display mode is changing. Try again shortly."))
        if (mediaProjection == null) return@withContext FullscreenDisplay.Result(false,
            tr("主屏录制授权已结束，请在主机重新授权或退出虚拟屏", "Main-screen capture permission ended. Reauthorize on the host or close the virtual display."))
        if (!_fullscreenBusy.compareAndSet(false, true))
            return@withContext FullscreenDisplay.Result(false, tr("显示正在切换，请稍后重试", "Display mode is changing. Try again shortly."))
        _virtualScreenState.value = previous.copy(busy = true)
        var physicalBefore: FullscreenDisplay.Snapshot? = null
        val restorePrefs = context?.getSharedPreferences("fullscreen_display_restore", Context.MODE_PRIVATE)
        val alreadySaved = restorePrefs?.contains("original") == true
        try {
            check(activeSessions.isNotEmpty()) { tr("连接已结束", "The connection ended") }
            // Detach the secondary producer before reconnecting physical capture.
            _virtualScreenState.value = previous.copy(busy = true, mode = "screen_off", displayId = Display.DEFAULT_DISPLAY,
                launcher = tr("手机主屏（保留虚拟屏）", "Phone screen (virtual display kept)"))
            val fullscreen = _streamDisplayMode.value == StreamDisplayMode.FULLSCREEN
            if (fullscreen) {
                val fit = withContext(Dispatchers.IO) {
                    val backend = fullscreenBackend(rememberOriginal = true)
                    physicalBefore = backend.snapshot()
                    FullscreenDisplay.apply(FullscreenDisplay.Size(previous.width, previous.height), backend) {
                        activeSessions.isNotEmpty()
                    }
                }
                check(fit.applied) { fit.message }
            } else {
                check(withContext(Dispatchers.IO) { restoreFullscreenDisplay() }) {
                    tr("未能恢复手机原分辨率", "Could not restore the phone's original resolution")
                }
            }
            check(withContext(Dispatchers.IO) { displayClient().action("leave") }) { tr("未能返回手机主屏", "Could not return to the phone screen") }
            restorePhysicalCapture()
            _virtualScreenState.value = previous.copy(busy = true, mode = "screen_off", displayId = Display.DEFAULT_DISPLAY,
                launcher = tr("手机主屏（保留虚拟屏）", "Phone screen (virtual display kept)"), mainPanelOff = true,
                width = frameDispatcher.sourceWidth, height = frameDispatcher.sourceHeight, sunshineDesktop = false)
            SunshineLogManager.log("VIRTUAL_HOME_EXIT", "Secondary HOME released; primary streamed with retained display and panel off")
            FullscreenDisplay.Result(true, tr("已返回手机主屏，保留虚拟屏并继续息屏串流", "Returned to the phone screen. The virtual display was kept and streaming continues with the physical panel off."))
        } catch (error: Exception) {
            // A capture switch failure must never advertise an old secondary
            // display while the dispatcher is already mirroring the primary.
            val disconnected = withContext(Dispatchers.IO) { runCatching { virtualScreenClient?.close(); Unit } }
            _virtualScreenState.value = VirtualScreenState(busy = true, error = error.message)
            val restored = withContext(Dispatchers.IO) {
                physicalBefore?.let { FullscreenDisplay.restore(it, fullscreenBackend()) } ?: true
            }
            if (restored && !alreadySaved) restorePrefs?.edit()?.remove("original")?.commit()
            recoverPhysicalCapture(disconnected)
            FullscreenDisplay.Result(false, if (restored) error.message ?: tr("退出桌面失败", "Could not exit the desktop")
                else tr("退出桌面失败，原主屏显示设置未恢复，请检查 Shizuku", "Could not exit the desktop or restore the original main-screen settings. Check Shizuku."))
        } finally {
            _virtualScreenState.value = _virtualScreenState.value.copy(busy = false)
            _fullscreenBusy.value = false
            if (activeSessions.isEmpty()) {
                if (_virtualScreenState.value.active) exitVirtualScreen()
                restoreFullscreenIfIdle()
            }
        }
    }

    suspend fun setVirtualScreenPanelOff(off: Boolean): FullscreenDisplay.Result = withContext(Dispatchers.Main + NonCancellable) {
        val previous = _virtualScreenState.value
        if (!previous.active || previous.mode != "desktop") return@withContext FullscreenDisplay.Result(false, tr("请先创建独立第二屏", "Create an independent secondary display first"))
        if (previous.busy) return@withContext FullscreenDisplay.Result(false, tr("显示正在切换，请稍后重试", "Display mode is changing. Try again shortly."))
        _virtualScreenState.value = previous.copy(busy = true)
        try {
            check(withContext(Dispatchers.IO) { displayClient().setMainPanelOff(off) }) { tr("主屏面板操作未完成", "Could not change the main display panel state") }
            check(activeSessions.isNotEmpty()) { tr("连接已结束，正在恢复主屏", "The connection ended. Restoring the main screen.") }
            _virtualScreenState.value = previous.copy(busy = true, mainPanelOff = off, error = null)
            SunshineLogManager.log("VIRTUAL_PANEL", "Physical main panel off=$off; virtual display ${previous.displayId} preserved")
            FullscreenDisplay.Result(true, if (off) tr("主屏面板已关闭，第二屏继续串流", "Main panel is off. Secondary display streaming continues.") else tr("主屏面板已恢复", "Main display panel restored"))
        } catch (error: Exception) {
            _virtualScreenState.value = previous.copy(busy = true, error = (error.cause ?: error).message)
            FullscreenDisplay.Result(false, tr("主屏面板操作失败：${(error.cause ?: error).message}", "Main display panel operation failed: ${(error.cause ?: error).message}"))
        } finally {
            _virtualScreenState.value = _virtualScreenState.value.copy(busy = false)
            if (activeSessions.isEmpty() && _virtualScreenState.value.active) exitVirtualScreen()
        }
    }

    fun submitPin(pin: String): Boolean = pinPairing.submitPin(pin)

    fun onPinRequested() = pinPairing.onPinRequested()

    fun dismissPinRequest() = pinPairing.dismissPinRequest()

    @Synchronized
    fun onStreamStarted(width: Int, height: Int, fps: Int, packetDuration: Int, surface: Surface,
                        callerThreadId: Long, appId: Int = 1, clientId: String = "", clientAddress: String = "") {
        val audioPacketDuration = packetDuration.takeIf { it in 1..100 } ?: 10
        if (activeSessions.isEmpty()) audioRetryCount = 0
        val sessionIndex = activeSessions.size + 1
        reloadConfig()
        val peerIps = detectConnectedPeerIps()
        if (peerIps.isNotEmpty()) {
            lastDiscoveredClient = peerIps.last()
        }
        val cIp = clientAddress.takeIf { it.isNotBlank() } ?: peerIps.lastOrNull() ?: lastDiscoveredClient ?: "127.0.0.1"
        val pairedName = try {
            context?.let { ctx ->
                val root = com.google.gson.JsonParser.parseString(java.io.File(ctx.filesDir, "sunshine_state.json").readText()).asJsonObject.getAsJsonObject("root")
                root?.getAsJsonArray("named_devices")?.firstOrNull { it.asJsonObject.get("uuid")?.asString?.equals(clientId, true) == true }
                    ?.asJsonObject?.get("name")?.asString
            }
        } catch (_: Exception) { null }
        val cName = pairedName ?: if (cIp != "127.0.0.1") "Moonlight ($cIp)" else "Moonlight Client #$sessionIndex"
        SunshineLogManager.log("STREAM", "Stream started ($cName, tid=$callerThreadId): ${width}x$height @ ${fps}fps, audioPacketDuration=${audioPacketDuration}ms")

        lastWidth = width
        lastHeight = height
        if (activeSessions.isEmpty()) {
            lastBitrate = 0
            lastFps = 0.0
            lastEncodeTimeMs = 0.0
            lastNetworkLatencyMs = null
            lastNetworkSampleMs = 0L
            lastNetworkProbeIp = null
        }
        if (streamStartTime == 0L) {
            streamStartTime = System.currentTimeMillis()
        }

        com.alkaidlab.sunshine.engine.InputBroker.setActiveClientDimensions(width, height)

        val selectedApp = try { context?.let { AppCatalog.read(java.io.File(it.filesDir, "apps.json")).apps.firstOrNull { app -> app.id?.toIntOrNull() == appId } } } catch (_: Exception) { null }
        val session = RuntimeSession(
            clientName = cName,
            clientIp = cIp,
            width = width,
            height = height,
            fps = fps,
            bitrate = 0, // JNI does not report this session's negotiated or measured bitrate.
            codec = lastCodec,
            startTime = System.currentTimeMillis(),
            surface = surface,
            videoThreadId = callerThreadId,
            audioPacketDurationMs = audioPacketDuration,
            appId = appId, clientUuid = clientId.takeIf { it.isNotBlank() }, appName = selectedApp?.name
        )
        if (selectedApp?.singleApp == true && !selectedApp.cmd.isNullOrBlank()) ensureAppGuard()?.attach(callerThreadId, selectedApp.cmd)
        activeSessions.add(session)
        _activeSessionsFlow.value = activeSessions.toList()
        _isStreaming.value = true
        _perfFlow.value = getPerfSnapshot()
        startTelemetryLoop()

        // Codec rotation may replace the initial Surface before this task runs.
        captureHandler.post {
            if (activeSessions.none { it.videoThreadId == callerThreadId && it.startTime == session.startTime }) return@post
            startAudioCapture(session.audioPacketDurationMs)
            attachCurrentStreamSurface(callerThreadId, session.startTime)
            displayModeChanges.trySend(Unit)
        }
    }

    @Synchronized
    private fun attachCurrentStreamSurface(threadId: Long, startTime: Long) {
        val session = activeSessions.firstOrNull { it.videoThreadId == threadId && it.startTime == startTime } ?: return
        val surface = session.surface?.takeIf { it.isValid } ?: return
        val mp = mediaProjection
        if (_virtualScreenState.value.active || _virtualScreenState.value.busy) {
            frameDispatcher.addSurface(surface, session.width, session.height, session.fps, threadId)
        } else if (mp != null) {
            try {
                if (!frameDispatcher.isRunning || virtualDisplay == null) {
                    val size = displayCaptureSize(session.width, session.height)
                    val inputSurface = frameDispatcher.start(size[0], size[1])
                    val density = context?.resources?.displayMetrics?.densityDpi ?: 300
                    val reusable = virtualDisplay
                    if (reusable != null) {
                        reusable.resize(size[0], size[1], density)
                        reusable.surface = inputSurface
                    } else {
                        virtualDisplay = mp.createVirtualDisplay("SunshineVirtualDisplay", size[0], size[1], density,
                            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, inputSurface, null, null)
                    }
                    SunshineLogManager.log("VD", "VirtualDisplay captures ${size[0]}x${size[1]} display pixels; client=${session.width}x${session.height} @ ${density}dpi")
                }
                syncCaptureSize()
                frameDispatcher.addSurface(surface, session.width, session.height, session.fps, threadId)
                SunshineLogManager.log("VD", "Client (${session.clientName}) current surface registered into frame dispatcher")
            } catch (error: Exception) {
                SunshineLogManager.log("VD_ERR", "Error initializing VirtualDisplay/Dispatcher: ${error.message}")
                if (error is SecurityException) clearStoppedProjection(mp, stopProjection = true)
            }
        } else SunshineLogManager.log("VD_WARN", "MediaProjection is null, cannot create VirtualDisplay yet")
    }

    @Synchronized
    fun pauseStreamSurface(callerThreadId: Long): Boolean {
        val session = activeSessions.find { it.videoThreadId == callerThreadId } ?: return false
        session.surface?.let { frameDispatcher.removeSurfaceSync(it) }
        val index = activeSessions.indexOf(session)
        activeSessions[index] = session.copy(surface = null)
        _activeSessionsFlow.value = activeSessions.toList()
        return true
    }

    @Synchronized
    fun resizeStreamSurface(callerThreadId: Long, width: Int, height: Int, surface: Surface): Boolean {
        val session = activeSessions.find { it.videoThreadId == callerThreadId } ?: return false
        if (width <= 0 || height <= 0 || !surface.isValid) return false
        session.surface?.let { frameDispatcher.removeSurfaceSync(it) }
        activeSessions[activeSessions.indexOf(session)] = session.copy(width = width, height = height, surface = surface)
        if (frameDispatcher.isRunning) frameDispatcher.addSurface(surface, width, height, session.fps, callerThreadId)
        else captureHandler.post { attachCurrentStreamSurface(callerThreadId, session.startTime) }
        lastWidth = width
        lastHeight = height
        _activeSessionsFlow.value = activeSessions.toList()
        SunshineLogManager.log("CANVAS", "Encoder canvas resized to ${width}x$height")
        return true
    }

    @Synchronized
    fun onStreamStopped(callerThreadId: Long) {
        appSessionGuard?.detach(callerThreadId)
        val deadSession = activeSessions.find { it.videoThreadId == callerThreadId } ?: return
        activeSessions.remove(deadSession)
        frameDispatcher.updateRemoteCursor(null)
        deadSession.surface?.let { surface ->
            // The synchronous Binder callback keeps native AMediaCodec_stop behind EGL teardown.
            frameDispatcher.removeSurfaceSync(surface)
            surface.release()
        }
        SunshineLogManager.log("STREAM", "Disconnected tid=$callerThreadId; remaining=${activeSessions.size}")
        val remaining = activeSessions.lastOrNull()
        if (remaining != null) {
            com.alkaidlab.sunshine.engine.InputBroker.setActiveClientDimensions(remaining.width, remaining.height)
        } else {
            _isStreaming.value = false
            val observed = _virtualScreenState.value
            if (observed.active) fullscreenScope.launch(Dispatchers.Main) {
                if (VirtualDesktopContinuity.sameDisplay(observed, _virtualScreenState.value) &&
                    VirtualDesktopContinuity.closeAfterLastStream(activeSessions.size))
                    exitVirtualScreen(VirtualDesktopContinuity.ExitReason.LAST_STREAM_ENDED)
            }
            stopTelemetryLoop()
            streamStartTime = 0L
            restoreFullscreenIfIdle()
            // Preserve projection/display, but release the playback mix while idle.
            pauseAudioCapture()
        }
        _activeSessionsFlow.value = activeSessions.toList()
        _perfFlow.value = getPerfSnapshot()
        if (activeSessions.isNotEmpty()) displayModeChanges.trySend(Unit)
    }

    @Synchronized
    fun onEngineDisconnected() {
        appSessionGuard?.clear()
        activeSessions.toList().forEach { onStreamStopped(it.videoThreadId) }
        primaryAudioEpochAwaitingDelivery.set(-1L)
        primaryAudioReadyForMute = false
        updateHostMediaMute()
        pinPairing.clear()
        audioPacketFloats = 0
        audioBuffer = PcmAudioBuffer(audioBufferMs * 96)
    }

    fun onProjectionStopped(projection: MediaProjection) = clearStoppedProjection(projection, stopProjection = false)

    private fun clearStoppedProjection(projection: MediaProjection, stopProjection: Boolean) {
        Handler(Looper.getMainLooper()).post {
            if (mediaProjection !== projection) return@post
            if (!stopProjection && hasIndependentDesktopCapture()) {
                // MediaProjection owns display 0 and playback audio, not the
                // separate Shizuku-created virtual desktop. On system loss,
                // keep only the explicitly chosen independent display and its
                // live stream. Do not auto-reacquire or fall back to display 0.
                pauseAudioCapture()
                audioCaptureError = tr("主屏录制已停止，独立虚拟屏画面继续传输", "Primary projection ended; independent desktop video continues.")
                val stoppedPhysical = virtualDisplay
                virtualDisplay = null
                mediaProjection = null
                runCatching { stoppedPhysical?.release() }
                engineClient?.setCaptureAuthorized(false)
                SunshineLogManager.log("VIRTUAL_PROJECTION_LOST", "Primary projection ended; retaining independent display=${sourceDisplayId}; physical capture/audio stopped")
                return@post
            }
            SunshineLogManager.log("VIRTUAL_EXIT", "reason=${if (stopProjection) VirtualDesktopContinuity.ExitReason.PROJECTION_FAILURE else VirtualDesktopContinuity.ExitReason.PROJECTION_STOPPED}, display=${sourceDisplayId}")
            releaseCapture(stopProjection)
            SunshineLogManager.log("MEDIA_PROJ", "Capture ended; waiting for a new capture session")
            captureRecovery?.onCaptureLost()
        }
    }

    fun triggerAutoRecovery() {
        Handler(Looper.getMainLooper()).post { engineClient?.scheduleRecovery() }
    }

    @Synchronized
    fun onClientDiscovered(client: String) {
        SunshineLogManager.log("DISCOVERY", "Discovered client: $client")
        lastDiscoveredClient = client
        if (activeSessions.isNotEmpty()) {
            val updated = activeSessions.map { s ->
                if (s.clientName.startsWith("Moonlight Client") || s.clientIp == "127.0.0.1") {
                    s.copy(clientName = if (s.clientUuid.isNullOrBlank()) client else s.clientName, clientIp = client)
                } else s
            }
            activeSessions.clear()
            activeSessions.addAll(updated)
            _activeSessionsFlow.value = activeSessions.toList()
        }
    }

    fun setServerUuid(uuid: String) {
        this.clientUuid = uuid
        SunshineLogManager.log("SERVER", "Server UUID: $uuid")
    }

    fun isClientActive(uuid: String): Boolean {
        return activeSessions.any { it.clientUuid?.equals(uuid, true) == true }
    }

    fun getActiveSessions(): List<RuntimeSession> {
        val native = engineClient?.videoSessions().orEmpty().associateBy { it.threadId }
        return activeSessions.map { host ->
            native[host.videoThreadId]?.let { host.copy(sessionId = it.sessionId,
                bitrate = it.appliedBitrateKbps, codec = it.codec) } ?: host
        }
    }

    fun controlVideo(sessionId: Long, operation: Int, value: Int = 0): Boolean =
        engineClient?.controlVideo(sessionId, operation, value) == true

    private fun rememberFullscreenDisplay(before: FullscreenDisplay.Snapshot) {
        val prefs = context?.getSharedPreferences("fullscreen_display_restore", Context.MODE_PRIVATE) ?: error("No host context")
        if (prefs.contains("original")) return
        val data = org.json.JSONObject().put("width", before.override?.width ?: 0)
            .put("height", before.override?.height ?: 0).put("userRotation", before.userRotation)
            .put("rotation", before.rotation)
            .put("physicalWidth", before.physical.width).put("physicalHeight", before.physical.height)
            .put("autoRotate", before.autoRotate).put("fixedRotation", before.fixedRotation)
            .put("fixedRotationPolicy", before.fixedRotationPolicy?.token)
        check(prefs.edit().putString("original", data.toString()).commit())
    }

    private fun fullscreenBackend(rememberOriginal: Boolean = false): FullscreenDisplay.Backend {
        // Some Android versions print valid wm help with exit code -1 (255); mutations still require 0.
        val help = PrivilegedShell.run(arrayOf("wm", "help"), acceptedExitCodes = setOf(0, 1, 255)).orEmpty()
        val fixedCommand = FullscreenDisplay.rotationCommand(help, fixed = true) ?: "fixed-to-user-rotation"
        val rotationCommand = FullscreenDisplay.rotationCommand(help) ?: "user-rotation"
        fun readWm(command: String, explicit: Boolean = true): String? =
            PrivilegedShell.run(if (explicit) arrayOf("wm", command, "-d", "0") else arrayOf("wm", command), 3000)
        fun defaultDisplay() = captureDisplayManager?.getDisplay(Display.DEFAULT_DISPLAY)
            ?: context?.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        fun snapshotFailure(stage: String): FullscreenDisplay.Snapshot? {
            SunshineLogManager.log("FULLSCREEN_ERR", "Cannot snapshot the default display: $stage")
            return null
        }
        return object : FullscreenDisplay.Backend {
            override fun rotation() = checkNotNull(defaultDisplay()) { "Default display unavailable" }.rotation
            override fun snapshot(): FullscreenDisplay.Snapshot? {
                val size = readWm("size")?.let(FullscreenDisplay::parseOverride)
                    ?: readWm("size", explicit = false)?.let(FullscreenDisplay::parseOverride)
                    ?: return snapshotFailure("size or original override unavailable")
                // Read the actual policy rather than the derived mFixedToUserRotation boolean in
                // dumpsys. In particular default must not be restored as explicitly disabled.
                val fixed = readWm(fixedCommand)?.let(FullscreenDisplay::parseFixedRotationPolicy)
                    ?: readWm(fixedCommand, explicit = false)?.let(FullscreenDisplay::parseFixedRotationPolicy)
                    ?: return snapshotFailure("fixed rotation policy unavailable")
                val resolver = context?.contentResolver ?: return snapshotFailure("host context unavailable")
                val rotation = defaultDisplay()?.rotation ?: return snapshotFailure("default display unavailable")
                val mode = readWm(rotationCommand)?.let(FullscreenDisplay::parseRotationSetting)
                    ?: readWm(rotationCommand, explicit = false)?.let(FullscreenDisplay::parseRotationSetting)
                val userRotation = mode?.lockedRotation
                    ?: android.provider.Settings.System.getInt(resolver, "user_rotation", 0).takeIf { it in 0..3 }
                    ?: return snapshotFailure("user rotation out of range")
                val autoRotate = mode?.autoRotate ?: when (
                    android.provider.Settings.System.getInt(resolver, "accelerometer_rotation", -1)
                ) {
                    0 -> false
                    1 -> true
                    else -> return snapshotFailure("user rotation mode unavailable")
                }
                return size.copy(rotation = rotation, fixedRotation = fixed == FullscreenDisplay.FixedRotationPolicy.ENABLED,
                    autoRotate = autoRotate, userRotation = userRotation, fixedRotationPolicy = fixed)
            }
            override fun prepareMutation(before: FullscreenDisplay.Snapshot): Boolean {
                if (rememberOriginal) rememberFullscreenDisplay(before)
                return true
            }
            override fun setFixedRotation(enabled: Boolean): Boolean =
                setFixedRotationPolicy(if (enabled) FullscreenDisplay.FixedRotationPolicy.ENABLED
                    else FullscreenDisplay.FixedRotationPolicy.DISABLED)
            override fun setFixedRotationPolicy(policy: FullscreenDisplay.FixedRotationPolicy): Boolean =
                PrivilegedShell.run(arrayOf("wm", fixedCommand, policy.token), 3000) != null
            override fun setRotation(rotation: Int, autoRotate: Boolean): Boolean {
                val restoredAngle = PrivilegedShell.run(
                    arrayOf("wm", rotationCommand, "lock", rotation.toString()), 3000
                ) != null
                if (!autoRotate) return restoredAngle
                // Freeing rotation alone preserves the current user angle, now our test angle.
                // Restore the saved angle and switch back to free mode, even if the first write fails.
                val restoredMode = PrivilegedShell.run(arrayOf("wm", rotationCommand, "free"), 3000) != null
                return restoredAngle && restoredMode
            }
            override fun setOverride(size: FullscreenDisplay.Size?) =
                PrivilegedShell.run(arrayOf("wm", "size", size?.toString() ?: "reset"), 3000) != null
            override fun awaitDisplay(size: FullscreenDisplay.Size): Boolean {
                repeat(30) {
                    val current = primaryDisplaySize()
                    if (current[0] == size.width && current[1] == size.height) return true
                    Thread.sleep(50)
                }
                return false
            }
            override fun syncCapture(): Boolean {
                val latch = CountDownLatch(1)
                var synced = false
                captureHandler.post {
                    try { synced = !frameDispatcher.isRunning || virtualDisplay == null || syncCaptureSize() }
                    finally { latch.countDown() }
                }
                return latch.await(6, TimeUnit.SECONDS) && synced
            }
        }
    }

    private fun primaryDisplaySize(): IntArray {
        val point = Point()
        @Suppress("DEPRECATION") captureDisplayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(point)
        return intArrayOf(point.x, point.y)
    }

    private fun primaryDefaultSize(): FullscreenDisplay.Size {
        val raw = context?.getSharedPreferences("fullscreen_display_restore", Context.MODE_PRIVATE)?.getString("original", null)
        if (raw != null) try {
            val data = org.json.JSONObject(raw)
            val width = data.optInt("width").takeIf { it > 0 } ?: data.optInt("physicalWidth")
            val height = data.optInt("height").takeIf { it > 0 } ?: data.optInt("physicalHeight")
            if (width > 0 && height > 0) return FullscreenDisplay.baseSize(FullscreenDisplay.Size(width, height), data.optInt("rotation", data.optInt("userRotation")))
        } catch (_: Exception) { }
        val size = primaryDisplaySize()
        return FullscreenDisplay.Size(size[0].coerceAtLeast(240), size[1].coerceAtLeast(240))
    }

    private suspend fun resizeDesktopCapture(size: FullscreenDisplay.Size, fullscreen: Boolean): Boolean = withContext(Dispatchers.Main) {
        val previous = _virtualScreenState.value
        if (previous.width == size.width && previous.height == size.height) {
            engineClient?.configureCanvas(size.width, size.height, false, false)
            return@withContext true
        }
        val surface = frameDispatcher.resizeCaptureSync(size.width, size.height) ?: return@withContext false
        try {
            withContext(Dispatchers.IO) { displayClient().reconfigureDisplay(size.width, size.height, surface, fullscreen) }
            _virtualScreenState.value = previous.copy(width = size.width, height = size.height)
            engineClient?.configureCanvas(size.width, size.height, false, false)
            true
        } catch (e: Exception) {
            val old = frameDispatcher.resizeCaptureSync(previous.width, previous.height)
            if (old != null) withContext(Dispatchers.IO) {
                displayClient().reconfigureDisplay(previous.width, previous.height, old, true)
            }
            SunshineLogManager.log("DISPLAY_MODE", "Desktop resize rolled back: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun restoreFullscreenDisplay(): Boolean {
        val prefs = context?.getSharedPreferences("fullscreen_display_restore", Context.MODE_PRIVATE) ?: return true
        val raw = prefs.getString("original", null) ?: return true
        val data = org.json.JSONObject(raw)
        val size = if (data.getInt("width") > 0 && data.getInt("height") > 0)
            FullscreenDisplay.Size(data.getInt("width"), data.getInt("height")) else null
        val fixedPolicy = if (data.has("fixedRotationPolicy")) {
            FullscreenDisplay.parseFixedRotationPolicy(data.getString("fixedRotationPolicy")) ?: return false
        } else null
        val before = FullscreenDisplay.Snapshot(size, data.optInt("rotation"), autoRotate = data.getBoolean("autoRotate"),
            userRotation = data.getInt("userRotation"), fixedRotation = data.getBoolean("fixedRotation"),
            fixedRotationPolicy = fixedPolicy)
        if (!FullscreenDisplay.restore(before, fullscreenBackend())) return false
        check(prefs.edit().remove("original").commit())
        appliedFullscreen = null
        return true
    }

    private fun restoreFullscreenIfIdle() {
        val prefs = context?.getSharedPreferences("fullscreen_display_restore", Context.MODE_PRIVATE) ?: return
        if (!prefs.contains("original")) return
        fullscreenScope.launch {
            if (activeSessions.isNotEmpty() || !PrivilegedShell.available() || !_fullscreenBusy.compareAndSet(false, true)) return@launch
            try {
                if (activeSessions.isNotEmpty()) return@launch
                if (restoreFullscreenDisplay()) {
                    SunshineLogManager.log("FULLSCREEN", "Restored original display after all clients exited")
                }
            } catch (e: Exception) { SunshineLogManager.log("FULLSCREEN_ERR", "Display restore failed: ${e.message}") }
            finally { _fullscreenBusy.value = false }
        }
    }

    suspend fun setStreamDisplayMode(mode: StreamDisplayMode): FullscreenDisplay.Result = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext FullscreenDisplay.Result(false, tr("主机尚未初始化", "Host has not initialized yet"))
        synchronized(_streamDisplayMode) {
            if (!StreamDisplayPreferences(ctx).write(mode)) return@withContext FullscreenDisplay.Result(false, tr("模式保存失败，请重试", "Could not save the display mode. Try again."))
            _streamDisplayMode.value = mode
        }
        if (mode == StreamDisplayMode.DEFAULT) fullscreenOwner = null
        applyStreamDisplayMode()
    }

    private suspend fun applyStreamDisplayMode(): FullscreenDisplay.Result = withContext(Dispatchers.IO + NonCancellable) {
        displayModeMutex.withLock {
            // A connection can arrive during display restoration or virtual-screen creation.
            // Wait for that operation instead of dropping the saved startup choice.
            while (_fullscreenBusy.value || _virtualScreenState.value.busy) kotlinx.coroutines.delay(50)
            if (!_fullscreenBusy.compareAndSet(false, true)) {
                displayModeChanges.trySend(Unit)
                return@withLock FullscreenDisplay.Result(false, tr("模式已保存，正在等待显示切换", "Mode saved. Waiting for the display to switch."))
            }
            try {
                val mode = _streamDisplayMode.value
                val selected = activeSessions.firstOrNull { it.videoThreadId == fullscreenOwner }
                    ?: activeSessions.firstOrNull()
                if (selected == null) {
                    if (PrivilegedShell.available()) restoreFullscreenDisplay()
                    val size = displayCaptureSize(1, 1)
                    engineClient?.configureCanvas(size[0], size[1], false, false)
                    return@withLock FullscreenDisplay.Result(true, tr("已保存${if (mode == StreamDisplayMode.DEFAULT) "默认" else "全屏"}模式，下次连接自动应用", "Saved ${if (mode == StreamDisplayMode.DEFAULT) "default" else "fullscreen"} mode. It will apply on the next connection."))
                }
                if (_virtualScreenState.value.active && _virtualScreenState.value.mode == "desktop") {
                    val state = _virtualScreenState.value
                    val native = engineClient?.videoSessions()?.firstOrNull { it.threadId == selected.videoThreadId }
                        ?: return@withLock FullscreenDisplay.Result(false, tr("模式已保存，等待连接准备完成", "Mode saved. Waiting for the connection."))
                    val snapshot = org.json.JSONObject(displayClient().snapshot())
                    val followClient = SunshineDesktopResolution.followsClient(state.sunshineDesktop, mode)
                    val size = if (followClient)
                        SunshineDesktopResolution.clientSize(native.requestedWidth, native.requestedHeight)
                            ?: return@withLock FullscreenDisplay.Result(false, tr("Moonlight 请求的分辨率无效", "Moonlight requested an unsupported resolution"))
                        else if (state.systemDexMirror && state.displayId > 0)
                            FullscreenDisplay.Size(snapshot.optInt("default_dex_width", state.width), snapshot.optInt("default_dex_height", state.height))
                        else primaryDefaultSize()
                    if (mode == StreamDisplayMode.DEFAULT && !restoreFullscreenDisplay())
                        return@withLock FullscreenDisplay.Result(false, tr("默认模式已保存，但主屏显示设置尚未恢复", "Default mode saved, but the main-screen settings have not been restored"))
                    if (state.displayId == 0 && mode == StreamDisplayMode.FULLSCREEN) {
                        val fit = FullscreenDisplay.apply(size, fullscreenBackend(rememberOriginal = true)) { activeSessions.isNotEmpty() }
                        if (!fit.applied) return@withLock fit
                    }
                    check(resizeDesktopCapture(size, mode == StreamDisplayMode.FULLSCREEN)) { tr("独立桌面采集窗口调整失败", "Could not resize capture for the independent desktop") }
                    return@withLock FullscreenDisplay.Result(true, tr("已按 ${size.width} × ${size.height} 串流独立桌面", "Streaming the independent desktop at ${size.width} × ${size.height}"))
                }
                if (mode == StreamDisplayMode.DEFAULT) {
                    val hasOverride = context?.getSharedPreferences("fullscreen_display_restore", Context.MODE_PRIVATE)?.contains("original") == true
                    if (hasOverride && (!PrivilegedShell.available() || !restoreFullscreenDisplay()))
                        return@withLock FullscreenDisplay.Result(false, tr("默认模式已保存，恢复主机分辨率需要可用的 Shizuku 授权", "Default mode saved. Restoring the host resolution requires Shizuku authorization."))
                    appliedFullscreen = null
                    check(fullscreenBackendSyncCapture()) { tr("采集窗口尚未就绪", "The capture surface is not ready") }
                    return@withLock FullscreenDisplay.Result(true, tr("已按主机当前分辨率串流", "Streaming at the host’s current resolution"))
                }
                val native = engineClient?.videoSessions()?.firstOrNull { it.threadId == selected.videoThreadId }
                    ?: return@withLock FullscreenDisplay.Result(false, tr("全屏模式已保存，等待连接准备完成", "Fullscreen mode saved. Waiting for the connection."))
                // Host session width/height are mutable encoder dimensions. Only the
                // native request retains Moonlight's original size after rotation.
                val request = FullscreenDisplay.Size(native.requestedWidth, native.requestedHeight)
                val identity = listOf(selected.videoThreadId, selected.startTime, request.width.toLong(), request.height.toLong())
                fullscreenOwner = selected.videoThreadId
                if (appliedFullscreen == identity && displayCaptureSize(1, 1).contentEquals(intArrayOf(request.width, request.height)))
                    return@withLock FullscreenDisplay.Result(true, tr("全屏模式已应用", "Fullscreen mode applied"))
                if (!PrivilegedShell.available()) return@withLock FullscreenDisplay.Result(false, tr("全屏模式已保存；调整主机分辨率需要 Shizuku 授权", "Fullscreen mode saved. Changing the host resolution requires Shizuku authorization."))
                if (!frameDispatcher.isRunning || virtualDisplay == null)
                    return@withLock FullscreenDisplay.Result(false, tr("全屏模式已保存，等待屏幕采集就绪", "Fullscreen mode saved. Waiting for screen capture."))
                val result = FullscreenDisplay.apply(request, fullscreenBackend(rememberOriginal = true)) {
                    _streamDisplayMode.value == StreamDisplayMode.FULLSCREEN &&
                        activeSessions.any { it.videoThreadId == selected.videoThreadId && it.startTime == selected.startTime }
                }
                if (result.applied) appliedFullscreen = identity
                SunshineLogManager.log("FULLSCREEN", result.message)
                result
            } catch (e: Exception) {
                FullscreenDisplay.Result(false, tr("模式已保存，显示切换未完成：${e.message}", "Mode saved, but the display could not switch: ${e.message}"))
            } finally {
                _fullscreenBusy.value = false
                if (activeSessions.isEmpty()) restoreFullscreenIfIdle()
            }
        }
    }

    private fun fullscreenBackendSyncCapture(): Boolean {
        val latch = CountDownLatch(1)
        var synced = false
        captureHandler.post {
            try {
                synced = syncCaptureSize()
            } finally { latch.countDown() }
        }
        return latch.await(6, TimeUnit.SECONDS) && synced
    }

    suspend fun fullscreenSession(sessionId: Long): FullscreenDisplay.Result {
        val native = engineClient?.videoSessions()?.firstOrNull { it.sessionId == sessionId }
            ?: return FullscreenDisplay.Result(false, tr("该连接已结束，请重新选择", "This connection ended. Select an active connection."))
        fullscreenOwner = native.threadId
        appliedFullscreen = null
        return setStreamDisplayMode(StreamDisplayMode.FULLSCREEN)
    }

    fun getPerfSnapshot(): PerfResponse {
        return if (_isStreaming.value) {
            PerfResponse(
                active = true,
                fps = lastFps,
                encodeTimeMs = lastEncodeTimeMs,
                networkLatencyMs = lastNetworkLatencyMs.takeIf { lastNetworkSampleMs > 0 && SystemClock.elapsedRealtime() - lastNetworkSampleMs <= 5000 },
                bitrateKbps = lastBitrate,
                gpuHandoffMs = lastEncodeTimeMs,
                networkProbeIp = lastNetworkProbeIp,
                networkSampleAgeMs = if (lastNetworkSampleMs > 0) SystemClock.elapsedRealtime() - lastNetworkSampleMs else null
            )
        } else {
            PerfResponse(active = false)
        }
    }

    fun restart(): Boolean {
        if (_isStreaming.value || engineClient == null) return false
        SunshineLogManager.log("RESTART", "Requesting idle engine restart")
        triggerAutoRecovery()
        return true
    }

    private val audioCaptureLock = Any()
    @Volatile private var audioCapturing = false
    @Volatile private var audioCaptureEpoch = 0L
    @Volatile private var audioPacketFloats = 0
    @Volatile private var audioBufferMs = 40
    @Volatile private var audioBuffer = PcmAudioBuffer(40 * 96)
    private var audioCaptureThread: Thread? = null
    private var audioVirtualClient: VirtualScreenClient? = null
    private var audioVirtualDisplay = -1
    private var audioRetryCount = 0
    @Volatile private var audioCapturedFrames = 0L
    @Volatile private var audioDeliveredFrames = 0L
    @Volatile private var audioPeak = 0f
    @Volatile private var audioCaptureError: String? = null

    fun diagnostics(): DiagnosticsResponse {
        val currentAudioBuffer = audioBuffer
        val (queued, dropped) = currentAudioBuffer.snapshot()
        return DiagnosticsResponse(
            frames = frameDispatcher.diagnostics(),
            audio = AudioDiagnostics(audioCapturing, currentAudioBuffer.capacityFloats / 96, queued / 96.0, dropped / 96.0,
                audioCapturedFrames, audioDeliveredFrames, audioPeak, audioCaptureError),
            perf = getPerfSnapshot(),
            capabilities = mapOf(
                "frame_pacing" to "per-client; monotonic; missed deadlines skipped",
                "frame_buffer" to "latest SurfaceTexture; at most one pending dispatch",
                "gpu_handoff_ms" to "GL draw and encoder surface swap; not hardware encode latency",
                "network_latency_ms" to "ICMP probe to detected peer; null if unavailable or stale",
                "packet_loss_percent" to "unavailable: native client-feedback callback required",
                "bitrate_kbps" to "aggregate UID TX including audio, FEC and API traffic; not per-client bitrate",
                "session_codec" to "native negotiated codec and MediaCodec component name",
                "encoder_latency" to "video.submit_to_output_p95_ms: bounded 256 output samples; EGL submission to output, not end-to-end latency",
                "dynamic_bitrate" to "per-session manual and opt-in feedback adaptation within negotiated video/FEC budget; driver result reported",
                "adaptive_fec" to "opt-in loss-report backoff and cautious control-RTT probe; manual FEC 0..35, increased redundancy waits for encoder acceptance",
                "fec_feedback" to "best-effort reports for recovered/incomplete blocks, not complete loss coverage or a global loss percentage",
                "control_rtt" to "per-session reliable ENet control RTT; null after five seconds, not video end-to-end latency",
                "audio_buffer" to "bounded stereo PCM; drops oldest on overflow; cleared on idle",
                "wifi_low_latency" to "requested only while streaming; OS/device decides effectiveness"
            ),
            video = engineClient?.videoSessions().orEmpty(),
            encoderError = _encoderError.value
        )
    }

    private fun resumeAudioCapture(record: AudioRecord) = synchronized(audioCaptureLock) {
        check(audioCaptureThread?.isAlive != true) { "Previous audio reader is still stopping" }
        audioBuffer.clear()
        check(record.state == AudioRecord.STATE_INITIALIZED) { "Playback AudioRecord was not initialized" }
        record.startRecording()
        check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Playback AudioRecord did not start" }
        val epoch = ++audioCaptureEpoch
        audioCapturing = true
        audioCaptureThread = Thread({
            val pcm = ShortArray(960) // 10ms, 48kHz stereo, independent of client packet size.
            val chunk = FloatArray(pcm.size)
            var failure: String? = null
            var emptyReads = 0
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
                while (audioCapturing && audioCaptureEpoch == epoch) {
                    val read = record.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                    if (audioCaptureEpoch != epoch) break
                    if (read > 0) {
                        emptyReads = 0
                        val count = read / 2 * 2
                        audioPeak = PlaybackAudioPcm.convert(pcm, chunk, count)
                        audioCapturedFrames += count / 2
                        audioBuffer.write(chunk, count)
                    } else if (read < 0) {
                        failure = "AudioRecord.read returned $read"
                        break
                    } else {
                        if (++emptyReads >= 50) {
                            failure = "AudioRecord returned no frames"
                            break
                        }
                        Thread.sleep(10)
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Exception) {
                failure = "Audio reader stopped: ${e.message}"
            } finally {
                if (audioCaptureEpoch == epoch) {
                    audioCapturing = false
                    val error = failure ?: "Audio reader stopped unexpectedly"
                    captureHandler.post {
                        synchronized(this@SunshineRuntimeManager) {
                            if (audioCaptureEpoch == epoch && activeSessions.isNotEmpty()) {
                                captureFailed(error)
                            }
                        }
                    }
                }
            }
        }, "Sunshine-Audio-Capture").apply { isDaemon = true; start() }
    }

    private fun pauseAudioCapture() = synchronized(audioCaptureLock) {
        primaryAudioEpochAwaitingDelivery.set(-1L)
        primaryAudioReadyForMute = false
        updateHostMediaMute()
        audioCapturing = false
        ++audioCaptureEpoch
        val record = audioRecord
        audioRecord = null
        val scoped = audioVirtualClient
        audioVirtualClient = null; audioVirtualDisplay = -1
        try { scoped?.stopVirtualAudio() } catch (_: Exception) {}
        try { record?.stop() } catch (_: RuntimeException) {}
        audioCaptureThread?.interrupt()
        try { audioCaptureThread?.join(100) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        try { record?.release() } catch (_: RuntimeException) {}
        audioBuffer.clear()
        audioPeak = 0f
    }

    // Called under the runtime monitor. Retry the record/policy, not the whole stream.
    private fun captureFailed(error: String) {
        pauseAudioCapture()
        audioCaptureError = error
        SunshineLogManager.log("AUDIO_ERR", error)
        if (activeSessions.isEmpty() || mediaProjection == null || audioRetryCount >= 2) return
        audioRetryCount++
        val epoch = audioCaptureEpoch
        captureHandler.postDelayed({
            synchronized(this) {
                if (audioCaptureEpoch == epoch && !audioCapturing) {
                    activeSessions.maxOfOrNull { it.audioPacketDurationMs }?.let { startAudioCapture(it) }
                }
            }
        }, 500L)
    }

    private fun restartAudioForDisplay() {
        captureHandler.post { synchronized(this) {
            if (!_virtualScreenState.value.busy && mediaProjection != null)
                activeSessions.maxOfOrNull { it.audioPacketDurationMs }?.let { startAudioCapture(it) }
        } }
    }

    // Virtual screens use an exclusive policy, not a global MediaProjection mix.
    private fun startVirtualAudio(client: VirtualScreenClient, display: Int, samplesPerPacket: Int) {
        synchronized(audioCaptureLock) {
            check(audioCaptureThread?.isAlive != true) { "Previous audio reader is still stopping" }
            check(client.startVirtualAudio(display)) { "Could not start isolated audio service" }
            audioVirtualClient = client; audioVirtualDisplay = display
            audioBuffer.clear(); audioCaptureError = null
            val epoch = ++audioCaptureEpoch
            audioCapturing = true
            audioCaptureThread = Thread({
                val pcm = ShortArray(960); val chunk = FloatArray(960)
                var routeGeneration = Int.MIN_VALUE
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
                    while (audioCapturing && audioCaptureEpoch == epoch) {
                        val data = client.readVirtualAudio(display, pcm.size)
                        if (audioCaptureEpoch != epoch) break
                        if (data.size < 2) { Thread.sleep(10); continue }
                        if (data[0] != routeGeneration) {
                            routeGeneration = data[0]; audioBuffer.clear(); audioPeak = 0f
                        }
                        audioCaptureError = when (data[1]) {
                            -1 -> "Independent audio routing unavailable; global capture disabled"
                            1 -> "No exclusively virtual-display app audio"
                            else -> null
                        }
                        val count = minOf(pcm.size, data.size - 2) / 2 * 2
                        if (count > 0 && data[1] == 0) {
                            for (i in 0 until count) pcm[i] = data[i+2].toShort()
                            audioPeak = PlaybackAudioPcm.convert(pcm, chunk, count)
                            audioCapturedFrames += count / 2
                            audioBuffer.write(chunk, count)
                        } else if (data[1] == 0) {
                            // A live route may briefly have no data. Do not insert
                            // fake silence into its real-time PCM stream.
                            Thread.sleep(2)
                        } else {
                            // Explicit silence while no eligible UID or a route is changing.
                            // Never leak old global PCM or capture unrelated primary audio.
                            chunk.fill(0f); audioBuffer.write(chunk, chunk.size); audioPeak = 0f
                            Thread.sleep(10)
                        }
                    }
                } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                catch (error: Exception) {
                    if (audioCaptureEpoch == epoch) captureHandler.post { synchronized(this) {
                        if (audioCaptureEpoch == epoch && activeSessions.isNotEmpty()) captureFailed("Independent audio reader: ${error.message}")
                    } }
                }
            }, "Sunshine-Virtual-Audio-Capture").apply { isDaemon = true; start() }
            engineClient?.startAudio(samplesPerPacket)
            SunshineLogManager.log("AUDIO", "Independent display audio started: display=$display")
        }
    }

    // The Android playback loopback duplicates eligible app output independently of
    // physical output routing/volume on AOSP. The opt-in host mute changes only
    // the media mute bit, never capture samples or a device volume index.
    @Synchronized
    private fun startAudioCapture(packetDuration: Int) {
        if (activeSessions.isEmpty()) return
        val ctx = context ?: return
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            audioCaptureError = "RECORD_AUDIO permission not granted"
            SunshineLogManager.log("AUDIO_WARN", "Audio permission not granted; streaming video only")
            return
        }
        val samplesPerPacket = (packetDuration * 48000) / 1000
        audioPacketFloats = maxOf(audioPacketFloats, samplesPerPacket * 2)
        if (audioBuffer.capacityFloats < samplesPerPacket * 2) {
            audioBuffer = PcmAudioBuffer(samplesPerPacket * 2)
        }
        val state = _virtualScreenState.value
        if (state.busy && state.mode == "desktop") return
        val isolated = state.active && state.mode == "desktop" && state.displayId > 0
        val targetDisplay = if (isolated) state.displayId else -1
        if (audioCapturing && audioVirtualDisplay == targetDisplay) {
            engineClient?.startAudio(samplesPerPacket)
            return
        }
        if (audioCapturing) pauseAudioCapture()
        val mp = mediaProjection ?: run {
            audioCaptureError = "MediaProjection unavailable"
            SunshineLogManager.log("AUDIO_WARN", "MediaProjection is null, cannot capture audio")
            return
        }
        if (isolated) {
            try {
                pauseAudioCapture()
                startVirtualAudio(checkNotNull(virtualScreenClient), targetDisplay, samplesPerPacket)
            } catch (error: Exception) { captureFailed("Independent audio routing unavailable: ${error.message}") }
            return // No global playback mix while an independent desktop is selected.
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                // A stopped/dead record can retain an obsolete audio policy. Build a fresh mix.
                pauseAudioCapture()
                check(audioCaptureThread?.isAlive != true) { "Previous audio reader is still stopping" }
                val config = AudioPlaybackCaptureConfiguration.Builder(mp)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()

                // PCM16 is the platform's universally supported recording format.
                // Convert to normalized stereo float only for the existing JNI/Opus path.
                val sampleRate = 48000
                val minBuffer = AudioRecord.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
                )
                check(minBuffer > 0) { "Unsupported stereo playback capture format: $minBuffer" }
                val record = AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                        .build())
                    .setBufferSizeInBytes(maxOf(minBuffer * 2, 960 * 2 * 2))
                    .build()

                audioRecord = record
                audioCaptureError = null
                resumeAudioCapture(record)
                primaryAudioEpochAwaitingDelivery.set(audioCaptureEpoch)
                engineClient?.startAudio(samplesPerPacket)
                SunshineLogManager.log("AUDIO", "Audio playback capture started: 48000Hz stereo PCM16 ($samplesPerPacket samples/pkt)")
            } catch (e: Exception) {
                captureFailed("Failed to start AudioPlaybackCapture: ${e.message}")
            }
        }
    }

    fun readAudio(count: Int, mode: Int): FloatArray {
        val epoch = audioCaptureEpoch
        val requested = count.coerceIn(0, 9600) / 2 * 2
        if (requested == 0 || !audioCapturing) return floatArrayOf()
        if (requested > audioBuffer.capacityFloats) {
            audioPacketFloats = maxOf(audioPacketFloats, requested)
            audioBuffer = PcmAudioBuffer(maxOf(audioBufferMs * 96, requested))
        }
        // Wait on the producer condition, never on AudioRecord and never in a polling loop.
        val timeoutMs = if (mode == AudioRecord.READ_BLOCKING) (requested / 96 + 10).coerceIn(20, 110).toLong() else 0L
        val samples = try { audioBuffer.readPacket(requested, timeoutMs) }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); return floatArrayOf() }
        return if (audioCapturing && epoch == audioCaptureEpoch) {
            audioDeliveredFrames += samples.size / 2
            // Acquire mute only after the encoder has actually pulled primary PCM,
            // not merely because the recorder was created. Never run volume/route
            // Binder calls on the real-time audio path.
            if (samples.isNotEmpty() && primaryAudioEpochAwaitingDelivery.compareAndSet(epoch, -1L)) {
                captureHandler.post {
                    synchronized(this) {
                        synchronized(audioCaptureLock) {
                            if (audioCapturing && audioCaptureEpoch == epoch && audioVirtualDisplay < 0) {
                                primaryAudioReadyForMute = true
                                updateHostMediaMute()
                            }
                        }
                    }
                }
            }
            samples
        } else floatArrayOf()
    }

    @Synchronized
    private fun releaseCapture(stopProjection: Boolean = true) {
        try { virtualScreenClient?.release() } catch (_: Exception) {}
        virtualScreenClient = null
        _virtualScreenState.value = VirtualScreenState()
        frameDispatcher.setVirtualSource(false)
        pauseAudioCapture()
        frameDispatcher.stop()
        virtualDisplay?.release()
        virtualDisplay = null
        val projection = mediaProjection
        mediaProjection = null
        engineClient?.setCaptureAuthorized(false)
        if (stopProjection) try { projection?.stop() } catch (_: Exception) {}
    }

    @Synchronized
    fun releaseAll() {
        onEngineDisconnected()
        releaseCapture()
        captureDisplayManager?.unregisterDisplayListener(captureDisplayListener)
        captureDisplayManager = null
        com.alkaidlab.sunshine.engine.InputBroker.reset()
    }

    fun getLastWidth(): Int = if (lastWidth > 0) lastWidth else 720
    fun getLastHeight(): Int = if (lastHeight > 0) lastHeight else 1600

    // Shizuku Input Injection
    @Volatile private var isBoundViaShizuku = false

    @Synchronized
    fun onShizukuDisconnected() {
        isBoundViaShizuku = false
        remoteWake?.reset()
        inputManager = null
        injectInputMethod = null
    }

    @Synchronized
    fun initShizukuInput() {
        restoreFullscreenIfIdle()
        try {
            val hasShizuku = try {
                Shizuku.pingBinder() && Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }

            if (hasShizuku) {
                val rawBinder = rikka.shizuku.SystemServiceHelper.getSystemService("input")
                val wrappedBinder = rikka.shizuku.ShizukuBinderWrapper(rawBinder)
                val iInputManagerStub = Class.forName("android.hardware.input.IInputManager\$Stub")
                val asInterfaceMethod = iInputManagerStub.getMethod("asInterface", android.os.IBinder::class.java)
                inputManager = asInterfaceMethod.invoke(null, wrappedBinder)

                injectInputMethod = inputManager?.javaClass?.methods?.find {
                    it.name == "injectInputEvent" && it.parameterTypes.size == 2
                }
                isBoundViaShizuku = inputManager != null && injectInputMethod != null
                if (activeSessions.isNotEmpty()) displayModeChanges.trySend(Unit)
                SunshineLogManager.log("SHIZUKU", "InputManager bound via Shizuku successfully (wrapped binder)")
                return
            }

            if (inputManager == null) {
                val serviceManagerClass = Class.forName("android.os.ServiceManager")
                val getServiceMethod = serviceManagerClass.getMethod("getService", String::class.java)
                val binder = getServiceMethod.invoke(null, "input") as? android.os.IBinder
                if (binder != null) {
                    val iInputManagerStub = Class.forName("android.hardware.input.IInputManager\$Stub")
                    val asInterfaceMethod = iInputManagerStub.getMethod("asInterface", android.os.IBinder::class.java)
                    inputManager = asInterfaceMethod.invoke(null, binder)

                    injectInputMethod = inputManager?.javaClass?.methods?.find {
                        it.name == "injectInputEvent" && it.parameterTypes.size == 2
                    }
                    SunshineLogManager.log("INPUT", "InputManager bound via standard ServiceManager")
                }
            }
        } catch (e: Exception) {
            SunshineLogManager.log("SHIZUKU_WARN", "Shizuku InputManager init: ${e.message}")
        }
    }

    private fun injectWakeKey(): Boolean {
        if (!isBoundViaShizuku) initShizukuInput()
        if (!isBoundViaShizuku) return false
        val im = inputManager ?: return false
        val method = injectInputMethod ?: return false
        return try {
            val now = SystemClock.uptimeMillis()
            listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).all { action ->
                val event = KeyEvent(now, now, action, KeyEvent.KEYCODE_WAKEUP, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
                method.invoke(im, event, 0) == true
            }
        } catch (_: Exception) { false }
    }

    fun updateRemoteCursor(displayId: Int, width: Int, height: Int, x: Float, y: Float, visible: Boolean) {
        if (SunshineEngineBridge.updateRemoteCursor(displayId, width, height, x, y, visible)) return
        if (activeSessions.isEmpty() || displayId != sourceDisplayId || _virtualScreenState.value.busy) return
        frameDispatcher.updateRemoteCursor(if (visible) RemoteCursorGeometry.Point(x, y, width, height) else null)
    }

    fun injectMotionEvent(event: MotionEvent) {
        if (SunshineEngineBridge.injectMotion(event)) return
        if (_virtualScreenState.value.busy && !preparingLocalDex) return
        if (_virtualScreenState.value.active) {
            if (_virtualScreenState.value.systemDexMirror && sourceDisplayId == Display.DEFAULT_DISPLAY) onRemoteInput()
            try { virtualScreenClient?.motion(event) } catch (e: Exception) { SunshineLogManager.log("VIRTUAL_INPUT_ERR", e.message.orEmpty()) }
            return
        }
        onRemoteInput()
        if (!isBoundViaShizuku) {
            initShizukuInput()
        }
        val im = inputManager ?: return
        val method = injectInputMethod ?: return
        try {
            method.invoke(im, event, 0)
        } catch (e: Exception) {
            SunshineLogManager.log("INJECT_ERR", "injectInputEvent error: ${(e.cause ?: e).message}")
        }
    }

    fun handleTouchPacket(action: Int, pointerId: Int, flags: Int, x: Float, y: Float, pressure: Float, contactArea: Float) {
        com.alkaidlab.sunshine.engine.InputBroker.handleTouchPacket(action, flags, pointerId.toLong(), x, y, pressure, contactArea, 0f)
    }

    fun handleAbsMouseMove(x: Float, y: Float, width: Float, height: Float) {
        com.alkaidlab.sunshine.engine.InputBroker.handleAbsMouseMovePacket(x, y, width, height)
    }

    fun handleMouseButton(button: Int, isDown: Boolean) {
        com.alkaidlab.sunshine.engine.InputBroker.handleLeftMouseButton(!isDown)
    }

    // Stock Android apps (including unmodified DroidDeck) consume clipboard and
    // Ctrl+V through their ordinary Android input/clipboard interfaces.
    private val remoteTextHandler = Handler(Looper.getMainLooper())
    private val pendingRemoteText = ArrayDeque<PendingRemoteText>()
    private var remoteTextBusy = false
    private data class PendingRemoteText(val text: String, val sessions: Set<Long>, val display: Int, val current: () -> Boolean)

    private fun usbTextEnabled(): Boolean =
        com.alkaidlab.sunshine.usb.UsbManagementConsent.isEnabled(context)

    fun handleRemoteText(value: String, current: () -> Boolean = { true }) {
        val sessions = activeSessionsFlow.value.map { it.videoThreadId }.toSet()
        val display = sourceDisplayId
        remoteTextHandler.post {
            if (!com.alkaidlab.sunshine.usb.UsbTextPolicy.validInput(isStreaming.value, current(), value, sessions.isNotEmpty()))
                return@post
            if (pendingRemoteText.size >= 8) return@post
            pendingRemoteText.addLast(PendingRemoteText(value, sessions, display, current))
            drainRemoteText()
        }
    }

    private fun drainRemoteText() {
        if (remoteTextBusy) return
        val request = pendingRemoteText.removeFirstOrNull() ?: return
        fun stillCurrent() = request.current() && isStreaming.value &&
            sourceDisplayId == request.display && activeSessionsFlow.value.map { it.videoThreadId }.toSet() == request.sessions &&
            !_virtualScreenState.value.busy
        if (!stillCurrent()) { drainRemoteText(); return }
        val events = runCatching { KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(request.text.toCharArray()) }.getOrNull()
        if (events != null) {
            events.forEach { handleKeyboardEvent(it.keyCode, it.action == KeyEvent.ACTION_DOWN, it.metaState) }
            drainRemoteText()
            return
        }
        fun clipboardTargetUnlocked() = request.display != Display.DEFAULT_DISPLAY ||
            context?.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == false
        if (!com.alkaidlab.sunshine.usb.UsbTextPolicy.mayPaste(usbTextEnabled(), isStreaming.value, request.current(), request.text, request.sessions.isNotEmpty()) ||
            !clipboardTargetUnlocked()) { drainRemoteText(); return }
        val manager = context?.getSystemService(android.content.ClipboardManager::class.java)
        if (manager == null) { drainRemoteText(); return }
        if (runCatching { manager.setPrimaryClip(android.content.ClipData.newPlainText("Sunshine", request.text)) }.isFailure) {
            drainRemoteText(); return
        }
        remoteTextBusy = true
        // Give the stock guest clipboard listener time to publish the text before
        // Ctrl+V. Do not read or monitor the user's clipboard in the background.
        remoteTextHandler.postDelayed({
            if (stillCurrent() && usbTextEnabled() && clipboardTargetUnlocked()) pasteAndroidClipboard()
            remoteTextBusy = false
            drainRemoteText()
        }, 180)
    }

    fun pasteAndroidClipboard() {
        handleKeyboardEvent(KeyEvent.KEYCODE_CTRL_LEFT, true, KeyEvent.META_CTRL_ON)
        handleKeyboardEvent(KeyEvent.KEYCODE_V, true, KeyEvent.META_CTRL_ON)
        handleKeyboardEvent(KeyEvent.KEYCODE_V, false, KeyEvent.META_CTRL_ON)
        handleKeyboardEvent(KeyEvent.KEYCODE_CTRL_LEFT, false, 0)
    }

    fun handleKeyboardEvent(keyCode: Int, isDown: Boolean, modifiers: Int) {
        if (_virtualScreenState.value.active && keyCode == KeyEvent.KEYCODE_ESCAPE &&
            modifiers and KeyEvent.META_CTRL_ON != 0 && modifiers and KeyEvent.META_ALT_ON != 0) {
            if (isDown) fullscreenScope.launch(Dispatchers.Main) { exitVirtualScreen(VirtualDesktopContinuity.ExitReason.KEYBOARD_SHORTCUT) }
            if (isDown) SunshineLogManager.log("VIRTUAL_EXIT", "Requested by Ctrl+Alt+Escape")
            return
        }
        if (SunshineEngineBridge.injectKeyboard(keyCode, isDown, modifiers)) return
        if (_virtualScreenState.value.busy && !preparingLocalDex) return
        if (_virtualScreenState.value.active) {
            if (_virtualScreenState.value.systemDexMirror && sourceDisplayId == Display.DEFAULT_DISPLAY) onRemoteInput()
            try { virtualScreenClient?.key(keyCode, isDown, modifiers) } catch (e: Exception) { SunshineLogManager.log("VIRTUAL_INPUT_ERR", e.message.orEmpty()) }
            return
        }
        onRemoteInput()
        if (inputManager == null) {
            initShizukuInput()
        }
        val im = inputManager ?: return
        val method = injectInputMethod ?: return
        try {
            val now = SystemClock.uptimeMillis()
            val action = if (isDown) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
            val keyEvent = KeyEvent(now, now, action, keyCode, 0, modifiers, KeyCharacterMap.VIRTUAL_KEYBOARD, 0)
            method.invoke(im, keyEvent, 0)
        } catch (_: Exception) {}
    }
}
