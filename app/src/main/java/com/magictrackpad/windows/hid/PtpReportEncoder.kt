package com.magictrackpad.windows.hid

/**
 * Byte-exact HID report encoder for Windows Precision Touchpad (2-Contact Hybrid Mode)
 * and Fallback Standard Mouse reports.
 *
 * IMPORTANT: Android's BluetoothHidDevice.sendReport(device, id, data) and
 * replyReport(device, type, id, data) prepend the Report ID automatically, so every
 * encoded ByteArray returned here contains ONLY the report payload bytes.
 */
object PtpReportEncoder {

    /**
     * Encodes one logical multi-touch frame into 1..3 Microsoft PTP Hybrid-Mode packets
     * (Report ID 1, 14 bytes each).
     *
     * Microsoft PTP Hybrid Mode Rules:
     *  - Packet 0 carries up to 2 contacts AND sets Contact Count = total contacts in this frame (0..5).
     *  - Subsequent continuation packets carry the remaining contacts (2 per packet),
     *    share the IDENTICAL Scan Time, and MUST set Contact Count = 0.
     *
     * Per-packet layout (14 bytes):
     *  Bytes 0..4:  Contact slot 0 (flags+ID, X uint16 LE, Y uint16 LE)
     *  Bytes 5..9:  Contact slot 1 (flags+ID, X uint16 LE, Y uint16 LE)
     *  Bytes 10..11: Scan Time (uint16 LE, 100 us ticks, wraps mod 65536)
     *  Byte 12:     Contact Count (total on packet 0; 0 on continuation packets)
     *  Byte 13:     Clickpad Button 1 (bit 0)
     */
    fun encodeTouchpadHybridReports(
        frame: PtpFrame,
        selectiveReporting: SelectiveReportingState = SelectiveReportingState()
    ): List<ByteArray> {
        val activeContacts = if (selectiveReporting.surfaceEnabled) {
            frame.contacts.take(PtpHidDescriptor.MAX_CONTACTS)
        } else {
            emptyList()
        }

        val scanTime = frame.scanTime100Us and 0xFFFF
        val buttonByte: Byte = if (selectiveReporting.buttonEnabled && frame.buttonDown) 0x01 else 0x00

        if (activeContacts.isEmpty()) {
            val packet = ByteArray(PtpHidDescriptor.TOUCHPAD_INPUT_REPORT_BYTES)
            packet[10] = (scanTime and 0xFF).toByte()
            packet[11] = ((scanTime ushr 8) and 0xFF).toByte()
            packet[12] = 0
            packet[13] = buttonByte
            return listOf(packet)
        }

        val slotsPerPacket = PtpHidDescriptor.CONTACTS_PER_REPORT
        val packetCount = (activeContacts.size + slotsPerPacket - 1) / slotsPerPacket
        val packets = ArrayList<ByteArray>(packetCount)

        for (packetIdx in 0 until packetCount) {
            val packet = ByteArray(PtpHidDescriptor.TOUCHPAD_INPUT_REPORT_BYTES)
            val start = packetIdx * slotsPerPacket
            val end = (start + slotsPerPacket).coerceAtMost(activeContacts.size)

            for (i in start until end) {
                val contact = activeContacts[i]
                val slotOffset = (i - start) * PtpHidDescriptor.CONTACT_BYTES

                var flags = 0
                if (contact.confidence) flags = flags or 0x01
                if (contact.tipSwitch) flags = flags or 0x02
                flags = flags or ((contact.contactId and 0x0F) shl 4)

                val clampedX = contact.x.coerceIn(0, PtpHidDescriptor.LOGICAL_MAX_X)
                val clampedY = contact.y.coerceIn(0, PtpHidDescriptor.LOGICAL_MAX_Y)

                packet[slotOffset] = flags.toByte()
                packet[slotOffset + 1] = (clampedX and 0xFF).toByte()
                packet[slotOffset + 2] = ((clampedX ushr 8) and 0xFF).toByte()
                packet[slotOffset + 3] = (clampedY and 0xFF).toByte()
                packet[slotOffset + 4] = ((clampedY ushr 8) and 0xFF).toByte()
            }

            packet[10] = (scanTime and 0xFF).toByte()
            packet[11] = ((scanTime ushr 8) and 0xFF).toByte()
            // Hybrid mode invariant: total count in first packet only; 0 in continuation packets
            packet[12] = if (packetIdx == 0) activeContacts.size.toByte() else 0
            packet[13] = buttonByte

            packets.add(packet)
        }

        return packets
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
