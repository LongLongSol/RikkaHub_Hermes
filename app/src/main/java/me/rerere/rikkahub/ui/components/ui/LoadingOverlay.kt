package me.rerere.rikkahub.ui.components.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private const val SKELETON_BREATH_DURATION_MS = 1200

private val LocalSkeletonAlphaProvider = compositionLocalOf<(() -> Float)?> { null }

private val FullscreenPopupPositionProvider = object : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = IntOffset.Zero
}

@Composable
private fun ProvideSkeletonBreath(
    content: @Composable () -> Unit,
) {
    if (LocalSkeletonAlphaProvider.current != null) {
        content()
        return
    }
    val transition = rememberInfiniteTransition(label = "skeleton_breath")
    val alphaState = transition.animateFloat(
        initialValue = 0.42f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = SKELETON_BREATH_DURATION_MS,
                easing = FastOutSlowInEasing,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "skeleton_alpha",
    )
    CompositionLocalProvider(
        LocalSkeletonAlphaProvider provides { alphaState.value },
        content = content,
    )
}

/**
 * 骨架占位灰块：
 * - 底色采用 [MaterialTheme.colorScheme.surfaceContainerHighest]；
 * - 1200ms 缓慢 alpha 呼吸动画（无高频闪烁）；
 * - 位于 [RegionLoading] / 骨架容器内部时共享同一个呼吸时钟，整体节奏一致且仅驱动绘制层 alpha。
 */
@Composable
fun SkeletonBlock(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(10.dp),
) {
    val inheritedProvider = LocalSkeletonAlphaProvider.current
    val alphaProvider: () -> Float = if (inheritedProvider != null) {
        inheritedProvider
    } else {
        val transition = rememberInfiniteTransition(label = "skeleton_block_breath")
        val alphaState = transition.animateFloat(
            initialValue = 0.42f,
            targetValue = 0.92f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = SKELETON_BREATH_DURATION_MS,
                    easing = FastOutSlowInEasing,
                ),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "skeleton_block_alpha",
        )
        val fallbackProvider: () -> Float = { alphaState.value }
        fallbackProvider
    }

    Box(
        modifier = modifier
            .graphicsLayer { alpha = alphaProvider() }
            .background(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = shape,
            ),
    )
}

/**
 * 竖排列表骨架占位：贴近真实列表条目结构（可选前导图标块 + 错落宽度的主副文本条）。
 */
@Composable
fun SkeletonListPlaceholder(
    items: Int = 6,
    itemHeight: Dp = 64.dp,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    verticalSpacing: Dp = 10.dp,
    showLeading: Boolean = true,
    showSubtitle: Boolean = true,
    itemShape: Shape = RoundedCornerShape(16.dp),
    itemContainerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
) {
    val titleFractions = remember { floatArrayOf(0.64f, 0.78f, 0.54f, 0.72f, 0.60f, 0.74f) }
    val subtitleFractions = remember { floatArrayOf(0.42f, 0.52f, 0.38f, 0.48f, 0.44f, 0.36f) }
    val compact = itemHeight < 48.dp

    ProvideSkeletonBreath {
        Column(
            modifier = modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(verticalSpacing),
        ) {
            repeat(items.coerceAtLeast(1)) { index ->
                val titleFraction = titleFractions[index % titleFractions.size]
                val subtitleFraction = subtitleFractions[index % subtitleFractions.size]
                Surface(
                    shape = itemShape,
                    color = itemContainerColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = itemHeight),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = if (compact) 12.dp else 14.dp,
                                vertical = if (compact) 8.dp else 12.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (showLeading) {
                            SkeletonBlock(
                                modifier = Modifier.size(if (compact) 24.dp else 36.dp),
                                shape = RoundedCornerShape(if (compact) 8.dp else 10.dp),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp),
                        ) {
                            SkeletonBlock(
                                modifier = Modifier
                                    .fillMaxWidth(titleFraction)
                                    .height(if (compact) 12.dp else 14.dp),
                                shape = RoundedCornerShape(6.dp),
                            )
                            if (showSubtitle && !compact) {
                                SkeletonBlock(
                                    modifier = Modifier
                                        .fillMaxWidth(subtitleFraction)
                                        .height(10.dp),
                                    shape = RoundedCornerShape(5.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 详情页 / 文档内容骨架占位：模拟标题块与若干段落文本行。
 */
@Composable
fun SkeletonDetailPlaceholder(
    paragraphs: Int = 4,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
) {
    val lineFractions = remember { floatArrayOf(0.92f, 0.84f, 0.68f, 0.96f, 0.76f, 0.58f) }

    ProvideSkeletonBreath {
        Column(
            modifier = modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            SkeletonBlock(
                modifier = Modifier
                    .fillMaxWidth(0.46f)
                    .height(20.dp),
                shape = RoundedCornerShape(8.dp),
            )
            repeat(paragraphs.coerceAtLeast(1)) { p ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val base = p * 2
                    SkeletonBlock(
                        modifier = Modifier
                            .fillMaxWidth(lineFractions[base % lineFractions.size])
                            .height(13.dp),
                        shape = RoundedCornerShape(6.dp),
                    )
                    SkeletonBlock(
                        modifier = Modifier
                            .fillMaxWidth(lineFractions[(base + 1) % lineFractions.size])
                            .height(13.dp),
                        shape = RoundedCornerShape(6.dp),
                    )
                    SkeletonBlock(
                        modifier = Modifier
                            .fillMaxWidth(lineFractions[(base + 2) % lineFractions.size])
                            .height(13.dp),
                        shape = RoundedCornerShape(6.dp),
                    )
                }
            }
        }
    }
}

/**
 * 设置页分段卡片组骨架占位：贴近 Material 3 Expressive [CardGroup] 分段形态。
 */
@Composable
fun SkeletonCardGroupPlaceholder(
    rows: Int = 4,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
) {
    val count = rows.coerceAtLeast(1)
    val titleFractions = remember { floatArrayOf(0.44f, 0.56f, 0.38f, 0.50f) }
    val subtitleFractions = remember { floatArrayOf(0.68f, 0.60f, 0.72f, 0.54f) }

    ProvideSkeletonBreath {
        Column(
            modifier = modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            repeat(count) { index ->
                val shape = when {
                    count == 1 -> RoundedCornerShape(20.dp)
                    index == 0 -> RoundedCornerShape(
                        topStart = 20.dp,
                        topEnd = 20.dp,
                        bottomStart = 6.dp,
                        bottomEnd = 6.dp,
                    )
                    index == count - 1 -> RoundedCornerShape(
                        topStart = 6.dp,
                        topEnd = 6.dp,
                        bottomStart = 20.dp,
                        bottomEnd = 20.dp,
                    )
                    else -> RoundedCornerShape(6.dp)
                }
                Surface(
                    shape = shape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        SkeletonBlock(
                            modifier = Modifier.size(36.dp),
                            shape = RoundedCornerShape(12.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SkeletonBlock(
                                modifier = Modifier
                                    .fillMaxWidth(titleFractions[index % titleFractions.size])
                                    .height(14.dp),
                                shape = RoundedCornerShape(6.dp),
                            )
                            SkeletonBlock(
                                modifier = Modifier
                                    .fillMaxWidth(subtitleFractions[index % subtitleFractions.size])
                                    .height(11.dp),
                                shape = RoundedCornerShape(5.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 统计页骨架占位：贴近热力图卡片 + 2x2 指标卡 + 趋势图卡片结构。
 */
@Composable
fun SkeletonStatsPlaceholder(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
) {
    ProvideSkeletonBreath {
        Column(
            modifier = modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 热力图卡片骨架
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SkeletonBlock(
                        modifier = Modifier
                            .fillMaxWidth(0.36f)
                            .height(16.dp),
                        shape = RoundedCornerShape(6.dp),
                    )
                    SkeletonBlock(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(112.dp),
                        shape = RoundedCornerShape(12.dp),
                    )
                }
            }

            // 指标网格骨架（2 行 × 2 列）
            repeat(2) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    repeat(2) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier
                                .weight(1f)
                                .height(86.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                SkeletonBlock(
                                    modifier = Modifier
                                        .fillMaxWidth(0.55f)
                                        .height(12.dp),
                                    shape = RoundedCornerShape(5.dp),
                                )
                                SkeletonBlock(
                                    modifier = Modifier
                                        .fillMaxWidth(0.72f)
                                        .height(22.dp),
                                    shape = RoundedCornerShape(8.dp),
                                )
                            }
                        }
                    }
                }
            }

            // 用量趋势卡骨架
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SkeletonBlock(
                        modifier = Modifier
                            .fillMaxWidth(0.42f)
                            .height(15.dp),
                        shape = RoundedCornerShape(6.dp),
                    )
                    SkeletonBlock(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(128.dp),
                        shape = RoundedCornerShape(12.dp),
                    )
                }
            }
        }
    }
}

/**
 * 对话消息区骨架占位：左右交替的气泡/段落占位，用于空消息列表首次加载，不遮挡顶栏与输入栏。
 */
@Composable
fun SkeletonChatMessagesPlaceholder(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
) {
    ProvideSkeletonBreath {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // 第一条用户消息气泡（靠右）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(0.62f),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SkeletonBlock(
                            modifier = Modifier
                                .fillMaxWidth(0.92f)
                                .height(13.dp),
                            shape = RoundedCornerShape(6.dp),
                        )
                        SkeletonBlock(
                            modifier = Modifier
                                .fillMaxWidth(0.58f)
                                .height(13.dp),
                            shape = RoundedCornerShape(6.dp),
                        )
                    }
                }
            }

            // 第一条助手回复块（靠左）
            Column(
                modifier = Modifier.fillMaxWidth(0.88f),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SkeletonBlock(
                        modifier = Modifier.size(22.dp),
                        shape = RoundedCornerShape(8.dp),
                    )
                    SkeletonBlock(
                        modifier = Modifier
                            .width(88.dp)
                            .height(12.dp),
                        shape = RoundedCornerShape(6.dp),
                    )
                }
                SkeletonBlock(
                    modifier = Modifier
                        .fillMaxWidth(0.96f)
                        .height(13.dp),
                    shape = RoundedCornerShape(6.dp),
                )
                SkeletonBlock(
                    modifier = Modifier
                        .fillMaxWidth(0.86f)
                        .height(13.dp),
                    shape = RoundedCornerShape(6.dp),
                )
                SkeletonBlock(
                    modifier = Modifier
                        .fillMaxWidth(0.64f)
                        .height(13.dp),
                    shape = RoundedCornerShape(6.dp),
                )
            }

            // 第二条用户消息气泡（靠右）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(0.48f),
                ) {
                    Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        SkeletonBlock(
                            modifier = Modifier
                                .fillMaxWidth(0.85f)
                                .height(13.dp),
                            shape = RoundedCornerShape(6.dp),
                        )
                    }
                }
            }

            // 第二条助手回复块（靠左）
            Column(
                modifier = Modifier.fillMaxWidth(0.84f),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SkeletonBlock(
                        modifier = Modifier.size(22.dp),
                        shape = RoundedCornerShape(8.dp),
                    )
                    SkeletonBlock(
                        modifier = Modifier
                            .width(72.dp)
                            .height(12.dp),
                        shape = RoundedCornerShape(6.dp),
                    )
                }
                SkeletonBlock(
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
                        .height(13.dp),
                    shape = RoundedCornerShape(6.dp),
                )
                SkeletonBlock(
                    modifier = Modifier
                        .fillMaxWidth(0.74f)
                        .height(13.dp),
                    shape = RoundedCornerShape(6.dp),
                )
            }
        }
    }
}

/**
 * 区域骨架加载容器：
 * - 仅覆盖被包裹的这块区域（[Box] + 骨架层），不画全屏遮罩、不画黑色半透明蒙层、不画转圈；
 * - 区域外的界面保持完全可交互；
 * - 传入 [region] 时通过 [LoadingCoordinator] 按区域协调：同一区域最多渲染一层骨架，
 *   不同区域可并发显示各自的骨架。
 */
@Composable
fun RegionLoading(
    visible: Boolean,
    modifier: Modifier = Modifier,
    region: String? = null,
    source: String? = null,
    priority: Int = 0,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    skeleton: @Composable () -> Unit = { SkeletonListPlaceholder() },
    content: @Composable () -> Unit,
) {
    val effectiveRegion = region?.trim()?.takeIf { it.isNotEmpty() }
    val effectiveVisible = if (effectiveRegion != null) {
        val hostId = remember(effectiveRegion) { LoadingCoordinator.allocateHostId() }
        val resolvedSource = remember(effectiveRegion, source, hostId) {
            source?.trim()?.takeIf { it.isNotEmpty() } ?: "$effectiveRegion#host_$hostId"
        }
        DisposableEffect(effectiveRegion, hostId, priority) {
            LoadingCoordinator.registerRegionHost(effectiveRegion, hostId, priority)
            onDispose { LoadingCoordinator.unregisterRegionHost(effectiveRegion, hostId) }
        }
        LaunchedEffect(effectiveRegion, resolvedSource, visible) {
            LoadingCoordinator.setRegionVisible(
                region = effectiveRegion,
                visible = visible,
                source = resolvedSource,
            )
        }
        DisposableEffect(effectiveRegion, resolvedSource) {
            onDispose { LoadingCoordinator.hideRegion(effectiveRegion, resolvedSource) }
        }
        val regionState by remember(effectiveRegion) {
            LoadingCoordinator.regionState(effectiveRegion)
        }.collectAsStateWithLifecycle()
        val isActiveHost = regionState.activeHostId == hostId || (regionState.activeHostId == null && visible)
        isActiveHost && (regionState.isLoading || visible)
    } else {
        visible
    }

    Box(modifier = modifier) {
        content()
        if (effectiveVisible) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(containerColor)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                ProvideSkeletonBreath {
                    skeleton()
                }
            }
        }
    }
}

/**
 * 将某个 Composable 内的局部加载状态绑定到 [LoadingCoordinator] 的指定区域；
 * 离开组合时自动注销，避免残留骨架。
 */
@Composable
fun RegionLoadingEffect(
    region: String,
    source: String,
    visible: Boolean,
    message: String? = null,
) {
    LaunchedEffect(region, source, visible, message) {
        LoadingCoordinator.setRegionVisible(
            region = region,
            visible = visible,
            source = source,
            message = message,
        )
    }
    DisposableEffect(region, source) {
        onDispose { LoadingCoordinator.hideRegion(region, source) }
    }
}

/**
 * 全局兜底加载提示（默认不启用，仅作兜底保留）：
 * 已去除全屏黑色半透明蒙层与居中转圈，改为轻量呼吸骨架卡片。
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
                tonalElevation = 4.dp,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .widthIn(min = 180.dp, max = 280.dp)
                    .pointerInput(Unit) {
                        detectTapGestures { /* 卡片自身不透传也不触发外部关闭 */ }
                    },
            ) {
                ProvideSkeletonBreath {
                    Column(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                        horizontalAlignment = Alignment.Start,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SkeletonBlock(
                            modifier = Modifier
                                .fillMaxWidth(0.76f)
                                .height(13.dp),
                            shape = RoundedCornerShape(6.dp),
                        )
                        SkeletonBlock(
                            modifier = Modifier
                                .fillMaxWidth(0.54f)
                                .height(11.dp),
                            shape = RoundedCornerShape(5.dp),
                        )
                        if (!message.isNullOrBlank()) {
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 全局兜底宿主（默认 [enabled] = false，不再渲染全局遮罩；优先使用 [RegionLoading] 按区域展示骨架）。
 */
@Composable
fun GlobalLoadingOverlay(
    priority: Int = 0,
    allowDismiss: Boolean = false,
    modifier: Modifier = Modifier,
    enabled: Boolean = false,
) {
    if (!enabled) return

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
 * 保留的全局加载状态绑定接口（映射到 [LoadingCoordinator.REGION_GLOBAL]，默认不触发界面遮罩）。
 * 新代码请改用 [RegionLoading] / [RegionLoadingEffect]。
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
