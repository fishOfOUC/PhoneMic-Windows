package com.phonemic.android.protocol

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

enum class TransferKind(val wireType: String, val label: String) {
    FILE("file", "文件"),
    PHOTO("photo", "图片")
}

sealed interface TransferState {
    data object Idle : TransferState
    data class Sending(
        val id: Int,
        val kind: TransferKind,
        val fileName: String,
        val totalBytes: Long,
        val sentBytes: Long,
        val progress: Float, // 0f..0.99f until end ack
        val waitingConfirm: Boolean = false,
        val canceling: Boolean = false
    ) : TransferState
}

data class TransferResult(
    val kind: TransferKind,
    val fileName: String,
    val totalBytes: Long,
    val status: Status,
    val detail: String,
    val retryUri: Uri? = null
) {
    enum class Status { DONE, CANCELED, FAILED }
}

/**
 * 分块文件/图片传输引擎（严格对齐 wire-protocol.md §9）：
 * - file -> 电脑 ~/Downloads/PhoneMic/
 * - photo -> 电脑系统剪贴板（不落盘，直接 Ctrl+V 粘贴）
 * - 流式分块读取 Uri（不把大文件整包载入内存）
 * - 自适应分块（LAN: 256KB~1MB, CF: 256KB）+ 滑动窗口停等（MAX_INFLIGHT=2）+ OkHttp 队列背压
 * - 100% 必须由服务端 ack(a:"end") 解锁，取消走 ack(cancel) -> hello 兜底
 */
class TransferManager(
    private val client: PhoneMicClient,
    private val onResult: (TransferResult) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<TransferState>(TransferState.Idle)
    val state: StateFlow<TransferState> = _state.asStateFlow()

    private val idGenerator = AtomicInteger(1)
    private val cancelRequested = AtomicBoolean(false)
    private var activeJob: Job? = null
    private var activeId: Int = -1
    private var activeKind: TransferKind = TransferKind.FILE

    fun isBusy(): Boolean = _state.value !is TransferState.Idle

    fun startTransfer(
        contentResolver: ContentResolver,
        uri: Uri,
        kind: TransferKind,
        fallbackName: String? = null
    ): Boolean {
        if (isBusy()) return false
        if (client.connectionState.value !is ConnectionState.Connected) return false

        val meta = queryMeta(contentResolver, uri, kind, fallbackName)
        if (meta.size <= 0L) {
            onResult(
                TransferResult(
                    kind = kind,
                    fileName = meta.name,
                    totalBytes = 0L,
                    status = TransferResult.Status.FAILED,
                    detail = "无法读取${kind.label}大小或文件为空"
                )
            )
            return false
        }

        val id = idGenerator.getAndIncrement()
        activeId = id
        activeKind = kind
        cancelRequested.set(false)

        _state.value = TransferState.Sending(
            id = id,
            kind = kind,
            fileName = meta.name,
            totalBytes = meta.size,
            sentBytes = 0L,
            progress = 0f
        )

        activeJob = scope.launch {
            runTransfer(contentResolver, uri, id, kind, meta.name, meta.size)
        }
        return true
    }

    fun cancelCurrent() {
        val cur = _state.value as? TransferState.Sending ?: return
        if (cur.canceling) return
        cancelRequested.set(true)
        _state.value = cur.copy(canceling = true)
    }

    private suspend fun runTransfer(
        contentResolver: ContentResolver,
        uri: Uri,
        id: Int,
        kind: TransferKind,
        name: String,
        size: Long
    ) {
        val isCf = client.isCloudflareLink
        val chunkMax = if (isCf) CF_CHUNK_MAX else LAN_CHUNK_MAX
        val chunkAckTimeout = if (isCf) CF_CHUNK_ACK_MS else LAN_CHUNK_ACK_MS
        val cancelAckTimeout = if (isCf) CF_CANCEL_ACK_MS else LAN_CANCEL_ACK_MS
        val helloTimeout = if (isCf) CF_HELLO_MS else LAN_HELLO_MS

        val serverMaxFrame = client.mobileConfig.value.maxFrameSize
        val chunkSize = pickChunkSize(size, chunkMax, serverMaxFrame)
        val totalChunks = ceil(size.toDouble() / chunkSize.toDouble()).toInt().coerceAtLeast(1)

        val ackedChunk = AtomicInteger(-1)
        val ackedBytes = AtomicLong(0L)
        val endAckReceived = CompletableDeferred<Boolean>()
        val cancelAckReceived = CompletableDeferred<Boolean>()
        val helloAckReceived = CompletableDeferred<Boolean>()
        val failedReason = CompletableDeferred<String>()

        val signalJob = scope.launch {
            client.transferSignals.collect { sig ->
                when (sig) {
                    is TransferSignal.Ack -> {
                        val e = sig.event
                        if (e.id != id) return@collect
                        when (e.action) {
                            "data" -> {
                                e.n?.let { n ->
                                    ackedChunk.accumulateAndGet(n) { prev, cur -> max(prev, cur) }
                                }
                                if (e.received > 0) {
                                    ackedBytes.accumulateAndGet(e.received) { prev, cur -> max(prev, cur) }
                                }
                            }
                            "end" -> {
                                if (e.received > 0) ackedBytes.set(e.received)
                                endAckReceived.complete(true)
                            }
                            "cancel" -> cancelAckReceived.complete(true)
                        }
                    }
                    is TransferSignal.Hello -> {
                        if (sig.token == id) helloAckReceived.complete(true)
                    }
                    is TransferSignal.ServerError -> {
                        if (!failedReason.isCompleted) {
                            failedReason.complete("电脑端报错: ${sig.code}")
                        }
                    }
                    TransferSignal.SocketClosed -> {
                        if (!failedReason.isCompleted) {
                            failedReason.complete("连接已断开")
                        }
                    }
                }
            }
        }

        try {
            val startSent = client.sendTransferFrame(
                mapOf(
                    "type" to kind.wireType,
                    "a" to "start",
                    "id" to id,
                    "name" to name,
                    "size" to size,
                    "chunks" to totalChunks
                )
            )
            if (!startSent) {
                finish(kind, name, size, TransferResult.Status.FAILED, "发送起始帧失败", uri)
                return
            }

            val stream: InputStream = contentResolver.openInputStream(uri)
                ?: run {
                    finish(kind, name, size, TransferResult.Status.FAILED, "无法打开文件流", uri)
                    return
                }

            var sentBytesTotal = 0L
            var gateGaveUp = false
            var highestProgress = 0f

            stream.use { input ->
                val buffer = ByteArray(chunkSize)
                for (chunkIdx in 0 until totalChunks) {
                    if (cancelRequested.get()) {
                        performCancel(id, kind, cancelAckReceived, helloAckReceived, failedReason, cancelAckTimeout, helloTimeout)
                        finish(kind, name, size, TransferResult.Status.CANCELED, "已取消发送", uri)
                        return
                    }
                    if (failedReason.isCompleted) {
                        finish(kind, name, size, TransferResult.Status.FAILED, failedReason.await(), uri)
                        return
                    }

                    // 1) 滑动窗口停等闸门（最多 MAX_INFLIGHT 块在途）
                    val needAck = chunkIdx - MAX_INFLIGHT
                    if (needAck >= 0 && !gateGaveUp) {
                        val waitStart = System.currentTimeMillis()
                        while (ackedChunk.get() < needAck) {
                            if (cancelRequested.get() || failedReason.isCompleted || !currentCoroutineContext().isActive) break
                            if (System.currentTimeMillis() - waitStart > chunkAckTimeout) {
                                gateGaveUp = true
                                break
                            }
                            highestProgress = updateProgress(
                                id, kind, name, size, sentBytesTotal, ackedBytes.get(), chunkSize, highestProgress
                            )
                            delay(40L)
                        }
                        if (cancelRequested.get()) {
                            performCancel(id, kind, cancelAckReceived, helloAckReceived, failedReason, cancelAckTimeout, helloTimeout)
                            finish(kind, name, size, TransferResult.Status.CANCELED, "已取消发送", uri)
                            return
                        }
                        if (failedReason.isCompleted) {
                            finish(kind, name, size, TransferResult.Status.FAILED, failedReason.await(), uri)
                            return
                        }
                    }

                    // 2) OkHttp 队列水位背压兜底
                    if (client.queuedBytes() > HIGH_WATER) {
                        while (client.queuedBytes() > LOW_WATER) {
                            if (cancelRequested.get() || failedReason.isCompleted || !currentCoroutineContext().isActive) break
                            delay(25L)
                        }
                    }

                    // 3) 读取一块
                    val readLen = readFully(input, buffer, chunkSize)
                    if (readLen <= 0) break
                    val chunkBytes = if (readLen == buffer.size) buffer.copyOf() else buffer.copyOfRange(0, readLen)

                    val ok = client.sendTransferFrame(
                        mapOf(
                            "type" to kind.wireType,
                            "a" to "data",
                            "id" to id,
                            "n" to chunkIdx,
                            "chunk" to chunkBytes
                        )
                    )
                    if (!ok) {
                        finish(kind, name, size, TransferResult.Status.FAILED, "数据块发送失败", uri)
                        return
                    }

                    sentBytesTotal += readLen
                    highestProgress = updateProgress(
                        id, kind, name, size, sentBytesTotal, ackedBytes.get(), chunkSize, highestProgress
                    )
                }
            }

            if (cancelRequested.get()) {
                performCancel(id, kind, cancelAckReceived, helloAckReceived, failedReason, cancelAckTimeout, helloTimeout)
                finish(kind, name, size, TransferResult.Status.CANCELED, "已取消发送", uri)
                return
            }

            // 发送 end 帧，进度封顶 99% 等待电脑确认落盘/写入剪贴板
            _state.value = TransferState.Sending(
                id = id,
                kind = kind,
                fileName = name,
                totalBytes = size,
                sentBytes = max(ackedBytes.get(), (size * 0.99).toLong()),
                progress = 0.99f,
                waitingConfirm = true,
                canceling = cancelRequested.get()
            )

            val endSent = client.sendTransferFrame(
                mapOf(
                    "type" to kind.wireType,
                    "a" to "end",
                    "id" to id
                )
            )
            if (!endSent) {
                finish(kind, name, size, TransferResult.Status.FAILED, "发送结束帧失败", uri)
                return
            }

            val confirmed = withTimeoutOrNull(END_ACK_TIMEOUT_MS) {
                while (!endAckReceived.isCompleted && !failedReason.isCompleted) {
                    if (cancelRequested.get()) return@withTimeoutOrNull null
                    delay(50L)
                }
                endAckReceived.isCompleted
            }

            when {
                cancelRequested.get() -> {
                    performCancel(id, kind, cancelAckReceived, helloAckReceived, failedReason, cancelAckTimeout, helloTimeout)
                    finish(kind, name, size, TransferResult.Status.CANCELED, "已取消发送", uri)
                }
                confirmed == true -> {
                    val destHint = if (kind == TransferKind.PHOTO) {
                        "已写入电脑剪贴板，可直接 Ctrl+V 粘贴"
                    } else {
                        "已保存到电脑 Downloads/PhoneMic"
                    }
                    finish(kind, name, size, TransferResult.Status.DONE, destHint, null)
                }
                failedReason.isCompleted -> {
                    finish(kind, name, size, TransferResult.Status.FAILED, failedReason.await(), uri)
                }
                else -> {
                    finish(kind, name, size, TransferResult.Status.FAILED, "等待电脑确认超时，请检查电脑端", uri)
                }
            }
        } catch (_: CancellationException) {
            finish(kind, name, size, TransferResult.Status.CANCELED, "已取消发送", uri)
        } catch (e: Exception) {
            finish(kind, name, size, TransferResult.Status.FAILED, "传输异常：${e.message ?: "未知错误"}", uri)
        } finally {
            signalJob.cancel()
            _state.value = TransferState.Idle
        }
    }

    private suspend fun performCancel(
        id: Int,
        kind: TransferKind,
        cancelAck: CompletableDeferred<Boolean>,
        helloAck: CompletableDeferred<Boolean>,
        failed: CompletableDeferred<String>,
        cancelAckTimeout: Long,
        helloTimeout: Long
    ) {
        client.sendTransferFrame(mapOf("type" to kind.wireType, "a" to "cancel", "id" to id))
        val gotCancelAck = withTimeoutOrNull(cancelAckTimeout) {
            while (!cancelAck.isCompleted && !failed.isCompleted) delay(40L)
            cancelAck.isCompleted
        }
        if (gotCancelAck == true || failed.isCompleted) return

        // 二级兜底：发 hello(t=id) 验证有序信道已排空
        client.sendHello(id)
        withTimeoutOrNull(helloTimeout) {
            while (!helloAck.isCompleted && !cancelAck.isCompleted && !failed.isCompleted) delay(40L)
        }
    }

    private fun updateProgress(
        id: Int,
        kind: TransferKind,
        name: String,
        size: Long,
        sentBytesTotal: Long,
        ackedBytes: Long,
        chunkSize: Int,
        previousMax: Float
    ): Float {
        val localWire = max(0L, sentBytesTotal - client.queuedBytes())
        val unackedInFlight = max(0L, localWire - ackedBytes)
        val cappedEstimate = ackedBytes + min(unackedInFlight, chunkSize.toLong() * MAX_INFLIGHT)
        val ratio = (cappedEstimate.toDouble() / size.toDouble()).toFloat().coerceIn(0f, 0.99f)
        val monotonic = max(previousMax, ratio)
        _state.value = TransferState.Sending(
            id = id,
            kind = kind,
            fileName = name,
            totalBytes = size,
            sentBytes = min(size, max(ackedBytes, (size * monotonic).toLong())),
            progress = monotonic,
            waitingConfirm = false,
            canceling = cancelRequested.get()
        )
        return monotonic
    }

    private fun finish(
        kind: TransferKind,
        name: String,
        size: Long,
        status: TransferResult.Status,
        detail: String,
        retryUri: Uri?
    ) {
        _state.value = TransferState.Idle
        onResult(
            TransferResult(
                kind = kind,
                fileName = name,
                totalBytes = size,
                status = status,
                detail = detail,
                retryUri = if (kind == TransferKind.FILE) retryUri else null
            )
        )
    }

    private fun readFully(input: InputStream, buf: ByteArray, maxBytes: Int): Int {
        var total = 0
        while (total < maxBytes) {
            val n = input.read(buf, total, maxBytes - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private data class FileMeta(val name: String, val size: Long)

    private fun queryMeta(
        resolver: ContentResolver,
        uri: Uri,
        kind: TransferKind,
        fallbackName: String?
    ): FileMeta {
        var name: String? = null
        var size = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        }
        if (size <= 0L) {
            size = runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            }.getOrDefault(-1L)
        }
        if (size <= 0L) {
            // 兜底流扫描计算长度（少数虚拟 ContentProvider 不报 SIZE）
            size = runCatching {
                resolver.openInputStream(uri)?.use { stream ->
                    var count = 0L
                    val tmp = ByteArray(16 * 1024)
                    while (true) {
                        val n = stream.read(tmp)
                        if (n <= 0) break
                        count += n
                    }
                    count
                } ?: 0L
            }.getOrDefault(0L)
        }
        val cleanName = (name?.takeIf { it.isNotBlank() }
            ?: fallbackName
            ?: if (kind == TransferKind.PHOTO) "photo_${System.currentTimeMillis()}.jpg" else "file_${System.currentTimeMillis()}")
            .substringAfterLast('/')
            .substringAfterLast('\\')
        return FileMeta(cleanName, size)
    }

    companion object {
        const val CHUNK_MIN = 256 * 1024
        const val LAN_CHUNK_MAX = 1024 * 1024
        const val CF_CHUNK_MAX = 256 * 1024
        const val CHUNK_TARGET = 12
        const val FRAME_RESERVE = 64 * 1024
        const val MAX_INFLIGHT = 2
        const val HIGH_WATER = 4L * 1024 * 1024
        const val LOW_WATER = 1L * 1024 * 1024
        const val LAN_CHUNK_ACK_MS = 15_000L
        const val CF_CHUNK_ACK_MS = 45_000L
        const val LAN_CANCEL_ACK_MS = 3_000L
        const val CF_CANCEL_ACK_MS = 20_000L
        const val LAN_HELLO_MS = 2_000L
        const val CF_HELLO_MS = 10_000L
        const val END_ACK_TIMEOUT_MS = 180_000L

        fun pickChunkSize(size: Long, chunkMax: Int, serverMaxFrame: Long): Int {
            val serverCap = if (serverMaxFrame >= 512L * 1024L) {
                (serverMaxFrame - FRAME_RESERVE).toInt()
            } else {
                chunkMax
            }
            val cap = max(CHUNK_MIN, min(chunkMax, serverCap))
            val ideal = ceil(size.toDouble() / CHUNK_TARGET).toInt()
            val aligned = ceil(ideal.toDouble() / CHUNK_MIN).toInt() * CHUNK_MIN
            return min(cap, max(CHUNK_MIN, aligned))
        }
    }
}
