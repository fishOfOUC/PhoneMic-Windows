package com.phonemic.android.crypto

import java.security.SecureRandom

/**
 * 零外部依赖、零 JNA 的纯 Kotlin NaCl / libsodium 密码原语实现。
 *
 * 与服务端 PyNaCl (libsodium) 字节级完全兼容：
 * - X25519 (RFC 7748)
 * - BLAKE2b (RFC 7693)
 * - HSalsa20 / XSalsa20-Poly1305 (crypto_secretbox_easy / crypto_box_seal)
 * - HChaCha20 / XChaCha20-Poly1305-IETF (nacl.secret.Aead)
 *
 * 设计动机：消除 JNA 反射加载与数 MB 原生 .so 体积，冷启动 0ms 额外开销。
 */
object NaClPrimitives {

    private val secureRandom = SecureRandom()

    private val SIGMA = intArrayOf(
        0x61707865, // "expa"
        0x3320646e, // "nd 3"
        0x79622d32, // "2-by"
        0x6b206574  // "te k"
    )

    fun randomBytes(length: Int): ByteArray = ByteArray(length).also { secureRandom.nextBytes(it) }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or ((a[i].toInt() and 0xFF) xor (b[i].toInt() and 0xFF))
        }
        return diff == 0
    }

    // ==================== X25519 (TweetNaCl 16-limb GF(2^255-19)) ====================

    data class KeyPair(val publicKey: ByteArray, val privateKey: ByteArray)

    fun generateBoxKeyPair(): KeyPair {
        val sk = randomBytes(32)
        val pk = scalarMultBase(sk)
        return KeyPair(pk, sk)
    }

    fun scalarMultBase(privateKey: ByteArray): ByteArray {
        val basePoint = ByteArray(32).apply { this[0] = 9 }
        return scalarMult(privateKey, basePoint)
    }

    fun scalarMult(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
        require(privateKey.size == 32 && peerPublicKey.size == 32) { "X25519 keys must be 32 bytes" }
        val z = privateKey.copyOf()
        z[0] = (z[0].toInt() and 248).toByte()
        z[31] = ((z[31].toInt() and 127) or 64).toByte()

        val x = LongArray(16)
        unpack25519(x, peerPublicKey)

        val a = LongArray(16).apply { this[0] = 1L }
        val b = x.copyOf()
        val c = LongArray(16)
        val d = LongArray(16).apply { this[0] = 1L }
        val e = LongArray(16)
        val f = LongArray(16)
        val gf121665 = LongArray(16).apply {
            this[0] = 0xDB41L
            this[1] = 1L
        }

        for (i in 254 downTo 0) {
            val r = ((z[i ushr 3].toInt() ushr (i and 7)) and 1)
            sel25519(a, b, r)
            sel25519(c, d, r)
            gfAdd(e, a, c)
            gfSub(a, a, c)
            gfAdd(c, b, d)
            gfSub(b, b, d)
            gfMul(d, e, e)
            gfMul(f, a, a)
            gfMul(a, c, a)
            gfMul(c, b, e)
            gfAdd(e, a, c)
            gfSub(a, a, c)
            gfMul(b, a, a)
            gfSub(c, d, f)
            gfMul(a, c, gf121665)
            gfAdd(a, a, d)
            gfMul(c, c, a)
            gfMul(a, d, f)
            gfMul(d, b, x)
            gfMul(b, e, e)
            sel25519(a, b, r)
            sel25519(c, d, r)
        }

        val invC = LongArray(16)
        inv25519(invC, c)
        val outGf = LongArray(16)
        gfMul(outGf, a, invC)
        val out = ByteArray(32)
        pack25519(out, outGf)
        return out
    }

    private fun unpack25519(o: LongArray, n: ByteArray) {
        for (i in 0 until 16) {
            o[i] = ((n[2 * i].toInt() and 0xFF) + ((n[2 * i + 1].toInt() and 0xFF) shl 8)).toLong()
        }
        o[15] = o[15] and 0x7FFFL
    }

    private fun car25519(o: LongArray) {
        for (i in 0 until 16) {
            o[i] += 1L shl 16
            val c = o[i] shr 16
            if (i < 15) {
                o[i + 1] += c - 1L
            } else {
                o[0] += 38L * (c - 1L)
            }
            o[i] -= c shl 16
        }
    }

    private fun sel25519(p: LongArray, q: LongArray, b: Int) {
        val c = -(b.toLong())
        for (i in 0 until 16) {
            val t = c and (p[i] xor q[i])
            p[i] = p[i] xor t
            q[i] = q[i] xor t
        }
    }

    private fun pack25519(o: ByteArray, n: LongArray) {
        val m = LongArray(16)
        val t = n.copyOf()
        car25519(t)
        car25519(t)
        car25519(t)
        repeat(2) {
            m[0] = t[0] - 0xFFEDL
            for (i in 1 until 15) {
                m[i] = t[i] - 0xFFFFL - ((m[i - 1] shr 16) and 1L)
                m[i - 1] = m[i - 1] and 0xFFFFL
            }
            m[15] = t[15] - 0x7FFFL - ((m[14] shr 16) and 1L)
            val b = ((m[15] shr 16) and 1L).toInt()
            m[14] = m[14] and 0xFFFFL
            sel25519(t, m, 1 - b)
        }
        for (i in 0 until 16) {
            o[2 * i] = (t[i] and 0xFFL).toByte()
            o[2 * i + 1] = ((t[i] shr 8) and 0xFFL).toByte()
        }
    }

    private fun gfAdd(o: LongArray, a: LongArray, b: LongArray) {
        for (i in 0 until 16) o[i] = a[i] + b[i]
    }

    private fun gfSub(o: LongArray, a: LongArray, b: LongArray) {
        for (i in 0 until 16) o[i] = a[i] - b[i]
    }

    private fun gfMul(o: LongArray, a: LongArray, b: LongArray) {
        val t = LongArray(31)
        for (i in 0 until 16) {
            for (j in 0 until 16) {
                t[i + j] += a[i] * b[j]
            }
        }
        for (i in 0 until 15) {
            t[i] += 38L * t[i + 16]
        }
        for (i in 0 until 16) o[i] = t[i]
        car25519(o)
        car25519(o)
    }

    private fun inv25519(o: LongArray, i: LongArray) {
        val c = i.copyOf()
        for (a in 253 downTo 0) {
            gfMul(c, c, c)
            if (a != 2 && a != 4) {
                gfMul(c, c, i)
            }
        }
        System.arraycopy(c, 0, o, 0, 16)
    }

    // ==================== BLAKE2b (RFC 7693, unkeyed) ====================

    private val BLAKE2B_IV = longArrayOf(
        0x6a09e667f3bcc908L, -0x4498517a7b3558c5L, // 0xbb67ae8584caa73b
        0x3c6ef372fe94f82bL, -0x5ab00ac5a0e2c90fL, // 0xa54ff53a5f1d36f1
        0x510e527fade682d1L, -0x64fa9773d4c193e1L, // 0x9b05688c2b3e6c1f
        0x1f83d9abfb41bd6bL, 0x5be0cd19137e2179L
    )

    private val BLAKE2B_SIGMA = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
        intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3),
        intArrayOf(11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4),
        intArrayOf(7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8),
        intArrayOf(9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13),
        intArrayOf(2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9),
        intArrayOf(12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11),
        intArrayOf(13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10),
        intArrayOf(6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5),
        intArrayOf(10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0)
    )

    fun blake2b(input: ByteArray, outLen: Int = 32): ByteArray {
        require(outLen in 1..64) { "BLAKE2b outLen must be 1..64" }
        val h = BLAKE2B_IV.copyOf()
        h[0] = h[0] xor (0x01010000L or outLen.toLong())

        var offset = 0
        var t = 0L
        val block = ByteArray(128)

        while (input.size - offset > 128) {
            System.arraycopy(input, offset, block, 0, 128)
            offset += 128
            t += 128L
            blake2bCompress(h, block, t, false)
        }

        val rem = input.size - offset
        block.fill(0)
        if (rem > 0) {
            System.arraycopy(input, offset, block, 0, rem)
        }
        t += rem.toLong()
        blake2bCompress(h, block, t, true)

        val out = ByteArray(outLen)
        for (i in 0 until outLen) {
            out[i] = ((h[i ushr 3] ushr ((i and 7) * 8)) and 0xFFL).toByte()
        }
        return out
    }

    private fun blake2bCompress(h: LongArray, block: ByteArray, t: Long, last: Boolean) {
        val m = LongArray(16) { i -> loadLe64(block, i * 8) }
        val v = LongArray(16)
        System.arraycopy(h, 0, v, 0, 8)
        System.arraycopy(BLAKE2B_IV, 0, v, 8, 8)
        v[12] = v[12] xor t
        if (last) v[14] = v[14].inv()

        fun g(a: Int, b: Int, c: Int, d: Int, x: Long, y: Long) {
            v[a] = v[a] + v[b] + x
            v[d] = (v[d] xor v[a]).rotateRight(32)
            v[c] = v[c] + v[d]
            v[b] = (v[b] xor v[c]).rotateRight(24)
            v[a] = v[a] + v[b] + y
            v[d] = (v[d] xor v[a]).rotateRight(16)
            v[c] = v[c] + v[d]
            v[b] = (v[b] xor v[c]).rotateRight(63)
        }

        for (r in 0 until 12) {
            val s = BLAKE2B_SIGMA[r % 10]
            g(0, 4, 8, 12, m[s[0]], m[s[1]])
            g(1, 5, 9, 13, m[s[2]], m[s[3]])
            g(2, 6, 10, 14, m[s[4]], m[s[5]])
            g(3, 7, 11, 15, m[s[6]], m[s[7]])
            g(0, 5, 10, 15, m[s[8]], m[s[9]])
            g(1, 6, 11, 12, m[s[10]], m[s[11]])
            g(2, 7, 8, 13, m[s[12]], m[s[13]])
            g(3, 4, 9, 14, m[s[14]], m[s[15]])
        }
        for (i in 0 until 8) {
            h[i] = h[i] xor v[i] xor v[i + 8]
        }
    }

    // ==================== Poly1305 (Donna 5×26-bit limbs) ====================

    fun poly1305(key32: ByteArray, msg: ByteArray): ByteArray {
        require(key32.size == 32) { "Poly1305 key must be 32 bytes" }
        val r0 = (loadLe32(key32, 0).toLong() and 0x3FFFFFFL)
        val r1 = ((loadLe32(key32, 3).toLong() ushr 2) and 0x3FFFF03L)
        val r2 = ((loadLe32(key32, 6).toLong() ushr 4) and 0x3FFC0FFL)
        val r3 = ((loadLe32(key32, 9).toLong() ushr 6) and 0x3F03FFFL)
        val r4 = ((loadLe32(key32, 12).toLong() ushr 8) and 0x00FFFFFL)

        val s1 = r1 * 5L
        val s2 = r2 * 5L
        val s3 = r3 * 5L
        val s4 = r4 * 5L

        var h0 = 0L
        var h1 = 0L
        var h2 = 0L
        var h3 = 0L
        var h4 = 0L

        var offset = 0
        val block = ByteArray(16)
        while (offset < msg.size) {
            val remaining = msg.size - offset
            val hibit: Long
            if (remaining >= 16) {
                System.arraycopy(msg, offset, block, 0, 16)
                hibit = 1L shl 24
                offset += 16
            } else {
                block.fill(0)
                System.arraycopy(msg, offset, block, 0, remaining)
                block[remaining] = 1
                hibit = 0L
                offset = msg.size
            }

            h0 += (loadLe32(block, 0).toLong() and 0x3FFFFFFL)
            h1 += ((loadLe32(block, 3).toLong() ushr 2) and 0x3FFFFFFL)
            h2 += ((loadLe32(block, 6).toLong() ushr 4) and 0x3FFFFFFL)
            h3 += ((loadLe32(block, 9).toLong() ushr 6) and 0x3FFFFFFL)
            h4 += ((loadLe32(block, 12).toLong() ushr 8) and 0xFFFFFFL) or hibit

            val d0 = h0 * r0 + h1 * s4 + h2 * s3 + h3 * s2 + h4 * s1
            val d1 = h0 * r1 + h1 * r0 + h2 * s4 + h3 * s3 + h4 * s2
            val d2 = h0 * r2 + h1 * r1 + h2 * r0 + h3 * s4 + h4 * s3
            val d3 = h0 * r3 + h1 * r2 + h2 * r1 + h3 * r0 + h4 * s4
            val d4 = h0 * r4 + h1 * r3 + h2 * r2 + h3 * r1 + h4 * r0

            var c = d0 ushr 26
            h0 = d0 and 0x3FFFFFFL
            val t1 = d1 + c
            c = t1 ushr 26
            h1 = t1 and 0x3FFFFFFL
            val t2 = d2 + c
            c = t2 ushr 26
            h2 = t2 and 0x3FFFFFFL
            val t3 = d3 + c
            c = t3 ushr 26
            h3 = t3 and 0x3FFFFFFL
            val t4 = d4 + c
            c = t4 ushr 26
            h4 = t4 and 0x3FFFFFFL
            h0 += c * 5L
            c = h0 ushr 26
            h0 = h0 and 0x3FFFFFFL
            h1 += c
        }

        // Full carry
        var c = h1 ushr 26; h1 = h1 and 0x3FFFFFFL
        h2 += c; c = h2 ushr 26; h2 = h2 and 0x3FFFFFFL
        h3 += c; c = h3 ushr 26; h3 = h3 and 0x3FFFFFFL
        h4 += c; c = h4 ushr 26; h4 = h4 and 0x3FFFFFFL
        h0 += c * 5L; c = h0 ushr 26; h0 = h0 and 0x3FFFFFFL
        h1 += c

        // Compute h + -p
        var g0 = h0 + 5L; c = g0 ushr 26; g0 = g0 and 0x3FFFFFFL
        var g1 = h1 + c; c = g1 ushr 26; g1 = g1 and 0x3FFFFFFL
        var g2 = h2 + c; c = g2 ushr 26; g2 = g2 and 0x3FFFFFFL
        var g3 = h3 + c; c = g3 ushr 26; g3 = g3 and 0x3FFFFFFL
        var g4 = h4 + c - (1L shl 26)

        // Select h if h < p, or g if h >= p
        var mask = (g4 ushr 63) - 1L
        g0 = g0 and mask; g1 = g1 and mask; g2 = g2 and mask; g3 = g3 and mask; g4 = g4 and mask
        mask = mask.inv()
        h0 = (h0 and mask) or g0
        h1 = (h1 and mask) or g1
        h2 = (h2 and mask) or g2
        h3 = (h3 and mask) or g3
        h4 = (h4 and mask) or g4

        // h = h % (2^128)
        val f0 = ((h0) or (h1 shl 26)) and 0xFFFFFFFFL
        val f1 = ((h1 ushr 6) or (h2 shl 20)) and 0xFFFFFFFFL
        val f2 = ((h2 ushr 12) or (h3 shl 14)) and 0xFFFFFFFFL
        val f3 = ((h3 ushr 18) or (h4 shl 8)) and 0xFFFFFFFFL

        // mac = (h + pad) % (2^128)
        var acc = f0 + (loadLe32(key32, 16).toLong() and 0xFFFFFFFFL)
        val o0 = acc.toInt()
        acc = f1 + (loadLe32(key32, 20).toLong() and 0xFFFFFFFFL) + (acc ushr 32)
        val o1 = acc.toInt()
        acc = f2 + (loadLe32(key32, 24).toLong() and 0xFFFFFFFFL) + (acc ushr 32)
        val o2 = acc.toInt()
        acc = f3 + (loadLe32(key32, 28).toLong() and 0xFFFFFFFFL) + (acc ushr 32)
        val o3 = acc.toInt()

        val tag = ByteArray(16)
        storeLe32(tag, 0, o0)
        storeLe32(tag, 4, o1)
        storeLe32(tag, 8, o2)
        storeLe32(tag, 12, o3)
        return tag
    }

    // ==================== HSalsa20 / XSalsa20-Poly1305 ====================

    private fun hsalsa20(key32: ByteArray, input16: ByteArray): ByteArray {
        val x = IntArray(16)
        x[0] = SIGMA[0]
        x[1] = loadLe32(key32, 0)
        x[2] = loadLe32(key32, 4)
        x[3] = loadLe32(key32, 8)
        x[4] = loadLe32(key32, 12)
        x[5] = SIGMA[1]
        x[6] = loadLe32(input16, 0)
        x[7] = loadLe32(input16, 4)
        x[8] = loadLe32(input16, 8)
        x[9] = loadLe32(input16, 12)
        x[10] = SIGMA[2]
        x[11] = loadLe32(key32, 16)
        x[12] = loadLe32(key32, 20)
        x[13] = loadLe32(key32, 24)
        x[14] = loadLe32(key32, 28)
        x[15] = SIGMA[3]

        salsa20Rounds(x)

        val out = ByteArray(32)
        storeLe32(out, 0, x[0])
        storeLe32(out, 4, x[5])
        storeLe32(out, 8, x[10])
        storeLe32(out, 12, x[15])
        storeLe32(out, 16, x[6])
        storeLe32(out, 20, x[7])
        storeLe32(out, 24, x[8])
        storeLe32(out, 28, x[9])
        return out
    }

    private fun salsa20Block(key32: ByteArray, nonce8: ByteArray, counter: Long): ByteArray {
        val j = IntArray(16)
        j[0] = SIGMA[0]
        j[1] = loadLe32(key32, 0)
        j[2] = loadLe32(key32, 4)
        j[3] = loadLe32(key32, 8)
        j[4] = loadLe32(key32, 12)
        j[5] = SIGMA[1]
        j[6] = loadLe32(nonce8, 0)
        j[7] = loadLe32(nonce8, 4)
        j[8] = (counter and 0xFFFFFFFFL).toInt()
        j[9] = ((counter ushr 32) and 0xFFFFFFFFL).toInt()
        j[10] = SIGMA[2]
        j[11] = loadLe32(key32, 16)
        j[12] = loadLe32(key32, 20)
        j[13] = loadLe32(key32, 24)
        j[14] = loadLe32(key32, 28)
        j[15] = SIGMA[3]

        val x = j.copyOf()
        salsa20Rounds(x)

        val out = ByteArray(64)
        for (i in 0 until 16) {
            storeLe32(out, i * 4, x[i] + j[i])
        }
        return out
    }

    private fun salsa20Rounds(x: IntArray) {
        repeat(10) {
            x[4] = x[4] xor (x[0] + x[12]).rotateLeft(7)
            x[8] = x[8] xor (x[4] + x[0]).rotateLeft(9)
            x[12] = x[12] xor (x[8] + x[4]).rotateLeft(13)
            x[0] = x[0] xor (x[12] + x[8]).rotateLeft(18)

            x[9] = x[9] xor (x[5] + x[1]).rotateLeft(7)
            x[13] = x[13] xor (x[9] + x[5]).rotateLeft(9)
            x[1] = x[1] xor (x[13] + x[9]).rotateLeft(13)
            x[5] = x[5] xor (x[1] + x[13]).rotateLeft(18)

            x[14] = x[14] xor (x[10] + x[6]).rotateLeft(7)
            x[2] = x[2] xor (x[14] + x[10]).rotateLeft(9)
            x[6] = x[6] xor (x[2] + x[14]).rotateLeft(13)
            x[10] = x[10] xor (x[6] + x[2]).rotateLeft(18)

            x[3] = x[3] xor (x[15] + x[11]).rotateLeft(7)
            x[7] = x[7] xor (x[3] + x[15]).rotateLeft(9)
            x[11] = x[11] xor (x[7] + x[3]).rotateLeft(13)
            x[15] = x[15] xor (x[11] + x[7]).rotateLeft(18)

            x[1] = x[1] xor (x[0] + x[3]).rotateLeft(7)
            x[2] = x[2] xor (x[1] + x[0]).rotateLeft(9)
            x[3] = x[3] xor (x[2] + x[1]).rotateLeft(13)
            x[0] = x[0] xor (x[3] + x[2]).rotateLeft(18)

            x[6] = x[6] xor (x[5] + x[4]).rotateLeft(7)
            x[7] = x[7] xor (x[6] + x[5]).rotateLeft(9)
            x[4] = x[4] xor (x[7] + x[6]).rotateLeft(13)
            x[5] = x[5] xor (x[4] + x[7]).rotateLeft(18)

            x[11] = x[11] xor (x[10] + x[9]).rotateLeft(7)
            x[8] = x[8] xor (x[11] + x[10]).rotateLeft(9)
            x[9] = x[9] xor (x[8] + x[11]).rotateLeft(13)
            x[10] = x[10] xor (x[9] + x[8]).rotateLeft(18)

            x[12] = x[12] xor (x[15] + x[14]).rotateLeft(7)
            x[13] = x[13] xor (x[12] + x[15]).rotateLeft(9)
            x[14] = x[14] xor (x[13] + x[12]).rotateLeft(13)
            x[15] = x[15] xor (x[14] + x[13]).rotateLeft(18)
        }
    }

    /** crypto_secretbox_easy: 返回 mac(16B) || ciphertext */
    fun secretBoxEasy(plaintext: ByteArray, nonce24: ByteArray, key32: ByteArray): ByteArray {
        require(nonce24.size == 24 && key32.size == 32)
        val subkey = hsalsa20(key32, nonce24.copyOfRange(0, 16))
        val nonce8 = nonce24.copyOfRange(16, 24)

        val block0 = salsa20Block(subkey, nonce8, 0L)
        val polyKey = block0.copyOfRange(0, 32)
        val ct = ByteArray(plaintext.size)

        val firstChunk = minOf(32, plaintext.size)
        for (i in 0 until firstChunk) {
            ct[i] = (plaintext[i].toInt() xor block0[32 + i].toInt()).toByte()
        }

        var pos = 32
        var counter = 1L
        while (pos < plaintext.size) {
            val stream = salsa20Block(subkey, nonce8, counter++)
            val len = minOf(64, plaintext.size - pos)
            for (i in 0 until len) {
                ct[pos + i] = (plaintext[pos + i].toInt() xor stream[i].toInt()).toByte()
            }
            pos += len
        }

        val tag = poly1305(polyKey, ct)
        return ByteArray(16 + ct.size).apply {
            System.arraycopy(tag, 0, this, 0, 16)
            System.arraycopy(ct, 0, this, 16, ct.size)
        }
    }

    /** crypto_secretbox_open_easy: 输入 mac(16B) || ciphertext */
    fun secretBoxOpenEasy(macAndCiphertext: ByteArray, nonce24: ByteArray, key32: ByteArray): ByteArray {
        require(nonce24.size == 24 && key32.size == 32)
        if (macAndCiphertext.size < 16) throw CryptoException("SecretBox ciphertext too short")
        val subkey = hsalsa20(key32, nonce24.copyOfRange(0, 16))
        val nonce8 = nonce24.copyOfRange(16, 24)

        val block0 = salsa20Block(subkey, nonce8, 0L)
        val polyKey = block0.copyOfRange(0, 32)
        val expectedTag = macAndCiphertext.copyOfRange(0, 16)
        val ct = macAndCiphertext.copyOfRange(16, macAndCiphertext.size)
        val actualTag = poly1305(polyKey, ct)
        if (!constantTimeEquals(expectedTag, actualTag)) {
            throw CryptoException("SecretBox MAC verification failed")
        }

        val pt = ByteArray(ct.size)
        val firstChunk = minOf(32, ct.size)
        for (i in 0 until firstChunk) {
            pt[i] = (ct[i].toInt() xor block0[32 + i].toInt()).toByte()
        }
        var pos = 32
        var counter = 1L
        while (pos < ct.size) {
            val stream = salsa20Block(subkey, nonce8, counter++)
            val len = minOf(64, ct.size - pos)
            for (i in 0 until len) {
                pt[pos + i] = (ct[pos + i].toInt() xor stream[i].toInt()).toByte()
            }
            pos += len
        }
        return pt
    }

    /** libsodium crypto_box_seal: epk(32B) || mac(16B) || ciphertext */
    fun boxSeal(plaintext: ByteArray, recipientPublicKey: ByteArray): ByteArray {
        require(recipientPublicKey.size == 32)
        val ephemeral = generateBoxKeyPair()
        val nonceInput = ByteArray(64).apply {
            System.arraycopy(ephemeral.publicKey, 0, this, 0, 32)
            System.arraycopy(recipientPublicKey, 0, this, 32, 32)
        }
        val nonce = blake2b(nonceInput, 24)
        val shared = scalarMult(ephemeral.privateKey, recipientPublicKey)
        val boxKey = hsalsa20(shared, ByteArray(16))
        val ct = secretBoxEasy(plaintext, nonce, boxKey)
        return ByteArray(32 + ct.size).apply {
            System.arraycopy(ephemeral.publicKey, 0, this, 0, 32)
            System.arraycopy(ct, 0, this, 32, ct.size)
        }
    }

    /** libsodium crypto_box_seal_open */
    fun boxSealOpen(sealed: ByteArray, myPublicKey: ByteArray, myPrivateKey: ByteArray): ByteArray {
        require(myPublicKey.size == 32 && myPrivateKey.size == 32)
        if (sealed.size < 48) throw CryptoException("SealedBox too short")
        val epk = sealed.copyOfRange(0, 32)
        val ct = sealed.copyOfRange(32, sealed.size)
        val nonceInput = ByteArray(64).apply {
            System.arraycopy(epk, 0, this, 0, 32)
            System.arraycopy(myPublicKey, 0, this, 32, 32)
        }
        val nonce = blake2b(nonceInput, 24)
        val shared = scalarMult(myPrivateKey, epk)
        val boxKey = hsalsa20(shared, ByteArray(16))
        return secretBoxOpenEasy(ct, nonce, boxKey)
    }

    // ==================== HChaCha20 / XChaCha20-Poly1305-IETF ====================

    private fun hchacha20(key32: ByteArray, nonce16: ByteArray): ByteArray {
        val x = IntArray(16)
        x[0] = SIGMA[0]
        x[1] = SIGMA[1]
        x[2] = SIGMA[2]
        x[3] = SIGMA[3]
        for (i in 0 until 8) x[4 + i] = loadLe32(key32, i * 4)
        for (i in 0 until 4) x[12 + i] = loadLe32(nonce16, i * 4)

        chacha20Rounds(x)

        val out = ByteArray(32)
        for (i in 0 until 4) storeLe32(out, i * 4, x[i])
        for (i in 0 until 4) storeLe32(out, 16 + i * 4, x[12 + i])
        return out
    }

    private fun chacha20Block(key32: ByteArray, counter: Int, nonce12: ByteArray): ByteArray {
        val j = IntArray(16)
        j[0] = SIGMA[0]
        j[1] = SIGMA[1]
        j[2] = SIGMA[2]
        j[3] = SIGMA[3]
        for (i in 0 until 8) j[4 + i] = loadLe32(key32, i * 4)
        j[12] = counter
        j[13] = loadLe32(nonce12, 0)
        j[14] = loadLe32(nonce12, 4)
        j[15] = loadLe32(nonce12, 8)

        val x = j.copyOf()
        chacha20Rounds(x)

        val out = ByteArray(64)
        for (i in 0 until 16) {
            storeLe32(out, i * 4, x[i] + j[i])
        }
        return out
    }

    private fun chacha20Rounds(x: IntArray) {
        fun qr(a: Int, b: Int, c: Int, d: Int) {
            x[a] += x[b]; x[d] = (x[d] xor x[a]).rotateLeft(16)
            x[c] += x[d]; x[b] = (x[b] xor x[c]).rotateLeft(12)
            x[a] += x[b]; x[d] = (x[d] xor x[a]).rotateLeft(8)
            x[c] += x[d]; x[b] = (x[b] xor x[c]).rotateLeft(7)
        }
        repeat(10) {
            qr(0, 4, 8, 12); qr(1, 5, 9, 13); qr(2, 6, 10, 14); qr(3, 7, 11, 15)
            qr(0, 5, 10, 15); qr(1, 6, 11, 12); qr(2, 7, 8, 13); qr(3, 4, 9, 14)
        }
    }

    private fun chacha20Xor(key32: ByteArray, initialCounter: Int, nonce12: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        var pos = 0
        var counter = initialCounter
        while (pos < data.size) {
            val stream = chacha20Block(key32, counter++, nonce12)
            val len = minOf(64, data.size - pos)
            for (i in 0 until len) {
                out[pos + i] = (data[pos + i].toInt() xor stream[i].toInt()).toByte()
            }
            pos += len
        }
        return out
    }

    private fun buildAeadMacData(aad: ByteArray, ct: ByteArray): ByteArray {
        val aadPad = (16 - (aad.size % 16)) % 16
        val ctPad = (16 - (ct.size % 16)) % 16
        val total = aad.size + aadPad + ct.size + ctPad + 16
        val buf = ByteArray(total)
        var p = 0
        System.arraycopy(aad, 0, buf, p, aad.size); p += aad.size + aadPad
        System.arraycopy(ct, 0, buf, p, ct.size); p += ct.size + ctPad
        storeLe64(buf, p, aad.size.toLong()); p += 8
        storeLe64(buf, p, ct.size.toLong())
        return buf
    }

    /** crypto_aead_xchacha20poly1305_ietf_encrypt: 返回 ciphertext || tag(16B) */
    fun xchacha20Poly1305Encrypt(
        plaintext: ByteArray,
        aad: ByteArray,
        nonce24: ByteArray,
        key32: ByteArray
    ): ByteArray {
        require(nonce24.size == 24 && key32.size == 32)
        val subkey = hchacha20(key32, nonce24.copyOfRange(0, 16))
        val ietfNonce = ByteArray(12).apply {
            System.arraycopy(nonce24, 16, this, 4, 8)
        }
        val polyKey = chacha20Block(subkey, 0, ietfNonce).copyOfRange(0, 32)
        val ct = chacha20Xor(subkey, 1, ietfNonce, plaintext)
        val tag = poly1305(polyKey, buildAeadMacData(aad, ct))
        return ByteArray(ct.size + 16).apply {
            System.arraycopy(ct, 0, this, 0, ct.size)
            System.arraycopy(tag, 0, this, ct.size, 16)
        }
    }

    /** crypto_aead_xchacha20poly1305_ietf_decrypt: 输入 ciphertext || tag(16B) */
    fun xchacha20Poly1305Decrypt(
        ciphertextAndTag: ByteArray,
        aad: ByteArray,
        nonce24: ByteArray,
        key32: ByteArray
    ): ByteArray {
        require(nonce24.size == 24 && key32.size == 32)
        if (ciphertextAndTag.size < 16) throw CryptoException("AEAD ciphertext too short")
        val subkey = hchacha20(key32, nonce24.copyOfRange(0, 16))
        val ietfNonce = ByteArray(12).apply {
            System.arraycopy(nonce24, 16, this, 4, 8)
        }
        val polyKey = chacha20Block(subkey, 0, ietfNonce).copyOfRange(0, 32)
        val ctLen = ciphertextAndTag.size - 16
        val ct = ciphertextAndTag.copyOfRange(0, ctLen)
        val expectedTag = ciphertextAndTag.copyOfRange(ctLen, ciphertextAndTag.size)
        val actualTag = poly1305(polyKey, buildAeadMacData(aad, ct))
        if (!constantTimeEquals(expectedTag, actualTag)) {
            throw CryptoException("XChaCha20-Poly1305 MAC verification failed")
        }
        return chacha20Xor(subkey, 1, ietfNonce, ct)
    }

    // ==================== Byte helpers ====================

    private fun loadLe32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun storeLe32(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v ushr 8) and 0xFF).toByte()
        b[off + 2] = ((v ushr 16) and 0xFF).toByte()
        b[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun loadLe64(b: ByteArray, off: Int): Long {
        var r = 0L
        for (i in 0 until 8) {
            r = r or ((b[off + i].toLong() and 0xFFL) shl (i * 8))
        }
        return r
    }

    private fun storeLe64(b: ByteArray, off: Int, v: Long) {
        for (i in 0 until 8) {
            b[off + i] = ((v ushr (i * 8)) and 0xFFL).toByte()
        }
    }
}

class CryptoException(message: String) : Exception(message)
class ReplayException(message: String) : Exception(message)
