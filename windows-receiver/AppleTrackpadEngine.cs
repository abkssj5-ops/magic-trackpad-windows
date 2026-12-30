using System.Diagnostics;

namespace MagicTrackpadReceiver;

public sealed class ReceiverTuning
{
    public float PointerSpeed { get; set; } = 1.0f;         // 0.4 .. 2.2
    public float ScrollSpeed { get; set; } = 1.0f;          // 0.4 .. 2.2
    public bool NaturalScroll { get; set; } = true;         // macOS natural scroll direction
    public bool ScrollInertia { get; set; } = true;         // macOS exponential momentum decay
    public bool ThreeFingerDrag { get; set; } = false;      // macOS 3-finger drag vs Windows 3F swipes
    public bool TapToClick { get; set; } = true;
}

/// <summary>
/// Apple Magic Trackpad–grade multi-touch gesture, acceleration, and inertial scroll physics engine.
///
/// Consumes 120Hz–240Hz 0.01 mm precision 5-finger frames over wired USB TCP_NODELAY and outputs:
///  - Apple macOS-inspired non-linear S-curve pointer acceleration with sub-pixel accumulator
///  - 120Hz pixel-smooth fractional 2-finger scroll + exponential macOS scroll inertia
///  - 2-finger pinch-to-zoom
///  - 1-finger tap-to-click, double-tap-and-drag, 2-finger right-click tap
///  - Optional macOS 3-Finger Drag OR Windows 11 3- & 4-finger desktop/app/task-view gestures
/// </summary>
public sealed class AppleTrackpadEngine : IDisposable
{
    private readonly ReceiverTuning _tuning;
    private readonly object _lock = new();
    private readonly System.Threading.Timer _inertiaTimer;

    // Sub-pixel pointer & scroll accumulators
    private float _ptrAccumX;
    private float _ptrAccumY;
    private float _scrollAccumX;
    private float _scrollAccumY;
    private float _pinchAccumMm;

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
    private bool _doubleTapDragActive;

    // macOS 3-finger drag state
    private bool _threeFingerDragHolding;

    // Physical clickpad state
    private bool _physLeftHeld;
    private bool _physRightHeld;

    // Inertial scroll physics state (120Hz decay timer)
    private float _inertiaVxMmSec;
    private float _inertiaVyMmSec;
    private bool _inertiaActive;
    private readonly Stopwatch _inertiaClock = Stopwatch.StartNew();
    private double _lastInertiaTickSec;

    public string CurrentGestureLabel { get; private set; } = "Idle";

    public AppleTrackpadEngine(ReceiverTuning tuning)
    {
        _tuning = tuning;
        _lastInertiaTickSec = _inertiaClock.Elapsed.TotalSeconds;
        _inertiaTimer = new System.Threading.Timer(OnInertiaTick, null, 8, 8);
    }

    public void ProcessFrame(in WireTouchFrame frame)
    {
        lock (_lock)
        {
            if (frame.Kind == WireEventKind.Heartbeat) return;

            // Physical Clickpad button transitions
            HandlePhysicalButtons(frame.LeftButtonDown, frame.RightButtonDown);

            var active = frame.Contacts.Where(c => c.Confidence && c.TipSwitch).ToArray();

            if (frame.Kind == WireEventKind.Cancel)
            {
                ReleaseActiveDrags();
                _prevPositions.Clear();
                StopInertia();
                CurrentGestureLabel = "Idle";
                return;
            }

            // Touching the glass immediately brakes any coasting inertial scroll (just like Apple Magic Trackpad)
            if (active.Length > 0 && _inertiaActive)
            {
                StopInertia();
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

                // Double-tap-and-drag check: second tap landing within 260 ms of a 1-finger tap
                if (_tuning.TapToClick && active.Length == 1 && (frame.TimestampMs - _lastSingleTapUpMs) <= 260)
                {
                    _doubleTapDragActive = true;
                    Win32Input.LeftDown();
                    CurrentGestureLabel = "Tap & Drag";
                }

                SnapshotPositions(active);
                return;
            }

            if (active.Length > _sessionMaxFingers)
            {
                _sessionMaxFingers = active.Length;
                if (active.Length >= 2 && _doubleTapDragActive)
                {
                    _doubleTapDragActive = false;
                    Win32Input.LeftUp();
                }
            }

            float dtSec = Math.Clamp((frame.TimestampMs - _lastFrameMs) / 1000f, 0.002f, 0.08f);
            _lastFrameMs = frame.TimestampMs;

            if (frame.Kind == WireEventKind.Move && active.Length > 0)
            {
                if (active.Length == 1 && _sessionMaxFingers == 1)
                {
                    ProcessSingleFingerMove(active[0], dtSec);
                }
                else if (active.Length == 2)
                {
                    ProcessTwoFingerMove(active[0], active[1], dtSec);
                }
                else if (active.Length == 3)
                {
                    ProcessThreeFingerMove(active, dtSec);
                }
                else if (active.Length >= 4)
                {
                    ProcessFourFingerMove(active);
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

                if (_threeFingerDragHolding)
                {
                    _threeFingerDragHolding = false;
                    Win32Input.LeftUp();
                }

                // Launch macOS inertial scroll if lifting cleanly from a 2-finger flick
                if (_tuning.ScrollInertia && _sessionMaxFingers == 2 &&
                    MathF.Sqrt(_inertiaVxMmSec * _inertiaVxMmSec + _inertiaVyMmSec * _inertiaVyMmSec) > 22f)
                {
                    _inertiaActive = true;
                    _lastInertiaTickSec = _inertiaClock.Elapsed.TotalSeconds;
                }
                else
                {
                    StopInertia();
                }

                // Tap-to-Click recognition (1F left click, 2F right click, 3F middle click, 4F notifications)
                if (_tuning.TapToClick && !_sessionHadPhysicalClick && !_multiSwipeTriggered)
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
                    else if (_sessionMaxFingers == 3 && durationMs <= 270 && _sessionTotalTravelMm <= 7.0f)
                    {
                        Win32Input.MiddleClick();
                        CurrentGestureLabel = "3F Middle-Click";
                    }
                    else if (_sessionMaxFingers >= 4 && durationMs <= 290 && _sessionTotalTravelMm <= 8.0f)
                    {
                        Win32Input.SendShortcut(Win32Input.VK_LWIN, Win32Input.VK_N);
                        CurrentGestureLabel = "4F Notifications";
                    }
                }

                _prevPositions.Clear();
                _prevPinchSpanMm = -1f;
                if (active.Length == 0)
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
        if (distMm < 0.005f) return;

        // Apple macOS-inspired smooth non-linear S-curve pointer acceleration
        float speedMmSec = distMm / dtSec;
        float accelGain = ComputeAppleAccelerationGain(speedMmSec);
        float pxPerMm = 11.5f * _tuning.PointerSpeed * accelGain;

        _ptrAccumX += dxMm * pxPerMm;
        _ptrAccumY += dyMm * pxPerMm;

        int moveX = (int)MathF.Truncate(_ptrAccumX);
        int moveY = (int)MathF.Truncate(_ptrAccumY);
        _ptrAccumX -= moveX;
        _ptrAccumY -= moveY;

        Win32Input.MoveRelative(moveX, moveY);
        CurrentGestureLabel = _doubleTapDragActive ? "Tap & Drag" : "1F Pointer";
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
            // Smooth exponential velocity tracker for macOS inertial scroll on lift
            float instVx = centroidDx / dtSec;
            float instVy = centroidDy / dtSec;
            const float alpha = 0.42f;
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
            // Authentic macOS Three-Finger Drag!
            if (!_threeFingerDragHolding && _sessionTotalTravelMm >= 1.2f)
            {
                _threeFingerDragHolding = true;
                Win32Input.LeftDown();
            }
            if (_threeFingerDragHolding && dist > 0.005f)
            {
                float gain = ComputeAppleAccelerationGain(dist / dtSec);
                float pxPerMm = 11.0f * _tuning.PointerSpeed * gain;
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

        // Standard Windows 11 3-Finger Swipes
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

    private void OnInertiaTick(object? state)
    {
        lock (_lock)
        {
            if (!_inertiaActive) return;
            double now = _inertiaClock.Elapsed.TotalSeconds;
            float dt = (float)Math.Clamp(now - _lastInertiaTickSec, 0.002, 0.03);
            _lastInertiaTickSec = now;

            // Apple macOS exponential friction decay (tau ≈ 0.27s)
            float decay = MathF.Exp(-dt / 0.27f);
            _inertiaVxMmSec *= decay;
            _inertiaVyMmSec *= decay;

            float speed = MathF.Sqrt(_inertiaVxMmSec * _inertiaVxMmSec + _inertiaVyMmSec * _inertiaVyMmSec);
            if (speed < 3.5f)
            {
                StopInertia();
                CurrentGestureLabel = "Idle";
                return;
            }

            EmitScrollDeltaMm(_inertiaVxMmSec * dt, _inertiaVyMmSec * dt);
        }
    }

    private void EmitScrollDeltaMm(float dxMm, float dyMm)
    {
        float dir = _tuning.NaturalScroll ? 1f : -1f;
        float unitsPerMm = 13.5f * _tuning.ScrollSpeed;

        _scrollAccumY += dyMm * unitsPerMm * dir;
        _scrollAccumX += dxMm * unitsPerMm * (-dir);

        int wy = (int)MathF.Truncate(_scrollAccumY);
        int wx = (int)MathF.Truncate(_scrollAccumX);
        _scrollAccumY -= wy;
        _scrollAccumX -= wx;

        // Dominant-axis locking prevents accidental diagonal jitter while scrolling straight vertically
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

    private static float ComputeAppleAccelerationGain(float speedMmSec)
    {
        // Authentic macOS-like curve: fine sub-pixel precision below 15 mm/s, smooth glide up to 4.2x
        if (speedMmSec < 12f) return 0.58f;
        if (speedMmSec < 60f)
        {
            float t = (speedMmSec - 12f) / 48f;
            return 0.58f + t * 1.15f;
        }
        if (speedMmSec < 220f)
        {
            float t = (speedMmSec - 60f) / 160f;
            return 1.73f + t * 1.85f;
        }
        return Math.Min(4.3f, 3.58f + (speedMmSec - 220f) * 0.003f);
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

    private void ReleaseActiveDrags()
    {
        if (_doubleTapDragActive) { _doubleTapDragActive = false; Win32Input.LeftUp(); }
        if (_threeFingerDragHolding) { _threeFingerDragHolding = false; Win32Input.LeftUp(); }
        if (_physLeftHeld) { _physLeftHeld = false; Win32Input.LeftUp(); }
        if (_physRightHeld) { _physRightHeld = false; Win32Input.RightUp(); }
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
        _inertiaTimer.Dispose();
        lock (_lock)
        {
            ReleaseActiveDrags();
        }
    }
}
