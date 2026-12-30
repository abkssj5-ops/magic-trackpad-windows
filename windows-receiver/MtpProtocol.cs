using System.Buffers.Binary;

namespace MagicTrackpadReceiver;

public enum WireEventKind : byte
{
    Down = 0,
    PointerDown = 1,
    Move = 2,
    PointerUp = 3,
    Up = 4,
    Cancel = 5,
    ClickOnly = 6,
    Heartbeat = 7,
    KeyEvent = 8
}

public readonly record struct WireKeyEvent(
    byte Action,        // 0 = UnicodeChar, 1 = VirtualKeyTap
    byte ModifierMask,  // bit0=Ctrl, bit1=Shift, bit2=Alt, bit3=Win
    ushort Code
);

public readonly record struct WireContact(
    byte ContactId,
    bool Confidence,
    bool TipSwitch,
    float XMm,
    float YMm
);

public readonly record struct WireTouchFrame(
    WireEventKind Kind,
    bool LeftButtonDown,
    bool RightButtonDown,
    long TimestampMs,
    ushort Sequence,
    WireContact[] Contacts,
    WireKeyEvent KeyEvent = default
);

/// <summary>
/// Decodes 48-byte fixed binary MTP1 frames streamed over USB TCP_NODELAY (port 39482).
/// Coordinates arrive in 0.01 mm precision (2,540 DPI) for all 5 fingers atomically.
/// </summary>
public static class MtpProtocol
{
    public const int FrameSize = 48;
    public const int TcpPort = 39482;
    public const int DiscoveryUdpPort = 39483;

    public static readonly byte[] Magic = { 0x4D, 0x54, 0x50, 0x31 }; // "MTP1"

    public static bool TryDecode(ReadOnlySpan<byte> buf, out WireTouchFrame frame)
    {
        frame = default;
        if (buf.Length < FrameSize) return false;
        if (buf[0] != Magic[0] || buf[1] != Magic[1] || buf[2] != Magic[2] || buf[3] != Magic[3])
        {
            return false;
        }

        var kind = (WireEventKind)buf[4];
        long tsMs = BinaryPrimitives.ReadInt64LittleEndian(buf.Slice(8, 8));
        ushort seq = BinaryPrimitives.ReadUInt16LittleEndian(buf.Slice(46, 2));

        if (kind == WireEventKind.KeyEvent)
        {
            byte keyAction = buf[5];
            byte modMask = buf[6];
            ushort code = BinaryPrimitives.ReadUInt16LittleEndian(buf.Slice(16, 2));
            frame = new WireTouchFrame(
                kind,
                LeftButtonDown: false,
                RightButtonDown: false,
                TimestampMs: tsMs,
                Sequence: seq,
                Contacts: Array.Empty<WireContact>(),
                KeyEvent: new WireKeyEvent(keyAction, modMask, code)
            );
            return true;
        }

        int count = Math.Clamp(buf[5], (byte)0, (byte)5);
        byte flags = buf[6];
        bool leftDown = (flags & 0x01) != 0;
        bool rightDown = (flags & 0x02) != 0;

        var contacts = new WireContact[count];
        for (int i = 0; i < count; i++)
        {
            int offset = 16 + i * 6;
            byte id = buf[offset];
            byte cFlags = buf[offset + 1];
            bool confidence = (cFlags & 0x01) != 0;
            bool tipSwitch = (cFlags & 0x02) != 0;
            ushort xHundredthMm = BinaryPrimitives.ReadUInt16LittleEndian(buf.Slice(offset + 2, 2));
            ushort yHundredthMm = BinaryPrimitives.ReadUInt16LittleEndian(buf.Slice(offset + 4, 2));
            contacts[i] = new WireContact(id, confidence, tipSwitch, xHundredthMm / 100f, yHundredthMm / 100f);
        }

        frame = new WireTouchFrame(kind, leftDown, rightDown, tsMs, seq, contacts);
        return true;
    }
}
