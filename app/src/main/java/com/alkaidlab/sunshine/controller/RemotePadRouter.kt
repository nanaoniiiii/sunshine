package com.alkaidlab.sunshine.controller

/** Standard streaming gamepad input is independent of the experimental local adapter.
 *  A transition never forwards a held input to the physical foreground by accident.
 *  All methods are called from the controller handler. */
internal class RemotePadRouter {
    data class Route(val sample: ControllerSample, val releaseOld: Boolean)
    private data class Pad(var sample: ControllerSample, var target: Int? = null,
        var ready: Boolean = false, var nextTry: Long = 0, var started: Long = 0, var failed: Boolean = false)
    private val pads = linkedMapOf<Int, Pad>()
    fun isEmpty() = pads.isEmpty()
    fun isNotEmpty() = pads.isNotEmpty()
    fun ids() = pads.keys.toList()
    fun samples() = pads.mapValues { it.value.sample }
    fun update(id: Int, sample: ControllerSample): Boolean {
        val previous = pads[id]
        if (previous != null) { previous.sample = sample; return false }
        pads[id] = Pad(sample); return true
    }
    fun route(id: Int, target: Int, now: Long, changed: Boolean): Route? {
        val pad = pads[id] ?: return null
        if (pad.target != target) {
            val release = pad.target?.let { it >= 0 } == true
            pad.target = target; pad.ready = false; pad.nextTry = 0; pad.started = now; pad.failed = false
            return Route(pad.sample, release)
        }
        if (target == ControllerDisplayBinding.PAUSED || (pad.ready && !changed) || now < pad.nextTry) return null
        return Route(pad.sample, false)
    }
    /** Returns a diagnostic only when connection outcome changes. */
    fun result(id: Int, status: Int, now: Long): String? {
        val pad = pads[id] ?: return null
        return when {
            status == 1 -> {
                val first = !pad.ready
                pad.ready = true; pad.failed = false; pad.nextTry = 0
                if (first) "native input ready" else null
            }
            status == 0 && now - pad.started < 1500 -> {
                pad.ready = false; pad.nextTry = now + 32; null
            }
            else -> {
                val first = !pad.failed
                pad.ready = false; pad.failed = true; pad.nextTry = now + 1000; pad.started = pad.nextTry
                if (first) "native input unavailable; retrying without changing display" else null
            }
        }
    }
    fun needsRetry() = pads.values.any { it.target?.let { target -> target >= 0 } == true && !it.ready && !it.failed }
    fun remove(id: Int) = pads.remove(id) != null
    fun clear() = pads.clear()
    fun invalidateRoutes() { pads.values.forEach { it.target = null; it.ready = false; it.nextTry = 0; it.failed = false } }

    companion object {
        fun target(active: Boolean, busy: Boolean, displayId: Int): Int = when {
            busy || active && displayId < 0 -> ControllerDisplayBinding.PAUSED
            active && displayId > 0 -> displayId
            else -> 0
        }
    }
}
