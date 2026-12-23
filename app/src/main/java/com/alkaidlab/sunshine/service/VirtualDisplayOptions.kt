package com.alkaidlab.sunshine.service

/** A framework field existing does not imply that the shell UID may request it. */
internal object VirtualDisplayOptions {
    data class Selection(val flags: Int, val trusted: Boolean, val unlocked: Boolean, val decorations: Boolean)

    fun select(base: Int, sdk: Int, field: (String) -> Int, granted: (String) -> Boolean): Selection {
        // A desktop is not an external presentation target. A public presentation
        // display lets a primary-screen app discover it and place a full-screen
        // Presentation window above the intended desktop app. Use an own-content
        // private display, so only the owner and UIDs already on it have access.
        // Stable Android flag values: PUBLIC=1, PRESENTATION=2, OWN_CONTENT_ONLY=8,
        // AUTO_MIRROR=16. Explicitly reject all three exposure/mirroring flags.
        var flags = (base and (1 or 2 or 16).inv()) or 8 or
            field("VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH") or field("VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL")
        val trustFlag = field("VIRTUAL_DISPLAY_FLAG_TRUSTED")
        val trusted = trustFlag != 0 && granted("android.permission.ADD_TRUSTED_DISPLAY")
        // Keep a focused window on the secondary display, even while the primary
        // display owns top-level focus. Unbound input still follows top focus.
        if (trusted) flags = flags or trustFlag or field("VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP") or
            field("VIRTUAL_DISPLAY_FLAG_OWN_FOCUS")
        val unlockFlag = field("VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED")
        val unlocked = trusted && unlockFlag != 0 && granted("android.permission.ADD_ALWAYS_UNLOCKED_DISPLAY")
        if (unlocked) flags = flags or unlockFlag
        // Before trusted-display support existed, system decoration only needed
        // INTERNAL_SYSTEM_WINDOW. Newer systems require a trusted display too.
        val decorFlag = field("VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS")
        val decorations = decorFlag != 0 && (trusted || (sdk < 30 && trustFlag == 0)) &&
            granted("android.permission.INTERNAL_SYSTEM_WINDOW")
        if (decorations) flags = flags or decorFlag
        return Selection(flags, trusted, unlocked, decorations)
    }
}
