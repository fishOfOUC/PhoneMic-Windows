using System.Drawing;
using System.Reflection;
using System.Windows.Forms;

namespace PhoneMic.Desktop.Native;

public sealed class TrayController : IDisposable
{
    private readonly NotifyIcon _notifyIcon;
    private readonly ToolStripMenuItem _statusItem;
    private readonly ToolStripMenuItem _modePaste;
    private readonly ToolStripMenuItem _modeType;
    private readonly ToolStripMenuItem _modeDirect;

    public TrayController(
        Action onShowMain,
        Action onShowHistory,
        Action<string> onChangeInputMode,
        Action onQuit)
    {
        Icon icon;
        using var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("WebRes.favicon.ico");
        icon = stream != null ? new Icon(stream) : SystemIcons.Application;

        var menu = new ContextMenuStrip();
        _statusItem = new ToolStripMenuItem("PhoneMic · 等待连接") { Enabled = false };
        menu.Items.Add(_statusItem);
        menu.Items.Add(new ToolStripSeparator());

        var showItem = new ToolStripMenuItem("打开主界面");
        showItem.Click += (_, _) => onShowMain();
        menu.Items.Add(showItem);

        var historyItem = new ToolStripMenuItem("查看对话历史");
        historyItem.Click += (_, _) => onShowHistory();
        menu.Items.Add(historyItem);

        var inputMenu = new ToolStripMenuItem("上屏方式");
        _modePaste = new ToolStripMenuItem("剪贴板粘贴") { CheckOnClick = false };
        _modeType = new ToolStripMenuItem("模拟键盘输入") { CheckOnClick = false };
        _modeDirect = new ToolStripMenuItem("实时直接输入") { CheckOnClick = false };
        _modePaste.Click += (_, _) => onChangeInputMode("paste");
        _modeType.Click += (_, _) => onChangeInputMode("type");
        _modeDirect.Click += (_, _) => onChangeInputMode("direct");
        inputMenu.DropDownItems.AddRange([_modePaste, _modeType, _modeDirect]);
        menu.Items.Add(inputMenu);

        menu.Items.Add(new ToolStripSeparator());
        var quitItem = new ToolStripMenuItem("退出 PhoneMic");
        quitItem.Click += (_, _) => onQuit();
        menu.Items.Add(quitItem);

        _notifyIcon = new NotifyIcon
        {
            Icon = icon,
            Text = "PhoneMic · 等待连接",
            ContextMenuStrip = menu,
            Visible = true
        };
        _notifyIcon.MouseClick += (_, e) =>
        {
            if (e.Button == MouseButtons.Left) onShowMain();
        };
    }

    public void UpdateConnection(bool connected, string? algo)
    {
        var txt = connected
            ? $"PhoneMic · 已连接 ({algo ?? "E2EE"})"
            : "PhoneMic · 等待连接";
        _notifyIcon.Text = txt.Length > 63 ? txt[..63] : txt;
        _statusItem.Text = txt;
    }

    public void UpdateInputMode(string mode)
    {
        _modePaste.Checked = mode == "paste";
        _modeType.Checked = mode == "type";
        _modeDirect.Checked = mode == "direct";
    }

    public void ShowBalloon(string title, string message)
    {
        try
        {
            _notifyIcon.ShowBalloonTip(2800, title, message, ToolTipIcon.Info);
        }
        catch { }
    }

    public void Dispose()
    {
        _notifyIcon.Visible = false;
        _notifyIcon.Dispose();
    }
}
