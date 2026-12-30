package com.magictrackpad.windows.touch

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.magictrackpad.windows.hid.HapticIntensity
import kotlin.math.roundToInt

/**
 * Distinct tactile events emitted by the trackpad gesture & click engine.
 */
enum class HapticEvent {
    NONE,
    TAP_1_FINGER,
    TAP_2_FINGER,
    GESTURE_3_FINGER,
    GESTURE_4_FINGER,
    SCROLL_DETENT,
    CLICK_DOWN,
    CLICK_RELEASE,
    FORCE_CLICK
}

/**
 * High-definition Apple Taptic–inspired haptic engine calibrated for Android X-axis
 * linear resonant actuators (especially Samsung Galaxy S22/S23/S24 Ultra).
 *
 * WHY v1.1.1 FEELS DRAMATICALLY STRONGER ON SAMSUNG ONE UI:
 *  1. Uses [VibrationAttributes.USAGE_HARDWARE_FEEDBACK] on Android 13+ (API 33+) instead of
 *     USAGE_TOUCH — prevents Samsung One UI's low "Touch interactions" slider from muting clicks.
 *  2. Uses calibrated multi-cycle [VibrationEffect.createOneShot] / [VibrationEffect.createWaveform]
 *     pulses (10–26 ms at full 180–255 LRA drive) instead of PRIMITIVE_TICK (which Samsung HALs
 *     render as a ~2 ms blip too short to excite the X-axis LRA mass through glass).
 */
class HapticEngine(context: Context) {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private val hardwareAttributes: VibrationAttributes? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_HARDWARE_FEEDBACK)
                .build()
        } else {
            null
        }

    private val supportsAmplitudeControl: Boolean =
        vibrator?.hasAmplitudeControl() == true

    fun play(event: HapticEvent, intensity: HapticIntensity) {
        if (event == HapticEvent.NONE || intensity == HapticIntensity.OFF) return
        val scale = intensity.scale
        when (event) {
            HapticEvent.TAP_1_FINGER -> tap1Finger(scale)
            HapticEvent.TAP_2_FINGER -> tap2Finger(scale)
            HapticEvent.GESTURE_3_FINGER -> gesture3Finger(scale)
            HapticEvent.GESTURE_4_FINGER -> gesture4Finger(scale)
            HapticEvent.SCROLL_DETENT -> scrollDetent(scale)
            HapticEvent.CLICK_DOWN -> clickDown(scale)
            HapticEvent.CLICK_RELEASE -> clickRelease(scale)
            HapticEvent.FORCE_CLICK -> forceClick(scale)
            HapticEvent.NONE -> Unit
        }
    }

    /**
     * Crisp, unmistakable mechanical click confirming a 1-finger tap-to-click.
     */
    fun tap1Finger(scale: Float = 1.0f) {
        val dur = scaledDuration(16L, scale)
        val amp = scaledAmplitude(220, scale)
        vibrateHardware(oneShot(dur, amp))
    }

    /**
     * Distinct snappy double-click confirming a 2-finger right-click tap.
     */
    fun tap2Finger(scale: Float = 1.0f) {
        val d1 = scaledDuration(15L, scale)
        val d2 = scaledDuration(18L, scale)
        val a1 = scaledAmplitude(225, scale)
        val a2 = scaledAmplitude(255, scale)
        vibrateHardware(
            waveform(
                timings = longArrayOf(0L, d1, 30L, d2),
                amplitudes = intArrayOf(0, a1, 0, a2)
            )
        )
    }

    /**
     * Solid tactile thump when 3-finger gesture locks in (Task View / Switch Apps).
     */
    fun gesture3Finger(scale: Float = 1.0f) {
        val dur = scaledDuration(24L, scale)
        val amp = scaledAmplitude(245, scale)
        vibrateHardware(oneShot(dur, amp))
    }

    /**
     * Distinct heavy double-thump when 4-finger gesture locks in (Switch Virtual Desktops).
     */
    fun gesture4Finger(scale: Float = 1.0f) {
        val d1 = scaledDuration(20L, scale)
        val d2 = scaledDuration(24L, scale)
        val a1 = scaledAmplitude(245, scale)
        val a2 = scaledAmplitude(255, scale)
        vibrateHardware(
            waveform(
                timings = longArrayOf(0L, d1, 34L, d2),
                amplitudes = intArrayOf(0, a1, 0, a2)
            )
        )
    }

    /**
     * Crisp tactile scroll-wheel detent during 2-finger scrolling.
     */
    fun scrollDetent(scale: Float = 1.0f) {
        val dur = scaledDuration(11L, scale)
        val amp = scaledAmplitude(175, scale)
        vibrateHardware(oneShot(dur, amp))
    }

    /**
     * Solid mechanical Clickpad press-down snap.
     */
    fun clickDown(scale: Float = 1.0f) {
        val dur = scaledDuration(22L, scale)
        val amp = scaledAmplitude(255, scale)
        vibrateHardware(oneShot(dur, amp))
    }

    /**
     * Clean snap-back release tick (Apple Force Touch two-stage release feel).
     */
    fun clickRelease(scale: Float = 1.0f) {
        val dur = scaledDuration(14L, scale)
        val amp = scaledAmplitude(195, scale)
        vibrateHardware(oneShot(dur, amp))
    }

    /**
     * Deep Force Click confirmation.
     */
    fun forceClick(scale: Float = 1.0f) {
        val dur = scaledDuration(28L, scale)
        val amp = scaledAmplitude(255, scale)
        vibrateHardware(oneShot(dur, amp))
    }

    /**
     * Play a clear Click-Down + Release-Up sample from Settings so you immediately feel the strength.
     */
    fun testTapticSample(intensity: HapticIntensity) {
        if (intensity == HapticIntensity.OFF) return
        val scale = intensity.scale
        val dDown = scaledDuration(22L, scale)
        val dUp = scaledDuration(14L, scale)
        val aDown = scaledAmplitude(255, scale)
        val aUp = scaledAmplitude(195, scale)
        vibrateHardware(
            waveform(
                timings = longArrayOf(0L, dDown, 75L, dUp),
                amplitudes = intArrayOf(0, aDown, 0, aUp)
            )
        )
    }

    private fun scaledDuration(baseMs: Long, scale: Float): Long =
        (baseMs * scale.coerceIn(0.55f, 1.40f)).roundToInt().toLong().coerceIn(8L, 45L)

    private fun scaledAmplitude(baseAmp: Int, scale: Float): Int =
        (baseAmp * scale.coerceIn(0.45f, 1.35f)).roundToInt().coerceIn(90, 255)

    private fun oneShot(durationMs: Long, amplitude: Int): VibrationEffect {
        val amp = if (supportsAmplitudeControl) {
            amplitude.coerceIn(1, 255)
        } else {
            VibrationEffect.DEFAULT_AMPLITUDE
        }
        return VibrationEffect.createOneShot(durationMs, amp)
    }

    private fun waveform(timings: LongArray, amplitudes: IntArray): VibrationEffect {
        return if (supportsAmplitudeControl) {
            VibrationEffect.createWaveform(timings, amplitudes, -1)
        } else {
            VibrationEffect.createWaveform(timings, -1)
        }
    }

    private fun vibrateHardware(effect: VibrationEffect) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && hardwareAttributes != null) {
            v.vibrate(effect, hardwareAttributes)
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect)
        }
    }
}
