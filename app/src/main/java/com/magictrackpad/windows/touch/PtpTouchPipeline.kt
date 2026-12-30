package com.magictrackpad.windows.touch

import com.magictrackpad.windows.hid.PtpContact
import com.magictrackpad.windows.hid.PtpFrame
import com.magictrackpad.windows.hid.PtpHidDescriptor
import com.magictrackpad.windows.hid.SmoothingLevel
import com.magictrackpad.windows.hid.TrackpadSettings
import kotlin.math.abs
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
 * Core high-frequency multi-touch engine translating raw Android touchscreen events
 * into Windows Precision Touchpad (PTP) Parallel-Mode HID frames.
 *
 * Key Windows PTP parity invariants enforced here:
 *  1. Every active pointer gets a stable 4-bit HID Contact ID (0..15) for its entire lifetime.
 *  2. On finger lift-off (UP / POINTER_UP / CANCEL), the finger is emitted ONE final time
 *     with Tip Switch = false and still counted in Contact Count so Windows' native gesture
 *     engine accurately detects taps, multi-finger taps, and inertial scroll momentum.
 *  3. Scan Time advances strictly monotonically in 100-microsecond ticks (modulo 65536).
 *  4. Physical 1:1 X/Y aspect scaling maps the phone screen cleanly onto 130.0 x 81.3 mm
 *     so circular finger motion is never stretched into ovals on Windows.
 *  5. Palm & bezel-edge rejection sets Confidence = false (and latches it false until lift)
 *     so Windows suppresses palm touches natively without losing genuine fingers.
 */
class PtpTouchPipeline(
    private var settings: TrackpadSettings = TrackpadSettings()
) {
    private data class TrackedContact(
        val androidPointerId: Int,
        val hidContactId: Int,
        var xLogical: Int,
        var yLogical: Int,
        var xPx: Float,
        var yPx: Float,
        val initialXPx: Float,
        val initialYPx: Float,
        val initialSize: Float,
        var confidence: Boolean,
        var tipSwitch: Boolean,
        val filter: OneEuroFilter2D?
    )

    private val activeContacts = LinkedHashMap<Int, TrackedContact>()
    private var nextHidContactId = 0

    private var lastScanTime100Us = -1
    private var lastMoveEmitNanos = 0L

    // Clickpad button state (either external click button or full-surface force press)
    private var externalClickButtonDown = false
    private var forcePressClickDown = false

    // Fallback mouse mode state (used only when Windows is still in Mouse mode 0x00)
    private var fallbackPrevX = 0f
    private var fallbackPrevY = 0f
    private var fallbackDownTimeNanos = 0L
    private var fallbackMaxFingers = 0
    private var fallbackMovedDistance = 0f
    private var fallbackScrollAccumulator = 0f
    private var fallbackTracking = false

    fun updateSettings(newSettings: TrackpadSettings) {
        settings = newSettings
    }

    /**
     * External physical click button (e.g., dedicated click bar / thumb click zone).
     * Returns an immediate PtpFrame so Windows registers the click transition with zero lag.
     */
    fun setExternalClickDown(down: Boolean, timestampNanos: Long): PtpFrame? {
        if (externalClickButtonDown == down) return null
        externalClickButtonDown = down
        val scanTime = nextMonotonicScanTime(timestampNanos)
        return buildCurrentFrame(scanTime)
    }

    fun isClickDown(): Boolean = externalClickButtonDown || forcePressClickDown

    /**
     * Processes one raw multi-touch event and returns:
     *  - A PtpFrame ready for Bluetooth HID transmission (or null if throttled by report pacing)
     *  - Whether the physical click state just transitioned (down/up/force) for haptic feedback
     */
    fun processPtpEvent(
        kind: PointerEventKind,
        actionPointerId: Int,
        pointers: List<RawPointer>,
        surfaceWidthPx: Float,
        surfaceHeightPx: Float,
        timestampNanos: Long
    ): PtpProcessResult {
        if (surfaceWidthPx <= 1f || surfaceHeightPx <= 1f) {
            return PtpProcessResult(frame = null, clickTransition = ClickTransition.NONE)
        }

        val timestampSec = timestampNanos / 1_000_000_000.0
        val prevForceDown = forcePressClickDown

        when (kind) {
            PointerEventKind.DOWN, PointerEventKind.POINTER_DOWN -> {
                for (raw in pointers) {
                    if (!activeContacts.containsKey(raw.pointerId) &&
                        activeContacts.size < PtpHidDescriptor.MAX_CONTACTS
                    ) {
                        val (lx, ly) = mapToLogical(raw.xPx, raw.yPx, surfaceWidthPx, surfaceHeightPx)
                        val isPalm = isPalmOrEdgeOnDown(raw, surfaceWidthPx, surfaceHeightPx)
                        val filter = createFilterForSettings()
                        val filtered = filter?.filter(lx.toFloat(), ly.toFloat(), timestampSec)
                        val fx = filtered?.first?.roundToInt() ?: lx
                        val fy = filtered?.second?.roundToInt() ?: ly

                        activeContacts[raw.pointerId] = TrackedContact(
                            androidPointerId = raw.pointerId,
                            hidContactId = allocateHidContactId(),
                            xLogical = fx.coerceIn(0, PtpHidDescriptor.LOGICAL_MAX_X),
                            yLogical = fy.coerceIn(0, PtpHidDescriptor.LOGICAL_MAX_Y),
                            xPx = raw.xPx,
                            yPx = raw.yPx,
                            initialXPx = raw.xPx,
                            initialYPx = raw.yPx,
                            initialSize = raw.sizeNormalized.coerceAtLeast(0.01f),
                            confidence = !isPalm,
                            tipSwitch = true,
                            filter = filter
                        )
                    } else {
                        updateExistingContact(raw, surfaceWidthPx, surfaceHeightPx, timestampSec)
                    }
                }

                val scanTime = nextMonotonicScanTime(timestampNanos)
                lastMoveEmitNanos = timestampNanos
                val frame = buildCurrentFrame(scanTime)
                return PtpProcessResult(frame = frame, clickTransition = ClickTransition.NONE)
            }

            PointerEventKind.MOVE -> {
                for (raw in pointers) {
                    updateExistingContact(raw, surfaceWidthPx, surfaceHeightPx, timestampSec)
                }

                // Optional Apple-like Force Press detection (single-finger stationary firm press)
                val clickTransition = evaluateForcePress(pointers, prevForceDown)

                val minIntervalNanos = 1_000_000_000L / settings.maxReportHz.coerceIn(60, 240)
                val shouldEmit = clickTransition != ClickTransition.NONE ||
                    (timestampNanos - lastMoveEmitNanos) >= minIntervalNanos

                if (!shouldEmit) {
                    return PtpProcessResult(frame = null, clickTransition = ClickTransition.NONE)
                }

                val scanTime = nextMonotonicScanTime(timestampNanos)
                lastMoveEmitNanos = timestampNanos
                return PtpProcessResult(
                    frame = buildCurrentFrame(scanTime),
                    clickTransition = clickTransition
                )
            }

            PointerEventKind.POINTER_UP, PointerEventKind.UP -> {
                // Update all remaining coordinates first
                for (raw in pointers) {
                    updateExistingContact(raw, surfaceWidthPx, surfaceHeightPx, timestampSec)
                }

                // Mark the lifted pointer(s) TipSwitch = false for this mandatory release frame
                if (kind == PointerEventKind.UP) {
                    for (contact in activeContacts.values) {
                        contact.tipSwitch = false
                    }
                    forcePressClickDown = false
                } else {
                    activeContacts[actionPointerId]?.tipSwitch = false
                    if (activeContacts.values.count { it.tipSwitch } == 0) {
                        forcePressClickDown = false
                    }
                }

                val scanTime = nextMonotonicScanTime(timestampNanos)
                lastMoveEmitNanos = timestampNanos
                val releaseFrame = buildCurrentFrame(scanTime)

                // Now remove lifted contacts AFTER emitting the TipSwitch=0 release packet
                val iterator = activeContacts.entries.iterator()
                while (iterator.hasNext()) {
                    if (!iterator.next().value.tipSwitch) {
                        iterator.remove()
                    }
                }

                val transition = if (prevForceDown && !forcePressClickDown) {
                    ClickTransition.RELEASE
                } else {
                    ClickTransition.NONE
                }
                return PtpProcessResult(frame = releaseFrame, clickTransition = transition)
            }

            PointerEventKind.CANCEL -> {
                for (contact in activeContacts.values) {
                    contact.confidence = false
                    contact.tipSwitch = false
                }
                forcePressClickDown = false
                val scanTime = nextMonotonicScanTime(timestampNanos)
                val cancelFrame = if (activeContacts.isNotEmpty()) buildCurrentFrame(scanTime) else null
                activeContacts.clear()
                return PtpProcessResult(
                    frame = cancelFrame,
                    clickTransition = if (prevForceDown) ClickTransition.RELEASE else ClickTransition.NONE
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
        timestampNanos: Long
    ): List<FallbackMouseEvent> {
        val out = ArrayList<FallbackMouseEvent>(2)
        when (kind) {
            PointerEventKind.DOWN -> {
                val p = pointers.firstOrNull() ?: return out
                fallbackPrevX = p.xPx
                fallbackPrevY = p.yPx
                fallbackDownTimeNanos = timestampNanos
                fallbackMaxFingers = pointers.size
                fallbackMovedDistance = 0f
                fallbackScrollAccumulator = 0f
                fallbackTracking = true
            }

            PointerEventKind.POINTER_DOWN -> {
                fallbackMaxFingers = maxOf(fallbackMaxFingers, pointers.size)
                val avgX = pointers.map { it.xPx }.average().toFloat()
                val avgY = pointers.map { it.yPx }.average().toFloat()
                fallbackPrevX = avgX
                fallbackPrevY = avgY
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
                val durationMs = (timestampNanos - fallbackDownTimeNanos) / 1_000_000L
                if (fallbackTracking && durationMs <= 220L && fallbackMovedDistance < 28f) {
                    val isRightTap = fallbackMaxFingers >= 2
                    out.add(
                        FallbackMouseEvent(
                            leftButton = !isRightTap,
                            rightButton = isRightTap,
                            deltaX = 0,
                            deltaY = 0
                        )
                    )
                    out.add(
                        FallbackMouseEvent(
                            leftButton = false,
                            rightButton = false,
                            deltaX = 0,
                            deltaY = 0
                        )
                    )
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

    /**
     * Snapshot of active fingers for the Compose glass ripple overlay.
     */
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
        externalClickButtonDown = false
        forcePressClickDown = false
        fallbackTracking = false
    }

    /**
     * Maps phone screen coordinates onto the HID logical surface [0..4095] x [0..2560]
     * while preserving equal physical X/Y scaling (so 1 mm horizontal == 1 mm vertical).
     */
    internal fun mapToLogical(
        xPx: Float,
        yPx: Float,
        widthPx: Float,
        heightPx: Float
    ): Pair<Int, Int> {
        val targetAspect = PtpHidDescriptor.LOGICAL_MAX_X.toFloat() / PtpHidDescriptor.LOGICAL_MAX_Y.toFloat()
        val viewAspect = widthPx / heightPx

        // Center-fit equal-DPI coordinate scaling so motion never distorts on ultrawide phones
        val lx: Float
        val ly: Float
        if (viewAspect > targetAspect) {
            // Wider phone (e.g., 20:9 landscape): scale uniformly by width, center Y inside 0..2560
            val scale = PtpHidDescriptor.LOGICAL_MAX_X.toFloat() / widthPx
            val usedLogicalH = heightPx * scale
            val offsetY = (PtpHidDescriptor.LOGICAL_MAX_Y - usedLogicalH) * 0.5f
            lx = xPx * scale
            ly = offsetY + (yPx * scale)
        } else {
            val scale = PtpHidDescriptor.LOGICAL_MAX_Y.toFloat() / heightPx
            val usedLogicalW = widthPx * scale
            val offsetX = (PtpHidDescriptor.LOGICAL_MAX_X - usedLogicalW) * 0.5f
            lx = offsetX + (xPx * scale)
            ly = yPx * scale
        }

        return lx.roundToInt().coerceIn(0, PtpHidDescriptor.LOGICAL_MAX_X) to
            ly.roundToInt().coerceIn(0, PtpHidDescriptor.LOGICAL_MAX_Y)
    }

    private fun updateExistingContact(
        raw: RawPointer,
        widthPx: Float,
        heightPx: Float,
        timestampSec: Double
    ) {
        val contact = activeContacts[raw.pointerId] ?: return
        val (lx, ly) = mapToLogical(raw.xPx, raw.yPx, widthPx, heightPx)
        val filtered = contact.filter?.filter(lx.toFloat(), ly.toFloat(), timestampSec)
        contact.xLogical = (filtered?.first?.roundToInt() ?: lx)
            .coerceIn(0, PtpHidDescriptor.LOGICAL_MAX_X)
        contact.yLogical = (filtered?.second?.roundToInt() ?: ly)
            .coerceIn(0, PtpHidDescriptor.LOGICAL_MAX_Y)
        contact.xPx = raw.xPx
        contact.yPx = raw.yPx

        // Latch confidence = false if contact balloons into a palm mid-gesture
        if (settings.palmRejectionEnabled && raw.touchMajorPx > settings.palmMajorPxThreshold) {
            contact.confidence = false
        }
    }

    private fun isPalmOrEdgeOnDown(raw: RawPointer, widthPx: Float, heightPx: Float): Boolean {
        if (!settings.palmRejectionEnabled) return false
        if (raw.touchMajorPx > settings.palmMajorPxThreshold) return true

        val marginX = widthPx * settings.edgeGuardPercent
        val marginY = heightPx * settings.edgeGuardPercent
        val nearEdge = raw.xPx < marginX ||
            raw.xPx > (widthPx - marginX) ||
            raw.yPx < marginY ||
            raw.yPx > (heightPx - marginY)
        // Reject touches starting inside the thin bezel guard if they are wider than a normal fingertip
        return nearEdge && raw.touchMajorPx > (settings.palmMajorPxThreshold * 0.65f)
    }

    private fun evaluateForcePress(
        pointers: List<RawPointer>,
        prevForceDown: Boolean
    ): ClickTransition {
        if (!settings.forcePressEnabled || activeContacts.size != 1) {
            return ClickTransition.NONE
        }
        val raw = pointers.firstOrNull() ?: return ClickTransition.NONE
        val contact = activeContacts[raw.pointerId] ?: return ClickTransition.NONE
        if (!contact.confidence) return ClickTransition.NONE

        val travelPx = hypot(raw.xPx - contact.initialXPx, raw.yPx - contact.initialYPx)
        val ratio = raw.sizeNormalized / contact.initialSize

        if (!prevForceDown) {
            // Trigger force click when finger presses firmly while relatively stationary
            if (travelPx < 36f && ratio >= settings.forcePressSizeRatio) {
                forcePressClickDown = true
                return ClickTransition.FORCE_DOWN
            }
        } else {
            // Hysteresis release once finger lightens pressure
            if (ratio < (settings.forcePressSizeRatio * 0.80f)) {
                forcePressClickDown = false
                return ClickTransition.RELEASE
            }
        }
        return ClickTransition.NONE
    }

    private fun buildCurrentFrame(scanTime100Us: Int): PtpFrame {
        val contacts = activeContacts.values
            .take(PtpHidDescriptor.MAX_CONTACTS)
            .map { c ->
                PtpContact(
                    contactId = c.hidContactId,
                    tipSwitch = c.tipSwitch,
                    confidence = c.confidence,
                    x = c.xLogical,
                    y = c.yLogical
                )
            }
        return PtpFrame(
            contacts = contacts,
            scanTime100Us = scanTime100Us,
            buttonDown = externalClickButtonDown || forcePressClickDown
        )
    }

    private fun allocateHidContactId(): Int {
        val used = activeContacts.values.mapTo(HashSet()) { it.hidContactId }
        for (attempt in 0 until 16) {
            val candidate = (nextHidContactId + attempt) and 0x0F
            if (candidate !in used) {
                nextHidContactId = (candidate + 1) and 0x0F
                return candidate
            }
        }
        val fallback = nextHidContactId and 0x0F
        nextHidContactId = (fallback + 1) and 0x0F
        return fallback
    }

    private fun createFilterForSettings(): OneEuroFilter2D? {
        return when (settings.smoothing) {
            SmoothingLevel.RAW -> null
            else -> OneEuroFilter2D(settings.smoothing.minCutoffHz, settings.smoothing.beta)
        }
    }

    internal fun nextMonotonicScanTime(timestampNanos: Long): Int {
        val rawTicks = ((timestampNanos / 100_000L) and 0xFFFFL).toInt()
        val next = if (lastScanTime100Us < 0) {
            rawTicks
        } else if (rawTicks == lastScanTime100Us) {
            (lastScanTime100Us + 1) and 0xFFFF
        } else {
            // Ensure forward progression modulo 65536 even if clock jitters backward slightly
            val forwardDelta = (rawTicks - lastScanTime100Us) and 0xFFFF
            if (forwardDelta in 1..32767) rawTicks else (lastScanTime100Us + 1) and 0xFFFF
        }
        lastScanTime100Us = next
        return next
    }
}

enum class ClickTransition {
    NONE,
    DOWN,
    FORCE_DOWN,
    RELEASE
}

data class PtpProcessResult(
    val frame: PtpFrame?,
    val clickTransition: ClickTransition
)
