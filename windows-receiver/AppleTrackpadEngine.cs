using System.Diagnostics;

namespace MagicTrackpadReceiver;

public sealed class ReceiverTuning
{
    public float PointerSpeed { get; set; } = 1.0f;         // 0.3 .. 2.0
    public float ScrollSpeed { get; set; } = 1.0f;          // 0.4 .. 2.2
    public bool NaturalScroll { get; set; } = true;         // macOS natural scroll direction
    public bool ScrollInertia { get; set; } = true;         // macOS exponential momentum decay
    public bool ThreeFingerDrag { get; set; } = true;       // ON by default: effortless macOS text select & drag
    public bool TapToClick { get; set; } = true;
}

/// <summary>
/// Laser-accurate Apple Magic Trackpad gesture, pointer acceleration, and inertial scroll engine.
///
/// v1.2.1 fixes:
///  - Smoothed EMA velocity + calibrated 5.5 px/mm base DPI (eliminates erratic acceleration jumps
///    and Windows double-acceleration overshoot so 1-pixel text cursor targeting is effortless).
///  - Rock-solid text selection & dragging via ALL 3 methods:
///      1. Hold bottom Left Click zone with thumb + drag with index finger (zero ACTION_CANCEL!)
///      2. Authentic macOS 3-Finger Drag (ON by default, with 220 ms reposition grace window!)
///      3. Double-Tap-and-Hold Drag (320 ms window)
/// </summary>
public sealed class AppleTrackpadEngine : IDisposable
{
    private readonly ReceiverTuning _tuning;
    private readonly object _lock = new();
    private readonly System.Threading.Timer _physicsTimer;

    // Sub-pixel pointer & scroll accumulators
    private float _ptrAccumX;
    private float _ptrAccumY;
    private float _scrollAccumX;
    private float _scrollAccumY;
    private float _pinchAccumMm;

    // Smoothed velocity (mm/s) to eliminate millisecond timestamp quantization jitter
    private float _smoothedSpeedMmSec;

    // Active finger tracking by contactId
    private readonly Dictionary<byte, (float X, float Y)> _prevPositions = new();

    // Gesture session state
    private long _sessionStartMs;
    private long _lastFrameMs;
    private int _sessionMaxFingers;
    private float _sessionTotalTravelMm;
    private bool _sessionHadPhysicalClick;
    private bool _multiSwipeTriggered;
    private float _multiSwipeDxMm;
    private float _multiSwipeDyMm;
    private float _prevPinchSpanMm = -1f;

    // Double-tap-and-drag state
    private long _lastSingleTapUpMs;
    private bool _doubleTapCandidate;
    private bool _doubleTapDragActive;

    // macOS 3-finger drag state (with 220 ms lift-grace for picking up fingers mid-selection)
    private bool _threeFingerDragHolding;
    private double _threeFingerReleaseDeadlineSec = -1.0;

    // Physical clickpad state (managed independently from finger cancels!)
    private bool _physLeftHeld;
    private bool _physRightHeld;

    // Inertial scroll physics state (120Hz decay timer)
    private float _inertiaVxMmSec;
    private float _inertiaVyMmSec;
    private bool _inertiaActive;
    private readonly Stopwatch _clock = Stopwatch.StartNew();
    private double _lastPhysicsTickSec;

    public string CurrentGestureLabel { get; private set; } = "Idle";

    public AppleTrackpadEngine(ReceiverTuning tuning)
    {
        _tuning = tuning;
        _lastPhysicsTickSec = _clock.Elapsed.TotalSeconds;
        _physicsTimer = new System.Threading.Timer(OnPhysicsTick, null, 8, 8);
    }

    public void ProcessFrame(in WireTouchFrame frame)
    {
        lock (_lock)
        {
            if (frame.Kind == WireEventKind.Heartbeat) return;

            if (frame.Kind == WireEventKind.KeyEvent)
            {
                HandleKeyEvent(frame.KeyEvent);
                return;
            }

            // Physical Clickpad button transitions ALWAYS apply cleanly (never dropped by touch Cancel)
            HandlePhysicalButtons(frame.LeftButtonDown, frame.RightButtonDown);

            if (frame.Kind == WireEventKind.ClickOnly)
            {
                CurrentGestureLabel = _physLeftHeld ? "Click Drag" : (_physRightHeld ? "Right Click" : "Idle");
                return;
            }

            var active = frame.Contacts.Where(c => c.Confidence && c.TipSwitch).ToArray();

            if (frame.Kind == WireEventKind.Cancel)
            {
                // Release tap/3F drags cleanly, but preserve physical button state controlled by HandlePhysicalButtons
                ReleaseVirtualDragsOnly();
                _prevPositions.Clear();
                StopInertia();
                CurrentGestureLabel = _physLeftHeld ? "Click Drag" : "Idle";
                return;
            }

            // Touching glass immediately brakes coasting inertial scroll
            if (active.Length > 0 && _inertiaActive)
            {
                StopInertia();
            }

            // Cancel pending 3-finger drag release if user puts 3 fingers back down within 220 ms grace window!
            if (_threeFingerDragHolding && active.Length >= 3)
            {
                _threeFingerReleaseDeadlineSec = -1.0;
            }

            if (frame.Kind == WireEventKind.Down || (_prevPositions.Count == 0 && active.Length > 0))
            {
                _sessionStartMs = frame.TimestampMs;
                _lastFrameMs = frame.TimestampMs;
                _sessionMaxFingers = active.Length;
                _sessionTotalTravelMm = 0f;
                _sessionHadPhysicalClick = frame.LeftButtonDown || frame.RightButtonDown;
                _multiSwipeTriggered = false;
                _multiSwipeDxMm = 0f;
                _multiSwipeDyMm = 0f;
                _prevPinchSpanMm = -1f;
                _smoothedSpeedMmSec = 0f;

                // Double-tap-and-drag candidate if landing within 320 ms of a clean 1-finger tap
                if (_tuning.TapToClick && !_physLeftHeld && active.Length == 1 &&
                    (frame.TimestampMs - _lastSingleTapUpMs) <= 320)
                {
                    _doubleTapCandidate = true;
                }
                else
                {
                    _doubleTapCandidate = false;
                }

                // If user puts 1 or 2 fingers down while 3-finger drag grace timer is ticking, commit release now
                if (_threeFingerDragHolding && active.Length < 3)
                {
                    CommitThreeFingerDragRelease();
                }

                SnapshotPositions(active);
                return;
            }

            if (active.Length > _sessionMaxFingers)
            {
                _sessionMaxFingers = active.Length;
                _doubleTapCandidate = false;
                if (active.Length >= 2 && _doubleTapDragActive)
                {
                    _doubleTapDragActive = false;
                    Win32Input.LeftUp();
                }
            }

            // Use realistic clamped dt so timestamp spikes never distort pointer speed
            float dtSec = Math.Clamp((frame.TimestampMs - _lastFrameMs) / 1000f, 0.004f, 0.05f);
            _lastFrameMs = frame.TimestampMs;

            if (frame.Kind == WireEventKind.Move && active.Length > 0)
            {
                if (active.Length == 1 && (_sessionMaxFingers == 1 || _physLeftHeld || _doubleTapDragActive))
                {
                    ProcessSingleFingerMove(active[0], dtSec);
                }
                else if (active.Length == 2 && !_physLeftHeld)
                {
                    ProcessTwoFingerMove(active[0], active[1], dtSec);
                }
                else if (active.Length == 3 && !_physLeftHeld)
                {
                    ProcessThreeFingerMove(active, dtSec);
                }
                else if (active.Length >= 4 && !_physLeftHeld)
                {
                    ProcessFourFingerMove(active);
                }
                else if (active.Length >= 1 && _physLeftHeld)
                {
                    // While physically holding Left Click, track primary moving finger smoothly for dragging/selection
                    ProcessSingleFingerMove(active[0], dtSec);
                }
            }

            // Finger lift-off / gesture end
            if (active.Length == 0 || frame.Kind == WireEventKind.Up)
            {
                long durationMs = Math.Max(0, frame.TimestampMs - _sessionStartMs);

                if (_doubleTapDragActive)
                {
                    _doubleTapDragActive = false;
                    Win32Input.LeftUp();
                }
                else if (_doubleTapCandidate && durationMs <= 215 && _sessionTotalTravelMm <= 3.5f)
                {
                    // Quick second tap without dragging = clean double-click!
                    Win32Input.LeftClick();
                    _doubleTapCandidate = false;
                    _lastSingleTapUpMs = 0;
                    CurrentGestureLabel = "Double-Click";
                }
                _doubleTapCandidate = false;

                // macOS 3-finger drag: start 220 ms reposition grace window instead of dropping instantly!
                if (_threeFingerDragHolding)
                {
                    _threeFingerReleaseDeadlineSec = _clock.Elapsed.TotalSeconds + 0.22;
                }

                // Launch macOS inertial scroll if lifting cleanly from a 2-finger flick
                if (_tuning.ScrollInertia && _sessionMaxFingers == 2 && !_physLeftHeld &&
                    MathF.Sqrt(_inertiaVxMmSec * _inertiaVxMmSec + _inertiaVyMmSec * _inertiaVyMmSec) > 22f)
                {
                    _inertiaActive = true;
                    _lastPhysicsTickSec = _clock.Elapsed.TotalSeconds;
                }
                else
                {
                    StopInertia();
                }

                // Tap-to-Click recognition (1F left click, 2F right click, 3F middle click, 4F notifications)
                if (_tuning.TapToClick && !_sessionHadPhysicalClick && !_physLeftHeld &&
                    !_multiSwipeTriggered && !_threeFingerDragHolding && CurrentGestureLabel != "Double-Click")
                {
                    if (_sessionMaxFingers == 1 && durationMs <= 215 && _sessionTotalTravelMm <= 3.5f)
                    {
                        Win32Input.LeftClick();
                        _lastSingleTapUpMs = frame.TimestampMs;
                        CurrentGestureLabel = "1F Tap";
                    }
                    else if (_sessionMaxFingers == 2 && durationMs <= 250 && _sessionTotalTravelMm <= 5.5f)
                    {
                        Win32Input.RightClick();
                        CurrentGestureLabel = "2F Right-Click";
                    }
                    else if (_sessionMaxFingers == 3 && durationMs <= 260 && _sessionTotalTravelMm <= 6.5f)
                    {
                        // 3-finger quick tap toggles the Flat 2-Layer Keyboard on the phone
                        CurrentGestureLabel = "3F Keyboard";
                    }
                    else if (_sessionMaxFingers >= 4 && durationMs <= 290 && _sessionTotalTravelMm <= 8.0f)
                    {
                        Win32Input.SendShortcut(Win32Input.VK_LWIN, Win32Input.VK_N);
                        CurrentGestureLabel = "4F Notifications";
                    }
                }

                _prevPositions.Clear();
                _prevPinchSpanMm = -1f;
                _smoothedSpeedMmSec = 0f;
                if (active.Length == 0 && !_threeFingerDragHolding && !_physLeftHeld)
                {
                    CurrentGestureLabel = _inertiaActive ? "Inertial Scroll" : "Idle";
                }
            }
            else
            {
                SnapshotPositions(active);
            }
        }
    }

    private void ProcessSingleFingerMove(WireContact c, float dtSec)
    {
        if (!_prevPositions.TryGetValue(c.ContactId, out var prev)) return;
        float dxMm = c.XMm - prev.X;
        float dyMm = c.YMm - prev.Y;
        float distMm = MathF.Sqrt(dxMm * dxMm + dyMm * dyMm);
        _sessionTotalTravelMm += distMm;

        // Promote double-tap candidate to active drag as soon as finger slides > 0.7 mm
        if (_doubleTapCandidate && !_doubleTapDragActive && _sessionTotalTravelMm >= 0.7f)
        {
            _doubleTapDragActive = true;
            _doubleTapCandidate = false;
            Win32Input.LeftDown();
        }

        if (distMm < 0.008f) return;

        // Smooth velocity EMA eliminates 1 ms timestamp quantization spikes so acceleration feels silky & predictable
        float rawSpeedMmSec = distMm / dtSec;
        _smoothedSpeedMmSec = _smoothedSpeedMmSec <= 0.01f
            ? rawSpeedMmSec
            : (0.28f * rawSpeedMmSec + 0.72f * _smoothedSpeedMmSec);

        // Calibrated 5.6 px/mm base + gentle Apple precision curve (no wild overshoot on Windows!)
        float accelGain = ComputeCalibratedAppleGain(_smoothedSpeedMmSec);
        float pxPerMm = 5.6f * _tuning.PointerSpeed * accelGain;

        _ptrAccumX += dxMm * pxPerMm;
        _ptrAccumY += dyMm * pxPerMm;

        int moveX = (int)MathF.Truncate(_ptrAccumX);
        int moveY = (int)MathF.Truncate(_ptrAccumY);
        _ptrAccumX -= moveX;
        _ptrAccumY -= moveY;

        Win32Input.MoveRelative(moveX, moveY);
        CurrentGestureLabel = _physLeftHeld
            ? "Click Drag"
            : (_doubleTapDragActive ? "Tap & Drag" : "1F Pointer");
    }

    private void ProcessTwoFingerMove(WireContact a, WireContact b, float dtSec)
    {
        if (!_prevPositions.TryGetValue(a.ContactId, out var prevA) ||
            !_prevPositions.TryGetValue(b.ContactId, out var prevB))
        {
            _prevPinchSpanMm = MathF.Sqrt(MathF.Pow(a.XMm - b.XMm, 2) + MathF.Pow(a.YMm - b.YMm, 2));
            return;
        }

        float dax = a.XMm - prevA.X;
        float day = a.YMm - prevA.Y;
        float dbx = b.XMm - prevB.X;
        float dby = b.YMm - prevB.Y;

        float centroidDx = (dax + dbx) * 0.5f;
        float centroidDy = (day + dby) * 0.5f;
        _sessionTotalTravelMm += MathF.Sqrt(centroidDx * centroidDx + centroidDy * centroidDy);

        float curSpan = MathF.Sqrt(MathF.Pow(a.XMm - b.XMm, 2) + MathF.Pow(a.YMm - b.YMm, 2));
        float spanDelta = _prevPinchSpanMm > 0f ? (curSpan - _prevPinchSpanMm) : 0f;
        _prevPinchSpanMm = curSpan;

        float dot = dax * dbx + day * dby;
        bool isPinching = dot < -0.02f && MathF.Abs(spanDelta) > 0.35f;

        if (isPinching)
        {
            _inertiaVxMmSec = 0f;
            _inertiaVyMmSec = 0f;
            _pinchAccumMm += spanDelta;
            const float pinchStepMm = 4.2f;
            if (MathF.Abs(_pinchAccumMm) >= pinchStepMm)
            {
                int steps = (int)MathF.Truncate(_pinchAccumMm / pinchStepMm);
                _pinchAccumMm -= steps * pinchStepMm;
                Win32Input.ZoomStep(steps * 120);
            }
            CurrentGestureLabel = "2F Pinch Zoom";
        }
        else
        {
            _pinchAccumMm = 0f;
            float instVx = centroidDx / dtSec;
            float instVy = centroidDy / dtSec;
            const float alpha = 0.35f;
            _inertiaVxMmSec = alpha * instVx + (1f - alpha) * _inertiaVxMmSec;
            _inertiaVyMmSec = alpha * instVy + (1f - alpha) * _inertiaVyMmSec;

            EmitScrollDeltaMm(centroidDx, centroidDy);
            CurrentGestureLabel = "2F Smooth Scroll";
        }
    }

    private void ProcessThreeFingerMove(WireContact[] contacts, float dtSec)
    {
        var (dxMm, dyMm) = AverageDeltaMm(contacts);
        float dist = MathF.Sqrt(dxMm * dxMm + dyMm * dyMm);
        _sessionTotalTravelMm += dist;

        if (_tuning.ThreeFingerDrag)
        {
            // Authentic macOS Three-Finger Drag (effortless text selection & window dragging!)
            if (!_threeFingerDragHolding && _sessionTotalTravelMm >= 0.8f)
            {
                _threeFingerDragHolding = true;
                _threeFingerReleaseDeadlineSec = -1.0;
                Win32Input.LeftDown();
            }
            if (_threeFingerDragHolding && dist > 0.008f)
            {
                float rawSpeed = dist / dtSec;
                _smoothedSpeedMmSec = _smoothedSpeedMmSec <= 0.01f
                    ? rawSpeed
                    : (0.28f * rawSpeed + 0.72f * _smoothedSpeedMmSec);

                float gain = ComputeCalibratedAppleGain(_smoothedSpeedMmSec);
                float pxPerMm = 5.4f * _tuning.PointerSpeed * gain;
                _ptrAccumX += dxMm * pxPerMm;
                _ptrAccumY += dyMm * pxPerMm;
                int mx = (int)MathF.Truncate(_ptrAccumX);
                int my = (int)MathF.Truncate(_ptrAccumY);
                _ptrAccumX -= mx;
                _ptrAccumY -= my;
                Win32Input.MoveRelative(mx, my);
            }
            CurrentGestureLabel = "3F macOS Drag";
            return;
        }

        // Standard Windows 11 3-Finger Swipes (when 3-Finger Drag is toggled OFF)
        if (_multiSwipeTriggered) return;
        _multiSwipeDxMm += dxMm;
        _multiSwipeDyMm += dyMm;

        const float thresholdMm = 13.0f;
        if (MathF.Abs(_multiSwipeDyMm) >= thresholdMm && MathF.Abs(_multiSwipeDyMm) > MathF.Abs(_multiSwipeDxMm) * 1.2f)
        {
            _multiSwipeTriggered = true;
            if (_multiSwipeDyMm < 0)
            {
                Win32Input.SendShortcut(Win32Input.VK_LWIN, Win32Input.VK_TAB);
                CurrentGestureLabel = "3F Task View";
            }
            else
            {
                Win32Input.SendShortcut(Win32Input.VK_LWIN, Win32Input.VK_D);
                CurrentGestureLabel = "3F Show Desktop";
            }
        }
        else if (MathF.Abs(_multiSwipeDxMm) >= thresholdMm && MathF.Abs(_multiSwipeDxMm) > MathF.Abs(_multiSwipeDyMm) * 1.2f)
        {
            _multiSwipeTriggered = true;
            if (_multiSwipeDxMm > 0)
            {
                Win32Input.SendShortcut(Win32Input.VK_LMENU, Win32Input.VK_TAB);
                CurrentGestureLabel = "3F Next App";
            }
            else
            {
                Win32Input.SendShortcut(Win32Input.VK_LMENU, Win32Input.VK_LSHIFT, Win32Input.VK_TAB);
                CurrentGestureLabel = "3F Prev App";
            }
        }
    }

    private void ProcessFourFingerMove(WireContact[] contacts)
    {
        var (dxMm, dyMm) = AverageDeltaMm(contacts);
        _sessionTotalTravelMm += MathF.Sqrt(dxMm * dxMm + dyMm * dyMm);
        if (_multiSwipeTriggered) return;

        _multiSwipeDxMm += dxMm;
        _multiSwipeDyMm += dyMm;

        const float thresholdMm = 13.0f;
        if (MathF.Abs(_multiSwipeDxMm) >= thresholdMm && MathF.Abs(_multiSwipeDxMm) > MathF.Abs(_multiSwipeDyMm) * 1.2f)
        {
            _multiSwipeTriggered = true;
            if (_multiSwipeDxMm > 0)
            {
                Win32Input.SendShortcut(Win32Input.VK_LWIN, Win32Input.VK_LCONTROL, Win32Input.VK_LEFT);
                CurrentGestureLabel = "4F Prev Desktop";
            }
            else
            {
                Win32Input.SendShortcut(Win32Input.VK_LWIN, Win32Input.VK_LCONTROL, Win32Input.VK_RIGHT);
                CurrentGestureLabel = "4F Next Desktop";
            }
        }
        else if (MathF.Abs(_multiSwipeDyMm) >= thresholdMm && MathF.Abs(_multiSwipeDyMm) > MathF.Abs(_multiSwipeDxMm) * 1.2f)
        {
            _multiSwipeTriggered = true;
            if (_multiSwipeDyMm < 0)
            {
                Win32Input.SendShortcut(Win32Input.VK_LWIN, Win32Input.VK_TAB);
                CurrentGestureLabel = "4F Task View";
            }
            else
            {
                Win32Input.SendShortcut(Win32Input.VK_LWIN, Win32Input.VK_D);
                CurrentGestureLabel = "4F Show Desktop";
            }
        }
    }

    private void OnPhysicsTick(object? state)
    {
        lock (_lock)
        {
            double now = _clock.Elapsed.TotalSeconds;

            // Check macOS 3-finger drag reposition grace timer
            if (_threeFingerDragHolding && _threeFingerReleaseDeadlineSec > 0 && now >= _threeFingerReleaseDeadlineSec)
            {
                CommitThreeFingerDragRelease();
            }

            if (!_inertiaActive) return;
            float dt = (float)Math.Clamp(now - _lastPhysicsTickSec, 0.002, 0.03);
            _lastPhysicsTickSec = now;

            float decay = MathF.Exp(-dt / 0.27f);
            _inertiaVxMmSec *= decay;
            _inertiaVyMmSec *= decay;

            float speed = MathF.Sqrt(_inertiaVxMmSec * _inertiaVxMmSec + _inertiaVyMmSec * _inertiaVyMmSec);
            if (speed < 3.5f)
            {
                StopInertia();
                if (!_physLeftHeld && !_threeFingerDragHolding) CurrentGestureLabel = "Idle";
                return;
            }

            EmitScrollDeltaMm(_inertiaVxMmSec * dt, _inertiaVyMmSec * dt);
        }
    }

    private void CommitThreeFingerDragRelease()
    {
        _threeFingerDragHolding = false;
        _threeFingerReleaseDeadlineSec = -1.0;
        Win32Input.LeftUp();
        CurrentGestureLabel = "Idle";
    }

    private void EmitScrollDeltaMm(float dxMm, float dyMm)
    {
        float dir = _tuning.NaturalScroll ? 1f : -1f;
        float unitsPerMm = 12.5f * _tuning.ScrollSpeed;

        _scrollAccumY += dyMm * unitsPerMm * dir;
        _scrollAccumX += dxMm * unitsPerMm * (-dir);

        int wy = (int)MathF.Truncate(_scrollAccumY);
        int wx = (int)MathF.Truncate(_scrollAccumX);
        _scrollAccumY -= wy;
        _scrollAccumX -= wx;

        if (MathF.Abs(wy) > MathF.Abs(wx) * 2.5f)
        {
            Win32Input.ScrollVertical(wy);
        }
        else if (MathF.Abs(wx) > MathF.Abs(wy) * 2.5f)
        {
            Win32Input.ScrollHorizontal(wx);
        }
        else
        {
            Win32Input.ScrollVertical(wy);
            Win32Input.ScrollHorizontal(wx);
        }
    }

    /// <summary>
    /// Precision-first Apple curve calibrated for Windows SendInput:
    ///  - Slow speed (< 20 mm/s): 0.48x sniper precision (easy 1-pixel text cursor placement!)
    ///  - Medium speed (20..90 mm/s): smooth linear progression to 1.25x
    ///  - Fast flick (> 90 mm/s): smooth glide up to 2.35x without overshooting targets
    /// </summary>
    private static float ComputeCalibratedAppleGain(float speedMmSec)
    {
        if (speedMmSec < 18f) return 0.48f;
        if (speedMmSec < 85f)
        {
            float t = (speedMmSec - 18f) / 67f;
            return 0.48f + t * 0.77f;
        }
        if (speedMmSec < 240f)
        {
            float t = (speedMmSec - 85f) / 155f;
            return 1.25f + t * 0.95f;
        }
        return Math.Min(2.45f, 2.20f + (speedMmSec - 240f) * 0.0015f);
    }

    private (float Dx, float Dy) AverageDeltaMm(WireContact[] contacts)
    {
        float sx = 0f, sy = 0f;
        int n = 0;
        foreach (var c in contacts)
        {
            if (_prevPositions.TryGetValue(c.ContactId, out var p))
            {
                sx += c.XMm - p.X;
                sy += c.YMm - p.Y;
                n++;
            }
        }
        return n > 0 ? (sx / n, sy / n) : (0f, 0f);
    }

    private void HandleKeyEvent(in WireKeyEvent key)
    {
        if (key.Action == 0)
        {
            char ch = (char)key.Code;
            if (key.ModifierMask != 0 && ch is >= 'a' and <= 'z' or >= 'A' and <= 'Z' or >= '0' and <= '9')
            {
                ushort vk = (ushort)char.ToUpperInvariant(ch);
                Win32Input.SendVirtualKeyWithModifiers(vk, key.ModifierMask);
            }
            else
            {
                Win32Input.SendUnicodeChar(ch);
            }
            CurrentGestureLabel = $"Key '{ch}'";
        }
        else if (key.Action == 1)
        {
            Win32Input.SendVirtualKeyWithModifiers(key.Code, key.ModifierMask);
            CurrentGestureLabel = $"Key VK 0x{key.Code:X2}";
        }
    }

    private void HandlePhysicalButtons(bool leftDown, bool rightDown)
    {
        if (leftDown != _physLeftHeld)
        {
            _physLeftHeld = leftDown;
            if (leftDown) Win32Input.LeftDown(); else Win32Input.LeftUp();
        }
        if (rightDown != _physRightHeld)
        {
            _physRightHeld = rightDown;
            if (rightDown) Win32Input.RightDown(); else Win32Input.RightUp();
        }
    }

    private void ReleaseVirtualDragsOnly()
    {
        _doubleTapCandidate = false;
        if (_doubleTapDragActive) { _doubleTapDragActive = false; Win32Input.LeftUp(); }
        if (_threeFingerDragHolding) CommitThreeFingerDragRelease();
    }

    private void SnapshotPositions(WireContact[] active)
    {
        _prevPositions.Clear();
        foreach (var c in active)
        {
            _prevPositions[c.ContactId] = (c.XMm, c.YMm);
        }
    }

    private void StopInertia()
    {
        _inertiaActive = false;
        _inertiaVxMmSec = 0f;
        _inertiaVyMmSec = 0f;
        _scrollAccumX = 0f;
        _scrollAccumY = 0f;
    }

    public void Dispose()
    {
        _physicsTimer.Dispose();
        lock (_lock)
        {
            ReleaseVirtualDragsOnly();
            if (_physLeftHeld) { _physLeftHeld = false; Win32Input.LeftUp(); }
            if (_physRightHeld) { _physRightHeld = false; Win32Input.RightUp(); }
        }
    }
}
