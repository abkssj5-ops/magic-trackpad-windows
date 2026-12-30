package com.magictrackpad.windows.touch

import com.magictrackpad.windows.hid.SmoothingLevel
import com.magictrackpad.windows.hid.TrackpadSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PtpTouchPipelineTest {

    @Test
    fun liftOffEmitsMandatoryTipSwitchFalseReleaseFrameAndTapHaptic() {
        val pipeline = PtpTouchPipeline(
            TrackpadSettings(
                smoothing = SmoothingLevel.RAW,
                palmRejectionEnabled = false,
                edgeGuardPercent = 0f
            )
        )

        val p0 = RawPointer(pointerId = 10, xPx = 1000f, yPx = 500f, touchMajorPx = 40f, sizeNormalized = 0.05f)
        val downResult = pipeline.processPtpEvent(
            kind = PointerEventKind.DOWN,
            actionPointerId = 10,
            pointers = listOf(p0),
            surfaceWidthPx = 2000f,
            surfaceHeightPx = 1000f,
            eventTimeMs = 1000L
        )
        val downFrame = requireNotNull(downResult.frame)
        assertTrue(downResult.isCritical)
        assertEquals(1, downFrame.contacts.size)
        assertTrue(downFrame.contacts[0].tipSwitch)
        assertTrue(downFrame.contacts[0].confidence)
        val allocatedId = downFrame.contacts[0].contactId

        // Lift off quickly (< 215 ms, < 3.5 mm travel) -> mandatory tipSwitch=false + TAP_1_FINGER haptic
        val upResult = pipeline.processPtpEvent(
            kind = PointerEventKind.UP,
            actionPointerId = 10,
            pointers = listOf(p0),
            surfaceWidthPx = 2000f,
            surfaceHeightPx = 1000f,
            eventTimeMs = 1080L
        )
        val upFrame = requireNotNull(upResult.frame)
        assertTrue(upResult.isCritical)
        assertEquals(1, upFrame.contacts.size)
        assertEquals(allocatedId, upFrame.contacts[0].contactId)
        assertFalse("Lift-off frame must emit tipSwitch=false", upFrame.contacts[0].tipSwitch)
        assertTrue("Clean 1-finger tap must trigger TAP_1_FINGER haptic", HapticEvent.TAP_1_FINGER in upResult.hapticEvents)
        assertTrue(pipeline.getVisualPoints(2000f, 1000f).isEmpty())
    }

    @Test
    fun curvedEdgeGuardSuppressesBezelTouchesCompletely() {
        val pipeline = PtpTouchPipeline(
            TrackpadSettings(
                smoothing = SmoothingLevel.RAW,
                edgeGuardPercent = 0.06f // 120px on 2000px width, 60px on 1000px height
            )
        )

        // Touch lands on curved left waterfall edge (x=30px < 120px)
        val edgeTouch = RawPointer(pointerId = 5, xPx = 30f, yPx = 500f, touchMajorPx = 50f, sizeNormalized = 0.05f)
        val downRes = pipeline.processPtpEvent(
            kind = PointerEventKind.DOWN,
            actionPointerId = 5,
            pointers = listOf(edgeTouch),
            surfaceWidthPx = 2000f,
            surfaceHeightPx = 1000f,
            eventTimeMs = 2000L
        )
        assertNull("Bezel-originating touch must not emit any HID frame to Windows", downRes.frame)
        assertEquals(ActiveGestureHint.EDGE_GUARD, downRes.gestureHint)

        // Even dragging inward stays suppressed for that accidental edge touch's lifetime
        val dragRes = pipeline.processPtpEvent(
            kind = PointerEventKind.MOVE,
            actionPointerId = 5,
            pointers = listOf(edgeTouch.copy(xPx = 400f)),
            surfaceWidthPx = 2000f,
            surfaceHeightPx = 1000f,
            eventTimeMs = 2030L
        )
        assertNull(dragRes.frame)
    }

    @Test
    fun forcePressDisabledByDefaultPreventsAccidentalPhantomClicks() {
        val pipeline = PtpTouchPipeline(TrackpadSettings(edgeGuardPercent = 0f))
        val p0 = RawPointer(pointerId = 1, xPx = 1000f, yPx = 500f, touchMajorPx = 45f, sizeNormalized = 0.04f)
        pipeline.processPtpEvent(PointerEventKind.DOWN, 1, listOf(p0), 2000f, 1000f, 1000L)

        // Finger rolls and size spikes 3x -> MUST NOT fire Button 1 when forcePressEnabled=false
        val rolled = p0.copy(sizeNormalized = 0.14f)
        val moveRes = pipeline.processPtpEvent(PointerEventKind.MOVE, 1, listOf(rolled), 2000f, 1000f, 1030L)
        val frame = requireNotNull(moveRes.frame)
        assertFalse("Default settings must never trigger phantom Force Press click", frame.buttonDown)
    }

    @Test
    fun millimeterFilterDeadbandEliminatesSubPixelRestingJitter() {
        val filter = OneEuroFilter2D(
            minCutoffHz = SmoothingLevel.MAGIC.minCutoffHz,
            beta = SmoothingLevel.MAGIC.beta,
            deadbandMm = SmoothingLevel.MAGIC.deadbandMm
        )
        val (x0, y0) = filter.filter(50.0f, 40.0f, 1.000)
        // Tiny 0.05 mm capacitive tremor stays completely locked on anchor
        val (x1, y1) = filter.filter(50.05f, 40.04f, 1.011)
        assertEquals(x0, x1, 1e-4f)
        assertEquals(y0, y1, 1e-4f)

        // Real intentional 3 mm motion breaks deadband cleanly
        val (x2, _) = filter.filter(53.0f, 40.0f, 1.022)
        assertTrue(x2 > x0 + 0.15f)
    }

    @Test
    fun twoFingerScrollFiresMicroDetentAndMultiFingerEngageFiresGestureHaptics() {
        val pipeline = PtpTouchPipeline(
            TrackpadSettings(
                smoothing = SmoothingLevel.RAW,
                edgeGuardPercent = 0f,
                scrollDetentsEnabled = true,
                gestureHapticsEnabled = true
            )
        )

        val f1 = RawPointer(1, 800f, 400f, 40f, 0.05f)
        val f2 = RawPointer(2, 1000f, 400f, 40f, 0.05f)
        pipeline.processPtpEvent(PointerEventKind.DOWN, 1, listOf(f1), 2000f, 1000f, 1000L)
        pipeline.processPtpEvent(PointerEventKind.POINTER_DOWN, 2, listOf(f1, f2), 2000f, 1000f, 1010L)

        // Move both fingers downward together by ~120 px (~7.8 mm > 5 mm detent spacing)
        val scrollRes = pipeline.processPtpEvent(
            PointerEventKind.MOVE,
            1,
            listOf(f1.copy(yPx = 520f), f2.copy(yPx = 520f)),
            2000f,
            1000f,
            1030L
        )
        assertEquals(ActiveGestureHint.SCROLL_2F, scrollRes.gestureHint)
        assertTrue("2-finger scroll must emit SCROLL_DETENT haptic", HapticEvent.SCROLL_DETENT in scrollRes.hapticEvents)

        // Add 3rd finger -> GESTURE_3_FINGER haptic
        val f3 = RawPointer(3, 1200f, 520f, 40f, 0.05f)
        val res3 = pipeline.processPtpEvent(
            PointerEventKind.POINTER_DOWN,
            3,
            listOf(f1.copy(yPx = 520f), f2.copy(yPx = 520f), f3),
            2000f,
            1000f,
            1045L
        )
        assertTrue(HapticEvent.GESTURE_3_FINGER in res3.hapticEvents)

        // Add 4th finger -> GESTURE_4_FINGER haptic
        val f4 = RawPointer(4, 1400f, 520f, 40f, 0.05f)
        val res4 = pipeline.processPtpEvent(
            PointerEventKind.POINTER_DOWN,
            4,
            listOf(f1.copy(yPx = 520f), f2.copy(yPx = 520f), f3, f4),
            2000f,
            1000f,
            1060L
        )
        assertTrue(HapticEvent.GESTURE_4_FINGER in res4.hapticEvents)
    }

    @Test
    fun palmTouchLatchesConfidenceFalseForWindowsNativeSuppression() {
        val pipeline = PtpTouchPipeline(
            TrackpadSettings(
                smoothing = SmoothingLevel.RAW,
                palmRejectionEnabled = true,
                palmMajorPxThreshold = 150f,
                edgeGuardPercent = 0f
            )
        )

        val palmPointer = RawPointer(1, 1000f, 500f, touchMajorPx = 240f, sizeNormalized = 0.25f)
        val res = pipeline.processPtpEvent(PointerEventKind.DOWN, 1, listOf(palmPointer), 2000f, 1000f, 2000L)
        assertFalse(requireNotNull(res.frame).contacts[0].confidence)

        val shrunk = palmPointer.copy(touchMajorPx = 50f)
        val moveRes = pipeline.processPtpEvent(PointerEventKind.MOVE, 1, listOf(shrunk), 2000f, 1000f, 2020L)
        assertFalse(requireNotNull(moveRes.frame).contacts[0].confidence)
    }

    @Test
    fun threeFingerQuickTapTogglesFlatKeyboardWhileThreeFingerDragDoesNot() {
        val pipeline = PtpTouchPipeline(
            TrackpadSettings(smoothing = SmoothingLevel.RAW, edgeGuardPercent = 0f)
        )
        val f1 = RawPointer(1, 700f, 500f, 40f, 0.05f)
        val f2 = RawPointer(2, 950f, 500f, 40f, 0.05f)
        val f3 = RawPointer(3, 1200f, 500f, 40f, 0.05f)

        pipeline.processPtpEvent(PointerEventKind.DOWN, 1, listOf(f1), 2000f, 1000f, 1000L)
        pipeline.processPtpEvent(PointerEventKind.POINTER_DOWN, 2, listOf(f1, f2), 2000f, 1000f, 1010L)
        pipeline.processPtpEvent(PointerEventKind.POINTER_DOWN, 3, listOf(f1, f2, f3), 2000f, 1000f, 1020L)

        // Quick 3-finger lift (< 270ms, 0 travel) -> MUST toggle keyboard
        val tapRes = pipeline.processPtpEvent(PointerEventKind.UP, 1, listOf(f1), 2000f, 1000f, 1120L)
        assertTrue("3-finger quick tap should toggle Flat Keyboard", tapRes.toggleKeyboardRequested)

        // 3-finger drag (moves > 15 mm) -> MUST NOT toggle keyboard
        pipeline.processPtpEvent(PointerEventKind.DOWN, 1, listOf(f1), 2000f, 1000f, 2000L)
        pipeline.processPtpEvent(PointerEventKind.POINTER_DOWN, 2, listOf(f1, f2), 2000f, 1000f, 2010L)
        pipeline.processPtpEvent(PointerEventKind.POINTER_DOWN, 3, listOf(f1, f2, f3), 2000f, 1000f, 2020L)
        pipeline.processPtpEvent(
            PointerEventKind.MOVE,
            1,
            listOf(f1.copy(xPx = 1050f), f2.copy(xPx = 1300f), f3.copy(xPx = 1550f)),
            2000f,
            1000f,
            2080L
        )
        val dragUpRes = pipeline.processPtpEvent(PointerEventKind.UP, 1, listOf(f1.copy(xPx = 1050f)), 2000f, 1000f, 2120L)
        assertFalse("3-finger drag must NOT accidentally toggle keyboard", dragUpRes.toggleKeyboardRequested)
    }

    @Test
    fun scanTimeStrictlyIncreasesEvenWhenHardwareTimestampsCollide() {
        val pipeline = PtpTouchPipeline()
        val t1 = pipeline.nextMonotonicScanTimeMs(5000L)
        val t2 = pipeline.nextMonotonicScanTimeMs(5000L)
        val t3 = pipeline.nextMonotonicScanTimeMs(5001L)
        assertEquals((t1 + 1) and 0xFFFF, t2)
        assertTrue(((t3 - t2) and 0xFFFF) in 1..20)
        assertNotNull(t3)
    }
}
