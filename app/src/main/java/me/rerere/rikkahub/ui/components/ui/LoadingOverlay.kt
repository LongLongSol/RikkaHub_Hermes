package me.rerere.rikkahub.ui.components.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val FullscreenPopupPositionProvider = object : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = IntOffset.Zero
}

/**
 * 统一加载遮罩弹窗：
 * - 半透明 scrim 覆盖全屏，居中圆形转圈 + 可选单行说明文字（无细进度条、无骨架屏）；
 * - 使用非抢焦 [Popup]，不窃取输入框焦点、不吞掉系统返回键；
 * - 默认 [allowDismiss] = false 时点击遮罩不关闭；[allowDismiss] = true 时点击遮罩或按返回键触发 [onDismissRequest]。
 */
@Composable
fun LoadingOverlay(
    visible: Boolean,
    message: String? = null,
    modifier: Modifier = Modifier,
    allowDismiss: Boolean = false,
    onDismissRequest: () -> Unit = {},
) {
    if (!visible) return

    BackHandler(enabled = allowDismiss, onBack = onDismissRequest)

    Popup(
        popupPositionProvider = FullscreenPopupPositionProvider,
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            clippingEnabled = false,
        ),
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.36f))
                .pointerInput(allowDismiss, onDismissRequest) {
                    detectTapGestures(
                        onTap = {
                            if (allowDismiss) onDismissRequest()
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                tonalElevation = 6.dp,
                shadowElevation = 8.dp,
                modifier = Modifier
                    .widthIn(min = 108.dp, max = 280.dp)
                    .pointerInput(Unit) {
                        detectTapGestures { /* 卡片自身不透传也不触发外部关闭 */ }
                    },
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(36.dp),
                        strokeWidth = 3.5.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (!message.isNullOrBlank()) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 订阅 [LoadingCoordinator] 并渲染进程内唯一遮罩。
 * 多个页面/弹层同时调用时，仅由 [LoadingCoordinator.activeHostId] 选中的单一宿主渲染，确保同屏最多一个遮罩。
 */
@Composable
fun GlobalLoadingOverlay(
    priority: Int = 0,
    allowDismiss: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val hostId = remember { LoadingCoordinator.allocateHostId() }
    DisposableEffect(hostId, priority) {
        LoadingCoordinator.registerHost(hostId, priority)
        onDispose { LoadingCoordinator.unregisterHost(hostId) }
    }
    val activeHostId by LoadingCoordinator.activeHostId.collectAsStateWithLifecycle()
    if (activeHostId != hostId) return

    val isLoading by LoadingCoordinator.isLoading.collectAsStateWithLifecycle()
    val message by LoadingCoordinator.message.collectAsStateWithLifecycle()
    LoadingOverlay(
        visible = isLoading,
        message = message,
        modifier = modifier,
        allowDismiss = allowDismiss,
        onDismissRequest = {
            if (allowDismiss) LoadingCoordinator.clearAll()
        },
    )
}

/**
 * 将某个 Composable 内的局部加载状态绑定到 [LoadingCoordinator]；
 * 离开组合时自动调用 [LoadingCoordinator.hide]，避免残留遮罩。
 */
@Composable
fun LoadingOverlayEffect(
    source: String,
    visible: Boolean,
    message: String? = null,
) {
    LaunchedEffect(source, visible, message) {
        LoadingCoordinator.setVisible(source, visible, message)
    }
    DisposableEffect(source) {
        onDispose { LoadingCoordinator.hide(source) }
    }
}
