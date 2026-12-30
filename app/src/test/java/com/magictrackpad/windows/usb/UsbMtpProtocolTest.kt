package com.magictrackpad.windows.usb

import com.magictrackpad.windows.touch.PointerEventKind
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Verifies exact 48-byte binary compatibility between Android's UsbMtpProtocol.encodeFrame
 * and the Windows C# Receiver's MtpProtocol.TryDecode.
 */
class UsbMtpProtocolTest {

    @Test
    fun encodes48ByteMtp1FrameWithExactLittleEndianLayout() {
        val frame = UsbTouchFrame(
            kind = PointerEventKind.MOVE,
            leftButtonDown = true,
            rightButtonDown = false,
            timestampMs = 0x0102030405060708L,
            contacts = listOf(
                UsbContactMm(contactId = 2, confidence = true, tipSwitch = true, xMm = 65.25f, yMm = 40.50f),
                UsbContactMm(contactId = 4, confidence = true, tipSwitch = false, xMm = 129.99f, yMm = 81.30f)
            )
        )

        val buf = UsbMtpProtocol.encodeFrame(frame, sequence = 0x1234)
        assertEquals(48, buf.size)

        // Magic "MTP1"
        assertEquals('M'.code.toByte(), buf[0])
        assertEquals('T'.code.toByte(), buf[1])
        assertEquals('P'.code.toByte(), buf[2])
        assertEquals('1'.code.toByte(), buf[3])

        // Kind = MOVE (2), ContactCount = 2, ButtonFlags = 0x01
        assertEquals(2.toByte(), buf[4])
        assertEquals(2.toByte(), buf[5])
        assertEquals(1.toByte(), buf[6])

        // Timestamp LE
        assertEquals(0x08.toByte(), buf[8])
        assertEquals(0x07.toByte(), buf[9])
        assertEquals(0x01.toByte(), buf[15])

        // Contact 0: id=2, flags=0x03, x=6525 (0x197D), y=4050 (0x0FD2)
        assertEquals(2.toByte(), buf[16])
        assertEquals(3.toByte(), buf[17])
        assertEquals(0x7D.toByte(), buf[18])
        assertEquals(0x19.toByte(), buf[19])
        assertEquals(0xD2.toByte(), buf[20])
        assertEquals(0x0F.toByte(), buf[21])

        // Contact 1: id=4, flags=0x01, x=12999 (0x32C7), y=8130 (0x1FC2)
        assertEquals(4.toByte(), buf[22])
        assertEquals(1.toByte(), buf[23])
        assertEquals(0xC7.toByte(), buf[24])
        assertEquals(0x32.toByte(), buf[25])
        assertEquals(0xC2.toByte(), buf[26])
        assertEquals(0x1F.toByte(), buf[27])

        // Sequence 0x1234 LE
        assertEquals(0x34.toByte(), buf[46])
        assertEquals(0x12.toByte(), buf[47])
    }
}
