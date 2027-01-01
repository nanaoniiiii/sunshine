package com.alkaidlab.sunshine.service

import org.junit.Assert.*
import org.junit.Test

class RemoteCursorGeometryTest {
    @Test fun forwardAndInverseAgreeAcrossDisplaysAndRotations() {
        val cases = listOf(intArrayOf(2800,1752,2800,1752,1920,1080),
            intArrayOf(1752,2800,1752,2800,1920,1080), intArrayOf(2560,1440,1440,3168,1920,1080),
            intArrayOf(1080,2400,1080,2400,2560,1440), intArrayOf(1001,601,1001,601,1279,721))
        for ((dw,dh,cw,ch,tw,th) in cases.map { it.toList().let { l -> Six(l) } }) {
            for (turn in listOf(0,1,3)) for (fraction in listOf(.1f,.5f,.9f)) {
                val x = dw * fraction; val y = dh * (1f - fraction)
                val p = checkNotNull(RemoteCursorGeometry.fromDisplay(x,y,dw,dh,cw,ch))
                val target = checkNotNull(RemoteCursorGeometry.toTarget(p,cw,ch,tw,th,turn))
                // OpenGL top-origin differs by at most one pixel on odd letterbox margins.
                val top = th - target.viewport.y - target.viewport.height
                val actual = CaptureGeometry.mapCapturedPosition(target.x, target.y + target.viewport.y - top,
                    dw,dh,cw,ch,tw,th,turn)
                assertEquals(x,actual.first,.02f); assertEquals(y,actual.second,.02f)
            }
        }
    }
    private class Six(val l: List<Int>) {
        operator fun component1()=l[0]; operator fun component2()=l[1]
        operator fun component3()=l[2]; operator fun component4()=l[3]
        operator fun component5()=l[4]; operator fun component6()=l[5]
    }
    @Test fun rejectsStaleCaptureDimensionsAndNonFinitePoints() {
        assertNull(RemoteCursorGeometry.fromDisplay(Float.NaN,0f,100,100,100,100))
        assertNull(RemoteCursorGeometry.toTarget(RemoteCursorGeometry.Point(20f,20f,100,100),200,100,1920,1080,0))
        assertNull(RemoteCursorGeometry.toTarget(RemoteCursorGeometry.Point(Float.POSITIVE_INFINITY,20f,100,100),100,100,1920,1080,0))
    }
    @Test fun optInOnlyAndValidation() {
        assertFalse(StreamingSettings.from(emptyMap()).remoteCursorOverlay)
        assertTrue(StreamingSettings.from(mapOf("remote_cursor_overlay" to "true")).remoteCursorOverlay)
        assertNotNull(StreamingSettings.validate(mapOf("remote_cursor_overlay" to "maybe")))
    }
}
