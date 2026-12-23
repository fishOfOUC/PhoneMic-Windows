using System.Diagnostics;

namespace PhoneMic.Desktop;

public static class Program
{
    internal const string MutexName = "Local\\PhoneMicDesktopNativeSingleInstance";
    internal const string WakeEventName = "Local\\PhoneMicDesktopNativeWakeEvent";
    internal static long EntryTimestamp;

    [STAThread]
    public static void Main(string[] args)
    {
        EntryTimestamp = Stopwatch.GetTimestamp();

        // 在 WPF 框架加载前就完成单实例检测：若托盘已有实例，直接唤醒并在 ~20ms 内退出！
        using var mutex = new Mutex(true, MutexName, out bool createdNew);
        if (!createdNew)
        {
            try
            {
                using var existing = EventWaitHandle.OpenExisting(WakeEventName);
                existing.Set();
            }
            catch { }
            return;
        }

        var app = new App();
        app.InitializeComponent();
        app.Run();
    }
}
