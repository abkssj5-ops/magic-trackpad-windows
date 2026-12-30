package com.magictrackpad.windows.touch

import com.magictrackpad.windows.hid.PtpContact
import com.magictrackpad.windows.hid.PtpFrame
import com.magictrackpad.windows.hid.PtpHidDescriptor
import com.magictrackpad.windows.hid.SmoothingLevel
import com.magictrackpad.windows.hid.TrackpadSettings
import com.magictrackpad.windows.hid.TransportMode
import com.magictrackpad.windows.usb.UsbContactMm
import com.magictrackpad.windows.usb.UsbTouchFrame
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Framework-independent snapshot of one finger from Android MotionEvent.
 */
data class RawPointer(
    val pointerId: Int,
    val xPx: Float,
    val yPx: Float,
    val touchMajorPx: Float,
    val sizeNormalized: Float
)

/**
 * Normalized touch event types passed into PtpTouchPipeline.
 */
enum class PointerEventKind {
    DOWN,
    POINTER_DOWN,
    MOVE,
    POINTER_UP,
    UP,
    CANCEL
}

/**
 * Live gesture hint shown subtly in the top HUD pill so you always know what Windows sees.
 */
enum class ActiveGestureHint(val badge: String) {
    IDLE(""),
    POINTER("1F"),
    SCROLL_2F("2F SCROLL"),
    PINCH_2F("2F ZOOM"),
    GESTURE_3F("3F"),
    GESTURE_4F("4F"),
    GESTURE_5F("5F"),
    CLICK_HELD("CLICK"),
    EDGE_GUARD("EDGE GUARD")
}

/**
 * Visual representation of an active contact for Compose ripple rendering.
 */
data class VisualTouchPoint(
    val contactId: Int,
    val xFraction: Float,
    val yFraction: Float,
    val isPalmRejected: Boolean,
    val isClicking: Boolean
)

/**
 * Output of processing a touch event in Fallback Mouse Mode.
 */
data class FallbackMouseEvent(
    val leftButton: Boolean,
    val rightButton: Boolean,
    val deltaX: Int,
    val deltaY: Int,
    val wheel: Int = 0
)

/**
 * Result of one PTP pipeline step.
 *
 * @property frame HID frame to transmit, or null if paced/suppressed.
 * @property isCritical True for DOWN/UP/CANCEL/CLICK transitions (MUST NEVER be dropped by BT coalescing).
 *                      False for pure MOVE frames (safe to coalesce to latest frame on BT TX thread).
 * @property hapticEvents Zero or more tactile events to fire on the phone's linear motor.
 * @property gestureHint Live gesture badge for the HUD.
 */
data class PtpProcessResult(
    val frame: PtpFrame?,
    val usbFrame: UsbTouchFrame? = null,
    val isCritical: Boolean = false,
    val hapticEvents: List<HapticEvent> = emptyList(),
    val gestureHint: ActiveGestureHint = ActiveGestureHint.IDLE,
    val toggleKeyboardRequested: Boolean = false
)

/**
 * Core high-frequency multi-touch engine translating raw Android touchscreen events
 * into Windows Precision Touchpad (PTP) 2-Contact Hybrid-Mode HID frames.
 *
 * v1.1.0 upgrades for 95%+ Apple Magic Trackpad feel:
 *  1. Millimeter-domain One-Euro filter with resting micro-deadband (eliminates jitter without lag).
 *  2. Hardware digitizer timestamping + MotionEvent historical sample ingestion.
 *  3. Strict curved-bezel Edge Guard: touches landing in the outer waterfall edge inset are
 *     completely suppressed for their lifetime (eliminates accidental edge taps on S22 Ultra),
 *     while gestures starting inside the active glass track seamlessly all the way to the edge.
 *  4. Full Apple Taptic–style tactile cue detection (1F tap, 2F right-click tap, 3F/4F engage,
 *     and 2F coherent scroll micro-detents).
 */
class PtpTouchPipeline(
    private var settings: TrackpadSettings = TrackpadSettings()
) {
    companion object {
        const val PHYSICAL_WIDTH_MM: Float = PtpHidDescriptor.PHYSICAL_MAX_X_TENTH_MM / 10f   // 130.0 mm
        const val PHYSICAL_HEIGHT_MM: Float = PtpHidDescriptor.PHYSICAL_MAX_Y_TENTH_MM / 10f // 81.3 mm
        private const val COUNTS_PER_MM_X: Float = PtpHidDescriptor.LOGICAL_MAX_X / PHYSICAL_WIDTH_MM
        private const val COUNTS_PER_MM_Y: Float = PtpHidDescriptor.LOGICAL_MAX_Y / PHYSICAL_HEIGHT_MM

        private const val TAP_1F_MAX_DURATION_MS = 215L
        private const val TAP_1F_MAX_TRAVEL_MM = 3.5f
        private const val TAP_2F_MAX_DURATION_MS = 250L
        private const val TAP_2F_MAX_TRAVEL_MM = 5.5f
        private const val SCROLL_DETENT_SPACING_MM = 5.0f
    }

    private data class TrackedContact(
        val androidPointerId: Int,
        val hidContactId: Int,
        var xMm: Float,
        var yMm: Float,
        var prevXMm: Float,
        var prevYMm: Float,
        val initialXMm: Float,
        val initialYMm: Float,
        var xPx: Float,
        var yPx: Float,
        val initialSize: Float,
        var confidence: Boolean,
        var tipSwitch: Boolean,
        val filter: OneEuroFilter2D?
    )

    private val activeContacts = LinkedHashMap<Int, TrackedContact>()
    private val suppressedEdgePointers = HashSet<Int>()
    private var nextHidContactId = 0

    private var lastScanTime100Us = -1
    private var lastMoveEmitMs = 0L

    // Clickpad button state
    private var externalClickButtonDown = false
    private var externalRightCornerClick = false
    private var forcePressClickDown = false

    // Gesture & tactile feedback session trackers
    private var sessionStartMs = 0L
    private var sessionMaxConfidentFingers = 0
    private var sessionMaxTravelMm = 0f
    private var sessionHadClick = false
    private var gesture3HapticFired = false
    private var gesture4HapticFired = false
    private var scrollDetentAccumMm = 0f
    private var lastGestureHint = ActiveGestureHint.IDLE

    // Fallback mouse mode state (used only when Windows is still in Mouse mode 0x00)
    private var fallbackPrevX = 0f
    private var fallbackPrevY = 0f
    private var fallbackDownTimeMs = 0L
    private var fallbackMaxFingers = 0
    private var fallbackMovedDistance = 0f
    private var fallbackScrollAccumulator = 0f
    private var fallbackTracking = false

    fun updateSettings(newSettings: TrackpadSettings) {
        settings = newSettings
    }

    fun isClickDown(): Boolean = externalClickButtonDown || forcePressClickDown

    /**
     * External physical click button (bottom Clickpad Left / Right press bar).
     * Emits an immediate critical frame so Windows registers the click transition with zero lag.
     */
    fun setExternalClickDown(
        down: Boolean,
        rightCorner: Boolean,
        eventTimeMs: Long
    ): PtpProcessResult {
        if (externalClickButtonDown == down && (!down || externalRightCornerClick == rightCorner)) {
            return PtpProcessResult(frame = null)
        }
        externalClickButtonDown = down
        externalRightCornerClick = if (down) rightCorner else false
        if (down) sessionHadClick = true

        val scanTime = nextMonotonicScanTimeMs(eventTimeMs)
        val frame = buildCurrentFrame(scanTime)
        val usbFrame = buildCurrentUsbFrame(kind = null, eventTimeMs = eventTimeMs)
        val haptic = if (down) HapticEvent.CLICK_DOWN else HapticEvent.CLICK_RELEASE
        val hint = if (down) ActiveGestureHint.CLICK_HELD else computeGestureHint()
        lastGestureHint = hint

        return PtpProcessResult(
            frame = frame,
            usbFrame = usbFrame,
            isCritical = true,
            hapticEvents = listOf(haptic),
            gestureHint = hint
        )
    }

    /**
     * Feeds an intermediate hardware MotionEvent historical sample into each active contact's
     * millimeter One-Euro filter so velocity estimation stays razor-accurate without emitting
     * redundant Bluetooth packets.
     */
    fun feedHistoricalSample(
        pointers: List<RawPointer>,
        surfaceWidthPx: Float,
        surfaceHeightPx: Float,
        eventTimeMs: Long
    ) {
        if (surfaceWidthPx <= 1f || surfaceHeightPx <= 1f) return
        val timestampSec = eventTimeMs / 1000.0
        for (raw in pointers) {
            if (raw.pointerId in suppressedEdgePointers) continue
            updateExistingContact(raw, surfaceWidthPx, surfaceHeightPx, timestampSec)
        }
    }

    /**
     * Processes one raw multi-touch event into a Windows PTP Hybrid-Mode frame + tactile cues.
     */
    fun processPtpEvent(
        kind: PointerEventKind,
        actionPointerId: Int,
        pointers: List<RawPointer>,
        surfaceWidthPx: Float,
        surfaceHeightPx: Float,
        eventTimeMs: Long
    ): PtpProcessResult {
        if (surfaceWidthPx <= 1f || surfaceHeightPx <= 1f) {
            return PtpProcessResult(frame = null)
        }

        val timestampSec = eventTimeMs / 1000.0
        val haptics = ArrayList<HapticEvent>(2)
        val prevForceDown = forcePressClickDown

        when (kind) {
            PointerEventKind.DOWN, PointerEventKind.POINTER_DOWN -> {
                val wasEmpty = activeContacts.isEmpty()
                var hitEdgeGuard = false

                for (raw in pointers) {
                    if (raw.pointerId in suppressedEdgePointers) continue
                    if (!activeContacts.containsKey(raw.pointerId)) {
                        // Strict curved-bezel Edge Guard: completely suppress touches originating on the curved edge
                        if (isOriginatingInEdgeGuard(raw, surfaceWidthPx, surfaceHeightPx)) {
                            suppressedEdgePointers.add(raw.pointerId)
                            hitEdgeGuard = true
                            continue
                        }
                        if (activeContacts.size >= PtpHidDescriptor.MAX_CONTACTS) continue

                        val (rawXMm, rawYMm) = mapToMillimeters(raw.xPx, raw.yPx, surfaceWidthPx, surfaceHeightPx)
                        val isPalm = settings.palmRejectionEnabled &&
                            raw.touchMajorPx > settings.palmMajorPxThreshold
                        val filter = createFilterForSettings()
                        val filtered = filter?.filter(rawXMm, rawYMm, timestampSec)
                        val xMm = (filtered?.first ?: rawXMm).coerceIn(0f, PHYSICAL_WIDTH_MM)
                        val yMm = (filtered?.second ?: rawYMm).coerceIn(0f, PHYSICAL_HEIGHT_MM)

                        activeContacts[raw.pointerId] = TrackedContact(
                            androidPointerId = raw.pointerId,
                            hidContactId = allocateHidContactId(),
                            xMm = xMm,
                            yMm = yMm,
                            prevXMm = xMm,
                            prevYMm = yMm,
                            initialXMm = xMm,
                            initialYMm = yMm,
                            xPx = raw.xPx,
                            yPx = raw.yPx,
                            initialSize = raw.sizeNormalized.coerceAtLeast(0.01f),
                            confidence = !isPalm,
                            tipSwitch = true,
                            filter = filter
                        )
                    } else {
                        updateExistingContact(raw, surfaceWidthPx, surfaceHeightPx, timestampSec)
                    }
                }

                // If the only new touch was blocked by the curved-edge guard, emit nothing to Windows!
                if (activeContacts.isEmpty()) {
                    val hint = if (hitEdgeGuard) ActiveGestureHint.EDGE_GUARD else ActiveGestureHint.IDLE
                    lastGestureHint = hint
                    return PtpProcessResult(frame = null, gestureHint = hint)
                }

                if (wasEmpty) {
                    resetGestureSession(eventTimeMs)
                }

                val confidentCount = activeContacts.values.count { it.confidence && it.tipSwitch }
                if (confidentCount > sessionMaxConfidentFingers) {
                    sessionMaxConfidentFingers = confidentCount
                }

                // Fire tactile engage cues when 3 or 4 confident fingers lock in
                if (settings.gestureHapticsEnabled) {
                    if (confidentCount == 3 && !gesture3HapticFired) {
                        gesture3HapticFired = true
                        haptics.add(HapticEvent.GESTURE_3_FINGER)
                    } else if (confidentCount >= 4 && !gesture4HapticFired) {
                        gesture4HapticFired = true
                        haptics.add(HapticEvent.GESTURE_4_FINGER)
                    }
                }

                val scanTime = nextMonotonicScanTimeMs(eventTimeMs)
                lastMoveEmitMs = eventTimeMs
                val hint = computeGestureHint()
                lastGestureHint = hint
                return PtpProcessResult(
                    frame = buildCurrentFrame(scanTime),
                    usbFrame = buildCurrentUsbFrame(kind = kind, eventTimeMs = eventTimeMs),
                    isCritical = true,
                    hapticEvents = haptics,
                    gestureHint = hint
                )
            }

            PointerEventKind.MOVE -> {
                if (activeContacts.isEmpty()) {
                    return PtpProcessResult(frame = null, gestureHint = lastGestureHint)
                }

                for (raw in pointers) {
                    if (raw.pointerId in suppressedEdgePointers) continue
                    updateExistingContact(raw, surfaceWidthPx, surfaceHeightPx, timestampSec)
                }

                // Track maximum finger travel for clean tap vs drag discrimination
                for (c in activeContacts.values) {
                    val travel = hypot(c.xMm - c.initialXMm, c.yMm - c.initialYMm)
                    if (travel > sessionMaxTravelMm) sessionMaxTravelMm = travel
                }

                // Evaluate coherent 2-finger scroll vs pinch-to-zoom & optional tactile scroll detents
                val (twoFingerHint, scrollTickFired) = evaluateTwoFingerMotion()
                if (scrollTickFired && settings.scrollDetentsEnabled) {
                    haptics.add(HapticEvent.SCROLL_DETENT)
                }

                // Optional Force Press (OFF by default to prevent accidental clicks!)
                val forceHaptic = evaluateForcePress(pointers, prevForceDown)
                if (forceHaptic != HapticEvent.NONE) {
                    haptics.add(forceHaptic)
                }

                val isCriticalTransition = forceHaptic != HapticEvent.NONE
                // USB 120Hz Turbo streams uncapped at full digitizer rate (up to 240Hz); Bluetooth caps cleanly to maxReportHz
                val effectiveHz = if (settings.transportMode == TransportMode.USB_TURBO) {
                    240
                } else {
                    settings.maxReportHz.coerceIn(60, 144)
                }
                val minIntervalMs = 1000L / effectiveHz
                val shouldEmit = isCriticalTransition || (eventTimeMs - lastMoveEmitMs) >= minIntervalMs

                val hint = twoFingerHint ?: computeGestureHint()
                lastGestureHint = hint

                if (!shouldEmit) {
                    return PtpProcessResult(
                        frame = null,
                        usbFrame = null,
                        isCritical = false,
                        hapticEvents = haptics,
                        gestureHint = hint
                    )
                }

                val scanTime = nextMonotonicScanTimeMs(eventTimeMs)
                lastMoveEmitMs = eventTimeMs
                return PtpProcessResult(
                    frame = buildCurrentFrame(scanTime),
                    usbFrame = buildCurrentUsbFrame(kind = PointerEventKind.MOVE, eventTimeMs = eventTimeMs),
                    isCritical = isCriticalTransition,
                    hapticEvents = haptics,
                    gestureHint = hint
                )
            }

            PointerEventKind.POINTER_UP, PointerEventKind.UP -> {
                // Clean up suppressed edge pointers first
                if (kind == PointerEventKind.UP) {
                    suppressedEdgePointers.clear()
                } else if (suppressedEdgePointers.remove(actionPointerId)) {
                    // Lifted pointer was never sent to Windows — nothing to release!
                    return PtpProcessResult(frame = null, gestureHint = computeGestureHint())
                }

                if (activeContacts.isEmpty()) {
                    lastGestureHint = ActiveGestureHint.IDLE
                    return PtpProcessResult(frame = null, gestureHint = ActiveGestureHint.IDLE)
                }

                for (raw in pointers) {
                    if (raw.pointerId in suppressedEdgePointers) continue
                    updateExistingContact(raw, surfaceWidthPx, surfaceHeightPx, timestampSec)
                }

                // Mark lifted finger(s) TipSwitch = false for mandatory Windows PTP release packet
                if (kind == PointerEventKind.UP) {
                    for (contact in activeContacts.values) {
                        contact.tipSwitch = false
                    }
                    forcePressClickDown = false
                } else {
                    activeContacts[actionPointerId]?.tipSwitch = false
                    if (activeContacts.values.none { it.tipSwitch }) {
                        forcePressClickDown = false
                    }
                }

                val scanTime = nextMonotonicScanTimeMs(eventTimeMs)
                lastMoveEmitMs = eventTimeMs
                val releaseFrame = buildCurrentFrame(scanTime)
                val releaseUsbFrame = buildCurrentUsbFrame(kind = kind, eventTimeMs = eventTimeMs)

                // Remove lifted contacts AFTER generating the mandatory TipSwitch=0 frame
                val iterator = activeContacts.entries.iterator()
                while (iterator.hasNext()) {
                    if (!iterator.next().value.tipSwitch) {
                        iterator.remove()
                    }
                }

                // Fire crisp Taptic confirmation when a clean 1F/2F tap completes, or summon Flat Keyboard on 3F quick tap
                var toggleKeyboard = false
                if (activeContacts.isEmpty()) {
                    val durationMs = (eventTimeMs - sessionStartMs).coerceAtLeast(0L)
                    if (!sessionHadClick) {
                        if (sessionMaxConfidentFingers == 1 &&
                            durationMs <= TAP_1F_MAX_DURATION_MS &&
                            sessionMaxTravelMm <= TAP_1F_MAX_TRAVEL_MM
                        ) {
                            if (settings.tapHapticsEnabled) haptics.add(HapticEvent.TAP_1_FINGER)
                        } else if (sessionMaxConfidentFingers == 2 &&
                            durationMs <= TAP_2F_MAX_DURATION_MS &&
                            sessionMaxTravelMm <= TAP_2F_MAX_TRAVEL_MM
                        ) {
                            if (settings.tapHapticsEnabled) haptics.add(HapticEvent.TAP_2_FINGER)
                        } else if (sessionMaxConfidentFingers == 3 &&
                            durationMs <= 270L &&
                            sessionMaxTravelMm <= 6.5f
                        ) {
                            toggleKeyboard = true
                            if (settings.gestureHapticsEnabled) haptics.add(HapticEvent.GESTURE_3_FINGER)
                        }
                    }
                    scrollDetentAccumMm = 0f
                }

                if (prevForceDown && !forcePressClickDown) {
                    haptics.add(HapticEvent.CLICK_RELEASE)
                }

                val hint = if (activeContacts.isEmpty()) ActiveGestureHint.IDLE else computeGestureHint()
                lastGestureHint = hint
                return PtpProcessResult(
                    frame = releaseFrame,
                    usbFrame = releaseUsbFrame,
                    isCritical = true,
                    hapticEvents = haptics,
                    gestureHint = hint,
                    toggleKeyboardRequested = toggleKeyboard
                )
            }

            PointerEventKind.CANCEL -> {
                suppressedEdgePointers.clear()
                for (contact in activeContacts.values) {
                    contact.confidence = false
                    contact.tipSwitch = false
                }
                forcePressClickDown = false
                val scanTime = nextMonotonicScanTimeMs(eventTimeMs)
                val cancelFrame = if (activeContacts.isNotEmpty()) buildCurrentFrame(scanTime) else null
                val cancelUsbFrame = if (activeContacts.isNotEmpty()) buildCurrentUsbFrame(PointerEventKind.CANCEL, eventTimeMs) else null
                activeContacts.clear()
                scrollDetentAccumMm = 0f
                lastGestureHint = ActiveGestureHint.IDLE

                if (prevForceDown) haptics.add(HapticEvent.CLICK_RELEASE)
                return PtpProcessResult(
                    frame = cancelFrame,
                    usbFrame = cancelUsbFrame,
                    isCritical = true,
                    hapticEvents = haptics,
                    gestureHint = ActiveGestureHint.IDLE
                )
            }
        }
    }

    /**
     * Fallback relative mouse gesture translator used automatically when a host
     * keeps Input Mode = 0x00 (Mouse Mode) instead of switching to Precision Touchpad.
     */
    fun processFallbackMouseEvent(
        kind: PointerEventKind,
        pointers: List<RawPointer>,
        eventTimeMs: Long
    ): List<FallbackMouseEvent> {
        val out = ArrayList<FallbackMouseEvent>(2)
        when (kind) {
            PointerEventKind.DOWN -> {
                val p = pointers.firstOrNull() ?: return out
                fallbackPrevX = p.xPx
                fallbackPrevY = p.yPx
                fallbackDownTimeMs = eventTimeMs
                fallbackMaxFingers = pointers.size
                fallbackMovedDistance = 0f
                fallbackScrollAccumulator = 0f
                fallbackTracking = true
            }

            PointerEventKind.POINTER_DOWN -> {
                fallbackMaxFingers = maxOf(fallbackMaxFingers, pointers.size)
                fallbackPrevX = pointers.map { it.xPx }.average().toFloat()
                fallbackPrevY = pointers.map { it.yPx }.average().toFloat()
            }

            PointerEventKind.MOVE -> {
                if (!fallbackTracking || pointers.isEmpty()) return out
                val avgX = pointers.map { it.xPx }.average().toFloat()
                val avgY = pointers.map { it.yPx }.average().toFloat()
                val dx = avgX - fallbackPrevX
                val dy = avgY - fallbackPrevY
                fallbackPrevX = avgX
                fallbackPrevY = avgY
                fallbackMovedDistance += hypot(dx, dy)

                if (pointers.size == 1 && fallbackMaxFingers == 1) {
                    val mx = (dx * 0.65f).roundToInt().coerceIn(-127, 127)
                    val my = (dy * 0.65f).roundToInt().coerceIn(-127, 127)
                    if (mx != 0 || my != 0) {
                        out.add(
                            FallbackMouseEvent(
                                leftButton = externalClickButtonDown,
                                rightButton = false,
                                deltaX = mx,
                                deltaY = my
                            )
                        )
                    }
                } else if (pointers.size >= 2) {
                    fallbackScrollAccumulator += dy * 0.08f
                    val ticks = fallbackScrollAccumulator.toInt()
                    if (ticks != 0) {
                        fallbackScrollAccumulator -= ticks
                        out.add(
                            FallbackMouseEvent(
                                leftButton = false,
                                rightButton = false,
                                deltaX = 0,
                                deltaY = 0,
                                wheel = ticks.coerceIn(-127, 127)
                            )
                        )
                    }
                }
            }

            PointerEventKind.UP -> {
                val durationMs = (eventTimeMs - fallbackDownTimeMs).coerceAtLeast(0L)
                if (fallbackTracking && durationMs <= 220L && fallbackMovedDistance < 28f) {
                    val isRightTap = fallbackMaxFingers >= 2
                    out.add(FallbackMouseEvent(!isRightTap, isRightTap, 0, 0))
                    out.add(FallbackMouseEvent(false, false, 0, 0))
                }
                fallbackTracking = false
                fallbackMaxFingers = 0
            }

            PointerEventKind.POINTER_UP, PointerEventKind.CANCEL -> {
                if (kind == PointerEventKind.CANCEL) {
                    fallbackTracking = false
                    fallbackMaxFingers = 0
                }
            }
        }
        return out
    }

    fun getVisualPoints(surfaceWidthPx: Float, surfaceHeightPx: Float): List<VisualTouchPoint> {
        if (surfaceWidthPx <= 1f || surfaceHeightPx <= 1f) return emptyList()
        return activeContacts.values.map { contact ->
            VisualTouchPoint(
                contactId = contact.hidContactId,
                xFraction = (contact.xPx / surfaceWidthPx).coerceIn(0f, 1f),
                yFraction = (contact.yPx / surfaceHeightPx).coerceIn(0f, 1f),
                isPalmRejected = !contact.confidence,
                isClicking = isClickDown()
            )
        }
    }

    fun reset() {
        activeContacts.clear()
        suppressedEdgePointers.clear()
        externalClickButtonDown = false
        externalRightCornerClick = false
        forcePressClickDown = false
        fallbackTracking = false
        scrollDetentAccumMm = 0f
        lastGestureHint = ActiveGestureHint.IDLE
    }

    /**
     * Maps phone screen coordinates inside the active glass box onto physical millimeters
     * [0..130.0 mm] x [0..81.3 mm] preserving equal 1:1 physical X/Y scaling.
     */
    internal fun mapToMillimeters(
        xPx: Float,
        yPx: Float,
        widthPx: Float,
        heightPx: Float
    ): Pair<Float, Float> {
        val guard = settings.edgeGuardPercent.coerceIn(0f, 0.14f)
        val activeLeft = widthPx * guard
        val activeTop = heightPx * guard
        val activeWidth = (widthPx * (1f - 2f * guard)).coerceAtLeast(1f)
        val activeHeight = (heightPx * (1f - 2f * guard)).coerceAtLeast(1f)

        val relX = (xPx - activeLeft).coerceIn(0f, activeWidth)
        val relY = (yPx - activeTop).coerceIn(0f, activeHeight)

        val targetAspect = PHYSICAL_WIDTH_MM / PHYSICAL_HEIGHT_MM
        val activeAspect = activeWidth / activeHeight

        val xMm: Float
        val yMm: Float
        if (activeAspect > targetAspect) {
            val scaleMmPerPx = PHYSICAL_WIDTH_MM / activeWidth
            val usedHeightMm = activeHeight * scaleMmPerPx
            val offsetY = (PHYSICAL_HEIGHT_MM - usedHeightMm) * 0.5f
            xMm = relX * scaleMmPerPx
            yMm = offsetY + relY * scaleMmPerPx
        } else {
            val scaleMmPerPx = PHYSICAL_HEIGHT_MM / activeHeight
            val usedWidthMm = activeWidth * scaleMmPerPx
            val offsetX = (PHYSICAL_WIDTH_MM - usedWidthMm) * 0.5f
            xMm = offsetX + relX * scaleMmPerPx
            yMm = relY * scaleMmPerPx
        }

        return xMm.coerceIn(0f, PHYSICAL_WIDTH_MM) to yMm.coerceIn(0f, PHYSICAL_HEIGHT_MM)
    }

    private fun isOriginatingInEdgeGuard(
        raw: RawPointer,
        widthPx: Float,
        heightPx: Float
    ): Boolean {
        val guard = settings.edgeGuardPercent.coerceIn(0f, 0.14f)
        if (guard <= 0.001f) return false
        val marginX = widthPx * guard
        val marginY = heightPx * guard
        return raw.xPx < marginX ||
            raw.xPx > (widthPx - marginX) ||
            raw.yPx < marginY ||
            raw.yPx > (heightPx - marginY)
    }

    private fun updateExistingContact(
        raw: RawPointer,
        widthPx: Float,
        heightPx: Float,
        timestampSec: Double
    ) {
        val contact = activeContacts[raw.pointerId] ?: return
        val (rawXMm, rawYMm) = mapToMillimeters(raw.xPx, raw.yPx, widthPx, heightPx)
        val filtered = contact.filter?.filter(rawXMm, rawYMm, timestampSec)
        val nextXMm = (filtered?.first ?: rawXMm).coerceIn(0f, PHYSICAL_WIDTH_MM)
        val nextYMm = (filtered?.second ?: rawYMm).coerceIn(0f, PHYSICAL_HEIGHT_MM)

        contact.prevXMm = contact.xMm
        contact.prevYMm = contact.yMm
        contact.xMm = nextXMm
        contact.yMm = nextYMm
        contact.xPx = raw.xPx
        contact.yPx = raw.yPx

        if (settings.palmRejectionEnabled && raw.touchMajorPx > settings.palmMajorPxThreshold) {
            contact.confidence = false
        }
    }

    private fun evaluateTwoFingerMotion(): Pair<ActiveGestureHint?, Boolean> {
        val confident = activeContacts.values.filter { it.confidence && it.tipSwitch }
        if (confident.size != 2) {
            scrollDetentAccumMm = 0f
            return null to false
        }

        val a = confident[0]
        val b = confident[1]
        val dax = a.xMm - a.prevXMm
        val day = a.yMm - a.prevYMm
        val dbx = b.xMm - b.prevXMm
        val dby = b.yMm - b.prevYMm

        val magA = hypot(dax, day)
        val magB = hypot(dbx, dby)
        if (magA < 0.02f && magB < 0.02f) {
            return ActiveGestureHint.SCROLL_2F to false
        }

        // Dot product > 0 means both fingers move together (scroll); < 0 means opposite (pinch-zoom)
        val dot = dax * dbx + day * dby
        if (dot >= 0f) {
            val centroidStepMm = hypot((dax + dbx) * 0.5f, (day + dby) * 0.5f)
            scrollDetentAccumMm += centroidStepMm
            if (scrollDetentAccumMm >= SCROLL_DETENT_SPACING_MM) {
                scrollDetentAccumMm -= SCROLL_DETENT_SPACING_MM
                return ActiveGestureHint.SCROLL_2F to true
            }
            return ActiveGestureHint.SCROLL_2F to false
        } else {
            scrollDetentAccumMm = 0f
            return ActiveGestureHint.PINCH_2F to false
        }
    }

    private fun evaluateForcePress(
        pointers: List<RawPointer>,
        prevForceDown: Boolean
    ): HapticEvent {
        if (!settings.forcePressEnabled || activeContacts.size != 1) {
            return HapticEvent.NONE
        }
        val raw = pointers.firstOrNull { it.pointerId !in suppressedEdgePointers } ?: return HapticEvent.NONE
        val contact = activeContacts[raw.pointerId] ?: return HapticEvent.NONE
        if (!contact.confidence) return HapticEvent.NONE

        val travelMm = hypot(contact.xMm - contact.initialXMm, contact.yMm - contact.initialYMm)
        val ratio = raw.sizeNormalized / contact.initialSize

        if (!prevForceDown) {
            if (travelMm < 2.2f && ratio >= settings.forcePressSizeRatio) {
                forcePressClickDown = true
                sessionHadClick = true
                return HapticEvent.FORCE_CLICK
            }
        } else if (ratio < (settings.forcePressSizeRatio * 0.78f)) {
            forcePressClickDown = false
            return HapticEvent.CLICK_RELEASE
        }
        return HapticEvent.NONE
    }

    private fun buildCurrentFrame(scanTime100Us: Int): PtpFrame {
        val contacts = activeContacts.values
            .take(PtpHidDescriptor.MAX_CONTACTS)
            .map { c ->
                PtpContact(
                    contactId = c.hidContactId,
                    tipSwitch = c.tipSwitch,
                    confidence = c.confidence,
                    x = (c.xMm * COUNTS_PER_MM_X).roundToInt().coerceIn(0, PtpHidDescriptor.LOGICAL_MAX_X),
                    y = (c.yMm * COUNTS_PER_MM_Y).roundToInt().coerceIn(0, PtpHidDescriptor.LOGICAL_MAX_Y)
                )
            }
            .toMutableList()

        // If user pressed the bottom-right physical Clickpad bar with no finger on the glass,
        // synthesize a brief bottom-right clickpad contact so Windows recognizes native right-click!
        if (contacts.isEmpty() && externalClickButtonDown && externalRightCornerClick) {
            contacts.add(
                PtpContact(
                    contactId = 15,
                    tipSwitch = true,
                    confidence = true,
                    x = (PtpHidDescriptor.LOGICAL_MAX_X * 0.88f).roundToInt(),
                    y = (PtpHidDescriptor.LOGICAL_MAX_Y * 0.90f).roundToInt()
                )
            )
        }

        return PtpFrame(
            contacts = contacts,
            scanTime100Us = scanTime100Us,
            buttonDown = externalClickButtonDown || forcePressClickDown
        )
    }

    private fun buildCurrentUsbFrame(kind: PointerEventKind?, eventTimeMs: Long): UsbTouchFrame {
        val contacts = activeContacts.values
            .take(PtpHidDescriptor.MAX_CONTACTS)
            .map { c ->
                UsbContactMm(
                    contactId = c.hidContactId,
                    confidence = c.confidence,
                    tipSwitch = c.tipSwitch,
                    xMm = c.xMm,
                    yMm = c.yMm
                )
            }
        val leftDown = (externalClickButtonDown && !externalRightCornerClick) || forcePressClickDown
        val rightDown = externalClickButtonDown && externalRightCornerClick
        return UsbTouchFrame(
            kind = kind,
            leftButtonDown = leftDown,
            rightButtonDown = rightDown,
            timestampMs = eventTimeMs,
            contacts = contacts
        )
    }

    private fun computeGestureHint(): ActiveGestureHint {
        if (isClickDown()) return ActiveGestureHint.CLICK_HELD
        val count = activeContacts.values.count { it.confidence && it.tipSwitch }
        return when {
            count <= 0 -> ActiveGestureHint.IDLE
            count == 1 -> ActiveGestureHint.POINTER
            count == 2 -> ActiveGestureHint.SCROLL_2F
            count == 3 -> ActiveGestureHint.GESTURE_3F
            count == 4 -> ActiveGestureHint.GESTURE_4F
            else -> ActiveGestureHint.GESTURE_5F
        }
    }

    private fun resetGestureSession(eventTimeMs: Long) {
        sessionStartMs = eventTimeMs
        sessionMaxConfidentFingers = 0
        sessionMaxTravelMm = 0f
        sessionHadClick = false
        gesture3HapticFired = false
        gesture4HapticFired = false
        scrollDetentAccumMm = 0f
    }

    private fun allocateHidContactId(): Int {
        val used = activeContacts.values.mapTo(HashSet()) { it.hidContactId }
        for (attempt in 0 until 15) { // Keep ID 15 reserved for synthetic right-corner click
            val candidate = (nextHidContactId + attempt) % 15
            if (candidate !in used) {
                nextHidContactId = (candidate + 1) % 15
                return candidate
            }
        }
        val fallback = nextHidContactId % 15
        nextHidContactId = (fallback + 1) % 15
        return fallback
    }

    private fun createFilterForSettings(): OneEuroFilter2D? {
        return when (settings.smoothing) {
            SmoothingLevel.RAW -> null
            else -> OneEuroFilter2D(
                minCutoffHz = settings.smoothing.minCutoffHz,
                beta = settings.smoothing.beta,
                deadbandMm = settings.smoothing.deadbandMm
            )
        }
    }

    internal fun nextMonotonicScanTimeMs(eventTimeMs: Long): Int {
        val rawTicks = ((eventTimeMs * 10L) and 0xFFFFL).toInt()
        val next = if (lastScanTime100Us < 0) {
            rawTicks
        } else if (rawTicks == lastScanTime100Us) {
            (lastScanTime100Us + 1) and 0xFFFF
        } else {
            val forwardDelta = (rawTicks - lastScanTime100Us) and 0xFFFF
            if (forwardDelta in 1..32767) rawTicks else (lastScanTime100Us + 1) and 0xFFFF
        }
        lastScanTime100Us = next
        return next
    }
}
