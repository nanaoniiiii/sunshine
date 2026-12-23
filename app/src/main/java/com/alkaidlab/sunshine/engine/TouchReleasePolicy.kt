package com.alkaidlab.sunshine.engine

import kotlin.math.hypot

/** Release can carry the original position on some touch-to-mouse clients.
 * Keep the last valid drag point for that discontinuity rather than creating a
 * reverse fling. Normal final coordinates and multi-touch are not changed. */
internal object TouchReleasePolicy {
    data class Point(val x: Float, val y: Float)
    fun resolve(start: Point, last: Point, end: Point?, width: Int, height: Int,
                moves: Int, singlePointer: Boolean): Point {
        if (end == null || !end.x.isFinite() || !end.y.isFinite()) return last
        if (!singlePointer || moves < 2) return end
        val diagonal = hypot(width.toFloat(), height.toFloat()).coerceAtLeast(1f)
        fun distance(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
        val travelled = distance(start, last)
        val returnedToStart = distance(start, end) <= maxOf(8f, diagonal * .008f)
        val discontinuity = distance(last, end) >= maxOf(38f, diagonal * .045f)
        return if (travelled >= maxOf(45f, diagonal * .05f) && returnedToStart && discontinuity) last else end
    }
}
