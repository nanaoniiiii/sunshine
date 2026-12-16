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

    @Test fun physicalLeftDragTracksMovingFingerEvenWithPressingThumbInAllRotations() {
        for (rotation in 0..3) {
            val p = PogoPointer()
            p.abs(57, 42); p.abs(53, 100); p.abs(54, 200)
            p.frame(100, rotation)
            p.button(272, true)
            p.abs(47, 1); p.abs(57, 43); p.abs(53, 500); p.abs(54, 700)
            p.abs(47, 0); p.abs(53, 110); p.abs(54, 220)
            val (dx, dy) = UsbPointerOrientation.delta(10f, 20f, rotation)
            assertEquals(PogoPointer.Frame(dx = dx.toInt(), dy = dy.toInt()), p.frame(110, rotation))
            p.abs(53, 120); p.abs(54, 240)
            assertEquals(PogoPointer.Frame(dx = dx.toInt(), dy = dy.toInt()), p.frame(120, rotation))
            p.button(272, false)
            p.abs(54, 440)
            val scrolled = p.frame(130, rotation)
            assertEquals(0, scrolled.dx)
            assertEquals(0, scrolled.dy)
            assertEquals(1, kotlin.math.abs(scrolled.wheel) + kotlin.math.abs(scrolled.hwheel))
            p.abs(57, -1); p.abs(47, 1); p.abs(57, -1)
            assertEquals(0, p.frame(140, rotation).tap)
        }
    }

    @Test fun physicalLeftHoldSurvivesAFrameWithoutContactAndDoesNotSynthesizeTap() {
        val p = PogoPointer()
        p.button(272, true)
        p.frame(100, 0)
        p.abs(57, 10); p.abs(53, 40); p.abs(54, 90)
        p.frame(110, 0)
        p.abs(53, 52)
        assertEquals(PogoPointer.Frame(dx = 12), p.frame(120, 0))
        p.button(272, false)
        p.abs(57, -1)
        assertEquals(0, p.frame(130, 0).tap)
    }

    private fun contact(p: PogoPointer, slot: Int, id: Int, x: Int = 100, y: Int = 200) {
        p.abs(47, slot); p.abs(57,id)
        if (id >= 0) { p.abs(53,x); p.abs(54,y) }
    }
    private fun move(p: PogoPointer, slot: Int, x: Int, y: Int) {
        p.abs(47,slot); p.abs(53,x); p.abs(54,y)
    }
    private fun firstTap(p: PogoPointer, rotation: Int) {
        contact(p,0,1)
        assertEquals(PogoPointer.Frame(),p.frame(100,rotation))
        contact(p,0,-1)
        assertEquals(PogoPointer.Frame(tap=272),p.frame(150,rotation))
    }

    @Test fun tapThenTapAndDragPressesBeforeMotionAndReleasesOnLiftInEveryRotation() {
        for (rotation in 0..3) {
            val p=PogoPointer()
            firstTap(p,rotation)
            contact(p,0,2)
            assertEquals(PogoPointer.Frame(drag=1),p.frame(250,rotation))
            move(p,0,170,230)
            val (dx,dy)=UsbPointerOrientation.delta(70f,30f,rotation)
            assertEquals(PogoPointer.Frame(dx=dx.toInt(),dy=dy.toInt()),p.frame(270,rotation))
            contact(p,1,3,500,500)
            move(p,0,180,240)
            val (dx2,dy2)=UsbPointerOrientation.delta(10f,10f,rotation)
            assertEquals(PogoPointer.Frame(dx=dx2.toInt(),dy=dy2.toInt()),p.frame(280,rotation))
            contact(p,1,-1); contact(p,0,-1)
            assertEquals(PogoPointer.Frame(drag=-1),p.frame(500,rotation))
            assertEquals(PogoPointer.Frame(),p.frame(510,rotation))
        }
    }

    @Test fun doubleClickWithoutMotionStillEmitsTwoClicksAndDoesNotArmThirdDrag() {
        val p=PogoPointer()
        firstTap(p,0)
        contact(p,0,2)
        assertEquals(PogoPointer.Frame(drag=1),p.frame(200,0))
        contact(p,0,-1)
        assertEquals(PogoPointer.Frame(drag=-1),p.frame(250,0))
        contact(p,0,3)
        assertEquals(PogoPointer.Frame(),p.frame(280,0))
        contact(p,0,-1)
        assertEquals(PogoPointer.Frame(tap=272),p.frame(320,0))
    }

    @Test fun expiredDoubleTapAndPhysicalButtonDoNotStartTapDrag() {
        val p=PogoPointer()
        firstTap(p,0)
        contact(p,0,2)
        assertEquals(PogoPointer.Frame(),p.frame(451,0))
        contact(p,0,-1)
        assertEquals(PogoPointer.Frame(tap=272),p.frame(500,0))
        p.button(273,true); contact(p,0,3)
        assertEquals(PogoPointer.Frame(),p.frame(550,0))
        move(p,0,130,220)
        assertEquals(PogoPointer.Frame(dx=30,dy=20),p.frame(560,0))
        p.button(273,false);contact(p,0,-1)
        assertEquals(PogoPointer.Frame(),p.frame(600,0))
    }

    @Test fun physicalClickTakesOverTapDragAndRotationCancelsSyntheticHold() {
        val p=PogoPointer()
        firstTap(p,0); contact(p,0,2)
        assertEquals(1,p.frame(200,0).drag)
        p.button(272,true); move(p,0,130,200)
        assertEquals(PogoPointer.Frame(dx=30,drag=-1),p.frame(220,0))
        p.button(272,false); contact(p,0,-1)
        assertEquals(PogoPointer.Frame(),p.frame(250,0))
        val rotated=PogoPointer()
        firstTap(rotated,0); contact(rotated,0,3)
        assertEquals(1,rotated.frame(200,0).drag)
        assertEquals(PogoPointer.Frame(drag=-1),rotated.frame(210,1))
        contact(rotated,0,-1)
        assertEquals(PogoPointer.Frame(),rotated.frame(250,1))
    }

    @Test fun twoAndThreeFingerTapsAndFourFingerRejection() {
        for (fingers in 2..4) {
            val p=PogoPointer()
            for (slot in 0 until fingers) contact(p,slot,slot+1,100+slot*120,200)
            p.frame(100,0)
            for (slot in (fingers-1) downTo 0) {
                contact(p,slot,-1)
                val frame=p.frame(120L+(fingers-slot)*10,0)
                if (slot==0) assertEquals(if(fingers==2) 273 else if(fingers==3) 274 else 0,frame.tap)
                else assertEquals(PogoPointer.Frame(),frame)
            }
        }
    }

    @Test fun scrollBothAxesAndLiftOneFingerDoesNotJumpOrClick() {
        val p=PogoPointer()
        contact(p,0,1);contact(p,1,2,300,400);p.frame(100,0)
        move(p,0,200,300);move(p,1,400,500)
        assertEquals(PogoPointer.Frame(wheel=1,hwheel=-1),p.frame(130,0))
        contact(p,1,-1);assertEquals(PogoPointer.Frame(),p.frame(140,0))
        move(p,0,300,400);assertEquals(PogoPointer.Frame(),p.frame(150,0))
        contact(p,0,-1);assertEquals(PogoPointer.Frame(),p.frame(160,0))
    }

    @Test fun opposingFingerMovementAndLongTouchNeverBecomeClicks() {
        val p=PogoPointer()
        contact(p,0,1);contact(p,1,2,400,200);p.frame(100,0)
        move(p,0,30,200);move(p,1,470,200)
        assertEquals(PogoPointer.Frame(),p.frame(130,0))
        contact(p,0,-1);contact(p,1,-1)
        assertEquals(PogoPointer.Frame(),p.frame(150,0))
        contact(p,0,3);p.frame(200,0);contact(p,0,-1)
        assertEquals(PogoPointer.Frame(),p.frame(500,0))
    }

    @Test fun resetDropsPendingDoubleTapAndSyntheticHold() {
        val p=PogoPointer()
        firstTap(p,0);contact(p,0,2);assertEquals(1,p.frame(200,0).drag)
        p.reset()
        assertEquals(PogoPointer.Frame(),p.frame(210,0))
        contact(p,0,3);assertEquals(PogoPointer.Frame(),p.frame(220,0))
    }

    @Test fun naturalScrollFollowsFingersOnEachAxisInAllFourRotations() {
        // Raw Pogo deltas that correspond to visually right and down in each rotation.
        val right = listOf(100 to 0, 0 to 100, -100 to 0, 0 to -100)
        val down = listOf(0 to 100, -100 to 0, 0 to -100, 100 to 0)
        for (rotation in 0..3) {
            for ((raw, expected) in listOf(
                right[rotation] to PogoPointer.Frame(hwheel=-1),
                down[rotation] to PogoPointer.Frame(wheel=1),
                (-right[rotation].first to -right[rotation].second) to PogoPointer.Frame(hwheel=1),
                (-down[rotation].first to -down[rotation].second) to PogoPointer.Frame(wheel=-1)
            )) {
                val p=PogoPointer()
                contact(p,0,1,300,300); contact(p,1,2,500,500)
                p.frame(100,rotation)
                move(p,0,300+raw.first,300+raw.second)
                move(p,1,500+raw.first,500+raw.second)
                assertEquals("rotation=$rotation raw=$raw",expected,p.frame(120,rotation))
                contact(p,0,-1);contact(p,1,-1)
                assertEquals(PogoPointer.Frame(),p.frame(140,rotation))
            }
        }
    }
}
