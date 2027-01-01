package com.alkaidlab.sunshine.service

/** Top-origin capture pixels. The same display fit and encoder turn as InputBroker. */
internal object RemoteCursorGeometry {
    data class Point(val x: Float, val y: Float, val width: Int, val height: Int)
    data class Target(val x: Float, val y: Float, val viewport: CaptureGeometry.Viewport)

    fun fromDisplay(x: Float, y: Float, displayWidth: Int, displayHeight: Int,
                    captureWidth: Int, captureHeight: Int): Point? {
        if (!x.isFinite() || !y.isFinite() || minOf(displayWidth, displayHeight, captureWidth, captureHeight) <= 0) return null
        val fit = CaptureGeometry.fit(displayWidth, displayHeight, captureWidth, captureHeight)
        return Point(fit.x + x.coerceIn(0f, (displayWidth - 1).toFloat()) / displayWidth * fit.width,
            fit.y + y.coerceIn(0f, (displayHeight - 1).toFloat()) / displayHeight * fit.height, captureWidth, captureHeight)
    }

    fun toTarget(point: Point, sourceWidth: Int, sourceHeight: Int, targetWidth: Int,
                 targetHeight: Int, turn: Int): Target? {
        if (sourceWidth != point.width || sourceHeight != point.height ||
            minOf(sourceWidth, sourceHeight, targetWidth, targetHeight) <= 0 ||
            !point.x.isFinite() || !point.y.isFinite()) return null
        val viewport = CaptureGeometry.orientedFit(sourceWidth, sourceHeight, targetWidth, targetHeight, turn)
        val x = (point.x / sourceWidth).coerceIn(0f, 1f)
        val y = (point.y / sourceHeight).coerceIn(0f, 1f)
        val (u, v) = when (turn) {
            1 -> (1f - y) to x
            3 -> y to (1f - x)
            else -> x to y
        }
        return Target(viewport.x + u * viewport.width, targetHeight - viewport.y - viewport.height + v * viewport.height, viewport)
    }
}
