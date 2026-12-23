using System.Buffers.Binary;
using System.Security.Cryptography;

namespace PhoneMic.Desktop.Crypto;

/// <summary>
/// 纯 C# NaCl / libsodium 密码学原语（零原生 DLL 依赖，与 PyNaCl 及 Android 端字节级互通）：
/// X25519、BLAKE2b、Poly1305、HSalsa20/XSalsa20-Poly1305 (SecretBox / SealedBox)、
/// HChaCha20/XChaCha20-Poly1305-IETF (AEAD)。
/// </summary>
public static class NaClPrimitives
{
    public const int KeyBytes = 32;
    public const int NonceBytes = 24;
    public const int MacBytes = 16;
    public const int SealOverhead = KeyBytes + MacBytes; // 48

    private static readonly byte[] Sigma = "expand 32-byte k"u8.ToArray();
    private static readonly byte[] Zero16 = new byte[16];

    public static byte[] RandomBytes(int length)
    {
        var buf = new byte[length];
        RandomNumberGenerator.Fill(buf);
        return buf;
    }

    public static (byte[] PublicKey, byte[] PrivateKey) GenerateKeyPair()
    {
        var sk = RandomBytes(KeyBytes);
        var pk = X25519Base(sk);
        return (pk, sk);
    }

    public static bool ConstantTimeEquals(ReadOnlySpan<byte> a, ReadOnlySpan<byte> b)
        => CryptographicOperations.FixedTimeEquals(a, b);

    public static string ToBase64Url(byte[] data)
        => Convert.ToBase64String(data).Replace('+', '-').Replace('/', '_').TrimEnd('=');

    public static byte[] FromBase64Url(string text)
    {
        var s = text.Replace('-', '+').Replace('_', '/');
        var mod = s.Length % 4;
        if (mod == 2) s += "==";
        else if (mod == 3) s += "=";
        return Convert.FromBase64String(s);
    }

    // ==================== X25519 (Curve25519) ====================

    public static byte[] X25519Base(byte[] scalar)
    {
        var basePoint = new byte[32];
        basePoint[0] = 9;
        return X25519(scalar, basePoint);
    }

    public static byte[] X25519(byte[] scalar, byte[] point)
    {
        if (scalar.Length != 32 || point.Length != 32)
            throw new ArgumentException("X25519 requires 32-byte scalar and point");

        var z = (byte[])scalar.Clone();
        z[0] &= 248;
        z[31] = (byte)((z[31] & 127) | 64);

        var x = new long[16];
        var a = new long[16];
        var b = new long[16];
        var c = new long[16];
        var d = new long[16];
        var e = new long[16];
        var f = new long[16];

        Unpack25519(x, point);
        Array.Copy(x, b, 16);
        a[0] = 1;
        d[0] = 1;

        for (int i = 254; i >= 0; i--)
        {
            long bit = (z[i >> 3] >> (i & 7)) & 1;
            Sel25519(a, b, bit);
            Sel25519(c, d, bit);
            FeAdd(e, a, c);
            FeSub(a, a, c);
            FeAdd(c, b, d);
            FeSub(b, b, d);
            FeSq(d, e);
            FeSq(f, a);
            FeMul(a, c, a);
            FeMul(c, b, e);
            FeAdd(e, a, c);
            FeSub(a, a, c);
            FeSq(b, a);
            FeSub(c, d, f);
            FeMul(a, c, _121665);
            FeAdd(a, a, d);
            FeMul(c, c, a);
            FeMul(a, d, f);
            FeMul(d, b, x);
            FeSq(b, e);
            Sel25519(a, b, bit);
            Sel25519(c, d, bit);
        }

        Inv25519(c, c);
        FeMul(a, a, c);
        var outBytes = new byte[32];
        Pack25519(outBytes, a);
        return outBytes;
    }

    private static readonly long[] _121665 = [0xDB41, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];

    private static void Unpack25519(long[] o, byte[] n)
    {
        for (int i = 0; i < 16; i++)
            o[i] = (n[2 * i] & 0xffL) + ((n[2 * i + 1] & 0xffL) << 8);
        o[15] &= 0x7fff;
    }

    private static void Car25519(long[] o)
    {
        for (int i = 0; i < 16; i++)
        {
            o[i] += 1L << 16;
            long c = o[i] >> 16;
            o[(i + 1) & 15] += (c - 1) * (i == 15 ? 38L : 1L);
            o[i] -= c << 16;
        }
    }

    private static void Sel25519(long[] p, long[] q, long b)
    {
        long c = ~(b - 1);
        for (int i = 0; i < 16; i++)
        {
            long t = c & (p[i] ^ q[i]);
            p[i] ^= t;
            q[i] ^= t;
        }
    }

    private static void Pack25519(byte[] o, long[] n)
    {
        var m = new long[16];
        var t = new long[16];
        Array.Copy(n, t, 16);
        Car25519(t);
        Car25519(t);
        Car25519(t);
        for (int j = 0; j < 2; j++)
        {
            m[0] = t[0] - 0xffed;
            for (int i = 1; i < 15; i++)
            {
                m[i] = t[i] - 0xffff - ((m[i - 1] >> 16) & 1);
                m[i - 1] &= 0xffff;
            }
            m[15] = t[15] - 0x7fff - ((m[14] >> 16) & 1);
            long b = (m[15] >> 16) & 1;
            m[14] &= 0xffff;
            Sel25519(t, m, 1 - b);
        }
        for (int i = 0; i < 16; i++)
        {
            o[2 * i] = (byte)(t[i] & 0xff);
            o[2 * i + 1] = (byte)((t[i] >> 8) & 0xff);
        }
    }

    private static void FeAdd(long[] o, long[] a, long[] b)
    {
        for (int i = 0; i < 16; i++) o[i] = a[i] + b[i];
    }

    private static void FeSub(long[] o, long[] a, long[] b)
    {
        for (int i = 0; i < 16; i++) o[i] = a[i] - b[i];
    }

    private static void FeMul(long[] o, long[] a, long[] b)
    {
        var t = new long[31];
        for (int i = 0; i < 16; i++)
            for (int j = 0; j < 16; j++)
                t[i + j] += a[i] * b[j];
        for (int i = 0; i < 15; i++)
            t[i] += 38 * t[i + 16];
        Array.Copy(t, o, 16);
        Car25519(o);
        Car25519(o);
    }

    private static void FeSq(long[] o, long[] a) => FeMul(o, a, a);

    private static void Inv25519(long[] o, long[] i)
    {
        var c = new long[16];
        Array.Copy(i, c, 16);
        for (int a = 253; a >= 0; a--)
        {
            FeSq(c, c);
            if (a != 2 && a != 4) FeMul(c, c, i);
        }
        Array.Copy(c, o, 16);
    }

    // ==================== BLAKE2b (RFC 7693) ====================

    private static readonly ulong[] Blake2bIv =
    [
        0x6a09e667f3bcc908UL, 0xbb67ae8584caa73bUL,
        0x3c6ef372fe94f82bUL, 0xa54ff53a5f1d36f1UL,
        0x510e527fade682d1UL, 0x9b05688c2b3e6c1fUL,
        0x1f83d9abfb41bd6bUL, 0x5be0cd19137e2179UL
    ];

    private static readonly int[,] Blake2bSigma =
    {
        { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15 },
        { 14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3 },
        { 11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4 },
        { 7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8 },
        { 9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13 },
        { 2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9 },
        { 12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11 },
        { 13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10 },
        { 6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5 },
        { 10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0 }
    };

    public static byte[] Blake2b(ReadOnlySpan<byte> input, int digestSize = 32)
    {
        if (digestSize is < 1 or > 64)
            throw new ArgumentOutOfRangeException(nameof(digestSize));

        var h = (ulong[])Blake2bIv.Clone();
        h[0] ^= 0x01010000UL ^ (ulong)digestSize;

        var block = new byte[128];
        int offset = 0;
        ulong t0 = 0;

        while (input.Length - offset > 128)
        {
            t0 += 128;
            Blake2bCompress(h, input.Slice(offset, 128), t0, false);
            offset += 128;
        }

        int rem = input.Length - offset;
        input.Slice(offset, rem).CopyTo(block);
        t0 += (ulong)rem;
        Blake2bCompress(h, block, t0, true);

        var result = new byte[digestSize];
        for (int i = 0; i < digestSize; i++)
            result[i] = (byte)(h[i >> 3] >> (8 * (i & 7)));
        return result;
    }

    private static ulong RotR64(ulong x, int n) => (x >> n) | (x << (64 - n));

    private static void Blake2bG(ulong[] v, int a, int b, int c, int d, ulong x, ulong y)
    {
        v[a] = v[a] + v[b] + x;
        v[d] = RotR64(v[d] ^ v[a], 32);
        v[c] = v[c] + v[d];
        v[b] = RotR64(v[b] ^ v[c], 24);
        v[a] = v[a] + v[b] + y;
        v[d] = RotR64(v[d] ^ v[a], 16);
        v[c] = v[c] + v[d];
        v[b] = RotR64(v[b] ^ v[c], 63);
    }

    private static void Blake2bCompress(ulong[] h, ReadOnlySpan<byte> block, ulong t0, bool isLast)
    {
        var m = new ulong[16];
        for (int i = 0; i < 16; i++)
            m[i] = BinaryPrimitives.ReadUInt64LittleEndian(block.Slice(i * 8, 8));

        var v = new ulong[16];
        Array.Copy(h, 0, v, 0, 8);
        Array.Copy(Blake2bIv, 0, v, 8, 8);
        v[12] ^= t0;
        if (isLast) v[14] = ~v[14];

        for (int r = 0; r < 12; r++)
        {
            int sr = r % 10;
            Blake2bG(v, 0, 4, 8, 12, m[Blake2bSigma[sr, 0]], m[Blake2bSigma[sr, 1]]);
            Blake2bG(v, 1, 5, 9, 13, m[Blake2bSigma[sr, 2]], m[Blake2bSigma[sr, 3]]);
            Blake2bG(v, 2, 6, 10, 14, m[Blake2bSigma[sr, 4]], m[Blake2bSigma[sr, 5]]);
            Blake2bG(v, 3, 7, 11, 15, m[Blake2bSigma[sr, 6]], m[Blake2bSigma[sr, 7]]);
            Blake2bG(v, 0, 5, 10, 15, m[Blake2bSigma[sr, 8]], m[Blake2bSigma[sr, 9]]);
            Blake2bG(v, 1, 6, 11, 12, m[Blake2bSigma[sr, 10]], m[Blake2bSigma[sr, 11]]);
            Blake2bG(v, 2, 7, 8, 13, m[Blake2bSigma[sr, 12]], m[Blake2bSigma[sr, 13]]);
            Blake2bG(v, 3, 4, 9, 14, m[Blake2bSigma[sr, 14]], m[Blake2bSigma[sr, 15]]);
        }

        for (int i = 0; i < 8; i++)
            h[i] ^= v[i] ^ v[i + 8];
    }

    // ==================== Poly1305 ====================

    private static byte[] Poly1305Mac(ReadOnlySpan<byte> msg, ReadOnlySpan<byte> key32)
    {
        uint r0 = BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(0, 4)) & 0x3ffffff;
        uint r1 = (BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(3, 4)) >> 2) & 0x3ffff03;
        uint r2 = (BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(6, 4)) >> 4) & 0x3ffc0ff;
        uint r3 = (BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(9, 4)) >> 6) & 0x3f03fff;
        uint r4 = (BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(12, 4)) >> 8) & 0x00fffff;

        ulong s1 = r1 * 5UL;
        ulong s2 = r2 * 5UL;
        ulong s3 = r3 * 5UL;
        ulong s4 = r4 * 5UL;

        ulong h0 = 0, h1 = 0, h2 = 0, h3 = 0, h4 = 0;

        int pos = 0;
        Span<byte> block = stackalloc byte[16];
        while (pos < msg.Length)
        {
            int take = Math.Min(16, msg.Length - pos);
            uint hibit;
            if (take == 16)
            {
                msg.Slice(pos, 16).CopyTo(block);
                hibit = 1u << 24;
            }
            else
            {
                block.Clear();
                msg.Slice(pos, take).CopyTo(block);
                block[take] = 1;
                hibit = 0;
            }

            h0 += BinaryPrimitives.ReadUInt32LittleEndian(block.Slice(0, 4)) & 0x3ffffff;
            h1 += (BinaryPrimitives.ReadUInt32LittleEndian(block.Slice(3, 4)) >> 2) & 0x3ffffff;
            h2 += (BinaryPrimitives.ReadUInt32LittleEndian(block.Slice(6, 4)) >> 4) & 0x3ffffff;
            h3 += (BinaryPrimitives.ReadUInt32LittleEndian(block.Slice(9, 4)) >> 6) & 0x3ffffff;
            h4 += (BinaryPrimitives.ReadUInt32LittleEndian(block.Slice(12, 4)) >> 8) | hibit;

            ulong d0 = h0 * r0 + h1 * s4 + h2 * s3 + h3 * s2 + h4 * s1;
            ulong d1 = h0 * r1 + h1 * r0 + h2 * s4 + h3 * s3 + h4 * s2;
            ulong d2 = h0 * r2 + h1 * r1 + h2 * r0 + h3 * s4 + h4 * s3;
            ulong d3 = h0 * r3 + h1 * r2 + h2 * r1 + h3 * r0 + h4 * s4;
            ulong d4 = h0 * r4 + h1 * r3 + h2 * r2 + h3 * r1 + h4 * r0;

            ulong c = d0 >> 26; h0 = d0 & 0x3ffffff;
            d1 += c; c = d1 >> 26; h1 = d1 & 0x3ffffff;
            d2 += c; c = d2 >> 26; h2 = d2 & 0x3ffffff;
            d3 += c; c = d3 >> 26; h3 = d3 & 0x3ffffff;
            d4 += c; c = d4 >> 26; h4 = d4 & 0x3ffffff;
            h0 += c * 5; c = h0 >> 26; h0 &= 0x3ffffff;
            h1 += c;

            pos += take;
        }

        ulong cc = h1 >> 26; h1 &= 0x3ffffff;
        h2 += cc; cc = h2 >> 26; h2 &= 0x3ffffff;
        h3 += cc; cc = h3 >> 26; h3 &= 0x3ffffff;
        h4 += cc; cc = h4 >> 26; h4 &= 0x3ffffff;
        h0 += cc * 5; cc = h0 >> 26; h0 &= 0x3ffffff;
        h1 += cc;

        ulong g0 = h0 + 5; cc = g0 >> 26; g0 &= 0x3ffffff;
        ulong g1 = h1 + cc; cc = g1 >> 26; g1 &= 0x3ffffff;
        ulong g2 = h2 + cc; cc = g2 >> 26; g2 &= 0x3ffffff;
        ulong g3 = h3 + cc; cc = g3 >> 26; g3 &= 0x3ffffff;
        ulong g4 = h4 + cc - (1UL << 26);

        ulong mask = (g4 >> 63) - 1;
        g0 &= mask; g1 &= mask; g2 &= mask; g3 &= mask; g4 &= mask;
        mask = ~mask;
        h0 = (h0 & mask) | g0;
        h1 = (h1 & mask) | g1;
        h2 = (h2 & mask) | g2;
        h3 = (h3 & mask) | g3;
        h4 = (h4 & mask) | g4;

        ulong f0 = (h0 | (h1 << 26)) & 0xffffffffUL;
        ulong f1 = ((h1 >> 6) | (h2 << 20)) & 0xffffffffUL;
        ulong f2 = ((h2 >> 12) | (h3 << 14)) & 0xffffffffUL;
        ulong f3 = ((h3 >> 18) | (h4 << 8)) & 0xffffffffUL;

        f0 += BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(16, 4));
        f1 += (f0 >> 32) + BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(20, 4));
        f2 += (f1 >> 32) + BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(24, 4));
        f3 += (f2 >> 32) + BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(28, 4));

        var tag = new byte[16];
        BinaryPrimitives.WriteUInt32LittleEndian(tag.AsSpan(0, 4), (uint)f0);
        BinaryPrimitives.WriteUInt32LittleEndian(tag.AsSpan(4, 4), (uint)f1);
        BinaryPrimitives.WriteUInt32LittleEndian(tag.AsSpan(8, 4), (uint)f2);
        BinaryPrimitives.WriteUInt32LittleEndian(tag.AsSpan(12, 4), (uint)f3);
        return tag;
    }

    // ==================== Salsa20 / HSalsa20 / XSalsa20-Poly1305 ====================

    private static uint RotL32(uint x, int n) => (x << n) | (x >> (32 - n));

    private static void Salsa20Core(Span<byte> output, ReadOnlySpan<byte> input16, ReadOnlySpan<byte> key32, bool hsalsa)
    {
        Span<uint> x = stackalloc uint[16];
        Span<uint> j = stackalloc uint[16];

        j[0] = x[0] = BinaryPrimitives.ReadUInt32LittleEndian(Sigma.AsSpan(0, 4));
        j[1] = x[1] = BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(0, 4));
        j[2] = x[2] = BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(4, 4));
        j[3] = x[3] = BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(8, 4));
        j[4] = x[4] = BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(12, 4));
        j[5] = x[5] = BinaryPrimitives.ReadUInt32LittleEndian(Sigma.AsSpan(4, 4));
        j[6] = x[6] = BinaryPrimitives.ReadUInt32LittleEndian(input16.Slice(0, 4));
        j[7] = x[7] = BinaryPrimitives.ReadUInt32LittleEndian(input16.Slice(4, 4));
        j[8] = x[8] = BinaryPrimitives.ReadUInt32LittleEndian(input16.Slice(8, 4));
        j[9] = x[9] = BinaryPrimitives.ReadUInt32LittleEndian(input16.Slice(12, 4));
        j[10] = x[10] = BinaryPrimitives.ReadUInt32LittleEndian(Sigma.AsSpan(8, 4));
        j[11] = x[11] = BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(16, 4));
        j[12] = x[12] = BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(20, 4));
        j[13] = x[13] = BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(24, 4));
        j[14] = x[14] = BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(28, 4));
        j[15] = x[15] = BinaryPrimitives.ReadUInt32LittleEndian(Sigma.AsSpan(12, 4));

        for (int i = 0; i < 10; i++)
        {
            x[4] ^= RotL32(x[0] + x[12], 7); x[8] ^= RotL32(x[4] + x[0], 9);
            x[12] ^= RotL32(x[8] + x[4], 13); x[0] ^= RotL32(x[12] + x[8], 18);
            x[9] ^= RotL32(x[5] + x[1], 7); x[13] ^= RotL32(x[9] + x[5], 9);
            x[1] ^= RotL32(x[13] + x[9], 13); x[5] ^= RotL32(x[1] + x[13], 18);
            x[14] ^= RotL32(x[10] + x[6], 7); x[2] ^= RotL32(x[14] + x[10], 9);
            x[6] ^= RotL32(x[2] + x[14], 13); x[10] ^= RotL32(x[6] + x[2], 18);
            x[3] ^= RotL32(x[15] + x[11], 7); x[7] ^= RotL32(x[3] + x[15], 9);
            x[11] ^= RotL32(x[7] + x[3], 13); x[15] ^= RotL32(x[11] + x[7], 18);

            x[1] ^= RotL32(x[0] + x[3], 7); x[2] ^= RotL32(x[1] + x[0], 9);
            x[3] ^= RotL32(x[2] + x[1], 13); x[0] ^= RotL32(x[3] + x[2], 18);
            x[6] ^= RotL32(x[5] + x[4], 7); x[7] ^= RotL32(x[6] + x[5], 9);
            x[4] ^= RotL32(x[7] + x[6], 13); x[5] ^= RotL32(x[4] + x[7], 18);
            x[11] ^= RotL32(x[10] + x[9], 7); x[8] ^= RotL32(x[11] + x[10], 9);
            x[9] ^= RotL32(x[8] + x[11], 13); x[10] ^= RotL32(x[9] + x[8], 18);
            x[12] ^= RotL32(x[15] + x[14], 7); x[13] ^= RotL32(x[12] + x[15], 9);
            x[14] ^= RotL32(x[13] + x[12], 13); x[15] ^= RotL32(x[14] + x[13], 18);
        }

        if (hsalsa)
        {
            BinaryPrimitives.WriteUInt32LittleEndian(output.Slice(0, 4), x[0]);
            BinaryPrimitives.WriteUInt32LittleEndian(output.Slice(4, 4), x[5]);
            BinaryPrimitives.WriteUInt32LittleEndian(output.Slice(8, 4), x[10]);
            BinaryPrimitives.WriteUInt32LittleEndian(output.Slice(12, 4), x[15]);
            BinaryPrimitives.WriteUInt32LittleEndian(output.Slice(16, 4), x[6]);
            BinaryPrimitives.WriteUInt32LittleEndian(output.Slice(20, 4), x[7]);
            BinaryPrimitives.WriteUInt32LittleEndian(output.Slice(24, 4), x[8]);
            BinaryPrimitives.WriteUInt32LittleEndian(output.Slice(28, 4), x[9]);
        }
        else
        {
            for (int i = 0; i < 16; i++)
                BinaryPrimitives.WriteUInt32LittleEndian(output.Slice(i * 4, 4), x[i] + j[i]);
        }
    }

    private static byte[] HSalsa20(ReadOnlySpan<byte> key32, ReadOnlySpan<byte> nonce16)
    {
        var outKey = new byte[32];
        Salsa20Core(outKey, nonce16, key32, hsalsa: true);
        return outKey;
    }

    private static void XSalsa20Xor(Span<byte> output, ReadOnlySpan<byte> input, ReadOnlySpan<byte> nonce24, ReadOnlySpan<byte> key32)
    {
        var subkey = HSalsa20(key32, nonce24.Slice(0, 16));
        Span<byte> counter = stackalloc byte[16];
        nonce24.Slice(16, 8).CopyTo(counter);
        Span<byte> block = stackalloc byte[64];

        int pos = 0;
        while (pos < input.Length)
        {
            Salsa20Core(block, counter, subkey, hsalsa: false);
            int take = Math.Min(64, input.Length - pos);
            for (int i = 0; i < take; i++)
                output[pos + i] = (byte)(input[pos + i] ^ block[i]);
            pos += take;

            uint carry = 1;
            for (int i = 8; i < 16 && carry != 0; i++)
            {
                carry += counter[i];
                counter[i] = (byte)carry;
                carry >>= 8;
            }
        }
    }

    /// <summary>NaCl SecretBox 加密，返回 tag(16) || ciphertext（不含 nonce）。</summary>
    public static byte[] SecretBoxDetachedEncrypt(ReadOnlySpan<byte> plaintext, ReadOnlySpan<byte> nonce24, ReadOnlySpan<byte> key32)
    {
        var padded = new byte[32 + plaintext.Length];
        plaintext.CopyTo(padded.AsSpan(32));
        XSalsa20Xor(padded, padded, nonce24, key32);

        var tag = Poly1305Mac(padded.AsSpan(32), padded.AsSpan(0, 32));
        var outBuf = new byte[MacBytes + plaintext.Length];
        tag.CopyTo(outBuf, 0);
        Buffer.BlockCopy(padded, 32, outBuf, MacBytes, plaintext.Length);
        return outBuf;
    }

    /// <summary>NaCl SecretBox 解密，输入为 tag(16) || ciphertext（不含 nonce）。</summary>
    public static byte[] SecretBoxDetachedDecrypt(ReadOnlySpan<byte> tagAndCt, ReadOnlySpan<byte> nonce24, ReadOnlySpan<byte> key32)
    {
        if (tagAndCt.Length < MacBytes)
            throw new CryptographicException("SecretBox ciphertext too short");

        var tag = tagAndCt.Slice(0, MacBytes);
        var ct = tagAndCt.Slice(MacBytes);

        // Derive Poly1305 one-time key from first 32 bytes of XSalsa20 stream
        Span<byte> zero32 = stackalloc byte[32];
        Span<byte> otk = stackalloc byte[32];
        XSalsa20Xor(otk, zero32, nonce24, key32);

        var computed = Poly1305Mac(ct, otk);
        if (!ConstantTimeEquals(tag, computed))
            throw new CryptographicException("SecretBox authentication failed");

        var padded = new byte[32 + ct.Length];
        ct.CopyTo(padded.AsSpan(32));
        XSalsa20Xor(padded, padded, nonce24, key32);

        var pt = new byte[ct.Length];
        Buffer.BlockCopy(padded, 32, pt, 0, ct.Length);
        return pt;
    }

    /// <summary>libsodium crypto_box_seal: epk(32) || SecretBox(msg, BLAKE2b(epk||pk, 24), HSalsa20(X25519(esk, pk), 0^16))</summary>
    public static byte[] BoxSeal(ReadOnlySpan<byte> message, byte[] recipientPk)
    {
        if (recipientPk.Length != KeyBytes)
            throw new ArgumentException("Recipient public key must be 32 bytes");

        var (epk, esk) = GenerateKeyPair();
        var nonceInput = new byte[64];
        Buffer.BlockCopy(epk, 0, nonceInput, 0, 32);
        Buffer.BlockCopy(recipientPk, 0, nonceInput, 32, 32);
        var nonce = Blake2b(nonceInput, NonceBytes);

        var shared = X25519(esk, recipientPk);
        var symKey = HSalsa20(shared, Zero16);
        var boxed = SecretBoxDetachedEncrypt(message, nonce, symKey);

        var result = new byte[KeyBytes + boxed.Length];
        Buffer.BlockCopy(epk, 0, result, 0, KeyBytes);
        Buffer.BlockCopy(boxed, 0, result, KeyBytes, boxed.Length);
        return result;
    }

    /// <summary>libsodium crypto_box_seal_open</summary>
    public static byte[] BoxSealOpen(ReadOnlySpan<byte> sealedBox, byte[] recipientPk, byte[] recipientSk)
    {
        if (sealedBox.Length < SealOverhead)
            throw new CryptographicException("SealedBox too short");

        var epk = sealedBox.Slice(0, KeyBytes).ToArray();
        var nonceInput = new byte[64];
        Buffer.BlockCopy(epk, 0, nonceInput, 0, 32);
        Buffer.BlockCopy(recipientPk, 0, nonceInput, 32, 32);
        var nonce = Blake2b(nonceInput, NonceBytes);

        var shared = X25519(recipientSk, epk);
        var symKey = HSalsa20(shared, Zero16);
        return SecretBoxDetachedDecrypt(sealedBox.Slice(KeyBytes), nonce, symKey);
    }

    // ==================== HChaCha20 / XChaCha20-Poly1305-IETF ====================

    private static void ChaChaQuarterRound(Span<uint> x, int a, int b, int c, int d)
    {
        x[a] += x[b]; x[d] = RotL32(x[d] ^ x[a], 16);
        x[c] += x[d]; x[b] = RotL32(x[b] ^ x[c], 12);
        x[a] += x[b]; x[d] = RotL32(x[d] ^ x[a], 8);
        x[c] += x[d]; x[b] = RotL32(x[b] ^ x[c], 7);
    }

    private static byte[] HChaCha20(ReadOnlySpan<byte> key32, ReadOnlySpan<byte> nonce16)
    {
        Span<uint> x = stackalloc uint[16];
        x[0] = 0x61707865; x[1] = 0x3320646e; x[2] = 0x79622d32; x[3] = 0x6b206574;
        for (int i = 0; i < 8; i++)
            x[4 + i] = BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(i * 4, 4));
        for (int i = 0; i < 4; i++)
            x[12 + i] = BinaryPrimitives.ReadUInt32LittleEndian(nonce16.Slice(i * 4, 4));

        for (int i = 0; i < 10; i++)
        {
            ChaChaQuarterRound(x, 0, 4, 8, 12);
            ChaChaQuarterRound(x, 1, 5, 9, 13);
            ChaChaQuarterRound(x, 2, 6, 10, 14);
            ChaChaQuarterRound(x, 3, 7, 11, 15);
            ChaChaQuarterRound(x, 0, 5, 10, 15);
            ChaChaQuarterRound(x, 1, 6, 11, 12);
            ChaChaQuarterRound(x, 2, 7, 8, 13);
            ChaChaQuarterRound(x, 3, 4, 9, 14);
        }

        var outKey = new byte[32];
        for (int i = 0; i < 4; i++)
            BinaryPrimitives.WriteUInt32LittleEndian(outKey.AsSpan(i * 4, 4), x[i]);
        for (int i = 0; i < 4; i++)
            BinaryPrimitives.WriteUInt32LittleEndian(outKey.AsSpan(16 + i * 4, 4), x[12 + i]);
        return outKey;
    }

    private static void ChaCha20Block(Span<byte> output64, ReadOnlySpan<byte> key32, uint counter, ReadOnlySpan<byte> nonce12)
    {
        Span<uint> state = stackalloc uint[16];
        Span<uint> x = stackalloc uint[16];
        state[0] = 0x61707865; state[1] = 0x3320646e; state[2] = 0x79622d32; state[3] = 0x6b206574;
        for (int i = 0; i < 8; i++)
            state[4 + i] = BinaryPrimitives.ReadUInt32LittleEndian(key32.Slice(i * 4, 4));
        state[12] = counter;
        state[13] = BinaryPrimitives.ReadUInt32LittleEndian(nonce12.Slice(0, 4));
        state[14] = BinaryPrimitives.ReadUInt32LittleEndian(nonce12.Slice(4, 4));
        state[15] = BinaryPrimitives.ReadUInt32LittleEndian(nonce12.Slice(8, 4));

        state.CopyTo(x);
        for (int i = 0; i < 10; i++)
        {
            ChaChaQuarterRound(x, 0, 4, 8, 12);
            ChaChaQuarterRound(x, 1, 5, 9, 13);
            ChaChaQuarterRound(x, 2, 6, 10, 14);
            ChaChaQuarterRound(x, 3, 7, 11, 15);
            ChaChaQuarterRound(x, 0, 5, 10, 15);
            ChaChaQuarterRound(x, 1, 6, 11, 12);
            ChaChaQuarterRound(x, 2, 7, 8, 13);
            ChaChaQuarterRound(x, 3, 4, 9, 14);
        }

        for (int i = 0; i < 16; i++)
            BinaryPrimitives.WriteUInt32LittleEndian(output64.Slice(i * 4, 4), x[i] + state[i]);
    }

    private static void ChaCha20Xor(Span<byte> output, ReadOnlySpan<byte> input, ReadOnlySpan<byte> key32, uint counter, ReadOnlySpan<byte> nonce12)
    {
        Span<byte> block = stackalloc byte[64];
        int pos = 0;
        while (pos < input.Length)
        {
            ChaCha20Block(block, key32, counter++, nonce12);
            int take = Math.Min(64, input.Length - pos);
            for (int i = 0; i < take; i++)
                output[pos + i] = (byte)(input[pos + i] ^ block[i]);
            pos += take;
        }
    }

    private static byte[] BuildAeadPoly1305Data(ReadOnlySpan<byte> aad, ReadOnlySpan<byte> ciphertext)
    {
        int aadPad = (16 - (aad.Length % 16)) % 16;
        int ctPad = (16 - (ciphertext.Length % 16)) % 16;
        var buf = new byte[aad.Length + aadPad + ciphertext.Length + ctPad + 16];
        int offset = 0;
        aad.CopyTo(buf.AsSpan(offset));
        offset += aad.Length + aadPad;
        ciphertext.CopyTo(buf.AsSpan(offset));
        offset += ciphertext.Length + ctPad;
        BinaryPrimitives.WriteUInt64LittleEndian(buf.AsSpan(offset, 8), (ulong)aad.Length);
        BinaryPrimitives.WriteUInt64LittleEndian(buf.AsSpan(offset + 8, 8), (ulong)ciphertext.Length);
        return buf;
    }

    /// <summary>XChaCha20-Poly1305-IETF 加密，返回 nonce(24) || ciphertext || tag(16)（与 PyNaCl Aead.encrypt 一致）。</summary>
    public static byte[] XChaCha20Poly1305Encrypt(ReadOnlySpan<byte> plaintext, ReadOnlySpan<byte> aad, ReadOnlySpan<byte> nonce24, ReadOnlySpan<byte> key32)
    {
        var subkey = HChaCha20(key32, nonce24.Slice(0, 16));
        Span<byte> ietfNonce = stackalloc byte[12];
        nonce24.Slice(16, 8).CopyTo(ietfNonce.Slice(4, 8));

        Span<byte> otkBlock = stackalloc byte[64];
        ChaCha20Block(otkBlock, subkey, 0, ietfNonce);

        var result = new byte[NonceBytes + plaintext.Length + MacBytes];
        nonce24.CopyTo(result.AsSpan(0, NonceBytes));
        var ctSpan = result.AsSpan(NonceBytes, plaintext.Length);
        ChaCha20Xor(ctSpan, plaintext, subkey, 1, ietfNonce);

        var macInput = BuildAeadPoly1305Data(aad, ctSpan);
        var tag = Poly1305Mac(macInput, otkBlock.Slice(0, 32));
        tag.CopyTo(result, NonceBytes + plaintext.Length);
        return result;
    }

    /// <summary>XChaCha20-Poly1305-IETF 解密，输入为 nonce(24) || ciphertext || tag(16)。</summary>
    public static byte[] XChaCha20Poly1305Decrypt(ReadOnlySpan<byte> nonceCtTag, ReadOnlySpan<byte> aad, ReadOnlySpan<byte> key32)
    {
        if (nonceCtTag.Length < NonceBytes + MacBytes)
            throw new CryptographicException("XChaCha20 ciphertext too short");

        var nonce24 = nonceCtTag.Slice(0, NonceBytes);
        var ct = nonceCtTag.Slice(NonceBytes, nonceCtTag.Length - NonceBytes - MacBytes);
        var tag = nonceCtTag.Slice(nonceCtTag.Length - MacBytes, MacBytes);

        var subkey = HChaCha20(key32, nonce24.Slice(0, 16));
        Span<byte> ietfNonce = stackalloc byte[12];
        nonce24.Slice(16, 8).CopyTo(ietfNonce.Slice(4, 8));

        Span<byte> otkBlock = stackalloc byte[64];
        ChaCha20Block(otkBlock, subkey, 0, ietfNonce);

        var macInput = BuildAeadPoly1305Data(aad, ct);
        var computed = Poly1305Mac(macInput, otkBlock.Slice(0, 32));
        if (!ConstantTimeEquals(tag, computed))
            throw new CryptographicException("XChaCha20 authentication failed");

        var pt = new byte[ct.Length];
        ChaCha20Xor(pt, ct, subkey, 1, ietfNonce);
        return pt;
    }
}
