package com.magictrackpad.windows.touch

import com.magictrackpad.windows.hid.SmoothingLevel
import com.magictrackpad.windows.hid.TrackpadSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PtpTouchPipelineTest {

    @Test
    fun liftOffEmitsMandatoryTipSwitchFalseReleaseFrameBeforeRemoval() {
        val pipeline = PtpTouchPipeline(
            TrackpadSettings(smoothing = SmoothingLevel.RAW, palmRejectionEnabled = false)
        )

        val p0 = RawPointer(pointerId = 10, xPx = 500f, yPx = 300f, touchMajorPx = 40f, sizeNormalized = 0.05f)
        val downResult = pipeline.processPtpEvent(
            kind = PointerEventKind.DOWN,
            actionPointerId = 10,
            pointers = listOf(p0),
            surfaceWidthPx = 2000f,
            surfaceHeightPx = 1000f,
            timestampNanos = 1_000_000_000L
        )
        val downFrame = requireNotNull(downResult.frame)
        assertEquals(1, downFrame.contacts.size)
        assertTrue(downFrame.contacts[0].tipSwitch)
        assertTrue(downFrame.contacts[0].confidence)
        val allocatedId = downFrame.contacts[0].contactId

        // Lift off: MUST keep the same Contact ID, include it in contacts, and flip TipSwitch to false
        val upResult = pipeline.processPtpEvent(
            kind = PointerEventKind.UP,
            actionPointerId = 10,
            pointers = listOf(p0),
            surfaceWidthPx = 2000f,
            surfaceHeightPx = 1000f,
            timestampNanos = 1_020_000_000L
        )
        val upFrame = requireNotNull(upResult.frame)
        assertEquals(1, upFrame.contacts.size)
        assertEquals(allocatedId, upFrame.contacts[0].contactId)
        assertFalse("Lift-off frame must emit tipSwitch=false for Windows tap/inertia", upFrame.contacts[0].tipSwitch)
        assertTrue(upFrame.contacts[0].confidence)

        // After lift-off, active contacts should be empty
        assertTrue(pipeline.getVisualPoints(2000f, 1000f).isEmpty())
    }

    @Test
    fun palmTouchLatchesConfidenceFalseForWindowsNativeSuppression() {
        val pipeline = PtpTouchPipeline(
            TrackpadSettings(
                smoothing = SmoothingLevel.RAW,
                palmRejectionEnabled = true,
                palmMajorPxThreshold = 150f
            )
        )

        val palmPointer = RawPointer(
            pointerId = 1,
            xPx = 1000f,
            yPx = 500f,
            touchMajorPx = 240f,
            sizeNormalized = 0.25f
        )
        val res = pipeline.processPtpEvent(
            kind = PointerEventKind.DOWN,
            actionPointerId = 1,
            pointers = listOf(palmPointer),
            surfaceWidthPx = 2000f,
            surfaceHeightPx = 1000f,
            timestampNanos = 2_000_000_000L
        )
        val frame = requireNotNull(res.frame)
        assertFalse("Large palm touch must report Confidence = false", frame.contacts[0].confidence)

        // Even if touchMajor shrinks on a subsequent MOVE, Confidence stays latched false until lift
        val shrunk = palmPointer.copy(touchMajorPx = 50f)
        val moveRes = pipeline.processPtpEvent(
            kind = PointerEventKind.MOVE,
            actionPointerId = 1,
            pointers = listOf(shrunk),
            surfaceWidthPx = 2000f,
            surfaceHeightPx = 1000f,
            timestampNanos = 2_020_000_000L
        )
        assertFalse(requireNotNull(moveRes.frame).contacts[0].confidence)
    }

    @Test
    fun scanTimeStrictlyIncreasesEvenWhenTimestampsCollide() {
        val pipeline = PtpTouchPipeline()
        val t1 = pipeline.nextMonotonicScanTime(5_000_000_000L)
        val t2 = pipeline.nextMonotonicScanTime(5_000_000_000L) // Same timestamp
        val t3 = pipeline.nextMonotonicScanTime(5_000_050_000L) // < 100 us later
        assertEquals((t1 + 1) and 0xFFFF, t2)
        assertEquals((t2 + 1) and 0xFFFF, t3)
    }

    @Test
    fun multiFingerFiveContactsMaintainUniqueStableIds() {
        val pipeline = PtpTouchPipeline(TrackpadSettings(smoothing = SmoothingLevel.RAW))
        val pointers = (0 until 5).map { idx ->
            RawPointer(
                pointerId = 100 + idx,
                xPx = 300f + idx * 250f,
                yPx = 500f,
                touchMajorPx = 45f,
                sizeNormalized = 0.05f
            )
        }
        val res = pipeline.processPtpEvent(
            kind = PointerEventKind.POINTER_DOWN,
            actionPointerId = 104,
            pointers = pointers,
            surfaceWidthPx = 2400f,
            surfaceHeightPx = 1080f,
            timestampNanos = 3_000_000_000L
        )
        val frame = requireNotNull(res.frame)
        assertEquals(5, frame.contacts.size)
        assertEquals(5, frame.contacts.map { it.contactId }.toSet().size)
        assertNotNull(frame)
    }
}
