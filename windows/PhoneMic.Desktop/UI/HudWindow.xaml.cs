using System.Windows;
using System.Windows.Threading;
using PhoneMic.Desktop.Native;

namespace PhoneMic.Desktop.UI;

public partial class HudWindow : Window
{
    private readonly DispatcherTimer _hideTimer;

    public HudWindow()
    {
        InitializeComponent();
        _hideTimer = new DispatcherTimer();
        _hideTimer.Tick += (_, _) =>
        {
            _hideTimer.Stop();
            Hide();
        };
        SourceInitialized += (_, _) => Win32Native.MakeClickThroughNoActivate(this);
    }

    public void ShowPreview(string text, int timeoutSeconds, int fontSize)
    {
        if (string.IsNullOrWhiteSpace(text))
        {
            _hideTimer.Stop();
            if (IsVisible) Hide();
            return;
        }

        PreviewTextBlock.FontSize = Math.Clamp(fontSize, 11, 32);
        PreviewTextBlock.Text = text;

        if (!IsVisible) Show();
        UpdateLayout();

        var wa = SystemParameters.WorkArea;
        Left = wa.Left + (wa.Width - ActualWidth) / 2.0;
        Top = wa.Bottom - ActualHeight - 44;

        _hideTimer.Stop();
        _hideTimer.Interval = TimeSpan.FromSeconds(Math.Clamp(timeoutSeconds, 1, 60));
        _hideTimer.Start();
    }
}
