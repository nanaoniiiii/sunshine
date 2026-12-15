package com.alkaidlab.sunshine.usb

import android.view.KeyEvent

/** Preserve resolved Android keycodes; use DroidDeck evdev/PC keyboard codes when Android reports UNKNOWN. */
internal object UsbAndroidKeys {
    private val pcSpecial = mapOf(
        55 to KeyEvent.KEYCODE_NUMPAD_MULTIPLY, 69 to KeyEvent.KEYCODE_NUM_LOCK,
        70 to KeyEvent.KEYCODE_SCROLL_LOCK, 71 to KeyEvent.KEYCODE_NUMPAD_7, 72 to KeyEvent.KEYCODE_NUMPAD_8,
        73 to KeyEvent.KEYCODE_NUMPAD_9, 74 to KeyEvent.KEYCODE_NUMPAD_SUBTRACT, 75 to KeyEvent.KEYCODE_NUMPAD_4,
        76 to KeyEvent.KEYCODE_NUMPAD_5, 77 to KeyEvent.KEYCODE_NUMPAD_6, 78 to KeyEvent.KEYCODE_NUMPAD_ADD,
        79 to KeyEvent.KEYCODE_NUMPAD_1, 80 to KeyEvent.KEYCODE_NUMPAD_2, 81 to KeyEvent.KEYCODE_NUMPAD_3,
        82 to KeyEvent.KEYCODE_NUMPAD_0, 83 to KeyEvent.KEYCODE_NUMPAD_DOT, 96 to KeyEvent.KEYCODE_NUMPAD_ENTER,
        98 to KeyEvent.KEYCODE_NUMPAD_DIVIDE, 99 to KeyEvent.KEYCODE_SYSRQ, 119 to KeyEvent.KEYCODE_BREAK,
        125 to KeyEvent.KEYCODE_META_LEFT, 126 to KeyEvent.KEYCODE_META_RIGHT, 127 to KeyEvent.KEYCODE_MENU
    )
    fun resolve(keyCode: Int, scanCode: Int, unicode: Int, maxKeyCode: Int): Int? {
        if (GuestKeys.isKeyboardEscape(keyCode, scanCode)) return KeyEvent.KEYCODE_ESCAPE
        if (keyCode in 1..maxKeyCode) return keyCode
        if (scanCode > 0) {
            pcSpecial[scanCode]?.let { return it }
            (1..maxKeyCode).firstOrNull { EvdevKeys.fromKeyCode(it) == scanCode }?.let { return it }
        }
        if (unicode > 0) {
            val plain = EvdevKeys.unshiftedChar(unicode)
            return EvdevKeys.keycodeForChar(if (plain != 0) plain else unicode).takeIf { it in 1..maxKeyCode }
        }
        return null
    }
}
