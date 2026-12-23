package com.phonemic.android.protocol

import com.phonemic.android.crypto.AuthMode
import com.phonemic.android.crypto.CryptoException
import com.phonemic.android.crypto.SecureSessionClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class QuickActionItem(
    val keys: String,
    val label: String,
    val tone: String = "neutral"
)

data class MobileConfig(
    val maxRecords: Int = 20,
    val sendMode: String = "", // "" | "auto" | "manual"
    val showClearBtn: Boolean = true,
    val showQuickBar: Boolean = false,
    val quickActions: List<QuickActionItem> = emptyList(),
    val resendConfirm: Boolean = true,
    val maxFrameSize: Long = 16L * 1024 * 1024
)

data class AckEvent(
    val ref: String,
    val id: Int,
    val action: String,
    val n: Int?,
    val received: Long
)

sealed interface TransferSignal {
    data class Ack(val event: AckEvent) : TransferSignal
    data class Hello(val token: Int) : TransferSignal
    data class ServerError(val code: String, val message: String) : TransferSignal
    data object SocketClosed : TransferSignal
}

sealed interface ConnectionState {
    data object Idle : ConnectionState
    data class Connecting(val target: ConnectionTarget, val silent: Boolean = false) : ConnectionState
    data class AwaitingApproval(val target: ConnectionTarget, val pin: String) : ConnectionState
    data class Connected(
        val target: ConnectionTarget,
        val algorithm: String,
        val rttMs: Long? = null
    ) : ConnectionState
    data class Disconnected(
        val target: ConnectionTarget?,
        val reason: String,
        val needsRescan: Boolean = false
    ) : ConnectionState
}

/**
 * PhoneMic 原生 WebSocket 客户端（严格实现 wire-protocol.md v1）。
 *
 * 特性：
 * - OkHttp 懒加载（首次连接时在 IO 线程初始化，冷启动 0 阻塞）
 * - 100% Binary MessagePack + E2EE（URL fragment / TOFU 首次 / TOFU 重连）
 * - 关闭原生 WS ping，采用协议级双向 ping/pong 心跳探活
 * - TOFU 旧密钥自动失效降级重试，避免 PC 重启后卡死
 * - 前台恢复瞬时探活 / 静默重连
 */
class PhoneMicClient(
    private val tofuKeyProvider: (deviceId: String) -> String?,
    private val onTofuKeySaved: (deviceId: String, pkB64: String?) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 懒加载 OkHttpClient，绝不在主线程初始化
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            // 协议规定禁用原生 WS ping/pong，统一走应用层 ping/pong
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _mobileConfig = MutableStateFlow(MobileConfig())
    val mobileConfig: StateFlow<MobileConfig> = _mobileConfig.asStateFlow()

    private val _transferSignals = MutableSharedFlow<TransferSignal>(extraBufferCapacity = 64)
    val transferSignals: SharedFlow<TransferSignal> = _transferSignals.asSharedFlow()

    val isCloudflareLink: Boolean
        get() = activeTarget?.isCloudflare == true

    fun queuedBytes(): Long = activeSocket?.queueSize() ?: 0L

    @Volatile
    private var activeTarget: ConnectionTarget? = null

    @Volatile
    private var activeSocket: WebSocket? = null

    @Volatile
    private var activeSession: SecureSessionClient? = null

    @Volatile
    private var autoReconnectEnabled = false

    @Volatile
    private var isInForeground = true

    private val socketSeq = AtomicInteger(0)
    private val pingSeq = AtomicInteger(0)
    private val lastRxAt = AtomicLong(0L)
    private val lastPingSentAt = AtomicLong(0L)
    private val probeMissCount = AtomicInteger(0)

    private var reconnectAttempts = 0
    private var reconnectJob: Job? = null
    private var probeJob: Job? = null
    private var handshakeTimeoutJob: Job? = null
    private var tofuFallbackAttempted = false

    fun connect(target: ConnectionTarget, silent: Boolean = false) {
        activeTarget = target
        autoReconnectEnabled = true
        tofuFallbackAttempted = false
        reconnectAttempts = 0
        reconnectJob?.cancel()
        openSocket(target, silent = silent)
    }

    fun disconnect(clearTarget: Boolean = false) {
        autoReconnectEnabled = false
        reconnectJob?.cancel()
        probeJob?.cancel()
        handshakeTimeoutJob?.cancel()
        val old = activeSocket
        activeSocket = null
        activeSession = null
        socketSeq.incrementAndGet()
        old?.close(1000, "user_disconnect")
        if (clearTarget) {
            activeTarget = null
            _connectionState.value = ConnectionState.Idle
        } else {
            _connectionState.value = ConnectionState.Disconnected(
                target = activeTarget,
                reason = "已手动断开"
            )
        }
    }

    fun onForegroundChanged(foreground: Boolean) {
        isInForeground = foreground
        if (!foreground) return

        val state = _connectionState.value
        val target = activeTarget ?: return
        when (state) {
            is ConnectionState.Connected -> {
                // 回前台立即发一次应用层探针，5s 无回直接静默重连
                scope.launch {
                    val sentAt = System.currentTimeMillis()
                    lastPingSentAt.set(sentAt)
                    val seq = pingSeq.incrementAndGet()
                    if (!sendEncrypted(mapOf("type" to "ping", "t" to seq))) {
                        dropAndSilentReconnect()
                        return@launch
                    }
                    delay(5_000L)
                    if (isInForeground && lastRxAt.get() < sentAt && _connectionState.value is ConnectionState.Connected) {
                        dropAndSilentReconnect()
                    }
                }
            }
            is ConnectionState.Disconnected -> {
                if (autoReconnectEnabled && !state.needsRescan) {
                    reconnectAttempts = 0
                    reconnectJob?.cancel()
                    openSocket(target, silent = true)
                }
            }
            else -> Unit
        }
    }

    fun sendPreview(text: String): Boolean =
        sendEncrypted(mapOf("type" to "preview", "text" to text))

    fun sendText(text: String): Boolean =
        sendEncrypted(mapOf("type" to "send", "text" to text))

    fun sendKey(keys: String): Boolean =
        sendEncrypted(mapOf("type" to "key", "keys" to keys))

    fun sendMouse(action: String, dx: Int? = null, dy: Int? = null, btn: String? = null, delta: Int? = null): Boolean {
        val frame = LinkedHashMap<String, Any?>(5)
        frame["type"] = "mouse"
        frame["a"] = action
        if (dx != null) frame["dx"] = dx
        if (dy != null) frame["dy"] = dy
        if (btn != null) frame["btn"] = btn
        if (delta != null) frame["delta"] = delta
        return sendEncrypted(frame)
    }

    fun sendHello(token: Int): Boolean =
        sendEncrypted(mapOf("type" to "hello", "t" to token))

    fun sendTransferFrame(frame: Map<String, Any?>): Boolean =
        sendEncrypted(frame)

    fun sendConfig(key: String, value: Any): Boolean =
        sendEncrypted(mapOf("type" to "config", "key" to key, "value" to value))

    @Synchronized
    private fun sendEncrypted(payload: Map<String, Any?>): Boolean {
        val ws = activeSocket ?: return false
        val session = activeSession ?: return false
        if (!session.isAuthenticated) return false
        return runCatching {
            val encrypted = session.encryptFrame(payload)
            ws.send(ByteString.of(*encrypted))
        }.getOrDefault(false)
    }

    private fun openSocket(target: ConnectionTarget, silent: Boolean) {
        val mySeq = socketSeq.incrementAndGet()
        probeJob?.cancel()
        handshakeTimeoutJob?.cancel()

        val previous = activeSocket
        activeSocket = null
        activeSession = null
        previous?.cancel()

        if (!silent || _connectionState.value !is ConnectionState.Connected) {
            _connectionState.value = ConnectionState.Connecting(target, silent = silent)
        }

        scope.launch {
            val storedTofuKey = if (target.isUrlFragmentAuth) null else tofuKeyProvider(target.id)
            val session = try {
                SecureSessionClient(
                    offeredAlgorithms = target.offeredAlgorithms,
                    fragmentPublicKeyB64 = target.fragmentPublicKeyB64,
                    storedTofuPublicKeyB64 = storedTofuKey
                )
            } catch (e: Exception) {
                if (socketSeq.get() == mySeq) {
                    autoReconnectEnabled = false
                    _connectionState.value = ConnectionState.Disconnected(
                        target = target,
                        reason = "二维码或密钥格式无效：${e.message}",
                        needsRescan = true
                    )
                }
                return@launch
            }

            if (socketSeq.get() != mySeq) return@launch
            activeSession = session

            val request = Request.Builder()
                .url(target.wsUrl)
                .header("User-Agent", "PhoneMic-Android/0.1")
                .build()

            val ws = httpClient.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (socketSeq.get() != mySeq) {
                        webSocket.cancel()
                        return
                    }
                    lastRxAt.set(System.currentTimeMillis())
                    probeMissCount.set(0)

                    try {
                        val authBytes = session.makeAuthFrame()
                        webSocket.send(ByteString.of(*authBytes))
                        startHandshakeTimeout(mySeq, session.authMode == AuthMode.TOFU_FIRST)
                    } catch (e: Exception) {
                        webSocket.close(1000, "auth_encode_failed")
                        handleDisconnect(mySeq, target, "握手初始化失败：${e.message}", stopReconnect = true)
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (socketSeq.get() != mySeq) return
                    lastRxAt.set(System.currentTimeMillis())
                    probeMissCount.set(0)
                    handleBinaryMessage(mySeq, webSocket, session, target, bytes.toByteArray())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (socketSeq.get() != mySeq) return
                    // 协议只使用 binary 帧
                    webSocket.close(1003, "binary_only")
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    if (socketSeq.get() != mySeq) return
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (socketSeq.get() != mySeq) return
                    handleCloseCode(mySeq, target, session, code, reason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (socketSeq.get() != mySeq) return
                    val msg = t.message?.take(60) ?: "网络连接中断"
                    handleDisconnect(mySeq, target, "连接失败：$msg", stopReconnect = false)
                }
            })

            activeSocket = ws
        }
    }

    private fun startHandshakeTimeout(mySeq: Int, isTofuFirst: Boolean) {
        handshakeTimeoutJob?.cancel()
        val timeoutMs = if (isTofuFirst) 35_000L else 10_000L
        handshakeTimeoutJob = scope.launch {
            delay(timeoutMs)
            if (socketSeq.get() == mySeq && activeSession?.isAuthenticated != true) {
                activeSocket?.cancel()
                val target = activeTarget
                handleDisconnect(
                    mySeq,
                    target,
                    if (isTofuFirst) "电脑端审批超时，请重试" else "握手超时，正在重试",
                    stopReconnect = isTofuFirst
                )
            }
        }
    }

    private fun handleBinaryMessage(
        mySeq: Int,
        ws: WebSocket,
        session: SecureSessionClient,
        target: ConnectionTarget,
        raw: ByteArray
    ) {
        if (!session.isAuthenticated) {
            if (session.awaitingSealedPin) {
                try {
                    val pin = session.receiveSealedPin(raw)
                    _connectionState.value = ConnectionState.AwaitingApproval(target, pin)
                } catch (e: Exception) {
                    ws.close(1000, "invalid_sealed_pin")
                    handleDisconnect(mySeq, target, "识别码校验失败", stopReconnect = true)
                }
                return
            }

            try {
                val (proofBytes, newlyApprovedPk) = session.handleChallengeAndMakeProof(raw)
                if (newlyApprovedPk != null) {
                    onTofuKeySaved(target.id, newlyApprovedPk)
                }
                ws.send(ByteString.of(*proofBytes))
                handshakeTimeoutJob?.cancel()
                reconnectAttempts = 0
                tofuFallbackAttempted = false
                _connectionState.value = ConnectionState.Connected(
                    target = target,
                    algorithm = session.selectedAlgorithm
                )
                startProbeLoop(mySeq)
            } catch (e: CryptoException) {
                ws.close(1000, "challenge_failed")
                handleDisconnect(mySeq, target, "密钥验证失败，请重新扫码", stopReconnect = true, needsRescan = true)
            }
            return
        }

        val frame = try {
            session.decryptFrame(raw)
        } catch (_: Exception) {
            return
        }

        when (frame["type"] as? String) {
            "config" -> applyServerConfig(frame)
            "ping" -> sendEncrypted(mapOf("type" to "pong"))
            "pong" -> {
                val sentAt = lastPingSentAt.get()
                if (sentAt > 0L) {
                    val rtt = (System.currentTimeMillis() - sentAt).coerceAtLeast(1L)
                    val cur = _connectionState.value
                    if (cur is ConnectionState.Connected) {
                        _connectionState.value = cur.copy(rttMs = rtt)
                    }
                }
            }
            "reconnect" -> {
                autoReconnectEnabled = false
                ws.close(1000, "rescan_requested")
                _connectionState.value = ConnectionState.Disconnected(
                    target = target,
                    reason = "电脑端配置已变更，请重新扫码",
                    needsRescan = true
                )
            }
            "ack" -> {
                val ref = frame["ref"] as? String ?: ""
                val id = (frame["id"] as? Number)?.toInt() ?: -1
                val action = frame["a"] as? String ?: ""
                val n = (frame["n"] as? Number)?.toInt()
                val received = (frame["received"] as? Number)?.toLong() ?: 0L
                _transferSignals.tryEmit(TransferSignal.Ack(AckEvent(ref, id, action, n, received)))
            }
            "hello" -> {
                val t = (frame["t"] as? Number)?.toInt() ?: -1
                _transferSignals.tryEmit(TransferSignal.Hello(t))
            }
            "error" -> {
                val code = frame["code"] as? String ?: ""
                val errMsg = frame["msg"] as? String ?: ""
                _transferSignals.tryEmit(TransferSignal.ServerError(code, errMsg))
                if (code == "auth") {
                    if (!target.isUrlFragmentAuth) {
                        onTofuKeySaved(target.id, null)
                    }
                    autoReconnectEnabled = false
                    ws.close(1000, "auth_error")
                    _connectionState.value = ConnectionState.Disconnected(
                        target = target,
                        reason = "认证失效，请重新连接或扫码",
                        needsRescan = target.isUrlFragmentAuth
                    )
                }
            }
        }
    }

    private fun handleCloseCode(
        mySeq: Int,
        target: ConnectionTarget,
        session: SecureSessionClient,
        code: Int,
        reason: String
    ) {
        handshakeTimeoutJob?.cancel()
        probeJob?.cancel()
        if (activeSocket != null) activeSocket = null
        _transferSignals.tryEmit(TransferSignal.SocketClosed)

        when (code) {
            4001 -> {
                // TOFU 重连因 PC 重启换密钥被拒：自动清掉旧公钥并降级发起一次 TOFU 首次审批
                if (!target.isUrlFragmentAuth && session.authMode == AuthMode.TOFU_RECONNECT && !tofuFallbackAttempted) {
                    tofuFallbackAttempted = true
                    onTofuKeySaved(target.id, null)
                    openSocket(target, silent = false)
                    return
                }
                autoReconnectEnabled = false
                _connectionState.value = ConnectionState.Disconnected(
                    target = target,
                    reason = "电脑端已重启或密钥已更新，请重新扫码",
                    needsRescan = true
                )
            }
            4032 -> {
                autoReconnectEnabled = false
                val msg = when (reason) {
                    "rejected" -> "电脑端拒绝了连接请求"
                    "timeout" -> "电脑端审批已超时"
                    "superseded" -> "连接请求已被新请求取代"
                    else -> "未通过电脑端审批"
                }
                _connectionState.value = ConnectionState.Disconnected(
                    target = target,
                    reason = msg,
                    needsRescan = false
                )
            }
            1000 -> {
                // 正常关闭（例如被新连接替换或用户断开）
                if (autoReconnectEnabled) {
                    scheduleReconnect(mySeq, target)
                }
            }
            else -> {
                handleDisconnect(mySeq, target, "连接已断开 (code=$code)", stopReconnect = false)
            }
        }
    }

    private fun handleDisconnect(
        mySeq: Int,
        target: ConnectionTarget?,
        reason: String,
        stopReconnect: Boolean,
        needsRescan: Boolean = false
    ) {
        handshakeTimeoutJob?.cancel()
        probeJob?.cancel()
        activeSocket = null
        activeSession = null
        _transferSignals.tryEmit(TransferSignal.SocketClosed)

        if (stopReconnect || !autoReconnectEnabled || target == null) {
            autoReconnectEnabled = false
            _connectionState.value = ConnectionState.Disconnected(
                target = target,
                reason = reason,
                needsRescan = needsRescan
            )
            return
        }

        _connectionState.value = ConnectionState.Disconnected(
            target = target,
            reason = "$reason，正在自动重连…",
            needsRescan = false
        )
        scheduleReconnect(mySeq, target)
    }

    private fun scheduleReconnect(expectedSeq: Int, target: ConnectionTarget) {
        reconnectJob?.cancel()
        val backoffMs = when (reconnectAttempts++) {
            0 -> 600L
            1 -> 1_500L
            2 -> 3_000L
            else -> 5_000L
        }
        reconnectJob = scope.launch {
            delay(backoffMs)
            if (autoReconnectEnabled && socketSeq.get() == expectedSeq && isInForeground) {
                openSocket(target, silent = true)
            }
        }
    }

    private fun startProbeLoop(mySeq: Int) {
        probeJob?.cancel()
        probeJob = scope.launch {
            while (isActive && socketSeq.get() == mySeq) {
                delay(5_000L)
                if (!isInForeground || activeSession?.isAuthenticated != true) continue
                val idleMs = System.currentTimeMillis() - lastRxAt.get()
                if (idleMs >= 15_000L) {
                    val sentAt = System.currentTimeMillis()
                    lastPingSentAt.set(sentAt)
                    val seq = pingSeq.incrementAndGet()
                    if (!sendEncrypted(mapOf("type" to "ping", "t" to seq))) {
                        dropAndSilentReconnect()
                        return@launch
                    }
                    delay(8_000L)
                    if (socketSeq.get() != mySeq) return@launch
                    if (lastRxAt.get() < sentAt) {
                        val misses = probeMissCount.incrementAndGet()
                        if (misses >= 2) {
                            dropAndSilentReconnect()
                            return@launch
                        }
                    }
                }
            }
        }
    }

    private fun dropAndSilentReconnect() {
        val target = activeTarget ?: return
        if (!autoReconnectEnabled) return
        val stale = activeSocket
        activeSocket = null
        activeSession = null
        socketSeq.incrementAndGet()
        stale?.cancel()
        openSocket(target, silent = true)
    }

    private fun applyServerConfig(frame: Map<String, Any?>) {
        val current = _mobileConfig.value
        val maxRecords = (frame["mobile_max_records"] as? Number)?.toInt()?.coerceIn(5, 50)
            ?: current.maxRecords
        val sendMode = (frame["mobile_send_mode"] as? String)?.takeIf { it.isNotEmpty() }
            ?: current.sendMode
        val showClear = (frame["mobile_show_clear_btn"] as? Boolean) ?: current.showClearBtn
        val showQuick = (frame["mobile_show_quick_bar"] as? Boolean) ?: current.showQuickBar
        val resendConfirm = (frame["mobile_resend_confirm"] as? Boolean) ?: current.resendConfirm
        val maxFrame = (frame["max_frame_size"] as? Number)?.toLong() ?: current.maxFrameSize

        val quickList = (frame["mobile_quick_actions"] as? List<*>)?.mapNotNull { item ->
            val map = item as? Map<*, *> ?: return@mapNotNull null
            val keys = (map["keys"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            mapQuickAction(keys)
        } ?: current.quickActions

        _mobileConfig.value = MobileConfig(
            maxRecords = maxRecords,
            sendMode = sendMode,
            showClearBtn = showClear,
            showQuickBar = showQuick,
            quickActions = quickList,
            resendConfirm = resendConfirm,
            maxFrameSize = maxFrame
        )
    }

    private fun mapQuickAction(keys: String): QuickActionItem {
        return when (keys.lowercase()) {
            "enter" -> QuickActionItem(keys, "回车", "primary")
            "backspace" -> QuickActionItem(keys, "退格", "neutral")
            "delete" -> QuickActionItem(keys, "删除", "danger")
            "ctrl+z" -> QuickActionItem(keys, "撤销", "neutral")
            "ctrl+y", "ctrl+shift+z" -> QuickActionItem(keys, "重做", "neutral")
            "ctrl+a" -> QuickActionItem(keys, "全选", "neutral")
            "ctrl+c" -> QuickActionItem(keys, "复制", "neutral")
            "ctrl+v" -> QuickActionItem(keys, "粘贴", "neutral")
            "ctrl+x" -> QuickActionItem(keys, "剪切", "neutral")
            "ctrl+a, delete", "ctrl+a, backspace" -> QuickActionItem(keys, "清空", "danger")
            "esc", "escape" -> QuickActionItem(keys, "Esc", "neutral")
            "tab" -> QuickActionItem(keys, "Tab", "neutral")
            "space" -> QuickActionItem(keys, "空格", "neutral")
            "win+d" -> QuickActionItem(keys, "桌面", "neutral")
            "alt+tab" -> QuickActionItem(keys, "切窗口", "neutral")
            else -> QuickActionItem(keys, keys.uppercase(), "neutral")
        }
    }
}
