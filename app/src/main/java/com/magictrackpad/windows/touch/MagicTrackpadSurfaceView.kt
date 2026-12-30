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
 * Ultra-low-latency native Android View that requests unbuffered touchscreen dispatch
 * directly from the digitizer (bypassing Compose's vsync-batched pointerInput queue)
 * for true 120Hz–240Hz Windows Precision Touchpad smoothness.
 */
@SuppressLint("ViewConstructor")
class MagicTrackpadSurfaceView(
    context: Context,
    private val hidController: TrackpadHidController,
    private val hapticEngine: HapticEngine,
    private val onVisualTouchesChanged: (List<VisualTouchPoint>) -> Unit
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

    fun setPhysicalClickButtonDown(down: Boolean) {
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        if (hidController.isPrecisionTouchpadMode()) {
            val frame = pipeline.setExternalClickDown(down, nowNanos)
            if (frame != null) {
                hidController.sendTouchpadFrame(frame)
            }
        } else {
            pipeline.setExternalClickDown(down, nowNanos)
            hidController.sendFallbackMouseReport(leftButton = down, rightButton = false)
        }

        if (settings.hapticsEnabled) {
            if (down) hapticEngine.clickDown() else hapticEngine.clickRelease()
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

        val actionIndex = event.actionIndex
        val actionPointerId = if (actionIndex in 0 until event.pointerCount) {
            event.getPointerId(actionIndex)
        } else {
            -1
        }

        val pointerCount = event.pointerCount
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

        val timestampNanos = SystemClock.elapsedRealtimeNanos()
        val w = width.toFloat()
        val h = height.toFloat()

        if (hidController.isPrecisionTouchpadMode()) {
            val result = pipeline.processPtpEvent(
                kind = kind,
                actionPointerId = actionPointerId,
                pointers = pointers,
                surfaceWidthPx = w,
                surfaceHeightPx = h,
                timestampNanos = timestampNanos
            )

            if (result.frame != null) {
                hidController.sendTouchpadFrame(result.frame)
            }

            if (settings.hapticsEnabled) {
                when (result.clickTransition) {
                    ClickTransition.DOWN -> hapticEngine.clickDown()
                    ClickTransition.FORCE_DOWN -> hapticEngine.forceClick()
                    ClickTransition.RELEASE -> hapticEngine.clickRelease()
                    ClickTransition.NONE -> Unit
                }
            }
        } else {
            // Keep PTP pipeline updated for ripples even when in Fallback Mouse mode
            pipeline.processPtpEvent(
                kind = kind,
                actionPointerId = actionPointerId,
                pointers = pointers,
                surfaceWidthPx = w,
                surfaceHeightPx = h,
                timestampNanos = timestampNanos
            )
            val fallbackEvents = pipeline.processFallbackMouseEvent(
                kind = kind,
                pointers = pointers,
                timestampNanos = timestampNanos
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
        }

        if (settings.showTouchRipples) {
            onVisualTouchesChanged(pipeline.getVisualPoints(w, h))
        } else if (kind == PointerEventKind.UP || kind == PointerEventKind.CANCEL) {
            onVisualTouchesChanged(emptyList())
        }

        return true
    }

    override fun onDetachedFromWindow() {
        pipeline.reset()
        super.onDetachedFromWindow()
    }
}
