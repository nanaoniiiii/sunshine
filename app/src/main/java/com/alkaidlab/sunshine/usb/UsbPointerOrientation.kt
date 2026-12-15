package com.alkaidlab.sunshine.usb

import kotlin.math.hypot

/** Pogo touchpad report coordinates are in the tablet's natural orientation. */
internal object UsbPointerOrientation {
    fun delta(x: Float, y: Float, rotation: Int): Pair<Float, Float> = when (rotation and 3) {
        1 -> y to -x
        2 -> -x to -y
        3 -> -y to x
        else -> x to y
    }
}

/** A Linux Type-B multitouch report becomes a *relative* mouse without exposing raw touch coordinates. */
internal class PogoPointer {
    data class Frame(val dx: Int = 0, val dy: Int = 0, val wheel: Int = 0, val hwheel: Int = 0, val tap: Int = 0)
    private data class Contact(val tracking: Int, var x: Int? = null, var y: Int? = null)
    private data class Position(val tracking: Int, val x: Float, val y: Float)
    private val contacts = linkedMapOf<Int, Contact>()
    private var slot = 0
    private var previous = emptyMap<Int, Position>()
    private var lastRotation = -1
    private var start = 0L
    private var distance = 0f
    private var maxFingers = 0
    private var physicalButton = false
    private var leftHeld = false
    private var wheel = 0f
    private var hwheel = 0f

    fun abs(code: Int, value: Int) {
        when (code) {
            47 -> slot = value.coerceIn(0, 9)
            57 -> if (value < 0) contacts.remove(slot) else contacts[slot] = Contact(value)
            53 -> contacts[slot]?.x = value
            54 -> contacts[slot]?.y = value
        }
    }
    fun button(code: Int, down: Boolean) {
        physicalButton = true
        if (code == 272) leftHeld = down
    }
    fun reset() { contacts.clear(); previous = emptyMap(); lastRotation = -1; start = 0; distance = 0f; maxFingers = 0; physicalButton = false; leftHeld = false; wheel = 0f; hwheel = 0f }
    fun frame(time: Long, rotation: Int): Frame {
        val active = contacts.mapNotNull { (slot, contact) ->
            val x = contact.x ?: return@mapNotNull null
            val y = contact.y ?: return@mapNotNull null
            slot to Position(contact.tracking, x.toFloat(), y.toFloat())
        }.toMap()
        if (active.isEmpty()) {
            val tap = if (start != 0L && time - start in 0..260 && distance < 45f && !physicalButton && !leftHeld) {
                when (maxFingers) { 1 -> 272; 2 -> 273; else -> 0 }
            } else 0
            previous = emptyMap(); start = 0; distance = 0f; maxFingers = 0; physicalButton = leftHeld; wheel = 0f; hwheel = 0f
            return Frame(tap = tap)
        }
        if (start == 0L) { start = time; distance = 0f; maxFingers = 0 }
        maxFingers = maxOf(maxFingers, active.size)
        if (leftHeld) physicalButton = true
        val before = previous
        previous = active
        if (lastRotation != rotation) { lastRotation = rotation; wheel = 0f; hwheel = 0f; return Frame() }
        val movement = active.mapNotNull { (slot, position) ->
            val old = before[slot]?.takeIf { it.tracking == position.tracking } ?: return@mapNotNull null
            (position.x - old.x) to (position.y - old.y)
        }
        if (leftHeld) {
            // A thumb pressing the clickpad can register as another contact.
            // While BTN_LEFT is held use the moving finger, not two-finger scroll.
            wheel = 0f; hwheel = 0f
            val (x, y) = movement.maxByOrNull { (x, y) -> hypot(x, y) } ?: return Frame()
            val (dx, dy) = UsbPointerOrientation.delta(x, y, rotation)
            return Frame(dx = dx.toInt(), dy = dy.toInt())
        }
        if (active.keys != before.keys || movement.size != active.size) return Frame()
        val rawX = movement.map { it.first }.average().toFloat()
        val rawY = movement.map { it.second }.average().toFloat()
        distance += hypot(rawX, rawY)
        val (dx, dy) = UsbPointerOrientation.delta(rawX, rawY, rotation)
        if (active.size == 1) return Frame(dx = dx.toInt(), dy = dy.toInt())
        if (active.size == 2) {
            // A stationary contact plus a moving finger scrolls, not a sudden mouse jump.
            wheel -= dy / 85f; hwheel += dx / 85f
            val w = wheel.toInt(); val h = hwheel.toInt()
            wheel -= w; hwheel -= h
            return Frame(wheel = w, hwheel = h)
        }
        return Frame()
    }
}
