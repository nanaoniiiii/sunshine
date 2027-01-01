package com.alkaidlab.sunshine.engine

import android.content.Context
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import com.alkaidlab.sunshine.service.CaptureGeometry
import com.alkaidlab.sunshine.service.SunshineRuntimeManager

/** Android events are delivered by the host's existing Shizuku input service. */
object InputBroker {
    @JvmStatic fun controllerState(id: Int, buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float) {
        try { com.alkaidlab.sunshine.service.SunshineEngineBridge.host?.controllerState(id, buttons, lx, ly, rx, ry, lt, rt) } catch (_: android.os.RemoteException) {}
    }
    @JvmStatic fun controllerRemoved(id: Int) {
        try { com.alkaidlab.sunshine.service.SunshineEngineBridge.host?.controllerRemoved(id) } catch (_: android.os.RemoteException) {}
    }
    private var context: Context? = null
    private var captureWidth = 1
    private var captureHeight = 1
    private var inputWidth = 1
    private var inputHeight = 1
    private var clientWidth = 1
    private var clientHeight = 1
    private var rotationCompat = false
    private var displayRotation = 0
    private var sourceDisplayId = 0
    private val geometryCache = InputGeometryCache()
    private val displayMetrics = DisplayMetrics()
    private var displayManager: android.hardware.display.DisplayManager? = null
    private val displayListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = invalidateGeometry(id)
        override fun onDisplayChanged(id: Int) = invalidateGeometry(id)
        override fun onDisplayRemoved(id: Int) = invalidateGeometry(id)
    }
    @Synchronized private fun invalidateGeometry(id: Int) { geometryCache.displayChanged(id) }
    @JvmStatic @Synchronized fun setSourceDisplay(id: Int, width: Int, height: Int) {
        if (sourceDisplayId != id || captureWidth != width || captureHeight != height) reset()
        sourceDisplayId = id
        geometryCache.sourceChanged(id)
        setCaptureDimensions(width, height)
        inputWidth = width
        inputHeight = height
    }
    @JvmStatic @Synchronized fun setRotationCompatibility(enabled: Boolean) { rotationCompat = enabled }
    private var mouseX = 0f
    private var mouseY = 0f
    private var downTime = 0L
    private var modifiers = 0
    private data class Finger(val androidId: Int, var x: Float, var y: Float, var pressure: Float,
        val startX: Float = x, val startY: Float = y, var moves: Int = 0)
    private var touchDiagnostics = 0
    private val fingers = linkedMapOf<Long, Finger>()
    private val touchStaging = TouchEventStaging()

    @JvmStatic @Synchronized fun setContext(value: Context) {
        val app = value.applicationContext
        if (context !== app || displayManager == null) {
            displayManager?.unregisterDisplayListener(displayListener)
            context = app
            displayManager = app.getSystemService(android.hardware.display.DisplayManager::class.java)
            displayManager?.registerDisplayListener(displayListener, android.os.Handler(android.os.Looper.getMainLooper()))
        }
        updateDisplayDimensions()
    }
    @JvmStatic @Synchronized fun setCaptureDimensions(width: Int, height: Int) {
        if (width > 0 && height > 0) { captureWidth = width; captureHeight = height }
    }
    @JvmStatic @Synchronized fun setActiveClientDimensions(width: Int, height: Int) {
        if (width > 0 && height > 0) { clientWidth = width; clientHeight = height }
    }
    @JvmStatic @Synchronized fun updateDisplayDimensions() {
        geometryCache.sourceChanged(sourceDisplayId)
        ensureDisplayDimensions()
    }
    private fun ensureDisplayDimensions() = geometryCache.refresh { readDisplayDimensions() }
    private fun readDisplayDimensions() {
        val display = displayManager?.getDisplay(sourceDisplayId)
        if (display != null) {
            val metrics = displayMetrics
            @Suppress("DEPRECATION") display.getRealMetrics(metrics)
            displayRotation = display.rotation
            inputWidth = metrics.widthPixels
            inputHeight = metrics.heightPixels
            // A DeX mirror can fit a landscape system display inside a portrait capture surface.
            if (sourceDisplayId == 0) setCaptureDimensions(inputWidth, inputHeight)
            return
        }
        // Never substitute primary-screen metrics for a missing secondary display.
        if (sourceDisplayId != 0) return
        val wm = context?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        @Suppress("DEPRECATION")
        displayRotation = wm.defaultDisplay.rotation
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            setCaptureDimensions(bounds.width(), bounds.height())
            inputWidth = captureWidth; inputHeight = captureHeight
            return
        }
        val metrics = displayMetrics
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(metrics)
        setCaptureDimensions(metrics.widthPixels, metrics.heightPixels)
        inputWidth = captureWidth; inputHeight = captureHeight
    }
    private fun position(x: Float, y: Float, width: Int, height: Int): Pair<Float, Float> {
        ensureDisplayDimensions()
        return CaptureGeometry.mapCapturedPosition(x, y, inputWidth, inputHeight, captureWidth, captureHeight,
            width.coerceAtLeast(1), height.coerceAtLeast(1),
            CaptureGeometry.compatibilityTurn(captureWidth, captureHeight, width, height, displayRotation, rotationCompat))
    }
    @Volatile private var cursorEnabled = false
    @JvmStatic @Synchronized fun setRemoteCursorEnabled(enabled: Boolean) {
        if (!enabled && cursorEnabled) publishCursor(false)
        cursorEnabled = enabled
    }
    private fun publishCursor(visible: Boolean) {
        if (!cursorEnabled) return
        val point = if (visible) {
            val mapped = position(mouseX, mouseY, clientWidth, clientHeight)
            com.alkaidlab.sunshine.service.RemoteCursorGeometry.fromDisplay(mapped.first, mapped.second, inputWidth, inputHeight, captureWidth, captureHeight)
        } else null
        SunshineRuntimeManager.getInstance().updateRemoteCursor(sourceDisplayId, captureWidth, captureHeight,
            point?.x ?: 0f, point?.y ?: 0f, point != null)
    }
    private fun emit(action: Int, changed: Long? = null) {
        if (fingers.isEmpty()) return
        touchStaging.begin()
        var changedIndex = 0
        for ((id, finger) in fingers) {
            if (id == changed) changedIndex = touchStaging.count
            touchStaging.append(finger.androidId, finger.x, finger.y, finger.pressure)
        }
        val encoded = action or (if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)
            changedIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT else 0)
        val event = touchStaging.obtain(downTime, SystemClock.uptimeMillis(), encoded)
        try { SunshineRuntimeManager.getInstance().injectMotionEvent(event) } finally { event.recycle() }
    }
    @JvmStatic @Synchronized fun nativeTouch(type: Int, id: Long, x: Float, y: Float, pressure: Float, width: Int, height: Int) {
        // CANCEL packets need not carry coordinates; UP must always release even
        // if its coordinates or pressure are malformed.
        if (type == 7) { clearClient(id ushr 32); return }
        if (type == 4) { if (id in fingers) { emit(if (fingers.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, id); fingers.remove(id) }; return }
        val valid = x.isFinite() && y.isFinite() && width > 0 && height > 0
        if (type == 2) {
            fingers[id]?.let { finger ->
                val end = if (valid) position(x * width, y * height, width, height).let { TouchReleasePolicy.Point(it.first, it.second) } else null
                val start = TouchReleasePolicy.Point(finger.startX, finger.startY)
                val last = TouchReleasePolicy.Point(finger.x, finger.y)
                val chosen = TouchReleasePolicy.resolve(last, end, inputWidth, inputHeight)
                if (com.alkaidlab.sunshine.BuildConfig.VERSION_NAME.contains("controller-display-test") && finger.moves > 0 && touchDiagnostics++ < 40) {
                    android.util.Log.d("SunshineTouch", "${if (id == -1L) "mouse" else "direct"} moves=${finger.moves} dragDy=${(last.y-start.y).toInt()} releaseDy=${end?.let { (it.y-last.y).toInt() }} corrected=${chosen!=end} display=$sourceDisplayId")
                }
                finger.x = chosen.x; finger.y = chosen.y
                if (pressure.isFinite()) finger.pressure = pressure
                emit(if (fingers.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, id)
                fingers.remove(id)
            }
            return
        }
        if (!valid || !pressure.isFinite()) return
        if (type == 1 && id != -1L) publishCursor(false)
        val (px, py) = position(x * width, y * height, width, height)
        when (type) {
            1 -> {
                if (id in fingers || fingers.size >= 32) return
                if (fingers.isEmpty()) downTime = SystemClock.uptimeMillis()
                var occupied = 0
                for (finger in fingers.values) occupied = occupied or (1 shl finger.androidId)
                fingers[id] = Finger(Integer.numberOfTrailingZeros(occupied.inv()), px, py, pressure)
                emit(if (fingers.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN, id)
            }
            3 -> { fingers[id]?.let { it.x = px; it.y = py; it.pressure = pressure; it.moves++; emit(MotionEvent.ACTION_MOVE) } }
        }
    }
    @JvmStatic @Synchronized fun reset() { if (fingers.isNotEmpty()) emit(MotionEvent.ACTION_CANCEL); fingers.clear(); publishCursor(false) }
    @JvmStatic @Synchronized fun clearClient(client: Long) {
        val owned = fingers.keys.filter { it >= 0 && (it ushr 32) == client }
        owned.forEach { id -> emit(if (fingers.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, id); fingers.remove(id) }
    }
    @JvmStatic @Synchronized fun absoluteMouse(x: Float, y: Float, width: Int, height: Int) {
        if (!x.isFinite() || !y.isFinite() || width <= 0 || height <= 0) return
        setActiveClientDimensions(width, height)
        mouseX = x.coerceIn(0f, width.toFloat()); mouseY = y.coerceIn(0f, height.toFloat())
        publishCursor(true)
        fingers[-1L]?.let { val p = position(x, y, width, height); it.x = p.first; it.y = p.second; it.moves++; emit(MotionEvent.ACTION_MOVE) }
    }
    @JvmStatic @Synchronized fun relativeMouse(x: Int, y: Int) {
        absoluteMouse((mouseX + x).coerceIn(0f, clientWidth.toFloat()), (mouseY + y).coerceIn(0f, clientHeight.toFloat()), clientWidth, clientHeight)
    }
    @JvmStatic @Synchronized fun mouseButton(button: Int, down: Int) {
        if (down !in 0..1 || (button != 1 && button != 3)) return
        publishCursor(true)
        if (button == 1) nativeTouch(if (down == 1) 1 else 2, -1L, mouseX / clientWidth, mouseY / clientHeight, 1f, clientWidth, clientHeight)
        else if (button == 3) SunshineRuntimeManager.getInstance().handleKeyboardEvent(KeyEvent.KEYCODE_BACK, down == 1, 0)
    }
    @JvmStatic @Synchronized fun scroll(horizontal: Int, vertical: Int) {
        publishCursor(true)
        val point = position(mouseX, mouseY, clientWidth, clientHeight)
        // Scroll axes require the pointer-coordinate constructor.
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = point.first; y = point.second; setAxisValue(MotionEvent.AXIS_HSCROLL, horizontal / 120f); setAxisValue(MotionEvent.AXIS_VSCROLL, vertical / 120f) })
        val wheel = MotionEvent.obtain(0, SystemClock.uptimeMillis(), MotionEvent.ACTION_SCROLL, 1, props, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_MOUSE, 0)
        try { SunshineRuntimeManager.getInstance().injectMotionEvent(wheel) } finally { wheel.recycle() }
    }
    @JvmStatic @Synchronized fun virtualKey(code: Int, down: Boolean, flags: Int) {
        val androidCode = when (code) {
            in 0x41..0x5a -> KeyEvent.KEYCODE_A + code - 0x41
            in 0x30..0x39 -> KeyEvent.KEYCODE_0 + code - 0x30
            in 0x60..0x69 -> KeyEvent.KEYCODE_0 + code - 0x60
            in 0x70..0x7b -> KeyEvent.KEYCODE_F1 + code - 0x70
            0x5b, 0x5c -> KeyEvent.KEYCODE_HOME; 8 -> KeyEvent.KEYCODE_DEL; 9 -> KeyEvent.KEYCODE_TAB; 13 -> KeyEvent.KEYCODE_ENTER
            27 -> KeyEvent.KEYCODE_ESCAPE; 32 -> KeyEvent.KEYCODE_SPACE
            37 -> KeyEvent.KEYCODE_DPAD_LEFT; 38 -> KeyEvent.KEYCODE_DPAD_UP; 39 -> KeyEvent.KEYCODE_DPAD_RIGHT; 40 -> KeyEvent.KEYCODE_DPAD_DOWN
            33 -> KeyEvent.KEYCODE_PAGE_UP; 34 -> KeyEvent.KEYCODE_PAGE_DOWN; 35 -> KeyEvent.KEYCODE_MOVE_END; 36 -> KeyEvent.KEYCODE_MOVE_HOME
            45 -> KeyEvent.KEYCODE_INSERT; 46 -> KeyEvent.KEYCODE_FORWARD_DEL
            16, 0xa0 -> KeyEvent.KEYCODE_SHIFT_LEFT; 0xa1 -> KeyEvent.KEYCODE_SHIFT_RIGHT
            17, 0xa2 -> KeyEvent.KEYCODE_CTRL_LEFT; 0xa3 -> KeyEvent.KEYCODE_CTRL_RIGHT
            18, 0xa4 -> KeyEvent.KEYCODE_ALT_LEFT; 0xa5 -> KeyEvent.KEYCODE_ALT_RIGHT
            0xba -> KeyEvent.KEYCODE_SEMICOLON; 0xbb -> KeyEvent.KEYCODE_EQUALS; 0xbc -> KeyEvent.KEYCODE_COMMA
            0xbd -> KeyEvent.KEYCODE_MINUS; 0xbe -> KeyEvent.KEYCODE_PERIOD; 0xbf -> KeyEvent.KEYCODE_SLASH
            0xc0 -> KeyEvent.KEYCODE_GRAVE; 0xdb -> KeyEvent.KEYCODE_LEFT_BRACKET; 0xdc -> KeyEvent.KEYCODE_BACKSLASH
            0xdd -> KeyEvent.KEYCODE_RIGHT_BRACKET; 0xde -> KeyEvent.KEYCODE_APOSTROPHE
            else -> return
        }
        val mask = when (androidCode) {
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> KeyEvent.META_SHIFT_ON
            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> KeyEvent.META_CTRL_ON
            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> KeyEvent.META_ALT_ON
            else -> 0
        }
        modifiers = if (down) modifiers or mask else modifiers and mask.inv()
        SunshineRuntimeManager.getInstance().handleKeyboardEvent(androidCode, down, modifiers)
    }
    @JvmStatic fun text(value: String) {
        if (value.isEmpty() || value.toByteArray(Charsets.UTF_8).size > com.alkaidlab.sunshine.usb.UsbTextPolicy.LIMIT) return
        // Keep entire text packets in order in the host process, including
        // clipboard-backed CJK followed by ordinary ASCII.
        if (com.alkaidlab.sunshine.service.SunshineEngineBridge.injectText(value)) return
        val events = runCatching { KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(value.toCharArray()) }.getOrNull()
        if (events == null) {
            SunshineRuntimeManager.getInstance().handleRemoteText(value)
            return
        }
        events.forEach { SunshineRuntimeManager.getInstance().handleKeyboardEvent(it.keyCode, it.action == KeyEvent.ACTION_DOWN, it.metaState) }
    }
    @JvmStatic fun handleTouchPacket(action: Int, flags: Int, id: Long, x: Float, y: Float, pressure: Float, area: Float, rotation: Float) {
        nativeTouch(action, id, x, y, pressure, clientWidth, clientHeight)
    }
    @JvmStatic fun handleAbsMouseMovePacket(x: Float, y: Float, width: Float, height: Float) { absoluteMouse(x, y, width.toInt(), height.toInt()) }
    @JvmStatic fun handleLeftMouseButton(release: Boolean) { mouseButton(1, if (release) 0 else 1) }
}
