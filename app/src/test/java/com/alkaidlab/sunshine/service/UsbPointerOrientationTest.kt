package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.usb.PogoPointer
import com.alkaidlab.sunshine.usb.UsbSwipe
import com.alkaidlab.sunshine.usb.UsbSwipeActions
import android.view.KeyEvent
import com.alkaidlab.sunshine.usb.PointerClickPulse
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
        assertEquals(0,p.frame(80,1).tap)
        assertEquals(272,p.flushTap(431))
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
            assertEquals(2, kotlin.math.abs(scrolled.wheel) + kotlin.math.abs(scrolled.hwheel))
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
        assertEquals(PogoPointer.Frame(),p.frame(150,rotation))
        assertEquals(501L,p.nextTapDeadline)
    }

    @Test fun tapThenTapAndDragPressesBeforeMotionAndReleasesOnLiftInEveryRotation() {
        for (rotation in 0..3) {
            val p=PogoPointer()
            firstTap(p,rotation)
            contact(p,0,2)
            assertEquals(PogoPointer.Frame(),p.frame(250,rotation))
            move(p,0,170,230)
            val (dx,dy)=UsbPointerOrientation.delta(70f,30f,rotation)
            assertEquals(PogoPointer.Frame(dx=dx.toInt(),dy=dy.toInt(),drag=1),p.frame(270,rotation))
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
        assertEquals(PogoPointer.Frame(),p.frame(200,0))
        contact(p,0,-1)
        assertEquals(PogoPointer.Frame(tap=272,clickCount=2),p.frame(250,0))
        contact(p,0,3)
        assertEquals(PogoPointer.Frame(),p.frame(280,0))
        contact(p,0,-1)
        assertEquals(PogoPointer.Frame(),p.frame(320,0))
        assertEquals(272,p.flushTap(671))
    }

    @Test fun expiredDoubleTapAndPhysicalButtonDoNotStartTapDrag() {
        val p=PogoPointer()
        firstTap(p,0)
        assertEquals(272,p.flushTap(501))
        contact(p,0,2)
        assertEquals(PogoPointer.Frame(),p.frame(551,0))
        contact(p,0,-1)
        assertEquals(PogoPointer.Frame(),p.frame(600,0))
        p.button(273,true); contact(p,0,3)
        assertEquals(PogoPointer.Frame(),p.frame(650,0))
        move(p,0,130,220)
        assertEquals(PogoPointer.Frame(dx=30,dy=20),p.frame(660,0))
        p.button(273,false);contact(p,0,-1)
        assertEquals(PogoPointer.Frame(),p.frame(700,0))
    }

    @Test fun physicalClickTakesOverTapDragAndRotationCancelsSyntheticHold() {
        val p=PogoPointer()
        firstTap(p,0); contact(p,0,2)
        assertEquals(0,p.frame(200,0).drag)
        move(p,0,160,200); assertEquals(1,p.frame(215,0).drag)
        p.button(272,true); move(p,0,190,200)
        assertEquals(PogoPointer.Frame(dx=30,drag=-1),p.frame(220,0))
        p.button(272,false); contact(p,0,-1)
        assertEquals(PogoPointer.Frame(),p.frame(250,0))
        val rotated=PogoPointer()
        firstTap(rotated,0); contact(rotated,0,3)
        assertEquals(0,rotated.frame(200,0).drag)
        move(rotated,0,160,200); assertEquals(1,rotated.frame(205,0).drag)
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
        assertEquals(PogoPointer.Frame(wheel=2,hwheel=-2),p.frame(130,0))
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
        firstTap(p,0);contact(p,0,2);assertEquals(0,p.frame(200,0).drag)
        move(p,0,160,200);assertEquals(1,p.frame(210,0).drag)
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
                right[rotation] to PogoPointer.Frame(hwheel=-2),
                down[rotation] to PogoPointer.Frame(wheel=2),
                (-right[rotation].first to -right[rotation].second) to PogoPointer.Frame(hwheel=2),
                (-down[rotation].first to -down[rotation].second) to PogoPointer.Frame(wheel=-2)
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

    @Test fun ordinaryLightTapSurvivesSensorJitterAndTrackingIdRefresh() {
        val p=PogoPointer()
        contact(p,0,1);p.frame(100,1)
        for (i in 1..20) {
            val x=100+if(i%2==0) 0 else 3
            move(p,0,x,200)
            p.frame(100L+i*4,1)
        }
        // Same nearby contact on a firmware ID refresh: no jump and no lost tap.
        contact(p,0,2,103,200)
        assertEquals(PogoPointer.Frame(),p.frame(190,1))
        contact(p,0,-1)
        assertEquals(PogoPointer.Frame(),p.frame(210,1))
        assertEquals(0,p.flushTap(560))
        assertEquals(272,p.flushTap(561))
        // A separate single tap remains a single click.
        contact(p,0,3);p.frame(650,1);contact(p,0,-1)
        assertEquals(PogoPointer.Frame(),p.frame(720,1))
        assertEquals(272,p.flushTap(1071))
    }

    @Test fun realMovementReturningToOriginDoesNotBecomeTap() {
        val p=PogoPointer()
        contact(p,0,1);p.frame(100,0)
        move(p,0,180,200);p.frame(120,0)
        move(p,0,100,200);p.frame(140,0)
        contact(p,0,-1)
        assertEquals(PogoPointer.Frame(),p.frame(160,0))
    }

    @Test fun clickPulseKeepsButtonDownUntilDeadlineAndCanBeReleasedBeforeDrag() {
        val pulse=PointerClickPulse()
        assertEquals(Long.MAX_VALUE,pulse.nextDeadline)
        pulse.press(272,100)
        assertEquals(setOf(272),pulse.buttons)
        assertEquals(130L,pulse.nextDeadline)
        assertEquals(emptyList<Int>(),pulse.due(129))
        assertEquals(listOf(272),pulse.due(130))
        assertTrue(pulse.release(272))
        assertFalse(pulse.release(272))
        assertEquals(Long.MAX_VALUE,pulse.nextDeadline)
        pulse.press(272,200);pulse.press(273,210)
        assertEquals(230L,pulse.nextDeadline)
        assertTrue(pulse.release(272)) // finish first click before second contact starts drag
        assertEquals(setOf(273),pulse.buttons)
        assertEquals(240L,pulse.nextDeadline)
    }

    @Test fun sequentialTwoFingerLandingAndLiftNeverMovesPointer() {
        for (rotation in 0..3) {
            val p=PogoPointer()
            contact(p,0,1,300,300);p.frame(100,rotation)
            move(p,0,310,315)
            assertEquals(PogoPointer.Frame(),p.frame(112,rotation))
            contact(p,1,2,500,500)
            assertEquals(PogoPointer.Frame(),p.frame(125,rotation))
            move(p,0,310,415);move(p,1,500,600)
            val scroll=p.frame(150,rotation)
            assertEquals(0,scroll.dx);assertEquals(0,scroll.dy)
            assertEquals(2,kotlin.math.abs(scroll.wheel)+kotlin.math.abs(scroll.hwheel))
            contact(p,1,-1);p.frame(160,rotation)
            move(p,0,330,435)
            assertEquals(PogoPointer.Frame(),p.frame(170,rotation))
            contact(p,0,-1)
            assertEquals(PogoPointer.Frame(),p.frame(180,rotation))
        }
    }

    @Test fun recentSingleTapDoesNotTurnSequentialTwoFingerScrollIntoDrag() {
        val p=PogoPointer();firstTap(p,0)
        contact(p,0,2);assertEquals(PogoPointer.Frame(),p.frame(200,0))
        move(p,0,110,210);assertEquals(PogoPointer.Frame(),p.frame(210,0))
        contact(p,1,3,300,400);assertEquals(PogoPointer.Frame(tap=272),p.frame(220,0))
        move(p,0,110,310);move(p,1,300,500)
        assertEquals(PogoPointer.Frame(wheel=2),p.frame(250,0))
        contact(p,0,-1);contact(p,1,-1)
        assertEquals(PogoPointer.Frame(),p.frame(270,0))
    }

    @Test fun initialSmallOneFingerMoveIsDeliveredAfterChordWindowWithoutOngoingDelay() {
        val p=PogoPointer();contact(p,0,1);p.frame(100,0)
        move(p,0,110,200);assertEquals(PogoPointer.Frame(),p.frame(110,0))
        move(p,0,120,200);assertEquals(PogoPointer.Frame(dx=20),p.frame(145,0))
        move(p,0,125,200);assertEquals(PogoPointer.Frame(dx=5),p.frame(146,0))
    }

    @Test fun secondContactMustNotEmitClickUntilReleaseOrDragClassification() {
        val p=PogoPointer();firstTap(p,0)
        assertEquals(0,p.flushTap(250))
        contact(p,0,2);assertEquals(PogoPointer.Frame(),p.frame(250,0))
        assertEquals(Long.MAX_VALUE,p.nextTapDeadline)
        assertEquals(511L,p.nextDragDeadline)
        assertFalse(p.flushDrag(510))
        assertTrue(p.flushDrag(511))
        assertEquals(0,p.flushTap(600))
        move(p,0,140,200);assertEquals(PogoPointer.Frame(dx=40),p.frame(620,0))
        contact(p,0,-1);assertEquals(PogoPointer.Frame(drag=-1),p.frame(650,0))
        assertEquals(0,p.flushTap(1000))
    }

    @Test fun trueDoubleClickIsTwoSeparatedDownUpPulses() {
        val pulse=PointerClickPulse()
        pulse.press(272,100,2)
        assertEquals(setOf(272),pulse.buttons)
        pulse.advance(272,130)
        assertEquals(emptySet<Int>(),pulse.buttons)
        assertEquals(160L,pulse.nextDeadline)
        pulse.advance(272,160)
        assertEquals(setOf(272),pulse.buttons)
        pulse.advance(272,190)
        assertEquals(emptySet<Int>(),pulse.buttons)
        assertEquals(Long.MAX_VALUE,pulse.nextDeadline)
    }

    @Test fun repeatedTrackingIdAndPartialReportsAreNotFingerRelease() {
        val p=PogoPointer();contact(p,0,1);p.frame(100,0)
        p.abs(57,1) // repeated ID, no redundant axes
        assertEquals(PogoPointer.Frame(),p.frame(110,0))
        p.abs(57,2);p.abs(53,101) // new ID, Y arrives in a separate report
        assertEquals(PogoPointer.Frame(),p.frame(120,0))
        assertEquals(Long.MAX_VALUE,p.nextTapDeadline)
        p.abs(54,200);p.frame(130,0);contact(p,0,-1)
        assertEquals(PogoPointer.Frame(),p.frame(140,0))
        assertEquals(272,p.flushTap(491))
    }

    @Test fun reportedPalmIsIgnoredAndNeverBecomesClick() {
        val p=PogoPointer();contact(p,0,1,300,300);p.abs(55,2)
        assertEquals(PogoPointer.Frame(),p.frame(100,0))
        contact(p,0,-1);assertEquals(PogoPointer.Frame(),p.frame(150,0))
        assertEquals(0,p.flushTap(500))
        contact(p,0,2);p.frame(600,0)
        contact(p,1,3,400,500);p.abs(55,2);p.frame(610,0)
        contact(p,1,-1);contact(p,0,-1);p.frame(650,0)
        assertEquals(272,p.flushTap(1001))
    }

    @Test fun asymmetricPinchRemainsPinchEvenWithCentroidMotion() {
        val p=PogoPointer();contact(p,0,1,300,300);contact(p,1,2,500,300);p.frame(100,0)
        move(p,0,170,300);move(p,1,560,300)
        assertEquals(PogoPointer.Frame(),p.frame(120,0))
        // Subsequent translation may have a large centroid delta but the
        // gesture already locked as pinch and must not become scroll.
        move(p,0,170,500);move(p,1,560,500)
        assertEquals(PogoPointer.Frame(),p.frame(150,0))
        contact(p,0,-1);contact(p,1,-1)
        assertEquals(PogoPointer.Frame(),p.frame(180,0))
    }

    @Test fun slowTwoFingerScrollAccumulatesAndLocksWithoutClick() {
        val p=PogoPointer();contact(p,0,1,300,300);contact(p,1,2,500,300);p.frame(100,0)
        var wheels=0
        for(i in 1..20) {
            move(p,0,300,300+i*5);move(p,1,500,300+i*5)
            val frame=p.frame(100L+i*5,0)
            assertEquals(0,frame.dx);assertEquals(0,frame.dy)
            wheels+=frame.wheel
        }
        assertEquals(2,wheels)
        contact(p,0,-1);contact(p,1,-1)
        assertEquals(PogoPointer.Frame(),p.frame(220,0))
    }

    @Test fun slowSecondContactStartsDragAtSubMillimeterMovementInsteadOfBecomingDoubleClick() {
        val p=PogoPointer();firstTap(p,0)
        contact(p,0,2);assertEquals(PogoPointer.Frame(),p.frame(200,0))
        move(p,0,106,200);assertEquals(PogoPointer.Frame(),p.frame(206,0))
        move(p,0,112,200);assertEquals(PogoPointer.Frame(dx=12,drag=1),p.frame(212,0))
        move(p,0,115,200);assertEquals(PogoPointer.Frame(dx=3),p.frame(213,0))
        contact(p,0,-1);assertEquals(PogoPointer.Frame(drag=-1),p.frame(225,0))
        assertEquals(0,p.flushTap(600))
    }

    @Test fun secondTapJitterRemainsDoubleClickAndNeverStartsDrag() {
        val p=PogoPointer();firstTap(p,0)
        contact(p,0,2);p.frame(200,0)
        move(p,0,104,203);assertEquals(PogoPointer.Frame(),p.frame(220,0))
        contact(p,0,-1)
        assertEquals(PogoPointer.Frame(tap=272,clickCount=2),p.frame(240,0))
    }

    @Test fun shortScrollNeedsOnlyThreeMillimetersForFirstWheelStep() {
        val p=PogoPointer();contact(p,0,1,300,300);contact(p,1,2,500,300);p.frame(100,0)
        move(p,0,300,315);move(p,1,500,315)
        assertEquals(PogoPointer.Frame(),p.frame(105,0))
        move(p,0,300,345);move(p,1,500,345)
        assertEquals(PogoPointer.Frame(wheel=1),p.frame(115,0))
    }

    @Test fun realTabS8SlowerRetouchIntervalsStillDragWithoutPriorClick() {
        for (gap in listOf(266L,323L)) {
            val p=PogoPointer();firstTap(p,0)
            val secondAt=150L+gap
            assertEquals(0,p.flushTap(secondAt))
            contact(p,0,2);assertEquals(PogoPointer.Frame(),p.frame(secondAt,0))
            move(p,0,130,200)
            assertEquals(PogoPointer.Frame(dx=30,drag=1),p.frame(secondAt+15,0))
            contact(p,0,-1);assertEquals(PogoPointer.Frame(drag=-1),p.frame(secondAt+150,0))
            assertEquals(0,p.flushTap(secondAt+700))
        }
    }

    @Test fun threeAndFourFingerVerticalSwipesFollowDisplayRotationAndFireOnceOnFinalLift() {
        val up = listOf(0 to -180,180 to 0,0 to 180,-180 to 0)
        for (rotation in 0..3) for (count in 3..4) for (direction in listOf(1,-1)) {
            val p=PogoPointer()
            for (slot in 0 until count) contact(p,slot,slot+1,300+slot*80,500)
            assertEquals(PogoPointer.Frame(),p.frame(100,rotation))
            val (rawX,rawY)=up[rotation]
            for (slot in 0 until count) move(p,slot,300+slot*80+rawX*direction,500+rawY*direction)
            assertEquals(PogoPointer.Frame(),p.frame(150,rotation))
            for (slot in count-1 downTo 1) {
                contact(p,slot,-1);assertEquals(PogoPointer.Frame(),p.frame(160L+(count-slot)*5,rotation))
            }
            contact(p,0,-1)
            val expected=when(count) {
                3 -> if(direction==1) UsbSwipe.THREE_UP else UsbSwipe.THREE_DOWN
                else -> if(direction==1) UsbSwipe.FOUR_UP else UsbSwipe.FOUR_DOWN
            }
            assertEquals(PogoPointer.Frame(swipe=expected),p.frame(190,rotation))
            assertEquals(PogoPointer.Frame(),p.frame(200,rotation))
        }
    }

    @Test fun fourthFingerJoiningAnInitialThreeFingerContactChangesGestureCount() {
        val p=PogoPointer()
        for(slot in 0..2) contact(p,slot,slot+1,300+slot*80,500)
        p.frame(100,0)
        contact(p,3,4,540,500);p.frame(115,0)
        for(slot in 0..3) move(p,slot,300+slot*80,320)
        assertEquals(PogoPointer.Frame(),p.frame(150,0))
        for(slot in 0..3) contact(p,slot,-1)
        assertEquals(PogoPointer.Frame(swipe=UsbSwipe.FOUR_UP),p.frame(180,0))
    }

    @Test fun horizontalOrReversedMultiFingerMovementDoesNotTriggerSystemShortcut() {
        for(reversal in listOf(false,true)) {
            val p=PogoPointer()
            for(slot in 0..2) contact(p,slot,slot+1,300+slot*80,500)
            p.frame(100,0)
            for(slot in 0..2) move(p,slot,300+slot*80+if(reversal) 0 else 160,500+if(reversal) -180 else 0)
            p.frame(140,0)
            if(reversal) {
                for(slot in 0..2) move(p,slot,300+slot*80,480)
                p.frame(155,0)
            }
            for(slot in 0..2) contact(p,slot,-1)
            assertEquals(PogoPointer.Frame(),p.frame(180,0))
        }
    }

    @Test fun lateThirdFingerDuringEstablishedScrollDoesNotNavigate() {
        val p=PogoPointer()
        contact(p,0,1,300,500);contact(p,1,2,400,500);p.frame(100,0)
        move(p,0,300,400);move(p,1,400,400);p.frame(150,0)
        contact(p,2,3,500,400);p.frame(300,0)
        for(slot in 0..2) move(p,slot,300+slot*100,200)
        p.frame(350,0)
        for(slot in 0..2) contact(p,slot,-1)
        assertEquals(PogoPointer.Frame(),p.frame(370,0))
    }

    @Test fun nativeAndGuestGesturesUseSeparateShortcutTargets() {
        assertEquals(listOf(KeyEvent.KEYCODE_APP_SWITCH), UsbSwipeActions.androidKeys(UsbSwipe.THREE_UP))
        assertEquals(listOf(KeyEvent.KEYCODE_HOME),UsbSwipeActions.androidKeys(UsbSwipe.THREE_DOWN))
        assertEquals(UsbSwipeActions.GuestChord("W",listOf("META")),UsbSwipeActions.guestChord(UsbSwipe.THREE_UP))
        assertEquals(UsbSwipeActions.GuestChord("F12",listOf("CTRL")),UsbSwipeActions.guestChord(UsbSwipe.THREE_DOWN))
        assertEquals(UsbSwipeActions.GuestChord("UP",listOf("META","CTRL")),UsbSwipeActions.guestChord(UsbSwipe.FOUR_UP))
        assertEquals(UsbSwipeActions.GuestChord("DOWN",listOf("META","CTRL")),UsbSwipeActions.guestChord(UsbSwipe.FOUR_DOWN))
        assertEquals(true,UsbSwipeActions.guestFocus("mCurrentFocus=Window{abc u0 com.droiddeck.launcher/com.droiddeck.launcher.SessionActivity}"))
        assertEquals(false,UsbSwipeActions.guestFocus("mCurrentFocus=Window{abc u0 com.sec.android.app.launcher/.Launcher}"))
        assertNull(UsbSwipeActions.guestFocus("mCurrentFocus=null"))
    }
}
