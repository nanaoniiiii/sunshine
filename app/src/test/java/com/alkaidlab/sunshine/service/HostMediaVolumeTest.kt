package com.alkaidlab.sunshine.service

import android.app.Application
import android.media.AudioManager
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAudioManager

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], shadows = [RecordingAudioManager::class])
class HostMediaVolumeTest {
    private val manager = RuntimeEnvironment.getApplication().getSystemService(AudioManager::class.java)!!
    private val shadow = Shadow.extract<RecordingAudioManager>(manager)
    private val volume = HostMediaVolume(manager)

    @Test
    fun volumeKeysRepeatOnPressAndConsumeRelease() {
        assertTrue(volume.handleKey(KeyEvent.KEYCODE_VOLUME_UP, true))
        assertTrue(volume.handleKey(KeyEvent.KEYCODE_VOLUME_UP, true))
        assertTrue(volume.handleKey(KeyEvent.KEYCODE_VOLUME_UP, false))
        assertTrue(volume.handleKey(KeyEvent.KEYCODE_VOLUME_DOWN, true))
        assertTrue(volume.handleKey(KeyEvent.KEYCODE_VOLUME_DOWN, false))
        assertFalse(volume.handleKey(KeyEvent.KEYCODE_A, true))

        assertAdjustments(AudioManager.ADJUST_RAISE, AudioManager.ADJUST_RAISE, AudioManager.ADJUST_LOWER)
    }

    @Test
    fun holdingMuteTogglesOnceAndNextPressTogglesAgain() {
        repeat(3) { assertTrue(volume.handleKey(KeyEvent.KEYCODE_VOLUME_MUTE, true)) }
        assertTrue(volume.handleKey(KeyEvent.KEYCODE_VOLUME_MUTE, false))
        assertTrue(volume.handleKey(KeyEvent.KEYCODE_VOLUME_MUTE, true))

        assertAdjustments(AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.ADJUST_TOGGLE_MUTE)
    }

    @Test
    fun explicitMuteAndUnmuteOnlyAdjustTheMediaStream() {
        volume.adjust(AudioManager.ADJUST_MUTE)
        volume.adjust(AudioManager.ADJUST_UNMUTE)

        assertAdjustments(AudioManager.ADJUST_MUTE, AudioManager.ADJUST_UNMUTE)
    }

    @Test
    fun fixedVolumeDeviceConsumesKeysWithoutAdjustingAudio() {
        shadow.fixed = true
        assertTrue(volume.handleKey(KeyEvent.KEYCODE_VOLUME_DOWN, true))
        volume.adjust(AudioManager.ADJUST_MUTE)

        assertAdjustments()
    }

    private fun assertAdjustments(vararg directions: Int) {
        assertEquals(
            directions.map { Triple(AudioManager.STREAM_MUSIC, it, AudioManager.FLAG_SHOW_UI) },
            shadow.adjustments,
        )
    }
}

@Implements(AudioManager::class)
class RecordingAudioManager : ShadowAudioManager() {
    val adjustments = mutableListOf<Triple<Int, Int, Int>>()
    var fixed = false

    @Implementation
    override fun adjustStreamVolume(streamType: Int, direction: Int, flags: Int) {
        adjustments.add(Triple(streamType, direction, flags))
    }

    @Implementation
    fun isVolumeFixed(): Boolean = fixed
}
