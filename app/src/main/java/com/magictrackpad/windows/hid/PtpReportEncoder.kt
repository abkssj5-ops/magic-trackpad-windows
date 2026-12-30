package com.magictrackpad.windows.hid

/**
 * Byte-exact HID report encoder for Windows Precision Touchpad & Fallback Mouse reports.
 *
 * IMPORTANT: Android's BluetoothHidDevice.sendReport(device, id, data) and
 * replyReport(device, type, id, data) prepend the Report ID automatically, so every
 * encoded ByteArray returned here contains ONLY the report payload bytes.
 */
object PtpReportEncoder {

    /**
     * Encodes a Parallel-Mode Precision Touchpad Input Report (Report ID 1, 29 bytes).
     *
     * Layout:
     *  Bytes 0..24: 5 Contact slots * 5 bytes each:
     *    +0: bit0=Confidence, bit1=TipSwitch, bits2..3=0, bits4..7=ContactID(0..15)
     *    +1..+2: X (uint16 LE, clamped 0..4095)
     *    +3..+4: Y (uint16 LE, clamped 0..2560)
     *  Bytes 25..26: Scan Time (uint16 LE, 100 us ticks, wraps mod 65536)
     *  Byte 27: Contact Count (0..5)
     *  Byte 28: Clickpad Button 1 (bit 0)
     */
    fun encodeTouchpadInputReport(
        frame: PtpFrame,
        selectiveReporting: SelectiveReportingState = SelectiveReportingState(),
        outBuffer: ByteArray = ByteArray(PtpHidDescriptor.TOUCHPAD_INPUT_REPORT_BYTES)
    ): ByteArray {
        require(outBuffer.size == PtpHidDescriptor.TOUCHPAD_INPUT_REPORT_BYTES) {
            "Expected ${PtpHidDescriptor.TOUCHPAD_INPUT_REPORT_BYTES}-byte buffer, got ${outBuffer.size}"
        }
        outBuffer.fill(0)

        val reportedCount = if (selectiveReporting.surfaceEnabled) {
            frame.contacts.size.coerceAtMost(PtpHidDescriptor.MAX_CONTACTS)
        } else {
            0
        }

        for (i in 0 until reportedCount) {
            val contact = frame.contacts[i]
            val offset = i * PtpHidDescriptor.CONTACT_BYTES

            var flags = 0
            if (contact.confidence) flags = flags or 0x01
            if (contact.tipSwitch) flags = flags or 0x02
            flags = flags or ((contact.contactId and 0x0F) shl 4)

            val clampedX = contact.x.coerceIn(0, PtpHidDescriptor.LOGICAL_MAX_X)
            val clampedY = contact.y.coerceIn(0, PtpHidDescriptor.LOGICAL_MAX_Y)

            outBuffer[offset] = flags.toByte()
            outBuffer[offset + 1] = (clampedX and 0xFF).toByte()
            outBuffer[offset + 2] = ((clampedX ushr 8) and 0xFF).toByte()
            outBuffer[offset + 3] = (clampedY and 0xFF).toByte()
            outBuffer[offset + 4] = ((clampedY ushr 8) and 0xFF).toByte()
        }

        val scanTime = frame.scanTime100Us and 0xFFFF
        outBuffer[25] = (scanTime and 0xFF).toByte()
        outBuffer[26] = ((scanTime ushr 8) and 0xFF).toByte()

        outBuffer[27] = reportedCount.toByte()

        val buttonByte = if (selectiveReporting.buttonEnabled && frame.buttonDown) 0x01 else 0x00
        outBuffer[28] = buttonByte.toByte()

        return outBuffer
    }

    /**
     * Encodes the Fallback Standard Mouse Input Report (Report ID 6, 4 bytes).
     */
    fun encodeMouseInputReport(
        leftButton: Boolean,
        rightButton: Boolean,
        middleButton: Boolean,
        deltaX: Int,
        deltaY: Int,
        wheel: Int = 0,
        outBuffer: ByteArray = ByteArray(PtpHidDescriptor.MOUSE_INPUT_REPORT_BYTES)
    ): ByteArray {
        require(outBuffer.size == PtpHidDescriptor.MOUSE_INPUT_REPORT_BYTES)
        var buttons = 0
        if (leftButton) buttons = buttons or 0x01
        if (rightButton) buttons = buttons or 0x02
        if (middleButton) buttons = buttons or 0x04

        outBuffer[0] = buttons.toByte()
        outBuffer[1] = deltaX.coerceIn(-127, 127).toByte()
        outBuffer[2] = deltaY.coerceIn(-127, 127).toByte()
        outBuffer[3] = wheel.coerceIn(-127, 127).toByte()
        return outBuffer
    }

    /**
     * Feature Report 2: Device Capabilities (Contact Count Max = 5, Pad Type = Clickpad 0x00).
     */
    fun encodeCapabilitiesFeatureReport(): ByteArray = byteArrayOf(
        PtpHidDescriptor.MAX_CONTACTS.toByte(),
        PtpHidDescriptor.PAD_TYPE_CLICKPAD
    )

    /**
     * Feature Report 3: 256-byte PTPHQA Device Certification Status blob.
     */
    fun encodePtphqaFeatureReport(): ByteArray =
        PtpHidDescriptor.PTPHQA_CERTIFICATION_BLOB.copyOf()

    /**
     * Feature Report 4: Input Mode (0x00 = Mouse, 0x03 = Windows Precision Touchpad).
     */
    fun encodeInputModeFeatureReport(mode: HidInputMode): ByteArray =
        byteArrayOf(mode.rawValue)

    /**
     * Feature Report 5: Selective Reporting (bit 0 = Surface Switch, bit 1 = Button Switch).
     */
    fun encodeSelectiveReportingFeatureReport(state: SelectiveReportingState): ByteArray =
        byteArrayOf(state.toByte())
}
