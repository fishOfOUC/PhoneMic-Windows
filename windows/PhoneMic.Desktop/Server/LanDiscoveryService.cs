using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

namespace PhoneMic.Desktop.Server;

/// <summary>
/// 局域网 UDP 12001 自动发现应答服务，与 Android 端 LanDiscovery.kt 及 Python 版完全互通。
/// 仅返回主机名、IP、端口、认证方式和 8 位公钥短指纹，不泄露 secret_path 或完整密钥。
/// </summary>
public sealed class LanDiscoveryService : IDisposable
{
    public const int DiscoveryPort = 12001;
    private const string DiscoverMagic = "PHONEMIC_DISCOVER_V1";
    private const string ReplyMagic = "PHONEMIC_HERE_V1";

    private readonly Func<string> _getAuthMethod;
    private readonly Func<string> _getPubFingerprint;
    private readonly string _hostname;
    private volatile string _lanIp;
    private volatile int _lanPort;
    private UdpClient? _udp;
    private CancellationTokenSource? _cts;
    private Task? _task;

    public LanDiscoveryService(string lanIp, int lanPort, Func<string> getAuthMethod, Func<string> getPubFingerprint)
    {
        _lanIp = lanIp;
        _lanPort = lanPort;
        _getAuthMethod = getAuthMethod;
        _getPubFingerprint = getPubFingerprint;
        _hostname = Environment.MachineName;
    }

    public void UpdateEndpoint(string ip, int port)
    {
        _lanIp = ip;
        _lanPort = port;
    }

    public void Start()
    {
        if (_cts != null) return;
        try
        {
            _udp = new UdpClient();
            _udp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            _udp.Client.Bind(new IPEndPoint(IPAddress.Any, DiscoveryPort));
            _cts = new CancellationTokenSource();
            _task = Task.Run(() => ServeLoopAsync(_cts.Token));
        }
        catch
        {
            // UDP 绑定失败不阻塞主服务
            _udp?.Dispose();
            _udp = null;
        }
    }

    private async Task ServeLoopAsync(CancellationToken ct)
    {
        if (_udp == null) return;
        while (!ct.IsCancellationRequested)
        {
            try
            {
                var res = await _udp.ReceiveAsync(ct);
                using var doc = JsonDocument.Parse(res.Buffer);
                if (!doc.RootElement.TryGetProperty("magic", out var m) || m.GetString() != DiscoverMagic)
                    continue;

                var reply = JsonSerializer.SerializeToUtf8Bytes(new
                {
                    magic = ReplyMagic,
                    name = _hostname,
                    ip = _lanIp,
                    port = _lanPort,
                    auth_method = _getAuthMethod(),
                    pub_fp = _getPubFingerprint()
                });
                await _udp.SendAsync(reply, res.RemoteEndPoint, ct);
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch (ObjectDisposedException)
            {
                break;
            }
            catch
            {
                // 忽略格式异常的探测包
            }
        }
    }

    public void Stop()
    {
        var cts = Interlocked.Exchange(ref _cts, null);
        if (cts != null)
        {
            cts.Cancel();
            cts.Dispose();
        }
        _udp?.Dispose();
        _udp = null;
    }

    public void Dispose() => Stop();
}
