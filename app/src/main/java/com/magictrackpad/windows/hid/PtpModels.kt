package com.magictrackpad.windows.hid

/**
 * A single finger contact reported in a Windows Precision Touchpad frame.
 *
 * @property contactId Stable 4-bit finger identifier (0..15) across the contact's lifecycle.
 * @property tipSwitch True while the finger is touching the glass; MUST be sent once as false
 *                     on the lift-off frame so Windows recognizes taps and inertial scroll releases.
 * @property confidence True for a valid finger; false tells Windows' native PTP engine to reject
 *                      the contact as an accidental palm/edge touch.
 * @property x Logical X coordinate in [0..PtpHidDescriptor.LOGICAL_MAX_X].
 * @property y Logical Y coordinate in [0..PtpHidDescriptor.LOGICAL_MAX_Y].
 */
data class PtpContact(
    val contactId: Int,
    val tipSwitch: Boolean,
    val confidence: Boolean,
    val x: Int,
    val y: Int
)

/**
 * One atomic multi-touch snapshot transmitted in Parallel Mode over Bluetooth HID.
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
 * Smoothing preset controlling the One-Euro adaptive low-pass filter.
 */
enum class SmoothingLevel(val label: String, val minCutoffHz: Float, val beta: Float) {
    RAW("Off (Raw)", minCutoffHz = 0f, beta = 0f),
    CRISP("Crisp (Magic)", minCutoffHz = 6.5f, beta = 0.045f),
    SILKY("Silky", minCutoffHz = 3.5f, beta = 0.025f)
}

/**
 * Visual surface finish inspired by Apple Magic Trackpad hardware.
 */
enum class SurfaceTheme(val label: String) {
    SPACE_BLACK("Space Black"),
    SILVER_GLASS("Silver Glass")
}

/**
 * User-configurable runtime settings for the trackpad engine and UI.
 */
data class TrackpadSettings(
    val smoothing: SmoothingLevel = SmoothingLevel.CRISP,
    val hapticsEnabled: Boolean = true,
    val showTouchRipples: Boolean = true,
    val palmRejectionEnabled: Boolean = true,
    val edgeGuardPercent: Float = 0.03f,
    val palmMajorPxThreshold: Float = 175f,
    val physicalClickZoneHeightFraction: Float = 0.18f,
    val forcePressEnabled: Boolean = true,
    val forcePressSizeRatio: Float = 1.65f,
    val surfaceTheme: SurfaceTheme = SurfaceTheme.SPACE_BLACK,
    val maxReportHz: Int = 120
)
