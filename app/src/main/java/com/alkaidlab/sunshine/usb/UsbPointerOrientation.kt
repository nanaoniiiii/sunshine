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
    // drag: +1 presses synthetic BTN_LEFT before any movement; -1 releases it.
    data class Frame(val dx: Int = 0, val dy: Int = 0, val wheel: Int = 0, val hwheel: Int = 0,
        val tap: Int = 0, val drag: Int = 0)
    private data class Contact(val tracking: Int, var x: Int? = null, var y: Int? = null)
    private data class Position(val tracking: Int, val x: Float, val y: Float)
    private val contacts = linkedMapOf<Int, Contact>()
    private var slot = 0
    private var previous = emptyMap<Int, Position>()
    private var lastRotation = -1
    private var start: Long? = null
    private var lastTap: Long? = null
    private var distance = 0f
    private var maxFingers = 0
    private var physicalButton = false
    private val buttons = mutableSetOf<Int>()
    private var tapDrag = false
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
        lastTap = null
        if (down) buttons.add(code) else buttons.remove(code)
    }

    /** Caller must release its separately owned synthetic and physical buttons before reset. */
    fun reset() {
        contacts.clear(); previous = emptyMap(); slot = 0; lastRotation = -1
        start = null; lastTap = null; distance = 0f; maxFingers = 0
        physicalButton = false; buttons.clear(); tapDrag = false; wheel = 0f; hwheel = 0f
    }

    fun frame(time: Long, rotation: Int): Frame {
        val active = contacts.mapNotNull { (slot, contact) ->
            val x = contact.x ?: return@mapNotNull null
            val y = contact.y ?: return@mapNotNull null
            slot to Position(contact.tracking, x.toFloat(), y.toFloat())
        }.toMap()
        val rotationChanged = lastRotation >= 0 && lastRotation != rotation
        lastRotation = rotation
        if (rotationChanged) {
            lastTap = null; wheel = 0f; hwheel = 0f
            if (start != null) distance = TAP_SLOP
        }
        if (active.isEmpty()) {
            val elapsed = start?.let { time - it }
            val tap = if (!tapDrag && elapsed != null && elapsed in 0..TAP_MS &&
                distance < TAP_SLOP && !physicalButton && buttons.isEmpty() && !rotationChanged) {
                when (maxFingers) { 1 -> 272; 2 -> 273; 3 -> 274; else -> 0 }
            } else 0
            val release = if (tapDrag) -1 else 0
            if (start != null) lastTap = if (tap == 272) time else null
            previous = emptyMap(); start = null; distance = 0f; maxFingers = 0
            physicalButton = buttons.isNotEmpty(); tapDrag = false; wheel = 0f; hwheel = 0f
            return Frame(tap = tap, drag = release)
        }

        var drag = 0
        if (start == null) {
            start = time; distance = 0f; maxFingers = 0
            if (active.size == 1 && !physicalButton && buttons.isEmpty() && !rotationChanged &&
                lastTap?.let { time - it in 0..DOUBLE_TAP_MS } == true) {
                tapDrag = true
                drag = 1
            }
            lastTap = null // Only the immediately preceding single tap can start a drag.
        }
        maxFingers = maxOf(maxFingers, active.size)
        if (buttons.isNotEmpty()) physicalButton = true
        val before = previous
        previous = active
        if (rotationChanged) {
            if (tapDrag) { tapDrag = false; drag = -1 }
            return Frame(drag = drag)
        }
        // A physical click takes ownership from a tap drag without releasing the physical hold.
        if (tapDrag && physicalButton) { tapDrag = false; drag = -1 }
        val movement = active.mapNotNull { (slot, position) ->
            val old = before[slot]?.takeIf { it.tracking == position.tracking } ?: return@mapNotNull null
            (position.x - old.x) to (position.y - old.y)
        }
        val fastest = movement.maxByOrNull { (x, y) -> hypot(x, y) }
        // Measure each contact, not the centroid; pinches and opposite motion must not become a tap.
        if (fastest != null) distance += hypot(fastest.first, fastest.second)
        if (active.keys == before.keys && before.isNotEmpty() && movement.size != active.size)
            distance = TAP_SLOP // tracking ID replacement without a lift: never synthesize a click.

        if (buttons.isNotEmpty() || tapDrag) {
            // A pressing thumb or an extra finger cannot change an established drag into scrolling.
            wheel = 0f; hwheel = 0f
            val (x, y) = fastest ?: return Frame(drag = drag)
            val (dx, dy) = UsbPointerOrientation.delta(x, y, rotation)
            return Frame(dx = dx.toInt(), dy = dy.toInt(), drag = drag)
        }
        if (active.keys != before.keys || movement.size != active.size) {
            wheel = 0f; hwheel = 0f
            return Frame(drag = drag)
        }
        val rawX = movement.map { it.first }.average().toFloat()
        val rawY = movement.map { it.second }.average().toFloat()
        val (dx, dy) = UsbPointerOrientation.delta(rawX, rawY, rotation)
        // Once a multi-contact gesture begins, lifting one finger must not turn it into pointer movement.
        if (active.size == 1 && (maxFingers == 1 || physicalButton))
            return Frame(dx = dx.toInt(), dy = dy.toInt(), drag = drag)
        if (active.size == 2 && maxFingers == 2) {
            // Natural touchpad scrolling: content follows the fingers. Android
            // VSCROLL positive moves content down; HSCROLL negative moves it right.
            // Transform to display coordinates first; actual mouse wheels are untouched.
            wheel += dy / 85f; hwheel -= dx / 85f
            val w = wheel.toInt(); val h = hwheel.toInt()
            wheel -= w; hwheel -= h
            if (w != 0 || h != 0) distance = maxOf(distance, TAP_SLOP)
            return Frame(wheel = w, hwheel = h, drag = drag)
        }
        return Frame(drag = drag)
    }

    companion object {
        private const val TAP_MS = 260L
        private const val DOUBLE_TAP_MS = 300L
        private const val TAP_SLOP = 45f
    }
}
