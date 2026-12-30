package com.magictrackpad.windows.touch

import kotlin.math.PI
import kotlin.math.abs

/**
 * Velocity-adaptive One-Euro low-pass filter (Casiez et al., CHI 2012).
 *
 * Eliminates sub-pixel capacitive micro-jitter during slow precision aiming while
 * dynamically increasing the cutoff frequency during fast flicks and multi-finger
 * swipes so perceived latency remains near zero.
 */
class OneEuroFilter1D(
    private val minCutoffHz: Float,
    private val beta: Float,
    private val dCutoffHz: Float = 1.0f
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
 * Paired 2D One-Euro filter dedicated to one finger contact lifecycle.
 */
class OneEuroFilter2D(
    minCutoffHz: Float,
    beta: Float
) {
    private val filterX = OneEuroFilter1D(minCutoffHz, beta)
    private val filterY = OneEuroFilter1D(minCutoffHz, beta)

    fun filter(x: Float, y: Float, timestampSec: Double): Pair<Float, Float> {
        return filterX.filter(x, timestampSec) to filterY.filter(y, timestampSec)
    }
}
