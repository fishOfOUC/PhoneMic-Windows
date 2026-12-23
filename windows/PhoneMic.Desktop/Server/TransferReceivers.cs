using System.IO;
using System.Text.RegularExpressions;

namespace PhoneMic.Desktop.Server;

public sealed class FileReceiver
{
    private static readonly Regex SeqRegex = new(@"^(.*)\((\d+)\)(\.[^.]*)?$", RegexOptions.Compiled);

    private sealed class Session
    {
        public required string Name { get; init; }
        public required long Size { get; init; }
        public long Received { get; set; }
        public required string FinalPath { get; init; }
        public required string PartPath { get; init; }
        public required FileStream Stream { get; init; }
    }

    private readonly string _destDir;
    private readonly Action<string, string, long>? _onDone;
    private readonly Dictionary<long, Session> _sessions = new();
    private readonly object _lock = new();

    public FileReceiver(Action<string, string, long>? onDone = null)
    {
        _destDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "PhoneMic");
        _onDone = onDone;
    }

    public (Dictionary<string, object?>? Ack, string? Error) Handle(Dictionary<string, object?> frame)
    {
        lock (_lock)
        {
            var action = frame.TryGetValue("a", out var aObj) ? aObj as string : null;
            if (!TryGetLong(frame, "id", out long fid))
                return (null, "missing id");

            return action switch
            {
                "start" => OnStart(fid, frame),
                "data" => OnData(fid, frame),
                "end" => OnEnd(fid),
                "cancel" => OnCancel(fid),
                _ => (null, $"unknown file action: {action}")
            };
        }
    }

    public void AbortAll()
    {
        lock (_lock)
        {
            foreach (var fid in _sessions.Keys.ToList())
                Discard(fid);
        }
    }

    private (Dictionary<string, object?>?, string?) OnStart(long fid, Dictionary<string, object?> frame)
    {
        if (_sessions.Count > 0)
            return (null, "another file transfer is active");

        var rawName = frame.TryGetValue("name", out var nObj) ? nObj as string : null;
        if (string.IsNullOrWhiteSpace(rawName) || !TryGetLong(frame, "size", out long size))
            return (null, "missing name or size");

        var name = Path.GetFileName(rawName.Trim());
        if (string.IsNullOrEmpty(name) || name is "." or "..")
            return (null, "invalid filename");

        Directory.CreateDirectory(_destDir);
        var finalPath = AllocatePath(_destDir, name);
        var partPath = finalPath + ".part";
        var fs = new FileStream(partPath, FileMode.Create, FileAccess.Write, FileShare.None, 65536);

        _sessions[fid] = new Session
        {
            Name = name,
            Size = size,
            FinalPath = finalPath,
            PartPath = partPath,
            Stream = fs
        };
        return (null, null);
    }

    private (Dictionary<string, object?>?, string?) OnData(long fid, Dictionary<string, object?> frame)
    {
        if (!_sessions.TryGetValue(fid, out var sess))
            return (null, $"no active session for id={fid}");
        if (!frame.TryGetValue("chunk", out var cObj) || cObj is not byte[] chunk || !TryGetLong(frame, "n", out long n))
            return (null, "invalid data frame");

        sess.Stream.Write(chunk, 0, chunk.Length);
        sess.Received += chunk.Length;
        return (new Dictionary<string, object?>
        {
            ["type"] = "ack",
            ["ref"] = "file",
            ["id"] = fid,
            ["a"] = "data",
            ["n"] = n,
            ["received"] = sess.Received
        }, null);
    }

    private (Dictionary<string, object?>?, string?) OnEnd(long fid)
    {
        if (!_sessions.Remove(fid, out var sess))
            return (null, $"no active session for id={fid}");

        try
        {
            sess.Stream.Flush(flushToDisk: true);
            sess.Stream.Dispose();

            if (sess.Received != sess.Size)
            {
                TryDelete(sess.PartPath);
                return (null, $"incomplete file: {sess.Received}/{sess.Size}");
            }

            var finalPath = File.Exists(sess.FinalPath) ? AllocatePath(_destDir, sess.Name) : sess.FinalPath;
            File.Move(sess.PartPath, finalPath);
            _onDone?.Invoke(finalPath, sess.Name, sess.Received);

            return (new Dictionary<string, object?>
            {
                ["type"] = "ack",
                ["ref"] = "file",
                ["id"] = fid,
                ["a"] = "end",
                ["received"] = sess.Received
            }, null);
        }
        catch (Exception ex)
        {
            TryDelete(sess.PartPath);
            return (null, ex.Message);
        }
    }

    private (Dictionary<string, object?>?, string?) OnCancel(long fid)
    {
        Discard(fid);
        return (new Dictionary<string, object?>
        {
            ["type"] = "ack",
            ["ref"] = "file",
            ["id"] = fid,
            ["a"] = "cancel"
        }, null);
    }

    private void Discard(long fid)
    {
        if (_sessions.Remove(fid, out var sess))
        {
            try { sess.Stream.Dispose(); } catch { }
            TryDelete(sess.PartPath);
        }
    }

    private static string AllocatePath(string dir, string name)
    {
        var candidate = Path.Combine(dir, name);
        if (!File.Exists(candidate)) return candidate;

        var m = SeqRegex.Match(name);
        string baseName, ext;
        if (m.Success)
        {
            baseName = m.Groups[1].Value;
            ext = m.Groups[3].Value;
        }
        else
        {
            baseName = Path.GetFileNameWithoutExtension(name);
            ext = Path.GetExtension(name);
        }

        int maxSeq = 0;
        foreach (var file in Directory.EnumerateFiles(dir))
        {
            var fn = Path.GetFileName(file);
            var m2 = SeqRegex.Match(fn);
            if (m2.Success && m2.Groups[1].Value == baseName && m2.Groups[3].Value == ext &&
                int.TryParse(m2.Groups[2].Value, out int seq))
            {
                if (seq > maxSeq) maxSeq = seq;
            }
        }
        return Path.Combine(dir, $"{baseName}({maxSeq + 1}){ext}");
    }

    private static void TryDelete(string path)
    {
        try { if (File.Exists(path)) File.Delete(path); } catch { }
    }

    internal static bool TryGetLong(Dictionary<string, object?> map, string key, out long val)
    {
        if (map.TryGetValue(key, out var o))
        {
            if (o is long l) { val = l; return true; }
            if (o is int i) { val = i; return true; }
        }
        val = 0;
        return false;
    }
}

public sealed class PhotoReceiver
{
    private sealed class Session
    {
        public string? Name { get; init; }
        public required long Size { get; init; }
        public long Received { get; set; }
        public required MemoryStream Buffer { get; init; }
    }

    private readonly Action<byte[], string, long>? _onDone;
    private readonly Dictionary<long, Session> _sessions = new();
    private readonly object _lock = new();

    public PhotoReceiver(Action<byte[], string, long>? onDone = null)
    {
        _onDone = onDone;
    }

    public (Dictionary<string, object?>? Ack, string? Error) Handle(Dictionary<string, object?> frame)
    {
        lock (_lock)
        {
            var action = frame.TryGetValue("a", out var aObj) ? aObj as string : null;
            if (!FileReceiver.TryGetLong(frame, "id", out long fid))
                return (null, "missing id");

            return action switch
            {
                "start" => OnStart(fid, frame),
                "data" => OnData(fid, frame),
                "end" => OnEnd(fid),
                "cancel" => OnCancel(fid),
                _ => (null, $"unknown photo action: {action}")
            };
        }
    }

    public void AbortAll()
    {
        lock (_lock)
        {
            foreach (var sess in _sessions.Values) sess.Buffer.Dispose();
            _sessions.Clear();
        }
    }

    private (Dictionary<string, object?>?, string?) OnStart(long fid, Dictionary<string, object?> frame)
    {
        if (_sessions.Count > 0) return (null, "another photo transfer is active");
        if (!FileReceiver.TryGetLong(frame, "size", out long size)) return (null, "missing size");
        var name = frame.TryGetValue("name", out var n) ? n as string : null;

        _sessions[fid] = new Session
        {
            Name = name,
            Size = size,
            Buffer = new MemoryStream((int)Math.Min(size, 64 * 1024 * 1024))
        };
        return (null, null);
    }

    private (Dictionary<string, object?>?, string?) OnData(long fid, Dictionary<string, object?> frame)
    {
        if (!_sessions.TryGetValue(fid, out var sess)) return (null, $"no active session for id={fid}");
        if (!frame.TryGetValue("chunk", out var cObj) || cObj is not byte[] chunk || !FileReceiver.TryGetLong(frame, "n", out long n))
            return (null, "invalid photo data frame");

        if (sess.Received + chunk.Length > sess.Size)
        {
            sess.Buffer.Dispose();
            _sessions.Remove(fid);
            return (null, "photo size exceeded");
        }
        sess.Buffer.Write(chunk, 0, chunk.Length);
        sess.Received += chunk.Length;

        return (new Dictionary<string, object?>
        {
            ["type"] = "ack",
            ["ref"] = "photo",
            ["id"] = fid,
            ["a"] = "data",
            ["n"] = n,
            ["received"] = sess.Received
        }, null);
    }

    private (Dictionary<string, object?>?, string?) OnEnd(long fid)
    {
        if (!_sessions.Remove(fid, out var sess)) return (null, $"no active session for id={fid}");
        using (sess.Buffer)
        {
            if (sess.Received != sess.Size) return (null, $"incomplete photo: {sess.Received}/{sess.Size}");
            var bytes = sess.Buffer.ToArray();
            _onDone?.Invoke(bytes, sess.Name ?? "photo.png", sess.Received);
            return (new Dictionary<string, object?>
            {
                ["type"] = "ack",
                ["ref"] = "photo",
                ["id"] = fid,
                ["a"] = "end",
                ["received"] = sess.Received
            }, null);
        }
    }

    private (Dictionary<string, object?>?, string?) OnCancel(long fid)
    {
        if (_sessions.Remove(fid, out var sess)) sess.Buffer.Dispose();
        return (new Dictionary<string, object?>
        {
            ["type"] = "ack",
            ["ref"] = "photo",
            ["id"] = fid,
            ["a"] = "cancel"
        }, null);
    }
}
