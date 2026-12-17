package com.alkaidlab.sunshine.service

import org.junit.Assert.assertSame
import org.junit.Test

class PhysicalCaptureSurfaceTest {
    @Test fun returnsOriginalAfterUncommittedResize() {
        val original = Any()
        assertSame(original, PhysicalCaptureSurface.select(original, original) { error("original still works") })
    }

    @Test fun allocatesNewQueueEvenWhenSecondaryQueueHasSameSize() {
        val original = Any()
        val secondary = Any()
        val fresh = Any()
        assertSame(fresh, PhysicalCaptureSurface.select(original, secondary) { fresh })
        assertSame(fresh, PhysicalCaptureSurface.select(null, secondary) { fresh })
    }
}
