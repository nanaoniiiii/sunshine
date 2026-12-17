package com.alkaidlab.sunshine.service

import org.junit.Assert.*
import org.junit.Test

class SunshineDesktopResolutionTest {
    @Test fun sunshineDesktopIgnoresTheSavedPhoneDisplayMode() {
        for (mode in StreamDisplayMode.entries)
            assertTrue(SunshineDesktopResolution.followsClient(true, mode))
    }

    @Test fun originalAndOemDisplayModesKeepTheirExistingBehavior() {
        assertFalse(SunshineDesktopResolution.followsClient(false, StreamDisplayMode.DEFAULT))
        assertTrue(SunshineDesktopResolution.followsClient(false, StreamDisplayMode.FULLSCREEN))
    }

    @Test fun usesOnlyValidRequestDimensionsAndPreservesOrientation() {
        assertEquals(FullscreenDisplay.Size(2560, 1440), SunshineDesktopResolution.clientSize(2560, 1440))
        assertEquals(FullscreenDisplay.Size(1080, 1920), SunshineDesktopResolution.clientSize(1080, 1920))
        assertNull(SunshineDesktopResolution.clientSize(null, 1440))
        assertNull(SunshineDesktopResolution.clientSize(2560, 0))
        assertNull(SunshineDesktopResolution.clientSize(9000, 1440))
    }
}
