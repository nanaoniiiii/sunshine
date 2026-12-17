package com.alkaidlab.sunshine.controller

/** null = existing routing; -1 = a display transaction is in progress, do not send input. */
internal object ControllerDisplayBinding {
    const val PAUSED = -1

    fun target(enabled: Boolean, active: Boolean, busy: Boolean, displayId: Int): Int? = when {
        !enabled -> null
        busy -> PAUSED
        active && displayId > 0 -> displayId
        else -> null // Screen-off mirror is still the physical display.
    }
}
