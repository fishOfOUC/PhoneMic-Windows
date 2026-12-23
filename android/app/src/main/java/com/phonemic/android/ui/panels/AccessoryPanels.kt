package com.phonemic.android.ui.panels

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phonemic.android.protocol.MobileConfig
import com.phonemic.android.protocol.TransferKind
import com.phonemic.android.protocol.TransferState
import com.phonemic.android.ui.components.AppIcons
import com.phonemic.android.ui.theme.Amber500
import com.phonemic.android.ui.theme.Emerald500
import com.phonemic.android.ui.theme.Rose500
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sign

enum class AccessoryPanelTab(val label: String, val icon: ImageVector) {
    KEYBOARD("键盘", AppIcons.Keyboard),
    FILE("文件", AppIcons.Folder),
    TOUCHPAD("触控板", AppIcons.Touchpad),
    MOUSE("摇杆", AppIcons.Joystick),
    SETTINGS("设置", AppIcons.Settings)
}

/**
 * 底部控制面板宿主（对应原网页端 `+` 按钮展开的 5 大面板）。
 */
@Composable
fun AccessoryPanelHost(
    activeTab: AccessoryPanelTab,
    isConnected: Boolean,
    autoSend: Boolean,
    config: MobileConfig,
    transferState: TransferState,
    onSelectTab: (AccessoryPanelTab) -> Unit,
    onSendKey: (String) -> Unit,
    onSendMouse: (action: String, dx: Int?, dy: Int?, btn: String?, delta: Int?) -> Unit,
    onPickFile: () -> Unit,
    onPickPhoto: () -> Unit,
    onTakePhoto: () -> Unit,
    onCancelTransfer: () -> Unit,
    onUpdateConfig: (String, Any) -> Unit,
    onToggleAutoSend: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 5 标签页切换条
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AccessoryPanelTab.entries.forEach { tab ->
                    val selected = tab == activeTab
                    val bg by animateColorAsState(
                        if (selected) MaterialTheme.colorScheme.primaryContainer
                        else Color.Transparent,
                        label = "tabBg"
                    )
                    val fg by animateColorAsState(
                        if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        label = "tabFg"
                    )
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = bg,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onSelectTab(tab) }
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = fg,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = fg,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // 固定舒适高度的面板内容区（类似软键盘高度，不把聊天流顶飞）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(312.dp)
            ) {
                when (activeTab) {
                    AccessoryPanelTab.KEYBOARD -> KeyboardPanelView(
                        enabled = isConnected,
                        onSendKey = onSendKey
                    )
                    AccessoryPanelTab.FILE -> FilePanelView(
                        isConnected = isConnected,
                        transferState = transferState,
                        onPickFile = onPickFile,
                        onPickPhoto = onPickPhoto,
                        onTakePhoto = onTakePhoto,
                        onCancelTransfer = onCancelTransfer
                    )
                    AccessoryPanelTab.TOUCHPAD -> TouchpadPanelView(
                        enabled = isConnected,
                        onSendMouse = onSendMouse,
                        onSendKey = onSendKey
                    )
                    AccessoryPanelTab.MOUSE -> MouseJoystickPanelView(
                        enabled = isConnected,
                        onSendMouse = onSendMouse,
                        onSendKey = onSendKey
                    )
                    AccessoryPanelTab.SETTINGS -> SettingsPanelView(
                        isConnected = isConnected,
                        autoSend = autoSend,
                        config = config,
                        onToggleAutoSend = onToggleAutoSend,
                        onUpdateConfig = onUpdateConfig
                    )
                }
            }
        }
    }
}

// ============================================================================
// 1. 键盘面板（5 行 × 4 列 = 20 键，支持长按连发 + 柔和语义分组配色）
// ============================================================================

private enum class KeyTone { NEUTRAL, PRIMARY, SUCCESS, DANGER, AMBER, BLUE, VIOLET }

private data class KeyActionDef(
    val label: String,
    val keys: String,
    val tone: KeyTone,
    val repeat: Boolean = false
)

private val KEYBOARD_ROWS = listOf(
    listOf(
        KeyActionDef("Esc", "esc", KeyTone.NEUTRAL),
        KeyActionDef("Space", "space", KeyTone.NEUTRAL, repeat = true),
        KeyActionDef("⇧Enter", "shift+enter", KeyTone.NEUTRAL),
        KeyActionDef("Enter", "enter", KeyTone.PRIMARY)
    ),
    listOf(
        KeyActionDef("Ctrl+Z", "ctrl+z", KeyTone.SUCCESS),
        KeyActionDef("清空", "ctrl+a, delete", KeyTone.DANGER),
        KeyActionDef("Del", "delete", KeyTone.DANGER, repeat = true),
        KeyActionDef("⌫", "backspace", KeyTone.DANGER, repeat = true)
    ),
    listOf(
        KeyActionDef("Ctrl+Y", "ctrl+y", KeyTone.SUCCESS),
        KeyActionDef("Tab", "tab", KeyTone.AMBER),
        KeyActionDef("⇧Tab", "shift+tab", KeyTone.AMBER),
        KeyActionDef("Alt+Tab", "alt+tab", KeyTone.AMBER)
    ),
    listOf(
        KeyActionDef("PgUp", "pageup", KeyTone.BLUE, repeat = true),
        KeyActionDef("Home", "home", KeyTone.BLUE),
        KeyActionDef("↑", "up", KeyTone.VIOLET, repeat = true),
        KeyActionDef("End", "end", KeyTone.BLUE)
    ),
    listOf(
        KeyActionDef("PgDn", "pagedown", KeyTone.BLUE, repeat = true),
        KeyActionDef("←", "left", KeyTone.VIOLET, repeat = true),
        KeyActionDef("↓", "down", KeyTone.VIOLET, repeat = true),
        KeyActionDef("→", "right", KeyTone.VIOLET, repeat = true)
    )
)

@Composable
private fun KeyboardPanelView(
    enabled: Boolean,
    onSendKey: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        KEYBOARD_ROWS.forEach { row ->
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                row.forEach { def ->
                    RepeatableActionKey(
                        label = def.label,
                        tone = def.tone,
                        repeat = def.repeat,
                        enabled = enabled,
                        onTrigger = { onSendKey(def.keys) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            }
        }
    }
}

@Composable
private fun RepeatableActionKey(
    label: String,
    tone: KeyTone,
    repeat: Boolean,
    enabled: Boolean,
    onTrigger: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentTrigger by rememberUpdatedState(onTrigger)
    var pressed by remember { mutableStateOf(false) }

    val (baseBg, baseBorder, baseFg) = when (tone) {
        KeyTone.PRIMARY -> Triple(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.onPrimary
        )
        KeyTone.SUCCESS -> Triple(
            Emerald500.copy(alpha = 0.14f),
            Emerald500.copy(alpha = 0.40f),
            Emerald500
        )
        KeyTone.DANGER -> Triple(
            Rose500.copy(alpha = 0.13f),
            Rose500.copy(alpha = 0.38f),
            Rose500
        )
        KeyTone.AMBER -> Triple(
            Amber500.copy(alpha = 0.14f),
            Amber500.copy(alpha = 0.40f),
            Amber500
        )
        KeyTone.BLUE -> Triple(
            Color(0xFF3B82F6).copy(alpha = 0.14f),
            Color(0xFF3B82F6).copy(alpha = 0.38f),
            Color(0xFF3B82F6)
        )
        KeyTone.VIOLET -> Triple(
            Color(0xFF8B5CF6).copy(alpha = 0.15f),
            Color(0xFF8B5CF6).copy(alpha = 0.40f),
            Color(0xFF8B5CF6)
        )
        KeyTone.NEUTRAL -> Triple(
            MaterialTheme.colorScheme.surfaceContainer,
            MaterialTheme.colorScheme.outlineVariant,
            MaterialTheme.colorScheme.onSurface
        )
    }

    val alpha = if (enabled) (if (pressed) 0.72f else 1f) else 0.4f

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = baseBg.copy(alpha = baseBg.alpha * alpha),
        modifier = modifier
            .border(1.dp, baseBorder.copy(alpha = baseBorder.alpha * alpha), RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .pointerInput(enabled, repeat) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentTrigger()

                    val repeatJob = if (repeat) {
                        scope.launch {
                            delay(360L)
                            while (isActive) {
                                currentTrigger()
                                delay(70L)
                            }
                        }
                    } else null

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.all { !it.pressed }) break
                        }
                    } finally {
                        repeatJob?.cancel()
                        pressed = false
                    }
                }
            }
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (tone == KeyTone.PRIMARY) FontWeight.SemiBold else FontWeight.Medium,
                    fontSize = 13.sp
                ),
                color = baseFg.copy(alpha = if (enabled) 1f else 0.45f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ============================================================================
// 2. 文件与图片面板（传文件到下载目录 / 传图片或拍照直写电脑剪贴板）
// ============================================================================

@Composable
private fun FilePanelView(
    isConnected: Boolean,
    transferState: TransferState,
    onPickFile: () -> Unit,
    onPickPhoto: () -> Unit,
    onTakePhoto: () -> Unit,
    onCancelTransfer: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        when (transferState) {
            is TransferState.Sending -> {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(22.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (transferState.kind == TransferKind.PHOTO) AppIcons.Photo else AppIcons.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = transferState.fileName,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val statusText = when {
                                    transferState.canceling -> "正在安全取消…"
                                    transferState.waitingConfirm -> "等待电脑确认写入…"
                                    else -> "${formatSize(transferState.sentBytes)} / ${formatSize(transferState.totalBytes)}"
                                }
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = "${(transferState.progress * 100).roundToInt()}%",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        LinearProgressIndicator(
                            progress = { transferState.progress.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(CircleShape),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )

                        OutlinedButton(
                            onClick = onCancelTransfer,
                            enabled = !transferState.canceling,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Rose500),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (transferState.canceling) "正在取消…" else "取消发送")
                        }
                    }
                }
            }
            TransferState.Idle -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        TransferOptionCard(
                            icon = AppIcons.Folder,
                            title = "传文件到电脑",
                            subtitle = "存至电脑 Downloads/PhoneMic",
                            accent = MaterialTheme.colorScheme.primary,
                            enabled = isConnected,
                            onClick = onPickFile,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )

                        TransferOptionCard(
                            icon = AppIcons.Photo,
                            title = "图片到剪贴板",
                            subtitle = "选图直写剪贴板，Ctrl+V 即用",
                            accent = Emerald500,
                            enabled = isConnected,
                            onClick = onPickPhoto,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    }

                    // 快捷拍照传图到电脑剪贴板
                    FilledTonalButton(
                        onClick = onTakePhoto,
                        enabled = isConnected,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Camera,
                            contentDescription = null,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("随手拍一张 → 直传电脑剪贴板", style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp))
                    }

                    Text(
                        text = "提示：也可以在相册 / 微信 / 文件管理里点「分享 → PhoneMic」直传",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferOptionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
            .border(
                1.dp,
                if (enabled) accent.copy(alpha = 0.35f) else MaterialTheme.colorScheme.outlineVariant,
                RoundedCornerShape(22.dp)
            )
            .clip(RoundedCornerShape(22.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(accent.copy(alpha = if (enabled) 0.14f else 0.06f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent.copy(alpha = if (enabled) 1f else 0.4f),
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.45f),
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.9f else 0.45f),
                textAlign = TextAlign.Center
            )
        }
    }
}

// ============================================================================
// 3. 触控板面板（单指平滑移动、单指轻点左键、双指轻点右键、双指滑动滚轮）
// ============================================================================

@Composable
private fun TouchpadPanelView(
    enabled: Boolean,
    onSendMouse: (action: String, dx: Int?, dy: Int?, btn: String?, delta: Int?) -> Unit,
    onSendKey: (String) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val sendMouseRef by rememberUpdatedState(onSendMouse)
    var dragLocked by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            if (dragLocked) {
                sendMouseRef("up", null, null, "left", null)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 触控板主表面
        val dotColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.14f)
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .border(
                    width = if (dragLocked) 1.5.dp else 1.dp,
                    color = if (dragLocked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(20.dp)
                )
                .clip(RoundedCornerShape(20.dp))
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    var remX = 0f
                    var remY = 0f
                    var scrollAcc = 0f

                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        val startTime = System.currentTimeMillis()
                        var maxPointers = 1
                        var totalMove = 0f
                        var prevCentroid = firstDown.position
                        var prevCount = 1

                        while (true) {
                            val event = awaitPointerEvent()
                            val active = event.changes.filter { it.pressed }
                            if (active.isEmpty()) break

                            if (active.size > maxPointers) maxPointers = active.size

                            val centroid = active.fold(Offset.Zero) { acc, c -> acc + c.position } / active.size.toFloat()

                            if (active.size == prevCount) {
                                val delta = centroid - prevCentroid
                                totalMove += hypot(delta.x, delta.y)

                                if (active.size == 1) {
                                    // 单指平滑移动（速度自适应微加速 + 小数余量累加）
                                    val speed = hypot(delta.x, delta.y)
                                    val gain = (1.35f + (speed * 0.035f).coerceAtMost(1.8f))
                                    val mx = delta.x * gain + remX
                                    val my = delta.y * gain + remY
                                    val ix = mx.toInt()
                                    val iy = my.toInt()
                                    remX = mx - ix
                                    remY = my - iy
                                    if (ix != 0 || iy != 0) {
                                        sendMouseRef("move", ix, iy, null, null)
                                    }
                                } else if (active.size >= 2) {
                                    // 双指竖向滚动
                                    scrollAcc += delta.y
                                    val step = 28f
                                    while (abs(scrollAcc) >= step) {
                                        val dir = if (scrollAcc > 0f) 120 else -120
                                        sendMouseRef("wheel", null, null, null, dir)
                                        scrollAcc -= sign(scrollAcc) * step
                                    }
                                }
                            }

                            prevCentroid = centroid
                            prevCount = active.size
                            active.forEach { it.consume() }
                        }

                        val elapsed = System.currentTimeMillis() - startTime
                        if (elapsed < 220L && totalMove < 18f) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (maxPointers >= 2) {
                                sendMouseRef("click", null, null, "right", null)
                            } else {
                                sendMouseRef("click", null, null, "left", null)
                            }
                        }
                    }
                }
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // 极简点阵触控纹理
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val spacing = 22.dp.toPx()
                    var y = spacing
                    while (y < size.height) {
                        var x = spacing
                        while (x < size.width) {
                            drawCircle(dotColor, radius = 1.2.dp.toPx(), center = Offset(x, y))
                            x += spacing
                        }
                        y += spacing
                    }
                }
                Text(
                    text = if (dragLocked) "拖拽已锁定 · 单指滑动拖拽" else "单指移动 · 轻点左键 · 双指右键 / 滚轮",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (dragLocked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                )
            }
        }

        // 触控板底部快捷操作行
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RepeatableActionKey(
                label = "左键",
                tone = KeyTone.NEUTRAL,
                repeat = false,
                enabled = enabled,
                onTrigger = { onSendMouse("click", null, null, "left", null) },
                modifier = Modifier
                    .weight(1.2f)
                    .fillMaxHeight()
            )
            RepeatableActionKey(
                label = if (dragLocked) "释放拖拽" else "拖拽",
                tone = if (dragLocked) KeyTone.PRIMARY else KeyTone.AMBER,
                repeat = false,
                enabled = enabled,
                onTrigger = {
                    val next = !dragLocked
                    dragLocked = next
                    onSendMouse(if (next) "down" else "up", null, null, "left", null)
                },
                modifier = Modifier
                    .weight(1.1f)
                    .fillMaxHeight()
            )
            RepeatableActionKey(
                label = "双击",
                tone = KeyTone.BLUE,
                repeat = false,
                enabled = enabled,
                onTrigger = { onSendMouse("double", null, null, "left", null) },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
            RepeatableActionKey(
                label = "右键",
                tone = KeyTone.NEUTRAL,
                repeat = false,
                enabled = enabled,
                onTrigger = { onSendMouse("click", null, null, "right", null) },
                modifier = Modifier
                    .weight(1.2f)
                    .fillMaxHeight()
            )
            RepeatableActionKey(
                label = "Enter",
                tone = KeyTone.PRIMARY,
                repeat = false,
                enabled = enabled,
                onTrigger = { onSendKey("enter") },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        }
    }
}

// ============================================================================
// 4. 鼠标摇杆面板（虚拟摇杆速度模型 + 4×4 动作按钮网格）
// ============================================================================

@Composable
private fun MouseJoystickPanelView(
    enabled: Boolean,
    onSendMouse: (action: String, dx: Int?, dy: Int?, btn: String?, delta: Int?) -> Unit,
    onSendKey: (String) -> Unit
) {
    val sendMouseRef by rememberUpdatedState(onSendMouse)
    var knobOffset by remember { mutableStateOf(Offset.Zero) }
    var activeNormX by remember { mutableFloatStateOf(0f) }
    var activeNormY by remember { mutableFloatStateOf(0f) }
    var isDraggingStick by remember { mutableStateOf(false) }
    var dragLocked by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            if (dragLocked) {
                sendMouseRef("up", null, null, "left", null)
            }
        }
    }

    // 60fps 速度模型发射循环（远快近慢，带余量累加）
    LaunchedEffect(isDraggingStick, enabled) {
        if (!isDraggingStick || !enabled) return@LaunchedEffect
        var remX = 0f
        var remY = 0f
        while (isActive && isDraggingStick) {
            val mag = hypot(activeNormX, activeNormY).coerceIn(0f, 1f)
            if (mag > 0.08f) {
                val curved = ((mag - 0.08f) / 0.92f).let { it * it } * 22f + 1.2f
                val vx = (activeNormX / mag) * curved + remX
                val vy = (activeNormY / mag) * curved + remY
                val ix = vx.toInt()
                val iy = vy.toInt()
                remX = vx - ix
                remY = vy - iy
                if (ix != 0 || iy != 0) {
                    sendMouseRef("move", ix, iy, null, null)
                }
            }
            delay(16L)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 左侧：虚拟摇杆 + 拖拽锁定开关
        Column(
            modifier = Modifier
                .weight(0.92f)
                .fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            val primary = MaterialTheme.colorScheme.primary
            val trackBg = MaterialTheme.colorScheme.surface
            val trackBorder = MaterialTheme.colorScheme.outlineVariant

            Box(
                modifier = Modifier
                    .weight(1f)
                    .aspectRatio(1f, matchHeightConstraintsFirst = false)
                    .padding(6.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(enabled) {
                            if (!enabled) return@pointerInput
                            detectDragGestures(
                                onDragStart = { start ->
                                    isDraggingStick = true
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    val maxR = minOf(size.width, size.height) * 0.34f
                                    val v = start - center
                                    val dist = hypot(v.x, v.y)
                                    val clamped = if (dist > maxR && dist > 0f) v * (maxR / dist) else v
                                    knobOffset = clamped
                                    activeNormX = (clamped.x / maxR).coerceIn(-1f, 1f)
                                    activeNormY = (clamped.y / maxR).coerceIn(-1f, 1f)
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    val maxR = minOf(size.width, size.height) * 0.34f
                                    val next = knobOffset + dragAmount
                                    val dist = hypot(next.x, next.y)
                                    val clamped = if (dist > maxR && dist > 0f) next * (maxR / dist) else next
                                    knobOffset = clamped
                                    activeNormX = (clamped.x / maxR).coerceIn(-1f, 1f)
                                    activeNormY = (clamped.y / maxR).coerceIn(-1f, 1f)
                                },
                                onDragEnd = {
                                    isDraggingStick = false
                                    knobOffset = Offset.Zero
                                    activeNormX = 0f
                                    activeNormY = 0f
                                },
                                onDragCancel = {
                                    isDraggingStick = false
                                    knobOffset = Offset.Zero
                                    activeNormX = 0f
                                    activeNormY = 0f
                                }
                            )
                        }
                ) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val outerR = minOf(size.width, size.height) / 2f
                    val knobR = outerR * 0.34f

                    // 外圈底座
                    drawCircle(color = trackBg, radius = outerR, center = center)
                    drawCircle(
                        color = if (isDraggingStick) primary.copy(alpha = 0.55f) else trackBorder,
                        radius = outerR,
                        center = center,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx())
                    )
                    // 辅助准星圈
                    drawCircle(
                        color = trackBorder.copy(alpha = 0.5f),
                        radius = outerR * 0.55f,
                        center = center,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx())
                    )
                    // 摇杆圆头
                    val knobCenter = center + knobOffset
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(primary, primary.copy(alpha = 0.78f)),
                            center = knobCenter,
                            radius = knobR
                        ),
                        radius = knobR,
                        center = knobCenter
                    )
                }
            }

            RepeatableActionKey(
                label = if (dragLocked) "释放左键" else "按住拖拽",
                tone = if (dragLocked) KeyTone.PRIMARY else KeyTone.AMBER,
                repeat = false,
                enabled = enabled,
                onTrigger = {
                    val next = !dragLocked
                    dragLocked = next
                    onSendMouse(if (next) "down" else "up", null, null, "left", null)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
            )
        }

        // 右侧：4×4 动作按钮网格
        Column(
            modifier = Modifier
                .weight(1.25f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RepeatableActionKey("左键", KeyTone.NEUTRAL, false, enabled, { onSendMouse("click", null, null, "left", null) }, Modifier.weight(1f).fillMaxHeight())
                RepeatableActionKey("右键", KeyTone.NEUTRAL, false, enabled, { onSendMouse("click", null, null, "right", null) }, Modifier.weight(1f).fillMaxHeight())
                RepeatableActionKey("⌫", KeyTone.DANGER, true, enabled, { onSendKey("backspace") }, Modifier.weight(1f).fillMaxHeight())
                RepeatableActionKey("Enter", KeyTone.PRIMARY, false, enabled, { onSendKey("enter") }, Modifier.weight(1f).fillMaxHeight())
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RepeatableActionKey("双击", KeyTone.BLUE, false, enabled, { onSendMouse("double", null, null, "left", null) }, Modifier.weight(1f).fillMaxHeight())
                RepeatableActionKey("清空", KeyTone.DANGER, false, enabled, { onSendKey("ctrl+a, delete") }, Modifier.weight(1f).fillMaxHeight())
                RepeatableActionKey("⇧Enter", KeyTone.NEUTRAL, false, enabled, { onSendKey("shift+enter") }, Modifier.weight(1f).fillMaxHeight())
                RepeatableActionKey("滚↑", KeyTone.BLUE, true, enabled, { onSendMouse("wheel", null, null, null, -120) }, Modifier.weight(1f).fillMaxHeight())
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RepeatableActionKey("重做", KeyTone.SUCCESS, false, enabled, { onSendKey("ctrl+y") }, Modifier.weight(1f).fillMaxHeight())
                RepeatableActionKey("↑", KeyTone.VIOLET, true, enabled, { onSendKey("up") }, Modifier.weight(1f).fillMaxHeight())
                RepeatableActionKey("撤销", KeyTone.SUCCESS, false, enabled, { onSendKey("ctrl+z") }, Modifier.weight(1f).fillMaxHeight())
                RepeatableActionKey("滚↓", KeyTone.BLUE, true, enabled, { onSendMouse("wheel", null, null, null, 120) }, Modifier.weight(1f).fillMaxHeight())
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RepeatableActionKey("←", KeyTone.VIOLET, true, enabled, { onSendKey("left") }, Modifier.weight(1f).fillMaxHeight())
                RepeatableActionKey("↓", KeyTone.VIOLET, true, enabled, { onSendKey("down") }, Modifier.weight(1f).fillMaxHeight())
                RepeatableActionKey("→", KeyTone.VIOLET, true, enabled, { onSendKey("right") }, Modifier.weight(1f).fillMaxHeight())
                RepeatableActionKey("Esc", KeyTone.NEUTRAL, false, enabled, { onSendKey("esc") }, Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

// ============================================================================
// 5. 设置面板（与 PC settings.json 双向实时热同步）
// ============================================================================

private data class QuickPreset(val keys: String, val label: String)

private val QUICK_ACTION_PRESETS = listOf(
    QuickPreset("ctrl+a, delete", "清空"),
    QuickPreset("ctrl+z", "撤销"),
    QuickPreset("ctrl+y", "重做"),
    QuickPreset("shift+enter", "⇧Enter"),
    QuickPreset("enter", "回车"),
    QuickPreset("backspace", "退格"),
    QuickPreset("esc", "Esc"),
    QuickPreset("tab", "Tab"),
    QuickPreset("ctrl+c", "复制"),
    QuickPreset("ctrl+v", "粘贴"),
    QuickPreset("alt+tab", "切窗口")
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsPanelView(
    isConnected: Boolean,
    autoSend: Boolean,
    config: MobileConfig,
    onToggleAutoSend: (Boolean) -> Unit,
    onUpdateConfig: (String, Any) -> Unit
) {
    var localMaxRecords by remember(config.maxRecords) { mutableIntStateOf(config.maxRecords) }
    val selectedKeys = remember(config.quickActions) { config.quickActions.map { it.keys } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = if (isConnected) "以下设置与电脑端实时同步" else "连接电脑后可同步修改设置",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        SettingSwitchRow(
            title = "语音识别后自动上屏",
            subtitle = "关闭则切为手动点击发送",
            checked = autoSend,
            enabled = true,
            onCheckedChange = onToggleAutoSend
        )

        SettingSwitchRow(
            title = "显示清空输入框按钮",
            subtitle = "输入框有内容时在左侧显示清空图标",
            checked = config.showClearBtn,
            enabled = isConnected,
            onCheckedChange = { onUpdateConfig("mobile_show_clear_btn", it) }
        )

        SettingSwitchRow(
            title = "点按气泡重发前确认",
            subtitle = "关闭后点按历史气泡会立刻重发到电脑",
            checked = config.resendConfirm,
            enabled = isConnected,
            onCheckedChange = { onUpdateConfig("mobile_resend_confirm", it) }
        )

        SettingSwitchRow(
            title = "输入框上方显示快捷按键栏",
            subtitle = "常用快捷键一键直达（最多选 6 个）",
            checked = config.showQuickBar,
            enabled = isConnected,
            onCheckedChange = { onUpdateConfig("mobile_show_quick_bar", it) }
        )

        if (config.showQuickBar) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                QUICK_ACTION_PRESETS.forEach { preset ->
                    val isSelected = preset.keys in selectedKeys
                    val canAdd = isSelected || selectedKeys.size < 6
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        modifier = Modifier
                            .border(
                                1.dp,
                                if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                                else MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(12.dp)
                            )
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = isConnected && canAdd) {
                                val next = if (isSelected) {
                                    selectedKeys.filterNot { it == preset.keys }
                                } else {
                                    (selectedKeys + preset.keys).take(6)
                                }
                                onUpdateConfig(
                                    "mobile_quick_actions",
                                    next.map { mapOf("keys" to it) }
                                )
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = AppIcons.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                            Text(
                                text = preset.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // 历史记录上限滑块 (5 - 50)
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "聊天记录保留条数",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "$localMaxRecords 条",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Slider(
                value = localMaxRecords.toFloat(),
                onValueChange = { localMaxRecords = it.roundToInt() },
                onValueChangeFinished = {
                    if (isConnected) {
                        onUpdateConfig("mobile_max_records", localMaxRecords)
                    }
                },
                valueRange = 5f..50f,
                steps = 44,
                enabled = isConnected
            )
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.5f)
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

fun formatSize(bytes: Long): String {
    if (bytes < 1024L) return "${bytes}B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format("%.1f MB", mb)
    return String.format("%.2f GB", mb / 1024.0)
}
