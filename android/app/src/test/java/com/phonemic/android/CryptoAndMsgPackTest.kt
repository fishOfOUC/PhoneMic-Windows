package com.phonemic.android

import com.phonemic.android.crypto.CryptoException
import com.phonemic.android.crypto.NaClPrimitives
import com.phonemic.android.protocol.ConnectionTarget
import com.phonemic.android.protocol.MsgPack
import com.phonemic.android.protocol.TransferManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.charset.StandardCharsets

class CryptoAndMsgPackTest {

    private fun hex(s: String): ByteArray {
        val len = s.length
        val out = ByteArray(len / 2)
        for (i in 0 until len step 2) {
            out[i / 2] = ((Character.digit(s[i], 16) shl 4) + Character.digit(s[i + 1], 16)).toByte()
        }
        return out
    }

    // 真实由本仓库 Python PyNaCl + phonemic.tunnel.crypto + phonemic.tunnel.frame 生成的交叉验证向量
    private val pcSk = hex("0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20")
    private val pcPk = hex("07a37cbc142093c8b755dc1b10e86cb426374ad16aa853ed0bdfc0b2b86d1c7c")
    private val phoneSk = hex("2122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f40")
    private val phonePk = hex("5869aff450549732cbaaed5e5df9b30a6da31cb0e5742bad5ad4a1a768f1a67b")
    private val expectedShared = hex("a84dc7c3c8f058b1b2dc4cd1e9b5dc0a7987f88b6a9564cde3391fc421159e77")
    private val expectedSessionKey = hex("e11db3b5ea46b41c484beebe3af22eebe2bb1dcf4cda398cd93c8dd995c98df3")
    private val pySealedToPhone = hex(
        "f66b66d27cd5354d2da49d42a8d6148e937968991ebdc8c62808bae8b710cb28" +
            "8ed82d2457367e92a5773a288d6f088ab91fd95e5d0154e97987050d795ca45a" +
            "f0a0214760f1ccfb462eed46baecdbad88405172b93bd4364f2fdf46bad6ee"
    )
    private val pyPacked = hex(
        "85a474797065a473656e64a474657874afe4bda0e5a5bd50686f6e654d696321a16ecd3039a26f6bc3a3726177c4030102ff"
    )
    private val pyXcCt0 = hex(
        "d2162950d5bcb62552a36ea5f7c22c2533cc6bbfd4989b75493b6fc3a1fb7162" +
            "7769ac3e9d705631a55cc65e4cfd19a858a508fa50f38908a107c3117164f99d" +
            "0eace5b09fe9212b6566c5633eb6abda4c72b41b7c9c0a567c6e"
    )
    private val pyXcCt1 = hex(
        "3efde3d7283cb0e67649466f3ba9b52193f555cc5074be7b8fd39c2a255f752b" +
            "af14a8f8383fca2c031c12e5cc370b5d809b4108"
    )
    private val pyXsCt0 = hex(
        "e4fb5f56f2bd77b0077f5ce6b8c542a830c8dc6de54219fbf995ad4a9191b9d2" +
            "fd0991a4c7cde67ecb0619668bbecf1c621fd8c94cfdb20547fc02f5e229a9ed" +
            "f926e6c2a4ad1683a37ef995c20689e13335fa493f425ebc7a8636a5260d3d07e70e"
    )
    private val pyXsCt1 = hex(
        "ed2bc858d48d0c9843992dc4f516ca95d923c271a3b791a5ef5e15a93913d481" +
            "acbc9b929642909921d96c31706b5f465b050e6b8c8794f4a9b7a919"
    )

    @Test
    fun testX25519AndBlake2bMatchPythonPyNaCl() {
        assertArrayEquals(pcPk, NaClPrimitives.scalarMultBase(pcSk))
        assertArrayEquals(phonePk, NaClPrimitives.scalarMultBase(phoneSk))
        val shared = NaClPrimitives.scalarMult(phoneSk, pcPk)
        assertArrayEquals(expectedShared, shared)
        val sessionKey = NaClPrimitives.blake2b(shared, 32)
        assertArrayEquals(expectedSessionKey, sessionKey)
    }

    @Test
    fun testSealedBoxInteropWithPython() {
        val opened = NaClPrimitives.boxSealOpen(pySealedToPhone, phonePk, phoneSk)
        assertEquals(
            """{"pin":"4829","nonce":"AAAAAAAAAAAAAAAAAAAAAA"}""",
            String(opened, StandardCharsets.UTF_8)
        )

        val roundTrip = NaClPrimitives.boxSeal("hello-phonemic".toByteArray(), pcPk)
        val decrypted = NaClPrimitives.boxSealOpen(roundTrip, pcPk, pcSk)
        assertEquals("hello-phonemic", String(decrypted, StandardCharsets.UTF_8))
    }

    @Test
    fun testMsgPackInteropWithPython() {
        val decoded = MsgPack.decodeMap(pyPacked)
        assertEquals("send", decoded["type"])
        assertEquals("你好PhoneMic!", decoded["text"])
        assertEquals(12345L, decoded["n"])
        assertEquals(true, decoded["ok"])
        assertArrayEquals(byteArrayOf(1, 2, -1), decoded["raw"] as ByteArray)

        val reEncoded = MsgPack.encode(
            linkedMapOf(
                "type" to "send",
                "text" to "你好PhoneMic!",
                "n" to 12345,
                "ok" to true,
                "raw" to byteArrayOf(1, 2, -1)
            )
        )
        assertArrayEquals(pyPacked, reEncoded)
    }

    @Test
    fun testXChaCha20ProviderInteropWithPython() {
        val aad0 = ByteArray(8)
        val aad1 = ByteArray(8).apply { this[7] = 1 }

        val pt0 = NaClPrimitives.xchacha20Poly1305Decrypt(
            pyXcCt0.copyOfRange(24, pyXcCt0.size),
            aad0,
            pyXcCt0.copyOfRange(0, 24),
            expectedSessionKey
        )
        assertArrayEquals(pyPacked, pt0)

        val pt1 = NaClPrimitives.xchacha20Poly1305Decrypt(
            pyXcCt1.copyOfRange(24, pyXcCt1.size),
            aad1,
            pyXcCt1.copyOfRange(0, 24),
            expectedSessionKey
        )
        assertEquals("second-frame", String(pt1, StandardCharsets.UTF_8))

        // 重放检测：seq 不匹配必须抛出 CryptoException
        try {
            NaClPrimitives.xchacha20Poly1305Decrypt(
                pyXcCt0.copyOfRange(24, pyXcCt0.size),
                aad1,
                pyXcCt0.copyOfRange(0, 24),
                expectedSessionKey
            )
            fail("Expected MAC failure on wrong seq AAD")
        } catch (_: CryptoException) {
            // expected
        }
    }

    @Test
    fun testXSalsa20SecretBoxInteropWithPython() {
        val pt0WithSeq = NaClPrimitives.secretBoxOpenEasy(
            pyXsCt0.copyOfRange(24, pyXsCt0.size),
            pyXsCt0.copyOfRange(0, 24),
            expectedSessionKey
        )
        assertArrayEquals(ByteArray(8), pt0WithSeq.copyOfRange(0, 8))
        assertArrayEquals(pyPacked, pt0WithSeq.copyOfRange(8, pt0WithSeq.size))

        val pt1WithSeq = NaClPrimitives.secretBoxOpenEasy(
            pyXsCt1.copyOfRange(24, pyXsCt1.size),
            pyXsCt1.copyOfRange(0, 24),
            expectedSessionKey
        )
        assertEquals(1.toByte(), pt1WithSeq[7])
        assertEquals("second-frame", String(pt1WithSeq.copyOfRange(8, pt1WithSeq.size), StandardCharsets.UTF_8))
    }

    @Test
    fun testConnectionTargetParser() {
        val lanTofu = ConnectionTarget.parse("192.168.1.50")
        assertNotNull(lanTofu)
        assertEquals("ws://192.168.1.50:12000/ws", lanTofu!!.wsUrl)
        assertFalse(lanTofu.isUrlFragmentAuth)

        val lanQr = ConnectionTarget.parse("http://10.0.0.5:12000/abcDEF/#k=myPubKey&a=xchacha20,xsalsa20")
        assertNotNull(lanQr)
        assertEquals("ws://10.0.0.5:12000/abcDEF/ws", lanQr!!.wsUrl)
        assertTrue(lanQr.isUrlFragmentAuth)
        assertEquals("myPubKey", lanQr.fragmentPublicKeyB64)
        assertEquals(listOf("xchacha20", "xsalsa20"), lanQr.offeredAlgorithms)

        val cfQr = ConnectionTarget.parse("https://demo.trycloudflare.com/xyz/#k=cfKey&a=xchacha20")
        assertNotNull(cfQr)
        assertEquals("wss://demo.trycloudflare.com/xyz/ws", cfQr!!.wsUrl)
        assertTrue(cfQr.isCloudflare)
        assertTrue(cfQr.isTls)
    }

    @Test
    fun testAdaptiveChunkSizeMatchesWireProtocol() {
        val lanMax = TransferManager.LAN_CHUNK_MAX
        val cfMax = TransferManager.CF_CHUNK_MAX
        val serverMax = 16L * 1024 * 1024

        // LAN: 100KB -> 256KB, 3MB -> 256KB, 6MB -> 512KB, 15MB -> 1MB
        assertEquals(256 * 1024, TransferManager.pickChunkSize(100L * 1024, lanMax, serverMax))
        assertEquals(256 * 1024, TransferManager.pickChunkSize(3L * 1024 * 1024, lanMax, serverMax))
        assertEquals(512 * 1024, TransferManager.pickChunkSize(6L * 1024 * 1024, lanMax, serverMax))
        assertEquals(1024 * 1024, TransferManager.pickChunkSize(15L * 1024 * 1024, lanMax, serverMax))

        // Cloudflare: always 256KB
        assertEquals(256 * 1024, TransferManager.pickChunkSize(100L * 1024 * 1024, cfMax, serverMax))

        // Server-narrowed max_frame_size (600KB - 64KB reserve = 536KB)
        assertEquals(536 * 1024, TransferManager.pickChunkSize(15L * 1024 * 1024, lanMax, 600L * 1024))
    }
}
