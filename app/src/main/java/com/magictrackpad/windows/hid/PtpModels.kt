package com.magictrackpad.windows.hid

/**
 * A single finger contact reported in a Windows Precision Touchpad frame.
 */
data class PtpContact(
    val contactId: Int,
    val tipSwitch: Boolean,
    val confidence: Boolean,
    val x: Int,
    val y: Int
)

/**
 * One atomic multi-touch snapshot transmitted in 2-Contact Hybrid Mode over Bluetooth HID.
 */
data class PtpFrame(
    val contacts: List<PtpContact>,
    val scanTime100Us: Int,
    val buttonDown: Boolean
)

/**
 * Host-negotiated input mode via SET_REPORT(Report ID 4, Usage 0x52).
 */
enum class HidInputMode(val rawValue: Byte) {
    MOUSE(PtpHidDescriptor.INPUT_MODE_MOUSE),
    PRECISION_TOUCHPAD(PtpHidDescriptor.INPUT_MODE_PTP);

    companion object {
        fun fromByte(value: Byte): HidInputMode =
            if (value == PtpHidDescriptor.INPUT_MODE_PTP) PRECISION_TOUCHPAD else MOUSE
    }
}

/**
 * Host-negotiated Selective Reporting switches via SET_REPORT(Report ID 5).
 */
data class SelectiveReportingState(
    val surfaceEnabled: Boolean = true,
    val buttonEnabled: Boolean = true
) {
    fun toByte(): Byte {
        var bits = 0
        if (surfaceEnabled) bits = bits or 0x01
        if (buttonEnabled) bits = bits or 0x02
        return bits.toByte()
    }

    companion object {
        fun fromByte(value: Byte): SelectiveReportingState {
            val mask = value.toInt() and 0xFF
            return SelectiveReportingState(
                surfaceEnabled = (mask and 0x01) != 0,
                buttonEnabled = (mask and 0x02) != 0
            )
        }
    }
}

/**
 * Smoothing preset controlling the millimeter-domain One-Euro adaptive low-pass filter.
 *
 * Parameters are calibrated in physical millimeters (0..130 mm x 0..81.3 mm) rather than
 * raw 0..4095 integers, eliminating slow-speed capacitive tremor while keeping fast flicks crisp.
 */
enum class SmoothingLevel(
    val label: String,
    val minCutoffHz: Float,
    val beta: Float,
    val deadbandMm: Float
) {
    RAW("Raw", minCutoffHz = 0f, beta = 0f, deadbandMm = 0f),
    MAGIC("Magic (Balanced)", minCutoffHz = 2.4f, beta = 0.08f, deadbandMm = 0.12f),
    SILKY("Ultra Silky", minCutoffHz = 1.6f, beta = 0.055f, deadbandMm = 0.18f)
}

/**
 * Taptic vibration strength preset calibrated for Android X-axis LRA motors (e.g., S22 Ultra).
 */
enum class HapticIntensity(val label: String, val scale: Float) {
    OFF("Off", 0f),
    SUBTLE("Light", 0.65f),
    CRISP("Crisp", 0.90f),
    STRONG("Strong (Magic)", 1.05f),
    MAX("Max (Turbo)", 1.30f)
}

/**
 * Visual surface finish inspired by Apple Magic Trackpad hardware.
 */
enum class SurfaceTheme(val label: String) {
    SPACE_BLACK("Space Black"),
    SILVER_GLASS("Silver Glass")
}

/**
 * Active link transport between Android trackpad and Windows PC.
 */
enum class TransportMode(val label: String) {
    BLUETOOTH_PTP("Bluetooth PTP"),
    USB_TURBO("USB 120Hz Turbo")
}

/**
 * User-configurable runtime settings persisted across sessions.
 */
data class TrackpadSettings(
    val transportMode: TransportMode = TransportMode.BLUETOOTH_PTP,
    val usbHostAddress: String = "",
    val smoothing: SmoothingLevel = SmoothingLevel.MAGIC,
    val hapticIntensity: HapticIntensity = HapticIntensity.STRONG,
    val tapHapticsEnabled: Boolean = true,
    val gestureHapticsEnabled: Boolean = true,
    val scrollDetentsEnabled: Boolean = true,
    val showTouchRipples: Boolean = true,
    val showActiveBorder: Boolean = true,
    val palmRejectionEnabled: Boolean = true,
    val edgeGuardPercent: Float = 0.06f,
    val palmMajorPxThreshold: Float = 165f,
    val forcePressEnabled: Boolean = false,
    val forcePressSizeRatio: Float = 1.95f,
    val surfaceTheme: SurfaceTheme = SurfaceTheme.SPACE_BLACK,
    val maxReportHz: Int = 90,
    val autoReconnect: Boolean = true
)
