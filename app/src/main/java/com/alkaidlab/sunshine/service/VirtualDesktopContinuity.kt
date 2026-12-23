package com.alkaidlab.sunshine.service

/** Identity and ownership checks for asynchronous display teardown. */
internal object VirtualDesktopContinuity {
    enum class ExitReason { EXPLICIT, KEYBOARD_SHORTCUT, LAST_STREAM_ENDED, DISPLAY_REMOVED,
        DEX_POWERED_OFF, DISPLAY_SERVICE_LOST, PROJECTION_STOPPED, PROJECTION_FAILURE }

    fun independentDesktop(state: VirtualScreenState, virtualSource: Boolean, dispatcherRunning: Boolean): Boolean =
        state.active && state.mode == "desktop" && state.displayId > 0 && !state.systemDexMirror &&
            virtualSource && dispatcherRunning

    fun sameDisplay(observed: VirtualScreenState, current: VirtualScreenState): Boolean =
        observed.active && current.active && observed.displayId == current.displayId &&
            observed.mode == current.mode && observed.retainedDisplayId == current.retainedDisplayId

    fun unexpectedIndependentLoss(state: VirtualScreenState, reason: ExitReason): Boolean =
        state.mode == "desktop" && state.displayId > 0 && !state.systemDexMirror &&
            (reason == ExitReason.DISPLAY_REMOVED || reason == ExitReason.DISPLAY_SERVICE_LOST)

    fun closeAfterLastStream(activeClients: Int): Boolean = activeClients == 0
}
