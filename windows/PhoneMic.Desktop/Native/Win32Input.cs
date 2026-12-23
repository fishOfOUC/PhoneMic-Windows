using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media.Imaging;

namespace PhoneMic.Desktop.Native;

public static class Win32Native
{
    public const int INPUT_MOUSE = 0;
    public const int INPUT_KEYBOARD = 1;

    public const uint KEYEVENTF_EXTENDEDKEY = 0x0001;
    public const uint KEYEVENTF_KEYUP = 0x0002;
    public const uint KEYEVENTF_UNICODE = 0x0004;

    public const uint MOUSEEVENTF_MOVE = 0x0001;
    public const uint MOUSEEVENTF_LEFTDOWN = 0x0002;
    public const uint MOUSEEVENTF_LEFTUP = 0x0004;
    public const uint MOUSEEVENTF_RIGHTDOWN = 0x0008;
    public const uint MOUSEEVENTF_RIGHTUP = 0x0010;
    public const uint MOUSEEVENTF_MIDDLEDOWN = 0x0020;
    public const uint MOUSEEVENTF_MIDDLEUP = 0x0040;
    public const uint MOUSEEVENTF_WHEEL = 0x0800;

    public const int GWL_EXSTYLE = -20;
    public const int WS_EX_TRANSPARENT = 0x00000020;
    public const int WS_EX_TOOLWINDOW = 0x00000080;
    public const int WS_EX_NOACTIVATE = 0x08000000;

    [StructLayout(LayoutKind.Sequential)]
    public struct INPUT
    {
        public int type;
        public InputUnion U;
    }

    [StructLayout(LayoutKind.Explicit)]
    public struct InputUnion
    {
        [FieldOffset(0)] public MOUSEINPUT mi;
        [FieldOffset(0)] public KEYBDINPUT ki;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct MOUSEINPUT
    {
        public int dx;
        public int dy;
        public uint mouseData;
        public uint dwFlags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct KEYBDINPUT
    {
        public ushort wVk;
        public ushort wScan;
        public uint dwFlags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct RECT
    {
        public int Left, Top, Right, Bottom;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct GUITHREADINFO
    {
        public int cbSize;
        public int flags;
        public IntPtr hwndActive;
        public IntPtr hwndFocus;
        public IntPtr hwndCapture;
        public IntPtr hwndMenuOwner;
        public IntPtr hwndMoveSize;
        public IntPtr hwndCaret;
        public RECT rcCaret;
    }

    [DllImport("user32.dll", SetLastError = true)]
    public static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);

    [DllImport("user32.dll")]
    public static extern IntPtr GetForegroundWindow();

    [DllImport("user32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    public static extern bool GetGUIThreadInfo(uint idThread, ref GUITHREADINFO lpgui);

    [DllImport("user32.dll")]
    public static extern int GetWindowLong(IntPtr hWnd, int nIndex);

    [DllImport("user32.dll")]
    public static extern int SetWindowLong(IntPtr hWnd, int nIndex, int dwNewLong);

    [DllImport("dwmapi.dll")]
    public static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int attrValue, int attrSize);

    /// <summary>应用 Win11 原生深浅色标题栏、圆角与 Mica 背景材质。</summary>
    public static void ApplyWin11Chrome(Window window, bool isDark, bool enableMica = true)
    {
        try
        {
            var hwnd = new WindowInteropHelper(window).Handle;
            if (hwnd == IntPtr.Zero) return;

            int dark = isDark ? 1 : 0;
            DwmSetWindowAttribute(hwnd, 20, ref dark, sizeof(int)); // DWMWA_USE_IMMERSIVE_DARK_MODE

            int corner = 2; // DWMWCP_ROUND
            DwmSetWindowAttribute(hwnd, 33, ref corner, sizeof(int)); // DWMWA_WINDOW_CORNER_PREFERENCE

            if (enableMica)
            {
                int mica = 2; // DWMSBT_MAINWINDOW (Mica)
                DwmSetWindowAttribute(hwnd, 38, ref mica, sizeof(int)); // DWMWA_SYSTEMBACKDROP_TYPE
            }
        }
        catch { }
    }

    public static void MakeClickThroughNoActivate(Window window)
    {
        try
        {
            var hwnd = new WindowInteropHelper(window).Handle;
            if (hwnd == IntPtr.Zero) return;
            int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
            SetWindowLong(hwnd, GWL_EXSTYLE, ex | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE);
        }
        catch { }
    }
}

/// <summary>
/// 原生 Win32 键盘、文本上屏、剪贴板与鼠标执行器（零外部依赖，零延迟）。
/// </summary>
public sealed class InputExecutor
{
    private static readonly Dictionary<string, ushort> KeyMap = new(StringComparer.OrdinalIgnoreCase)
    {
        ["ctrl"] = 0x11, ["control"] = 0x11, ["lctrl"] = 0xA2, ["rctrl"] = 0xA3,
        ["shift"] = 0x10, ["lshift"] = 0xA0, ["rshift"] = 0xA1,
        ["alt"] = 0x12, ["lalt"] = 0xA4, ["ralt"] = 0xA5,
        ["win"] = 0x5B, ["winleft"] = 0x5B, ["lwin"] = 0x5B, ["winright"] = 0x5C,
        ["enter"] = 0x0D, ["return"] = 0x0D,
        ["tab"] = 0x09,
        ["space"] = 0x20,
        ["backspace"] = 0x08, ["bs"] = 0x08,
        ["delete"] = 0x2E, ["del"] = 0x2E,
        ["insert"] = 0x2D, ["ins"] = 0x2D,
        ["esc"] = 0x1B, ["escape"] = 0x1B,
        ["home"] = 0x24, ["end"] = 0x23,
        ["pageup"] = 0x21, ["pgup"] = 0x21, ["pagedown"] = 0x22, ["pgdn"] = 0x22,
        ["up"] = 0x26, ["down"] = 0x28, ["left"] = 0x25, ["right"] = 0x27,
        ["capslock"] = 0x14, ["printscreen"] = 0x2C, ["prtsc"] = 0x2C,
        ["volumeup"] = 0xAF, ["volumedown"] = 0xAE, ["volumemute"] = 0xAD,
        ["playpause"] = 0xB3, ["nexttrack"] = 0xB0, ["prevtrack"] = 0xB1,
        ["-"] = 0xBD, ["="] = 0xBB, ["["] = 0xDB, ["]"] = 0xDD, ["\\"] = 0xDC,
        [";"] = 0xBA, ["'"] = 0xDE, [","] = 0xBC, ["."] = 0xBE, ["/"] = 0xBF, ["`"] = 0xC0,
        ["f1"] = 0x70, ["f2"] = 0x71, ["f3"] = 0x72, ["f4"] = 0x73,
        ["f5"] = 0x74, ["f6"] = 0x75, ["f7"] = 0x76, ["f8"] = 0x77,
        ["f9"] = 0x78, ["f10"] = 0x79, ["f11"] = 0x7A, ["f12"] = 0x7B,
    };

    private static readonly HashSet<ushort> ExtendedKeys =
    [
        0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2D, 0x2E, 0x5B, 0x5C
    ];

    private readonly DirectInputController _direct = new();
    private readonly Func<string> _getInputMode;

    public InputExecutor(Func<string> getInputMode)
    {
        _getInputMode = getInputMode;
    }

    public void ResetDirectInput() => _direct.Reset();

    public bool HandlePreview(string text)
    {
        if (_getInputMode() != "direct") return false;
        return _direct.Update(text);
    }

    public void DiscardPreview() => _direct.Discard();

    public void InsertText(string text)
    {
        if (string.IsNullOrEmpty(text)) return;
        var mode = _getInputMode();

        if (mode == "direct")
        {
            if (_direct.Commit(text)) return;
        }

        if (mode is "type" or "direct")
        {
            if (SendUnicodeText(text)) return;
            // UIPI 拦截一个字符都没送进去时回退剪贴板粘贴
        }

        PasteViaClipboard(text);
    }

    public void PasteViaClipboard(string text)
    {
        if (string.IsNullOrEmpty(text)) return;
        var dispatcher = System.Windows.Application.Current?.Dispatcher;
        if (dispatcher == null) return;

        dispatcher.Invoke(() =>
        {
            string? backup = null;
            bool hadText = false;
            try
            {
                if (System.Windows.Clipboard.ContainsText())
                {
                    backup = System.Windows.Clipboard.GetText();
                    hadText = true;
                }
                System.Windows.Clipboard.SetText(text);
            }
            catch { return; }

            SendKeyCombo("ctrl+v");

            if (hadText && backup != null)
            {
                // 延迟 120ms 恢复原剪贴板，确保目标程序读完 Ctrl+V
                var saved = backup;
                Task.Delay(120).ContinueWith(_ =>
                {
                    dispatcher.BeginInvoke(() =>
                    {
                        try { System.Windows.Clipboard.SetText(saved); } catch { }
                    });
                });
            }
        });
    }

    public bool CopyImageToClipboard(byte[] imageBytes)
    {
        var dispatcher = System.Windows.Application.Current?.Dispatcher;
        if (dispatcher == null) return false;
        bool ok = false;
        dispatcher.Invoke(() =>
        {
            try
            {
                using var ms = new MemoryStream(imageBytes);
                var bmp = new BitmapImage();
                bmp.BeginInit();
                bmp.CacheOption = BitmapCacheOption.OnLoad;
                bmp.StreamSource = ms;
                bmp.EndInit();
                bmp.Freeze();
                System.Windows.Clipboard.SetImage(bmp);
                ok = true;
            }
            catch
            {
                ok = false;
            }
        });
        return ok;
    }

    public static bool SendUnicodeText(string text)
    {
        if (string.IsNullOrEmpty(text)) return true;
        var inputs = new List<Win32Native.INPUT>(text.Length * 2);
        foreach (char ch in text)
        {
            if (ch == '\r') continue;
            if (ch == '\n')
            {
                inputs.Add(MakeVkInput(0x0D, keyUp: false));
                inputs.Add(MakeVkInput(0x0D, keyUp: true));
                continue;
            }
            inputs.Add(new Win32Native.INPUT
            {
                type = Win32Native.INPUT_KEYBOARD,
                U = new Win32Native.InputUnion
                {
                    ki = new Win32Native.KEYBDINPUT { wVk = 0, wScan = ch, dwFlags = Win32Native.KEYEVENTF_UNICODE }
                }
            });
            inputs.Add(new Win32Native.INPUT
            {
                type = Win32Native.INPUT_KEYBOARD,
                U = new Win32Native.InputUnion
                {
                    ki = new Win32Native.KEYBDINPUT { wVk = 0, wScan = ch, dwFlags = Win32Native.KEYEVENTF_UNICODE | Win32Native.KEYEVENTF_KEYUP }
                }
            });
        }
        if (inputs.Count == 0) return true;
        var arr = inputs.ToArray();
        uint sent = Win32Native.SendInput((uint)arr.Length, arr, Marshal.SizeOf<Win32Native.INPUT>());
        return sent > 0;
    }

    public static bool SendBackspace(int count)
    {
        if (count <= 0) return true;
        var arr = new Win32Native.INPUT[count * 2];
        for (int i = 0; i < count; i++)
        {
            arr[i * 2] = MakeVkInput(0x08, keyUp: false);
            arr[i * 2 + 1] = MakeVkInput(0x08, keyUp: true);
        }
        uint sent = Win32Native.SendInput((uint)arr.Length, arr, Marshal.SizeOf<Win32Native.INPUT>());
        return sent > 0;
    }

    public static void SendKeys(string sequence)
    {
        if (string.IsNullOrWhiteSpace(sequence)) return;
        var combos = sequence.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        for (int i = 0; i < combos.Length; i++)
        {
            SendKeyCombo(combos[i]);
            if (i < combos.Length - 1) Thread.Sleep(45);
        }
    }

    private static void SendKeyCombo(string combo)
    {
        var parts = combo.Split('+', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        var vks = new List<ushort>(parts.Length);
        foreach (var p in parts)
        {
            if (TryResolveVk(p, out ushort vk))
                vks.Add(vk);
        }
        if (vks.Count == 0) return;

        var inputs = new List<Win32Native.INPUT>(vks.Count * 2);
        foreach (var vk in vks) inputs.Add(MakeVkInput(vk, keyUp: false));
        for (int i = vks.Count - 1; i >= 0; i--) inputs.Add(MakeVkInput(vks[i], keyUp: true));

        var arr = inputs.ToArray();
        Win32Native.SendInput((uint)arr.Length, arr, Marshal.SizeOf<Win32Native.INPUT>());
    }

    private static bool TryResolveVk(string name, out ushort vk)
    {
        if (KeyMap.TryGetValue(name, out vk)) return true;
        if (name.Length == 1)
        {
            char c = char.ToUpperInvariant(name[0]);
            if (c is >= 'A' and <= 'Z' or >= '0' and <= '9')
            {
                vk = c;
                return true;
            }
        }
        vk = 0;
        return false;
    }

    private static Win32Native.INPUT MakeVkInput(ushort vk, bool keyUp)
    {
        uint flags = keyUp ? Win32Native.KEYEVENTF_KEYUP : 0;
        if (ExtendedKeys.Contains(vk)) flags |= Win32Native.KEYEVENTF_EXTENDEDKEY;
        return new Win32Native.INPUT
        {
            type = Win32Native.INPUT_KEYBOARD,
            U = new Win32Native.InputUnion
            {
                ki = new Win32Native.KEYBDINPUT { wVk = vk, dwFlags = flags }
            }
        };
    }

    // ==================== 鼠标执行 ====================

    public static void PerformMouse(Dictionary<string, object?> frame)
    {
        var action = frame.TryGetValue("a", out var aObj) ? aObj as string : null;
        if (string.IsNullOrEmpty(action)) return;

        switch (action)
        {
            case "move":
                {
                    int dx = ReadInt(frame, "dx");
                    int dy = ReadInt(frame, "dy");
                    SendMouse(dx, dy, 0, Win32Native.MOUSEEVENTF_MOVE);
                    break;
                }
            case "click":
                {
                    var (down, up) = ButtonFlags(frame);
                    if (down != 0) SendMousePair(down, up);
                    break;
                }
            case "double":
                {
                    var (down, up) = ButtonFlags(frame);
                    if (down != 0)
                    {
                        SendMousePair(down, up);
                        Thread.Sleep(25);
                        SendMousePair(down, up);
                    }
                    break;
                }
            case "down":
                {
                    var (down, _) = ButtonFlags(frame);
                    if (down != 0) SendMouse(0, 0, 0, down);
                    break;
                }
            case "up":
                {
                    var (_, up) = ButtonFlags(frame);
                    if (up != 0) SendMouse(0, 0, 0, up);
                    break;
                }
            case "wheel":
                {
                    int delta = ReadInt(frame, "delta");
                    // 协议约定正下负上，Win32 正上负下
                    SendMouse(0, 0, unchecked((uint)(-delta)), Win32Native.MOUSEEVENTF_WHEEL);
                    break;
                }
        }
    }

    private static (uint Down, uint Up) ButtonFlags(Dictionary<string, object?> frame)
    {
        var btn = frame.TryGetValue("btn", out var b) ? b as string : "left";
        return btn switch
        {
            "left" => (Win32Native.MOUSEEVENTF_LEFTDOWN, Win32Native.MOUSEEVENTF_LEFTUP),
            "right" => (Win32Native.MOUSEEVENTF_RIGHTDOWN, Win32Native.MOUSEEVENTF_RIGHTUP),
            "middle" => (Win32Native.MOUSEEVENTF_MIDDLEDOWN, Win32Native.MOUSEEVENTF_MIDDLEUP),
            _ => (0, 0)
        };
    }

    private static void SendMouse(int dx, int dy, uint mouseData, uint flags)
    {
        var arr = new[]
        {
            new Win32Native.INPUT
            {
                type = Win32Native.INPUT_MOUSE,
                U = new Win32Native.InputUnion
                {
                    mi = new Win32Native.MOUSEINPUT { dx = dx, dy = dy, mouseData = mouseData, dwFlags = flags }
                }
            }
        };
        Win32Native.SendInput(1, arr, Marshal.SizeOf<Win32Native.INPUT>());
    }

    private static void SendMousePair(uint down, uint up)
    {
        var arr = new[]
        {
            new Win32Native.INPUT { type = Win32Native.INPUT_MOUSE, U = new() { mi = new() { dwFlags = down } } },
            new Win32Native.INPUT { type = Win32Native.INPUT_MOUSE, U = new() { mi = new() { dwFlags = up } } }
        };
        Win32Native.SendInput(2, arr, Marshal.SizeOf<Win32Native.INPUT>());
    }

    private static int ReadInt(Dictionary<string, object?> map, string key)
    {
        if (!map.TryGetValue(key, out var o)) return 0;
        return o switch
        {
            long l => (int)l,
            int i => i,
            double d => (int)Math.Round(d),
            _ => 0
        };
    }
}

/// <summary>
/// 焦点锚定的直接输入控制器（与 phonemic/gui/direct_input.py 语义一致）。
/// </summary>
public sealed class DirectInputController
{
    private enum State { Idle, Typing, Abandoned }
    private State _state = State.Idle;
    private string _typed = "";
    private bool _dirty;
    private (IntPtr Fg, IntPtr Focus) _anchor;

    public bool Update(string text)
    {
        if (_state == State.Abandoned) return false;
        if (_state == State.Idle)
        {
            if (string.IsNullOrEmpty(text)) return false;
            _anchor = ProbeFocus();
            _state = State.Typing;
            _typed = "";
            _dirty = false;
        }
        if (!CheckFocus()) return false;
        ApplyDiff(text);
        return true;
    }

    public bool Commit(string text)
    {
        if (_state == State.Idle) return false;
        if (_state == State.Abandoned || !CheckFocus())
        {
            bool had = _dirty;
            Reset();
            return had;
        }
        ApplyDiff(text);
        Reset();
        return true;
    }

    public void Discard()
    {
        if (_state == State.Typing && _dirty && CheckFocus() && _typed.Length > 0)
            InputExecutor.SendBackspace(_typed.Length);
        Reset();
    }

    public void Reset()
    {
        _state = State.Idle;
        _typed = "";
        _dirty = false;
        _anchor = default;
    }

    private bool CheckFocus()
    {
        if (ProbeFocus() != _anchor)
        {
            _state = State.Abandoned;
            return false;
        }
        return true;
    }

    private void ApplyDiff(string target)
    {
        int common = 0;
        int limit = Math.Min(_typed.Length, target.Length);
        while (common < limit && _typed[common] == target[common]) common++;

        int remove = _typed.Length - common;
        if (remove > 0) InputExecutor.SendBackspace(remove);

        var add = target[common..];
        if (add.Length > 0) InputExecutor.SendUnicodeText(add);

        if (remove > 0 || add.Length > 0) _dirty = true;
        _typed = target;
    }

    private static (IntPtr, IntPtr) ProbeFocus()
    {
        var fg = Win32Native.GetForegroundWindow();
        var info = new Win32Native.GUITHREADINFO { cbSize = Marshal.SizeOf<Win32Native.GUITHREADINFO>() };
        IntPtr focus = Win32Native.GetGUIThreadInfo(0, ref info) ? info.hwndFocus : IntPtr.Zero;
        return (fg, focus);
    }
}
