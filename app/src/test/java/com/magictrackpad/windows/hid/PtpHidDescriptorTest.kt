package com.magictrackpad.windows.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Full USB HID 1.11 + Microsoft Windows Precision Touchpad (PTP) descriptor parser test.
 * Enforces Android's 400-byte SDP_MAX_ATTR_LEN ceiling (< 380 bytes raw descriptor),
 * balanced collections, exact report sizes, and Microsoft PTP Hybrid Mode packet splitting.
 */
class PtpHidDescriptorTest {

    @Test
    fun descriptorFitsAndroidSdpAttrLimitAndHasExactReportSizes() {
        val bytes = PtpHidDescriptor.DESCRIPTOR
        assertTrue(
            "Descriptor (${bytes.size}B) must be < ${PtpHidDescriptor.ANDROID_SAFE_SDP_DESCRIPTOR_MAX_BYTES}B for Android SDP_MAX_ATTR_LEN=400",
            bytes.size < PtpHidDescriptor.ANDROID_SAFE_SDP_DESCRIPTOR_MAX_BYTES
        )

        var idx = 0
        var depth = 0
        var reportSize = 0
        var reportCount = 0
        var currentReportId = 0

        val inputBitsByReportId = mutableMapOf<Int, Int>()
        val featureBitsByReportId = mutableMapOf<Int, Int>()

        while (idx < bytes.size) {
            val prefix = bytes[idx].toInt() and 0xFF
            val sizeCode = prefix and 0x03
            val dataLen = if (sizeCode == 3) 4 else sizeCode
            val itemType = (prefix ushr 2) and 0x03
            val itemTag = (prefix ushr 4) and 0x0F

            assertTrue("Truncated HID item at offset $idx", idx + 1 + dataLen <= bytes.size)

            var value = 0
            for (b in 0 until dataLen) {
                value = value or ((bytes[idx + 1 + b].toInt() and 0xFF) shl (8 * b))
            }

            when (itemType) {
                0 -> { // Main
                    when (itemTag) {
                        0x0A -> depth++ // Collection
                        0x0C -> {       // End Collection
                            depth--
                            assertTrue("Collection depth went negative at $idx", depth >= 0)
                        }
                        0x08 -> {       // Input
                            inputBitsByReportId[currentReportId] =
                                (inputBitsByReportId[currentReportId] ?: 0) + (reportSize * reportCount)
                        }
                        0x0B -> {       // Feature
                            featureBitsByReportId[currentReportId] =
                                (featureBitsByReportId[currentReportId] ?: 0) + (reportSize * reportCount)
                        }
                    }
                }
                1 -> { // Global
                    when (itemTag) {
                        0x07 -> reportSize = value
                        0x08 -> currentReportId = value
                        0x09 -> reportCount = value
                    }
                }
            }

            idx += 1 + dataLen
        }

        assertEquals("All HID collections must be cleanly closed", 0, depth)

        assertEquals(
            PtpHidDescriptor.TOUCHPAD_INPUT_REPORT_BYTES * 8,
            inputBitsByReportId[PtpHidDescriptor.REPORT_ID_TOUCHPAD.toInt()]
        )
        assertEquals(
            PtpHidDescriptor.MOUSE_INPUT_REPORT_BYTES * 8,
            inputBitsByReportId[PtpHidDescriptor.REPORT_ID_MOUSE.toInt()]
        )
        assertEquals(
            PtpHidDescriptor.CAPABILITIES_FEATURE_REPORT_BYTES * 8,
            featureBitsByReportId[PtpHidDescriptor.REPORT_ID_CAPABILITIES.toInt()]
        )
        assertEquals(
            PtpHidDescriptor.PTPHQA_FEATURE_REPORT_BYTES * 8,
            featureBitsByReportId[PtpHidDescriptor.REPORT_ID_PTPHQA.toInt()]
        )
        assertEquals(
            PtpHidDescriptor.INPUT_MODE_FEATURE_REPORT_BYTES * 8,
            featureBitsByReportId[PtpHidDescriptor.REPORT_ID_INPUT_MODE.toInt()]
        )
        assertEquals(
            PtpHidDescriptor.SELECTIVE_REPORTING_FEATURE_REPORT_BYTES * 8,
            featureBitsByReportId[PtpHidDescriptor.REPORT_ID_SELECTIVE_REPORTING.toInt()]
        )
    }

    @Test
    fun ptphqaCertificationBlobIsExact256Bytes() {
        assertEquals(256, PtpHidDescriptor.PTPHQA_CERTIFICATION_BLOB.size)
        assertEquals(0xFC.toByte(), PtpHidDescriptor.PTPHQA_CERTIFICATION_BLOB[0])
        assertEquals(0x28.toByte(), PtpHidDescriptor.PTPHQA_CERTIFICATION_BLOB[1])
    }

    @Test
    fun hybridEncoderPacksTwoFingersInOneSingle14BytePacket() {
        val frame = PtpFrame(
            contacts = listOf(
                PtpContact(contactId = 3, tipSwitch = true, confidence = true, x = 2048, y = 1280),
                PtpContact(contactId = 7, tipSwitch = false, confidence = true, x = 4095, y = 2560)
            ),
            scanTime100Us = 0xBEEF,
            buttonDown = true
        )

        val packets = PtpReportEncoder.encodeTouchpadHybridReports(frame)
        assertEquals(1, packets.size)
        val encoded = packets[0]
        assertEquals(14, encoded.size)

        // Contact 0: confidence(1) | tipSwitch(2) | id(3 << 4) = 0x33
        assertEquals(0x33.toByte(), encoded[0])
        assertEquals(0x00.toByte(), encoded[1])
        assertEquals(0x08.toByte(), encoded[2])
        assertEquals(0x00.toByte(), encoded[3])
        assertEquals(0x05.toByte(), encoded[4])

        // Contact 1: confidence(1) | tipSwitch(0) | id(7 << 4) = 0x71
        assertEquals(0x71.toByte(), encoded[5])
        assertEquals(0xFF.toByte(), encoded[6])
        assertEquals(0x0F.toByte(), encoded[7])
        assertEquals(0x00.toByte(), encoded[8])
        assertEquals(0x0A.toByte(), encoded[9])

        // Scan Time: 0xBEEF LE
        assertEquals(0xEF.toByte(), encoded[10])
        assertEquals(0xBE.toByte(), encoded[11])

        // Contact Count = 2, Button = 1
        assertEquals(2.toByte(), encoded[12])
        assertEquals(1.toByte(), encoded[13])
    }

    @Test
    fun hybridEncoderSplitsFiveFingersAcrossThreePacketsWithZeroContinuationCount() {
        val contacts = (0 until 5).map { idx ->
            PtpContact(contactId = idx + 1, tipSwitch = true, confidence = true, x = 500 + idx * 100, y = 1000)
        }
        val frame = PtpFrame(contacts = contacts, scanTime100Us = 0x1234, buttonDown = false)

        val packets = PtpReportEncoder.encodeTouchpadHybridReports(frame)
        assertEquals(3, packets.size)

        // Packet 0: total Contact Count = 5, Scan Time = 0x1234
        assertEquals(5.toByte(), packets[0][12])
        assertEquals(0x34.toByte(), packets[0][10])
        assertEquals(0x12.toByte(), packets[0][11])

        // Packet 1 & Packet 2: continuation Contact Count = 0, identical Scan Time = 0x1234
        assertEquals(0.toByte(), packets[1][12])
        assertEquals(0x34.toByte(), packets[1][10])
        assertEquals(0x12.toByte(), packets[1][11])

        assertEquals(0.toByte(), packets[2][12])
        assertEquals(0x34.toByte(), packets[2][10])
        assertEquals(0x12.toByte(), packets[2][11])
    }

    @Test
    fun selectiveReportingSuppressesSurfaceOrButtonIndependently() {
        val frame = PtpFrame(
            contacts = listOf(PtpContact(0, tipSwitch = true, confidence = true, x = 500, y = 500)),
            scanTime100Us = 100,
            buttonDown = true
        )

        val surfaceOff = PtpReportEncoder.encodeTouchpadHybridReports(
            frame,
            SelectiveReportingState(surfaceEnabled = false, buttonEnabled = true)
        ).first()
        assertEquals(0.toByte(), surfaceOff[12])
        assertEquals(1.toByte(), surfaceOff[13])

        val buttonOff = PtpReportEncoder.encodeTouchpadHybridReports(
            frame,
            SelectiveReportingState(surfaceEnabled = true, buttonEnabled = false)
        ).first()
        assertEquals(1.toByte(), buttonOff[12])
        assertEquals(0.toByte(), buttonOff[13])
    }
}
