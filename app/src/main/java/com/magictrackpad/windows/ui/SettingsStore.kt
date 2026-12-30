package com.magictrackpad.windows.ui

import android.content.Context
import com.magictrackpad.windows.hid.HapticIntensity
import com.magictrackpad.windows.hid.SmoothingLevel
import com.magictrackpad.windows.hid.SurfaceTheme
import com.magictrackpad.windows.hid.TrackpadSettings
import com.magictrackpad.windows.hid.TransportMode

/**
 * Lightweight SharedPreferences persistence for TrackpadSettings and last connected Windows host.
 */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("magic_trackpad_prefs", Context.MODE_PRIVATE)

    fun loadSettings(): TrackpadSettings {
        val smoothing = runCatching {
            SmoothingLevel.valueOf(prefs.getString("smoothing", SmoothingLevel.MAGIC.name)!!)
        }.getOrDefault(SmoothingLevel.MAGIC)

        val hapticIntensity = runCatching {
            HapticIntensity.valueOf(prefs.getString("haptic_intensity", HapticIntensity.STRONG.name)!!)
        }.getOrDefault(HapticIntensity.STRONG)

        val theme = runCatching {
            SurfaceTheme.valueOf(prefs.getString("surface_theme", SurfaceTheme.SPACE_BLACK.name)!!)
        }.getOrDefault(SurfaceTheme.SPACE_BLACK)

        val transport = runCatching {
            TransportMode.valueOf(prefs.getString("transport_mode", TransportMode.BLUETOOTH_PTP.name)!!)
        }.getOrDefault(TransportMode.BLUETOOTH_PTP)

        return TrackpadSettings(
            transportMode = transport,
            usbHostAddress = prefs.getString("usb_host_address", "") ?: "",
            smoothing = smoothing,
            hapticIntensity = hapticIntensity,
            tapHapticsEnabled = prefs.getBoolean("tap_haptics", true),
            gestureHapticsEnabled = prefs.getBoolean("gesture_haptics", true),
            scrollDetentsEnabled = prefs.getBoolean("scroll_detents", true),
            showTouchRipples = prefs.getBoolean("show_ripples", true),
            showActiveBorder = prefs.getBoolean("show_active_border", true),
            palmRejectionEnabled = prefs.getBoolean("palm_rejection", true),
            edgeGuardPercent = prefs.getFloat("edge_guard_percent", 0.06f).coerceIn(0f, 0.14f),
            palmMajorPxThreshold = prefs.getFloat("palm_major_px", 165f),
            forcePressEnabled = prefs.getBoolean("force_press", false),
            forcePressSizeRatio = prefs.getFloat("force_press_ratio", 1.95f),
            surfaceTheme = theme,
            maxReportHz = prefs.getInt("max_report_hz", 90).coerceIn(60, 120),
            autoReconnect = prefs.getBoolean("auto_reconnect", true)
        )
    }

    fun saveSettings(settings: TrackpadSettings) {
        prefs.edit()
            .putString("transport_mode", settings.transportMode.name)
            .putString("usb_host_address", settings.usbHostAddress)
            .putString("smoothing", settings.smoothing.name)
            .putString("haptic_intensity", settings.hapticIntensity.name)
            .putBoolean("tap_haptics", settings.tapHapticsEnabled)
            .putBoolean("gesture_haptics", settings.gestureHapticsEnabled)
            .putBoolean("scroll_detents", settings.scrollDetentsEnabled)
            .putBoolean("show_ripples", settings.showTouchRipples)
            .putBoolean("show_active_border", settings.showActiveBorder)
            .putBoolean("palm_rejection", settings.palmRejectionEnabled)
            .putFloat("edge_guard_percent", settings.edgeGuardPercent)
            .putFloat("palm_major_px", settings.palmMajorPxThreshold)
            .putBoolean("force_press", settings.forcePressEnabled)
            .putFloat("force_press_ratio", settings.forcePressSizeRatio)
            .putString("surface_theme", settings.surfaceTheme.name)
            .putInt("max_report_hz", settings.maxReportHz)
            .putBoolean("auto_reconnect", settings.autoReconnect)
            .apply()
    }

    fun loadLastHostAddress(): String? = prefs.getString("last_host_address", null)

    fun saveLastHostAddress(address: String?) {
        prefs.edit().putString("last_host_address", address).apply()
    }
}
