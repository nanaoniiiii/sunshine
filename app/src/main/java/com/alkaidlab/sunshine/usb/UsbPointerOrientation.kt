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
        val tap: Int = 0, val drag: Int = 0, val clickCount: Int = 1)
    private data class Contact(val tracking: Int, var x: Int? = null, var y: Int? = null)
    private data class Position(val tracking: Int, val x: Float, val y: Float)
    private val contacts = linkedMapOf<Int, Contact>()
    private var slot = 0
    private var previous = emptyMap<Int, Position>()
    private var lastRotation = -1
    private var start: Long? = null
    private var lastTap: Long? = null
    private var distance = 0f
    private var singleOrigin: Position? = null
    private var maxFingers = 0
    private var physicalButton = false
    private val buttons = mutableSetOf<Int>()
    private var tapDrag = false
    private var secondTouch = false
    private var dragCandidate = false
    private var pendingX = 0f
    private var pendingY = 0f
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

    // Defer the first tap briefly: if the next touch becomes a drag, sending
    // that first click would cause title bars to interpret the drag press as
    // double-click/maximize before the finger has even started moving.
    val nextTapDeadline: Long get() = lastTap?.let { it + DOUBLE_TAP_MS + 1 } ?: Long.MAX_VALUE
    fun flushTap(time: Long): Int {
        if (time < nextTapDeadline || lastTap == null) return 0
        lastTap = null
        return 272
    }

    val nextDragDeadline: Long get() = if (dragCandidate && maxFingers == 1)
        start?.let { it + TAP_MS + 1 } ?: Long.MAX_VALUE else Long.MAX_VALUE
    fun flushDrag(time: Long): Boolean {
        if (!dragCandidate || time < nextDragDeadline || physicalButton || buttons.isNotEmpty()) return false
        dragCandidate = false; tapDrag = true
        return true
    }

    fun button(code: Int, down: Boolean) {
        physicalButton = true
        lastTap = null
        if (down) buttons.add(code) else buttons.remove(code)
    }

    /** Caller must release its separately owned synthetic and physical buttons before reset. */
    fun reset() {
        contacts.clear(); previous = emptyMap(); slot = 0; lastRotation = -1
        start = null; lastTap = null; distance = 0f; maxFingers = 0; singleOrigin = null
        physicalButton = false; buttons.clear(); tapDrag = false; secondTouch = false; dragCandidate = false; pendingX = 0f; pendingY = 0f; wheel = 0f; hwheel = 0f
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
            lastTap = null; wheel = 0f; hwheel = 0f; dragCandidate = false; pendingX = 0f; pendingY = 0f
            if (start != null) distance = TAP_SLOP
        }
        if (active.isEmpty()) {
            val elapsed = start?.let { time - it }
            val tap = if (!tapDrag && elapsed != null && elapsed in 0..TAP_MS &&
                distance < TAP_SLOP && !physicalButton && buttons.isEmpty() && !rotationChanged) {
                when (maxFingers) { 1 -> 272; 2 -> 273; 3 -> 274; else -> 0 }
            } else 0
            val release = if (tapDrag) -1 else 0
            val doubleClick = tap == 272 && secondTouch
            val defer = tap == 272 && !secondTouch
            if (start != null) lastTap = if (defer) time else null
            val completedTap = if (defer) 0 else if (tap == 0 && secondTouch && dragCandidate && !tapDrag && !physicalButton && !rotationChanged) 272 else tap
            previous = emptyMap(); start = null; distance = 0f; maxFingers = 0; singleOrigin = null
            physicalButton = buttons.isNotEmpty(); tapDrag = false; secondTouch = false; dragCandidate = false; pendingX = 0f; pendingY = 0f; wheel = 0f; hwheel = 0f
            return Frame(tap = completedTap, drag = release, clickCount = if (doubleClick) 2 else 1)
        }

        var drag = 0
        var priorTap = 0
        if (start == null) {
            start = time; distance = 0f; maxFingers = 0; singleOrigin = active.values.singleOrNull()
            if (active.size == 1 && !physicalButton && buttons.isEmpty() && !rotationChanged &&
                lastTap?.let { time - it in 0..DOUBLE_TAP_MS } == true) {
                secondTouch = true
                dragCandidate = true
            } else if (lastTap != null && !physicalButton && !rotationChanged) {
                priorTap = 272
            }
            lastTap = null // Only the immediately preceding single tap can start a drag.
        }
        maxFingers = maxOf(maxFingers, active.size)
        // Two fingers rarely touch in the very same report. Discard any initial
        // pointer delta before the gesture is committed; don't start tap drag
        // just because a previous single tap happened shortly before scrolling.
        if (maxFingers > 1 && !tapDrag) {
            if (secondTouch && dragCandidate) priorTap = 272
            secondTouch = false; dragCandidate = false; pendingX = 0f; pendingY = 0f
        }
        if (buttons.isNotEmpty()) { physicalButton = true; dragCandidate = false; pendingX = 0f; pendingY = 0f }
        val before = previous
        previous = active
        if (rotationChanged) {
            if (tapDrag) { tapDrag = false; drag = -1 }
            return Frame(tap = priorTap, drag = drag)
        }
        // A physical click takes ownership from a tap drag without releasing the physical hold.
        if (physicalButton) {
            dragCandidate = false
            if (tapDrag) { tapDrag = false; drag = -1 }
        }
        val movement = active.mapNotNull { (slot, position) ->
            val old = before[slot]?.takeIf { it.tracking == position.tracking } ?: return@mapNotNull null
            (position.x - old.x) to (position.y - old.y)
        }
        val fastest = movement.maxByOrNull { (x, y) -> hypot(x, y) }
        // A light single tap may contain many small, noisy reports (and some
        // firmware refreshes the tracking ID). Preserve tap-to-click by measuring
        // maximum displacement, not accumulated sensor jitter or identity changes.
        if (maxFingers == 1) {
            val origin = singleOrigin ?: active.values.first().also { singleOrigin = it }
            val position = active.values.first()
            distance = maxOf(distance, hypot(position.x - origin.x, position.y - origin.y))
        } else {
            // Pinches and opposite multi-contact movement must not become a click.
            if (fastest != null) distance += hypot(fastest.first, fastest.second)
            if (active.keys == before.keys && before.isNotEmpty() && movement.size != active.size)
                distance = TAP_SLOP
        }

        if (buttons.isNotEmpty() || tapDrag) {
            // A pressing thumb or an extra finger cannot change an established drag into scrolling.
            wheel = 0f; hwheel = 0f
            val (x, y) = fastest ?: return Frame(tap = priorTap, drag = drag)
            val (dx, dy) = UsbPointerOrientation.delta(x, y, rotation)
            return Frame(dx = dx.toInt(), dy = dy.toInt(), tap = priorTap, drag = drag)
        }
        if (active.keys != before.keys || movement.size != active.size) {
            wheel = 0f; hwheel = 0f
            return Frame(tap = priorTap, drag = drag)
        }
        val rawX = movement.map { it.first }.average().toFloat()
        val rawY = movement.map { it.second }.average().toFloat()
        // One short grace interval at gesture start distinguishes sequentially
        // landed fingers from actual one-finger movement. Fast deliberate
        // movement crosses the slop immediately; no delay on ongoing motion.
        if (active.size == 1 && maxFingers == 1) {
            pendingX += rawX; pendingY += rawY
            if (!physicalButton && time - (start ?: time) < CHORD_MS && distance < TAP_SLOP)
                return Frame(tap = priorTap, drag = drag)
            if (dragCandidate && (pendingX != 0f || pendingY != 0f)) {
                dragCandidate = false; tapDrag = true; drag = 1
            }
            val (dx, dy) = UsbPointerOrientation.delta(pendingX, pendingY, rotation)
            pendingX = 0f; pendingY = 0f
            return Frame(dx = dx.toInt(), dy = dy.toInt(), tap = priorTap, drag = drag)
        }
        // Once a multi-contact gesture begins, lifting one finger must not turn it into pointer movement.
        val (dx, dy) = UsbPointerOrientation.delta(rawX, rawY, rotation)
        if (active.size == 2 && maxFingers == 2) {
            // Natural touchpad scrolling: content follows the fingers. Android
            // VSCROLL positive moves content down; HSCROLL negative moves it right.
            // Transform to display coordinates first; actual mouse wheels are untouched.
            wheel += dy / 85f; hwheel -= dx / 85f
            val w = wheel.toInt(); val h = hwheel.toInt()
            wheel -= w; hwheel -= h
            if (w != 0 || h != 0) distance = maxOf(distance, TAP_SLOP)
            return Frame(wheel = w, hwheel = h, tap = priorTap, drag = drag)
        }
        return Frame(tap = priorTap, drag = drag)
    }

    companion object {
        private const val CHORD_MS = 45L
        private const val TAP_MS = 260L
        private const val DOUBLE_TAP_MS = 250L
        private const val TAP_SLOP = 45f
    }
}


/** Synthetic mouse clicks need a real down/up interval, without blocking input polling. */
internal class PointerClickPulse {
    private data class Pulse(var down: Boolean, var deadline: Long, var remaining: Int)
    private val pending = mutableMapOf<Int, Pulse>()
    val buttons: Set<Int> get() = pending.filterValues { it.down }.keys
    val codes: Set<Int> get() = pending.keys
    val nextDeadline: Long get() = pending.values.minOfOrNull { it.deadline } ?: Long.MAX_VALUE
    fun press(code: Int, now: Long, count: Int = 1) {
        pending[code] = Pulse(true, now + TouchTiming.CLICK_MS, count.coerceIn(1, 2) - 1)
    }
    fun release(code: Int) = pending.remove(code)?.down == true
    fun due(now: Long): List<Int> = pending.filterValues { it.deadline <= now }.keys.toList()
    fun advance(code: Int, now: Long) {
        val pulse = pending[code] ?: return
        if (pulse.down) {
            if (pulse.remaining == 0) pending.remove(code)
            else { pulse.down = false; pulse.deadline = now + TouchTiming.CLICK_MS }
        } else {
            pulse.down = true; pulse.remaining--; pulse.deadline = now + TouchTiming.CLICK_MS
        }
    }
}
