package com.alkaidlab.sunshine.ui.components

import com.alkaidlab.sunshine.i18n.tr
import android.content.Context
import android.hardware.usb.UsbManager
import android.graphics.RectF
import android.view.KeyEvent
import android.view.InputDevice
import com.alkaidlab.sunshine.usb.UsbInputPolicy
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.alkaidlab.sunshine.engine.InputBroker
import com.alkaidlab.sunshine.service.SunshineRuntimeManager
import com.alkaidlab.sunshine.service.UsbDapProbe
import com.alkaidlab.sunshine.usb.UsbAndroidKeys
import com.alkaidlab.sunshine.usb.PointerGestures
import com.alkaidlab.sunshine.usb.TouchpadGestures

/** Focused control surface; never captures keys in a different application. */
@Composable
internal fun UsbHostControls() {
    Text(tr("点击触摸板获取焦点，可控制已开启的 Sunshine 第二屏", "Tap the touchpad to focus it and control the active Sunshine second screen."))
    AndroidView(factory = ::HostControlView, onRelease = { it.clearInput() },
        modifier = Modifier.fillMaxWidth().height(160.dp))
}

private class HostControlView(context: Context) : View(context) {
    private val runtime = SunshineRuntimeManager.getInstance()
    private val usb = UsbDapProbe.manager(context)
    private val pressed = mutableMapOf<Pair<Int, Int>, Int>()
    private var drag = false
    private var rightDown = false
    private var lastX = 0f
    private var lastY = 0f
    private var lastMousePosition: Pair<Float, Float>? = null
    private val gesture = TouchpadGestures(PointerGestures.slop(context), object : PointerGestures.Listener {
        override fun onMove(x: Float, y: Float) {
            if (canRoute()) InputBroker.relativeMouse((x - lastX).toInt(), (y - lastY).toInt())
            lastX = x; lastY = y
        }
        override fun onButton(button: Int, pressed: Boolean, x: Float, y: Float) {
            if (!canRoute()) return
            when (button) {
                PointerGestures.BTN_LEFT -> { drag = pressed; InputBroker.mouseButton(1, if (pressed) 1 else 0) }
                PointerGestures.BTN_RIGHT -> InputBroker.mouseButton(3, if (pressed) 1 else 0)
            }
        }
        override fun onWheel(steps: Int) { if (canRoute()) InputBroker.scroll(0, steps * 120) }
        override fun onLongPress() {}
    })

    init {
        isFocusableInTouchMode = true
        setBackgroundColor(0xff30445a.toInt())
        contentDescription = "Sunshine second-screen touchpad"
    }

    private fun canRoute(): Boolean = UsbInputPolicy.mayRoute(
        com.alkaidlab.sunshine.usb.UsbManagementConsent.isEnabled(context),
        isShown && hasWindowFocus(), display?.displayId ?: -1, runtime.sourceDisplayId
    )

    private fun approvedDevice(device: InputDevice?): Boolean {
        if (device == null || !device.isExternal || device.isVirtual) return false
        val attached = usb?.deviceList?.values?.map { it.vendorId to it.productId }?.toSet().orEmpty()
        return UsbInputPolicy.mayForwardDevice(device.isExternal, device.isVirtual, device.vendorId, device.productId, attached)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        gesture.bounds = RectF(-1_000_000f, -1_000_000f, 1_000_000f, 1_000_000f)
        super.onSizeChanged(w, h, oldw, oldh)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!canRoute()) return super.onTouchEvent(event)
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) requestFocus()
        return gesture.onTouch(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!canRoute() || !hasFocus() || !approvedDevice(event.device) ||
            event.action !in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP))
            return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN
        val identity = event.deviceId to (event.scanCode.takeIf { it != 0 } ?: -event.keyCode)
        val initial = pressed[identity]
        val mapped = initial ?: UsbAndroidKeys.resolve(event.keyCode, event.scanCode,
            event.unicodeChar, KeyEvent.getMaxKeyCode()) ?: return super.dispatchKeyEvent(event)
        if (down) pressed[identity] = mapped else pressed.remove(identity)
        runtime.handleKeyboardEvent(mapped, down, KeyEvent.normalizeMetaState(event.metaState))
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (!canRoute() || !hasFocus() || !approvedDevice(event.device) ||
            !event.isFromSource(InputDevice.SOURCE_MOUSE))
            return super.onGenericMotionEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_SCROLL -> InputBroker.scroll(
                (120 * event.getAxisValue(MotionEvent.AXIS_HSCROLL)).toInt(),
                (120 * event.getAxisValue(MotionEvent.AXIS_VSCROLL)).toInt()
            )
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE -> {
                val dx = event.getAxisValue(MotionEvent.AXIS_RELATIVE_X)
                val dy = event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
                if (dx != 0f || dy != 0f) InputBroker.relativeMouse(dx.toInt(), dy.toInt())
                else lastMousePosition?.let { (x, y) ->
                    InputBroker.relativeMouse((event.x - x).toInt(), (event.y - y).toInt())
                }
                lastMousePosition = event.x to event.y
            }
            MotionEvent.ACTION_HOVER_ENTER -> lastMousePosition = event.x to event.y
            MotionEvent.ACTION_HOVER_EXIT -> lastMousePosition = null
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                val down = event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS
                when (event.actionButton) {
                    MotionEvent.BUTTON_PRIMARY -> { drag = down; InputBroker.mouseButton(1, if (down) 1 else 0) }
                    MotionEvent.BUTTON_SECONDARY -> { rightDown = down; InputBroker.mouseButton(3, if (down) 1 else 0) }
                    else -> return super.onGenericMotionEvent(event)
                }
            }
            else -> return super.onGenericMotionEvent(event)
        }
        return true
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previous: android.graphics.Rect?) {
        if (!gainFocus) clearInput()
        super.onFocusChanged(gainFocus, direction, previous)
    }

    fun clearInput() {
        gesture.cancel()
        lastMousePosition = null
        if (drag) { InputBroker.mouseButton(1, 0); drag = false }
        if (rightDown) { InputBroker.mouseButton(3, 0); rightDown = false }
        for (key in pressed.values.toSet()) runtime.handleKeyboardEvent(key, false, 0)
        pressed.clear()
    }
}
