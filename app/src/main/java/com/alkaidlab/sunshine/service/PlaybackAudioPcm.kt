package com.alkaidlab.sunshine.service

/** Convert raw playback PCM without any host-volume-dependent gain. */
internal object PlaybackAudioPcm {
    fun convert(input: ShortArray, output: FloatArray, count: Int): Float {
        val length = minOf(count, input.size, output.size).coerceAtLeast(0) / 2 * 2
        var peak = 0f
        for (i in 0 until length) {
            val sample = input[i] / 32768f
            output[i] = sample
            peak = maxOf(peak, kotlin.math.abs(sample))
        }
        return peak
    }
}
