package com.phonemic.android.protocol

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * 极简零依赖 MessagePack 编解码器（完全对齐 docs/wire-protocol.md）。
 *
 * 类型映射约定：
 * - Map<String, Any?> <-> map
 * - List<Any?>        <-> array
 * - String            <-> str (UTF-8)
 * - ByteArray         <-> bin (严格区分 str 与 bin，防止二进制静默损坏)
 * - Int / Long        <-> int (解出为 Long)
 * - Boolean           <-> bool
 * - Double / Float    <-> float64
 * - null              <-> nil
 */
object MsgPack {

    fun encode(value: Any?): ByteArray {
        val out = ByteArrayOutputStream(128)
        writeValue(out, value)
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): Any? {
        val reader = Reader(bytes)
        val result = reader.readValue()
        return result
    }

    @Suppress("UNCHECKED_CAST")
    fun decodeMap(bytes: ByteArray): Map<String, Any?> {
        val value = decode(bytes)
        if (value !is Map<*, *>) {
            throw MsgPackException("Expected MessagePack map, got ${value?.javaClass?.simpleName}")
        }
        return value as Map<String, Any?>
    }

    private fun writeValue(out: ByteArrayOutputStream, value: Any?) {
        when (value) {
            null -> out.write(0xC0)
            is Boolean -> out.write(if (value) 0xC3 else 0xC2)
            is Int -> writeInt(out, value.toLong())
            is Long -> writeInt(out, value)
            is Short -> writeInt(out, value.toLong())
            is Byte -> writeInt(out, value.toLong())
            is Float -> writeDouble(out, value.toDouble())
            is Double -> writeDouble(out, value)
            is String -> writeString(out, value)
            is ByteArray -> writeBinary(out, value)
            is List<*> -> writeArray(out, value)
            is Map<*, *> -> writeMap(out, value)
            else -> throw MsgPackException("Unsupported MessagePack type: ${value.javaClass.name}")
        }
    }

    private fun writeInt(out: ByteArrayOutputStream, v: Long) {
        when {
            v in 0L..0x7FL -> out.write(v.toInt())
            v in -32L..-1L -> out.write((v.toInt() and 0xFF))
            v in 0x80L..0xFFL -> {
                out.write(0xCC)
                out.write(v.toInt())
            }
            v in 0x100L..0xFFFFL -> {
                out.write(0xCD)
                out.write((v ushr 8).toInt() and 0xFF)
                out.write(v.toInt() and 0xFF)
            }
            v in 0x10000L..0xFFFFFFFFL -> {
                out.write(0xCE)
                writeBe32(out, v.toInt())
            }
            v >= 0L -> {
                out.write(0xCF)
                writeBe64(out, v)
            }
            v in Byte.MIN_VALUE.toLong()..-33L -> {
                out.write(0xD0)
                out.write(v.toInt() and 0xFF)
            }
            v in Short.MIN_VALUE.toLong()..(Byte.MIN_VALUE - 1L) -> {
                out.write(0xD1)
                out.write((v ushr 8).toInt() and 0xFF)
                out.write(v.toInt() and 0xFF)
            }
            v in Int.MIN_VALUE.toLong()..(Short.MIN_VALUE - 1L) -> {
                out.write(0xD2)
                writeBe32(out, v.toInt())
            }
            else -> {
                out.write(0xD3)
                writeBe64(out, v)
            }
        }
    }

    private fun writeDouble(out: ByteArrayOutputStream, v: Double) {
        out.write(0xCB)
        writeBe64(out, java.lang.Double.doubleToRawLongBits(v))
    }

    private fun writeString(out: ByteArrayOutputStream, s: String) {
        val bytes = s.toByteArray(StandardCharsets.UTF_8)
        val len = bytes.size
        when {
            len <= 31 -> out.write(0xA0 or len)
            len <= 0xFF -> {
                out.write(0xD9)
                out.write(len)
            }
            len <= 0xFFFF -> {
                out.write(0xDA)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0xDB)
                writeBe32(out, len)
            }
        }
        out.write(bytes)
    }

    private fun writeBinary(out: ByteArrayOutputStream, b: ByteArray) {
        val len = b.size
        when {
            len <= 0xFF -> {
                out.write(0xC4)
                out.write(len)
            }
            len <= 0xFFFF -> {
                out.write(0xC5)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0xC6)
                writeBe32(out, len)
            }
        }
        out.write(b)
    }

    private fun writeArray(out: ByteArrayOutputStream, list: List<*>) {
        val len = list.size
        when {
            len <= 15 -> out.write(0x90 or len)
            len <= 0xFFFF -> {
                out.write(0xDC)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0xDD)
                writeBe32(out, len)
            }
        }
        for (item in list) {
            writeValue(out, item)
        }
    }

    private fun writeMap(out: ByteArrayOutputStream, map: Map<*, *>) {
        val len = map.size
        when {
            len <= 15 -> out.write(0x80 or len)
            len <= 0xFFFF -> {
                out.write(0xDE)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0xDF)
                writeBe32(out, len)
            }
        }
        for ((k, v) in map) {
            if (k !is String) throw MsgPackException("Map keys must be String, got ${k?.javaClass?.name}")
            writeString(out, k)
            writeValue(out, v)
        }
    }

    private fun writeBe32(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeBe64(out: ByteArrayOutputStream, v: Long) {
        for (i in 7 downTo 0) {
            out.write(((v ushr (i * 8)) and 0xFFL).toInt())
        }
    }

    private class Reader(private val data: ByteArray) {
        private var pos = 0

        private fun readU8(): Int {
            if (pos >= data.size) throw MsgPackException("Unexpected EOF")
            return data[pos++].toInt() and 0xFF
        }

        private fun readU16(): Int = (readU8() shl 8) or readU8()

        private fun readS32(): Int =
            (readU8() shl 24) or (readU8() shl 16) or (readU8() shl 8) or readU8()

        private fun readU32(): Long = readS32().toLong() and 0xFFFFFFFFL

        private fun readS64(): Long {
            var v = 0L
            for (i in 0 until 8) {
                v = (v shl 8) or readU8().toLong()
            }
            return v
        }

        private fun readBytes(len: Int): ByteArray {
            if (len < 0 || pos + len > data.size) {
                throw MsgPackException("Invalid length $len at pos $pos (size=${data.size})")
            }
            val out = data.copyOfRange(pos, pos + len)
            pos += len
            return out
        }

        fun readValue(): Any? {
            val tag = readU8()
            return when {
                tag <= 0x7F -> tag.toLong()
                tag in 0x80..0x8F -> readMap(tag and 0x0F)
                tag in 0x90..0x9F -> readArray(tag and 0x0F)
                tag in 0xA0..0xBF -> String(readBytes(tag and 0x1F), StandardCharsets.UTF_8)
                tag >= 0xE0 -> tag.toByte().toLong()
                else -> when (tag) {
                    0xC0 -> null
                    0xC2 -> false
                    0xC3 -> true
                    0xC4 -> readBytes(readU8())
                    0xC5 -> readBytes(readU16())
                    0xC6 -> readBytes(readS32())
                    0xCA -> java.lang.Float.intBitsToFloat(readS32()).toDouble()
                    0xCB -> java.lang.Double.longBitsToDouble(readS64())
                    0xCC -> readU8().toLong()
                    0xCD -> readU16().toLong()
                    0xCE -> readU32()
                    0xCF -> readS64()
                    0xD0 -> readU8().toByte().toLong()
                    0xD1 -> readU16().toShort().toLong()
                    0xD2 -> readS32().toLong()
                    0xD3 -> readS64()
                    0xD9 -> String(readBytes(readU8()), StandardCharsets.UTF_8)
                    0xDA -> String(readBytes(readU16()), StandardCharsets.UTF_8)
                    0xDB -> String(readBytes(readS32()), StandardCharsets.UTF_8)
                    0xDC -> readArray(readU16())
                    0xDD -> readArray(readS32())
                    0xDE -> readMap(readU16())
                    0xDF -> readMap(readS32())
                    else -> throw MsgPackException("Unsupported MessagePack tag: 0x${tag.toString(16)}")
                }
            }
        }

        private fun readArray(len: Int): List<Any?> {
            val list = ArrayList<Any?>(minOf(len, 256))
            repeat(len) { list.add(readValue()) }
            return list
        }

        private fun readMap(len: Int): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>(minOf(len, 64))
            repeat(len) {
                val key = readValue()?.toString()
                    ?: throw MsgPackException("Null map key")
                map[key] = readValue()
            }
            return map
        }
    }
}

class MsgPackException(message: String) : Exception(message)
