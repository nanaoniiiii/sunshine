package com.alkaidlab.sunshine.engine

import kotlin.math.hypot

/** Android UP terminates an existing contact, not a new movement. Some
 * Moonlight clients send a discontinuous terminal coordinate (including 0,0).
 * Keep the last valid motion point when the terminal sample jumps, while still
 * accepting a nearby final coordinate from a normal client. */
internal object TouchReleasePolicy {
    data class Point(val x: Float, val y: Float)
    fun resolve(last: Point, end: Point?, width: Int, height: Int): Point {
        if (end == null || !end.x.isFinite() || !end.y.isFinite()) return last
        val tolerance = (hypot(width.toFloat(), height.toFloat()) * .01f).coerceIn(12f, 40f)
        return if (hypot(end.x - last.x, end.y - last.y) > tolerance) last else end
    }
}
