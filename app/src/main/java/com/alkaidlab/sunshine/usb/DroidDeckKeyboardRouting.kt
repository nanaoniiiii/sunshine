package com.alkaidlab.sunshine.usb

/** Ownership is fixed until key-up, even if Meta is released before the chord's other keys. */
internal class DroidDeckKeyboardRouting {
    enum class Route { GUEST, ANDROID }
    private val held = linkedMapOf<Int, Route>()
    private val meta = setOf(125, 126) // Linux KEY_LEFTMETA / KEY_RIGHTMETA, not KEY_HOMEPAGE.

    fun edge(code: Int, value: Int): Route? = when (value) {
        0 -> held.remove(code)
        1 -> if (code in held) null else
            (if (code in meta || held.keys.any { it in meta }) Route.GUEST else Route.ANDROID)
                .also { held[code] = it }
        2 -> held[code]?.takeIf { it == Route.ANDROID } // Wayland generates its own repeats.
        else -> null
    }

    fun drain(): List<Pair<Int, Route>> = held.entries.map { it.key to it.value }
        .asReversed().also { held.clear() }
}
