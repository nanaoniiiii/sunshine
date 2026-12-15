package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.usb.PogoPointer
import com.alkaidlab.sunshine.usb.UsbPointerOrientation
import org.junit.Assert.*
import org.junit.Test

class UsbPointerOrientationTest {
    @Test fun allTurnsPreserveIndependentAxesAndSigns() {
        assertEquals(12f to 5f, UsbPointerOrientation.delta(12f,5f,0))
        assertEquals(5f to -12f, UsbPointerOrientation.delta(12f,5f,1))
        assertEquals(-12f to -5f, UsbPointerOrientation.delta(12f,5f,2))
        assertEquals(-5f to 12f, UsbPointerOrientation.delta(12f,5f,3))
    }
    @Test fun pogoOneFingerRotatesOnceAndResetsOnOrientationChange() {
        val p=PogoPointer()
        p.abs(57, 42);p.abs(53,100);p.abs(54,200)
        assertEquals(PogoPointer.Frame(),p.frame(100,1))
        p.abs(54,250)
        assertEquals(PogoPointer.Frame(dx=50),p.frame(110,1))
        p.abs(53,80)
        assertEquals(PogoPointer.Frame(dy=20),p.frame(120,1))
        p.abs(54,280)
        assertEquals(PogoPointer.Frame(),p.frame(130,3))
        p.abs(54,310)
        assertEquals(PogoPointer.Frame(dx=-30),p.frame(140,3))
        p.abs(57,-1)
        assertEquals(0,p.frame(200,3).tap)
    }
    @Test fun pogoTapDoesNotRequireStream() {
        val p=PogoPointer()
        p.abs(57,1);p.abs(53,10);p.abs(54,20);p.frame(10,1)
        p.abs(57,-1)
        assertEquals(272,p.frame(80,1).tap)
    }
}
