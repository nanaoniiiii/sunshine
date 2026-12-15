// Adapted from DroidDeck f51233c, GPL-3.0; see project LICENSE.
package com.alkaidlab.sunshine.usb

import android.view.ViewConfiguration

class PointerGestures {
    interface Listener {
        fun onMove(x: Float, y: Float)
        fun onButton(button: Int, pressed: Boolean, x: Float, y: Float)
        fun onWheel(steps: Int)
        fun onLongPress()
        fun onScroll(dx: Float, dy: Float) {}
        fun onScrollEnd() {}
        fun onZoom(steps: Int) {}
        fun onThreeFingerTap(): Boolean = false
    }

    companion object {
        const val BTN_LEFT = 0x110
        const val BTN_RIGHT = 0x111
        const val BTN_MIDDLE = 0x112

        fun slop(context: android.content.Context) = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    }
}
