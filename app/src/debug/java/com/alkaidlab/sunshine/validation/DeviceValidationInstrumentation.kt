package com.alkaidlab.sunshine.validation

import android.app.Activity
import android.app.ActivityManager
import android.app.Instrumentation
import android.content.ComponentName
import android.graphics.PixelFormat
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.Settings
import android.view.Surface
import com.alkaidlab.sunshine.service.SunshineRuntimeManager
import com.alkaidlab.sunshine.service.PrivilegedShell
import com.alkaidlab.sunshine.service.VirtualScreenClient
import com.alkaidlab.sunshine.BuildConfig
import com.alkaidlab.sunshine.api.SunshineApiClient
import com.alkaidlab.sunshine.service.HostIdentityFiles
import com.alkaidlab.sunshine.service.SunshineFrameDispatcher
import com.alkaidlab.sunshine.service.SunshineService
import com.alkaidlab.sunshine.service.BootCaptureBootstrap
import com.alkaidlab.sunshine.service.EncoderCapabilities
import com.alkaidlab.sunshine.service.ServiceStartupSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONArray
import java.nio.file.Files
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/** Explicit opt-in hardware validation; never creates an audio or Moonlight session. */
class DeviceValidationInstrumentation : Instrumentation() {
    private var options = Bundle()
    @Volatile private var lastStage = "initializing"
    private fun stage(name: String) {
        lastStage = name
        sendStatus(1, Bundle().apply { putString("stage", name) })
    }
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        options = arguments ?: Bundle()
        start()
    }
    override fun onStart() {
        val report = JSONObject().put("passed", false).put("buildType", BuildConfig.BUILD_TYPE)
        val result = Bundle()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { sendStatus(-1, Bundle().apply {
                putString("uncaught", "$lastStage / ${thread.name}: ${error.stackTraceToString().take(6000)}")
            }) }
            if (previousHandler != null) previousHandler.uncaughtException(thread, error)
            else android.os.Process.killProcess(android.os.Process.myPid())
        }
        try {
            check(options.getString("permitDisplay") == "true") { "Pass permitDisplay=true to run hardware validation" }
            waitForIdleSync()
            if (Build.VERSION.SDK_INT >= 30) {
                val manager = targetContext.getSystemService(ActivityManager::class.java)
                val exits = JSONArray()
                manager.getHistoricalProcessExitReasons(targetContext.packageName, 0, 6).forEach {
                    exits.put(JSONObject().put("process", it.processName).put("time", it.timestamp)
                        .put("reason", it.reason).put("status", it.status).put("description", it.description))
                }
                sendStatus(1, Bundle().apply { putString("previousExits", exits.toString()) })
            }
            runBlocking {
                when (val operation = options.getString("operation", "display")) {
                    "identity" -> validateHostIdentity(report)
                    "capture-resize" -> validateCaptureResize(report)
                    "capture-recovery" -> validateCaptureRecovery(report)
                    "encoder-geometry" -> validateEncoderGeometry(report)
                    "remote-cursor" -> validateRemoteCursor(report)
                    "management" -> validateManagement(report)
                    "display" -> validateDisplay(report)
                    else -> error("Unknown validation operation: $operation")
                }
            }
            report.put("passed", true)
            result.putString("metrics", report.toString())
            finish(Activity.RESULT_OK, result)
        } catch (error: Throwable) {
            report.put("error", "${error.javaClass.simpleName}: ${error.message}")
            report.put("trace", error.stackTraceToString().take(6000))
            result.putString("metrics", report.toString())
            finish(Activity.RESULT_CANCELED, result)
        } finally { Thread.setDefaultUncaughtExceptionHandler(previousHandler) }
    }

    /** Real EGL/SurfaceTexture/ImageReader pixels; no screen-recording or input permissions needed. */
    private suspend fun validateRemoteCursor(report: JSONObject) {
        val width = 640; val height = 360
        val sizes = listOf(640 to 360, 360 to 640)
        val readers = sizes.map { (w,h) -> ImageReader.newInstance(w,h,PixelFormat.RGBA_8888,3) }
        val dispatcher = SunshineFrameDispatcher()
        val color = Color.rgb(40,120,180)
        data class Whites(val count: Int, val minX: Int, val minY: Int, val maxX: Int, val maxY: Int)
        fun whites(image: Image): Whites {
            val p = image.planes[0]
            var count=0; var minX=image.width; var minY=image.height; var maxX=-1; var maxY=-1
            for(y in 0 until image.height) for(x in 0 until image.width) {
                val i=y*p.rowStride+x*p.pixelStride
                if ((p.buffer.get(i).toInt() and 255) > 235 && (p.buffer.get(i+1).toInt() and 255) > 235 &&
                    (p.buffer.get(i+2).toInt() and 255) > 235) {
                    count++; minX=minOf(minX,x); minY=minOf(minY,y); maxX=maxOf(maxX,x); maxY=maxOf(maxY,y)
                }
            }
            return Whites(count,minX,minY,maxX,maxY)
        }
        suspend fun checkFrame(reader: ImageReader, point: com.alkaidlab.sunshine.service.RemoteCursorGeometry.Point?): Whites =
            withTimeout(5000) {
                while (true) {
                    val image=reader.acquireLatestImage()
                    if (image != null) {
                        val observed=image.use { whites(it) }
                        val expected=point?.let { com.alkaidlab.sunshine.service.RemoteCursorGeometry.toTarget(
                            it,width,height,reader.width,reader.height,0) }
                        val matches=if(expected==null) observed.count==0 else observed.count in 10..500 &&
                            observed.minX >= expected.x-1 && observed.minX <= expected.x+5 &&
                            observed.minY >= expected.y-1 && observed.minY <= expected.y+7 &&
                            observed.maxX <= expected.x+24 && observed.maxY <= expected.y+35
                        if(matches) return@withTimeout observed
                    }
                    delay(20)
                }
                error("unreachable")
            }
        try {
            dispatcher.configure(com.alkaidlab.sunshine.service.StreamingSettings(repeatFrames=false,remoteCursorOverlay=true))
            val source=dispatcher.start(width,height)
            readers.forEach { dispatcher.addSurface(it.surface,it.width,it.height,30) }
            delay(250)
            stage("cursor-static-source-baseline")
            val canvas=source.lockCanvas(null)
            try { canvas.drawColor(color) } finally { source.unlockCanvasAndPost(canvas) }
            readers.forEach { checkFrame(it,null) }
            val moved=JSONArray()
            for(point in listOf(com.alkaidlab.sunshine.service.RemoteCursorGeometry.Point(160f,90f,width,height),
                com.alkaidlab.sunshine.service.RemoteCursorGeometry.Point(480f,270f,width,height))) {
                stage("cursor-only-move-"+point.x)
                dispatcher.updateRemoteCursor(point)
                readers.forEach { reader ->
                    val actual=checkFrame(reader,point)
                    moved.put(JSONObject().put("target","${reader.width}x${reader.height}")
                        .put("x",point.x).put("y",point.y).put("whitePixels",actual.count)
                        .put("minX",actual.minX).put("minY",actual.minY))
                }
            }
            stage("cursor-hide-no-source-redraw")
            dispatcher.updateRemoteCursor(null)
            readers.forEach { checkFrame(it,null) }
            stage("cursor-disabled-no-overlay")
            dispatcher.configure(com.alkaidlab.sunshine.service.StreamingSettings(repeatFrames=false,remoteCursorOverlay=false))
            dispatcher.updateRemoteCursor(com.alkaidlab.sunshine.service.RemoteCursorGeometry.Point(160f,90f,width,height))
            delay(250)
            val c=source.lockCanvas(null); try { c.drawColor(color) } finally { source.unlockCanvasAndPost(c) }
            readers.forEach { checkFrame(it,null) }
            report.put("cursorMoves",moved).put("staticSource",true).put("hideCleared",true).put("disabledHidden",true)
        } finally {
            readers.forEach { dispatcher.removeSurfaceSync(it.surface) }
            dispatcher.stop(); readers.forEach { it.close() }
        }
    }

    private fun validateEncoderGeometry(report: JSONObject) {
        val samples = listOf(1125 to 2436, 1179 to 2557, 1081 to 2401, 2436 to 1125, 3441 to 1441, 1920 to 1080)
        val results = JSONArray()
        for (mime in listOf("video/avc", "video/hevc")) {
            val encoder = EncoderCapabilities.encoders.firstOrNull {
                it.mime == mime && it.hardware && it.maxWidth >= 2400 && it.maxHeight >= 2400
            } ?: continue
            for ((width, height) in samples) {
                stage("${encoder.name} ${width}x$height")
                val candidates = EncoderCapabilities.canvases(encoder.name, mime, width, height, 60).toList().chunked(2)
                val accepted = candidates.firstOrNull { (w, h) ->
                    val format = MediaFormat.createVideoFormat(mime, w, h).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                        setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    }
                    val codec = MediaCodec.createByCodecName(encoder.name)
                    var surface: Surface? = null
                    try {
                        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                        surface = codec.createInputSurface()
                        codec.start()
                        codec.stop()
                        true
                    } catch (_: RuntimeException) { false }
                    finally {
                        surface?.release()
                        codec.release()
                    }
                } ?: error("${encoder.name} rejected the ${width}x$height candidates")
                check((width > height) == (accepted[0] > accepted[1])) { "The encoder canvas was rotated" }
                results.put(JSONObject().put("mime", mime).put("encoder", encoder.name)
                    .put("requested", "${width}x$height").put("accepted", "${accepted[0]}x${accepted[1]}"))
            }
        }
        check(results.length() >= samples.size) { "No qualifying hardware encoder was tested" }
        report.put("geometryResults", results)
    }

    private suspend fun validateCaptureRecovery(report: JSONObject) {
        val context = targetContext.applicationContext
        val runtime = SunshineRuntimeManager.getInstance()
        check(ServiceStartupSettings.read(context).instantConnect) { "The phone's instant connection option must already be enabled" }
        check(BootCaptureBootstrap.authorized(context)) { "The phone must already have a persistent capture grant" }
        stage("start-existing-host-profile")
        runOnMainSync { SunshineService.start(context, automaticCapture = true) }
        withTimeout(25000) {
            runtime.engineReady.first { it }
            while (runtime.getMediaProjection() == null) delay(100)
        }
        check(!runtime.isStreaming.value) { "Disconnect the test stream before validating recovery" }

        stage("expire-only-the-capture-session")
        val original = checkNotNull(runtime.getMediaProjection())
        runOnMainSync { original.stop() }
        withTimeout(5000) { while (runtime.getMediaProjection() != null) delay(100) }
        check(BootCaptureBootstrap.authorized(context)) { "Stopping a capture unexpectedly revoked the app grant" }

        stage("recover-on-the-stream-worker")
        check(runtime.captureRecovery?.ensureForStream() == true) { "The stream request could not acquire fresh capture" }
        check(runtime.getMediaProjection() != null && runtime.getMediaProjection() !== original)
        report.put("captureRecoveredWithoutOpeningSunshine", true)

        stage("replace-an-idle-engine-without-a-device-reboot")
        coroutineScope {
            val waitForLoss = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                withTimeout(12000) { runtime.engineReady.first { !it } }
            }
            runOnMainSync { runtime.triggerAutoRecovery() }
            waitForLoss.await()
        }
        withTimeout(18000) {
            runtime.engineReady.first { it }
            while (runtime.getMediaProjection() == null) delay(100)
        }
        check(BootCaptureBootstrap.authorized(context))
        report.put("idleEngineRebound", true).put("captureReadyAfterEngineRestart", true)
    }

    private suspend fun validateCaptureResize(report: JSONObject) {
        val width = 640
        val height = 360
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        val callbackThread = HandlerThread("SunshineResizeProbe").apply { start() }
        val samples = Samples()
        reader.setOnImageAvailableListener({ source ->
            try { source.acquireLatestImage()?.use { samples.add(it) } }
            catch (error: Exception) { samples.failed(error) }
        }, Handler(callbackThread.looper))
        val dispatcher = SunshineFrameDispatcher()
        suspend fun draw(surface: Surface, expectedWidth: Int, expectedHeight: Int, seed: Int) {
            repeat(12) { frame ->
                val canvas = surface.lockCanvas(null)
                try {
                    check(canvas.width == expectedWidth && canvas.height == expectedHeight) {
                        "Unexpected producer geometry ${canvas.width}x${canvas.height}"
                    }
                    canvas.drawColor(Color.rgb(seed + frame * 5, 15 + frame * 7, 40 + frame * 4))
                } finally { surface.unlockCanvasAndPost(canvas) }
                delay(45)
            }
            check(samples.failure() == null) { samples.failure().orEmpty() }
        }
        try {
            stage("capture-initial-gl-frames")
            val original = dispatcher.start(width, height)
            dispatcher.addSurface(reader.surface, width, height, 30)
            draw(original, width, height, 5)
            val originalFrames = samples.distinct()
            check(originalFrames >= 4) { "The GL target received no changing pixels" }

            stage("resize-live-capture-input")
            val resized = checkNotNull(dispatcher.resizeCaptureSync(height, width)) { "Resize did not return a surface" }
            check(resized !== original && dispatcher.captureSurfaceForSize(height, width) === resized)
            draw(resized, height, width, 150)
            val resizedFrames = samples.distinct() - originalFrames
            check(resizedFrames >= 4 && dispatcher.getActiveTargetCount() == 1) { "Existing GL target stopped receiving frames" }
            check(!original.isValid) { "Replaced producer was not released" }
            report.put("originalDistinctFrames", originalFrames).put("resizedDistinctFrames", resizedFrames)
                .put("originalWidth", width).put("originalHeight", height)
                .put("resizedWidth", height).put("resizedHeight", width)
                .put("sameGlTarget", true)
        } finally {
            dispatcher.removeSurfaceSync(reader.surface)
            dispatcher.stop()
            reader.setOnImageAvailableListener(null, null)
            callbackThread.quitSafely()
            callbackThread.join(1500)
            reader.close()
        }
    }

    private fun validateHostIdentity(report: JSONObject) {
        stage("generate-isolated-host-identities")
        val root = Files.createTempDirectory(targetContext.cacheDir.toPath(), "identity-validation-").toFile()
        try {
            val factory = CertificateFactory.getInstance("X.509")
            val identities = (1..2).map { number ->
                val directory = java.io.File(root, "host-$number").apply { check(mkdir()) }
                val identity = HostIdentityFiles.prepare(directory)
                check(HostIdentityFiles.prepare(directory) { _, _ -> error("Unexpected identity rotation") } == identity)
                val certificate = identity.certificate.inputStream().use { factory.generateCertificate(it) as X509Certificate }
                certificate.verify(certificate.publicKey)
                val pem = identity.privateKey.readText()
                    .removePrefix("-----BEGIN PRIVATE KEY-----")
                    .trim().removeSuffix("-----END PRIVATE KEY-----")
                val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(pem)))
                val message = "Sunshine host identity validation".toByteArray()
                val signature = Signature.getInstance("SHA256withRSA")
                signature.initSign(key)
                signature.update(message)
                val signed = signature.sign()
                signature.initVerify(certificate)
                signature.update(message)
                check(signature.verify(signed)) { "Certificate and private key do not match" }
                certificate
            }
            check(!identities[0].publicKey.encoded.contentEquals(identities[1].publicKey.encoded)) { "New hosts share a key" }
            val fingerprints = identities.map {
                MessageDigest.getInstance("SHA-256").digest(it.encoded).joinToString("") { byte -> "%02x".format(byte) }
            }
            check(fingerprints.distinct().size == 2) { "New hosts share a certificate" }
            report.put("distinctPublicIdentities", true).put("matchedKeyPairs", identities.size)
            report.put("certificateSha256", JSONArray(fingerprints))
        } finally {
            check(root.deleteRecursively()) { "Could not remove validation credentials" }
        }
    }

    private suspend fun validateManagement(report: JSONObject) {
        check(!SunshineRuntimeManager.getInstance().diagnostics().audio.capturing) { "Audio must remain idle" }
        stage("start-management")
        SunshineService.start(targetContext.applicationContext)
        val deadline = SystemClock.elapsedRealtime() + 15000
        var accepted = false
        while (SystemClock.elapsedRealtime() < deadline && !accepted) {
            try {
                val request = okhttp3.Request.Builder().url("http://127.0.0.1:47990/api/update-status").build()
                SunshineApiClient.okHttpClient.newCall(request).execute().use {
                    accepted = it.code == 200 && JSONObject(it.body!!.string()).getInt("installedCode") == BuildConfig.VERSION_CODE
                }
            } catch (_: Exception) {}
            if (!accepted) delay(200)
        }
        check(accepted) { "App control client could not access its authenticated API" }
        report.put("appRequestStatus", 200)
        stage("check-management-boundary")
        val request = okhttp3.Request.Builder().url("http://127.0.0.1:47990/api/update-status").build()
        val plain = okhttp3.OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build()
        plain.newCall(request).execute().use {
            check(it.code == 401) { "Unauthenticated management request was accepted" }
            report.put("unauthenticatedStatus", it.code)
        }
        val address = SunshineService.currentIp
        if (address != "127.0.0.1") {
            var exposed = false
            try {
                java.net.Socket().use { it.connect(java.net.InetSocketAddress(address, 47990), 1500); exposed = true }
            } catch (_: java.io.IOException) {}
            check(!exposed) { "Management API is reachable through the LAN interface" }
            report.put("lanManagementExposed", false)
        }
        val audioCapturing = SunshineRuntimeManager.getInstance().diagnostics().audio.capturing
        check(!audioCapturing) { "Audio must remain idle" }
        report.put("audioCapturingAfter", audioCapturing)
    }

    private suspend fun validateDisplay(report: JSONObject) {
        val app = targetContext.applicationContext
        val runtime = SunshineRuntimeManager.getInstance()
        check(runtime.getActiveSessions().isEmpty()) { "An existing stream must not be interrupted" }
        check(!runtime.virtualScreenState.value.active) { "An existing virtual display must not be replaced" }
        // The manager delivers its Binder asynchronously after a process restart.
        val backendDeadline = SystemClock.elapsedRealtime() + 10000
        while (!PrivilegedShell.available() && SystemClock.elapsedRealtime() < backendDeadline) delay(200)
        report.put("privilegedBackendReady", PrivilegedShell.available())
        val displays = app.getSystemService(DisplayManager::class.java)
        val originalIds = displays.displays.map { it.displayId }.toSet()
        val desktopBefore = Settings.Global.getString(app.contentResolver, "force_desktop_mode_on_external_displays")
        val losses = AtomicInteger()
        val client = VirtualScreenClient(app) { losses.incrementAndGet() }
        val width = 1280
        val height = 720
        val callbackThread = HandlerThread("SunshineDisplayProbe").apply { start() }
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        val samples = Samples()
        reader.setOnImageAvailableListener({ source ->
            try { source.acquireLatestImage()?.use { samples.add(it) } }
            catch (error: Exception) { samples.failed(error) }
        }, Handler(callbackThread.looper))
        try {
            stage("connect")
            val connectedAt = SystemClock.elapsedRealtime()
            val connections = coroutineScope {
                val first = async(Dispatchers.Default) { client.connect() }
                val second = async(Dispatchers.Default) { client.connect() }
                first.await() to second.await()
            }
            check(connections.first === connections.second) { "Concurrent callers did not share one connection" }
            report.put("sharedConnection", true).put("bindingMs", SystemClock.elapsedRealtime() - connectedAt)
            stage("connected")
            report.put("connectedPeer", JSONObject(client.snapshot()))
            val systemDesktop = options.getString("desktop") == "system"
            stage("create-display")
            val id = client.create(width, height, 240, reader.surface, "desktop", 60, systemDesktop, false)
            check(id > 0 && id !in originalIds) { "Expected a newly owned secondary display, got $id" }
            report.put("createdDisplayId", id).put("snapshot", JSONObject(client.snapshot()))
            stage("launch-pattern")
            val component = ComponentName(context.packageName, DisplayProbeActivity::class.java.name)
            DisplayProbeActivity.lastDisplayId = -1
            check(client.launch(component.flattenToString())) { "Could not launch the silent pattern on the selected display" }
            val deadline = SystemClock.elapsedRealtime() + 10000
            while (SystemClock.elapsedRealtime() < deadline && (samples.distinct() < 4 || DisplayProbeActivity.lastDisplayId != id)) delay(100)
            check(DisplayProbeActivity.lastDisplayId == id) { "Pattern activity did not run on the selected display" }
            check(samples.failure() == null) { samples.failure().orEmpty() }
            check(samples.distinct() >= 4) { "No changing pixels received from the selected display" }
            delay(1000)
            report.put("receivedFrames", samples.frames()).put("distinctFrames", samples.distinct())
            report.put("activityDisplayId", DisplayProbeActivity.lastDisplayId).put("activityDrawnFrames", DisplayProbeActivity.drawnFrames.get())
            report.put("imageWidth", width).put("imageHeight", height)
            stage("pixels-received")
            check(losses.get() == 0) { "Display service disconnected during validation" }
        } finally {
            stage("release-display")
            client.release()
            reader.setOnImageAvailableListener(null, null)
            callbackThread.quitSafely()
            callbackThread.join(1500)
            reader.close()
            stage("resources-released")
        }
        val cleanupDeadline = SystemClock.elapsedRealtime() + 5000
        while (displays.displays.map { it.displayId }.toSet() != originalIds && SystemClock.elapsedRealtime() < cleanupDeadline) delay(100)
        check(displays.displays.map { it.displayId }.toSet() == originalIds) { "Created display was not released" }
        check(Settings.Global.getString(app.contentResolver, "force_desktop_mode_on_external_displays") == desktopBefore) { "Desktop policy was not restored" }
        report.put("displayReleased", true).put("desktopSettingRestored", true)
    }

    private class Samples {
        private var count = 0
        private var error: String? = null
        private val signatures = mutableSetOf<Long>()
        @Synchronized fun add(image: Image) {
            val plane = image.planes.first()
            val bytes = plane.buffer
            var signature = 1L
            for (row in 1..4) for (column in 1..4) {
                val offset = (image.height * row / 5) * plane.rowStride + (image.width * column / 5) * plane.pixelStride
                for (channel in 0..2) signature = signature * 131 + (bytes.get(offset + channel).toInt() and 255)
            }
            count++
            signatures += signature
        }
        @Synchronized fun frames() = count
        @Synchronized fun distinct() = signatures.size
        @Synchronized fun failed(value: Exception) { error = "${value.javaClass.simpleName}: ${value.message}" }
        @Synchronized fun failure() = error
    }
}
