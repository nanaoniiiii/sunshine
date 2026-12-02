package com.alkaidlab.sunshine.service

import android.media.AudioManager
import android.view.KeyEvent

/** Android's media output is controlled independently of the playback-capture mix. */
internal class HostMediaVolume(private val audioManager: AudioManager) {
    private var muteKeyHeld = false
    val isFixed: Boolean get() = audioManager.isVolumeFixed

    fun adjust(direction: Int) {
        if (!isFixed) {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        }
    }

    @Synchronized
    fun handleKey(keyCode: Int, down: Boolean): Boolean {
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> AudioManager.ADJUST_LOWER
            KeyEvent.KEYCODE_VOLUME_UP -> AudioManager.ADJUST_RAISE
            KeyEvent.KEYCODE_VOLUME_MUTE -> {
                val firstPress = down && !muteKeyHeld
                muteKeyHeld = down
                if (firstPress) adjust(AudioManager.ADJUST_TOGGLE_MUTE)
                return true
            }
            else -> return false
        }
        if (down) adjust(direction)
        return true
    }
}
