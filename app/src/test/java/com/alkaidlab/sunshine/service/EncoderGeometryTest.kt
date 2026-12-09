package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.service.EncoderGeometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class EncoderGeometryTest {
    @Test fun oddPortraitIsAlignedAndStandardCanvasesArePreserved() {
        assertEquals(Size(1126, 2436), candidates(Size(1125, 2436)).first())
        assertEquals(Size(2436, 1126), candidates(Size(2436, 1125)).first())
        assertEquals(Size(1920, 1080), candidates(Size(1920, 1080)).first())
    }

    @Test fun wideAndTallFallbacksKeepTheRequestedAspectAndEncoderAlignment() {
        for (request in listOf(Size(1179, 2557), Size(3441, 1441), Size(1081, 2401))) {
            val sizes = candidates(request, alignment = 8, maximum = Size(2048, 2048),
                supportsRate = { it.width * it.height <= 1920 * 1080 })
            assertTrue(sizes.isNotEmpty())
            assertTrue(sizes.all { it.width % 8 == 0 && it.height % 8 == 0 && it.width <= 2048 && it.height <= 2048 })
            assertTrue(sizes.all { (it.width > it.height) == (request.width > request.height) })
            assertTrue(sizes.all { abs(it.width.toDouble() / it.height / (request.width.toDouble() / request.height) - 1) < 0.02 })
            assertTrue(sizes.any { it.width * it.height <= 1920 * 1080 })
        }
    }

    @Test fun anUnusableCombinationProducesNoCodecAttempts() {
        assertTrue(EncoderGeometry.candidates(Size(1125, 2436), Size(8192, 8192), 2, 2, { false }, { false }).isEmpty())
    }

    private fun candidates(requested: Size, alignment: Int = 2, maximum: Size = Size(8192, 8192),
                           supportsRate: (Size) -> Boolean = { true }): List<Size> =
        EncoderGeometry.candidates(requested, maximum, alignment, alignment, { true }, supportsRate)
}
