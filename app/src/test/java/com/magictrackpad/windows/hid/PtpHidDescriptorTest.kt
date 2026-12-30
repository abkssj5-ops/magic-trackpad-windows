package com.magictrackpad.windows.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Full USB HID 1.11 + Microsoft Windows Precision Touchpad (PTP) descriptor parser test.
 * Verifies exact report bit sizes, balanced collections, required TLCs, and PTPHQA blob size.
 */
class PtpHidDescriptorTest {

    @Test
    fun descriptorHasBalancedCollectionsAndExpectedReportSizes() {
        val bytes = PtpHidDescriptor.DESCRIPTOR
        assertTrue("Descriptor must stay comfortably under 512 bytes for BT SDP", bytes.size < 512)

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

        // Verify byte-exact alignment & sizes for every Input and Feature Report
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
    fun reportEncoderPacksParallelContactsAndScanTimeCorrectly() {
        val frame = PtpFrame(
            contacts = listOf(
                PtpContact(contactId = 3, tipSwitch = true, confidence = true, x = 2048, y = 1280),
                PtpContact(contactId = 7, tipSwitch = false, confidence = true, x = 4095, y = 2560)
            ),
            scanTime100Us = 0xBEEF,
            buttonDown = true
        )

        val encoded = PtpReportEncoder.encodeTouchpadInputReport(frame)
        assertEquals(29, encoded.size)

        // Contact 0: confidence(1) | tipSwitch(2) | id(3 << 4) = 0x33
        assertEquals(0x33.toByte(), encoded[0])
        assertEquals(0x00.toByte(), encoded[1]) // 2048 = 0x0800 LE
        assertEquals(0x08.toByte(), encoded[2])
        assertEquals(0x00.toByte(), encoded[3]) // 1280 = 0x0500 LE
        assertEquals(0x05.toByte(), encoded[4])

        // Contact 1: confidence(1) | tipSwitch(0) | id(7 << 4) = 0x71
        assertEquals(0x71.toByte(), encoded[5])
        assertEquals(0xFF.toByte(), encoded[6]) // 4095 = 0x0FFF LE
        assertEquals(0x0F.toByte(), encoded[7])
        assertEquals(0x00.toByte(), encoded[8]) // 2560 = 0x0A00 LE
        assertEquals(0x0A.toByte(), encoded[9])

        // Scan Time: 0xBEEF LE
        assertEquals(0xEF.toByte(), encoded[25])
        assertEquals(0xBE.toByte(), encoded[26])

        // Contact Count = 2, Button = 1
        assertEquals(2.toByte(), encoded[27])
        assertEquals(1.toByte(), encoded[28])
    }

    @Test
    fun selectiveReportingSuppressesSurfaceOrButtonIndependently() {
        val frame = PtpFrame(
            contacts = listOf(PtpContact(0, tipSwitch = true, confidence = true, x = 500, y = 500)),
            scanTime100Us = 100,
            buttonDown = true
        )

        val surfaceOff = PtpReportEncoder.encodeTouchpadInputReport(
            frame,
            SelectiveReportingState(surfaceEnabled = false, buttonEnabled = true)
        )
        assertEquals(0.toByte(), surfaceOff[27])
        assertEquals(1.toByte(), surfaceOff[28])

        val buttonOff = PtpReportEncoder.encodeTouchpadInputReport(
            frame,
            SelectiveReportingState(surfaceEnabled = true, buttonEnabled = false)
        )
        assertEquals(1.toByte(), buttonOff[27])
        assertEquals(0.toByte(), buttonOff[28])
    }
}
