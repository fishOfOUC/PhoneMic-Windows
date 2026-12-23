using System.Text;

namespace PhoneMic.Desktop.Protocol;

/// <summary>
/// 零依赖纯 C# QR Code 编码器（ISO/IEC 18004 Byte Mode，ECC Level L，支持 Version 1~10，最大 271 字节）。
/// 足够覆盖局域网地址、Cloudflare 隧道及 url_fragment 含公钥长链接。
/// </summary>
public static class QrEncoder
{
    private record VersionSpec(int Version, int TotalCodewords, int EcPerBlock, int Group1Blocks, int Group1Data, int Group2Blocks, int Group2Data, int[] Alignment);

    // ISO/IEC 18004 Table 9 — ECC Level L (Versions 1..10)
    private static readonly VersionSpec[] Specs =
    [
        new(1,  26,  7,  1, 19, 0, 0, []),
        new(2,  44, 10,  1, 34, 0, 0, [6, 18]),
        new(3,  70, 15,  1, 55, 0, 0, [6, 22]),
        new(4, 100, 20,  1, 80, 0, 0, [6, 26]),
        new(5, 134, 26,  1, 108, 0, 0, [6, 30]),
        new(6, 172, 18,  2, 68, 0, 0, [6, 34]),
        new(7, 196, 20,  2, 78, 0, 0, [6, 22, 38]),
        new(8, 242, 24,  2, 97, 0, 0, [6, 24, 42]),
        new(9, 292, 30,  2, 116, 0, 0, [6, 26, 46]),
        new(10, 346, 18, 2, 68, 2, 69, [6, 28, 50]),
    ];

    public static bool[,] Encode(string text)
    {
        var data = Encoding.UTF8.GetBytes(text);
        VersionSpec? spec = null;
        foreach (var s in Specs)
        {
            int capacityBytes = s.Group1Blocks * s.Group1Data + s.Group2Blocks * s.Group2Data;
            int headerBits = 4 + (s.Version < 10 ? 8 : 16);
            if (headerBits + data.Length * 8 <= capacityBytes * 8)
            {
                spec = s;
                break;
            }
        }
        spec ??= Specs[^1];

        int totalDataBytes = spec.Group1Blocks * spec.Group1Data + spec.Group2Blocks * spec.Group2Data;
        var bits = new List<bool>(totalDataBytes * 8);

        // Byte mode indicator (0100)
        AppendBits(bits, 0b0100, 4);
        AppendBits(bits, data.Length, spec.Version < 10 ? 8 : 16);
        foreach (var b in data)
            AppendBits(bits, b, 8);

        int maxBits = totalDataBytes * 8;
        int termLen = Math.Min(4, maxBits - bits.Count);
        AppendBits(bits, 0, termLen);
        while (bits.Count % 8 != 0) bits.Add(false);

        int padIdx = 0;
        while (bits.Count < maxBits)
        {
            AppendBits(bits, (padIdx++ & 1) == 0 ? 0xEC : 0x11, 8);
        }

        var dataCodewords = new byte[totalDataBytes];
        for (int i = 0; i < totalDataBytes; i++)
        {
            int v = 0;
            for (int b = 0; b < 8; b++)
                v = (v << 1) | (bits[i * 8 + b] ? 1 : 0);
            dataCodewords[i] = (byte)v;
        }

        var finalCodewords = AddEcAndInterleave(dataCodewords, spec);
        int size = spec.Version * 4 + 17;
        var modules = new bool[size, size];
        var isFunction = new bool[size, size];

        DrawFunctionPatterns(modules, isFunction, spec);
        DrawCodewords(modules, isFunction, finalCodewords);

        // Choose best mask (0..7)
        int bestMask = 0;
        int bestPenalty = int.MaxValue;
        bool[,]? bestModules = null;

        for (int mask = 0; mask < 8; mask++)
        {
            var candidate = (bool[,])modules.Clone();
            ApplyMask(candidate, isFunction, mask);
            DrawFormatBits(candidate, isFunction, mask);
            int penalty = ComputePenalty(candidate);
            if (penalty < bestPenalty)
            {
                bestPenalty = penalty;
                bestMask = mask;
                bestModules = candidate;
            }
        }

        _ = bestMask;
        return bestModules!;
    }

    private static void AppendBits(List<bool> bits, int val, int count)
    {
        for (int i = count - 1; i >= 0; i--)
            bits.Add(((val >> i) & 1) != 0);
    }

    private static byte[] AddEcAndInterleave(byte[] data, VersionSpec spec)
    {
        var dataBlocks = new List<byte[]>();
        var ecBlocks = new List<byte[]>();
        var divisor = RsComputeDivisor(spec.EcPerBlock);

        int pos = 0;
        for (int i = 0; i < spec.Group1Blocks; i++)
        {
            var blk = data.AsSpan(pos, spec.Group1Data).ToArray();
            pos += spec.Group1Data;
            dataBlocks.Add(blk);
            ecBlocks.Add(RsComputeRemainder(blk, divisor));
        }
        for (int i = 0; i < spec.Group2Blocks; i++)
        {
            var blk = data.AsSpan(pos, spec.Group2Data).ToArray();
            pos += spec.Group2Data;
            dataBlocks.Add(blk);
            ecBlocks.Add(RsComputeRemainder(blk, divisor));
        }

        var result = new List<byte>(spec.TotalCodewords);
        int maxDataLen = Math.Max(spec.Group1Data, spec.Group2Data);
        for (int i = 0; i < maxDataLen; i++)
        {
            foreach (var blk in dataBlocks)
                if (i < blk.Length) result.Add(blk[i]);
        }
        for (int i = 0; i < spec.EcPerBlock; i++)
        {
            foreach (var ec in ecBlocks)
                result.Add(ec[i]);
        }
        return result.ToArray();
    }

    private static byte[] RsComputeDivisor(int degree)
    {
        var result = new byte[degree];
        result[^1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++)
        {
            for (int j = 0; j < result.Length; j++)
            {
                result[j] = RsMultiply(result[j], (byte)root);
                if (j + 1 < result.Length)
                    result[j] ^= result[j + 1];
            }
            root = RsMultiply((byte)root, 0x02);
        }
        return result;
    }

    private static byte[] RsComputeRemainder(byte[] data, byte[] divisor)
    {
        var result = new byte[divisor.Length];
        foreach (var b in data)
        {
            byte factor = (byte)(b ^ result[0]);
            Array.Copy(result, 1, result, 0, result.Length - 1);
            result[^1] = 0;
            for (int i = 0; i < result.Length; i++)
                result[i] ^= RsMultiply(divisor[i], factor);
        }
        return result;
    }

    private static byte RsMultiply(byte x, byte y)
    {
        int z = 0;
        for (int i = 7; i >= 0; i--)
        {
            z = (z << 1) ^ ((z >> 7) * 0x11D);
            z ^= ((y >> i) & 1) * x;
        }
        return (byte)z;
    }

    private static void DrawFunctionPatterns(bool[,] m, bool[,] fn, VersionSpec spec)
    {
        int size = m.GetLength(0);

        // Timing patterns
        for (int i = 0; i < size; i++)
        {
            SetFn(m, fn, 6, i, i % 2 == 0);
            SetFn(m, fn, i, 6, i % 2 == 0);
        }

        // Finder patterns + separators
        DrawFinder(m, fn, 3, 3);
        DrawFinder(m, fn, size - 4, 3);
        DrawFinder(m, fn, 3, size - 4);

        // Alignment patterns
        var align = spec.Alignment;
        for (int i = 0; i < align.Length; i++)
        {
            for (int j = 0; j < align.Length; j++)
            {
                if ((i == 0 && j == 0) || (i == 0 && j == align.Length - 1) || (i == align.Length - 1 && j == 0))
                    continue;
                DrawAlignment(m, fn, align[i], align[j]);
            }
        }

        // Reserve format info areas
        DrawFormatBits(m, fn, 0);

        // Version info (Version >= 7)
        if (spec.Version >= 7)
            DrawVersionBits(m, fn, spec.Version);
    }

    private static void SetFn(bool[,] m, bool[,] fn, int x, int y, bool dark)
    {
        int size = m.GetLength(0);
        if (x < 0 || y < 0 || x >= size || y >= size) return;
        m[y, x] = dark;
        fn[y, x] = true;
    }

    private static void DrawFinder(bool[,] m, bool[,] fn, int cx, int cy)
    {
        for (int dy = -4; dy <= 4; dy++)
        {
            for (int dx = -4; dx <= 4; dx++)
            {
                int dist = Math.Max(Math.Abs(dx), Math.Abs(dy));
                bool dark = dist != 2 && dist != 4;
                SetFn(m, fn, cx + dx, cy + dy, dark);
            }
        }
    }

    private static void DrawAlignment(bool[,] m, bool[,] fn, int cx, int cy)
    {
        for (int dy = -2; dy <= 2; dy++)
            for (int dx = -2; dx <= 2; dx++)
                SetFn(m, fn, cx + dx, cy + dy, Math.Max(Math.Abs(dx), Math.Abs(dy)) != 1);
    }

    private static void DrawFormatBits(bool[,] m, bool[,] fn, int mask)
    {
        int size = m.GetLength(0);
        // ECC Level L = 01
        int data = (0b01 << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++)
            rem = (rem << 1) ^ ((rem >> 9) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412;

        for (int i = 0; i <= 5; i++) SetFn(m, fn, 8, i, ((bits >> i) & 1) != 0);
        SetFn(m, fn, 8, 7, ((bits >> 6) & 1) != 0);
        SetFn(m, fn, 8, 8, ((bits >> 7) & 1) != 0);
        SetFn(m, fn, 7, 8, ((bits >> 8) & 1) != 0);
        for (int i = 9; i < 15; i++) SetFn(m, fn, 14 - i, 8, ((bits >> i) & 1) != 0);

        for (int i = 0; i < 8; i++) SetFn(m, fn, size - 1 - i, 8, ((bits >> i) & 1) != 0);
        for (int i = 8; i < 15; i++) SetFn(m, fn, 8, size - 15 + i, ((bits >> i) & 1) != 0);
        SetFn(m, fn, 8, size - 8, true); // Dark module
    }

    private static void DrawVersionBits(bool[,] m, bool[,] fn, int version)
    {
        int size = m.GetLength(0);
        int rem = version;
        for (int i = 0; i < 12; i++)
            rem = (rem << 1) ^ ((rem >> 11) * 0x1F25);
        int bits = (version << 12) | rem;

        for (int i = 0; i < 18; i++)
        {
            bool dark = ((bits >> i) & 1) != 0;
            int a = size - 11 + i % 3;
            int b = i / 3;
            SetFn(m, fn, a, b, dark);
            SetFn(m, fn, b, a, dark);
        }
    }

    private static void DrawCodewords(bool[,] m, bool[,] fn, byte[] data)
    {
        int size = m.GetLength(0);
        int bitIdx = 0;
        for (int right = size - 1; right >= 1; right -= 2)
        {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++)
            {
                for (int j = 0; j < 2; j++)
                {
                    int x = right - j;
                    bool upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!fn[y, x] && bitIdx < data.Length * 8)
                    {
                        m[y, x] = ((data[bitIdx >> 3] >> (7 - (bitIdx & 7))) & 1) != 0;
                        bitIdx++;
                    }
                }
            }
        }
    }

    private static void ApplyMask(bool[,] m, bool[,] fn, int mask)
    {
        int size = m.GetLength(0);
        for (int y = 0; y < size; y++)
        {
            for (int x = 0; x < size; x++)
            {
                if (fn[y, x]) continue;
                bool invert = mask switch
                {
                    0 => (x + y) % 2 == 0,
                    1 => y % 2 == 0,
                    2 => x % 3 == 0,
                    3 => (x + y) % 3 == 0,
                    4 => (x / 3 + y / 2) % 2 == 0,
                    5 => (x * y) % 2 + (x * y) % 3 == 0,
                    6 => ((x * y) % 2 + (x * y) % 3) % 2 == 0,
                    7 => ((x + y) % 2 + (x * y) % 3) % 2 == 0,
                    _ => false
                };
                if (invert) m[y, x] = !m[y, x];
            }
        }
    }

    private static int ComputePenalty(bool[,] m)
    {
        int size = m.GetLength(0);
        int penalty = 0;

        // Adjacent modules in row/col
        for (int y = 0; y < size; y++)
        {
            int runLen = 1;
            for (int x = 1; x < size; x++)
            {
                if (m[y, x] == m[y, x - 1])
                {
                    runLen++;
                    if (runLen == 5) penalty += 3;
                    else if (runLen > 5) penalty += 1;
                }
                else runLen = 1;
            }
        }
        for (int x = 0; x < size; x++)
        {
            int runLen = 1;
            for (int y = 1; y < size; y++)
            {
                if (m[y, x] == m[y - 1, x])
                {
                    runLen++;
                    if (runLen == 5) penalty += 3;
                    else if (runLen > 5) penalty += 1;
                }
                else runLen = 1;
            }
        }

        // 2x2 blocks
        for (int y = 0; y < size - 1; y++)
            for (int x = 0; x < size - 1; x++)
                if (m[y, x] == m[y, x + 1] && m[y, x] == m[y + 1, x] && m[y, x] == m[y + 1, x + 1])
                    penalty += 3;

        return penalty;
    }
}
