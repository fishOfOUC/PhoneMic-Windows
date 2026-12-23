package com.phonemic.android.protocol

import java.net.URI

/**
 * 解析后的 PhoneMic PC 端连接目标。
 *
 * 兼容所有 PhoneMic 入口格式：
 * - LAN TOFU:         http://192.168.1.10:12000
 * - LAN 扫码加密:      http://192.168.1.10:12000/<secret>/#k=<pubkey>&a=xchacha20,xsalsa20
 * - Cloudflare 隧道:   https://xxx.trycloudflare.com/<secret>/#k=<pubkey>&a=xchacha20,xsalsa20
 * - 手动快捷输入:      192.168.1.10:12000 或 192.168.1.10（默认端口 12000）
 */
data class ConnectionTarget(
    val id: String,
    val displayName: String,
    val rawUrl: String,
    val wsUrl: String,
    val host: String,
    val port: Int?,
    val isTls: Boolean,
    val isCloudflare: Boolean,
    val fragmentPublicKeyB64: String?,
    val offeredAlgorithms: List<String>
) {
    val isUrlFragmentAuth: Boolean get() = !fragmentPublicKeyB64.isNullOrBlank()

    companion object {
        private val DEFAULT_ALGOS = listOf("xchacha20", "xsalsa20")

        fun parse(input: String): ConnectionTarget? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null

            val normalized = when {
                trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                trimmed.startsWith("ws://", ignoreCase = true) ->
                    "http://" + trimmed.substring(5)
                trimmed.startsWith("wss://", ignoreCase = true) ->
                    "https://" + trimmed.substring(6)
                else -> {
                    val hasPort = trimmed.substringBefore("/").contains(":")
                    if (hasPort) "http://$trimmed" else "http://$trimmed:12000"
                }
            }

            val uri = runCatching { URI(normalized) }.getOrNull() ?: return null
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
            val isTls = uri.scheme.equals("https", ignoreCase = true)
            val port = if (uri.port > 0) uri.port else null
            val wsScheme = if (isTls) "wss" else "ws"

            val rawPath = (uri.rawPath ?: "").trimEnd('/')
            val wsPath = when {
                rawPath.isEmpty() -> "/ws"
                rawPath.endsWith("/ws") -> rawPath
                else -> "$rawPath/ws"
            }

            val authority = if (port != null) "$host:$port" else host
            val wsUrl = "$wsScheme://$authority$wsPath"

            var keyB64: String? = null
            var algos: List<String> = DEFAULT_ALGOS
            val fragment = uri.rawFragment
            if (!fragment.isNullOrBlank()) {
                for (part in fragment.split("&")) {
                    val idx = part.indexOf('=')
                    if (idx <= 0) continue
                    val k = part.substring(0, idx)
                    val v = part.substring(idx + 1)
                    when (k) {
                        "k" -> if (v.isNotBlank()) keyB64 = v
                        "a" -> {
                            val parsed = v.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                            if (parsed.isNotEmpty()) algos = parsed
                        }
                    }
                }
            }

            val isCloudflare = host.endsWith(".trycloudflare.com", ignoreCase = true)
            val id = authority.lowercase()
            val displayName = if (isCloudflare) {
                "Cloudflare 隧道"
            } else {
                authority
            }

            return ConnectionTarget(
                id = id,
                displayName = displayName,
                rawUrl = normalized,
                wsUrl = wsUrl,
                host = host,
                port = port,
                isTls = isTls,
                isCloudflare = isCloudflare,
                fragmentPublicKeyB64 = keyB64,
                offeredAlgorithms = algos
            )
        }
    }
}
