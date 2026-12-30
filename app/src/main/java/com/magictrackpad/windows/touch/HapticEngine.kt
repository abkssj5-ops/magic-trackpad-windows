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
 * Apple Taptic Engine–inspired haptic engine tuned for flagship Android X-axis
 * linear resonant actuators (such as Samsung Galaxy S22 Ultra / Pixel / OnePlus).
 *
 * CRITICAL ANDROID 13+ / SAMSUNG ONE UI FIX:
 * Passing [VibrationAttributes.USAGE_TOUCH] ensures tactile feedback is NOT muted
 * when the phone is in Silent / Vibrate / DND mode or under One UI notification muting.
 */
class HapticEngine(context: Context) {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private val touchAttributes: VibrationAttributes? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_TOUCH)
                .build()
        } else {
            null
        }

    private val supportsClickPrimitive: Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            vibrator?.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK) == true

    private val supportsTickPrimitive: Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            vibrator?.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK) == true

    private val supportsThudPrimitive: Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            vibrator?.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_THUD) == true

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
     * Crisp ultra-light tick confirming a 1-finger tap-to-click.
     */
    fun tap1Finger(scale: Float = 0.85f) {
        val effect = if (supportsTickPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, (0.65f * scale).coerceIn(0.15f, 1f))
                .compose()
        } else {
            oneShot(durationMs = 9L, amplitude = (145 * scale).roundToInt())
        }
        vibrateTouch(effect)
    }

    /**
     * Distinct rapid double micro-tick confirming a 2-finger right-click tap.
     */
    fun tap2Finger(scale: Float = 0.85f) {
        val effect = if (supportsClickPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val s = (0.75f * scale).coerceIn(0.2f, 1f)
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, s)
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, s, 28)
                .compose()
        } else {
            val amp = (175 * scale).roundToInt().coerceIn(40, 255)
            VibrationEffect.createWaveform(
                longArrayOf(0L, 10L, 26L, 12L),
                intArrayOf(0, amp, 0, amp),
                -1
            )
        }
        vibrateTouch(effect)
    }

    /**
     * Solid confirmation pulse when 3-finger gesture mode locks in (Task View / Switch Apps).
     */
    fun gesture3Finger(scale: Float = 0.85f) {
        val effect = if (supportsThudPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, (0.80f * scale).coerceIn(0.2f, 1f))
                .compose()
        } else if (supportsClickPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, (0.80f * scale).coerceIn(0.2f, 1f))
                .compose()
        } else {
            oneShot(durationMs = 15L, amplitude = (190 * scale).roundToInt())
        }
        vibrateTouch(effect)
    }

    /**
     * Distinct double-thump when 4-finger gesture engages (Switch Virtual Desktops).
     */
    fun gesture4Finger(scale: Float = 0.85f) {
        val effect = if (supportsClickPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val s = (0.85f * scale).coerceIn(0.25f, 1f)
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, s)
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, s, 34)
                .compose()
        } else {
            val amp = (210 * scale).roundToInt().coerceIn(60, 255)
            VibrationEffect.createWaveform(
                longArrayOf(0L, 12L, 30L, 14L),
                intArrayOf(0, amp, 0, amp),
                -1
            )
        }
        vibrateTouch(effect)
    }

    /**
     * Delicate tactile wheel detent during 2-finger scrolling.
     */
    fun scrollDetent(scale: Float = 0.85f) {
        val effect = if (supportsTickPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, (0.28f * scale).coerceIn(0.10f, 0.55f))
                .compose()
        } else {
            oneShot(durationMs = 5L, amplitude = (65 * scale).roundToInt())
        }
        vibrateTouch(effect)
    }

    /**
     * Sharp mechanical Clickpad press-down feel.
     */
    fun clickDown(scale: Float = 0.85f) {
        val effect = if (supportsClickPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, (0.95f * scale).coerceIn(0.25f, 1f))
                .compose()
        } else {
            oneShot(durationMs = 14L, amplitude = (225 * scale).roundToInt())
        }
        vibrateTouch(effect)
    }

    /**
     * Softer mechanical Clickpad release tick (Apple Force Touch two-stage release).
     */
    fun clickRelease(scale: Float = 0.85f) {
        val effect = if (supportsTickPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, (0.52f * scale).coerceIn(0.15f, 0.85f))
                .compose()
        } else {
            oneShot(durationMs = 7L, amplitude = (115 * scale).roundToInt())
        }
        vibrateTouch(effect)
    }

    /**
     * Deeper Force Click confirmation.
     */
    fun forceClick(scale: Float = 0.85f) {
        val effect = if (supportsClickPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, scale.coerceIn(0.35f, 1f))
                .compose()
        } else {
            oneShot(durationMs = 18L, amplitude = (255 * scale).roundToInt())
        }
        vibrateTouch(effect)
    }

    /**
     * Play a quick tactile sample from Settings so the user immediately feels the selected strength.
     */
    fun testTapticSample(intensity: HapticIntensity) {
        if (intensity == HapticIntensity.OFF) return
        val scale = intensity.scale
        val effect = if (supportsClickPrimitive && supportsTickPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, (0.90f * scale).coerceIn(0.25f, 1f))
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, (0.55f * scale).coerceIn(0.15f, 0.8f), 75)
                .compose()
        } else {
            val amp = (220 * scale).roundToInt().coerceIn(50, 255)
            VibrationEffect.createWaveform(
                longArrayOf(0L, 14L, 65L, 8L),
                intArrayOf(0, amp, 0, (amp * 0.55f).roundToInt()),
                -1
            )
        }
        vibrateTouch(effect)
    }

    private fun oneShot(durationMs: Long, amplitude: Int): VibrationEffect {
        val amp = if (supportsAmplitudeControl) {
            amplitude.coerceIn(1, 255)
        } else {
            VibrationEffect.DEFAULT_AMPLITUDE
        }
        return VibrationEffect.createOneShot(durationMs, amp)
    }

    private fun vibrateTouch(effect: VibrationEffect) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && touchAttributes != null) {
            v.vibrate(effect, touchAttributes)
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect)
        }
    }
}
