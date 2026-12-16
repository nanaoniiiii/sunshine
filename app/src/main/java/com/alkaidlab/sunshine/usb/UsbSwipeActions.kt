package com.alkaidlab.sunshine.usb

import android.view.KeyEvent

/** Common touchpad navigation; no global action is fired until all fingers lift. */
internal enum class UsbSwipe { THREE_UP, THREE_DOWN, FOUR_UP, FOUR_DOWN }

internal object UsbSwipeActions {
    data class GuestChord(val key: String, val modifiers: List<String>)

    // The stock DroidDeck agent input API translates these directly to evdev
    // keys inside the guest compositor. Never inject guest Meta shortcuts into
    // Android's system keyboard policy, which can exit the desktop.
    fun guestChord(swipe: UsbSwipe): GuestChord = when (swipe) {
        UsbSwipe.THREE_UP -> GuestChord("W", listOf("META"))
        UsbSwipe.THREE_DOWN -> GuestChord("F12", listOf("CTRL"))
        UsbSwipe.FOUR_UP -> GuestChord("UP", listOf("META", "CTRL"))
        UsbSwipe.FOUR_DOWN -> GuestChord("DOWN", listOf("META", "CTRL"))
    }

    fun androidKeys(swipe: UsbSwipe): List<Int> = when (swipe) {
        UsbSwipe.THREE_UP -> listOf(KeyEvent.KEYCODE_APP_SWITCH)
        UsbSwipe.THREE_DOWN -> listOf(KeyEvent.KEYCODE_HOME)
        UsbSwipe.FOUR_UP -> listOf(KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_TAB)
        UsbSwipe.FOUR_DOWN -> listOf(KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_TAB)
    }

    /** Only classify actual focused windows; do not rely on reordered task lists. */
    fun guestFocus(line: String): Boolean? {
        if (!line.contains("mCurrentFocus=") || !line.contains("Window{")) return null
        val packagePart = line.substringAfter("Window{").substringAfter(" u0 ", "")
        if (packagePart.isBlank()) return null
        return packagePart.startsWith("com.droiddeck.launcher/") && packagePart.contains(".SessionActivity")
    }
}
