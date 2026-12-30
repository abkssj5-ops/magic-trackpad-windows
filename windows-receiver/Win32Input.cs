using System.Runtime.InteropServices;

namespace MagicTrackpadReceiver;

/// <summary>
/// High-precision native Win32 SendInput wrapper for sub-pixel pointer movement,
/// Windows 11 fractional high-resolution scrolling, pinch zoom, and multi-finger shortcuts.
/// Runs 100% in user mode — zero kernel driver signing or Secure Boot changes required.
/// </summary>
public static class Win32Input
{
    private const uint INPUT_MOUSE = 0;
    private const uint INPUT_KEYBOARD = 1;

    private const uint MOUSEEVENTF_MOVE = 0x0001;
    private const uint MOUSEEVENTF_LEFTDOWN = 0x0002;
    private const uint MOUSEEVENTF_LEFTUP = 0x0004;
    private const uint MOUSEEVENTF_RIGHTDOWN = 0x0008;
    private const uint MOUSEEVENTF_RIGHTUP = 0x0010;
    private const uint MOUSEEVENTF_MIDDLEDOWN = 0x0020;
    private const uint MOUSEEVENTF_MIDDLEUP = 0x0040;
    private const uint MOUSEEVENTF_WHEEL = 0x0800;
    private const uint MOUSEEVENTF_HWHEEL = 0x1000;

    private const uint KEYEVENTF_KEYUP = 0x0002;
    private const uint KEYEVENTF_UNICODE = 0x0004;

    public const ushort VK_BACK = 0x08;
    public const ushort VK_TAB = 0x09;
    public const ushort VK_RETURN = 0x0D;
    public const ushort VK_ESCAPE = 0x1B;
    public const ushort VK_SPACE = 0x20;
    public const ushort VK_LEFT = 0x25;
    public const ushort VK_UP = 0x26;
    public const ushort VK_RIGHT = 0x27;
    public const ushort VK_DOWN = 0x28;
    public const ushort VK_DELETE = 0x2E;
    public const ushort VK_LCONTROL = 0xA2;
    public const ushort VK_LMENU = 0xA4;   // Left Alt
    public const ushort VK_LSHIFT = 0xA0;
    public const ushort VK_LWIN = 0x5B;
    public const ushort VK_D = 0x44;
    public const ushort VK_N = 0x4E;

    [StructLayout(LayoutKind.Sequential)]
    private struct INPUT
    {
        public uint type;
        public InputUnion U;
    }

    [StructLayout(LayoutKind.Explicit)]
    private struct InputUnion
    {
        [FieldOffset(0)] public MOUSEINPUT mi;
        [FieldOffset(0)] public KEYBDINPUT ki;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MOUSEINPUT
    {
        public int dx;
        public int dy;
        public int mouseData;
        public uint dwFlags;
        public uint time;
        public nuint dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct KEYBDINPUT
    {
        public ushort wVk;
        public ushort wScan;
        public uint dwFlags;
        public uint time;
        public nuint dwExtraInfo;
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);

    private static void SendMouse(uint flags, int dx = 0, int dy = 0, int data = 0)
    {
        var input = new INPUT
        {
            type = INPUT_MOUSE,
            U = new InputUnion
            {
                mi = new MOUSEINPUT
                {
                    dx = dx,
                    dy = dy,
                    mouseData = data,
                    dwFlags = flags
                }
            }
        };
        SendInput(1, new[] { input }, Marshal.SizeOf<INPUT>());
    }

    public static void MoveRelative(int dx, int dy)
    {
        if (dx == 0 && dy == 0) return;
        SendMouse(MOUSEEVENTF_MOVE, dx, dy);
    }

    public static void LeftDown() => SendMouse(MOUSEEVENTF_LEFTDOWN);
    public static void LeftUp() => SendMouse(MOUSEEVENTF_LEFTUP);
    public static void RightDown() => SendMouse(MOUSEEVENTF_RIGHTDOWN);
    public static void RightUp() => SendMouse(MOUSEEVENTF_RIGHTUP);
    public static void MiddleClick()
    {
        SendMouse(MOUSEEVENTF_MIDDLEDOWN);
        SendMouse(MOUSEEVENTF_MIDDLEUP);
    }

    public static void LeftClick()
    {
        SendMouse(MOUSEEVENTF_LEFTDOWN);
        SendMouse(MOUSEEVENTF_LEFTUP);
    }

    public static void RightClick()
    {
        SendMouse(MOUSEEVENTF_RIGHTDOWN);
        SendMouse(MOUSEEVENTF_RIGHTUP);
    }

    /// <summary>
    /// High-resolution fractional scroll (Windows 11 supports smooth sub-120 WHEEL_DELTA increments).
    /// </summary>
    public static void ScrollVertical(int wheelDelta)
    {
        if (wheelDelta == 0) return;
        SendMouse(MOUSEEVENTF_WHEEL, data: wheelDelta);
    }

    public static void ScrollHorizontal(int wheelDelta)
    {
        if (wheelDelta == 0) return;
        SendMouse(MOUSEEVENTF_HWHEEL, data: wheelDelta);
    }

    /// <summary>
    /// Smooth pinch-to-zoom using Ctrl + Wheel.
    /// </summary>
    public static void ZoomStep(int wheelDelta)
    {
        if (wheelDelta == 0) return;
        var inputs = new[]
        {
            KeyInput(VK_LCONTROL, keyUp: false),
            new INPUT
            {
                type = INPUT_MOUSE,
                U = new InputUnion
                {
                    mi = new MOUSEINPUT { mouseData = wheelDelta, dwFlags = MOUSEEVENTF_WHEEL }
                }
            },
            KeyInput(VK_LCONTROL, keyUp: true)
        };
        SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<INPUT>());
    }

    public static void SendShortcut(params ushort[] virtualKeys)
    {
        if (virtualKeys.Length == 0) return;
        var inputs = new INPUT[virtualKeys.Length * 2];
        for (int i = 0; i < virtualKeys.Length; i++)
        {
            inputs[i] = KeyInput(virtualKeys[i], keyUp: false);
        }
        for (int i = 0; i < virtualKeys.Length; i++)
        {
            inputs[virtualKeys.Length + i] = KeyInput(virtualKeys[virtualKeys.Length - 1 - i], keyUp: true);
        }
        SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<INPUT>());
    }

    public static void SendUnicodeChar(char ch)
    {
        var inputs = new[]
        {
            new INPUT
            {
                type = INPUT_KEYBOARD,
                U = new InputUnion
                {
                    ki = new KEYBDINPUT { wVk = 0, wScan = ch, dwFlags = KEYEVENTF_UNICODE }
                }
            },
            new INPUT
            {
                type = INPUT_KEYBOARD,
                U = new InputUnion
                {
                    ki = new KEYBDINPUT { wVk = 0, wScan = ch, dwFlags = KEYEVENTF_UNICODE | KEYEVENTF_KEYUP }
                }
            }
        };
        SendInput(2, inputs, Marshal.SizeOf<INPUT>());
    }

    public static void SendVirtualKeyWithModifiers(ushort vk, byte modifierMask)
    {
        var keys = new List<ushort>(5);
        if ((modifierMask & 0x01) != 0) keys.Add(VK_LCONTROL);
        if ((modifierMask & 0x02) != 0) keys.Add(VK_LSHIFT);
        if ((modifierMask & 0x04) != 0) keys.Add(VK_LMENU);
        if ((modifierMask & 0x08) != 0) keys.Add(VK_LWIN);
        keys.Add(vk);
        SendShortcut(keys.ToArray());
    }

    private static INPUT KeyInput(ushort vk, bool keyUp) => new()
    {
        type = INPUT_KEYBOARD,
        U = new InputUnion
        {
            ki = new KEYBDINPUT
            {
                wVk = vk,
                dwFlags = keyUp ? KEYEVENTF_KEYUP : 0
            }
        }
    };
}
