package com.alkaidlab.sunshine.service

import android.media.MediaCodecList
import android.media.MediaCodecInfo
import com.alkaidlab.sunshine.data.EncoderCapability

/** Advertises device encoder capabilities, not features guaranteed by the bundled native engine. */
object EncoderCapabilities {
    private val codecInfos: List<MediaCodecInfo> by lazy {
        try { MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { it.isEncoder } }
        catch (_: RuntimeException) { emptyList() }
    }

    @JvmStatic fun canvases(encoder: String, mime: String, width: Int, height: Int, fps: Int): IntArray {
        val video = try { codecInfos.firstOrNull { it.name == encoder }?.getCapabilitiesForType(mime)?.videoCapabilities }
        catch (_: RuntimeException) { null }
        return EncoderGeometry.candidates(
            EncoderGeometry.Size(width, height),
            EncoderGeometry.Size(video?.supportedWidths?.upper ?: 8192, video?.supportedHeights?.upper ?: 8192),
            video?.widthAlignment ?: 2,
            video?.heightAlignment ?: 2,
            supportsSize = { size -> video?.isSizeSupported(size.width, size.height) ?: true },
            supportsRate = { size ->
                try { video?.areSizeAndRateSupported(size.width, size.height, fps.toDouble()) ?: true }
                catch (_: IllegalArgumentException) { false }
            }
        ).flatMap { listOf(it.width, it.height) }.toIntArray()
    }

    val encoders: List<EncoderCapability> by lazy {
        try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }.flatMap { info ->
                info.supportedTypes.filter { it == "video/avc" || it == "video/hevc" }.mapNotNull { mime ->
                    try {
                        val capabilities = info.getCapabilitiesForType(mime)
                        val video = capabilities.videoCapabilities ?: return@mapNotNull null
                        EncoderCapability(info.name, mime, info.isHardwareAccelerated,
                            video.widthAlignment, video.heightAlignment,
                            video.supportedWidths.upper, video.supportedHeights.upper,
                            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R && capabilities.isFeatureSupported(android.media.MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency))
                    } catch (_: RuntimeException) { null }
                }
            }
        } catch (_: RuntimeException) { emptyList() }
    }
}
