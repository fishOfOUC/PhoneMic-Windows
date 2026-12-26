using System.Diagnostics;
using System.IO;
using System.Net.NetworkInformation;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Threading;
using PhoneMic.Desktop.Crypto;
using PhoneMic.Desktop.Native;
using PhoneMic.Desktop.Protocol;
using PhoneMic.Desktop.Server;
using PhoneMic.Desktop.Storage;
using Brushes = System.Windows.Media.Brushes;
using Button = System.Windows.Controls.Button;
using CheckBox = System.Windows.Controls.CheckBox;
using Clipboard = System.Windows.Clipboard;
using Color = System.Windows.Media.Color;
using ComboBox = System.Windows.Controls.ComboBox;
using MessageBox = System.Windows.MessageBox;
using RadioButton = System.Windows.Controls.RadioButton;

namespace PhoneMic.Desktop.UI;

public partial class MainWindow : Window
{
    private readonly ConfigStore _store = new();
    private readonly InputExecutor _input;
    private TrayController? _tray;
    private readonly CloudflareTunnelRunner _cfTunnel = new();

    private PhoneMicServer? _server;
    private LanDiscoveryService? _discovery;
    private List<NetworkCandidate> _candidates = [];
    private NetworkCandidate? _currentAdapter;
    private int _currentPort = 12000;
    private string? _tunnelUrl;
    private bool _isInitializing = true;
    private bool _isQuitting;
    private string? _activeApprovalId;
    private CancellationTokenSource? _cfCts;

    // 网络切换自愈：系统网络变化事件 + 周期看门狗双保险
    private DispatcherTimer? _netWatchTimer;
    private DispatcherTimer? _comboRefreshTimer;
    private long _netChangeTicks;
    private long _lastNetCheckTicks;
    private long _lastComboRefreshTicks;
    private bool _rebinding;
    private bool _comboRefreshing;

    public MainWindow(bool startSilent)
    {
        InitializeComponent();

        bool isDark = App.ApplyTheme(_store.Settings.UiTheme);
        UpdateThemeToggleUi(isDark);
        SourceInitialized += (_, _) => Win32Native.ApplyWin11Chrome(this, App.ResolveIsDark(_store.Settings.UiTheme), enableMica: false);

        _input = new InputExecutor(() => _store.Settings.TextInputMode);

        PopulateInitialControls();
        _isInitializing = false;

        // 首帧画完后再懒加载托盘、HUD、网卡枚举与 Kestrel 服务，确保点击 exe 瞬间弹出窗口！
        ContentRendered += (_, _) => Dispatcher.BeginInvoke(DispatcherPriority.Background, () =>
        {
            if (_isQuitting) return;
            EnsureTray();
            _ = InitializeServicesAsync();
        });
        if (startSilent)
        {
            EnsureTray();
            _ = InitializeServicesAsync();
        }
    }

    private void EnsureTray()
    {
        if (_tray != null) return;
        _tray = new TrayController(
            onShowMain: () => Dispatcher.BeginInvoke(RestoreFromTray),
            onShowHistory: () => Dispatcher.BeginInvoke(() => { RestoreFromTray(); NavHistory.IsChecked = true; }),
            onChangeInputMode: mode => Dispatcher.BeginInvoke(() => SetInputMode(mode)),
            onQuit: () => Dispatcher.BeginInvoke(QuitApplication));
        _tray.UpdateInputMode(_store.Settings.TextInputMode);
    }

    private void PopulateInitialControls()
    {
        var s = _store.Settings;
        ModeLanRadio.IsChecked = s.TunnelMode != "cloudflare";
        ModeCfRadio.IsChecked = s.TunnelMode == "cloudflare";

        SyncAuthMethodRadios();
        SyncInputModeRadios();

        // 偏好设置页同步
        SelectComboByTag(ThemeModeCombo, s.UiTheme);
        SelectComboByTag(CloseActionCombo, s.CloseAction ?? "tray");
        AutoStartCheck.IsChecked = ConfigStore.IsAutoStartEnabled();
        AutoStartSilentCheck.IsChecked = s.AutoStartSilent;
        PersistKeyCheck.IsChecked = s.PersistIdentityKey;

        // 输入框提示占位
        CmdNameBox.Text = "";
        CmdPatternBox.Text = "";
        CmdParamsBox.Text = "";
        RefreshCommandAndDictLists();
        RefreshHistoryList();
    }

    private async Task InitializeServicesAsync()
    {
        if (_server != null) return;

        // 在后台线程枚举网卡和找空闲端口，避免拖慢 UI 线程；逐个候选校验可绑定性，
        // 记住的网卡可能还在（如 WLAN），但其 IP 已随换网失效
        var (candidates, selected, port) = await Task.Run(SelectBindableCandidate);

        _candidates = candidates;
        _currentAdapter = selected;
        _currentPort = port;
        if (!string.IsNullOrEmpty(selected.Mac))
        {
            _store.Settings.LastNetworkMac = selected.Mac;
            _store.SaveSettings();
        }

        _isInitializing = true;
        AdapterCombo.ItemsSource = _candidates;
        AdapterCombo.SelectedItem = _currentAdapter;
        _isInitializing = false;

        var effAuth = EffectiveAuthMethod();
        var channel = new SecureChannel(
            authMethod: effAuth,
            mode: _store.Settings.TunnelMode,
            persistIdentity: _store.Settings.PersistIdentityKey,
            rotateIdentity: false,
            configDir: _store.ConfigDir);

        _server = new PhoneMicServer(_store, channel);
        WireServerEvents(_server);

        await _server.StartAsync(_currentAdapter.Ip, _currentPort);

        _discovery = new LanDiscoveryService(
            _currentAdapter.Ip,
            _currentPort,
            () => _server.CurrentChannel.AuthMethod,
            () => _server.CurrentChannel.PublicKeyFingerprint);
        _discovery.Start();

        RefreshQrAndAddress();
        StartNetworkWatch();

        if (_store.Settings.TunnelMode == "cloudflare")
            _ = StartCloudflareTunnelAsync();
    }

    private void StartNetworkWatch()
    {
        if (_netWatchTimer != null) return;
        NetworkChange.NetworkAddressChanged += OnSystemNetworkChanged;
        NetworkChange.NetworkAvailabilityChanged += OnSystemNetworkAvailabilityChanged;
        _netWatchTimer = new DispatcherTimer(DispatcherPriority.Background) { Interval = TimeSpan.FromSeconds(3) };
        _netWatchTimer.Tick += (_, _) => _ = CheckNetworkAsync(fromSystemEvent: false);
        _netWatchTimer.Start();
        // 下拉列表打开期间看门狗不刷列表（避免打断用户选择），由独立轻量刷新兜底
        _comboRefreshTimer = new DispatcherTimer(DispatcherPriority.Background) { Interval = TimeSpan.FromSeconds(5) };
        _comboRefreshTimer.Tick += (_, _) => _ = RefreshComboIfOpenAsync();
        _comboRefreshTimer.Start();
    }

    private async Task RefreshComboIfOpenAsync()
    {
        if (_isQuitting || _comboRefreshing || _rebinding || _server == null || !AdapterCombo.IsDropDownOpen) return;
        long now = Environment.TickCount64;
        if (now - Interlocked.Read(ref _lastComboRefreshTicks) < 4500) return;
        Interlocked.Exchange(ref _lastComboRefreshTicks, now);
        _comboRefreshing = true;
        try
        {
            var live = await Task.Run(NetworkUtil.GetLanCandidates);
            if (_isQuitting || !AdapterCombo.IsDropDownOpen) return;
            var current = _currentAdapter;
            _candidates = live;
            _isInitializing = true;
            AdapterCombo.ItemsSource = live;
            AdapterCombo.SelectedItem = current != null
                ? live.FirstOrDefault(c => c.Ip == current.Ip && c.Mac == current.Mac) ?? current
                : null;
            _isInitializing = false;
        }
        finally
        {
            _comboRefreshing = false;
        }
    }

    private void OnSystemNetworkChanged(object? sender, EventArgs e) =>
        Dispatcher.BeginInvoke(() => _ = CheckNetworkAsync(fromSystemEvent: true));

    private void OnSystemNetworkAvailabilityChanged(object? sender, NetworkAvailabilityEventArgs e) =>
        Dispatcher.BeginInvoke(() => _ = CheckNetworkAsync(fromSystemEvent: true));

    /// <summary>
    /// 检测当前绑定 IP 是否仍在本机且可绑定；失效则自动重新选择网卡并重绑服务。
    /// 系统事件触发时 1 秒防抖（DHCP 更新会连发多个事件）；看门狗路径 15 秒节流。
    /// </summary>
    private async Task CheckNetworkAsync(bool fromSystemEvent)
    {
        if (_isQuitting || _rebinding || _server == null || _currentAdapter == null) return;
        // 用户正在下拉里选网卡时不自动重绑，避免抢用户的选择（关闭下拉后下一拍再检测）
        if (AdapterCombo.IsDropDownOpen) return;

        long now = Environment.TickCount64;
        if (fromSystemEvent)
        {
            Interlocked.Exchange(ref _netChangeTicks, now);
            await Task.Delay(1000);
            if (Environment.TickCount64 - Interlocked.Read(ref _netChangeTicks) < 950) return; // 有更新的事件，交给它
        }
        else
        {
            if (now - Interlocked.Read(ref _lastNetCheckTicks) < 15000) return;
        }
        Interlocked.Exchange(ref _lastNetCheckTicks, Environment.TickCount64);

        var current = _currentAdapter;
        var (stillValid, candidates) = await Task.Run(() =>
        {
            var live = NetworkUtil.GetLanCandidates();
            bool valid = live.Any(c => c.Ip == current.Ip) && NetworkUtil.CanBind(current.Ip, _currentPort, out _);
            return (valid, live);
        });

        // 网卡下拉列表始终跟随系统实时刷新（断网时 WLAN 会暂时消失，恢复后应重新出现）；
        // 下拉展开时不替换列表，避免打断用户选择（由 RefreshComboIfOpenAsync 兜底）
        if (!_isQuitting && !AdapterCombo.IsDropDownOpen)
        {
            _candidates = candidates;
            _isInitializing = true;
            AdapterCombo.ItemsSource = _candidates;
            AdapterCombo.SelectedItem = _candidates.FirstOrDefault(c => c.Ip == current.Ip && c.Mac == current.Mac) ?? _currentAdapter;
            _isInitializing = false;
        }

        if (stillValid || _isQuitting) return;

        _rebinding = true;
        try
        {
            var (_, selected, port) = await Task.Run(() => SelectBindableCandidate(candidates));
            _currentAdapter = selected;
            _currentPort = port;
            if (!string.IsNullOrEmpty(selected.Mac))
            {
                _store.Settings.LastNetworkMac = selected.Mac;
                _store.SaveSettings();
            }
            _isInitializing = true;
            AdapterCombo.SelectedItem = _candidates.FirstOrDefault(c => c.Ip == selected.Ip && c.Mac == selected.Mac) ?? selected;
            _isInitializing = false;

            try
            {
                await _server.StartAsync(selected.Ip, port);
                _discovery?.UpdateEndpoint(selected.Ip, port);
                ActivityText.Text = $"[{DateTime.Now:HH:mm:ss}] 检测到网络切换，已自动重绑到 {selected.Ip}:{port}，手机端重新扫描即可。";
            }
            catch (Exception ex)
            {
                ActivityText.Text = $"[{DateTime.Now:HH:mm:ss}] 网络切换后重绑失败（{ex.Message}），稍后自动重试。";
            }
            RefreshQrAndAddress();
        }
        finally
        {
            _rebinding = false;
        }
    }

    /// <summary>在后台线程枚举网卡，按“记住的网卡优先”逐个实际试绑，选出当前真正可用的候选。</summary>
    private (List<NetworkCandidate> List, NetworkCandidate Pick, int Port) SelectBindableCandidate()
        => SelectBindableCandidate(NetworkUtil.GetLanCandidates());

    private (List<NetworkCandidate> List, NetworkCandidate Pick, int Port) SelectBindableCandidate(List<NetworkCandidate> list)
    {
        var ordered = list.ToList();
        var remembered = ordered.FirstOrDefault(c => !string.IsNullOrEmpty(c.Mac) && c.Mac == _store.Settings.LastNetworkMac);
        if (remembered != null)
        {
            ordered.Remove(remembered);
            ordered.Insert(0, remembered);
        }
        foreach (var c in ordered)
        {
            if (!NetworkUtil.CanBind(c.Ip, 12000, out int p)) continue;
            return (list, c, p);
        }
        var fallback = list[0];
        return (list, fallback, NetworkUtil.FindFreePort(fallback.Ip, 12000));
    }

    private void WireServerEvents(PhoneMicServer srv)
    {
        srv.ConnectionChanged += (connected, algo, ip) =>
        {
            Dispatcher.BeginInvoke(() =>
            {
                _tray?.UpdateConnection(connected, algo);
                if (!connected) _input.ResetDirectInput();

                if (connected)
                {
                    StatusDot.SetResourceReference(System.Windows.Shapes.Shape.FillProperty, "SuccessBrush");
                    StatusDotBg.SetResourceReference(Border.BackgroundProperty, "SuccessSoftBrush");
                    StatusTitleText.Text = "手机已连接";
                    var authLabel = EffectiveAuthMethod() switch
                    {
                        "tofu" => "手动审批",
                        "auto" => "自动认证",
                        _ => "扫码认证"
                    };
                    StatusSubText.Text = $"{ip ?? "手机"} · {authLabel} · 实时通道就绪";
                    AlgoBadgeText.Text = (algo ?? "E2EE").ToUpperInvariant();
                }
                else
                {
                    StatusDot.SetResourceReference(System.Windows.Shapes.Shape.FillProperty, "DangerBrush");
                    StatusDotBg.SetResourceReference(Border.BackgroundProperty, "DangerSoftBrush");
                    StatusTitleText.Text = "等待手机连接";
                    StatusSubText.Text = _store.Settings.TunnelMode == "cloudflare"
                        ? "Cloudflare 公网隧道模式 · 扫码即可连接"
                        : "局域网自动发现已就绪 · 端到端加密";
                    AlgoBadgeText.Text = "E2EE";
                }
            });
        };

        srv.PreviewReceived += text =>
        {
            _input.HandlePreview(text);
        };

        srv.SendReceived += text =>
        {
            var (corrected, changed) = _store.ApplyDictionary(text);
            bool handled = false;
            bool isError = false;
            string note;
            string? warnMsg = null;

            try
            {
                handled = _store.TryExecuteCommand(
                    corrected,
                    beforeExecute: _input.DiscardPreview,
                    sendKeys: InputExecutor.SendKeys,
                    insertText: t => _input.InsertText(t));

                if (handled)
                {
                    note = "触发语音命令";
                }
                else
                {
                    var res = _input.InsertText(corrected);
                    isError = !res.Success;
                    note = res.Note;
                    if (changed && res.Success) note += " · 已词典纠正";
                    if (!res.Success)
                        warnMsg = res.ErrorReason ?? res.Note;
                }
            }
            catch (Exception ex)
            {
                isError = true;
                note = $"上屏异常 ({ex.Message})";
                warnMsg = $"上屏异常，已存入对话历史 ({ex.Message})";
            }

            if (!string.IsNullOrWhiteSpace(corrected))
            {
                _store.AddHistory(handled ? "command" : "text", corrected, note, isError);
            }

            Dispatcher.BeginInvoke(() =>
            {
                if (isError && !string.IsNullOrEmpty(warnMsg))
                {
                    _tray?.ShowBalloon("PhoneMic 未能自动上屏", warnMsg);
                }

                var stamp = DateTime.Now.ToString("HH:mm:ss");
                ActivityText.Text = isError
                    ? $"[{stamp}] ⚠ {note}：{corrected}"
                    : handled
                        ? $"[{stamp}] 触发语音命令：{corrected}"
                        : $"[{stamp}] 语音上屏：{corrected}";
                RefreshHistoryList();
            });
        };

        srv.KeyReceived += InputExecutor.SendKeys;
        srv.MouseReceived += InputExecutor.PerformMouse;

        srv.FileSaved += (path, name, size) =>
        {
            _store.AddHistory("file", path, $"文件已保存 · {FormatBytes(size)}");
            Dispatcher.BeginInvoke(() =>
            {
                var stamp = DateTime.Now.ToString("HH:mm:ss");
                ActivityText.Text = $"[{stamp}] 已保存文件：{name} ({FormatBytes(size)})";
                _tray?.ShowBalloon("PhoneMic 已收到文件", $"{name} 已保存到下载目录");
                RefreshHistoryList();
            });
        };

        srv.PhotoReceived += (bytes, name, size) =>
        {
            bool ok = _input.CopyImageToClipboard(bytes);
            _store.AddHistory("photo", name, ok ? $"图片已复制 · {FormatBytes(size)}" : "图片复制失败", !ok);
            Dispatcher.BeginInvoke(() =>
            {
                var stamp = DateTime.Now.ToString("HH:mm:ss");
                ActivityText.Text = ok
                    ? $"[{stamp}] 图片已复制到剪贴板：{name} ({FormatBytes(size)})"
                    : $"[{stamp}] 图片复制失败：{name}";
                if (ok) _tray?.ShowBalloon("PhoneMic 图片已就绪", $"{name} 已写入剪贴板，按 Ctrl+V 粘贴");
                RefreshHistoryList();
            });
        };

        srv.ApprovalsChanged += items =>
        {
            Dispatcher.BeginInvoke(() =>
            {
                if (items.Count == 0)
                {
                    _activeApprovalId = null;
                    ApprovalCard.Visibility = Visibility.Collapsed;
                    return;
                }
                var head = items[0];
                _activeApprovalId = head.Id;
                ApprovalTitleText.Text = items.Count > 1
                    ? $"新设备配对请求（共 {items.Count} 条 · 剩余 {head.RemainingSeconds}s）"
                    : $"新设备配对请求（剩余 {head.RemainingSeconds}s）";
                ApprovalIpText.Text = head.Ip;
                ApprovalPinText.Text = string.Join(" ", head.Pin.ToCharArray());
                ApprovalCard.Visibility = Visibility.Visible;
                if (!IsVisible) RestoreFromTray();
            });
        };
    }

    private string EffectiveAuthMethod()
        => _store.Settings.TunnelMode == "cloudflare" ? "url_fragment" : _store.Settings.AuthMethod;

    private string BuildCurrentUrl()
    {
        string baseUrl = (_store.Settings.TunnelMode == "cloudflare" && !string.IsNullOrEmpty(_tunnelUrl))
            ? _tunnelUrl
            : $"http://{_currentAdapter?.Ip ?? "127.0.0.1"}:{_currentPort}";

        return _server != null ? _server.CurrentChannel.AppendToUrl(baseUrl) : baseUrl;
    }

    private void RefreshQrAndAddress()
    {
        var url = BuildCurrentUrl();
        AddressText.Text = url;
        AddressText.ToolTip = url;
        QrImage.Source = RenderQrDrawing(url);
    }

    /// <summary>纯 WPF 矢量圆角二维码绘制（零第三方库，< 2ms，任意 DPI 锐利清晰）。</summary>
    private static DrawingImage RenderQrDrawing(string text)
    {
        var matrix = QrEncoder.Encode(text);
        int n = matrix.GetLength(0);
        const int quiet = 2;
        const double cell = 10.0;
        double total = (n + quiet * 2) * cell;

        var group = new DrawingGroup();
        group.Children.Add(new GeometryDrawing(Brushes.White, null, new RectangleGeometry(new Rect(0, 0, total, total))));

        var darkGeo = new GeometryGroup { FillRule = FillRule.Nonzero };
        double radius = cell * 0.24;
        for (int y = 0; y < n; y++)
        {
            for (int x = 0; x < n; x++)
            {
                if (!matrix[y, x]) continue;
                var rect = new Rect((x + quiet) * cell, (y + quiet) * cell, cell + 0.25, cell + 0.25);
                darkGeo.Children.Add(new RectangleGeometry(rect, radius, radius));
            }
        }
        darkGeo.Freeze();

        var darkBrush = new SolidColorBrush(Color.FromRgb(15, 23, 42));
        darkBrush.Freeze();
        group.Children.Add(new GeometryDrawing(darkBrush, null, darkGeo));
        group.Freeze();

        var img = new DrawingImage(group);
        img.Freeze();
        return img;
    }

    // ==================== 导航与主题 ====================

    private void OnNavChanged(object sender, RoutedEventArgs e)
    {
        if (PageOverview == null) return;
        var tag = (sender as RadioButton)?.Tag as string ?? "overview";
        PageOverview.Visibility = tag == "overview" ? Visibility.Visible : Visibility.Collapsed;
        PageHistory.Visibility = tag == "history" ? Visibility.Visible : Visibility.Collapsed;
        PageCommands.Visibility = tag == "commands" ? Visibility.Visible : Visibility.Collapsed;
        PageDictionary.Visibility = tag == "dictionary" ? Visibility.Visible : Visibility.Collapsed;
        PageSettings.Visibility = tag == "settings" ? Visibility.Visible : Visibility.Collapsed;
        if (tag == "history") RefreshHistoryList();
    }

    private void OnJumpToHistoryClick(object sender, RoutedEventArgs e)
    {
        NavHistory.IsChecked = true;
    }

    // ==================== 对话历史 ====================

    private void RefreshHistoryList()
    {
        if (HistoryList == null) return;
        var all = _store.GetHistorySnapshot();
        var query = HistorySearchBox?.Text?.Trim() ?? "";
        var filtered = string.IsNullOrEmpty(query)
            ? all
            : all.Where(h =>
                h.Text.Contains(query, StringComparison.OrdinalIgnoreCase) ||
                h.Note.Contains(query, StringComparison.OrdinalIgnoreCase)).ToList();

        HistoryList.ItemsSource = filtered;
        HistoryCountText.Text = string.IsNullOrEmpty(query)
            ? $"{all.Count} 条"
            : $"{filtered.Count} / {all.Count} 条";

        bool isEmpty = filtered.Count == 0;
        HistoryEmptyPanel.Visibility = isEmpty ? Visibility.Visible : Visibility.Collapsed;
        HistoryScrollViewer.Visibility = isEmpty ? Visibility.Collapsed : Visibility.Visible;
        HistoryEmptyText.Text = string.IsNullOrEmpty(query) ? "暂无对话历史记录" : "未找到匹配的历史记录";
    }

    private void OnHistorySearchChanged(object sender, TextChangedEventArgs e)
    {
        if (HistorySearchHint != null)
            HistorySearchHint.Visibility = string.IsNullOrEmpty(HistorySearchBox.Text) ? Visibility.Visible : Visibility.Collapsed;
        RefreshHistoryList();
    }

    private void OnCopyHistoryItemClick(object sender, RoutedEventArgs e)
    {
        if (sender is not Button btn || btn.Tag is not string text || string.IsNullOrEmpty(text)) return;
        try { Clipboard.SetText(text); } catch { return; }

        btn.Content = "已复制";
        var timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(1200) };
        timer.Tick += (_, _) => { timer.Stop(); btn.Content = "复制"; };
        timer.Start();
    }

    private void OnDeleteHistoryItemClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button btn && btn.Tag is string id)
        {
            _store.DeleteHistory(id);
            RefreshHistoryList();
        }
    }

    private void OnClearHistoryClick(object sender, RoutedEventArgs e)
    {
        if (_store.GetHistorySnapshot().Count == 0) return;
        var confirm = MessageBox.Show(this, "确定要清空全部对话历史记录吗？", "清空对话历史",
            MessageBoxButton.YesNo, MessageBoxImage.Question);
        if (confirm != MessageBoxResult.Yes) return;
        _store.ClearHistory();
        RefreshHistoryList();
    }

    private void OnToggleThemeClick(object sender, RoutedEventArgs e)
    {
        bool curDark = App.ResolveIsDark(_store.Settings.UiTheme);
        string next = curDark ? "light" : "dark";
        _store.Settings.UiTheme = next;
        _store.SaveSettings();
        bool isDark = App.ApplyTheme(next);
        UpdateThemeToggleUi(isDark);
        Win32Native.ApplyWin11Chrome(this, isDark, enableMica: false);
        _isInitializing = true;
        SelectComboByTag(ThemeModeCombo, next);
        _isInitializing = false;
    }

    private void UpdateThemeToggleUi(bool isDark)
    {
        ThemeIconText.Text = isDark ? "\uE706" : "\uE708";
        ThemeLabelText.Text = isDark ? "浅色模式" : "深色模式";
    }

    // ==================== 概览页操作 ====================

    private async void OnTunnelModeClick(object sender, RoutedEventArgs e)
    {
        if (_isInitializing || _server == null) return;
        string target = ModeCfRadio.IsChecked == true ? "cloudflare" : "lan";
        if (target == _store.Settings.TunnelMode) return;

        _store.Settings.TunnelMode = target;
        _store.SaveSettings();
        SyncAuthMethodRadios();

        if (target == "lan")
        {
            _cfCts?.Cancel();
            _cfTunnel.Stop();
            _tunnelUrl = null;
            RecreateChannel(rotate: true);
            AdapterPanel.Visibility = Visibility.Visible;
            PairingHintText.Text = "Android 原生 App 支持自动发现本机并持久化重连";
        }
        else
        {
            AdapterPanel.Visibility = Visibility.Collapsed;
            RecreateChannel(rotate: true);
            await StartCloudflareTunnelAsync();
        }
    }

    private async Task StartCloudflareTunnelAsync()
    {
        _cfCts?.Cancel();
        _cfCts = new CancellationTokenSource();
        AddressText.Text = "正在建立 Cloudflare 隧道...";
        PairingHintText.Text = "正在启动 cloudflared 公网快隧道...";
        var (url, err) = await _cfTunnel.StartAsync(_store.BinDir, _currentAdapter?.Ip ?? "127.0.0.1", _currentPort, _cfCts.Token);
        if (err != null)
        {
            MessageBox.Show(this, err, "Cloudflare 隧道提示", MessageBoxButton.OK, MessageBoxImage.Warning);
            _store.Settings.TunnelMode = "lan";
            _store.SaveSettings();
            _isInitializing = true;
            ModeLanRadio.IsChecked = true;
            _isInitializing = false;
            AdapterPanel.Visibility = Visibility.Visible;
            SyncAuthMethodRadios();
            RefreshQrAndAddress();
            return;
        }
        _tunnelUrl = url;
        PairingHintText.Text = "Cloudflare 公网隧道已就绪（强制扫码认证）";
        RefreshQrAndAddress();
    }

    private void OnAuthMethodClick(object sender, RoutedEventArgs e)
    {
        if (_isInitializing || _server == null) return;
        string next = AuthScanRadio.IsChecked == true ? "url_fragment"
            : AuthAutoRadio.IsChecked == true ? "auto" : "tofu";
        if (next == _store.Settings.AuthMethod) return;

        _store.Settings.AuthMethod = next;
        _store.SaveSettings();
        RecreateChannel(rotate: false);
    }

    private void OnInputModeClick(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        string next = InputDirectRadio.IsChecked == true ? "direct"
            : InputTypeRadio.IsChecked == true ? "type" : "paste";
        SetInputMode(next);
    }

    private void SetInputMode(string mode)
    {
        _store.Settings.TextInputMode = mode;
        _store.SaveSettings();
        if (mode == "direct") _input.ResetDirectInput();
        SyncInputModeRadios();
        _tray?.UpdateInputMode(mode);
    }

    private void SyncAuthMethodRadios()
    {
        bool isCf = _store.Settings.TunnelMode == "cloudflare";
        AuthTofuRadio.IsEnabled = !isCf;
        AuthAutoRadio.IsEnabled = !isCf;
        var eff = EffectiveAuthMethod();
        AuthTofuRadio.IsChecked = eff == "tofu";
        AuthAutoRadio.IsChecked = eff == "auto";
        AuthScanRadio.IsChecked = eff == "url_fragment";
    }

    private void SyncInputModeRadios()
    {
        var m = _store.Settings.TextInputMode;
        InputPasteRadio.IsChecked = m == "paste";
        InputTypeRadio.IsChecked = m == "type";
        InputDirectRadio.IsChecked = m == "direct";
    }

    private void RecreateChannel(bool rotate)
    {
        if (_server == null) return;
        var newCh = new SecureChannel(
            authMethod: EffectiveAuthMethod(),
            mode: _store.Settings.TunnelMode,
            persistIdentity: _store.Settings.PersistIdentityKey,
            rotateIdentity: rotate,
            configDir: _store.ConfigDir);
        _server.UpdateSecureChannel(newCh, disconnectCurrent: rotate);
        RefreshQrAndAddress();
    }

    private void OnRotateIdentityClick(object sender, RoutedEventArgs e)
    {
        RecreateChannel(rotate: true);
        ActivityText.Text = $"[{DateTime.Now:HH:mm:ss}] 已轮换全新本机密钥对，旧配对连接已断开。";
    }

    private void OnCopyUrlClick(object sender, RoutedEventArgs e)
    {
        var url = AddressText.Text;
        if (string.IsNullOrWhiteSpace(url)) return;
        try { Clipboard.SetText(url); } catch { }
        CopyUrlBtn.Content = "已复制";
        var timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(1300) };
        timer.Tick += (_, _) => { timer.Stop(); CopyUrlBtn.Content = "复制"; };
        timer.Start();
    }

    private async void OnAdapterSelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing || _server == null) return;
        if (AdapterCombo.SelectedItem is not NetworkCandidate picked || picked == _currentAdapter) return;

        var previous = _currentAdapter;
        var previousPort = _currentPort;
        if (!NetworkUtil.CanBind(picked.Ip, 12000, out var port))
        {
            ActivityText.Text = $"[{DateTime.Now:HH:mm:ss}] 网卡 {picked.Name}（{picked.Ip}）当前不可用，已保持原网络。";
            _isInitializing = true;
            AdapterCombo.SelectedItem = previous;
            _isInitializing = false;
            return;
        }

        _currentAdapter = picked;
        if (!string.IsNullOrEmpty(picked.Mac))
        {
            _store.Settings.LastNetworkMac = picked.Mac;
            _store.SaveSettings();
        }
        _currentPort = port;
        try
        {
            await _server.StartAsync(picked.Ip, _currentPort);
        }
        catch (Exception ex)
        {
            ActivityText.Text = $"[{DateTime.Now:HH:mm:ss}] 切换到 {picked.Ip} 失败（{ex.Message}），正在恢复原网络。";
            _currentAdapter = previous;
            _currentPort = previousPort;
            _isInitializing = true;
            AdapterCombo.SelectedItem = previous;
            _isInitializing = false;
            try { if (previous != null) await _server.StartAsync(previous.Ip, previousPort); }
            catch { }
            if (previous != null) _discovery?.UpdateEndpoint(previous.Ip, previousPort);
            RefreshQrAndAddress();
            return;
        }
        _discovery?.UpdateEndpoint(picked.Ip, _currentPort);
        RefreshQrAndAddress();
    }

    private void OnApproveClick(object sender, RoutedEventArgs e)
    {
        if (_activeApprovalId != null)
            _server?.ResolveApproval(_activeApprovalId, true);
    }

    private void OnDenyClick(object sender, RoutedEventArgs e)
    {
        if (_activeApprovalId != null)
            _server?.ResolveApproval(_activeApprovalId, false);
    }

    private void OnOpenDownloadsClick(object sender, RoutedEventArgs e)
    {
        var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "PhoneMic");
        Directory.CreateDirectory(dir);
        Process.Start(new ProcessStartInfo("explorer.exe", dir) { UseShellExecute = true });
    }

    // ==================== 语音命令 & 词典 ====================

    private void RefreshCommandAndDictLists()
    {
        CommandsList.ItemsSource = null;
        CommandsList.ItemsSource = _store.Commands.ToList();
        DictList.ItemsSource = null;
        DictList.ItemsSource = _store.Dictionary.ToList();
    }

    private void OnAddCommandClick(object sender, RoutedEventArgs e)
    {
        var name = CmdNameBox.Text.Trim();
        var pattern = CmdPatternBox.Text.Trim();
        var param = CmdParamsBox.Text.Trim();
        if (string.IsNullOrEmpty(pattern) || string.IsNullOrEmpty(param)) return;
        if (string.IsNullOrEmpty(name)) name = pattern;

        var matchType = (CmdMatchTypeBox.SelectedItem as ComboBoxItem)?.Tag as string ?? "exact";
        var actionType = (CmdActionTypeBox.SelectedItem as ComboBoxItem)?.Tag as string ?? "key";

        _store.Commands.Add(new VoiceCommand
        {
            Name = name,
            MatchType = matchType,
            MatchPattern = pattern,
            ActionType = actionType,
            ActionParams = param,
            Enabled = true
        });
        _store.SaveCommands();
        CmdNameBox.Text = "";
        CmdPatternBox.Text = "";
        CmdParamsBox.Text = "";
        RefreshCommandAndDictLists();
    }

    private void OnToggleCommandClick(object sender, RoutedEventArgs e)
    {
        if (sender is CheckBox cb && cb.Tag is string id)
        {
            var item = _store.Commands.FirstOrDefault(c => c.Id == id);
            if (item != null) { item.Enabled = cb.IsChecked == true; _store.SaveCommands(); }
        }
    }

    private void OnDeleteCommandClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button btn && btn.Tag is string id)
        {
            _store.Commands.RemoveAll(c => c.Id == id);
            _store.SaveCommands();
            RefreshCommandAndDictLists();
        }
    }

    private void OnAddDictClick(object sender, RoutedEventArgs e)
    {
        var pattern = DictPatternBox.Text.Trim();
        var rep = DictReplaceBox.Text.Trim();
        if (string.IsNullOrEmpty(pattern)) return;
        var matchType = (DictMatchTypeBox.SelectedItem as ComboBoxItem)?.Tag as string ?? "literal";

        _store.Dictionary.Add(new DictionaryEntry
        {
            Name = pattern,
            MatchType = matchType,
            Pattern = pattern,
            Replacement = rep,
            Enabled = true
        });
        _store.SaveDictionary();
        DictPatternBox.Text = "";
        DictReplaceBox.Text = "";
        RefreshCommandAndDictLists();
    }

    private void OnToggleDictClick(object sender, RoutedEventArgs e)
    {
        if (sender is CheckBox cb && cb.Tag is string id)
        {
            var item = _store.Dictionary.FirstOrDefault(d => d.Id == id);
            if (item != null) { item.Enabled = cb.IsChecked == true; _store.SaveDictionary(); }
        }
    }

    private void OnDeleteDictClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button btn && btn.Tag is string id)
        {
            _store.Dictionary.RemoveAll(d => d.Id == id);
            _store.SaveDictionary();
            RefreshCommandAndDictLists();
        }
    }

    // ==================== 偏好设置页 ====================

    private void OnThemeComboChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        var tag = (ThemeModeCombo.SelectedItem as ComboBoxItem)?.Tag as string ?? "system";
        _store.Settings.UiTheme = tag;
        _store.SaveSettings();
        bool isDark = App.ApplyTheme(tag);
        UpdateThemeToggleUi(isDark);
        Win32Native.ApplyWin11Chrome(this, isDark, enableMica: false);
    }

    private void OnCloseActionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        _store.Settings.CloseAction = (CloseActionCombo.SelectedItem as ComboBoxItem)?.Tag as string ?? "tray";
        _store.SaveSettings();
    }

    private void OnAutoStartChanged(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        bool autoStart = AutoStartCheck.IsChecked == true;
        bool silent = AutoStartSilentCheck.IsChecked == true;
        _store.Settings.AutoStartSilent = silent;
        _store.SaveSettings();
        ConfigStore.SetAutoStart(autoStart, silent);
    }

    private void OnPersistKeyChanged(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        _store.Settings.PersistIdentityKey = PersistKeyCheck.IsChecked == true;
        _store.SaveSettings();
    }

    // ==================== 生命周期与托盘 ====================

    private void OnMinimizeClick(object sender, RoutedEventArgs e) => SystemCommands.MinimizeWindow(this);

    private void OnMaximizeRestoreClick(object sender, RoutedEventArgs e)
    {
        if (WindowState == WindowState.Maximized)
            SystemCommands.RestoreWindow(this);
        else
            SystemCommands.MaximizeWindow(this);
    }

    private void OnCloseClick(object sender, RoutedEventArgs e) => Close();

    public void RestoreFromTray()
    {
        if (_isQuitting) return;
        if (!IsVisible) Show();
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        Activate();
        Topmost = true;
        Topmost = false;
        Focus();
    }

    protected override void OnClosing(System.ComponentModel.CancelEventArgs e)
    {
        if (!_isQuitting && _store.Settings.CloseAction != "quit")
        {
            e.Cancel = true;
            Hide();
            return;
        }
        base.OnClosing(e);
    }

    private void OnQuitClick(object sender, RoutedEventArgs e) => QuitApplication();

    private void QuitApplication()
    {
        if (_isQuitting) return;
        _isQuitting = true;
        Close();
    }

    protected override async void OnClosed(EventArgs e)
    {
        _isQuitting = true;
        base.OnClosed(e);
        _netWatchTimer?.Stop();
        _comboRefreshTimer?.Stop();
        NetworkChange.NetworkAddressChanged -= OnSystemNetworkChanged;
        NetworkChange.NetworkAvailabilityChanged -= OnSystemNetworkAvailabilityChanged;
        _cfCts?.Cancel();
        _cfTunnel.Dispose();
        _discovery?.Dispose();
        _tray?.Dispose();
        if (_server != null)
        {
            // 停服的异步回调需要 UI 线程，阻塞等待会一直占用单实例锁。
            try { await _server.StopAsync(); } catch { }
        }
        System.Windows.Application.Current.Shutdown();
    }

    private static void SelectComboByTag(ComboBox combo, string tag)
    {
        foreach (ComboBoxItem item in combo.Items)
        {
            if (item.Tag as string == tag)
            {
                combo.SelectedItem = item;
                return;
            }
        }
    }

    private static string FormatBytes(long bytes)
    {
        if (bytes < 1024) return $"{bytes} B";
        if (bytes < 1024 * 1024) return $"{bytes / 1024.0:F1} KB";
        return $"{bytes / (1024.0 * 1024.0):F2} MB";
    }
}
