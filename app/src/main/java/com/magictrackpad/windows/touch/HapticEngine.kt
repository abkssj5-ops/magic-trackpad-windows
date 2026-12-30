package com.magictrackpad.windows.touch

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Apple Taptic Engine–inspired crisp mechanical click feedback using Android's
 * linear resonant actuator (LRA) primitives on Android 11+/13+.
 */
class HapticEngine(context: Context) {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private val supportsClickPrimitive: Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            vibrator?.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK) == true

    private val supportsTickPrimitive: Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            vibrator?.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK) == true

    fun clickDown() {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        val effect = when {
            supportsClickPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.85f)
                    .compose()
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            }
            else -> {
                VibrationEffect.createOneShot(12L, 180)
            }
        }
        v.vibrate(effect)
    }

    fun clickRelease() {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        val effect = when {
            supportsTickPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.45f)
                    .compose()
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
            }
            else -> {
                VibrationEffect.createOneShot(6L, 90)
            }
        }
        v.vibrate(effect)
    }

    fun forceClick() {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        val effect = when {
            supportsClickPrimitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1.0f)
                    .compose()
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
            }
            else -> {
                VibrationEffect.createOneShot(18L, 255)
            }
        }
        v.vibrate(effect)
    }
}
