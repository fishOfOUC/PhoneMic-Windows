package com.phonemic.android.crypto

import com.phonemic.android.protocol.MsgPack
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * 加密提供者接口（与 Python phonemic/tunnel/crypto/base.py 及 mobile.html crypto_providers.js 同构）。
 */
interface CryptoProvider {
    val algorithmName: String
    val phonePublicKey: ByteArray
    val phonePrivateKey: ByteArray

    fun setPcPublicKey(rawBytes: ByteArray?)
    fun makeAuthData(): ByteArray?
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray): ByteArray
    fun reset()
}

private fun seqToBe8(seq: Long): ByteArray = ByteArray(8).apply {
    var v = seq
    for (i in 7 downTo 0) {
        this[i] = (v and 0xFFL).toByte()
        v = v ushr 8
    }
}

private fun seqFromBe8(bytes: ByteArray): Long {
    var v = 0L
    for (i in 0 until 8) {
        v = (v shl 8) or (bytes[i].toLong() and 0xFFL)
    }
    return v
}

object Base64Url {
    fun encode(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun decode(str: String): ByteArray {
        val clean = str.trim()
        val padded = when (clean.length % 4) {
            2 -> "$clean=="
            3 -> "$clean="
            else -> clean
        }
        return Base64.getUrlDecoder().decode(padded)
    }
}

abstract class BaseSodiumProvider(
    override val algorithmName: String
) : CryptoProvider {

    private val keyPair = NaClPrimitives.generateBoxKeyPair()
    override val phonePublicKey: ByteArray get() = keyPair.publicKey
    override val phonePrivateKey: ByteArray get() = keyPair.privateKey

    private var pcPublicKeyRaw: ByteArray? = null
    private var sharedKey: ByteArray? = null
    protected var txSeq: Long = 0L
    protected var rxSeq: Long = 0L

    override fun setPcPublicKey(rawBytes: ByteArray?) {
        pcPublicKeyRaw = rawBytes?.copyOf()
        sharedKey = null
    }

    protected fun deriveSessionKey(): ByteArray {
        sharedKey?.let { return it }
        val pcPk = pcPublicKeyRaw ?: throw CryptoException("PC public key not set")
        val shared = NaClPrimitives.scalarMult(phonePrivateKey, pcPk)
        return NaClPrimitives.blake2b(shared, 32).also { sharedKey = it }
    }

    override fun makeAuthData(): ByteArray? {
        val pcPk = pcPublicKeyRaw ?: return null
        val pkB64 = Base64Url.encode(phonePublicKey)
        val innerJson = """{"algo":"$algorithmName","pk":"$pkB64"}"""
        return NaClPrimitives.boxSeal(innerJson.toByteArray(StandardCharsets.UTF_8), pcPk)
    }

    override fun reset() {
        txSeq = 0L
        rxSeq = 0L
    }
}

/**
 * XChaCha20-Poly1305 AEAD 提供者（AAD 承载 8 字节大端 seq）。
 * 线上布局：nonce(24B) || ciphertext || tag(16B)
 */
class XChaCha20Provider : BaseSodiumProvider("xchacha20") {
    override fun encrypt(plaintext: ByteArray): ByteArray {
        val key = deriveSessionKey()
        val nonce = NaClPrimitives.randomBytes(24)
        val aad = seqToBe8(txSeq++)
        val ctAndTag = NaClPrimitives.xchacha20Poly1305Encrypt(plaintext, aad, nonce, key)
        return ByteArray(24 + ctAndTag.size).apply {
            System.arraycopy(nonce, 0, this, 0, 24)
            System.arraycopy(ctAndTag, 0, this, 24, ctAndTag.size)
        }
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        if (ciphertext.size < 24 + 16) throw CryptoException("XChaCha20 frame too short")
        val key = deriveSessionKey()
        val nonce = ciphertext.copyOfRange(0, 24)
        val ctAndTag = ciphertext.copyOfRange(24, ciphertext.size)
        val aad = seqToBe8(rxSeq)
        val pt = NaClPrimitives.xchacha20Poly1305Decrypt(ctAndTag, aad, nonce, key)
        rxSeq++
        return pt
    }
}

/**
 * XSalsa20-Poly1305 提供者（8 字节大端 seq 前置到明文）。
 * 线上布局：nonce(24B) || mac(16B) || ciphertext(seq(8B) || plaintext)
 */
class NaClBoxProvider : BaseSodiumProvider("xsalsa20") {
    override fun encrypt(plaintext: ByteArray): ByteArray {
        val key = deriveSessionKey()
        val nonce = NaClPrimitives.randomBytes(24)
        val seqBytes = seqToBe8(txSeq++)
        val body = ByteArray(8 + plaintext.size).apply {
            System.arraycopy(seqBytes, 0, this, 0, 8)
            System.arraycopy(plaintext, 0, this, 8, plaintext.size)
        }
        val macAndCt = NaClPrimitives.secretBoxEasy(body, nonce, key)
        return ByteArray(24 + macAndCt.size).apply {
            System.arraycopy(nonce, 0, this, 0, 24)
            System.arraycopy(macAndCt, 0, this, 24, macAndCt.size)
        }
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        if (ciphertext.size < 24 + 16) throw CryptoException("SecretBox frame too short")
        val key = deriveSessionKey()
        val nonce = ciphertext.copyOfRange(0, 24)
        val macAndCt = ciphertext.copyOfRange(24, ciphertext.size)
        val body = NaClPrimitives.secretBoxOpenEasy(macAndCt, nonce, key)
        if (body.size < 8) throw CryptoException("SecretBox payload missing seq")
        val seq = seqFromBe8(body)
        if (seq != rxSeq) {
            throw ReplayException("Replay detected: seq $seq != expected $rxSeq")
        }
        rxSeq++
        return body.copyOfRange(8, body.size)
    }
}

enum class AuthMode {
    URL_FRAGMENT,
    TOFU_FIRST,
    TOFU_RECONNECT
}

/**
 * 单连接 E2EE 握手与加解密状态机（与 mobile.html SecureClient 完全对齐）。
 */
class SecureSessionClient(
    offeredAlgorithms: List<String>,
    fragmentPublicKeyB64: String?,
    storedTofuPublicKeyB64: String?
) {
    val selectedAlgorithm: String
    val provider: CryptoProvider
    var authMode: AuthMode
        private set
    var pcPublicKeyB64: String? = null
        private set

    var awaitingSealedPin: Boolean = false
        private set
    var awaitingTofuApproval: Boolean = false
        private set
    var assignedPin: String? = null
        private set
    private var tofuNonce: ByteArray? = null

    var isAuthenticated: Boolean = false
        private set

    init {
        val supported = listOf("xchacha20", "xsalsa20")
        selectedAlgorithm = offeredAlgorithms.firstOrNull { it in supported }
            ?: throw CryptoException("No common algorithm in $offeredAlgorithms")
        provider = when (selectedAlgorithm) {
            "xchacha20" -> XChaCha20Provider()
            "xsalsa20" -> NaClBoxProvider()
            else -> throw CryptoException("Unsupported algorithm: $selectedAlgorithm")
        }

        if (!fragmentPublicKeyB64.isNullOrBlank()) {
            val raw = Base64Url.decode(fragmentPublicKeyB64)
            if (raw.size != 32) throw CryptoException("Invalid fragment PC public key length")
            pcPublicKeyB64 = fragmentPublicKeyB64
            provider.setPcPublicKey(raw)
            authMode = AuthMode.URL_FRAGMENT
        } else if (!storedTofuPublicKeyB64.isNullOrBlank()) {
            val raw = runCatching { Base64Url.decode(storedTofuPublicKeyB64) }.getOrNull()
            if (raw != null && raw.size == 32) {
                pcPublicKeyB64 = storedTofuPublicKeyB64
                provider.setPcPublicKey(raw)
                authMode = AuthMode.TOFU_RECONNECT
            } else {
                authMode = AuthMode.TOFU_FIRST
            }
        } else {
            authMode = AuthMode.TOFU_FIRST
        }
    }

    /** 构造第一步明文 auth 帧（返回待发 WS binary 字节） */
    fun makeAuthFrame(): ByteArray {
        provider.reset()
        isAuthenticated = false
        return if (authMode == AuthMode.TOFU_FIRST) {
            assignedPin = null
            tofuNonce = null
            awaitingSealedPin = true
            awaitingTofuApproval = false
            MsgPack.encode(
                mapOf(
                    "type" to "auth",
                    "algo" to selectedAlgorithm,
                    "pk" to provider.phonePublicKey
                )
            )
        } else {
            val sealed = provider.makeAuthData()
                ?: throw CryptoException("Missing PC public key for sealed auth")
            MsgPack.encode(
                mapOf(
                    "type" to "auth",
                    "data" to sealed
                )
            )
        }
    }

    /** TOFU 首次第 1.5 步：解封 PC 下发的 4 位识别码 + nonce */
    fun receiveSealedPin(rawBytes: ByteArray): String {
        val frame = MsgPack.decodeMap(rawBytes)
        if (frame["type"] != "sealed") {
            throw CryptoException("Expected sealed frame, got ${frame["type"]}")
        }
        val data = frame["data"] as? ByteArray
            ?: throw CryptoException("Missing sealed data bytes")
        val plainJson = String(
            NaClPrimitives.boxSealOpen(data, provider.phonePublicKey, provider.phonePrivateKey),
            StandardCharsets.UTF_8
        )
        val pin = extractJsonString(plainJson, "pin")
            ?: throw CryptoException("Missing pin in sealed payload")
        val nonceB64 = extractJsonString(plainJson, "nonce")
            ?: throw CryptoException("Missing nonce in sealed payload")
        if (!pin.matches(Regex("^\\d{4}$"))) {
            throw CryptoException("Malformed pin: $pin")
        }
        assignedPin = pin
        tofuNonce = Base64Url.decode(nonceB64)
        awaitingSealedPin = false
        awaitingTofuApproval = true
        return pin
    }

    /**
     * 处理 auth_challenge 并生成加密的 auth_proof 线上字节。
     * 返回 Pair(proofBytes, newlyApprovedPcPublicKeyB64OrNull)
     */
    fun handleChallengeAndMakeProof(rawBytes: ByteArray): Pair<ByteArray, String?> {
        if (authMode == AuthMode.TOFU_FIRST && awaitingTofuApproval) {
            val frame = MsgPack.decodeMap(rawBytes)
            if (frame["type"] != "auth_challenge") {
                throw CryptoException("Expected TOFU auth_challenge, got ${frame["type"]}")
            }
            val data = frame["data"] as? ByteArray
                ?: throw CryptoException("Missing TOFU auth_challenge data")
            val plainJson = String(
                NaClPrimitives.boxSealOpen(data, provider.phonePublicKey, provider.phonePrivateKey),
                StandardCharsets.UTF_8
            )
            val pkB64 = extractJsonString(plainJson, "pk")
                ?: throw CryptoException("Missing pk in TOFU challenge")
            val nonceB64 = extractJsonString(plainJson, "nonce")
                ?: throw CryptoException("Missing nonce in TOFU challenge")
            val pcPk = Base64Url.decode(pkB64)
            val nonce = Base64Url.decode(nonceB64)
            val expectedNonce = tofuNonce
                ?: throw CryptoException("Missing sealed pin nonce")
            if (!NaClPrimitives.constantTimeEquals(nonce, expectedNonce)) {
                throw CryptoException("TOFU challenge nonce mismatch")
            }
            provider.setPcPublicKey(pcPk)
            provider.reset()
            pcPublicKeyB64 = pkB64
            authMode = AuthMode.TOFU_RECONNECT
            awaitingTofuApproval = false
            isAuthenticated = true
            val proof = encryptFrame(mapOf("type" to "auth_proof", "nonce" to nonce))
            return proof to pkB64
        }

        val msg = decryptFrame(rawBytes)
        if (msg["type"] != "auth_challenge") {
            throw CryptoException("Unexpected handshake frame: ${msg["type"]}")
        }
        val nonce = msg["nonce"] as? ByteArray
            ?: throw CryptoException("Missing nonce in auth_challenge")
        isAuthenticated = true
        val proof = encryptFrame(mapOf("type" to "auth_proof", "nonce" to nonce))
        return proof to null
    }

    fun encryptFrame(message: Map<String, Any?>): ByteArray {
        return provider.encrypt(MsgPack.encode(message))
    }

    fun decryptFrame(rawBytes: ByteArray): Map<String, Any?> {
        val plain = provider.decrypt(rawBytes)
        return MsgPack.decodeMap(plain)
    }

    /** 极简安全 JSON 字符串字段提取（仅用于固定的 {"pin":"...","nonce":"..."} / {"pk":"...","nonce":"..."}） */
    private fun extractJsonString(json: String, key: String): String? {
        val regex = Regex(""""$key"\s*:\s*"([^"\\]*)"""")
        return regex.find(json)?.groupValues?.get(1)
    }
}
