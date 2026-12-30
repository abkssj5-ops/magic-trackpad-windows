package com.magictrackpad.windows.touch

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Velocity-adaptive One-Euro low-pass filter (Casiez et al., CHI 2012)
 * calibrated for physical millimeter coordinates.
 *
 * At rest / slow precision pointing, cutoff stays near [minCutoffHz] so capacitive
 * micro-tremor vanishes. During fast flicks and swipes, cutoff rises proportionally
 * to speed in mm/s so perceived latency drops to virtually zero.
 */
class OneEuroFilter1D(
    private val minCutoffHz: Float,
    private val beta: Float,
    private val dCutoffHz: Float = 1.5f
) {
    private var initialized = false
    private var prevValue = 0f
    private var prevDerivative = 0f
    private var prevTimestampSec = 0.0

    fun filter(value: Float, timestampSec: Double): Float {
        if (!initialized) {
            initialized = true
            prevValue = value
            prevDerivative = 0f
            prevTimestampSec = timestampSec
            return value
        }

        val dt = (timestampSec - prevTimestampSec).toFloat()
        if (dt <= 1e-5f || !dt.isFinite()) {
            return prevValue
        }
        prevTimestampSec = timestampSec

        val rawDerivative = (value - prevValue) / dt
        val alphaD = smoothingAlpha(dt, dCutoffHz)
        val filteredDerivative = exponentialSmooth(alphaD, rawDerivative, prevDerivative)
        prevDerivative = filteredDerivative

        val dynamicCutoff = minCutoffHz + beta * abs(filteredDerivative)
        val alpha = smoothingAlpha(dt, dynamicCutoff)
        val filteredValue = exponentialSmooth(alpha, value, prevValue)
        prevValue = filteredValue
        return filteredValue
    }

    fun reset() {
        initialized = false
        prevValue = 0f
        prevDerivative = 0f
        prevTimestampSec = 0.0
    }

    private fun smoothingAlpha(dt: Float, cutoffHz: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoffHz.coerceAtLeast(0.01f))
        return 1f / (1f + tau / dt)
    }

    private fun exponentialSmooth(alpha: Float, current: Float, previous: Float): Float =
        alpha * current + (1f - alpha) * previous
}

/**
 * Paired 2D millimeter-domain One-Euro filter with a resting micro-deadband.
 *
 * When a finger rests nearly stationary (within [deadbandMm]), output stays locked
 * on the resting anchor so cursor precision and tap-to-click never jitter. Once the
 * finger moves beyond the deadband, filtering resumes seamlessly with no snap/jump.
 */
class OneEuroFilter2D(
    minCutoffHz: Float,
    beta: Float,
    private val deadbandMm: Float = 0.12f
) {
    private val filterX = OneEuroFilter1D(minCutoffHz, beta)
    private val filterY = OneEuroFilter1D(minCutoffHz, beta)

    private var hasAnchor = false
    private var anchorX = 0f
    private var anchorY = 0f
    private var moving = false

    fun filter(xMm: Float, yMm: Float, timestampSec: Double): Pair<Float, Float> {
        val fx = filterX.filter(xMm, timestampSec)
        val fy = filterY.filter(yMm, timestampSec)

        if (deadbandMm <= 0f) {
            return fx to fy
        }

        if (!hasAnchor) {
            hasAnchor = true
            anchorX = fx
            anchorY = fy
            moving = false
            return anchorX to anchorY
        }

        val dist = hypot(fx - anchorX, fy - anchorY)
        if (!moving) {
            if (dist < deadbandMm) {
                return anchorX to anchorY
            }
            moving = true
        } else if (dist < deadbandMm * 0.35f) {
            // Re-lock anchor gently only when truly stopped
            anchorX = fx
            anchorY = fy
            moving = false
            return anchorX to anchorY
        }

        anchorX = fx
        anchorY = fy
        return fx to fy
    }
}
