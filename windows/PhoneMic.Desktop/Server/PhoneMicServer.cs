using System.Collections.Concurrent;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.WebSockets;
using System.Reflection;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading.Channels;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Logging;
using PhoneMic.Desktop.Crypto;
using PhoneMic.Desktop.Protocol;
using PhoneMic.Desktop.Storage;

namespace PhoneMic.Desktop.Server;

public sealed record ApprovalItem(string Id, string Pin, string Ip, int RemainingSeconds);

public sealed class PhoneMicServer : IAsyncDisposable
{
    public const int WsMaxFrameSize = 16 * 1024 * 1024;
    private const int AuthTimeoutSeconds = 10;
    private const int ApprovalTimeoutSeconds = 30;
    private const int KeepaliveIdlePingSeconds = 45;
    private const int KeepaliveTimeoutSeconds = 60;

    private readonly ConfigStore _store;
    private readonly FileReceiver _fileReceiver;
    private readonly PhotoReceiver _photoReceiver;
    private readonly Assembly _asm = Assembly.GetExecutingAssembly();

    private WebApplication? _app;
    private SecureChannel _channel;
    private WebSocket? _activeWs;
    private SecureSession? _activeSession;
    private readonly SemaphoreSlim _activeSendLock = new(1, 1);

    private sealed class PendingApproval
    {
        public required string Id { get; init; }
        public required string Pin { get; init; }
        public required string Ip { get; init; }
        public required WebSocket Socket { get; init; }
        public required long Seq { get; init; }
        public required DateTimeOffset Deadline { get; init; }
        public required TaskCompletionSource<(bool Approved, string Reason)> Tcs { get; init; }
    }

    private readonly object _approvalLock = new();
    private readonly Dictionary<string, PendingApproval> _approvals = new();
    private long _approvalSeq;

    // 异步串行文件/图片落盘队列（避免阻塞鼠标/按键/预览收帧）
    private readonly Channel<(string Kind, Dictionary<string, object?> Frame, WebSocket Ws, SecureSession Session)> _transferChannel
        = Channel.CreateBounded<(string, Dictionary<string, object?>, WebSocket, SecureSession)>(new BoundedChannelOptions(64)
        {
            SingleReader = true,
            FullMode = BoundedChannelFullMode.Wait
        });
    private readonly ConcurrentDictionary<(string Kind, long Id), byte> _cancelledTransfers = new();
    private CancellationTokenSource? _workerCts;

    // 事件回调
    public event Action<bool, string?, string?>? ConnectionChanged; // connected, algorithm, remoteIp
    public event Action<string>? PreviewReceived;
    public event Action<string>? SendReceived;
    public event Action<string>? KeyReceived;
    public event Action<Dictionary<string, object?>>? MouseReceived;
    public event Action<string, string, long>? FileSaved;
    public event Action<byte[], string, long>? PhotoReceived;
    public event Action<List<ApprovalItem>>? ApprovalsChanged;

    public SecureChannel CurrentChannel => _channel;
    public string BoundIp { get; private set; } = "127.0.0.1";
    public int BoundPort { get; private set; } = 12000;

    public PhoneMicServer(ConfigStore store, SecureChannel channel)
    {
        _store = store;
        _channel = channel;
        _fileReceiver = new FileReceiver((path, name, size) => FileSaved?.Invoke(path, name, size));
        _photoReceiver = new PhotoReceiver((data, name, size) => PhotoReceived?.Invoke(data, name, size));
        _store.MobileConfigChanged += (k, v) => _ = PushMobileConfigAsync(k, v);
    }

    public void UpdateSecureChannel(SecureChannel newChannel, bool disconnectCurrent = false)
    {
        _channel = newChannel;
        if (disconnectCurrent)
            _ = RequestRescanAndCloseAsync();
    }

    public async Task StartAsync(string ip, int port)
    {
        await StopAsync();

        BoundIp = ip;
        BoundPort = port;
        _workerCts = new CancellationTokenSource();
        _ = Task.Run(() => ConsumeTransferQueueAsync(_workerCts.Token));

        var builder = WebApplication.CreateSlimBuilder();
        builder.Logging.ClearProviders();
        builder.WebHost.UseKestrel(k =>
        {
            var addr = IPAddress.TryParse(ip, out var parsed) ? parsed : IPAddress.Any;
            k.Listen(addr, port);
            k.Limits.MaxRequestBodySize = 1024 * 1024;
        });

        var app = builder.Build();
        app.UseWebSockets(new WebSocketOptions
        {
            KeepAliveInterval = Timeout.InfiniteTimeSpan // 使用协议级应用心跳，避免大文件传输误踢
        });

        app.Use(async (ctx, next) =>
        {
            ctx.Response.Headers["Referrer-Policy"] = "no-referrer";
            await next();
        });

        app.Map("{**catchAll}", HandleRequestAsync);
        await app.StartAsync();
        _app = app;
    }

    public async Task StopAsync()
    {
        var cts = Interlocked.Exchange(ref _workerCts, null);
        if (cts != null)
        {
            cts.Cancel();
            cts.Dispose();
        }
        ClearAllApprovals("server_stop");
        _fileReceiver.AbortAll();
        _photoReceiver.AbortAll();

        var app = Interlocked.Exchange(ref _app, null);
        if (app != null)
        {
            try
            {
                using var stopCts = new CancellationTokenSource(TimeSpan.FromSeconds(1.2));
                await app.StopAsync(stopCts.Token);
                await app.DisposeAsync();
            }
            catch { }
        }
    }

    public void ResolveApproval(string? requestId, bool approved)
    {
        List<PendingApproval> toDeny = [];
        PendingApproval? target = null;

        lock (_approvalLock)
        {
            if (requestId == null)
            {
                toDeny.AddRange(_approvals.Values);
                _approvals.Clear();
            }
            else if (_approvals.Remove(requestId, out target))
            {
                if (approved)
                {
                    toDeny.AddRange(_approvals.Values);
                    _approvals.Clear();
                }
            }
        }

        foreach (var item in toDeny)
            item.Tcs.TrySetResult((false, approved ? "superseded" : "rejected"));

        target?.Tcs.TrySetResult((approved, approved ? "accepted" : "rejected"));
        EmitApprovalSnapshot();
    }

    private async Task HandleRequestAsync(HttpContext ctx)
    {
        var path = ctx.Request.Path.Value ?? "/";
        var normalized = NormalizePath(path);

        if (ctx.WebSockets.IsWebSocketRequest)
        {
            if (normalized != "/ws")
            {
                ctx.Response.StatusCode = 404;
                return;
            }
            using var ws = await ctx.WebSockets.AcceptWebSocketAsync();
            var remoteIp = ctx.Connection.RemoteIpAddress?.ToString() ?? "unknown";
            await HandleWebSocketAsync(ws, remoteIp);
            return;
        }

        if (ctx.Request.Method is not ("GET" or "HEAD"))
        {
            ctx.Response.StatusCode = 405;
            return;
        }

        if (normalized == null)
        {
            ctx.Response.StatusCode = 404;
            return;
        }

        switch (normalized)
        {
            case "/":
                await ServeMobileHtmlAsync(ctx);
                break;
            case "/api/lang.json":
                await ServeLangJsonAsync(ctx);
                break;
            case "/api/keepalive":
                ServeKeepalive(ctx);
                break;
            case "/sodium.js":
                await ServeEmbeddedAsync(ctx, "WebRes.sodium.js", "application/javascript; charset=utf-8");
                break;
            case "/crypto_providers.js":
                await ServeEmbeddedAsync(ctx, "WebRes.crypto_providers.js", "application/javascript; charset=utf-8");
                break;
            case "/msgpack.min.js":
                await ServeEmbeddedAsync(ctx, "WebRes.msgpack.min.js", "application/javascript; charset=utf-8");
                break;
            case "/favicon.ico":
                await ServeEmbeddedAsync(ctx, "WebRes.favicon_small.ico", "image/x-icon");
                break;
            default:
                ctx.Response.StatusCode = 404;
                break;
        }
    }

    private string? NormalizePath(string path)
    {
        var secret = _channel.SecretPath;
        if (!string.IsNullOrEmpty(secret))
        {
            if (path == "/" + secret || path == "/" + secret + "/") return "/";
            if (path.StartsWith("/" + secret + "/", StringComparison.Ordinal))
                return path[(secret.Length + 1)..];
            return null;
        }

        return path switch
        {
            "/" or "/ws" or "/favicon.ico" or "/sodium.js" or "/crypto_providers.js"
                or "/msgpack.min.js" or "/api/lang.json" or "/api/keepalive" => path,
            _ => null
        };
    }

    private async Task ServeMobileHtmlAsync(HttpContext ctx)
    {
        using var stream = _asm.GetManifestResourceStream("WebRes.mobile.html");
        if (stream == null) { ctx.Response.StatusCode = 404; return; }
        using var reader = new StreamReader(stream, Encoding.UTF8);
        var html = await reader.ReadToEndAsync();
        html = html.Replace("<!--PHONEMIC_DEV_MODE-->", "<script>window.__PHONEMIC_DEV__ = false;</script>");
        ctx.Response.Headers.CacheControl = "no-cache, no-store, must-revalidate";
        ctx.Response.ContentType = "text/html; charset=utf-8";
        await ctx.Response.WriteAsync(html);
    }

    private async Task ServeLangJsonAsync(HttpContext ctx)
    {
        var lang = _store.Settings.Language == "en_US" ? "WebRes.locales.en_US.json" : "WebRes.locales.zh_CN.json";
        using var stream = _asm.GetManifestResourceStream(lang) ?? _asm.GetManifestResourceStream("WebRes.locales.zh_CN.json");
        if (stream == null) { ctx.Response.ContentType = "application/json"; await ctx.Response.WriteAsync("{}"); return; }
        using var doc = await JsonDocument.ParseAsync(stream);
        var mobileSection = doc.RootElement.TryGetProperty("mobile", out var m) ? m.GetRawText() : "{}";
        ctx.Response.Headers.CacheControl = "no-cache, no-store, must-revalidate";
        ctx.Response.ContentType = "application/json; charset=utf-8";
        await ctx.Response.WriteAsync(mobileSection);
    }

    private static void ServeKeepalive(HttpContext ctx)
    {
        var rawT = ctx.Request.Query["t"].ToString();
        string? cleanT = (!string.IsNullOrEmpty(rawT) && rawT.Length <= 20 && rawT.All(char.IsAsciiDigit)) ? rawT : null;
        ctx.Response.Headers.CacheControl = "no-store";
        ctx.Response.ContentType = "application/json; charset=utf-8";
        var payload = JsonSerializer.Serialize(new { status = "ok", t = cleanT });
        ctx.Response.WriteAsync(payload).GetAwaiter().GetResult();
    }

    private async Task ServeEmbeddedAsync(HttpContext ctx, string resName, string contentType)
    {
        using var stream = _asm.GetManifestResourceStream(resName);
        if (stream == null) { ctx.Response.StatusCode = 404; return; }
        ctx.Response.ContentType = contentType;
        await stream.CopyToAsync(ctx.Response.Body);
    }

    // ==================== WebSocket E2EE 握手与消息循环 ====================

    private async Task HandleWebSocketAsync(WebSocket ws, string remoteIp)
    {
        var session = _channel.NewSession();
        if (!await RunHandshakeAsync(ws, session, remoteIp))
            return;

        // 抢占旧连接
        var oldWs = Interlocked.Exchange(ref _activeWs, ws);
        _activeSession = session;
        if (oldWs != null && oldWs != ws)
        {
            try { await oldWs.CloseAsync(WebSocketCloseStatus.NormalClosure, "replaced", CancellationToken.None); }
            catch { }
        }

        ConnectionChanged?.Invoke(true, session.NegotiatedAlgorithm, remoteIp);

        // 下发首帧全量 config
        await SendFrameAsync(ws, session, _store.BuildMobileConfigSnapshot(WsMaxFrameSize));

        var lastMsgTicks = Environment.TickCount64;
        using var keepaliveCts = new CancellationTokenSource();
        var keepaliveTask = Task.Run(async () =>
        {
            try
            {
                while (!keepaliveCts.IsCancellationRequested && ws.State == WebSocketState.Open)
                {
                    await Task.Delay(5000, keepaliveCts.Token);
                    var idleSec = (Environment.TickCount64 - Interlocked.Read(ref lastMsgTicks)) / 1000.0;
                    if (idleSec >= KeepaliveTimeoutSeconds)
                    {
                        try { await ws.CloseAsync(WebSocketCloseStatus.InternalServerError, "keepalive ping timeout", CancellationToken.None); } catch { }
                        break;
                    }
                    if (idleSec >= KeepaliveIdlePingSeconds)
                    {
                        await SendFrameAsync(ws, session, new Dictionary<string, object?> { ["type"] = "ping" });
                    }
                }
            }
            catch { }
        });

        try
        {
            while (ws.State == WebSocketState.Open)
            {
                var raw = await ReceiveBinaryMessageAsync(ws, CancellationToken.None);
                if (raw == null) break;

                Interlocked.Exchange(ref lastMsgTicks, Environment.TickCount64);
                var msg = session.Unwrap(raw);
                if (msg == null)
                {
                    await CloseQuietlyAsync(ws, WebSocketCloseStatus.NormalClosure, "decrypt failed");
                    break;
                }

                var msgType = msg.TryGetValue("type", out var t) ? t as string : null;
                if (msgType == "auth")
                {
                    await CloseQuietlyAsync(ws, WebSocketCloseStatus.NormalClosure, "duplicate auth");
                    break;
                }

                await DispatchClientMessageAsync(ws, session, msgType, msg);
            }
        }
        catch { }
        finally
        {
            keepaliveCts.Cancel();
            try { await keepaliveTask; } catch { }

            if (ReferenceEquals(_activeWs, ws))
            {
                _activeWs = null;
                _activeSession = null;
                _fileReceiver.AbortAll();
                _photoReceiver.AbortAll();
                _cancelledTransfers.Clear();
                ConnectionChanged?.Invoke(false, null, null);
            }
            CancelApprovalsForSocket(ws);
        }
    }

    private async Task<bool> RunHandshakeAsync(WebSocket ws, SecureSession session, string remoteIp)
    {
        try
        {
            using var step1Cts = new CancellationTokenSource(TimeSpan.FromSeconds(AuthTimeoutSeconds));
            var authRaw = await ReceiveBinaryMessageAsync(ws, step1Cts.Token);
            if (authRaw == null) { await CloseQuietlyAsync(ws, WebSocketCloseStatus.NormalClosure, "no auth"); return false; }

            var authMsg = MsgPack.DecodeMap(authRaw);
            if (!authMsg.TryGetValue("type", out var t) || t as string != "auth")
            {
                await CloseQuietlyAsync(ws, WebSocketCloseStatus.NormalClosure, "expected auth");
                return false;
            }

            string algo;
            byte[]? sessionKey;
            byte[]? phonePk;
            try
            {
                (algo, sessionKey, _, phonePk) = session.ReceiveAuth(authMsg);
            }
            catch (Exception ex)
            {
                await CloseQuietlyAsync(ws, (WebSocketCloseStatus)4001, TruncateReason(ex.Message));
                return false;
            }

            if (session.IsTofuFirst)
            {
                await SendRawBinaryAsync(ws, session.MakeSealedPin());
                if (!session.AutoApprove)
                {
                    var req = RegisterApproval(session.Pin!, remoteIp, ws);
                    var decision = await AwaitApprovalAsync(req, ws);
                    if (!decision.Approved)
                    {
                        await CloseQuietlyAsync(ws, (WebSocketCloseStatus)4032, decision.Reason);
                        return false;
                    }
                }
                session.CompleteTofuAuth(algo, phonePk!);
            }
            else
            {
                session.CreateProvider(algo, sessionKey!);
            }

            // Step 2: auth_challenge
            await SendRawBinaryAsync(ws, session.MakeAuthChallenge());

            // Step 3: auth_proof
            using var step3Cts = new CancellationTokenSource(TimeSpan.FromSeconds(AuthTimeoutSeconds));
            var proofRaw = await ReceiveBinaryMessageAsync(ws, step3Cts.Token);
            var proofMsg = proofRaw != null ? session.Unwrap(proofRaw) : null;
            if (!session.VerifyAuthProof(proofMsg))
            {
                await SendFrameAsync(ws, session, new Dictionary<string, object?> { ["type"] = "error", ["code"] = "auth" });
                await CloseQuietlyAsync(ws, WebSocketCloseStatus.NormalClosure, "auth proof failed");
                return false;
            }
            return true;
        }
        catch
        {
            await CloseQuietlyAsync(ws, WebSocketCloseStatus.NormalClosure, "handshake error");
            return false;
        }
    }

    private async Task DispatchClientMessageAsync(WebSocket ws, SecureSession session, string? msgType, Dictionary<string, object?> msg)
    {
        switch (msgType)
        {
            case "preview":
                PreviewReceived?.Invoke(msg.TryGetValue("text", out var pv) ? pv as string ?? "" : "");
                break;
            case "send":
                SendReceived?.Invoke(msg.TryGetValue("text", out var sv) ? sv as string ?? "" : "");
                break;
            case "key":
                KeyReceived?.Invoke(msg.TryGetValue("keys", out var kv) ? kv as string ?? "" : "");
                break;
            case "mouse":
                MouseReceived?.Invoke(msg);
                break;
            case "file":
            case "photo":
                {
                    var action = msg.TryGetValue("a", out var a) ? a as string : null;
                    if (FileReceiver.TryGetLong(msg, "id", out long tid))
                    {
                        if (action == "cancel") _cancelledTransfers[(msgType, tid)] = 1;
                        else if (action == "start") _cancelledTransfers.TryRemove((msgType, tid), out _);
                    }
                    await _transferChannel.Writer.WriteAsync((msgType, msg, ws, session));
                    break;
                }
            case "ping":
                await SendFrameAsync(ws, session, new Dictionary<string, object?>
                {
                    ["type"] = "pong",
                    ["t"] = msg.TryGetValue("t", out var pt) ? pt : null
                });
                break;
            case "pong":
                break;
            case "hello":
                await SendFrameAsync(ws, session, new Dictionary<string, object?>
                {
                    ["type"] = "hello",
                    ["t"] = msg.TryGetValue("t", out var ht) ? ht : null
                });
                break;
            case "config":
                {
                    var k = msg.TryGetValue("key", out var kObj) ? kObj as string : null;
                    var v = msg.TryGetValue("value", out var vObj) ? vObj : null;
                    if (!string.IsNullOrEmpty(k))
                    {
                        var applied = _store.ApplyMobileUplinkConfig(k, v);
                        if (applied != null)
                        {
                            await SendFrameAsync(ws, session, new Dictionary<string, object?>
                            {
                                ["type"] = "config",
                                [applied.Value.Key] = applied.Value.Value
                            });
                        }
                    }
                    break;
                }
            default:
                await SendFrameAsync(ws, session, new Dictionary<string, object?>
                {
                    ["type"] = "error",
                    ["code"] = "malformed",
                    ["msg"] = $"unknown type: {msgType}"
                });
                break;
        }
    }

    private async Task ConsumeTransferQueueAsync(CancellationToken ct)
    {
        try
        {
            await foreach (var (kind, frame, ws, session) in _transferChannel.Reader.ReadAllAsync(ct))
            {
                if (ws.State != WebSocketState.Open) continue;
                var action = frame.TryGetValue("a", out var a) ? a as string : null;
                if (action == "data" && FileReceiver.TryGetLong(frame, "id", out long tid) &&
                    _cancelledTransfers.ContainsKey((kind, tid)))
                {
                    continue;
                }

                var (ack, err) = kind == "file"
                    ? _fileReceiver.Handle(frame)
                    : _photoReceiver.Handle(frame);

                if (ws.State != WebSocketState.Open) continue;
                if (err != null)
                {
                    await SendFrameAsync(ws, session, new Dictionary<string, object?>
                    {
                        ["type"] = "error",
                        ["code"] = "malformed",
                        ["msg"] = err
                    });
                }
                else if (ack != null)
                {
                    await SendFrameAsync(ws, session, ack);
                }
            }
        }
        catch (OperationCanceledException) { }
    }

    private PendingApproval RegisterApproval(string pin, string ip, WebSocket ws)
    {
        List<PendingApproval> replaced = [];
        PendingApproval req;
        lock (_approvalLock)
        {
            foreach (var kv in _approvals.Where(x => x.Value.Ip == ip && x.Value.Socket != ws).ToList())
            {
                replaced.Add(kv.Value);
                _approvals.Remove(kv.Key);
            }
            long seq = replaced.Count > 0 ? replaced.Min(r => r.Seq) : Interlocked.Increment(ref _approvalSeq);
            req = new PendingApproval
            {
                Id = Guid.NewGuid().ToString("N")[..16],
                Pin = pin,
                Ip = ip,
                Socket = ws,
                Seq = seq,
                Deadline = DateTimeOffset.UtcNow.AddSeconds(ApprovalTimeoutSeconds),
                Tcs = new(TaskCreationOptions.RunContinuationsAsynchronously)
            };
            _approvals[req.Id] = req;
        }

        foreach (var r in replaced)
            r.Tcs.TrySetResult((false, "superseded"));

        EmitApprovalSnapshot();
        return req;
    }

    private async Task<(bool Approved, string Reason)> AwaitApprovalAsync(PendingApproval req, WebSocket ws)
    {
        using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(ApprovalTimeoutSeconds));
        var recvMonitor = Task.Run(async () =>
        {
            var buf = new byte[128];
            try
            {
                while (!req.Tcs.Task.IsCompleted && ws.State == WebSocketState.Open)
                {
                    var r = await ws.ReceiveAsync(buf, cts.Token);
                    if (r.MessageType == WebSocketMessageType.Close)
                    {
                        req.Tcs.TrySetResult((false, "disconnected"));
                        break;
                    }
                }
            }
            catch { }
        });

        try
        {
            var delayTask = Task.Delay(TimeSpan.FromSeconds(ApprovalTimeoutSeconds), cts.Token);
            var completed = await Task.WhenAny(req.Tcs.Task, delayTask);
            if (completed == req.Tcs.Task)
                return await req.Tcs.Task;

            lock (_approvalLock) _approvals.Remove(req.Id);
            EmitApprovalSnapshot();
            return (false, "timeout");
        }
        finally
        {
            cts.Cancel();
            try { await recvMonitor; } catch { }
        }
    }

    private void CancelApprovalsForSocket(WebSocket ws)
    {
        List<PendingApproval> removed = [];
        lock (_approvalLock)
        {
            foreach (var kv in _approvals.Where(x => x.Value.Socket == ws).ToList())
            {
                removed.Add(kv.Value);
                _approvals.Remove(kv.Key);
            }
        }
        if (removed.Count > 0)
        {
            foreach (var r in removed) r.Tcs.TrySetResult((false, "disconnected"));
            EmitApprovalSnapshot();
        }
    }

    private void ClearAllApprovals(string reason)
    {
        List<PendingApproval> removed;
        lock (_approvalLock)
        {
            removed = _approvals.Values.ToList();
            _approvals.Clear();
        }
        foreach (var r in removed) r.Tcs.TrySetResult((false, reason));
        EmitApprovalSnapshot();
    }

    private void EmitApprovalSnapshot()
    {
        List<ApprovalItem> snap;
        var now = DateTimeOffset.UtcNow;
        lock (_approvalLock)
        {
            snap = _approvals.Values
                .OrderBy(r => r.Seq)
                .Select(r => new ApprovalItem(r.Id, r.Pin, r.Ip, Math.Max(0, (int)Math.Ceiling((r.Deadline - now).TotalSeconds))))
                .ToList();
        }
        ApprovalsChanged?.Invoke(snap);
    }

    private async Task PushMobileConfigAsync(string key, object? value)
    {
        var ws = _activeWs;
        var session = _activeSession;
        if (ws == null || session == null || ws.State != WebSocketState.Open) return;
        await SendFrameAsync(ws, session, new Dictionary<string, object?>
        {
            ["type"] = "config",
            [key] = value
        });
    }

    private async Task RequestRescanAndCloseAsync()
    {
        var ws = _activeWs;
        var session = _activeSession;
        if (ws == null || session == null || ws.State != WebSocketState.Open) return;
        try
        {
            await SendFrameAsync(ws, session, new Dictionary<string, object?> { ["type"] = "rescan" });
            await CloseQuietlyAsync(ws, (WebSocketCloseStatus)4002, "rescan");
        }
        catch { }
    }

    private async Task SendFrameAsync(WebSocket ws, SecureSession session, Dictionary<string, object?> msg)
    {
        var bytes = session.Wrap(msg);
        await SendRawBinaryAsync(ws, bytes);
    }

    private async Task SendRawBinaryAsync(WebSocket ws, byte[] payload)
    {
        if (ws.State != WebSocketState.Open) return;
        await _activeSendLock.WaitAsync();
        try
        {
            if (ws.State == WebSocketState.Open)
                await ws.SendAsync(payload, WebSocketMessageType.Binary, true, CancellationToken.None);
        }
        catch { }
        finally
        {
            _activeSendLock.Release();
        }
    }

    private static async Task<byte[]?> ReceiveBinaryMessageAsync(WebSocket ws, CancellationToken ct)
    {
        var buf = new byte[64 * 1024];
        using var ms = new MemoryStream();
        while (true)
        {
            var res = await ws.ReceiveAsync(buf, ct);
            if (res.MessageType == WebSocketMessageType.Close) return null;
            if (res.MessageType == WebSocketMessageType.Binary)
            {
                if (ms.Length + res.Count > WsMaxFrameSize)
                    throw new InvalidOperationException("Frame too large");
                ms.Write(buf, 0, res.Count);
            }
            if (res.EndOfMessage)
            {
                if (res.MessageType == WebSocketMessageType.Binary)
                    return ms.ToArray();
                ms.SetLength(0);
            }
        }
    }

    private static async Task CloseQuietlyAsync(WebSocket ws, WebSocketCloseStatus code, string reason)
    {
        try
        {
            if (ws.State is WebSocketState.Open or WebSocketState.CloseReceived)
                await ws.CloseAsync(code, TruncateReason(reason), CancellationToken.None);
        }
        catch { }
    }

    private static string TruncateReason(string s) => s.Length <= 80 ? s : s[..80];

    public async ValueTask DisposeAsync() => await StopAsync();
}

/// <summary>
/// Cloudflare Quick Tunnel 管理器（按需调用本机已有的 cloudflared.exe，零额外依赖）。
/// </summary>
public sealed class CloudflareTunnelRunner : IDisposable
{
    private static readonly Regex TunnelUrlRegex = new(@"https://[a-z0-9-]+\.trycloudflare\.com", RegexOptions.Compiled);
    private Process? _proc;

    public string? FindCloudflared(string binDir)
    {
        var local = Path.Combine(binDir, "cloudflared.exe");
        if (File.Exists(local)) return local;
        var pathEnv = Environment.GetEnvironmentVariable("PATH") ?? "";
        foreach (var dir in pathEnv.Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries))
        {
            var candidate = Path.Combine(dir.Trim(), "cloudflared.exe");
            if (File.Exists(candidate)) return candidate;
        }
        return null;
    }

    public async Task<(string? Url, string? Error)> StartAsync(string binDir, string targetIp, int port, CancellationToken ct)
    {
        Stop();
        var exe = FindCloudflared(binDir);
        if (exe == null)
            return (null, "未找到 cloudflared.exe，请将其放入 %LOCALAPPDATA%\\PhoneMic\\bin\\ 或系统 PATH 中。");

        var tcs = new TaskCompletionSource<string?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var proc = new Process
        {
            StartInfo = new ProcessStartInfo
            {
                FileName = exe,
                Arguments = $"tunnel --no-autoupdate --url http://{targetIp}:{port}",
                UseShellExecute = false,
                RedirectStandardError = true,
                RedirectStandardOutput = true,
                CreateNoWindow = true
            },
            EnableRaisingEvents = true
        };

        void OnLine(string? line)
        {
            if (string.IsNullOrEmpty(line)) return;
            var m = TunnelUrlRegex.Match(line);
            if (m.Success) tcs.TrySetResult(m.Value);
        }

        proc.OutputDataReceived += (_, e) => OnLine(e.Data);
        proc.ErrorDataReceived += (_, e) => OnLine(e.Data);
        proc.Exited += (_, _) => tcs.TrySetResult(null);

        proc.Start();
        proc.BeginOutputReadLine();
        proc.BeginErrorReadLine();
        _proc = proc;

        using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeoutCts.CancelAfter(TimeSpan.FromSeconds(20));
        try
        {
            var url = await tcs.Task.WaitAsync(timeoutCts.Token);
            if (string.IsNullOrEmpty(url))
                return (null, "Cloudflare 隧道启动失败，请检查网络连接。");
            return (url, null);
        }
        catch (OperationCanceledException)
        {
            Stop();
            return (null, "Cloudflare 隧道连接超时。");
        }
    }

    public void Stop()
    {
        var p = Interlocked.Exchange(ref _proc, null);
        if (p != null)
        {
            try { if (!p.HasExited) p.Kill(entireProcessTree: true); } catch { }
            p.Dispose();
        }
    }

    public void Dispose() => Stop();
}
