package com.phonemic.android.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonemic.android.data.SavedDevice
import com.phonemic.android.protocol.ConnectionState
import com.phonemic.android.protocol.MobileConfig
import com.phonemic.android.protocol.QuickActionItem
import com.phonemic.android.protocol.TransferKind
import com.phonemic.android.protocol.TransferState
import com.phonemic.android.ui.components.AppIcons
import com.phonemic.android.ui.components.ApprovalOverlay
import com.phonemic.android.ui.components.ConnectSheet
import com.phonemic.android.ui.components.QrScannerDialog
import com.phonemic.android.ui.panels.AccessoryPanelHost
import com.phonemic.android.ui.panels.AccessoryPanelTab
import com.phonemic.android.ui.panels.formatSize
import com.phonemic.android.ui.theme.Amber500
import com.phonemic.android.ui.theme.Emerald500
import com.phonemic.android.ui.theme.Rose500
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun MainScreen(viewModel: MainViewModel) {
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val mobileConfig by viewModel.mobileConfig.collectAsStateWithLifecycle()
    val transferState by viewModel.transferState.collectAsStateWithLifecycle()
    val devices by viewModel.devices.collectAsStateWithLifecycle()
    val discoveredPcs by viewModel.discoveredPcs.collectAsStateWithLifecycle()
    val scanningLan by viewModel.scanningLan.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val inputValue by viewModel.inputValue.collectAsStateWithLifecycle()
    val autoSend by viewModel.autoSend.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val clipboard = LocalClipboardManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showConnectSheet by remember { mutableStateOf(false) }
    var showQrScanner by remember { mutableStateOf(false) }
    var panelOpen by remember { mutableStateOf(false) }
    var activeTab by remember { mutableStateOf(AccessoryPanelTab.TOUCHPAD) }
    var resendTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var menuTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var pendingCaptureUri by remember { mutableStateOf<Uri?>(null) }

    // 返回键优先收起控制面板
    BackHandler(enabled = panelOpen) {
        panelOpen = false
    }

    // 文件选择器（任意文件 -> 电脑 Downloads/PhoneMic）
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.startUriTransfer(uri, TransferKind.FILE)
        }
    }

    // 图片选择器（现代 Android Photo Picker -> 电脑剪贴板）
    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.startUriTransfer(uri, TransferKind.PHOTO)
        }
    }

    // 随手拍照（拍完直接传到电脑剪贴板）
    val cameraCapture = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingCaptureUri
        pendingCaptureUri = null
        if (success && uri != null) {
            viewModel.startUriTransfer(uri, TransferKind.PHOTO, fallbackName = "camera_photo.jpg")
        }
    }

    LaunchedEffect(Unit) {
        viewModel.toastMessage.collect { msg ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    val isConnected = connectionState is ConnectionState.Connected
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.imePadding()
                )
            },
            topBar = {
                TopHeaderBar(
                    connectionState = connectionState,
                    autoSend = autoSend,
                    onStatusClick = { showConnectSheet = true },
                    onToggleAutoSend = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.toggleAutoSend()
                    },
                    onScanClick = { showQrScanner = true }
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding())
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                // 断线/错误轻量提示条
                val disconnected = connectionState as? ConnectionState.Disconnected
                AnimatedVisibility(
                    visible = disconnected != null,
                    enter = fadeIn() + slideInVertically(),
                    exit = fadeOut() + slideOutVertically()
                ) {
                    if (disconnected != null) {
                        OfflineBanner(
                            reason = disconnected.reason,
                            needsRescan = disconnected.needsRescan,
                            onAction = {
                                if (disconnected.needsRescan) showQrScanner = true
                                else viewModel.reconnectCurrent()
                            }
                        )
                    }
                }

                // 后台传输迷你进度条（当文件面板收起时仍可见传输进度与取消按钮）
                val sending = transferState as? TransferState.Sending
                AnimatedVisibility(
                    visible = sending != null && (!panelOpen || activeTab != AccessoryPanelTab.FILE),
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    if (sending != null) {
                        MiniTransferBar(
                            state = sending,
                            onCancel = viewModel::cancelTransfer
                        )
                    }
                }

                // 主内容区：欢迎空态 或 历史消息/文件气泡流
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    if (messages.isEmpty()) {
                        EmptyStatePanel(
                            connectionState = connectionState,
                            lastDevice = devices.firstOrNull(),
                            onScanClick = { showQrScanner = true },
                            onManualConnectClick = { showConnectSheet = true },
                            onQuickReconnect = { dev -> viewModel.connectDevice(dev) },
                            onOpenToolTab = { tab ->
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                activeTab = tab
                                panelOpen = true
                            }
                        )
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 12.dp,
                                bottom = 14.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom)
                        ) {
                            items(messages, key = { it.id }) { msg ->
                                MessageBubble(
                                    message = msg,
                                    dimmed = !isConnected,
                                    onClick = {
                                        if (!isConnected) return@MessageBubble
                                        if (msg.kind == MessageKind.TEXT) {
                                            if (mobileConfig.resendConfirm) {
                                                resendTarget = msg
                                            } else {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                viewModel.resendMessage(msg.text)
                                            }
                                        } else if (msg.retryUri != null) {
                                            viewModel.startUriTransfer(msg.retryUri, TransferKind.FILE)
                                        }
                                    },
                                    onLongClick = {
                                        if (msg.kind == MessageKind.TEXT) {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            menuTarget = msg
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                // 底部现代悬浮输入胶囊区（左侧 + 控制面板开关，中间输入框，右侧发送）
                BottomComposerDock(
                    value = inputValue,
                    isConnected = isConnected,
                    autoSend = autoSend,
                    panelOpen = panelOpen,
                    config = mobileConfig,
                    onTogglePanel = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val next = !panelOpen
                        if (next) {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                        }
                        panelOpen = next
                    },
                    onInputFocused = {
                        if (panelOpen) panelOpen = false
                    },
                    onValueChange = viewModel::onInputValueChange,
                    onClear = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.clearDraft()
                    },
                    onSend = {
                        if (viewModel.sendCurrentDraft()) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    },
                    onQuickAction = { item ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.triggerQuickKey(item.keys)
                    }
                )

                // 5 大控制面板抽屉（键盘 / 文件图片 / 触控板 / 鼠标摇杆 / 设置）
                AnimatedVisibility(
                    visible = panelOpen,
                    enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
                    exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut()
                ) {
                    AccessoryPanelHost(
                        activeTab = activeTab,
                        isConnected = isConnected,
                        autoSend = autoSend,
                        config = mobileConfig,
                        transferState = transferState,
                        onSelectTab = { tab ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            activeTab = tab
                        },
                        onSendKey = viewModel::triggerQuickKey,
                        onSendMouse = viewModel::sendMouse,
                        onPickFile = { filePicker.launch(arrayOf("*/*")) },
                        onPickPhoto = {
                            photoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onTakePhoto = {
                            val dir = File(context.cacheDir, "captures").apply { mkdirs() }
                            val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
                            val uri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file
                            )
                            pendingCaptureUri = uri
                            cameraCapture.launch(uri)
                        },
                        onCancelTransfer = viewModel::cancelTransfer,
                        onUpdateConfig = viewModel::updateServerConfig,
                        onToggleAutoSend = viewModel::setAutoSend
                    )
                }
            }
        }

        // TOFU 首次配对 4 位识别码核对全屏浮层
        val approval = connectionState as? ConnectionState.AwaitingApproval
        AnimatedVisibility(
            visible = approval != null,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            if (approval != null) {
                ApprovalOverlay(
                    hostName = approval.target.displayName,
                    pin = approval.pin,
                    onCancel = { viewModel.disconnect() }
                )
            }
        }
    }

    if (showConnectSheet) {
        ConnectSheet(
            devices = devices,
            discoveredPcs = discoveredPcs,
            scanningLan = scanningLan,
            connectionState = connectionState,
            onDismiss = { showConnectSheet = false },
            onRefreshLan = viewModel::scanLanPcs,
            onSelectDiscoveredPc = viewModel::connectDiscoveredPc,
            onScanQr = { showQrScanner = true },
            onConnectRawUrl = { url -> viewModel.connectRawUrl(url) },
            onSelectDevice = { dev -> viewModel.connectDevice(dev) },
            onDeleteDevice = { dev -> viewModel.deleteDevice(dev) },
            onDisconnect = { viewModel.disconnect() }
        )
    }

    if (showQrScanner) {
        QrScannerDialog(
            onDismiss = { showQrScanner = false },
            onResult = { scanned ->
                showQrScanner = false
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                viewModel.connectRawUrl(scanned)
            }
        )
    }

    resendTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { resendTarget = null },
            shape = RoundedCornerShape(24.dp),
            title = { Text("重新上屏？") },
            text = {
                Text(
                    text = target.text,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        resendTarget = null
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.resendMessage(target.text)
                    },
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("发送")
                }
            },
            dismissButton = {
                TextButton(onClick = { resendTarget = null }) {
                    Text("取消")
                }
            }
        )
    }

    menuTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { menuTarget = null },
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = target.text,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ActionSheetRow(label = "再次发送到电脑", enabled = isConnected) {
                        menuTarget = null
                        viewModel.resendMessage(target.text)
                    }
                    ActionSheetRow(label = "填入输入框编辑") {
                        menuTarget = null
                        viewModel.fillDraft(target.text)
                    }
                    ActionSheetRow(label = "复制到手机剪贴板") {
                        menuTarget = null
                        clipboard.setText(AnnotatedString(target.text))
                    }
                    ActionSheetRow(
                        label = "删除这条记录",
                        color = MaterialTheme.colorScheme.error
                    ) {
                        menuTarget = null
                        viewModel.deleteMessage(target.id)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { menuTarget = null }) {
                    Text("关闭")
                }
            }
        )
    }
}

@Composable
private fun MiniTransferBar(
    state: TransferState.Sending,
    onCancel: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (state.waitingConfirm) "等待确认：${state.fileName}"
                    else "正在发送 ${state.fileName} (${formatSize(state.sentBytes)}/${formatSize(state.totalBytes)})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${(state.progress * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
                TextButton(
                    onClick = onCancel,
                    enabled = !state.canceling,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text("取消", color = Rose500, style = MaterialTheme.typography.labelMedium)
                }
            }
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { state.progress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)
            )
        }
    }
}

@Composable
private fun ActionSheetRow(
    label: String,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) color else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
        )
    }
}

@Composable
private fun TopHeaderBar(
    connectionState: ConnectionState,
    autoSend: Boolean,
    onStatusClick: () -> Unit,
    onToggleAutoSend: () -> Unit,
    onScanClick: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val dotColor by animateColorAsState(
                targetValue = when (connectionState) {
                    is ConnectionState.Connected -> Emerald500
                    is ConnectionState.Connecting,
                    is ConnectionState.AwaitingApproval -> Amber500
                    is ConnectionState.Disconnected -> Rose500
                    ConnectionState.Idle -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                label = "statusDot"
            )

            val titleText = when (connectionState) {
                is ConnectionState.Connected -> connectionState.target.displayName
                is ConnectionState.Connecting -> "连接中…"
                is ConnectionState.AwaitingApproval -> "等待确认…"
                is ConnectionState.Disconnected -> connectionState.target?.displayName ?: "未连接"
                ConnectionState.Idle -> "连接电脑"
            }

            val subBadge = when (connectionState) {
                is ConnectionState.Connected -> {
                    val rtt = connectionState.rttMs?.let { " · ${it}ms" } ?: ""
                    "E2EE$rtt"
                }
                else -> null
            }

            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .weight(1f)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .clip(CircleShape)
                    .clickable(onClick = onStatusClick)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (connectionState is ConnectionState.Connecting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 2.dp,
                            color = Amber500
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                    }

                    Spacer(Modifier.width(9.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (subBadge != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.Lock,
                                    contentDescription = null,
                                    tint = Emerald500,
                                    modifier = Modifier.size(10.dp)
                                )
                                Text(
                                    text = subBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    Icon(
                        imageVector = AppIcons.ChevronDown,
                        contentDescription = "切换电脑",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            val modeBg by animateColorAsState(
                targetValue = if (autoSend) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainer,
                label = "autoModeBg"
            )
            val modeFg by animateColorAsState(
                targetValue = if (autoSend) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
                label = "autoModeFg"
            )

            Surface(
                shape = CircleShape,
                color = modeBg,
                modifier = Modifier
                    .border(
                        1.dp,
                        if (autoSend) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                        else MaterialTheme.colorScheme.outlineVariant,
                        CircleShape
                    )
                    .clip(CircleShape)
                    .clickable(onClick = onToggleAutoSend)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.Bolt,
                        contentDescription = null,
                        tint = modeFg,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = if (autoSend) "自动" else "手动",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = modeFg
                    )
                }
            }

            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .size(40.dp)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            ) {
                IconButton(onClick = onScanClick) {
                    Icon(
                        imageVector = AppIcons.QrScan,
                        contentDescription = "扫码连接",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineBanner(
    reason: String,
    needsRescan: Boolean,
    onAction: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = reason,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                color = MaterialTheme.colorScheme.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            TextButton(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
            ) {
                Text(
                    text = if (needsRescan) "重新扫码" else "重试",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun EmptyStatePanel(
    connectionState: ConnectionState,
    lastDevice: SavedDevice?,
    onScanClick: () -> Unit,
    onManualConnectClick: () -> Unit,
    onQuickReconnect: (SavedDevice) -> Unit,
    onOpenToolTab: (AccessoryPanelTab) -> Unit
) {
    val isConnected = connectionState is ConnectionState.Connected

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.18f)
                            )
                        )
                    )
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AppIcons.Mic,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(30.dp)
                )
            }

            Spacer(Modifier.height(16.dp))

            if (isConnected) {
                Text(
                    text = "端到端加密已就绪",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "点击下方输入框开始语音输入，或快速打开遥控与文件传输面板",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(20.dp))
                // 快捷功能入口胶囊（让 5 大功能一眼可见）
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    listOf(
                        AccessoryPanelTab.FILE,
                        AccessoryPanelTab.TOUCHPAD,
                        AccessoryPanelTab.KEYBOARD,
                        AccessoryPanelTab.MOUSE
                    ).forEach { tab ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .weight(1f)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { onOpenToolTab(tab) }
                        ) {
                            Column(
                                modifier = Modifier.padding(vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            } else {
                Text(
                    text = "PhoneMic 原生语音终端",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "语音实时上屏 · 触控板与摇杆遥控 · 文件与剪贴板传图，独立应用秒速切换",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(Modifier.height(22.dp))

                Button(
                    onClick = onScanClick,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth(0.78f)
                        .height(50.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.QrScan,
                        contentDescription = null,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("扫码连接电脑", style = MaterialTheme.typography.titleMedium)
                }

                Spacer(Modifier.height(10.dp))

                if (lastDevice != null) {
                    FilledTonalButton(
                        onClick = { onQuickReconnect(lastDevice) },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth(0.78f)
                            .height(46.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "重连 ${lastDevice.name}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }

                TextButton(onClick = onManualConnectClick) {
                    Text(
                        text = "手动输入 IP 地址",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    dimmed: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val timeText = remember(message.timestampMs) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestampMs))
    }

    val (bg, fg) = when (message.kind) {
        MessageKind.TEXT -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        MessageKind.FILE_DONE -> Emerald500.copy(alpha = 0.16f) to MaterialTheme.colorScheme.onSurface
        MessageKind.FILE_CANCELED -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
        MessageKind.FILE_FAILED -> Rose500.copy(alpha = 0.15f) to MaterialTheme.colorScheme.error
    }

    val shape = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 6.dp,
        bottomStart = 20.dp,
        bottomEnd = 20.dp
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Surface(
            shape = shape,
            color = bg.copy(alpha = if (dimmed) bg.alpha * 0.6f else bg.alpha),
            tonalElevation = 1.dp,
            modifier = Modifier
                .widthIn(max = 310.dp)
                .clip(shape)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick
                )
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp)
            ) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = fg
                )
                if (!message.subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = if (message.retryUri != null) "${message.subtitle}（点按重发）" else message.subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = fg.copy(alpha = 0.72f)
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = fg.copy(alpha = 0.58f),
                    modifier = Modifier.align(Alignment.End)
                )
            }
        }
    }
}

@Composable
private fun BottomComposerDock(
    value: TextFieldValue,
    isConnected: Boolean,
    autoSend: Boolean,
    panelOpen: Boolean,
    config: MobileConfig,
    onTogglePanel: () -> Unit,
    onInputFocused: () -> Unit,
    onValueChange: (TextFieldValue) -> Unit,
    onClear: () -> Unit,
    onSend: () -> Unit,
    onQuickAction: (QuickActionItem) -> Unit
) {
    val hasText = value.text.isNotBlank()
    val plusRotation by animateFloatAsState(if (panelOpen) 45f else 0f, label = "plusRotate")

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // 可选 PC 同步快捷按键条
                if (config.showQuickBar && config.quickActions.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(config.quickActions, key = { it.keys }) { item ->
                            val chipBg = when (item.tone) {
                                "primary" -> MaterialTheme.colorScheme.primary
                                "danger" -> MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                                else -> MaterialTheme.colorScheme.surfaceContainerHigh
                            }
                            val chipFg = when (item.tone) {
                                "primary" -> MaterialTheme.colorScheme.onPrimary
                                "danger" -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurface
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = chipBg,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = isConnected) { onQuickAction(item) }
                            ) {
                                Text(
                                    text = item.label,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                    color = if (isConnected) chipFg else chipFg.copy(alpha = 0.45f),
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }

                // 主输入胶囊行：[ + 展开5大功能面板 ] [ 输入框 + 清空 ] [ 发送 ]
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // + 按钮：随时一键展开 / 收起 键盘·文件·触控板·摇杆·设置 5 大面板
                    val plusBg by animateColorAsState(
                        if (panelOpen) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainer,
                        label = "plusBg"
                    )
                    val plusFg by animateColorAsState(
                        if (panelOpen) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurface,
                        label = "plusFg"
                    )
                    Surface(
                        shape = CircleShape,
                        color = plusBg,
                        modifier = Modifier
                            .size(46.dp)
                            .border(
                                1.dp,
                                if (panelOpen) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                                else MaterialTheme.colorScheme.outlineVariant,
                                CircleShape
                            )
                    ) {
                        IconButton(onClick = onTogglePanel) {
                            Icon(
                                imageVector = AppIcons.Add,
                                contentDescription = if (panelOpen) "收起控制面板" else "展开控制面板",
                                tint = plusFg,
                                modifier = Modifier
                                    .size(22.dp)
                                    .rotate(plusRotation)
                            )
                        }
                    }

                    // 圆角胶囊输入框（原生 BasicTextField，与第三方语音输入法 0 隔阂）
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .weight(1f)
                            .border(
                                width = 1.dp,
                                color = if (hasText && isConnected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                                shape = RoundedCornerShape(24.dp)
                            )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (value.text.isEmpty()) {
                                    Text(
                                        text = when {
                                            !isConnected -> "连接电脑后即可语音输入…"
                                            autoSend -> "点击说话，识别完自动上屏…"
                                            else -> "点击输入，点右侧按钮发送…"
                                        },
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = value,
                                    onValueChange = onValueChange,
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                                        color = MaterialTheme.colorScheme.onSurface
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    maxLines = 5,
                                    keyboardOptions = KeyboardOptions(
                                        imeAction = if (autoSend) ImeAction.Default else ImeAction.Send
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onSend = { onSend() }
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .onFocusChanged { focusState ->
                                            if (focusState.isFocused) onInputFocused()
                                        }
                                )
                            }

                            if (config.showClearBtn && value.text.isNotEmpty()) {
                                IconButton(
                                    onClick = onClear,
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        imageVector = AppIcons.Close,
                                        contentDescription = "清空输入",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    // 发送按钮
                    val canSend = hasText && isConnected
                    val sendBg by animateColorAsState(
                        targetValue = if (canSend) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                        label = "sendBtnBg"
                    )
                    val sendFg by animateColorAsState(
                        targetValue = if (canSend) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        label = "sendBtnFg"
                    )

                    Surface(
                        shape = CircleShape,
                        color = sendBg,
                        modifier = Modifier.size(46.dp)
                    ) {
                        IconButton(
                            onClick = onSend,
                            enabled = canSend
                        ) {
                            Icon(
                                imageVector = AppIcons.Send,
                                contentDescription = "发送",
                                tint = sendFg,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
