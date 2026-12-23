package com.phonemic.android.ui

import android.app.Application
import android.net.Uri
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.phonemic.android.data.DeviceStore
import com.phonemic.android.data.SavedDevice
import com.phonemic.android.protocol.ConnectionState
import com.phonemic.android.protocol.ConnectionTarget
import com.phonemic.android.protocol.DiscoveredPc
import com.phonemic.android.protocol.LanDiscovery
import com.phonemic.android.protocol.MobileConfig
import com.phonemic.android.protocol.PhoneMicClient
import com.phonemic.android.protocol.TransferKind
import com.phonemic.android.protocol.TransferManager
import com.phonemic.android.protocol.TransferResult
import com.phonemic.android.protocol.TransferState
import com.phonemic.android.ui.panels.formatSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

enum class MessageKind {
    TEXT,
    FILE_DONE,
    FILE_CANCELED,
    FILE_FAILED
}

data class ChatMessage(
    val id: Long,
    val text: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val kind: MessageKind = MessageKind.TEXT,
    val subtitle: String? = null,
    val retryUri: Uri? = null
)

/**
 * 语音输入、遥控操作、文件/图片传输与连接核心状态协调器。
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val deviceStore = DeviceStore(appContext)

    private val client = PhoneMicClient(
        tofuKeyProvider = { deviceId -> deviceStore.getTofuKey(deviceId) },
        onTofuKeySaved = { deviceId, pkB64 ->
            deviceStore.updateTofuKey(deviceId, pkB64)
            _devices.value = deviceStore.loadDevices()
        }
    )

    private val transferManager = TransferManager(
        client = client,
        onResult = { res -> handleTransferResult(res) }
    )

    val connectionState: StateFlow<ConnectionState> = client.connectionState
    val mobileConfig: StateFlow<MobileConfig> = client.mobileConfig
    val transferState: StateFlow<TransferState> = transferManager.state

    private val _devices = MutableStateFlow(deviceStore.loadDevices())
    val devices: StateFlow<List<SavedDevice>> = _devices.asStateFlow()

    private val _discoveredPcs = MutableStateFlow<List<DiscoveredPc>>(emptyList())
    val discoveredPcs: StateFlow<List<DiscoveredPc>> = _discoveredPcs.asStateFlow()

    private val _scanningLan = MutableStateFlow(false)
    val scanningLan: StateFlow<Boolean> = _scanningLan.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _inputValue = MutableStateFlow(TextFieldValue(""))
    val inputValue: StateFlow<TextFieldValue> = _inputValue.asStateFlow()

    private val _autoSend = MutableStateFlow(deviceStore.getLocalAutoSend())
    val autoSend: StateFlow<Boolean> = _autoSend.asStateFlow()

    private val _toastMessage = MutableSharedFlow<String>(extraBufferCapacity = 6)
    val toastMessage: SharedFlow<String> = _toastMessage.asSharedFlow()

    private val msgIdGen = AtomicLong(1L)
    private var autoSendJob: Job? = null
    private var lastPreviewText: String = ""
    private var previousText: String = ""
    private var previousComposition: TextRange? = null
    private var pendingShare: Pair<Uri, TransferKind>? = null

    init {
        viewModelScope.launch {
            client.mobileConfig.collect { cfg ->
                if (cfg.sendMode == "auto" || cfg.sendMode == "manual") {
                    val isAuto = cfg.sendMode == "auto"
                    _autoSend.value = isAuto
                    deviceStore.setLocalAutoSend(isAuto)
                }
                val max = cfg.maxRecords.coerceIn(5, 50)
                if (_messages.value.size > max) {
                    _messages.value = _messages.value.takeLast(max)
                }
            }
        }

        // 若通过系统分享打开 App 时连接尚未建立，一旦连上立即自动发送待传分享项
        viewModelScope.launch {
            client.connectionState.collect { st ->
                if (st is ConnectionState.Connected) {
                    val queued = pendingShare
                    if (queued != null && !transferManager.isBusy()) {
                        pendingShare = null
                        startUriTransfer(queued.first, queued.second)
                    }
                }
            }
        }

        // 冷启动自动连接上次的电脑（在后台 IO 线程发起，零阻塞 UI 首帧）
        deviceStore.getLastDevice()?.toTarget()?.let { lastTarget ->
            client.connect(lastTarget)
        }
    }

    fun onForegroundChanged(foreground: Boolean) {
        client.onForegroundChanged(foreground)
    }

    fun scanLanPcs() {
        if (_scanningLan.value) return
        viewModelScope.launch {
            _scanningLan.value = true
            try {
                _discoveredPcs.value = LanDiscovery.scan(timeoutMs = 900)
            } finally {
                _scanningLan.value = false
            }
        }
    }

    fun connectDiscoveredPc(pc: DiscoveredPc) {
        // 如果之前通过扫码配对过这台电脑（公钥短指纹匹配）但路由器换了 IP，自动沿用原 secret_path 与公钥！
        if (pc.pubFingerprint.isNotBlank()) {
            val matched = _devices.value.firstOrNull { dev ->
                val t = dev.toTarget()
                val k = t?.fragmentPublicKeyB64 ?: dev.tofuPublicKeyB64
                k != null && k.startsWith(pc.pubFingerprint)
            }
            if (matched != null) {
                val oldTarget = matched.toTarget()
                if (oldTarget != null && oldTarget.isUrlFragmentAuth) {
                    val replacedUrl = oldTarget.rawUrl.replaceFirst(
                        Regex("""^(https?://)[^/]+"""),
                        "$1${pc.ip}:${pc.port}"
                    )
                    connectRawUrl(replacedUrl)
                    return
                }
                val newTarget = ConnectionTarget.parse(pc.baseUrl)
                if (newTarget != null) {
                    _devices.value = deviceStore.upsertDevice(newTarget, matched.tofuPublicKeyB64)
                    client.connect(newTarget)
                    return
                }
            }
        }
        if (pc.authMethod == "url_fragment") {
            emitToast("${pc.name} 当前为扫码认证模式，请扫描电脑二维码配对")
            return
        }
        connectRawUrl(pc.baseUrl)
    }

    fun connectRawUrl(rawInput: String) {
        val target = ConnectionTarget.parse(rawInput)
        if (target == null) {
            emitToast("无法识别的地址或二维码")
            return
        }
        _devices.value = deviceStore.upsertDevice(target)
        client.connect(target)
    }

    fun connectDevice(device: SavedDevice) {
        val target = device.toTarget()
        if (target == null) {
            emitToast("设备地址格式无效")
            return
        }
        _devices.value = deviceStore.upsertDevice(target, device.tofuPublicKeyB64)
        client.connect(target)
    }

    fun reconnectCurrent() {
        val currentTarget = when (val st = connectionState.value) {
            is ConnectionState.Disconnected -> st.target
            is ConnectionState.Connecting -> st.target
            is ConnectionState.AwaitingApproval -> st.target
            is ConnectionState.Connected -> st.target
            ConnectionState.Idle -> deviceStore.getLastDevice()?.toTarget()
        }
        if (currentTarget != null) {
            client.connect(currentTarget)
        } else {
            emitToast("请先扫码或输入电脑 IP 连接")
        }
    }

    fun disconnect() {
        client.disconnect(clearTarget = false)
    }

    fun deleteDevice(device: SavedDevice) {
        val activeId = (connectionState.value as? ConnectionState.Connected)?.target?.id
        if (activeId == device.id) {
            client.disconnect(clearTarget = true)
        }
        _devices.value = deviceStore.removeDevice(device.id)
    }

    fun toggleAutoSend() {
        setAutoSend(!_autoSend.value)
    }

    fun setAutoSend(isAuto: Boolean) {
        _autoSend.value = isAuto
        deviceStore.setLocalAutoSend(isAuto)
        autoSendJob?.cancel()
        if (connectionState.value is ConnectionState.Connected) {
            client.sendConfig("mobile_send_mode", if (isAuto) "auto" else "manual")
        }
        emitToast(if (isAuto) "已切换为自动上屏" else "已切换为手动发送")
    }

    fun updateServerConfig(key: String, value: Any) {
        if (connectionState.value !is ConnectionState.Connected) {
            emitToast("未连接到电脑，无法同步设置")
            return
        }
        client.sendConfig(key, value)
    }

    // ==================== 语音 / 文字输入 ====================

    fun onInputValueChange(newValue: TextFieldValue) {
        val oldText = previousText
        val oldComp = previousComposition
        val newText = newValue.text
        val newComp = newValue.composition

        _inputValue.value = newValue
        previousText = newText
        previousComposition = newComp

        if (newText != lastPreviewText) {
            lastPreviewText = newText
            if (connectionState.value is ConnectionState.Connected) {
                client.sendPreview(newText)
            }
        }

        if (!_autoSend.value || connectionState.value !is ConnectionState.Connected) {
            autoSendJob?.cancel()
            return
        }

        val trimmed = newText.trim()
        if (trimmed.isEmpty()) {
            autoSendJob?.cancel()
            return
        }

        if (newText.length < oldText.length) {
            autoSendJob?.cancel()
            return
        }

        if (oldComp != null && newComp == null) {
            scheduleAutoSend(40L)
            return
        }

        if (newComp != null) {
            if (PINYIN_ONLY_REGEX.matches(trimmed)) {
                autoSendJob?.cancel()
                return
            }
            scheduleAutoSend(900L)
            return
        }

        if (newText != oldText) {
            scheduleAutoSend(600L)
        }
    }

    private fun scheduleAutoSend(delayMs: Long) {
        autoSendJob?.cancel()
        autoSendJob = viewModelScope.launch {
            delay(delayMs)
            val text = _inputValue.value.text.trim()
            if (text.isNotEmpty() && _autoSend.value && connectionState.value is ConnectionState.Connected) {
                commitSend(text, clearInput = true)
            }
        }
    }

    fun sendCurrentDraft(): Boolean {
        val text = _inputValue.value.text.trim()
        if (text.isEmpty()) return false
        return commitSend(text, clearInput = true)
    }

    fun resendMessage(text: String): Boolean = commitSend(text, clearInput = false)

    fun fillDraft(text: String) {
        autoSendJob?.cancel()
        val v = TextFieldValue(text = text, selection = TextRange(text.length))
        _inputValue.value = v
        previousText = text
        previousComposition = null
        if (connectionState.value is ConnectionState.Connected) {
            lastPreviewText = text
            client.sendPreview(text)
        }
    }

    fun clearDraft() {
        autoSendJob?.cancel()
        _inputValue.value = TextFieldValue("")
        previousText = ""
        previousComposition = null
        if (lastPreviewText.isNotEmpty()) {
            lastPreviewText = ""
            if (connectionState.value is ConnectionState.Connected) {
                client.sendPreview("")
            }
        }
    }

    fun deleteMessage(id: Long) {
        _messages.value = _messages.value.filterNot { it.id == id }
    }

    // ==================== 键盘 / 鼠标遥控 ====================

    fun triggerQuickKey(keys: String) {
        if (connectionState.value !is ConnectionState.Connected) {
            emitToast("未连接到电脑")
            return
        }
        client.sendKey(keys)
    }

    fun sendMouse(action: String, dx: Int? = null, dy: Int? = null, btn: String? = null, delta: Int? = null) {
        if (connectionState.value !is ConnectionState.Connected) return
        client.sendMouse(action, dx, dy, btn, delta)
    }

    // ==================== 文件 / 图片分块传输 & 系统分享 ====================

    fun startUriTransfer(uri: Uri, kind: TransferKind, fallbackName: String? = null) {
        if (connectionState.value !is ConnectionState.Connected) {
            pendingShare = uri to kind
            emitToast("正在等待连接电脑，连上后自动发送${kind.label}")
            reconnectCurrent()
            return
        }
        if (transferManager.isBusy()) {
            emitToast("当前已有传输任务进行中")
            return
        }
        transferManager.startTransfer(appContext.contentResolver, uri, kind, fallbackName)
    }

    fun handleIncomingShareText(sharedText: String) {
        val clean = sharedText.trim()
        if (clean.isEmpty()) return
        if (connectionState.value is ConnectionState.Connected) {
            commitSend(clean, clearInput = false)
            emitToast("已将分享文本发送到电脑")
        } else {
            fillDraft(clean)
            emitToast("已填入分享文本，连接电脑后可发送")
        }
    }

    fun cancelTransfer() {
        transferManager.cancelCurrent()
    }

    private fun handleTransferResult(result: TransferResult) {
        val kindEnum = when (result.status) {
            TransferResult.Status.DONE -> MessageKind.FILE_DONE
            TransferResult.Status.CANCELED -> MessageKind.FILE_CANCELED
            TransferResult.Status.FAILED -> MessageKind.FILE_FAILED
        }
        val prefix = if (result.kind == TransferKind.PHOTO) "图片" else "文件"
        val sizeStr = if (result.totalBytes > 0L) " (${formatSize(result.totalBytes)})" else ""
        val title = when (result.status) {
            TransferResult.Status.DONE -> "✓ 已发送$prefix：${result.fileName}$sizeStr"
            TransferResult.Status.CANCELED -> "✕ 已取消$prefix：${result.fileName}"
            TransferResult.Status.FAILED -> "! 发送失败：${result.fileName}"
        }
        appendBubble(
            ChatMessage(
                id = msgIdGen.getAndIncrement(),
                text = title,
                kind = kindEnum,
                subtitle = result.detail,
                retryUri = result.retryUri
            )
        )
        emitToast(
            when (result.status) {
                TransferResult.Status.DONE -> result.detail
                TransferResult.Status.CANCELED -> "已取消发送"
                TransferResult.Status.FAILED -> result.detail
            }
        )
    }

    private fun commitSend(text: String, clearInput: Boolean): Boolean {
        autoSendJob?.cancel()
        if (connectionState.value !is ConnectionState.Connected) {
            emitToast("未连接到电脑，请先建立连接")
            return false
        }
        val ok = client.sendText(text)
        if (!ok) {
            emitToast("发送失败，请检查网络连接")
            return false
        }
        if (clearInput) {
            _inputValue.value = TextFieldValue("")
            previousText = ""
            previousComposition = null
            lastPreviewText = ""
        }
        appendBubble(ChatMessage(id = msgIdGen.getAndIncrement(), text = text))
        return true
    }

    private fun appendBubble(entry: ChatMessage) {
        val max = mobileConfig.value.maxRecords.coerceIn(5, 50)
        _messages.value = (_messages.value + entry).takeLast(max)
    }

    private fun emitToast(msg: String) {
        _toastMessage.tryEmit(msg)
    }

    override fun onCleared() {
        autoSendJob?.cancel()
        client.disconnect(clearTarget = false)
        super.onCleared()
    }

    companion object {
        private val PINYIN_ONLY_REGEX = Regex("^[a-zA-Z']+$")
    }
}
