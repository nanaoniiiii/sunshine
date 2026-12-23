package com.alkaidlab.sunshine.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchReleasePolicyTest {
    private fun p(x: Float, y: Float) = TouchReleasePolicy.Point(x,y)
    @Test fun realS20ReleaseJumpDoesNotCauseReverseFling() {
        // Captured S20 gestures: -785px then -427px at release; +785px then -1185px.
        val upper = p(1600f,427f); val lower = p(1600f,1185f)
        assertEquals(upper, TouchReleasePolicy.resolve(upper,p(1600f,0f),3200,1440))
        assertEquals(lower, TouchReleasePolicy.resolve(lower,p(1600f,0f),3200,1440))
        assertEquals(lower, TouchReleasePolicy.resolve(lower,p(0f,0f),3200,1440))
    }
    @Test fun nearbyFinalPointIsKept() {
        val last=p(500f,900f); val end=p(506f,914f)
        assertEquals(end, TouchReleasePolicy.resolve(last,end,1200,2608))
        assertEquals(last, TouchReleasePolicy.resolve(last,p(500f,600f),1200,2608))
        assertEquals(last, TouchReleasePolicy.resolve(last,last,1200,2608))
    }
    @Test fun malformedReleaseStillTerminatesAtLastValidPoint() {
        val last=p(100f,200f)
        assertEquals(last, TouchReleasePolicy.resolve(last,null,1200,2608))
        assertEquals(last, TouchReleasePolicy.resolve(last,p(Float.NaN,0f),1200,2608))
    }
}
