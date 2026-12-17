package com.alkaidlab.sunshine.service

/** The independent Sunshine desktop has its own display sizing policy. */
internal object SunshineDesktopResolution {
    fun followsClient(independentSunshineDesktop: Boolean, mode: StreamDisplayMode): Boolean =
        independentSunshineDesktop || mode == StreamDisplayMode.FULLSCREEN

    fun clientSize(width: Int?, height: Int?): FullscreenDisplay.Size? =
        if (width != null && height != null && width in 240..8192 && height in 240..8192)
            FullscreenDisplay.Size(width, height) else null
}
