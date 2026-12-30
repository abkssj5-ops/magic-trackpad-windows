package com.magictrackpad.windows.touch

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import com.magictrackpad.windows.bluetooth.TrackpadHidController
import com.magictrackpad.windows.hid.TrackpadSettings

/**
 * Ultra-low-latency native Android View requesting unbuffered touchscreen dispatch
 * directly from the digitizer IC (bypassing Compose's vsync-batched pointerInput queue).
 *
 * Ingests every MotionEvent historical sample using exact hardware event timestamps
 * into the millimeter-domain One-Euro filter, routes critical transitions vs coalescable
 * moves to the Bluetooth HID controller, and drives Apple Taptic–style haptics.
 */
@SuppressLint("ViewConstructor")
class MagicTrackpadSurfaceView(
    context: Context,
    private val hidController: TrackpadHidController,
    private val hapticEngine: HapticEngine,
    private val onVisualTouchesChanged: (List<VisualTouchPoint>) -> Unit,
    private val onGestureHintChanged: (ActiveGestureHint) -> Unit
) : View(context) {

    private val pipeline = PtpTouchPipeline()
    private var settings = TrackpadSettings()

    init {
        isClickable = false
        isFocusable = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_POINTER)
        }
    }

    fun applySettings(newSettings: TrackpadSettings) {
        settings = newSettings
        pipeline.updateSettings(newSettings)
    }

    fun setPhysicalClickButtonDown(down: Boolean, rightCorner: Boolean = false) {
        val nowMs = SystemClock.uptimeMillis()
        if (hidController.isPrecisionTouchpadMode()) {
            val result = pipeline.setExternalClickDown(down, rightCorner, nowMs)
            if (result.frame != null) {
                hidController.sendTouchpadFrame(result.frame, isCritical = true)
            }
            playHaptics(result.hapticEvents)
            onGestureHintChanged(result.gestureHint)
        } else {
            val result = pipeline.setExternalClickDown(down, rightCorner, nowMs)
            hidController.sendFallbackMouseReport(
                leftButton = down && !rightCorner,
                rightButton = down && rightCorner
            )
            playHaptics(result.hapticEvents)
            onGestureHintChanged(result.gestureHint)
        }
        onVisualTouchesChanged(pipeline.getVisualPoints(width.toFloat(), height.toFloat()))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            requestUnbufferedDispatch(event)
        }

        val kind = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> PointerEventKind.DOWN
            MotionEvent.ACTION_POINTER_DOWN -> PointerEventKind.POINTER_DOWN
            MotionEvent.ACTION_MOVE -> PointerEventKind.MOVE
            MotionEvent.ACTION_POINTER_UP -> PointerEventKind.POINTER_UP
            MotionEvent.ACTION_UP -> PointerEventKind.UP
            MotionEvent.ACTION_CANCEL -> PointerEventKind.CANCEL
            else -> return true
        }

        val w = width.toFloat()
        val h = height.toFloat()
        val pointerCount = event.pointerCount

        // Ingest intermediate hardware digitizer samples first for razor-accurate velocity filtering
        if (kind == PointerEventKind.MOVE && event.historySize > 0) {
            val histPointers = ArrayList<RawPointer>(pointerCount)
            for (hIdx in 0 until event.historySize) {
                histPointers.clear()
                for (p in 0 until pointerCount) {
                    histPointers.add(
                        RawPointer(
                            pointerId = event.getPointerId(p),
                            xPx = event.getHistoricalX(p, hIdx),
                            yPx = event.getHistoricalY(p, hIdx),
                            touchMajorPx = event.getHistoricalTouchMajor(p, hIdx),
                            sizeNormalized = event.getHistoricalSize(p, hIdx)
                        )
                    )
                }
                pipeline.feedHistoricalSample(
                    pointers = histPointers,
                    surfaceWidthPx = w,
                    surfaceHeightPx = h,
                    eventTimeMs = event.getHistoricalEventTime(hIdx)
                )
            }
        }

        val actionIndex = event.actionIndex
        val actionPointerId = if (actionIndex in 0 until pointerCount) {
            event.getPointerId(actionIndex)
        } else {
            -1
        }

        val pointers = ArrayList<RawPointer>(pointerCount)
        for (i in 0 until pointerCount) {
            pointers.add(
                RawPointer(
                    pointerId = event.getPointerId(i),
                    xPx = event.getX(i),
                    yPx = event.getY(i),
                    touchMajorPx = event.getTouchMajor(i),
                    sizeNormalized = event.getSize(i)
                )
            )
        }

        val eventTimeMs = event.eventTime

        if (hidController.isPrecisionTouchpadMode()) {
            val result = pipeline.processPtpEvent(
                kind = kind,
                actionPointerId = actionPointerId,
                pointers = pointers,
                surfaceWidthPx = w,
                surfaceHeightPx = h,
                eventTimeMs = eventTimeMs
            )

            if (result.frame != null) {
                hidController.sendTouchpadFrame(result.frame, isCritical = result.isCritical)
            }

            playHaptics(result.hapticEvents)
            onGestureHintChanged(result.gestureHint)
        } else {
            val result = pipeline.processPtpEvent(
                kind = kind,
                actionPointerId = actionPointerId,
                pointers = pointers,
                surfaceWidthPx = w,
                surfaceHeightPx = h,
                eventTimeMs = eventTimeMs
            )
            val fallbackEvents = pipeline.processFallbackMouseEvent(
                kind = kind,
                pointers = pointers,
                eventTimeMs = eventTimeMs
            )
            for (evt in fallbackEvents) {
                hidController.sendFallbackMouseReport(
                    leftButton = evt.leftButton,
                    rightButton = evt.rightButton,
                    deltaX = evt.deltaX,
                    deltaY = evt.deltaY,
                    wheel = evt.wheel
                )
            }
            playHaptics(result.hapticEvents)
            onGestureHintChanged(result.gestureHint)
        }

        if (settings.showTouchRipples) {
            onVisualTouchesChanged(pipeline.getVisualPoints(w, h))
        } else if (kind == PointerEventKind.UP || kind == PointerEventKind.CANCEL) {
            onVisualTouchesChanged(emptyList())
        }

        return true
    }

    private fun playHaptics(events: List<HapticEvent>) {
        if (events.isEmpty()) return
        for (evt in events) {
            hapticEngine.play(evt, settings.hapticIntensity)
        }
    }

    override fun onDetachedFromWindow() {
        pipeline.reset()
        super.onDetachedFromWindow()
    }
}
