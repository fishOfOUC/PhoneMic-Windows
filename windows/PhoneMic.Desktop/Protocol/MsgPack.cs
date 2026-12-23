using System.Buffers.Binary;
using System.IO;
using System.Text;

namespace PhoneMic.Desktop.Protocol;

/// <summary>
/// 轻量纯 C# MessagePack 编解码器（零依赖，严格区分 string 与 byte[] bin 类型）。
/// </summary>
public static class MsgPack
{
    public static byte[] Encode(object? value)
    {
        using var ms = new MemoryStream(256);
        WriteValue(ms, value);
        return ms.ToArray();
    }

    public static object? Decode(ReadOnlySpan<byte> data)
    {
        int offset = 0;
        return ReadValue(data, ref offset);
    }

    public static Dictionary<string, object?> DecodeMap(ReadOnlySpan<byte> data)
    {
        if (Decode(data) is Dictionary<string, object?> map)
            return map;
        throw new FormatException("MessagePack root is not a map");
    }

    private static void WriteValue(MemoryStream ms, object? value)
    {
        switch (value)
        {
            case null:
                ms.WriteByte(0xc0);
                break;
            case bool b:
                ms.WriteByte(b ? (byte)0xc3 : (byte)0xc2);
                break;
            case int i:
                WriteInt64(ms, i);
                break;
            case long l:
                WriteInt64(ms, l);
                break;
            case ulong ul:
                WriteUInt64(ms, ul);
                break;
            case float f:
                WriteDouble(ms, f);
                break;
            case double d:
                WriteDouble(ms, d);
                break;
            case string s:
                WriteString(ms, s);
                break;
            case byte[] bytes:
                WriteBinary(ms, bytes);
                break;
            case IDictionary<string, object?> dict:
                WriteMapHeader(ms, dict.Count);
                foreach (var kv in dict)
                {
                    WriteString(ms, kv.Key);
                    WriteValue(ms, kv.Value);
                }
                break;
            case System.Collections.IEnumerable list:
                var items = new List<object?>();
                foreach (var item in list) items.Add(item);
                WriteArrayHeader(ms, items.Count);
                foreach (var item in items) WriteValue(ms, item);
                break;
            default:
                throw new NotSupportedException($"Unsupported MessagePack type: {value.GetType().Name}");
        }
    }

    private static void WriteInt64(MemoryStream ms, long v)
    {
        if (v >= 0)
        {
            WriteUInt64(ms, (ulong)v);
            return;
        }
        if (v >= -32)
        {
            ms.WriteByte((byte)(v & 0xff));
        }
        else if (v >= sbyte.MinValue)
        {
            ms.WriteByte(0xd0);
            ms.WriteByte((byte)(sbyte)v);
        }
        else if (v >= short.MinValue)
        {
            Span<byte> buf = stackalloc byte[3];
            buf[0] = 0xd1;
            BinaryPrimitives.WriteInt16BigEndian(buf.Slice(1), (short)v);
            ms.Write(buf);
        }
        else if (v >= int.MinValue)
        {
            Span<byte> buf = stackalloc byte[5];
            buf[0] = 0xd2;
            BinaryPrimitives.WriteInt32BigEndian(buf.Slice(1), (int)v);
            ms.Write(buf);
        }
        else
        {
            Span<byte> buf = stackalloc byte[9];
            buf[0] = 0xd3;
            BinaryPrimitives.WriteInt64BigEndian(buf.Slice(1), v);
            ms.Write(buf);
        }
    }

    private static void WriteUInt64(MemoryStream ms, ulong v)
    {
        if (v <= 0x7f)
        {
            ms.WriteByte((byte)v);
        }
        else if (v <= 0xff)
        {
            ms.WriteByte(0xcc);
            ms.WriteByte((byte)v);
        }
        else if (v <= 0xffff)
        {
            Span<byte> buf = stackalloc byte[3];
            buf[0] = 0xcd;
            BinaryPrimitives.WriteUInt16BigEndian(buf.Slice(1), (ushort)v);
            ms.Write(buf);
        }
        else if (v <= 0xffffffff)
        {
            Span<byte> buf = stackalloc byte[5];
            buf[0] = 0xce;
            BinaryPrimitives.WriteUInt32BigEndian(buf.Slice(1), (uint)v);
            ms.Write(buf);
        }
        else
        {
            Span<byte> buf = stackalloc byte[9];
            buf[0] = 0xcf;
            BinaryPrimitives.WriteUInt64BigEndian(buf.Slice(1), v);
            ms.Write(buf);
        }
    }

    private static void WriteDouble(MemoryStream ms, double d)
    {
        Span<byte> buf = stackalloc byte[9];
        buf[0] = 0xcb;
        BinaryPrimitives.WriteDoubleBigEndian(buf.Slice(1), d);
        ms.Write(buf);
    }

    private static void WriteString(MemoryStream ms, string s)
    {
        var utf8 = Encoding.UTF8.GetBytes(s);
        int len = utf8.Length;
        if (len <= 31)
        {
            ms.WriteByte((byte)(0xa0 | len));
        }
        else if (len <= 0xff)
        {
            ms.WriteByte(0xd9);
            ms.WriteByte((byte)len);
        }
        else if (len <= 0xffff)
        {
            Span<byte> hdr = stackalloc byte[3];
            hdr[0] = 0xda;
            BinaryPrimitives.WriteUInt16BigEndian(hdr.Slice(1), (ushort)len);
            ms.Write(hdr);
        }
        else
        {
            Span<byte> hdr = stackalloc byte[5];
            hdr[0] = 0xdb;
            BinaryPrimitives.WriteUInt32BigEndian(hdr.Slice(1), (uint)len);
            ms.Write(hdr);
        }
        ms.Write(utf8);
    }

    private static void WriteBinary(MemoryStream ms, byte[] bytes)
    {
        int len = bytes.Length;
        if (len <= 0xff)
        {
            ms.WriteByte(0xc4);
            ms.WriteByte((byte)len);
        }
        else if (len <= 0xffff)
        {
            Span<byte> hdr = stackalloc byte[3];
            hdr[0] = 0xc5;
            BinaryPrimitives.WriteUInt16BigEndian(hdr.Slice(1), (ushort)len);
            ms.Write(hdr);
        }
        else
        {
            Span<byte> hdr = stackalloc byte[5];
            hdr[0] = 0xc6;
            BinaryPrimitives.WriteUInt32BigEndian(hdr.Slice(1), (uint)len);
            ms.Write(hdr);
        }
        ms.Write(bytes);
    }

    private static void WriteArrayHeader(MemoryStream ms, int count)
    {
        if (count <= 15)
        {
            ms.WriteByte((byte)(0x90 | count));
        }
        else if (count <= 0xffff)
        {
            Span<byte> hdr = stackalloc byte[3];
            hdr[0] = 0xdc;
            BinaryPrimitives.WriteUInt16BigEndian(hdr.Slice(1), (ushort)count);
            ms.Write(hdr);
        }
        else
        {
            Span<byte> hdr = stackalloc byte[5];
            hdr[0] = 0xdd;
            BinaryPrimitives.WriteUInt32BigEndian(hdr.Slice(1), (uint)count);
            ms.Write(hdr);
        }
    }

    private static void WriteMapHeader(MemoryStream ms, int count)
    {
        if (count <= 15)
        {
            ms.WriteByte((byte)(0x80 | count));
        }
        else if (count <= 0xffff)
        {
            Span<byte> hdr = stackalloc byte[3];
            hdr[0] = 0xde;
            BinaryPrimitives.WriteUInt16BigEndian(hdr.Slice(1), (ushort)count);
            ms.Write(hdr);
        }
        else
        {
            Span<byte> hdr = stackalloc byte[5];
            hdr[0] = 0xdf;
            BinaryPrimitives.WriteUInt32BigEndian(hdr.Slice(1), (uint)count);
            ms.Write(hdr);
        }
    }

    private static object? ReadValue(ReadOnlySpan<byte> data, ref int offset)
    {
        if (offset >= data.Length)
            throw new FormatException("Unexpected end of MessagePack stream");

        byte b = data[offset++];
        if (b <= 0x7f) return (long)b;
        if (b >= 0xe0) return (long)(sbyte)b;
        if ((b & 0xf0) == 0x80) return ReadMap(data, ref offset, b & 0x0f);
        if ((b & 0xf0) == 0x90) return ReadArray(data, ref offset, b & 0x0f);
        if ((b & 0xe0) == 0xa0) return ReadString(data, ref offset, b & 0x1f);

        return b switch
        {
            0xc0 => null,
            0xc2 => false,
            0xc3 => true,
            0xc4 => ReadBin(data, ref offset, ReadByte(data, ref offset)),
            0xc5 => ReadBin(data, ref offset, ReadUInt16(data, ref offset)),
            0xc6 => ReadBin(data, ref offset, (int)ReadUInt32(data, ref offset)),
            0xca => ReadSingle(data, ref offset),
            0xcb => ReadDouble(data, ref offset),
            0xcc => (long)ReadByte(data, ref offset),
            0xcd => (long)ReadUInt16(data, ref offset),
            0xce => (long)ReadUInt32(data, ref offset),
            0xcf => (long)ReadUInt64(data, ref offset),
            0xd0 => (long)(sbyte)ReadByte(data, ref offset),
            0xd1 => (long)ReadInt16(data, ref offset),
            0xd2 => (long)ReadInt32(data, ref offset),
            0xd3 => ReadInt64(data, ref offset),
            0xd9 => ReadString(data, ref offset, ReadByte(data, ref offset)),
            0xda => ReadString(data, ref offset, ReadUInt16(data, ref offset)),
            0xdb => ReadString(data, ref offset, (int)ReadUInt32(data, ref offset)),
            0xdc => ReadArray(data, ref offset, ReadUInt16(data, ref offset)),
            0xdd => ReadArray(data, ref offset, (int)ReadUInt32(data, ref offset)),
            0xde => ReadMap(data, ref offset, ReadUInt16(data, ref offset)),
            0xdf => ReadMap(data, ref offset, (int)ReadUInt32(data, ref offset)),
            _ => throw new FormatException($"Unsupported MessagePack byte: 0x{b:X2}")
        };
    }

    private static byte ReadByte(ReadOnlySpan<byte> d, ref int o) => d[o++];

    private static ushort ReadUInt16(ReadOnlySpan<byte> d, ref int o)
    {
        var v = BinaryPrimitives.ReadUInt16BigEndian(d.Slice(o, 2));
        o += 2;
        return v;
    }

    private static uint ReadUInt32(ReadOnlySpan<byte> d, ref int o)
    {
        var v = BinaryPrimitives.ReadUInt32BigEndian(d.Slice(o, 4));
        o += 4;
        return v;
    }

    private static ulong ReadUInt64(ReadOnlySpan<byte> d, ref int o)
    {
        var v = BinaryPrimitives.ReadUInt64BigEndian(d.Slice(o, 8));
        o += 8;
        return v;
    }

    private static short ReadInt16(ReadOnlySpan<byte> d, ref int o)
    {
        var v = BinaryPrimitives.ReadInt16BigEndian(d.Slice(o, 2));
        o += 2;
        return v;
    }

    private static int ReadInt32(ReadOnlySpan<byte> d, ref int o)
    {
        var v = BinaryPrimitives.ReadInt32BigEndian(d.Slice(o, 4));
        o += 4;
        return v;
    }

    private static long ReadInt64(ReadOnlySpan<byte> d, ref int o)
    {
        var v = BinaryPrimitives.ReadInt64BigEndian(d.Slice(o, 8));
        o += 8;
        return v;
    }

    private static double ReadSingle(ReadOnlySpan<byte> d, ref int o)
    {
        var v = BinaryPrimitives.ReadSingleBigEndian(d.Slice(o, 4));
        o += 4;
        return v;
    }

    private static double ReadDouble(ReadOnlySpan<byte> d, ref int o)
    {
        var v = BinaryPrimitives.ReadDoubleBigEndian(d.Slice(o, 8));
        o += 8;
        return v;
    }

    private static string ReadString(ReadOnlySpan<byte> d, ref int o, int len)
    {
        var s = Encoding.UTF8.GetString(d.Slice(o, len));
        o += len;
        return s;
    }

    private static byte[] ReadBin(ReadOnlySpan<byte> d, ref int o, int len)
    {
        var arr = d.Slice(o, len).ToArray();
        o += len;
        return arr;
    }

    private static List<object?> ReadArray(ReadOnlySpan<byte> d, ref int o, int count)
    {
        var list = new List<object?>(count);
        for (int i = 0; i < count; i++)
            list.Add(ReadValue(d, ref o));
        return list;
    }

    private static Dictionary<string, object?> ReadMap(ReadOnlySpan<byte> d, ref int o, int count)
    {
        var map = new Dictionary<string, object?>(count, StringComparer.Ordinal);
        for (int i = 0; i < count; i++)
        {
            var key = ReadValue(d, ref o)?.ToString() ?? "";
            map[key] = ReadValue(d, ref o);
        }
        return map;
    }
}
