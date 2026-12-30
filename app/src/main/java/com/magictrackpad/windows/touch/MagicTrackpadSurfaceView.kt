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
import com.magictrackpad.windows.hid.TransportMode
import com.magictrackpad.windows.usb.UsbTurboClient

/**
 * Ultra-low-latency native Android View requesting unbuffered touchscreen dispatch
 * directly from the digitizer IC.
 *
 * v1.2.1 UNIFIED MULTI-TOUCH CLICKPAD ARCHITECTURE:
 * The bottom LEFT CLICK / RIGHT CLICK press bar is tracked directly inside this SAME View's
 * MotionEvent stream (not a separate Compose overlay). That means holding Left Click with your
 * thumb while dragging/selecting text with your index finger NEVER triggers an Android
 * cross-view ACTION_CANCEL!
 */
@SuppressLint("ViewConstructor")
class MagicTrackpadSurfaceView(
    context: Context,
    private val hidController: TrackpadHidController,
    private val usbTurboClient: UsbTurboClient,
    private val hapticEngine: HapticEngine,
    private val onVisualTouchesChanged: (List<VisualTouchPoint>) -> Unit,
    private val onGestureHintChanged: (ActiveGestureHint) -> Unit,
    private val onClickBarStateChanged: (leftPressed: Boolean, rightPressed: Boolean) -> Unit,
    private val onToggleKeyboard: () -> Unit
) : View(context) {

    private val pipeline = PtpTouchPipeline()
    private var settings = TrackpadSettings()

    // Pointer IDs dedicated to holding the bottom Left / Right Clickpad bar
    private var leftClickPointerId: Int = -1
    private var rightClickPointerId: Int = -1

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

    private fun hitTestClickBar(xPx: Float, yPx: Float, w: Float, h: Float): ClickBarZone {
        val density = resources.displayMetrics.density
        val barWidthPx = 290f * density
        val barHeightPx = 44f * density
        val bottomMarginPx = 6f * density

        val leftEdge = (w - barWidthPx) * 0.5f
        val rightEdge = leftEdge + barWidthPx
        val topEdge = h - bottomMarginPx - barHeightPx

        if (yPx < topEdge || xPx < leftEdge || xPx > rightEdge) {
            return ClickBarZone.NONE
        }
        val splitX = leftEdge + (barWidthPx * 0.575f) // matches 1.35f : 1.0f visual ratio
        return if (xPx <= splitX) ClickBarZone.LEFT else ClickBarZone.RIGHT
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            requestUnbufferedDispatch(event)
        }

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return true

        val actionMasked = event.actionMasked
        val actionIndex = event.actionIndex
        val pointerCount = event.pointerCount
        val actionPointerId = if (actionIndex in 0 until pointerCount) {
            event.getPointerId(actionIndex)
        } else {
            -1
        }
        val eventTimeMs = event.eventTime

        // 1. Intercept pointers landing on or lifting from the integrated bottom Clickpad Bar
        when (actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (actionPointerId != -1) {
                    val zone = hitTestClickBar(event.getX(actionIndex), event.getY(actionIndex), w, h)
                    if (zone == ClickBarZone.LEFT && leftClickPointerId == -1) {
                        leftClickPointerId = actionPointerId
                        dispatchPhysicalClick(down = true, rightCorner = false, eventTimeMs = eventTimeMs)
                        return true
                    } else if (zone == ClickBarZone.RIGHT && rightClickPointerId == -1) {
                        rightClickPointerId = actionPointerId
                        dispatchPhysicalClick(down = true, rightCorner = true, eventTimeMs = eventTimeMs)
                        return true
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (actionPointerId != -1 && actionPointerId == leftClickPointerId) {
                    leftClickPointerId = -1
                    dispatchPhysicalClick(down = false, rightCorner = false, eventTimeMs = eventTimeMs)
                    if (actionMasked == MotionEvent.ACTION_UP && rightClickPointerId != -1) {
                        rightClickPointerId = -1
                        dispatchPhysicalClick(down = false, rightCorner = true, eventTimeMs = eventTimeMs)
                    }
                    return true
                }
                if (actionPointerId != -1 && actionPointerId == rightClickPointerId) {
                    rightClickPointerId = -1
                    dispatchPhysicalClick(down = false, rightCorner = true, eventTimeMs = eventTimeMs)
                    if (actionMasked == MotionEvent.ACTION_UP && leftClickPointerId != -1) {
                        leftClickPointerId = -1
                        dispatchPhysicalClick(down = false, rightCorner = false, eventTimeMs = eventTimeMs)
                    }
                    return true
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                if (leftClickPointerId != -1) {
                    leftClickPointerId = -1
                    dispatchPhysicalClick(down = false, rightCorner = false, eventTimeMs = eventTimeMs)
                }
                if (rightClickPointerId != -1) {
                    rightClickPointerId = -1
                    dispatchPhysicalClick(down = false, rightCorner = true, eventTimeMs = eventTimeMs)
                }
            }
        }

        // 2. Build filtered glass-surface pointer list (excluding any thumb holding the Clickpad bar)
        val glassPointers = ArrayList<RawPointer>(pointerCount)
        for (i in 0 until pointerCount) {
            val pid = event.getPointerId(i)
            if (pid == leftClickPointerId || pid == rightClickPointerId) continue
            glassPointers.add(
                RawPointer(
                    pointerId = pid,
                    xPx = event.getX(i),
                    yPx = event.getY(i),
                    touchMajorPx = event.getTouchMajor(i),
                    sizeNormalized = event.getSize(i)
                )
            )
        }

        // If only a clickpad thumb is moving (0 glass pointers), nothing for the touch pipeline to do
        if (glassPointers.isEmpty() && actionMasked != MotionEvent.ACTION_CANCEL) {
            return true
        }

        // Remap actionMasked cleanly when a clickpad thumb is simultaneously held
        val kind = when (actionMasked) {
            MotionEvent.ACTION_DOWN -> PointerEventKind.DOWN
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (glassPointers.size == 1) PointerEventKind.DOWN else PointerEventKind.POINTER_DOWN
            }
            MotionEvent.ACTION_MOVE -> PointerEventKind.MOVE
            MotionEvent.ACTION_POINTER_UP -> {
                if (glassPointers.size == 1) PointerEventKind.UP else PointerEventKind.POINTER_UP
            }
            MotionEvent.ACTION_UP -> PointerEventKind.UP
            MotionEvent.ACTION_CANCEL -> PointerEventKind.CANCEL
            else -> return true
        }

        // Ingest hardware historical samples for glass pointers only
        if (kind == PointerEventKind.MOVE && event.historySize > 0) {
            val histPointers = ArrayList<RawPointer>(glassPointers.size)
            for (hIdx in 0 until event.historySize) {
                histPointers.clear()
                for (p in 0 until pointerCount) {
                    val pid = event.getPointerId(p)
                    if (pid == leftClickPointerId || pid == rightClickPointerId) continue
                    histPointers.add(
                        RawPointer(
                            pointerId = pid,
                            xPx = event.getHistoricalX(p, hIdx),
                            yPx = event.getHistoricalY(p, hIdx),
                            touchMajorPx = event.getHistoricalTouchMajor(p, hIdx),
                            sizeNormalized = event.getHistoricalSize(p, hIdx)
                        )
                    )
                }
                if (histPointers.isNotEmpty()) {
                    pipeline.feedHistoricalSample(
                        pointers = histPointers,
                        surfaceWidthPx = w,
                        surfaceHeightPx = h,
                        eventTimeMs = event.getHistoricalEventTime(hIdx)
                    )
                }
            }
        }

        val result = pipeline.processPtpEvent(
            kind = kind,
            actionPointerId = actionPointerId,
            pointers = glassPointers,
            surfaceWidthPx = w,
            surfaceHeightPx = h,
            eventTimeMs = eventTimeMs
        )

        if (settings.transportMode == TransportMode.USB_TURBO) {
            if (result.usbFrame != null) {
                usbTurboClient.sendTouchFrame(result.usbFrame)
            }
        } else if (hidController.isPrecisionTouchpadMode()) {
            if (result.frame != null) {
                hidController.sendTouchpadFrame(result.frame, isCritical = result.isCritical)
            }
        } else {
            val fallbackEvents = pipeline.processFallbackMouseEvent(
                kind = kind,
                pointers = glassPointers,
                eventTimeMs = eventTimeMs
            )
            for (evt in fallbackEvents) {
                hidController.sendFallbackMouseReport(
                    leftButton = evt.leftButton || leftClickPointerId != -1,
                    rightButton = evt.rightButton || rightClickPointerId != -1,
                    deltaX = evt.deltaX,
                    deltaY = evt.deltaY,
                    wheel = evt.wheel
                )
            }
        }

        playHaptics(result.hapticEvents)
        onGestureHintChanged(result.gestureHint)
        if (result.toggleKeyboardRequested) {
            onToggleKeyboard()
        }

        if (settings.showTouchRipples) {
            onVisualTouchesChanged(pipeline.getVisualPoints(w, h))
        } else if (kind == PointerEventKind.UP || kind == PointerEventKind.CANCEL) {
            onVisualTouchesChanged(emptyList())
        }

        return true
    }

    private fun dispatchPhysicalClick(down: Boolean, rightCorner: Boolean, eventTimeMs: Long) {
        onClickBarStateChanged(leftClickPointerId != -1, rightClickPointerId != -1)
        val result = pipeline.setExternalClickDown(down, rightCorner, eventTimeMs)

        if (settings.transportMode == TransportMode.USB_TURBO) {
            if (result.usbFrame != null) {
                usbTurboClient.sendTouchFrame(result.usbFrame)
            }
        } else if (hidController.isPrecisionTouchpadMode()) {
            if (result.frame != null) {
                hidController.sendTouchpadFrame(result.frame, isCritical = true)
            }
        } else {
            hidController.sendFallbackMouseReport(
                leftButton = leftClickPointerId != -1,
                rightButton = rightClickPointerId != -1
            )
        }

        playHaptics(result.hapticEvents)
        onGestureHintChanged(result.gestureHint)
        if (result.toggleKeyboardRequested) {
            onToggleKeyboard()
        }
        onVisualTouchesChanged(pipeline.getVisualPoints(width.toFloat(), height.toFloat()))
    }

    private fun playHaptics(events: List<HapticEvent>) {
        if (events.isEmpty()) return
        for (evt in events) {
            hapticEngine.play(evt, settings.hapticIntensity)
        }
    }

    override fun onDetachedFromWindow() {
        leftClickPointerId = -1
        rightClickPointerId = -1
        pipeline.reset()
        super.onDetachedFromWindow()
    }

    private enum class ClickBarZone { NONE, LEFT, RIGHT }
}
