package com.alkaidlab.sunshine.service

import android.graphics.SurfaceTexture
import android.opengl.*
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * High-performance hardware OpenGL ES 2.0 multi-surface frame dispatcher.
 * Captures screen frames once from Android VirtualDisplay via SurfaceTexture,
 * and distributes each frame to multiple AMediaCodec encoder surfaces
 * with GPU blitting and one latest texture; each encoder has its own frame deadline.
 */
class SunshineFrameDispatcher {

    data class ClientTarget(
        val surface: Surface,
        var eglSurface: EGLSurface? = null,
        val width: Int,
        val height: Int,
        val requestedFps: Int,
        val pacer: FramePacer,
        val threadId: Long = 0,
        val budget: FrameSubmissionBudget = FrameSubmissionBudget(),
        var lastTextureVersion: Long = -1,
        var lastPresentationNs: Long = 0,
        var telemetryFrames: Int = 0,
        var telemetryHandoffNs: Long = 0,
        @Volatile var measuredHandoffMs: Double? = null,
        @Volatile var measuredFps: Double = 0.0,
        var failureCount: Int = 0,
        var lastCursorVersion: Long = -1
    )

    @Volatile private var stopping = false
    @Volatile private var glThread: HandlerThread? = null
    @Volatile private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay? = null
    private var eglConfig: EGLConfig? = null
    private var eglContext: EGLContext? = null
    private var dummySurface: EGLSurface? = null

    private val cursorRenderer = RemoteCursorRenderer()
    private var cursor: RemoteCursorGeometry.Point? = null // GL thread only
    private var cursorVersion = 0L
    private val cursorLock = Any()
    private var pendingCursor: RemoteCursorGeometry.Point? = null
    private var cursorPosted = false
    private var pendingCursorGeneration = 0L
    private val cursorRunnable = Runnable {
        val (point, generation) = synchronized(cursorLock) {
            cursorPosted = false
            pendingCursor to pendingCursorGeneration
        }
        if (!isRunning || generation != sourceGeneration) return@Runnable
        val next = point?.takeIf { settings.remoteCursorOverlay && it.width == sourceWidth && it.height == sourceHeight }
        if (cursor != next) { cursor = next; cursorVersion++; rescheduleFrame() }
    }
    internal fun updateRemoteCursor(point: RemoteCursorGeometry.Point?) {
        val handler = glHandler ?: return
        if (!isRunning || (point != null && !settings.remoteCursorOverlay)) return
        synchronized(cursorLock) {
            pendingCursor = point
            pendingCursorGeneration = sourceGeneration
            if (!cursorPosted) {
                cursorPosted = true
                if (!handler.post(cursorRunnable)) cursorPosted = false
            }
        }
    }
    private fun clearCursorOnGl() {
        if (cursor != null) { cursor = null; cursorVersion++ }
        synchronized(cursorLock) { pendingCursor = null }
    }

    private var programId: Int = 0
    private var aPositionHandle: Int = 0
    private var aTexCoordHandle: Int = 0
    private var uTextureMatrixHandle: Int = 0
    private var uSamplerHandle: Int = 0

    private class CaptureInput(val texture: Int, val source: SurfaceTexture, val surface: Surface,
                               val width: Int, val height: Int)
    @Volatile private var captureInput: CaptureInput? = null

    private val clientTargets = CopyOnWriteArrayList<ClientTarget>()
    private val texMatrix = FloatArray(16)

    private val vertexBuffer: FloatBuffer
    private val texCoordBuffer: FloatBuffer
    private val clockwiseCoords = coordinates(floatArrayOf(1f, 0f, 1f, 1f, 0f, 0f, 0f, 1f))
    private val counterclockwiseCoords = coordinates(floatArrayOf(0f, 1f, 0f, 0f, 1f, 1f, 1f, 0f))
    private fun coordinates(values: FloatArray): FloatBuffer = ByteBuffer.allocateDirect(values.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(values); position(0) }
    @Volatile var sourceRotation: Int = 0
    @Volatile var sourceIsVirtual: Boolean = false
        private set
    @Volatile private var sourceRefreshRate: Float = 60f
    @Volatile var sourceGeneration: Long = 0
        private set
    @Volatile private var demonstratedSourceFps = 0
    private val sourceCadence = SourceCadenceTracker()
    private var cadenceGeneration = -1L
    private var sourceCadenceRaised: ((Long) -> Unit)? = null
    val virtualSourceFrameLimit: Int
        get() = if (sourceIsVirtual) maxOf(FramePacer.effectiveFps(240, 240, true, sourceRefreshRate), demonstratedSourceFps) else 0
    fun setOnSourceCadenceRaisedListener(listener: (Long) -> Unit) { sourceCadenceRaised = listener }

    fun setVirtualSource(enabled: Boolean, refreshRate: Float = 60f) {
        sourceIsVirtual = enabled
        sourceRefreshRate = refreshRate
        demonstratedSourceFps = 0
        val generation = ++sourceGeneration
        glHandler?.post {
            if (sourceGeneration != generation) return@post
            clearCursorOnGl()
            sourceCadence.reset()
            cadenceGeneration = generation
            clientTargets.forEach { it.pacer.setFps(effectiveFps(it.requestedFps)) }
            rescheduleFrame()
        }
    }

    private fun effectiveFps(requested: Int) = FramePacer.effectiveFps(requested, settings.maxFps, sourceIsVirtual,
        if (sourceIsVirtual) virtualSourceFrameLimit.toFloat() else sourceRefreshRate)

    fun frameProgress(threadId: Long, presentationTimeUs: Long, released: Boolean) {
        val handler = glHandler ?: return
        if (!isRunning) return
        if (progressMailbox.offer(threadId, presentationTimeUs, released) && !handler.post(progressRunnable)) progressMailbox.clear()
    }

    private val progressMailbox = FrameProgressMailbox()
    private val wakeupPlan = FrameWakeupPlan()
    private val progressRunnable = Runnable {
        val batch = progressMailbox.drain()
        if (!isRunning) return@Runnable
        var freed = false
        for (progress in batch) {
            val target = clientTargets.find { it.threadId == progress.key.threadId } ?: continue
            if (progress.encoded) freed = target.budget.encoded(progress.key.ptsUs) || freed
            if (progress.released) freed = target.budget.complete(progress.key.ptsUs) || freed
        }
        if (freed) rescheduleFrame()
    }

    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var sourceWidth: Int = 1920
        private set

    @Volatile
    var sourceHeight: Int = 1080
        private set

    init {
        val vertexCoords = floatArrayOf(
            -1.0f, -1.0f,
             1.0f, -1.0f,
            -1.0f,  1.0f,
             1.0f,  1.0f
        )
        val texCoords = floatArrayOf(
            0.0f, 0.0f,
            1.0f, 0.0f,
            0.0f, 1.0f,
            1.0f, 1.0f
        )

        vertexBuffer = ByteBuffer.allocateDirect(vertexCoords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(vertexCoords)
                position(0)
            }

        texCoordBuffer = ByteBuffer.allocateDirect(texCoords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(texCoords)
                position(0)
            }
    }

    private var hasDrawnAnyTexture = false
    private var textureVersion = 0L
    private var pendingTexture = false
    @Volatile private var settings = StreamingSettings()

    val targetFps: Int
        get() = clientTargets.maxOfOrNull { effectiveFps(it.requestedFps) } ?: 0

    private val telemetryLock = Any()
    private var windowStartNs = System.nanoTime()
    private var windowCaptures = 0
    private var windowSubmissions = 0
    private var windowHandoffNs = 0L
    private var totalSubmitted = 0L
    private var totalRepeated = 0L
    private var totalCoalesced = 0L
    private var totalFailures = 0L
    private var slowHandoffs = 0L
    private var lastCaptureNs = 0L
    private val handoffSamples = LongArray(256)
    private var handoffSampleCount = 0
    private var handoffSampleIndex = 0
    @Volatile var latestMeasuredFps = 0.0
        private set
    @Volatile var latestEncodeTimeMs = 0.0
        private set
    @Volatile private var latestCaptureFps = 0.0

    fun configure(updated: StreamingSettings) {
        settings = updated
        glHandler?.post {
            if (!updated.remoteCursorOverlay) clearCursorOnGl()
            clientTargets.forEach { it.pacer.setFps(effectiveFps(it.requestedFps)) }
            rescheduleFrame()
        }
    }

    fun sampleTelemetry(): Pair<Double, Double> {
        synchronized(telemetryLock) {
            val nowNs = System.nanoTime()
            val elapsedSec = (nowNs - windowStartNs) / 1_000_000_000.0
            if (elapsedSec >= 0.25) {
                clientTargets.forEach {
                    it.measuredFps = it.telemetryFrames / elapsedSec
                    it.measuredHandoffMs = if (it.telemetryFrames > 0) it.telemetryHandoffNs / it.telemetryFrames / 1_000_000.0 else null
                    it.telemetryFrames = 0; it.telemetryHandoffNs = 0
                }
                latestMeasuredFps = clientTargets.maxOfOrNull { it.measuredFps } ?: 0.0
                latestCaptureFps = windowCaptures / elapsedSec
                latestEncodeTimeMs = if (windowSubmissions > 0) windowHandoffNs / windowSubmissions / 1_000_000.0 else 0.0
                windowStartNs = nowNs
                windowCaptures = 0
                windowSubmissions = 0
                windowHandoffNs = 0L
            }
            return latestMeasuredFps to latestEncodeTimeMs
        }
    }

    fun diagnostics(): com.alkaidlab.sunshine.data.FrameDiagnostics = synchronized(telemetryLock) {
        val sorted = handoffSamples.take(handoffSampleCount).sorted()
        val p95 = sorted.getOrNull(((sorted.size * 95 + 99) / 100 - 1).coerceAtLeast(0)) ?: 0L
        com.alkaidlab.sunshine.data.FrameDiagnostics(
            captureWidth = sourceWidth,
            captureHeight = sourceHeight,
            captureFps = latestCaptureFps,
            submittedFrames = totalSubmitted,
            repeatedFrames = totalRepeated,
            coalescedFrames = totalCoalesced,
            surfaceFailures = totalFailures,
            slowHandoffs = slowHandoffs,
            handoffP95Ms = p95 / 1_000_000.0,
            handoffMaxMs = (sorted.lastOrNull() ?: 0L) / 1_000_000.0,
            captureAgeMs = if (lastCaptureNs == 0L) null else (System.nanoTime() - lastCaptureNs) / 1_000_000.0,
            sourceReportedRefreshRate = sourceRefreshRate.takeIf { sourceIsVirtual },
            sourceObservedFps = demonstratedSourceFps,
            sourceFrameLimit = virtualSourceFrameLimit,
            progressCallbacks = progressMailbox.callbacks,
            progressBatches = progressMailbox.batches,
            frameWakeups = wakeupPlan.posts,
            retainedWakeups = wakeupPlan.retained,
            targets = clientTargets.map { com.alkaidlab.sunshine.data.FrameTargetDiagnostics(
                it.width, it.height, it.requestedFps, effectiveFps(it.requestedFps), it.measuredFps,
                it.threadId, it.measuredHandoffMs,
                CaptureGeometry.orientedFit(sourceWidth, sourceHeight, it.width, it.height,
                    CaptureGeometry.compatibilityTurn(sourceWidth, sourceHeight, it.width, it.height, sourceRotation, settings.rotationCompat && !sourceIsVirtual)).let { vp ->
                    listOf(vp.x, vp.y, vp.width, vp.height)
                }, it.budget.pendingCount, it.budget.expired, it.budget.encoderSkipped) }
        )
    }

    private val latchFrameRunnable = Runnable {
        if (!isRunning || !pendingTexture) return@Runnable
        pendingTexture = false
        val st = captureInput?.source ?: return@Runnable
        try {
            restoreDummySurface()
            st.updateTexImage() // SurfaceTexture acquires the newest queued buffer.
            st.getTransformMatrix(texMatrix)
            if (sourceIsVirtual && cadenceGeneration == sourceGeneration) {
                sourceCadence.observe(st.timestamp)?.let { fps ->
                    val previousLimit = virtualSourceFrameLimit
                    demonstratedSourceFps = fps
                    if (virtualSourceFrameLimit > previousLimit) {
                        clientTargets.forEach { it.pacer.setFps(effectiveFps(it.requestedFps)) }
                        sourceCadenceRaised?.invoke(sourceGeneration)
                    }
                }
            }
            synchronized(telemetryLock) {
                if (hasDrawnAnyTexture && clientTargets.isNotEmpty() && clientTargets.none { it.lastTextureVersion == textureVersion }) totalCoalesced++
                windowCaptures++
                lastCaptureNs = System.nanoTime()
            }
            textureVersion++
            hasDrawnAnyTexture = true
        } catch (e: RuntimeException) {
            SunshineLogManager.log("DISPATCHER_WARN", "Cannot acquire capture frame: ${e.message}")
            return@Runnable
        }
        rescheduleFrame()
    }

    private val framePumpRunnable = Runnable {
        wakeupPlan.consumed()
        if (!isRunning || !hasDrawnAnyTexture) return@Runnable
        for (target in clientTargets) {
            val dueNs = nextSubmissionNs(target) ?: continue
            if (System.nanoTime() < dueNs) continue
            val startNs = System.nanoTime()
            // Every submission, including a static-frame repeat, shares the same monotonic clock.
            val timestamp = maxOf(startNs, target.lastPresentationNs + 1)
            val repeated = target.lastTextureVersion == textureVersion
            if (renderSingleTarget(target, timestamp)) {
                if (target.threadId > 0) target.budget.submitted(timestamp)
                val elapsedNs = System.nanoTime() - startNs
                target.lastPresentationNs = timestamp
                target.lastTextureVersion = textureVersion
                target.lastCursorVersion = cursorVersion
                synchronized(telemetryLock) {
                    target.telemetryFrames++
                    target.telemetryHandoffNs += elapsedNs
                    windowSubmissions++
                    windowHandoffNs += elapsedNs
                    totalSubmitted++
                    if (repeated) totalRepeated++
                    if (elapsedNs > 1_000_000_000L / target.pacer.fps) slowHandoffs++
                    handoffSamples[handoffSampleIndex] = elapsedNs
                    handoffSampleIndex = (handoffSampleIndex + 1) % handoffSamples.size
                    handoffSampleCount = minOf(handoffSampleCount + 1, handoffSamples.size)
                }
            } else {
                synchronized(telemetryLock) { totalFailures++ }
                target.failureCount++
                if (!target.surface.isValid || target.failureCount >= 30) {
                    clientTargets.remove(target)
                    destroyTargetEgl(target)
                    onSurfaceEvictedListener?.invoke(target.surface)
                    SunshineLogManager.log("DISPATCHER_WARN", "Evicted failing encoder surface; native session remains protected")
                }
            }
            // No backlog or catch-up burst after a slow encoder or a paused GL thread.
            target.pacer.advance(System.nanoTime())
        }
        restoreDummySurface()
        scheduleFrame()
    }

    private fun scheduleFrame() {
        val handler = glHandler ?: return
        if (!isRunning || !hasDrawnAnyTexture) return
        var earliest: Long? = null
        for (target in clientTargets) {
            val due = nextSubmissionNs(target) ?: continue
            if (earliest == null || due < earliest) earliest = due
        }
        when (wakeupPlan.update(earliest)) {
            FrameWakeupPlan.Change.KEEP -> Unit
            FrameWakeupPlan.Change.CANCEL -> handler.removeCallbacks(framePumpRunnable)
            FrameWakeupPlan.Change.POST -> {
                handler.removeCallbacks(framePumpRunnable)
                val delayNs = (checkNotNull(earliest) - System.nanoTime()).coerceAtLeast(0)
                if (!handler.postDelayed(framePumpRunnable, (delayNs + 999_999L) / 1_000_000L)) wakeupPlan.consumed()
            }
        }
    }

    private fun rescheduleFrame() {
        scheduleFrame()
    }

    private fun nextSubmissionNs(target: ClientTarget): Long? {
        val deadline = FramePacer.nextSubmissionNs(target.pacer.nextFrameNs, target.lastPresentationNs,
            target.lastTextureVersion == textureVersion && target.lastCursorVersion == cursorVersion, settings.repeatFrames, sourceIsVirtual) ?: return null
        return if (target.threadId <= 0) deadline else maxOf(deadline, target.budget.nextAvailableNs(System.nanoTime()))
    }

    @Synchronized
    fun start(width: Int, height: Int): Surface {
        if (!isRunning && glThread != null) throw IllegalStateException("Previous GL dispatcher is still stopping")
        if (isRunning) captureInput?.let { return it.surface }
        sourceWidth = if (width > 0) width else 1920
        sourceHeight = if (height > 0) height else 1080

        val thread = HandlerThread("Sunshine-GL-Dispatcher", android.os.Process.THREAD_PRIORITY_DISPLAY)
        thread.start()
        glThread = thread
        val handler = Handler(thread.looper)
        glHandler = handler

        val latch = CountDownLatch(1)
        var initError: Throwable? = null

        handler.post {
            try {
                initEgl()
                initGl()
                captureInput = createCaptureInput(sourceWidth, sourceHeight, handler)
                isRunning = true
                hasDrawnAnyTexture = false
                textureVersion = 0
                clearCursorOnGl()
                synchronized(cursorLock) { cursorPosted = false }
                pendingTexture = false
                wakeupPlan.reset()
                progressMailbox.clear(true)
                synchronized(telemetryLock) {
                    windowStartNs = System.nanoTime()
                    windowCaptures = 0
                    windowSubmissions = 0
                    windowHandoffNs = 0L
                    totalSubmitted = 0
                    totalRepeated = 0
                    totalCoalesced = 0
                    totalFailures = 0
                    slowHandoffs = 0
                    lastCaptureNs = 0
                    handoffSampleCount = 0
                    handoffSampleIndex = 0
                }
                SunshineLogManager.log("DISPATCHER", "SunshineFrameDispatcher initialized (${width}x$height)")
            } catch (t: Throwable) {
                initError = t
                SunshineLogManager.log("DISPATCHER_ERR", "Failed to start SunshineFrameDispatcher: ${t.message}")
            } finally {
                latch.countDown()
            }
        }

        if (!latch.await(3, TimeUnit.SECONDS)) {
            stop()
            throw IllegalStateException("GL dispatcher initialization timed out")
        }
        initError?.let { stop(); throw RuntimeException("Failed to initialize SunshineFrameDispatcher", it) }
        return captureInput?.surface ?: throw IllegalStateException("Input surface is null")
    }

    /** Resize the producer without recreating MediaProjection or any encoder surfaces. */
    fun resizeCaptureSync(width: Int, height: Int): Surface? {
        val handler = glHandler ?: return null
        if (width <= 0 || height <= 0) return null
        val request = CaptureResizeRequest<Surface>()
        val resize = Runnable {
            var pendingInput: CaptureInput? = null
            try {
                if (!request.pending || !isRunning || glHandler !== handler) return@Runnable
                val previous = captureInput ?: return@Runnable
                // Use a separate texture while preparing so an expired request
                // can discard its input without touching the running producer.
                val replacement = createCaptureInput(width, height, handler)
                pendingInput = replacement
                if (isRunning && request.publish(replacement.surface) {
                        handler.removeCallbacks(framePumpRunnable)
                        handler.removeCallbacks(latchFrameRunnable)
                        wakeupPlan.consumed()
                        pendingTexture = false
                        hasDrawnAnyTexture = false
                        clearCursorOnGl()
                        captureInput = replacement
                        sourceWidth = width
                        sourceHeight = height
                    }) {
                    pendingInput = null
                    releaseCaptureInput(previous)
                }
            } catch (t: Throwable) {
                SunshineLogManager.log("DISPATCHER_ERR", "Capture resize failed: ${t.message}")
            } finally {
                try { pendingInput?.let(::releaseCaptureInput) }
                finally { request.finishWithoutReplacement() }
            }
        }
        if (!handler.post(resize)) return null
        val surface = request.await(3000)
        if (surface == null) handler.removeCallbacks(resize)
        return surface
    }

    fun captureSurfaceForSize(width: Int, height: Int): Surface? = captureInput
        ?.takeIf { isRunning && it.width == width && it.height == height && it.surface.isValid }
        ?.surface

    fun addSurface(surface: Surface, width: Int, height: Int, fps: Int = 60, threadId: Long = 0) {
        val handler = glHandler ?: return
        handler.post {
            if (!isRunning) return@post
            if (clientTargets.none { it.surface == surface }) {
                if (clientTargets.isEmpty()) synchronized(telemetryLock) {
                    // An idle period must not dilute the first measurement after reconnect.
                    windowStartNs = System.nanoTime()
                    windowCaptures = 0
                    windowSubmissions = 0
                    windowHandoffNs = 0L
                    latestMeasuredFps = 0.0
                    latestCaptureFps = 0.0
                    latestEncodeTimeMs = 0.0
                }
                val requestedFps = if (fps > 0) fps.coerceAtMost(240) else 60
                clientTargets.add(ClientTarget(surface, null, width, height, requestedFps,
                    FramePacer(effectiveFps(requestedFps)), threadId))
                SunshineLogManager.log("DISPATCHER", "Added ${width}x$height @ ${requestedFps}fps encoder; active=${clientTargets.size}")
            }
            // A new client is immediately due, including when the captured screen is static.
            rescheduleFrame()
        }
    }

    private var onSurfaceEvictedListener: ((Surface) -> Unit)? = null

    fun setOnSurfaceEvictedListener(listener: ((Surface) -> Unit)?) {
        onSurfaceEvictedListener = listener
    }

    fun hasSurface(surface: Surface): Boolean {
        return clientTargets.any { it.surface == surface }
    }

    fun removeSurface(surface: Surface) {
        val handler = glHandler ?: return
        handler.post {
            val target = clientTargets.find { it.surface == surface }
            if (target != null) {
                clientTargets.remove(target)
                destroyTargetEgl(target)
                rescheduleFrame()
                SunshineLogManager.log("DISPATCHER", "Removed client stream surface. Remaining active clients: ${clientTargets.size}")
            }
        }
    }

    /**
     * Synchronously unbinds and destroys the target's EGLSurface on the GL thread
     * before returning to native code (which will immediately call AMediaCodec_stop).
     * This prevents EGL_BAD_SURFACE / BufferQueue abandonment races that could
     * otherwise disrupt remaining connected clients.
     */
    fun removeSurfaceSync(surface: Surface) {
        // Remove from CopyOnWriteArrayList immediately so no further frame loop iterates over it
        val target = clientTargets.find { it.surface == surface }
        if (target != null) {
            clientTargets.remove(target)
        }
        val handler = glHandler ?: return
        if (Thread.currentThread() == glThread) {
            if (target != null) {
                destroyTargetEgl(target)
            }
            return
        }
        val latch = CountDownLatch(1)
        handler.post {
            try {
                if (target != null) {
                    destroyTargetEgl(target)
                } else {
                    val lateTarget = clientTargets.find { it.surface == surface }
                    if (lateTarget != null) {
                        clientTargets.remove(lateTarget)
                        destroyTargetEgl(lateTarget)
                    }
                }
                rescheduleFrame()
                SunshineLogManager.log("DISPATCHER", "Synchronously removed client stream surface. Remaining active clients: ${clientTargets.size}")
            } finally {
                latch.countDown()
            }
        }
        try {
            if (!latch.await(250, TimeUnit.MILLISECONDS)) {
                SunshineLogManager.log("DISPATCHER_WARN", "Encoder EGL teardown exceeded 250ms; inspect handoff diagnostics")
            }
        } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }

    fun pruneDeadSurfaces() {
        val handler = glHandler ?: return
        handler.post {
            val deadList = clientTargets.filter { !it.surface.isValid }
            for (dead in deadList) {
                clientTargets.remove(dead)
                destroyTargetEgl(dead)
                SunshineLogManager.log("DISPATCHER", "Pruned invalid surface. Remaining: ${clientTargets.size}")
                try {
                    onSurfaceEvictedListener?.invoke(dead.surface)
                } catch (_: Exception) {}
            }
        }
    }

    fun clearSurfaces() {
        val handler = glHandler ?: return
        handler.post {
            for (target in clientTargets) {
                destroyTargetEgl(target)
            }
            clientTargets.clear()
            rescheduleFrame()
            SunshineLogManager.log("DISPATCHER", "Cleared all client stream surfaces")
        }
    }

    fun getActiveTargetCount(): Int = clientTargets.size

    @Synchronized
    fun stop() {
        if (stopping) return
        isRunning = false
        val thread = glThread ?: return
        stopping = true
        val handler = glHandler
        handler?.removeCallbacks(framePumpRunnable)
        handler?.removeCallbacks(latchFrameRunnable)
        handler?.removeCallbacks(progressRunnable)
        handler?.removeCallbacks(cursorRunnable)
        synchronized(cursorLock) { cursorPosted = false; pendingCursor = null }
        progressMailbox.clear()
        handler?.post {
            if (glThread !== thread) return@post
            isRunning = false
            try {
                for (target in clientTargets) {
                    destroyTargetEgl(target)
                }
                clientTargets.clear()

                cursorRenderer.release()
                clearCursorOnGl()
                if (programId != 0) {
                    GLES20.glDeleteProgram(programId)
                    programId = 0
                }
                val input = captureInput
                captureInput = null
                input?.let(::releaseCaptureInput)

                val dpy = eglDisplay
                if (dpy != null && dpy != EGL14.EGL_NO_DISPLAY) {
                    dummySurface?.let {
                        if (it != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, it)
                    }
                    dummySurface = null

                    EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    eglContext?.let {
                        if (it != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, it)
                    }
                    eglContext = null

                    EGL14.eglTerminate(dpy)
                    eglDisplay = null
                }
                SunshineLogManager.log("DISPATCHER", "SunshineFrameDispatcher stopped and resources released")
            } catch (e: RuntimeException) {
                SunshineLogManager.log("DISPATCHER_WARN", "GL resource teardown failed: ${e.message}")
            } finally {
                glHandler = null
                wakeupPlan.consumed()
                pendingTexture = false
                hasDrawnAnyTexture = false
                stopping = false
                glThread = null
                thread.quitSafely()
            }
        }
    }

    private fun initEgl() {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (dpy == EGL14.EGL_NO_DISPLAY) {
            throw RuntimeException("eglGetDisplay failed")
        }
        val version = IntArray(2)
        if (!EGL14.eglInitialize(dpy, version, 0, version, 1)) {
            throw RuntimeException("eglInitialize failed")
        }
        eglDisplay = dpy

        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            0x3142, 1, // EGL_RECORDABLE_ANDROID: required by encoder input surfaces.
            EGL14.EGL_NONE
        )

        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(dpy, attribList, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] == 0) {
            throw RuntimeException("eglChooseConfig failed")
        }
        val cfg = configs[0] ?: throw RuntimeException("Null EGLConfig")
        eglConfig = cfg

        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
            EGL14.EGL_NONE
        )
        val ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
        if (ctx == EGL14.EGL_NO_CONTEXT) {
            throw RuntimeException("eglCreateContext failed")
        }
        eglContext = ctx

        val pbufferAttribs = intArrayOf(
            EGL14.EGL_WIDTH, 1,
            EGL14.EGL_HEIGHT, 1,
            EGL14.EGL_NONE
        )
        val dummy = EGL14.eglCreatePbufferSurface(dpy, cfg, pbufferAttribs, 0)
        if (dummy == EGL14.EGL_NO_SURFACE) {
            throw RuntimeException("eglCreatePbufferSurface failed")
        }
        dummySurface = dummy

        if (!EGL14.eglMakeCurrent(dpy, dummy, dummy, ctx)) {
            throw RuntimeException("eglMakeCurrent dummy failed")
        }
    }

    private fun initGl() {
        val vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)

        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vertexShader)
        GLES20.glAttachShader(prog, fragmentShader)
        GLES20.glLinkProgram(prog)

        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(prog)
            GLES20.glDeleteProgram(prog)
            throw RuntimeException("GL program link error: $log")
        }
        programId = prog

        aPositionHandle = GLES20.glGetAttribLocation(prog, "aPosition")
        aTexCoordHandle = GLES20.glGetAttribLocation(prog, "aTextureCoord")
        uTextureMatrixHandle = GLES20.glGetUniformLocation(prog, "uTextureMatrix")
        uSamplerHandle = GLES20.glGetUniformLocation(prog, "sTexture")
    }

    private fun createCaptureInput(width: Int, height: Int, handler: Handler): CaptureInput {
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        val texture = textures[0]
        check(texture != 0) { "Could not allocate capture texture" }
        var source: SurfaceTexture? = null
        var surface: Surface? = null
        try {
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            val st = SurfaceTexture(texture)
            source = st
            st.setDefaultBufferSize(width, height)
            val producer = Surface(st)
            surface = producer
            st.setOnFrameAvailableListener({
                if (isRunning && captureInput?.source === st && !pendingTexture) {
                    pendingTexture = true
                    handler.post(latchFrameRunnable)
                }
            }, handler)
            return CaptureInput(texture, st, producer, width, height)
        } catch (error: Throwable) {
            surface?.release()
            source?.release()
            GLES20.glDeleteTextures(1, textures, 0)
            throw error
        }
    }

    private fun releaseCaptureInput(input: CaptureInput) {
        input.source.setOnFrameAvailableListener(null)
        input.surface.release()
        input.source.release()
        GLES20.glDeleteTextures(1, intArrayOf(input.texture), 0)
    }

    private fun restoreDummySurface() {
        val dpy = eglDisplay ?: return
        val ctx = eglContext ?: return
        val dummy = dummySurface ?: return
        if (dpy != EGL14.EGL_NO_DISPLAY && ctx != EGL14.EGL_NO_CONTEXT && dummy != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(dpy, dummy, dummy, ctx)
        }
    }

    private fun renderSingleTarget(target: ClientTarget, timestamp: Long): Boolean {
        val dpy = eglDisplay ?: return false
        val ctx = eglContext ?: return false
        val cfg = eglConfig ?: return false

        if (!target.surface.isValid) {
            return false
        }

        if (target.eglSurface == null || target.eglSurface == EGL14.EGL_NO_SURFACE) {
            val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
            target.eglSurface = try {
                EGL14.eglCreateWindowSurface(dpy, cfg, target.surface, surfaceAttribs, 0)
            } catch (_: Throwable) {
                EGL14.EGL_NO_SURFACE
            }
            if (target.eglSurface == null || target.eglSurface == EGL14.EGL_NO_SURFACE) {
                EGL14.eglGetError()
                restoreDummySurface()
                return false
            }
        }

        val eglSurf = target.eglSurface ?: return false
        if (!EGL14.eglMakeCurrent(dpy, eglSurf, eglSurf, ctx)) {
            val err = EGL14.eglGetError()
            SunshineLogManager.log("DISPATCHER_WARN", "eglMakeCurrent failed (EGL error 0x${Integer.toHexString(err)})")
            destroyTargetEgl(target)
            return false
        }
        // Encoder surfaces have their own monotonic presentation deadlines.
        // Do not additionally serialize every client's swap on display vsync.
        EGL14.eglSwapInterval(dpy, 0)

        return try {
            val targetW = target.width
            val targetH = target.height
            val turn = CaptureGeometry.compatibilityTurn(sourceWidth, sourceHeight, targetW, targetH, sourceRotation, settings.rotationCompat && !sourceIsVirtual)
            val viewport = CaptureGeometry.orientedFit(sourceWidth, sourceHeight, targetW, targetH, turn)
            val textureCoords = when (turn) { 1 -> clockwiseCoords; 3 -> counterclockwiseCoords; else -> texCoordBuffer }
            // Clear every frame: rotation/resize may expose pixels from an older viewport.
            GLES20.glViewport(0, 0, targetW, targetH)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glViewport(viewport.x, viewport.y, viewport.width, viewport.height)
            GLES20.glUseProgram(programId)

            GLES20.glUniformMatrix4fv(uTextureMatrixHandle, 1, false, texMatrix, 0)

            GLES20.glEnableVertexAttribArray(aPositionHandle)
            GLES20.glVertexAttribPointer(aPositionHandle, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)

            GLES20.glEnableVertexAttribArray(aTexCoordHandle)
            GLES20.glVertexAttribPointer(aTexCoordHandle, 2, GLES20.GL_FLOAT, false, 0, textureCoords)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, captureInput?.texture ?: 0)
            GLES20.glUniform1i(uSamplerHandle, 0)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            GLES20.glDisableVertexAttribArray(aPositionHandle)
            GLES20.glDisableVertexAttribArray(aTexCoordHandle)

            if (settings.remoteCursorOverlay) cursor?.let { point ->
                RemoteCursorGeometry.toTarget(point, sourceWidth, sourceHeight, targetW, targetH, turn)?.let { cursorRenderer.draw(it, targetW, targetH) }
            }
            EGLExt.eglPresentationTimeANDROID(dpy, eglSurf, timestamp)
            val swapOk = EGL14.eglSwapBuffers(dpy, eglSurf)
            if (!swapOk) {
                val err = EGL14.eglGetError()
                SunshineLogManager.log("DISPATCHER_WARN", "eglSwapBuffers failed (EGL error 0x${Integer.toHexString(err)})")
                destroyTargetEgl(target)
            } else {
                target.failureCount = 0
            }
            swapOk
        } catch (_: Throwable) {
            destroyTargetEgl(target)
            false
        }
    }

    private fun destroyTargetEgl(target: ClientTarget) {
        val dpy = eglDisplay ?: return
        // Always rebind context to dummySurface BEFORE destroying any EGLSurface
        // so the destroyed surface is never left bound as the current surface.
        restoreDummySurface()
        val eglSurf = target.eglSurface
        if (eglSurf != null && eglSurf != EGL14.EGL_NO_SURFACE) {
            try {
                EGL14.eglDestroySurface(dpy, eglSurf)
            } catch (_: Throwable) {}
            target.eglSurface = null
        }
    }

    private fun loadShader(type: Int, code: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, code)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw RuntimeException("Shader compilation error: $log")
        }
        return shader
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTextureCoord;
            uniform mat4 uTextureMatrix;
            varying vec2 vTextureCoord;
            void main() {
                gl_Position = aPosition;
                vTextureCoord = (uTextureMatrix * aTextureCoord).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTextureCoord;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTextureCoord);
            }
        """
    }
}
