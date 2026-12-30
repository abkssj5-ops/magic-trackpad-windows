namespace MagicTrackpadReceiver;

public static class Program
{
    [STAThread]
    public static void Main()
    {
        ApplicationConfiguration.Initialize();
        Application.Run(new MainForm());
    }
}

public sealed class MainForm : Form
{
    private readonly ReceiverTuning _tuning = new();
    private readonly AppleTrackpadEngine _engine;
    private readonly UsbTurboServer _server;

    private readonly Label _statusLabel;
    private readonly Label _hzLabel;
    private readonly Label _ipLabel;
    private readonly NotifyIcon _trayIcon;

    public MainForm()
    {
        Text = "Magic Trackpad · USB 120Hz Turbo Receiver";
        Size = new Size(490, 440);
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = false;
        BackColor = Color.FromArgb(14, 16, 22);
        ForeColor = Color.FromArgb(243, 244, 246);
        Font = new Font("Segoe UI", 9.5f);

        _engine = new AppleTrackpadEngine(_tuning);
        _server = new UsbTurboServer(_engine);

        var title = new Label
        {
            Text = "Magic Trackpad · USB 120Hz Turbo",
            Font = new Font("Segoe UI Semibold", 13f),
            ForeColor = Color.White,
            Location = new Point(20, 16),
            AutoSize = true
        };

        _statusLabel = new Label
        {
            Text = "● Waiting for Android phone on Port 39482…",
            ForeColor = Color.FromArgb(251, 191, 36),
            Location = new Point(20, 48),
            Size = new Size(440, 22)
        };

        _hzLabel = new Label
        {
            Text = "Rate: 0 Hz  ·  Gesture: Idle",
            ForeColor = Color.FromArgb(156, 163, 175),
            Location = new Point(20, 72),
            Size = new Size(440, 20)
        };

        _ipLabel = new Label
        {
            Text = "PC Address: " + _server.GetLocalIpv4List(),
            ForeColor = Color.FromArgb(96, 165, 250),
            Location = new Point(20, 96),
            Size = new Size(440, 22)
        };

        var tipBox = new Label
        {
            Text = "Select Text & Drag: (1) Slide with 3 fingers (macOS 3-Finger Drag, ON below!), (2) Hold bottom LEFT CLICK with thumb + drag with index finger, or (3) Tap, then tap-and-slide.",
            ForeColor = Color.FromArgb(185, 195, 210),
            BackColor = Color.FromArgb(24, 28, 38),
            Padding = new Padding(10),
            Location = new Point(20, 124),
            Size = new Size(435, 56)
        };

        // Pointer Speed
        var ptrLabel = new Label { Text = "Apple Pointer Speed: 1.0x", Location = new Point(20, 194), AutoSize = true };
        var ptrSlider = new TrackBar
        {
            Minimum = 4, Maximum = 22, Value = 10, TickFrequency = 2,
            Location = new Point(20, 214), Size = new Size(205, 36)
        };
        ptrSlider.ValueChanged += (_, _) =>
        {
            _tuning.PointerSpeed = ptrSlider.Value / 10f;
            ptrLabel.Text = $"Apple Pointer Speed: {_tuning.PointerSpeed:0.0}x";
        };

        // Scroll Speed
        var scrollLabel = new Label { Text = "Smooth Scroll Speed: 1.0x", Location = new Point(245, 194), AutoSize = true };
        var scrollSlider = new TrackBar
        {
            Minimum = 4, Maximum = 22, Value = 10, TickFrequency = 2,
            Location = new Point(245, 214), Size = new Size(210, 36)
        };
        scrollSlider.ValueChanged += (_, _) =>
        {
            _tuning.ScrollSpeed = scrollSlider.Value / 10f;
            scrollLabel.Text = $"Smooth Scroll Speed: {_tuning.ScrollSpeed:0.0}x";
        };

        // Toggles
        var cbNatural = CreateCheck("macOS Natural Scroll Direction", true, 20, 260, v => _tuning.NaturalScroll = v);
        var cbInertia = CreateCheck("macOS Inertial Scroll Momentum (120Hz)", true, 20, 288, v => _tuning.ScrollInertia = v);
        var cbThreeDrag = CreateCheck("macOS 3-Finger Drag (effortless text select & window drag)", true, 20, 316, v => _tuning.ThreeFingerDrag = v);
        var cbTap = CreateCheck("Tap-to-Click & 2-Finger Right-Click Tap", true, 20, 344, v => _tuning.TapToClick = v);

        var trayBtn = new Button
        {
            Text = "Minimize to Tray",
            BackColor = Color.FromArgb(37, 45, 62),
            ForeColor = Color.White,
            FlatStyle = FlatStyle.Flat,
            Location = new Point(315, 355),
            Size = new Size(140, 30)
        };
        trayBtn.Click += (_, _) => Hide();

        Controls.AddRange(new Control[]
        {
            title, _statusLabel, _hzLabel, _ipLabel, tipBox,
            ptrLabel, ptrSlider, scrollLabel, scrollSlider,
            cbNatural, cbInertia, cbThreeDrag, cbTap, trayBtn
        });

        _trayIcon = new NotifyIcon
        {
            Icon = SystemIcons.Application,
            Text = "Magic Trackpad · USB 120Hz Turbo",
            Visible = true
        };
        _trayIcon.DoubleClick += (_, _) => { Show(); WindowState = FormWindowState.Normal; Activate(); };

        _server.StatusChanged += status =>
        {
            if (IsDisposed) return;
            BeginInvoke(() =>
            {
                _statusLabel.Text = status.IsConnected
                    ? $"● Connected (USB/LAN 120Hz Turbo): {status.ClientEndpoint}"
                    : $"● {status.ClientEndpoint}";
                _statusLabel.ForeColor = status.IsConnected
                    ? Color.FromArgb(52, 211, 153)
                    : Color.FromArgb(251, 191, 36);
                _hzLabel.Text = $"Live Rate: {status.LiveHz} Hz  ·  Gesture: {status.ActiveGesture}";
                _ipLabel.Text = $"PC Address: {status.LocalAddresses}  (Port {MtpProtocol.TcpPort})";
            });
        };

        _server.Start();
    }

    private CheckBox CreateCheck(string text, bool initial, int x, int y, Action<bool> onChange)
    {
        var cb = new CheckBox
        {
            Text = text,
            Checked = initial,
            Location = new Point(x, y),
            AutoSize = true,
            ForeColor = Color.FromArgb(229, 231, 235)
        };
        cb.CheckedChanged += (_, _) => onChange(cb.Checked);
        return cb;
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        _trayIcon.Visible = false;
        _trayIcon.Dispose();
        _server.Dispose();
        _engine.Dispose();
        base.OnFormClosing(e);
    }
}
