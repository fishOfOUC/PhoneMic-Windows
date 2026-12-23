package com.phonemic.android.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets

data class DiscoveredPc(
    val name: String,
    val ip: String,
    val port: Int,
    val authMethod: String, // "tofu" | "auto" | "url_fragment"
    val pubFingerprint: String
) {
    val authority: String get() = "$ip:$port"
    val baseUrl: String get() = "http://$ip:$port"
}

/**
 * 零依赖局域网 UDP 自动发现客户端（仅在打开「连接电脑」面板时按需运行，冷启动 0 开销）。
 */
object LanDiscovery {
    private const val DISCOVERY_PORT = 12001
    private val DISCOVER_PAYLOAD = """{"magic":"PHONEMIC_DISCOVER_V1"}""".toByteArray(StandardCharsets.UTF_8)

    suspend fun scan(timeoutMs: Int = 900): List<DiscoveredPc> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, DiscoveredPc>()
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 250
            }

            // 发送到全局广播及各活跃 IPv4 网卡的子网广播地址
            val targets = LinkedHashSet<InetAddress>()
            runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    for (ia in iface.interfaceAddresses) {
                        ia.broadcast?.let { targets.add(it) }
                    }
                }
            }

            for (addr in targets) {
                runCatching {
                    val packet = DatagramPacket(DISCOVER_PAYLOAD, DISCOVER_PAYLOAD.size, addr, DISCOVERY_PORT)
                    socket.send(packet)
                }
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(1024)
            while (System.currentTimeMillis() < deadline) {
                val recv = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(recv)
                    val text = String(recv.data, 0, recv.length, StandardCharsets.UTF_8)
                    val obj = JSONObject(text)
                    if (obj.optString("magic") != "PHONEMIC_HERE_V1") continue
                    val ip = obj.optString("ip").ifBlank { recv.address.hostAddress.orEmpty() }
                    val port = obj.optInt("port", 12000)
                    if (ip.isBlank() || port <= 0) continue
                    val pc = DiscoveredPc(
                        name = obj.optString("name", ip).ifBlank { ip },
                        ip = ip,
                        port = port,
                        authMethod = obj.optString("auth_method", "tofu"),
                        pubFingerprint = obj.optString("pub_fp", "")
                    )
                    found[pc.authority] = pc
                } catch (_: SocketTimeoutException) {
                    // keep waiting until deadline
                } catch (_: Exception) {
                    // ignore malformed packets
                }
            }
        } catch (_: Exception) {
            // ignore network errors
        } finally {
            socket?.close()
        }
        found.values.toList()
    }
}
