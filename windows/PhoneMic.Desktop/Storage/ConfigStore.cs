using System.Diagnostics;
using System.IO;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using Microsoft.Win32;

namespace PhoneMic.Desktop.Storage;

public sealed class AppSettings
{
    [JsonPropertyName("hud_timeout_sec")] public int HudTimeoutSec { get; set; } = 5;
    [JsonPropertyName("hud_font_size")] public int HudFontSize { get; set; } = 14;
    [JsonPropertyName("hud_escape_enabled")] public bool HudEscapeEnabled { get; set; } = true;
    [JsonPropertyName("mobile_max_records")] public int MobileMaxRecords { get; set; } = 10;
    [JsonPropertyName("mobile_send_mode")] public string MobileSendMode { get; set; } = "";
    [JsonPropertyName("mobile_show_clear_btn")] public bool MobileShowClearBtn { get; set; } = true;
    [JsonPropertyName("mobile_show_quick_bar")] public bool MobileShowQuickBar { get; set; } = false;
    [JsonPropertyName("mobile_resend_confirm")] public bool MobileResendConfirm { get; set; } = true;
    [JsonPropertyName("mobile_ios_voice_probe")] public bool MobileIosVoiceProbe { get; set; } = true;
    [JsonPropertyName("mobile_quick_actions")] public List<QuickActionItem> MobileQuickActions { get; set; } =
    [
        new() { Keys = "ctrl+a, delete" },
        new() { Keys = "ctrl+z" },
        new() { Keys = "shift+enter" },
        new() { Keys = "enter" }
    ];
    [JsonPropertyName("language")] public string Language { get; set; } = "zh_CN";
    [JsonPropertyName("ui_theme")] public string UiTheme { get; set; } = "system"; // system | light | dark
    [JsonPropertyName("persist_identity_key")] public bool PersistIdentityKey { get; set; } = true;
    [JsonPropertyName("close_action")] public string? CloseAction { get; set; } = "tray"; // tray | quit
    [JsonPropertyName("network_selection_mode")] public string NetworkSelectionMode { get; set; } = "last"; // auto | last
    [JsonPropertyName("last_network_mac")] public string? LastNetworkMac { get; set; }
    [JsonPropertyName("auto_start_silent")] public bool AutoStartSilent { get; set; } = false;
    [JsonPropertyName("auth_method")] public string AuthMethod { get; set; } = "tofu"; // tofu | auto | url_fragment
    [JsonPropertyName("text_input_mode")] public string TextInputMode { get; set; } = "paste"; // paste | type | direct
    [JsonPropertyName("tunnel_mode")] public string TunnelMode { get; set; } = "lan"; // lan | cloudflare
}

public sealed class QuickActionItem
{
    [JsonPropertyName("keys")] public string Keys { get; set; } = "";
}

public sealed class VoiceCommand
{
    [JsonPropertyName("id")] public string Id { get; set; } = Guid.NewGuid().ToString("N");
    [JsonPropertyName("name")] public string Name { get; set; } = "";
    [JsonPropertyName("matchType")] public string MatchType { get; set; } = "exact"; // exact | prefix | regex
    [JsonPropertyName("matchPattern")] public string MatchPattern { get; set; } = "";
    [JsonPropertyName("actionType")] public string ActionType { get; set; } = "key"; // key | exec
    [JsonPropertyName("actionParams")] public string ActionParams { get; set; } = "";
    [JsonPropertyName("enabled")] public bool Enabled { get; set; } = true;
}

public sealed class DictionaryEntry
{
    [JsonPropertyName("id")] public string Id { get; set; } = Guid.NewGuid().ToString("N");
    [JsonPropertyName("name")] public string Name { get; set; } = "";
    [JsonPropertyName("matchType")] public string MatchType { get; set; } = "literal"; // literal | whole | regex
    [JsonPropertyName("pattern")] public string Pattern { get; set; } = "";
    [JsonPropertyName("replacement")] public string Replacement { get; set; } = "";
    [JsonPropertyName("enabled")] public bool Enabled { get; set; } = true;
}

public sealed class HistoryEntry
{
    [JsonPropertyName("id")] public string Id { get; set; } = Guid.NewGuid().ToString("N");
    [JsonPropertyName("timestamp")] public DateTime Timestamp { get; set; } = DateTime.Now;
    [JsonPropertyName("kind")] public string Kind { get; set; } = "text"; // text | command | file | photo
    [JsonPropertyName("text")] public string Text { get; set; } = "";
    [JsonPropertyName("note")] public string Note { get; set; } = "";
    [JsonPropertyName("isError")] public bool IsError { get; set; } = false;

    [JsonIgnore]
    public string KindLabel => Kind switch
    {
        "command" => "命令",
        "file" => "文件",
        "photo" => "图片",
        _ => "语音"
    };

    [JsonIgnore]
    public string TimeLabel => Timestamp.Date == DateTime.Today
        ? Timestamp.ToString("HH:mm:ss")
        : Timestamp.ToString("MM-dd HH:mm");
}

public sealed class ConfigStore
{
    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        WriteIndented = true,
        PropertyNameCaseInsensitive = true
    };

    public string ConfigDir { get; }
    public string ExecWorkdir { get; }
    public string BinDir { get; }

    public AppSettings Settings { get; private set; } = new();
    public List<VoiceCommand> Commands { get; private set; } = [];
    public List<DictionaryEntry> Dictionary { get; private set; } = [];
    public List<HistoryEntry> History { get; private set; } = [];

    private const int MaxHistoryEntries = 200;
    private readonly object _historyLock = new();

    public event Action<string, object?>? MobileConfigChanged;

    public ConfigStore()
    {
        var localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var baseDir = Path.Combine(localAppData, "PhoneMic");
        ConfigDir = Path.Combine(baseDir, "config");
        ExecWorkdir = Path.Combine(baseDir, "exec_workdir");
        BinDir = Path.Combine(baseDir, "bin");
        Directory.CreateDirectory(ConfigDir);
        Directory.CreateDirectory(ExecWorkdir);
        Directory.CreateDirectory(BinDir);

        LoadAll();
    }

    public void LoadAll()
    {
        Settings = LoadSettings();
        Commands = LoadJsonList<VoiceCommand>("commands.json");
        Dictionary = LoadJsonList<DictionaryEntry>("dictionary.json");
        History = LoadJsonList<HistoryEntry>("history.json");
    }

    private AppSettings LoadSettings()
    {
        var path = Path.Combine(ConfigDir, "settings.json");
        if (!File.Exists(path))
        {
            var def = new AppSettings();
            SaveSettings(def);
            return def;
        }

        try
        {
            var raw = File.ReadAllText(path, Encoding.UTF8);
            var node = JsonNode.Parse(raw)?.AsObject();
            if (node == null) return new AppSettings();

            var s = new AppSettings
            {
                HudTimeoutSec = ReadInt(node, "hud_timeout_sec", 5, 1, 60),
                HudFontSize = ReadInt(node, "hud_font_size", 14, 10, 36),
                HudEscapeEnabled = ReadBool(node, "hud_escape_enabled", true),
                MobileMaxRecords = ReadInt(node, "mobile_max_records", 10, 5, 50),
                MobileSendMode = ReadString(node, "mobile_send_mode", "", ["", "auto", "manual"]),
                MobileShowClearBtn = ReadBool(node, "mobile_show_clear_btn", true),
                MobileShowQuickBar = ReadBool(node, "mobile_show_quick_bar", false),
                MobileResendConfirm = ReadBool(node, "mobile_resend_confirm", true),
                MobileIosVoiceProbe = ReadBool(node, "mobile_ios_voice_probe", true),
                Language = ReadString(node, "language", "zh_CN"),
                UiTheme = ReadString(node, "ui_theme", "system", ["system", "light", "dark"]),
                PersistIdentityKey = ReadBool(node, "persist_identity_key", true),
                CloseAction = node["close_action"]?.GetValue<string?>() ?? "tray",
                NetworkSelectionMode = ReadString(node, "network_selection_mode", "last", ["auto", "last", "ask"]),
                LastNetworkMac = node["last_network_mac"]?.GetValue<string?>(),
                AutoStartSilent = ReadBool(node, "auto_start_silent", false),
                AuthMethod = ReadString(node, "auth_method", "tofu", ["tofu", "auto", "url_fragment"]),
                TextInputMode = ReadString(node, "text_input_mode", "paste", ["paste", "type", "direct"]),
                TunnelMode = ReadString(node, "tunnel_mode", "lan", ["lan", "cloudflare"]),
            };

            if (node["mobile_quick_actions"] is JsonArray arr)
            {
                var parsed = new List<QuickActionItem>();
                foreach (var item in arr)
                {
                    var keys = item?["keys"]?.GetValue<string?>()?.Trim();
                    if (!string.IsNullOrEmpty(keys) && keys.Length <= 40)
                        parsed.Add(new QuickActionItem { Keys = keys });
                }
                if (parsed.Count > 0 && parsed.Count <= 6)
                    s.MobileQuickActions = parsed;
            }
            return s;
        }
        catch
        {
            return new AppSettings();
        }
    }

    public void SaveSettings(AppSettings? target = null)
    {
        if (target != null) Settings = target;
        var path = Path.Combine(ConfigDir, "settings.json");
        var tmp = path + ".tmp";
        try
        {
            var json = JsonSerializer.Serialize(Settings, JsonOpts);
            File.WriteAllText(tmp, json, Encoding.UTF8);
            File.Move(tmp, path, overwrite: true);
        }
        catch
        {
            // ignore transient IO lock
        }
    }

    public void SaveCommands()
    {
        SaveJsonList("commands.json", Commands);
    }

    public void SaveDictionary()
    {
        SaveJsonList("dictionary.json", Dictionary);
    }

    public HistoryEntry AddHistory(string kind, string text, string note = "", bool isError = false)
    {
        var entry = new HistoryEntry
        {
            Id = Guid.NewGuid().ToString("N"),
            Timestamp = DateTime.Now,
            Kind = kind,
            Text = text,
            Note = note,
            IsError = isError
        };
        List<HistoryEntry> snapshot;
        lock (_historyLock)
        {
            History.Insert(0, entry);
            if (History.Count > MaxHistoryEntries)
                History.RemoveRange(MaxHistoryEntries, History.Count - MaxHistoryEntries);
            snapshot = History.ToList();
        }
        SaveJsonList("history.json", snapshot);
        return entry;
    }

    public void DeleteHistory(string id)
    {
        List<HistoryEntry> snapshot;
        lock (_historyLock)
        {
            History.RemoveAll(h => h.Id == id);
            snapshot = History.ToList();
        }
        SaveJsonList("history.json", snapshot);
    }

    public void ClearHistory()
    {
        lock (_historyLock)
        {
            History.Clear();
        }
        SaveJsonList("history.json", new List<HistoryEntry>());
    }

    public List<HistoryEntry> GetHistorySnapshot()
    {
        lock (_historyLock)
        {
            return History.ToList();
        }
    }

    public Dictionary<string, object?> BuildMobileConfigSnapshot(int maxFrameSize)
    {
        var actions = Settings.MobileQuickActions
            .Select(a => (object?)new Dictionary<string, object?> { ["keys"] = a.Keys })
            .ToList();

        return new Dictionary<string, object?>
        {
            ["type"] = "config",
            ["mobile_max_records"] = Settings.MobileMaxRecords,
            ["mobile_send_mode"] = Settings.MobileSendMode,
            ["mobile_show_clear_btn"] = Settings.MobileShowClearBtn,
            ["mobile_show_quick_bar"] = Settings.MobileShowQuickBar,
            ["mobile_resend_confirm"] = Settings.MobileResendConfirm,
            ["mobile_ios_voice_probe"] = Settings.MobileIosVoiceProbe,
            ["mobile_quick_actions"] = actions,
            ["max_frame_size"] = maxFrameSize
        };
    }

    /// <summary>处理手机端上行的 config 帧，返回 (key, canonicalValue)，未知 key 返回 null。</summary>
    public (string Key, object? Value)? ApplyMobileUplinkConfig(string key, object? rawValue)
    {
        switch (key)
        {
            case "mobile_max_records":
                if (rawValue is long l)
                {
                    int v = (int)Math.Clamp(l, 5, 50);
                    if (Settings.MobileMaxRecords != v) { Settings.MobileMaxRecords = v; SaveSettings(); }
                }
                return (key, Settings.MobileMaxRecords);

            case "mobile_send_mode":
                if (rawValue is string sm && (sm is "auto" or "manual"))
                {
                    if (Settings.MobileSendMode != sm) { Settings.MobileSendMode = sm; SaveSettings(); }
                }
                return (key, Settings.MobileSendMode);

            case "mobile_show_clear_btn":
                if (rawValue is bool b1 && Settings.MobileShowClearBtn != b1) { Settings.MobileShowClearBtn = b1; SaveSettings(); }
                return (key, Settings.MobileShowClearBtn);

            case "mobile_show_quick_bar":
                if (rawValue is bool b2 && Settings.MobileShowQuickBar != b2) { Settings.MobileShowQuickBar = b2; SaveSettings(); }
                return (key, Settings.MobileShowQuickBar);

            case "mobile_resend_confirm":
                if (rawValue is bool b3 && Settings.MobileResendConfirm != b3) { Settings.MobileResendConfirm = b3; SaveSettings(); }
                return (key, Settings.MobileResendConfirm);

            case "mobile_ios_voice_probe":
                if (rawValue is bool b4 && Settings.MobileIosVoiceProbe != b4) { Settings.MobileIosVoiceProbe = b4; SaveSettings(); }
                return (key, Settings.MobileIosVoiceProbe);

            case "mobile_quick_actions":
                if (rawValue is List<object?> list && list.Count <= 6)
                {
                    var normalized = new List<QuickActionItem>();
                    bool valid = true;
                    foreach (var item in list)
                    {
                        if (item is not Dictionary<string, object?> map ||
                            !map.TryGetValue("keys", out var kObj) || kObj is not string ks)
                        { valid = false; break; }
                        ks = ks.Trim();
                        if (string.IsNullOrEmpty(ks) || ks.Length > 40 ||
                            ks.Any(c => !"abcdefghijklmnopqrstuvwxyz0123456789+ ,".Contains(char.ToLowerInvariant(c))))
                        { valid = false; break; }
                        normalized.Add(new QuickActionItem { Keys = ks });
                    }
                    if (valid)
                    {
                        Settings.MobileQuickActions = normalized;
                        SaveSettings();
                    }
                }
                var outActions = Settings.MobileQuickActions
                    .Select(a => (object?)new Dictionary<string, object?> { ["keys"] = a.Keys })
                    .ToList();
                return (key, outActions);

            default:
                return null;
        }
    }

    public void NotifyMobileConfigChanged(string key, object? value)
        => MobileConfigChanged?.Invoke(key, value);

    // ==================== 词典纠正与语音命令 ====================

    public (string Text, bool Changed) ApplyDictionary(string text)
    {
        if (string.IsNullOrEmpty(text)) return (text, false);
        string current = text;
        bool changed = false;
        foreach (var entry in Dictionary)
        {
            if (!entry.Enabled || string.IsNullOrEmpty(entry.Pattern)) continue;
            try
            {
                if (entry.MatchType == "literal")
                {
                    var replaced = Regex.Replace(current, Regex.Escape(entry.Pattern),
                        _ => entry.Replacement ?? "", RegexOptions.IgnoreCase);
                    if (replaced != current) { current = replaced; changed = true; }
                }
                else if (entry.MatchType == "whole")
                {
                    if (string.Equals(current, entry.Pattern, StringComparison.OrdinalIgnoreCase))
                    {
                        current = entry.Replacement ?? "";
                        changed = true;
                    }
                }
                else if (entry.MatchType == "regex")
                {
                    var rep = (entry.Replacement ?? "").Replace(@"\1", "$1").Replace(@"\2", "$2").Replace(@"\3", "$3");
                    var replaced = Regex.Replace(current, entry.Pattern, rep, RegexOptions.IgnoreCase);
                    if (replaced != current) { current = replaced; changed = true; }
                }
            }
            catch
            {
                // 跳过无效正则
            }
        }
        return (current, changed);
    }

    public bool TryExecuteCommand(string text, Action? beforeExecute, Action<string> sendKeys, Action<string> insertText)
    {
        if (string.IsNullOrEmpty(text)) return false;
        foreach (var cmd in Commands)
        {
            if (!cmd.Enabled || string.IsNullOrEmpty(cmd.MatchPattern)) continue;
            string prefix = "";
            string content = "";
            string[] groups = [];
            bool matched = false;

            if (cmd.MatchType == "exact" && string.Equals(text, cmd.MatchPattern, StringComparison.OrdinalIgnoreCase))
            {
                prefix = text;
                matched = true;
            }
            else if (cmd.MatchType == "prefix" && text.StartsWith(cmd.MatchPattern, StringComparison.OrdinalIgnoreCase))
            {
                prefix = cmd.MatchPattern;
                content = text[cmd.MatchPattern.Length..];
                matched = true;
            }
            else if (cmd.MatchType == "regex")
            {
                try
                {
                    var m = Regex.Match(text, cmd.MatchPattern, RegexOptions.IgnoreCase);
                    if (m.Success)
                    {
                        groups = new string[m.Groups.Count];
                        for (int i = 0; i < m.Groups.Count; i++)
                            groups[i] = m.Groups[i].Value;
                        matched = true;
                    }
                }
                catch { continue; }
            }

            if (!matched) continue;

            beforeExecute?.Invoke();
            ExecuteCommandAction(cmd, text, prefix, content, groups, sendKeys, insertText);
            return true;
        }
        return false;
    }

    private void ExecuteCommandAction(VoiceCommand cmd, string allText, string prefix, string content, string[] groups,
        Action<string> sendKeys, Action<string> insertText)
    {
        try
        {
            if (cmd.ActionType == "key")
            {
                // 支持 {text:...} 混合输入段与纯按键段
                var matches = Regex.Matches(cmd.ActionParams, @"\{text:([^}]*)\}");
                int last = 0;
                foreach (Match m in matches)
                {
                    var keyPart = cmd.ActionParams[last..m.Index].Trim(' ', ',');
                    if (!string.IsNullOrEmpty(keyPart)) sendKeys(keyPart);
                    var tpl = ApplyTemplate(m.Groups[1].Value, allText, prefix, content, groups);
                    if (!string.IsNullOrEmpty(tpl)) insertText(tpl);
                    last = m.Index + m.Length;
                    Thread.Sleep(40);
                }
                var tail = cmd.ActionParams[last..].Trim(' ', ',');
                if (!string.IsNullOrEmpty(tail)) sendKeys(tail);
            }
            else if (cmd.ActionType == "exec")
            {
                var raw = cmd.ActionParams.Trim();
                string workdir = ExecWorkdir;
                var cwdMatch = Regex.Match(raw, @"^\{cwd:([^{}]+?)\}\s*", RegexOptions.IgnoreCase);
                if (cwdMatch.Success)
                {
                    var p = cwdMatch.Groups[1].Value.Trim().Trim('"', '\'');
                    p = Environment.ExpandEnvironmentVariables(p);
                    if (Directory.Exists(p)) workdir = p;
                    raw = raw[cwdMatch.Length..].TrimStart();
                }

                var tokens = SplitCommandArgs(raw);
                if (tokens.Count == 0) return;
                for (int i = 0; i < tokens.Count; i++)
                    tokens[i] = ApplyTemplate(tokens[i], allText, prefix, content, groups);

                var psi = new ProcessStartInfo
                {
                    FileName = tokens[0],
                    WorkingDirectory = workdir,
                    UseShellExecute = false,
                    CreateNoWindow = true
                };
                for (int i = 1; i < tokens.Count; i++)
                    psi.ArgumentList.Add(tokens[i]);
                Process.Start(psi);
            }
        }
        catch
        {
            // 单条命令失败不影响主循环
        }
    }

    private static string ApplyTemplate(string template, string allText, string prefix, string content, string[] groups)
    {
        var result = template
            .Replace("{all}", allText)
            .Replace("{prefix}", prefix)
            .Replace("{content}", content);
        for (int i = 0; i < groups.Length; i++)
            result = result.Replace($"{{{i}}}", groups[i]);
        return result;
    }

    private static List<string> SplitCommandArgs(string input)
    {
        var result = new List<string>();
        var current = new StringBuilder();
        char quote = '\0';
        foreach (var ch in input)
        {
            if (quote != '\0')
            {
                if (ch == quote) quote = '\0';
                else current.Append(ch);
            }
            else if (ch is '"' or '\'')
            {
                quote = ch;
            }
            else if (char.IsWhiteSpace(ch))
            {
                if (current.Length > 0) { result.Add(current.ToString()); current.Clear(); }
            }
            else current.Append(ch);
        }
        if (current.Length > 0) result.Add(current.ToString());
        return result;
    }

    // ==================== 开机自启 ====================

    private const string RunKeyPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string RunValueName = "PhoneMic";

    public static bool IsAutoStartEnabled()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKeyPath, false);
            return key?.GetValue(RunValueName) != null;
        }
        catch { return false; }
    }

    public static void SetAutoStart(bool enabled, bool silent)
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKeyPath, true);
            if (key == null) return;
            if (!enabled)
            {
                key.DeleteValue(RunValueName, false);
                return;
            }
            var exePath = Environment.ProcessPath;
            if (string.IsNullOrEmpty(exePath)) return;
            var cmd = silent ? $"\"{exePath}\" --silent" : $"\"{exePath}\"";
            key.SetValue(RunValueName, cmd);
        }
        catch
        {
            // ignore registry permission issues
        }
    }

    // ==================== Helpers ====================

    private List<T> LoadJsonList<T>(string filename)
    {
        var path = Path.Combine(ConfigDir, filename);
        if (!File.Exists(path)) return [];
        try
        {
            var json = File.ReadAllText(path, Encoding.UTF8);
            return JsonSerializer.Deserialize<List<T>>(json, JsonOpts) ?? [];
        }
        catch { return []; }
    }

    private void SaveJsonList<T>(string filename, List<T> list)
    {
        var path = Path.Combine(ConfigDir, filename);
        var tmp = path + ".tmp";
        try
        {
            File.WriteAllText(tmp, JsonSerializer.Serialize(list, JsonOpts), Encoding.UTF8);
            File.Move(tmp, path, overwrite: true);
        }
        catch { }
    }

    private static int ReadInt(JsonObject obj, string key, int def, int min, int max)
    {
        try
        {
            if (obj[key] is JsonValue v && v.TryGetValue<int>(out int iv))
                return Math.Clamp(iv, min, max);
        }
        catch { }
        return def;
    }

    private static bool ReadBool(JsonObject obj, string key, bool def)
    {
        try
        {
            if (obj[key] is JsonValue v && v.TryGetValue<bool>(out bool bv))
                return bv;
        }
        catch { }
        return def;
    }

    private static string ReadString(JsonObject obj, string key, string def, string[]? allowed = null)
    {
        try
        {
            if (obj[key] is JsonValue v && v.TryGetValue<string>(out var sv) && sv != null)
            {
                if (allowed == null || allowed.Contains(sv)) return sv;
            }
        }
        catch { }
        return def;
    }
}
