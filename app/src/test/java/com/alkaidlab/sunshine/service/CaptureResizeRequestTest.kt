package com.alkaidlab.sunshine.service

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureResizeRequestTest {
    @Test fun timedOutCallerCannotLoseItsSurfaceToRunningPreparation() {
        val request = CaptureResizeRequest<String>()
        val preparing = CountDownLatch(1)
        val prepared = CountDownLatch(1)
        var activeSurface = "original"
        val executor = Executors.newSingleThreadExecutor()
        try {
            val publication = executor.submit<Boolean> {
                preparing.countDown()
                check(prepared.await(5, TimeUnit.SECONDS))
                request.publish("late") { activeSurface = "late" }
            }
            assertTrue(preparing.await(5, TimeUnit.SECONDS))
            assertNull(request.await(0))
            prepared.countDown()
            assertFalse(publication.get(5, TimeUnit.SECONDS))
            assertEquals("original", activeSurface)
        } finally {
            prepared.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun publishedSurfaceSurvivesCompletionAndTimeoutHandling() {
        val request = CaptureResizeRequest<String>()
        assertTrue(request.publish("active") {})
        assertEquals("active", request.finishWithoutReplacement())
        assertEquals("active", request.await(0))
        assertFalse(request.publish("stale") { error("Already installed") })
    }
}
