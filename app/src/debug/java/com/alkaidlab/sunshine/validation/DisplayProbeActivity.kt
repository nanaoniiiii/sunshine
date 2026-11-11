package com.alkaidlab.sunshine.validation

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.View
import android.view.WindowManager

/** Debug APK only: silent, changing pixels with no launcher entry or device permissions. */
class DisplayProbeActivity : Activity() {
    companion object {
        @Volatile var lastDisplayId = -1
        val drawnFrames = java.util.concurrent.atomic.AtomicInteger()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        val currentDisplay = windowManager.defaultDisplay.displayId
        lastDisplayId = currentDisplay
        drawnFrames.set(0)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(Pattern(this))
    }
    private class Pattern(context: Context) : View(context) {
        private var frame = 0
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 32f }
        override fun onDraw(canvas: Canvas) {
            ++frame
            drawnFrames.incrementAndGet()
            canvas.drawColor(Color.rgb(frame % 251, frame * 3 % 251, frame * 7 % 251))
            canvas.drawText("Silent display probe $frame", 24f, 50f, paint)
            postInvalidateOnAnimation()
        }
    }
}
