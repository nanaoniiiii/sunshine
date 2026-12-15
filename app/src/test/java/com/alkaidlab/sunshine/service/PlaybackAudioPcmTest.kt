package com.alkaidlab.sunshine.service

import org.junit.Assert.*
import org.junit.Test

class PlaybackAudioPcmTest {
    @Test fun preservesStereoAndAmplitudeWithoutHostVolumeGain() {
        val input = shortArrayOf(-32768, 32767, 16384, -8192)
        val output = FloatArray(input.size)
        assertEquals(1f, PlaybackAudioPcm.convert(input, output, input.size), 0f)
        assertArrayEquals(floatArrayOf(-1f, 32767 / 32768f, .5f, -.25f), output, 0f)
        val buffer = PcmAudioBuffer(4)
        buffer.write(output, output.size)
        assertArrayEquals(output, buffer.readPacket(4), 0f)
    }

    @Test fun silenceIsDataAndIncompleteStereoFrameIsIgnored() {
        val output = FloatArray(4) { 5f }
        assertEquals(0f, PlaybackAudioPcm.convert(shortArrayOf(0, 0, 32767), output, 3), 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 5f, 5f), output, 0f)
        val buffer = PcmAudioBuffer(4)
        buffer.write(output, 2)
        assertArrayEquals(floatArrayOf(0f, 0f), buffer.readPacket(2), 0f)
    }
}
