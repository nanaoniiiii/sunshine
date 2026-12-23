package com.alkaidlab.sunshine.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchReleasePolicyTest {
    private fun p(x: Float, y: Float) = TouchReleasePolicy.Point(x,y)
    @Test fun upAndDownDragMayNotJumpBackToStartOnRelease() {
        val top = p(500f,200f); val bottom = p(500f,900f)
        assertEquals(bottom, TouchReleasePolicy.resolve(top,bottom,top,1200,2608,12,true))
        assertEquals(top, TouchReleasePolicy.resolve(bottom,top,bottom,1200,2608,12,true))
    }
    @Test fun legitimateFinalMoveAndShortTapRemainUnchanged() {
        val start=p(500f,200f); val last=p(500f,900f); val final=p(500f,930f)
        assertEquals(final, TouchReleasePolicy.resolve(start,last,final,1200,2608,12,true))
        assertEquals(start, TouchReleasePolicy.resolve(start,p(500f,204f),start,1200,2608,2,true))
        assertEquals(start, TouchReleasePolicy.resolve(start,last,start,1200,2608,12,false))
        assertEquals(start, TouchReleasePolicy.resolve(start,p(500f,220f),start,1200,2608,2,true))
    }
    @Test fun malformedReleaseStillTerminatesAtLastValidPoint() {
        val start=p(0f,0f); val last=p(100f,200f)
        assertEquals(last, TouchReleasePolicy.resolve(start,last,null,1200,2608,3,true))
        assertEquals(last, TouchReleasePolicy.resolve(start,last,p(Float.NaN,0f),1200,2608,3,true))
    }
}
