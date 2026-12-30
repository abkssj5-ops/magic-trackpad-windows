package com.magictrackpad.windows.hid

/**
 * Microsoft Windows Precision Touchpad (PTP) HID Report Descriptor.
 *
 * Implements the three Top-Level Collections (TLCs) required for native,
 * driverless Windows 10/11 Precision Touchpad enumeration over Bluetooth Classic HID:
 *  1. Digitizer / Touch Pad (0x0D / 0x05):
 *     - Report ID 1 (Input): Parallel-mode 5-contact multi-touch frame (29 bytes payload)
 *     - Report ID 2 (Feature): Device Capabilities — Contact Count Max (5) + Pad Type (Clickpad = 0)
 *     - Report ID 3 (Feature): PTPHQA 256-byte Device Certification Status blob (Page 0xFF00, Usage 0xC5)
 *  2. Digitizer / Configuration (0x0D / 0x0E):
 *     - Report ID 4 (Feature): Input Mode (0x00 = Mouse fallback, 0x03 = Precision Touchpad)
 *     - Report ID 5 (Feature): Selective Reporting (Surface Switch + Button Switch)
 *  3. Generic Desktop / Mouse (0x01 / 0x02):
 *     - Report ID 6 (Input): Standard 3-button + X/Y/Wheel relative mouse fallback (4 bytes payload)
 *
 * Physical surface geometry:
 *  - X: Logical 0..4095 mapped to 0..130.0 mm (31.50 counts/mm ≈ 800 DPI)
 *  - Y: Logical 0..2560 mapped to 0..81.3 mm  (31.49 counts/mm ≈ 800 DPI)
 *  - Equal X/Y physical DPI guarantees circular gestures and 1:1 tracking geometry on Windows.
 */
object PtpHidDescriptor {

    // Report IDs (prepended automatically by Android BluetoothHidDevice.sendReport/replyReport)
    const val REPORT_ID_TOUCHPAD: Byte = 0x01
    const val REPORT_ID_CAPABILITIES: Byte = 0x02
    const val REPORT_ID_PTPHQA: Byte = 0x03
    const val REPORT_ID_INPUT_MODE: Byte = 0x04
    const val REPORT_ID_SELECTIVE_REPORTING: Byte = 0x05
    const val REPORT_ID_MOUSE: Byte = 0x06

    // Touchpad geometry & protocol limits
    const val MAX_CONTACTS: Int = 5
    const val PAD_TYPE_CLICKPAD: Byte = 0x00 // Depressible clickpad (Apple Magic Trackpad style)

    const val LOGICAL_MAX_X: Int = 4095 // 0x0FFF
    const val LOGICAL_MAX_Y: Int = 2560 // 0x0A00

    // Units: SI Linear cm with exponent -2 => 0.01 cm = 0.1 mm per unit
    const val PHYSICAL_MAX_X_TENTH_MM: Int = 1300 // 130.0 mm (0x0514)
    const val PHYSICAL_MAX_Y_TENTH_MM: Int = 813  // 81.3 mm  (0x032D)

    // Payload sizes (EXCLUDING Report ID byte — Android BluetoothHidDevice prepends the ID)
    const val CONTACT_BYTES: Int = 5
    const val TOUCHPAD_INPUT_REPORT_BYTES: Int = (MAX_CONTACTS * CONTACT_BYTES) + 2 + 1 + 1 // 29 bytes
    const val CAPABILITIES_FEATURE_REPORT_BYTES: Int = 2
    const val PTPHQA_FEATURE_REPORT_BYTES: Int = 256
    const val INPUT_MODE_FEATURE_REPORT_BYTES: Int = 1
    const val SELECTIVE_REPORTING_FEATURE_REPORT_BYTES: Int = 1
    const val MOUSE_INPUT_REPORT_BYTES: Int = 4

    // Windows Precision Touchpad Input Mode values (Usage 0x52)
    const val INPUT_MODE_MOUSE: Byte = 0x00
    const val INPUT_MODE_PTP: Byte = 0x03

    /**
     * Emits one 5-byte Finger Logical Collection:
     *  Byte 0: [bit0: Confidence] [bit1: Tip Switch] [bits2..3: Const Pad] [bits4..7: Contact ID 0..15]
     *  Bytes 1..2: X (uint16 LE, 0..4095 -> 0..130.0 mm)
     *  Bytes 3..4: Y (uint16 LE, 0..2560 -> 0..81.3 mm)
     *
     * Global items LOGICAL_MINIMUM(0), PHYSICAL_MINIMUM(0), UNIT_EXPONENT(-2), and UNIT(0x11)
     * are initialized once on slot 0 to keep the full Bluetooth SDP descriptor comfortably under 512 bytes.
     */
    private fun fingerCollectionBytes(initGlobals: Boolean): IntArray {
        val list = ArrayList<Int>(64)
        fun add(vararg b: Int) {
            for (v in b) list.add(v)
        }

        add(
            0x05, 0x0D,             // USAGE_PAGE (Digitizers)
            0x09, 0x22,             // USAGE (Finger)
            0xA1, 0x02              // COLLECTION (Logical)
        )

        if (initGlobals) {
            add(
                0x15, 0x00,         //   LOGICAL_MINIMUM (0)
                0x35, 0x00          //   PHYSICAL_MINIMUM (0)
            )
        } else {
            // Clear physical scaling on dimensionless flags/ID fields
            add(0x45, 0x00)         //   PHYSICAL_MAXIMUM (0)
        }

        add(
            // Confidence (1 bit) + Tip Switch (1 bit)
            0x25, 0x01,             //   LOGICAL_MAXIMUM (1)
            0x09, 0x47,             //   USAGE (Confidence)
            0x09, 0x42,             //   USAGE (Tip Switch)
            0x75, 0x01,             //   REPORT_SIZE (1)
            0x95, 0x02,             //   REPORT_COUNT (2)
            0x81, 0x02,             //   INPUT (Data,Var,Abs)

            // 2-bit constant padding (REPORT_SIZE=1, REPORT_COUNT=2 still active)
            0x81, 0x03,             //   INPUT (Cnst,Var,Abs)

            // Contact Identifier (4 bits: 0..15)
            0x75, 0x04,             //   REPORT_SIZE (4)
            0x95, 0x01,             //   REPORT_COUNT (1)
            0x25, 0x0F,             //   LOGICAL_MAXIMUM (15)
            0x09, 0x51,             //   USAGE (Contact Identifier)
            0x81, 0x02,             //   INPUT (Data,Var,Abs)

            // X and Y coordinates in 0.1 mm physical units (SI Linear cm, exponent -2)
            0x05, 0x01              //   USAGE_PAGE (Generic Desktop)
        )

        if (initGlobals) {
            add(
                0x55, 0x0E,         //   UNIT_EXPONENT (-2)
                0x65, 0x11          //   UNIT (SI Lin: cm)
            )
        }

        add(
            // REPORT_COUNT is already 1 from Contact Identifier
            0x75, 0x10,             //   REPORT_SIZE (16)

            // X: Logical 0..4095 (0x0FFF), Physical 0..1300 (0x0514 = 130.0 mm)
            0x26, 0xFF, 0x0F,       //   LOGICAL_MAXIMUM (4095)
            0x46, 0x14, 0x05,       //   PHYSICAL_MAXIMUM (1300)
            0x09, 0x30,             //   USAGE (X)
            0x81, 0x02,             //   INPUT (Data,Var,Abs)

            // Y: Logical 0..2560 (0x0A00), Physical 0..813 (0x032D = 81.3 mm)
            0x26, 0x00, 0x0A,       //   LOGICAL_MAXIMUM (2560)
            0x46, 0x2D, 0x03,       //   PHYSICAL_MAXIMUM (813)
            0x09, 0x31,             //   USAGE (Y)
            0x81, 0x02,             //   INPUT (Data,Var,Abs)

            0xC0                    // END_COLLECTION (Logical Finger)
        )

        return list.toIntArray()
    }

    val DESCRIPTOR: ByteArray = buildDescriptor()

    private fun buildDescriptor(): ByteArray {
        val out = ArrayList<Byte>(512)
        fun emit(vararg bytes: Int) {
            for (b in bytes) out.add((b and 0xFF).toByte())
        }

        // =========================================================================
        // TLC 1: Windows Precision Touchpad (Digitizer Page 0x0D, Usage 0x05)
        // =========================================================================
        emit(
            0x05, 0x0D,         // USAGE_PAGE (Digitizers)
            0x09, 0x05,         // USAGE (Touch Pad)
            0xA1, 0x01,         // COLLECTION (Application)
            0x85, REPORT_ID_TOUCHPAD.toInt() // REPORT_ID (1)
        )

        // 5 Parallel-mode Finger Logical Collections (5 * 5 = 25 bytes)
        for (slot in 0 until MAX_CONTACTS) {
            emit(*fingerCollectionBytes(initGlobals = slot == 0))
        }

        // Scan Time (2 bytes, uint16 LE, 100-microsecond ticks: 10^-4 seconds)
        emit(
            0x05, 0x0D,                     // USAGE_PAGE (Digitizers)
            0x55, 0x0C,                     // UNIT_EXPONENT (-4)
            0x66, 0x01, 0x10,               // UNIT (SI Time: s)
            0x15, 0x00,                     // LOGICAL_MINIMUM (0)
            0x35, 0x00,                     // PHYSICAL_MINIMUM (0)
            0x47, 0xFF, 0xFF, 0x00, 0x00,   // PHYSICAL_MAXIMUM (65535)
            0x27, 0xFF, 0xFF, 0x00, 0x00,   // LOGICAL_MAXIMUM (65535)
            0x75, 0x10,                     // REPORT_SIZE (16)
            0x95, 0x01,                     // REPORT_COUNT (1)
            0x09, 0x56,                     // USAGE (Scan Time)
            0x81, 0x02                      // INPUT (Data,Var,Abs)
        )

        // Contact Count (1 byte, 0..5)
        emit(
            0x55, 0x00,                     // UNIT_EXPONENT (0)
            0x65, 0x00,                     // UNIT (None)
            0x45, 0x00,                     // PHYSICAL_MAXIMUM (0)
            0x25, MAX_CONTACTS,             // LOGICAL_MAXIMUM (5)
            0x75, 0x08,                     // REPORT_SIZE (8)
            0x95, 0x01,                     // REPORT_COUNT (1)
            0x09, 0x54,                     // USAGE (Contact Count)
            0x81, 0x02                      // INPUT (Data,Var,Abs)
        )

        // Clickpad Integrated Button 1 (1 bit) + 7 bits padding = 1 byte
        emit(
            0x05, 0x09,                     // USAGE_PAGE (Button)
            0x09, 0x01,                     // USAGE (Button 1)
            0x25, 0x01,                     // LOGICAL_MAXIMUM (1)
            0x75, 0x01,                     // REPORT_SIZE (1)
            0x95, 0x01,                     // REPORT_COUNT (1)
            0x81, 0x02,                     // INPUT (Data,Var,Abs)
            0x95, 0x07,                     // REPORT_COUNT (7)
            0x81, 0x03                      // INPUT (Cnst,Var,Abs)
        )

        // Feature Report 2: Device Capabilities (Contact Count Maximum + Pad Type)
        emit(
            0x05, 0x0D,                         // USAGE_PAGE (Digitizers)
            0x85, REPORT_ID_CAPABILITIES.toInt(), // REPORT_ID (2)
            0x09, 0x55,                         // USAGE (Contact Count Maximum)
            0x09, 0x59,                         // USAGE (Pad Type)
            0x15, 0x00,                         // LOGICAL_MINIMUM (0)
            0x25, 0x0F,                         // LOGICAL_MAXIMUM (15)
            0x75, 0x08,                         // REPORT_SIZE (8)
            0x95, 0x02,                         // REPORT_COUNT (2)
            0xB1, 0x02                          // FEATURE (Data,Var,Abs)
        )

        // Feature Report 3: PTPHQA Device Certification Status Blob (256 bytes)
        emit(
            0x06, 0x00, 0xFF,                   // USAGE_PAGE (Vendor Defined 0xFF00)
            0x85, REPORT_ID_PTPHQA.toInt(),     // REPORT_ID (3)
            0x09, 0xC5,                         // USAGE (Vendor Usage 0xC5 — PTPHQA)
            0x15, 0x00,                         // LOGICAL_MINIMUM (0)
            0x26, 0xFF, 0x00,                   // LOGICAL_MAXIMUM (255)
            0x75, 0x08,                         // REPORT_SIZE (8)
            0x96, 0x00, 0x01,                   // REPORT_COUNT (256)
            0xB1, 0x02,                         // FEATURE (Data,Var,Abs)
            0xC0                                // END_COLLECTION (Touch Pad TLC)
        )

        // =========================================================================
        // TLC 2: Windows Precision Touchpad Configuration (0x0D / 0x0E)
        // =========================================================================
        emit(
            0x05, 0x0D,                                 // USAGE_PAGE (Digitizers)
            0x09, 0x0E,                                 // USAGE (Configuration)
            0xA1, 0x01,                                 // COLLECTION (Application)

            // Feature Report 4: Input Mode (0 = Mouse, 3 = Windows Precision Touchpad)
            0x85, REPORT_ID_INPUT_MODE.toInt(),         //   REPORT_ID (4)
            0x09, 0x22,                                 //   USAGE (Finger)
            0xA1, 0x02,                                 //   COLLECTION (Logical)
            0x09, 0x52,                                 //     USAGE (Input Mode)
            0x15, 0x00,                                 //     LOGICAL_MINIMUM (0)
            0x25, 0x0A,                                 //     LOGICAL_MAXIMUM (10)
            0x75, 0x08,                                 //     REPORT_SIZE (8)
            0x95, 0x01,                                 //     REPORT_COUNT (1)
            0xB1, 0x02,                                 //     FEATURE (Data,Var,Abs)
            0xC0,                                       //   END_COLLECTION

            // Feature Report 5: Selective Reporting (Surface Switch + Button Switch)
            0x85, REPORT_ID_SELECTIVE_REPORTING.toInt(), //  REPORT_ID (5)
            0x09, 0x22,                                 //   USAGE (Finger)
            0xA1, 0x02,                                 //   COLLECTION (Logical)
            0x09, 0x57,                                 //     USAGE (Surface Switch)
            0x09, 0x58,                                 //     USAGE (Button Switch)
            0x15, 0x00,                                 //     LOGICAL_MINIMUM (0)
            0x25, 0x01,                                 //     LOGICAL_MAXIMUM (1)
            0x75, 0x01,                                 //     REPORT_SIZE (1)
            0x95, 0x02,                                 //     REPORT_COUNT (2)
            0xB1, 0x02,                                 //     FEATURE (Data,Var,Abs)
            0x95, 0x06,                                 //     REPORT_COUNT (6)
            0xB1, 0x03,                                 //     FEATURE (Cnst,Var,Abs)
            0xC0,                                       //   END_COLLECTION
            0xC0                                        // END_COLLECTION (Configuration TLC)
        )

        // =========================================================================
        // TLC 3: Standard Relative Mouse Fallback (Generic Desktop 0x01 / 0x02)
        // =========================================================================
        emit(
            0x05, 0x01,                     // USAGE_PAGE (Generic Desktop)
            0x09, 0x02,                     // USAGE (Mouse)
            0xA1, 0x01,                     // COLLECTION (Application)
            0x85, REPORT_ID_MOUSE.toInt(),  //   REPORT_ID (6)
            0x09, 0x01,                     //   USAGE (Pointer)
            0xA1, 0x00,                     //   COLLECTION (Physical)
            0x05, 0x09,                     //     USAGE_PAGE (Button)
            0x19, 0x01,                     //     USAGE_MINIMUM (Button 1)
            0x29, 0x03,                     //     USAGE_MAXIMUM (Button 3)
            0x15, 0x00,                     //     LOGICAL_MINIMUM (0)
            0x25, 0x01,                     //     LOGICAL_MAXIMUM (1)
            0x75, 0x01,                     //     REPORT_SIZE (1)
            0x95, 0x03,                     //     REPORT_COUNT (3)
            0x81, 0x02,                     //     INPUT (Data,Var,Abs)
            0x95, 0x05,                     //     REPORT_COUNT (5)
            0x81, 0x03,                     //     INPUT (Cnst,Var,Abs)
            0x05, 0x01,                     //     USAGE_PAGE (Generic Desktop)
            0x09, 0x30,                     //     USAGE (X)
            0x09, 0x31,                     //     USAGE (Y)
            0x09, 0x38,                     //     USAGE (Wheel)
            0x15, 0x81,                     //     LOGICAL_MINIMUM (-127)
            0x25, 0x7F,                     //     LOGICAL_MAXIMUM (127)
            0x75, 0x08,                     //     REPORT_SIZE (8)
            0x95, 0x03,                     //     REPORT_COUNT (3)
            0x81, 0x06,                     //     INPUT (Data,Var,Rel)
            0xC0,                           //   END_COLLECTION (Physical)
            0xC0                            // END_COLLECTION (Mouse TLC)
        )

        return out.toByteArray()
    }

    /**
     * Standard 256-byte default PTPHQA Device Certification Status blob.
     *
     * On Windows 10 and Windows 11, reporting a cryptographically signed blob is optional,
     * but exposing the 256-byte Usage 0xC5 feature report and returning a 256-byte response
     * is mandatory for the Windows HID Precision Touchpad stack to activate full multi-touch mode.
     */
    val PTPHQA_CERTIFICATION_BLOB: ByteArray = ByteArray(PTPHQA_FEATURE_REPORT_BYTES).apply {
        val header = intArrayOf(
            0xFC, 0x28, 0xFE, 0x84, 0x40, 0xCB, 0x9A, 0x87,
            0x0D, 0xBE, 0x57, 0x3C, 0xB6, 0x70, 0x09, 0x88,
            0x07, 0x97, 0x2D, 0x2B, 0xE3, 0x38, 0x34, 0xB6,
            0x6C, 0xED, 0xB0, 0xF7, 0xE5, 0x9C, 0xF6, 0xC2,
            0x2E, 0x84, 0x1B, 0xE8, 0xB4, 0x51, 0x78, 0x43,
            0x1F, 0x28, 0x4B, 0x7C, 0x2D, 0x53, 0xAF, 0xFC,
            0x47, 0x70, 0x1B, 0x59, 0x6F, 0x74, 0x43, 0xC4,
            0xF3, 0x47, 0x18, 0x53, 0x1A, 0xA2, 0xA1, 0x71,
            0xC7, 0x95, 0x0E, 0x31, 0x55, 0x21, 0xD3, 0xB5,
            0x1E, 0xE9, 0x0C, 0xBA, 0xEC, 0xB8, 0x89, 0x19,
            0x3E, 0xB3, 0xAF, 0x75, 0x81, 0x9D, 0x53, 0xB9,
            0x41, 0x57, 0xF4, 0x6D, 0x39, 0x25, 0x29, 0x7C,
            0x87, 0xD9, 0xB4, 0x98, 0x45, 0x7D, 0xA7, 0x26,
            0x9C, 0x65, 0x3B, 0x85, 0x68, 0x89, 0xD7, 0x3B,
            0xBD, 0xFF, 0x14, 0x67, 0xF2, 0x2B, 0xF0, 0x2A,
            0x41, 0x54, 0xF0, 0xFD, 0x2C, 0x66, 0x7C, 0xF8,
            0xC0, 0x8F, 0x33, 0x13, 0x03, 0xF1, 0xD3, 0xC1,
            0x0B, 0x89, 0xD9, 0x1B, 0x62, 0xCD, 0x51, 0xB7,
            0x80, 0xB8, 0xAF, 0x3A, 0x10, 0xC1, 0x8A, 0x5B,
            0xE8, 0x8A, 0x56, 0xF0, 0x8C, 0xAA, 0xFA, 0x35,
            0xE9, 0x42, 0xC4, 0xD8, 0x55, 0xC3, 0x38, 0xCC,
            0x2B, 0x53, 0x5C, 0x69, 0x52, 0xD5, 0xC8, 0x73,
            0x02, 0x38, 0x7C, 0x73, 0xB6, 0x41, 0xE7, 0xFF,
            0x05, 0xD8, 0x2B, 0x79, 0x9A, 0xE2, 0x34, 0x60,
            0x8F, 0xA3, 0x32, 0x1F, 0x09, 0x78, 0x62, 0xBC,
            0x80, 0xE3, 0x0F, 0xBD, 0x65, 0x20, 0x08, 0x13,
            0xC1, 0xE2, 0xEE, 0x53, 0x2D, 0x86, 0x7E, 0xA7,
            0x5A, 0xC5, 0xD3, 0x7D, 0x98, 0xBE, 0x31, 0x48,
            0x1F, 0xFB, 0xDA, 0xAF, 0xA2, 0xA8, 0x6A, 0x89,
            0xD6, 0xBF, 0xF2, 0xD3, 0x32, 0x2A, 0x9A, 0xE4,
            0xCF, 0x17, 0xB7, 0xB8, 0xF4, 0xE1, 0x33, 0x08,
            0x24, 0x8B, 0xC4, 0x43, 0xA5, 0xE5, 0x24, 0xC2
        )
        for (i in header.indices) {
            this[i] = (header[i] and 0xFF).toByte()
        }
    }
}
