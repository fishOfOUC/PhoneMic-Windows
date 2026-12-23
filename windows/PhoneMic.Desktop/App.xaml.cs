using System.Windows;
using System.Windows.Media;
using Microsoft.Win32;
using PhoneMic.Desktop.UI;
using Color = System.Windows.Media.Color;
using ColorConverter = System.Windows.Media.ColorConverter;

namespace PhoneMic.Desktop;

public partial class App : System.Windows.Application
{
    private EventWaitHandle? _wakeEvent;
    private CancellationTokenSource? _wakeCts;
    private MainWindow? _mainWindow;

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);

        _wakeEvent = new EventWaitHandle(false, EventResetMode.AutoReset, Program.WakeEventName);
        _wakeCts = new CancellationTokenSource();
        StartWakeListener(_wakeCts.Token);

        bool startSilent = e.Args.Any(a => a.Equals("--silent", StringComparison.OrdinalIgnoreCase));
        _mainWindow = new MainWindow(startSilent);
        MainWindow = _mainWindow;
        if (!startSilent)
            _mainWindow.Show();
    }

    private void StartWakeListener(CancellationToken ct)
    {
        Task.Run(() =>
        {
            var handles = new WaitHandle[] { _wakeEvent!, ct.WaitHandle };
            while (!ct.IsCancellationRequested)
            {
                int idx = WaitHandle.WaitAny(handles);
                if (idx == 0)
                {
                    Dispatcher.BeginInvoke(() => _mainWindow?.RestoreFromTray());
                }
                else break;
            }
        });
    }

    protected override void OnExit(ExitEventArgs e)
    {
        _wakeCts?.Cancel();
        _wakeEvent?.Dispose();
        base.OnExit(e);
    }

    public static bool DetectWindowsDarkMode()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize");
            if (key?.GetValue("AppsUseLightTheme") is int val)
                return val == 0;
        }
        catch { }
        return true;
    }

    public static bool ResolveIsDark(string uiTheme) => uiTheme switch
    {
        "dark" => true,
        "light" => false,
        _ => DetectWindowsDarkMode()
    };

    public static bool ApplyTheme(string uiTheme)
    {
        bool isDark = ResolveIsDark(uiTheme);
        var res = Current.Resources;

        if (isDark)
        {
            SetBrush(res, "AppBgBrush", "#0B1120");
            SetBrush(res, "RailBgBrush", "#0F172A");
            SetBrush(res, "CardBgBrush", "#151F32");
            SetBrush(res, "CardHoverBrush", "#1E293B");
            SetBrush(res, "InputBgBrush", "#0C1424");
            SetBrush(res, "BorderBrushSubtle", "#243247");
            SetBrush(res, "BorderBrushStrong", "#334155");
            SetBrush(res, "TextPrimaryBrush", "#F1F5F9");
            SetBrush(res, "TextSecondaryBrush", "#94A3B8");
            SetBrush(res, "AccentBrush", "#38BDF8");
            SetBrush(res, "AccentHoverBrush", "#0EA5E9");
            SetBrush(res, "AccentSoftBrush", "#2438BDF8");
            SetBrush(res, "AccentFgBrush", "#042030");
            SetBrush(res, "SuccessBrush", "#10B981");
            SetBrush(res, "SuccessSoftBrush", "#2410B981");
            SetBrush(res, "DangerBrush", "#FB7185");
            SetBrush(res, "DangerSoftBrush", "#24FB7185");
        }
        else
        {
            SetBrush(res, "AppBgBrush", "#F3F6FA");
            SetBrush(res, "RailBgBrush", "#EBF0F7");
            SetBrush(res, "CardBgBrush", "#FFFFFF");
            SetBrush(res, "CardHoverBrush", "#F1F5F9");
            SetBrush(res, "InputBgBrush", "#F8FAFC");
            SetBrush(res, "BorderBrushSubtle", "#E2E8F0");
            SetBrush(res, "BorderBrushStrong", "#CBD5E1");
            SetBrush(res, "TextPrimaryBrush", "#0F172A");
            SetBrush(res, "TextSecondaryBrush", "#64748B");
            SetBrush(res, "AccentBrush", "#0284C7");
            SetBrush(res, "AccentHoverBrush", "#0369A1");
            SetBrush(res, "AccentSoftBrush", "#1A0284C7");
            SetBrush(res, "AccentFgBrush", "#FFFFFF");
            SetBrush(res, "SuccessBrush", "#059669");
            SetBrush(res, "SuccessSoftBrush", "#1A059669");
            SetBrush(res, "DangerBrush", "#E11D48");
            SetBrush(res, "DangerSoftBrush", "#1AE11D48");
        }
        return isDark;
    }

    private static void SetBrush(ResourceDictionary res, string key, string hex)
    {
        var color = (Color)ColorConverter.ConvertFromString(hex);
        var brush = new SolidColorBrush(color);
        brush.Freeze();
        res[key] = brush;
    }
}
