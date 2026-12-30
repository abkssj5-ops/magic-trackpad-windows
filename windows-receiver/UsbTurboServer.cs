using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;

namespace MagicTrackpadReceiver;

public sealed record ReceiverStatus(
    bool IsConnected,
    string ClientEndpoint,
    int LiveHz,
    string ActiveGesture,
    string LocalAddresses
);

/// <summary>
/// High-frequency TCP_NODELAY server (port 39482) + UDP auto-discovery beacon (port 39483)
/// so an Android phone connected via USB Tethering, ADB reverse, or Wi-Fi connects automatically
/// with ~1 ms latency and locked 120Hz–240Hz frame streaming.
/// </summary>
public sealed class UsbTurboServer : IDisposable
{
    private readonly AppleTrackpadEngine _engine;
    private readonly CancellationTokenSource _cts = new();
    private TcpListener? _listener;
    private UdpClient? _discoveryUdp;

    private volatile bool _isConnected;
    private volatile string _clientEndpoint = "Waiting for Android phone…";
    private int _liveHz;
    private int _framesInWindow;
    private readonly Stopwatch _hzWatch = Stopwatch.StartNew();

    public event Action<ReceiverStatus>? StatusChanged;

    public UsbTurboServer(AppleTrackpadEngine engine)
    {
        _engine = engine;
    }

    public void Start()
    {
        TrySetupAdbReverseSilently();
        _ = Task.Run(() => RunTcpServerAsync(_cts.Token));
        _ = Task.Run(() => RunDiscoveryBeaconAsync(_cts.Token));
        _ = Task.Run(() => RunStatusHeartbeatAsync(_cts.Token));
    }

    public string GetLocalIpv4List()
    {
        var list = new List<string>();
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up) continue;
            if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
            foreach (var addr in ni.GetIPProperties().UnicastAddresses)
            {
                if (addr.Address.AddressFamily == AddressFamily.InterNetwork)
                {
                    string ip = addr.Address.ToString();
                    if (!ip.StartsWith("169.254."))
                    {
                        string tag = ni.Description.Contains("NDIS", StringComparison.OrdinalIgnoreCase) ||
                                     ni.Description.Contains("USB", StringComparison.OrdinalIgnoreCase) ||
                                     ni.Description.Contains("Android", StringComparison.OrdinalIgnoreCase)
                            ? $"{ip} (USB)"
                            : ip;
                        list.Add(tag);
                    }
                }
            }
        }
        return list.Count > 0 ? string.Join("  ·  ", list) : "127.0.0.1";
    }

    private async Task RunTcpServerAsync(CancellationToken ct)
    {
        _listener = new TcpListener(IPAddress.Any, MtpProtocol.TcpPort);
        _listener.Start();

        while (!ct.IsCancellationRequested)
        {
            try
            {
                using var client = await _listener.AcceptTcpClientAsync(ct);
                client.NoDelay = true;
                client.ReceiveBufferSize = 8192;

                _isConnected = true;
                _clientEndpoint = client.Client.RemoteEndPoint?.ToString() ?? "Android Phone";
                EmitStatus();

                await HandleClientStreamAsync(client.GetStream(), ct);
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch
            {
                // Cleanly accept next reconnect
            }
            finally
            {
                _isConnected = false;
                _liveHz = 0;
                _clientEndpoint = "Waiting for Android phone…";
                EmitStatus();
            }
        }
    }

    private async Task HandleClientStreamAsync(NetworkStream stream, CancellationToken ct)
    {
        var buffer = new byte[MtpProtocol.FrameSize];
        while (!ct.IsCancellationRequested)
        {
            int readTotal = 0;
            while (readTotal < MtpProtocol.FrameSize)
            {
                int n = await stream.ReadAsync(buffer.AsMemory(readTotal, MtpProtocol.FrameSize - readTotal), ct);
                if (n <= 0) return;
                readTotal += n;
            }

            if (MtpProtocol.TryDecode(buffer, out var frame))
            {
                _engine.ProcessFrame(frame);
                if (frame.Kind != WireEventKind.Heartbeat)
                {
                    Interlocked.Increment(ref _framesInWindow);
                }
            }
        }
    }

    private async Task RunDiscoveryBeaconAsync(CancellationToken ct)
    {
        try
        {
            _discoveryUdp = new UdpClient();
            _discoveryUdp.EnableBroadcast = true;
            var payload = Encoding.UTF8.GetBytes($"MTP_HOST|{Environment.MachineName}|{MtpProtocol.TcpPort}");
            var broadcastEp = new IPEndPoint(IPAddress.Broadcast, MtpProtocol.DiscoveryUdpPort);

            while (!ct.IsCancellationRequested)
            {
                try
                {
                    await _discoveryUdp.SendAsync(payload, payload.Length, broadcastEp);
                    // Also send directed subnet broadcast on every active interface (ensures USB RNDIS receives it!)
                    foreach (var ep in GetSubnetBroadcastEndpoints())
                    {
                        await _discoveryUdp.SendAsync(payload, payload.Length, ep);
                    }
                }
                catch
                {
                    // Ignore transient interface changes
                }
                await Task.Delay(900, ct);
            }
        }
        catch (OperationCanceledException) { }
        catch { }
    }

    private static IEnumerable<IPEndPoint> GetSubnetBroadcastEndpoints()
    {
        var endpoints = new List<IPEndPoint>();
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up) continue;
            if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
            foreach (var ua in ni.GetIPProperties().UnicastAddresses)
            {
                if (ua.Address.AddressFamily != AddressFamily.InterNetwork || ua.IPv4Mask == null) continue;
                var ipBytes = ua.Address.GetAddressBytes();
                var maskBytes = ua.IPv4Mask.GetAddressBytes();
                var bcast = new byte[4];
                for (int i = 0; i < 4; i++) bcast[i] = (byte)(ipBytes[i] | ~maskBytes[i]);
                endpoints.Add(new IPEndPoint(new IPAddress(bcast), MtpProtocol.DiscoveryUdpPort));
            }
        }
        return endpoints;
    }

    private async Task RunStatusHeartbeatAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            await Task.Delay(400, ct);
            double elapsed = _hzWatch.Elapsed.TotalSeconds;
            if (elapsed >= 0.4)
            {
                int count = Interlocked.Exchange(ref _framesInWindow, 0);
                _liveHz = _isConnected ? (int)Math.Round(count / elapsed) : 0;
                _hzWatch.Restart();
                EmitStatus();
            }
        }
    }

    private void EmitStatus()
    {
        StatusChanged?.Invoke(new ReceiverStatus(
            IsConnected: _isConnected,
            ClientEndpoint: _clientEndpoint,
            LiveHz: _liveHz,
            ActiveGesture: _engine.CurrentGestureLabel,
            LocalAddresses: GetLocalIpv4List()
        ));
    }

    private static void TrySetupAdbReverseSilently()
    {
        try
        {
            var psi = new ProcessStartInfo("adb", $"reverse tcp:{MtpProtocol.TcpPort} tcp:{MtpProtocol.TcpPort}")
            {
                CreateNoWindow = true,
                UseShellExecute = false
            };
            Process.Start(psi);
        }
        catch
        {
            // ADB is optional — USB Tethering auto-discovery works without ADB
        }
    }

    public void Dispose()
    {
        _cts.Cancel();
        try { _listener?.Stop(); } catch { }
        try { _discoveryUdp?.Dispose(); } catch { }
        _cts.Dispose();
    }
}
