package com.alkaidlab.sunshine.usb

import kotlin.math.hypot
import kotlin.math.abs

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
internal class PogoPointer(private val trace: (String) -> Unit = {}) {
    // drag: +1 presses synthetic BTN_LEFT before any movement; -1 releases it.
    data class Frame(val dx: Int = 0, val dy: Int = 0, val wheel: Int = 0, val hwheel: Int = 0,
        val tap: Int = 0, val drag: Int = 0, val clickCount: Int = 1, val swipe: UsbSwipe? = null)
    private data class Contact(val tracking: Int, var x: Int? = null, var y: Int? = null, var tool: Int = 0)
    private data class Position(val tracking: Int, val x: Float, val y: Float)
    private val contacts = linkedMapOf<Int, Contact>()
    private var slot = 0
    private var previous = emptyMap<Int, Position>()
    private var lastRotation = -1
    private var start: Long? = null
    private var dragStartedAt: Long? = null
    private var lastTap: Long? = null
    private var distance = 0f
    private val origins = mutableMapOf<Int, Position>()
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
    private enum class MultiGesture { UNDECIDED, SCROLL, PINCH }
    private var multi = MultiGesture.UNDECIDED
    private var initialSpan: Float? = null
    private var scrollX = 0f
    private var scrollY = 0f
    private var swipeFingers = 0
    private var swipeOrigin = emptyMap<Int, Position>()
    private var swipeCandidate: UsbSwipe? = null
    private var swipeCancelled = false

    private fun resetSwipe() {
        swipeFingers = 0; swipeOrigin = emptyMap(); swipeCandidate = null; swipeCancelled = false
    }

    private fun updateSwipe(active: Map<Int, Position>, rotation: Int, time: Long) {
        if (maxFingers > 4 || physicalButton || buttons.isNotEmpty() || tapDrag || rotation != lastRotation) {
            swipeCancelled = true; swipeCandidate = null; return
        }
        if (maxFingers < 3 || swipeCancelled || active.size != maxFingers) return
        // Do not transform an established two-finger scroll into a system gesture
        // because another finger happened to brush the pad late.
        if (swipeFingers == 0 && multi == MultiGesture.SCROLL && time - (start ?: time) > 120L) {
            swipeCancelled = true; return
        }
        if (swipeFingers != active.size) {
            swipeFingers = active.size; swipeOrigin = active; swipeCandidate = null; return
        }
        val deltas = active.mapNotNull { (id,position) ->
            val origin = swipeOrigin[id]?.takeIf { it.tracking == position.tracking } ?: return@mapNotNull null
            UsbPointerOrientation.delta(position.x-origin.x,position.y-origin.y,rotation)
        }
        if (deltas.size != active.size) { swipeCancelled = true; swipeCandidate = null; return }
        val dx = deltas.map { it.first }.average().toFloat()
        val dy = deltas.map { it.second }.average().toFloat()
        // Require all fingers to travel coherently in the same vertical direction,
        // and commit only on the final lift; reversal cancels the gesture.
        val coherent = abs(dy) >= SWIPE_DISTANCE && abs(dx) <= abs(dy) * .65f &&
            deltas.all { (_,y) -> y * dy > 0f && abs(y) >= abs(dy) * .35f }
        swipeCandidate = if (coherent) when (active.size) {
            3 -> if (dy < 0) UsbSwipe.THREE_UP else UsbSwipe.THREE_DOWN
            4 -> if (dy < 0) UsbSwipe.FOUR_UP else UsbSwipe.FOUR_DOWN
            else -> null
        } else null
        if (swipeCandidate != null) distance = maxOf(distance,TAP_SLOP)
    }

    private fun clearScroll() {
        multi = MultiGesture.UNDECIDED; initialSpan = null
        scrollX = 0f; scrollY = 0f; wheel = 0f; hwheel = 0f
    }

    private fun span(points: Collection<Position>): Float {
        val (a,b) = points.toList()
        return hypot(a.x-b.x,a.y-b.y)
    }

    fun abs(code: Int, value: Int) {
        when (code) {
            47 -> slot = if (value in 0..31) value else -1
            57 -> if (slot >= 0) {
                if (value < 0) contacts.remove(slot)
                else if (contacts[slot]?.tracking != value) contacts[slot] = Contact(value)
            }
            53 -> contacts[slot]?.x = value
            54 -> contacts[slot]?.y = value
            55 -> contacts[slot]?.tool = value // ABS_MT_TOOL_TYPE; MT_TOOL_PALM=2
        }
    }

    // Defer the first tap briefly: if the next touch becomes a drag, sending
    // that first click would cause title bars to interpret the drag press as
    // double-click/maximize before the finger has even started moving.
    val nextTapDeadline: Long get() = lastTap?.let { it + DOUBLE_TAP_MS + 1 } ?: Long.MAX_VALUE
    fun flushTap(time: Long): Int {
        if (time < nextTapDeadline || lastTap == null) return 0
        lastTap = null
        trace("single confirmed by timeout")
        return 272
    }

    val nextDragDeadline: Long get() = if (dragCandidate && maxFingers == 1)
        start?.let { it + TAP_MS + 1 } ?: Long.MAX_VALUE else Long.MAX_VALUE
    fun flushDrag(time: Long): Boolean {
        if (!dragCandidate || time < nextDragDeadline || physicalButton || buttons.isNotEmpty()) return false
        dragCandidate = false; tapDrag = true; dragStartedAt = time
        trace("drag committed by hold")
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
        start = null; dragStartedAt = null; lastTap = null; distance = 0f; maxFingers = 0; origins.clear()
        physicalButton = false; buttons.clear(); tapDrag = false; secondTouch = false; dragCandidate = false; pendingX = 0f; pendingY = 0f; clearScroll(); resetSwipe()
    }

    fun frame(time: Long, rotation: Int): Frame {
        val active = contacts.mapNotNull { (slot, contact) ->
            if (contact.tool == 2) return@mapNotNull null
            val x = contact.x ?: return@mapNotNull null
            val y = contact.y ?: return@mapNotNull null
            slot to Position(contact.tracking, x.toFloat(), y.toFloat())
        }.toMap()
        val rotationChanged = lastRotation >= 0 && lastRotation != rotation
        lastRotation = rotation
        if (rotationChanged) {
            lastTap = null; clearScroll(); dragCandidate = false; pendingX = 0f; pendingY = 0f
            if (start != null) distance = TAP_SLOP
            swipeCancelled = true; swipeCandidate = null
        }
        if (active.isEmpty()) {
            // An incomplete report or a repeated slot record isn't a finger lift.
            if (contacts.values.any { it.tool != 2 && (it.x == null || it.y == null) })
                return Frame()
            if (contacts.values.any { it.tool == 2 } && previous.isNotEmpty()) distance = TAP_SLOP
            val elapsed = start?.let { time - it }
            val tap = if (!tapDrag && elapsed != null && elapsed in 0..TAP_MS &&
                distance < TAP_SLOP && !physicalButton && buttons.isEmpty() && !rotationChanged) {
                when (maxFingers) { 1 -> 272; 2 -> 273; 3 -> 274; else -> 0 }
            } else 0
            val swipe = swipeCandidate?.takeIf { !swipeCancelled && !physicalButton && !tapDrag && !rotationChanged }
            val release = if (tapDrag) -1 else 0
            val doubleClick = tap == 272 && secondTouch
            val defer = tap == 272 && !secondTouch
            if (start != null) lastTap = if (defer) time else null
            val completedTap = if (defer) 0 else if (tap == 0 && secondTouch && dragCandidate && !tapDrag && !physicalButton && !rotationChanged) 272 else tap
            if (elapsed != null) trace("lift fingers=$maxFingers durationMs=$elapsed excursion=${distance.toInt()} pending=$defer clicks=" +
                (if (doubleClick) 2 else if (completedTap != 0) 1 else 0) + " releaseDrag=$tapDrag")
            previous = emptyMap(); start = null; dragStartedAt = null; distance = 0f; maxFingers = 0; origins.clear()
            physicalButton = buttons.isNotEmpty(); tapDrag = false; secondTouch = false; dragCandidate = false; pendingX = 0f; pendingY = 0f; clearScroll(); resetSwipe()
            if (swipe != null) trace("swipe committed $swipe")
            return Frame(tap = if (swipe != null) 0 else completedTap, drag = release, clickCount = if (doubleClick) 2 else 1, swipe = swipe)
        }

        var drag = 0
        var priorTap = 0
        if (start == null) {
            trace("touch begin fingers=${active.size} interTapMs=${lastTap?.let { time-it } ?: -1}")
            start = time; distance = 0f; maxFingers = 0; origins.clear()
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
        // Like the Android gesture interpreter, let a near-simultaneous second
        // finger win over a just-started drag; established drags keep ownership.
        if (active.size > 1 && tapDrag && dragStartedAt?.let { time-it < CHORD_MS } == true && distance < TAP_SLOP && !physicalButton) {
            tapDrag = false; dragStartedAt = null; drag = -1
            trace("early drag converted to multi-finger")
        }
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
        // Measure each contact's maximum excursion in physical coordinates.
        // Sensor jitter shouldn't accumulate into a false movement; pinches
        // and opposite-moving fingers cannot masquerade as a stationary tap.
        active.forEach { (id,position) ->
            val origin = origins.getOrPut(id) { position }
            distance = maxOf(distance, hypot(position.x-origin.x, position.y-origin.y))
        }

        updateSwipe(active,rotation,time)
        if (buttons.isNotEmpty() || tapDrag) {
            // A pressing thumb or an extra finger cannot change an established drag into scrolling.
            clearScroll()
            val (x, y) = fastest ?: return Frame(tap = priorTap, drag = drag)
            val (dx, dy) = UsbPointerOrientation.delta(x, y, rotation)
            return Frame(dx = dx.toInt(), dy = dy.toInt(), tap = priorTap, drag = drag)
        }
        if (active.keys != before.keys || movement.size != active.size) {
            if (active.size == 2 && maxFingers == 2) {
                // Rebase coordinates on finger-count or slot change; keep a
                // previously committed pinch/scroll classification.
                initialSpan = span(active.values)
                scrollX = 0f; scrollY = 0f; wheel = 0f; hwheel = 0f
            } else if (active.size < 2) { scrollX = 0f; scrollY = 0f; wheel = 0f; hwheel = 0f }
            return Frame(tap = priorTap, drag = drag)
        }
        val rawX = movement.map { it.first }.average().toFloat()
        val rawY = movement.map { it.second }.average().toFloat()
        // One short grace interval at gesture start distinguishes sequentially
        // landed fingers from actual one-finger movement. Fast deliberate
        // movement crosses the slop immediately; no delay on ongoing motion.
        if (active.size == 1 && maxFingers == 1) {
            pendingX += rawX; pendingY += rawY
            val elapsed = time - (start ?: time)
            if (dragCandidate) {
                // A light second tap must remain a double click on release;
                // small deliberate movement commits as drag after only 12 ms.
                if ((elapsed < DRAG_CHORD_MS && distance < TAP_SLOP) || distance < DRAG_SLOP)
                    return Frame(tap = priorTap, drag = drag)
                dragCandidate = false; tapDrag = true; dragStartedAt = time; drag = 1
                trace("drag committed by movement elapsedMs=$elapsed excursion=${distance.toInt()}")
            } else if (!physicalButton && elapsed < CHORD_MS && distance < TAP_SLOP) {
                return Frame(tap = priorTap, drag = drag)
            }
            val (dx, dy) = UsbPointerOrientation.delta(pendingX, pendingY, rotation)
            pendingX = 0f; pendingY = 0f
            return Frame(dx = dx.toInt(), dy = dy.toInt(), tap = priorTap, drag = drag)
        }
        // Once a multi-contact gesture begins, lifting one finger must not turn it into pointer movement.
        if (active.size == 2 && maxFingers == 2) {
            scrollX += rawX; scrollY += rawY
            if (initialSpan == null) initialSpan = span(before.values)
            if (multi == MultiGesture.UNDECIDED) {
                val centroid = hypot(scrollX,scrollY)
                val spread = abs(span(active.values) - (initialSpan ?: span(active.values)))
                // Based on the native gesture stack's separation of pan and
                // pinch. Use physical Pogo resolution (15 units/mm): 2 mm
                // threshold, and require the dominant motion to be coherent.
                if (spread >= MULTI_SLOP && spread > centroid * 1.5f) {
                    multi = MultiGesture.PINCH; distance = maxOf(distance,TAP_SLOP)
                    trace("pinch committed")
                } else if (centroid >= SCROLL_START_SLOP && spread <= centroid * 1.5f) {
                    multi = MultiGesture.SCROLL; distance = maxOf(distance,TAP_SLOP)
                    trace("scroll committed")
                } else return Frame(tap = priorTap, drag = drag)
            }
            // A relative mouse has no native pinch event. Never convert it to
            // wheel or a spurious click; leave explicit zoom to the application.
            if (multi == MultiGesture.PINCH) return Frame(tap = priorTap, drag = drag)
            val (dx,dy) = UsbPointerOrientation.delta(scrollX,scrollY,rotation)
            scrollX = 0f; scrollY = 0f
            // Natural touchpad scrolling: content follows the fingers. Android
            // VSCROLL positive moves content down; HSCROLL negative moves it right.
            // Transform to display coordinates first; actual mouse wheels are untouched.
            wheel += dy / SCROLL_STEP; hwheel -= dx / SCROLL_STEP
            val w = wheel.toInt(); val h = hwheel.toInt()
            wheel -= w; hwheel -= h
            if (w != 0 || h != 0) distance = maxOf(distance, TAP_SLOP)
            return Frame(wheel = w, hwheel = h, tap = priorTap, drag = drag)
        }
        return Frame(tap = priorTap, drag = drag)
    }

    companion object {
        private const val CHORD_MS = 24L
        private const val DRAG_CHORD_MS = 12L
        private const val DRAG_SLOP = 12f
        private const val TAP_MS = 260L
        // Real Tab S8+ samples showed 266 and 323 ms between tap release and retouch.
        private const val DOUBLE_TAP_MS = 350L
        private const val TAP_SLOP = 45f
        private const val MULTI_SLOP = 30f
        private const val SWIPE_DISTANCE = 120f
        private const val SCROLL_START_SLOP = 10f
        private const val SCROLL_STEP = 45f
    }
}


/** Synthetic mouse clicks need a real down/up interval, without blocking input polling. */
internal class PointerClickPulse {
    private data class Pulse(var down: Boolean, var deadline: Long, var remaining: Int, val single: Boolean)
    private val pending = mutableMapOf<Int, Pulse>()
    val buttons: Set<Int> get() = pending.filterValues { it.down }.keys
    val codes: Set<Int> get() = pending.keys
    val nextDeadline: Long get() = pending.values.minOfOrNull { it.deadline } ?: Long.MAX_VALUE
    fun press(code: Int, now: Long, count: Int = 1) {
        pending[code] = Pulse(true, now + TouchTiming.CLICK_MS, count.coerceIn(1, 2) - 1, count == 1)
    }
    fun isSingle(code: Int): Boolean = pending[code]?.single == true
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
