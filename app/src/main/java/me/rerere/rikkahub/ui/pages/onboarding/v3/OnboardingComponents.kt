package me.rerere.rikkahub.ui.pages.onboarding.v3

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AlertCircle
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Connect
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.UserCircle
import me.rerere.rikkahub.data.hermes.auth.HermesLoopbackListener
import me.rerere.rikkahub.data.hermes.auth.HermesOnboardingProgress
import me.rerere.rikkahub.ui.theme.JetbrainsMono

internal enum class CredentialButtonMode {
    /** 网关地址尚未校验通过：灰态不可点 */
    LOCKED,

    /** 网关地址已有效，可点击打开浏览器获取凭据：采用输入框同档中性底色 */
    READY,

    /** 已打开浏览器，正等待 loopback 回调：支持主动取消 */
    AUTHORIZING,

    /** 凭据已验证：文案变为「登录凭据已验证」并带 ✓ */
    VERIFIED,

    /** 握手中：承接登录阶段文字与自左向右扫描脉冲光带，保持与常态相同高度与位置 */
    HANDSHAKING,
}

/**
 * 推导「登录凭据」行的展示模式：
 * - 授权等待期优先展示 [CredentialButtonMode.AUTHORIZING]；
 * - 点击登录后脉冲波进行期（[LoginWavePhase.PULSING]）切入 [CredentialButtonMode.HANDSHAKING]；
 * - 满足三波门控且网络就绪后（[LoginWavePhase.CONVERGING] / [LoginWavePhase.EXITING]）回显 [CredentialButtonMode.VERIFIED]。
 */
internal fun resolveCredentialButtonMode(
    isAuthorizing: Boolean,
    wavePhase: LoginWavePhase,
    hasVerifiedToken: Boolean,
    hasValidUrl: Boolean,
): CredentialButtonMode = when {
    isAuthorizing -> CredentialButtonMode.AUTHORIZING
    wavePhase == LoginWavePhase.PULSING -> CredentialButtonMode.HANDSHAKING
    hasVerifiedToken -> CredentialButtonMode.VERIFIED
    hasValidUrl -> CredentialButtonMode.READY
    else -> CredentialButtonMode.LOCKED
}

internal data class OnboardingErrorDisplay(
    val title: String,
    val guidance: String,
    val detail: String? = null,
)

/**
 * 精密建筑输入框（用于「目标网关」字段）：
 * - 布局高度恒定（固定 20dp 标签栏 + 6dp 间距 + 56dp 输入框），下方不挂提示文，绝不触发布局跳动；
 * - 校验提示以小胶囊浮窗（overlay/badge）形式浮在输入框上方，由自定义 `Layout` 锚定，不占任何布局空间；
 * - 边框粗细与直角工程角标均在 `drawWithContent` 绘制期渲染，避免聚焦/报错触发重排。
 */
@Composable
internal fun ArchitecturalTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    leadingIcon: ImageVector,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
    floatingBadgeText: String? = null,
    onFocusChanged: (Boolean) -> Unit = {},
    useMonospace: Boolean = false,
    showClearButton: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val currentOnFocusChanged by rememberUpdatedState(onFocusChanged)

    LaunchedEffect(isFocused) {
        currentOnFocusChanged(isFocused)
        if (isFocused) {
            delay(140)
            bringIntoViewRequester.bringIntoView()
        }
    }

    val borderColorState = animateColorAsState(
        targetValue = when {
            isError -> colorScheme.error
            isFocused -> colorScheme.primary
            !enabled -> colorScheme.outlineVariant.copy(alpha = 0.45f)
            else -> colorScheme.outlineVariant
        },
        animationSpec = tween(180),
        label = "field_border_color",
    )
    val borderEmphasisState = animateFloatAsState(
        targetValue = if (isFocused || isError) 1f else 0f,
        animationSpec = tween(180),
        label = "field_border_emphasis",
    )
    val containerColor by animateColorAsState(
        targetValue = when {
            isError -> colorScheme.errorContainer.copy(alpha = 0.16f)
            isFocused -> colorScheme.surfaceContainer
            else -> colorScheme.surfaceContainerLow
        },
        animationSpec = tween(180),
        label = "field_container_color",
    )
    val iconTint by animateColorAsState(
        targetValue = when {
            isError -> colorScheme.error
            isFocused -> colorScheme.primary
            !enabled -> colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
            else -> colorScheme.onSurfaceVariant
        },
        animationSpec = tween(180),
        label = "field_icon_tint",
    )
    val cornerTickColor = if (isError) colorScheme.error else colorScheme.primary

    var lastBadgeText by remember { mutableStateOf("") }
    SideEffect {
        if (floatingBadgeText != null) {
            lastBadgeText = floatingBadgeText
        }
    }

    val shape = RoundedCornerShape(10.dp)
    val textStyle = MaterialTheme.typography.bodyLarge.copy(
        fontFamily = if (useMonospace) JetbrainsMono else FontFamily.Default,
        color = if (enabled) colorScheme.onSurface else colorScheme.onSurface.copy(alpha = 0.55f),
        fontSize = if (useMonospace) 15.sp else MaterialTheme.typography.bodyLarge.fontSize,
    )
    val labelHeightPx = with(density) { 20.dp.roundToPx() }
    val badgeSlidePx = with(density) { 4.dp.roundToPx() }

    // 自定义 Layout 锚定浮窗：整体测量尺寸完全由字段本体决定，浮窗零占位且无 onGloballyPositioned 延迟
    Layout(
        modifier = modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bringIntoViewRequester),
        content = {
            // Child 0: 固定高度的字段主体（20dp 标签行 + 6dp 间距 + 56dp 输入框）
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(20.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.3.sp,
                        ),
                        color = when {
                            isError -> colorScheme.error
                            isFocused -> colorScheme.primary
                            else -> colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(shape)
                        .background(containerColor)
                        .drawWithContent {
                            drawContent()
                            val emphasis = borderEmphasisState.value
                            val strokeW = (1f + 0.5f * emphasis).dp.toPx()
                            val halfStroke = strokeW * 0.5f
                            val cornerPx = 10.dp.toPx()
                            drawRoundRect(
                                color = borderColorState.value,
                                topLeft = Offset(halfStroke, halfStroke),
                                size = Size(size.width - strokeW, size.height - strokeW),
                                cornerRadius = CornerRadius(cornerPx, cornerPx),
                                style = Stroke(width = strokeW),
                            )
                            if (emphasis > 0.01f) {
                                val arm = 8.dp.toPx()
                                val tickStroke = 2.dp.toPx()
                                val inset = 1.dp.toPx()
                                val tickColor = cornerTickColor.copy(alpha = emphasis)
                                drawLine(tickColor, Offset(inset, inset), Offset(inset + arm, inset), tickStroke)
                                drawLine(tickColor, Offset(inset, inset), Offset(inset, inset + arm), tickStroke)
                                val r = size.width - inset
                                val b = size.height - inset
                                drawLine(tickColor, Offset(r, b), Offset(r - arm, b), tickStroke)
                                drawLine(tickColor, Offset(r, b), Offset(r, b - arm), tickStroke)
                            }
                        }
                        .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = leadingIcon,
                            contentDescription = null,
                            tint = iconTint,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))

                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (value.isEmpty()) {
                                Text(
                                    text = placeholder,
                                    style = textStyle.copy(
                                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.52f),
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = value,
                                onValueChange = onValueChange,
                                modifier = Modifier.fillMaxWidth(),
                                enabled = enabled,
                                singleLine = true,
                                textStyle = textStyle,
                                cursorBrush = SolidColor(if (isError) colorScheme.error else colorScheme.primary),
                                keyboardOptions = keyboardOptions,
                                keyboardActions = keyboardActions,
                                interactionSource = interactionSource,
                            )
                        }

                        if (showClearButton && value.isNotEmpty() && enabled) {
                            IconButton(onClick = { onValueChange("") }) {
                                Icon(
                                    imageVector = HugeIcons.Cancel01,
                                    contentDescription = OnboardingStrings.CLEAR_INPUT,
                                    tint = colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                    }
                }
            }

            // Child 1: 浮在输入框上方的小胶囊浮窗（不占布局空间）
            Box(modifier = Modifier.zIndex(2f)) {
                AnimatedVisibility(
                    visible = floatingBadgeText != null,
                    enter = fadeIn(tween(180)) + slideInVertically(
                        animationSpec = tween(180, easing = OnboardingMotionSpec.CollapseEasing),
                        initialOffsetY = { badgeSlidePx },
                    ),
                    exit = fadeOut(tween(140)) + slideOutVertically(
                        animationSpec = tween(140),
                        targetOffsetY = { badgeSlidePx },
                    ),
                ) {
                    val displayedText = floatingBadgeText ?: lastBadgeText
                    if (displayedText.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.30f)),
                            shadowElevation = 1.dp,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = HugeIcons.AlertCircle,
                                    contentDescription = null,
                                    tint = colorScheme.error,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = displayedText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colorScheme.error,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val fieldPlaceable = measurables[0].measure(constraints)
        val badgePlaceable = measurables[1].measure(
            constraints.copy(minWidth = 0, minHeight = 0),
        )
        layout(fieldPlaceable.width, fieldPlaceable.height) {
            fieldPlaceable.placeRelative(0, 0)
            val badgeX = (fieldPlaceable.width - badgePlaceable.width).coerceAtLeast(0)
            val badgeY = ((labelHeightPx - badgePlaceable.height) / 2).coerceAtMost(0)
            badgePlaceable.placeRelative(badgeX, badgeY)
        }
    }
}

/**
 * 握手期状态卡片：原样沿用 v3 初版（commit 2ea67072）的 `ArchitecturalConnectingPanel` 结构——
 * 左侧阶段词 / 右侧「握手中」+ 一条 16 段脉冲条，整体替代「登录凭据」行本身的位置。
 */
@Composable
private fun HandshakeStatusPanel(
    phaseText: String,
    sessionId: Int,
    onWaveStarted: () -> Unit,
    onWaveCompleted: () -> Unit,
    isPulsing: Boolean,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.35f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                AnimatedContent(
                    targetState = phaseText,
                    transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(180)) },
                    label = "connecting_phase_text",
                ) { text ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                        color = colorScheme.onSurface,
                    )
                }
                Text(
                    text = OnboardingStrings.STAGE_STATUS_CONNECTING,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetbrainsMono,
                        letterSpacing = 0.6.sp,
                    ),
                    color = colorScheme.primary,
                )
            }

            if (isPulsing) {
                CredentialSweepClockDriver(
                    sessionId = sessionId,
                    onWaveStarted = onWaveStarted,
                    onWaveCompleted = onWaveCompleted,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                StructuralTelemetryBar(
                    cyclePhaseProvider = { 1f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * 字段二「登录凭据」行（非输入框）：
 * - 高度恒定（20dp 固定标签栏 + 6dp 间距 + 56dp 固定行本体），所有状态（含握手期）切换零高度跳动、不换行；
 * - 左侧固定保留圆形头像图标 [HugeIcons.UserCircle]；
 * - 授权等待期的回环诊断信息收拢至顶部标签栏右侧，不额外撑开下方高度；
 * - 握手期间（[CredentialButtonMode.HANDSHAKING]）以极轻底色承载自左向右循环扫过的脉冲光带与阶段短词，
 *   播满三波并成功后短暂回显「登录凭据已验证 ✓」再触发整屏右移退场。
 */
@Composable
internal fun ArchitecturalCredentialButton(
    mode: CredentialButtonMode,
    onAuthorizeClick: () -> Unit,
    onCancelAuthorize: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenInBrowserClick: (() -> Unit)? = null,
    diagnosticPort: Int? = null,
    diagnosticConnectionCount: Int = 0,
    handshakeWaveState: LoginWaveState = LoginWaveState(),
    onWaveStarted: () -> Unit = {},
    onWaveCompleted: () -> Unit = {},
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    val isPostHandshakeVerified = mode == CredentialButtonMode.VERIFIED &&
        (handshakeWaveState.isConverging || handshakeWaveState.isExitingOrCompleted)

    val containerColor by animateColorAsState(
        targetValue = when (mode) {
            CredentialButtonMode.LOCKED -> colorScheme.surfaceContainerHighest.copy(alpha = 0.65f)
            CredentialButtonMode.READY -> colorScheme.surfaceContainerLow
            CredentialButtonMode.AUTHORIZING -> colorScheme.surfaceContainer
            CredentialButtonMode.VERIFIED -> colorScheme.surfaceContainerHighest.copy(alpha = 0.65f)
            CredentialButtonMode.HANDSHAKING -> colorScheme.surfaceContainerLow
        },
        animationSpec = tween(220),
        label = "cred_btn_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = when (mode) {
            CredentialButtonMode.LOCKED -> colorScheme.outlineVariant.copy(alpha = 0.45f)
            CredentialButtonMode.READY -> colorScheme.outlineVariant
            CredentialButtonMode.AUTHORIZING -> colorScheme.primary.copy(alpha = 0.52f)
            CredentialButtonMode.VERIFIED -> if (isPostHandshakeVerified) {
                colorScheme.primary.copy(alpha = 0.42f)
            } else {
                colorScheme.outlineVariant.copy(alpha = 0.45f)
            }
            CredentialButtonMode.HANDSHAKING -> colorScheme.primary.copy(alpha = 0.36f)
        },
        animationSpec = tween(220),
        label = "cred_btn_border",
    )
    val contentColor by animateColorAsState(
        targetValue = when (mode) {
            CredentialButtonMode.LOCKED -> colorScheme.onSurfaceVariant.copy(alpha = 0.52f)
            CredentialButtonMode.READY -> colorScheme.onSurface
            CredentialButtonMode.AUTHORIZING -> colorScheme.onSurface
            CredentialButtonMode.VERIFIED -> if (isPostHandshakeVerified) {
                colorScheme.onSurface
            } else {
                colorScheme.onSurfaceVariant.copy(alpha = 0.68f)
            }
            CredentialButtonMode.HANDSHAKING -> colorScheme.onSurface
        },
        animationSpec = tween(220),
        label = "cred_btn_fg",
    )
    val leadingIconTint by animateColorAsState(
        targetValue = when (mode) {
            CredentialButtonMode.LOCKED -> colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
            CredentialButtonMode.READY -> colorScheme.onSurfaceVariant
            CredentialButtonMode.AUTHORIZING -> colorScheme.primary
            CredentialButtonMode.VERIFIED -> if (isPostHandshakeVerified) {
                colorScheme.primary
            } else {
                colorScheme.onSurfaceVariant.copy(alpha = 0.62f)
            }
            CredentialButtonMode.HANDSHAKING -> colorScheme.primary
        },
        animationSpec = tween(220),
        label = "cred_icon_tint",
    )

    val primaryText = when (mode) {
        CredentialButtonMode.LOCKED, CredentialButtonMode.READY -> OnboardingStrings.CREDENTIAL_FETCH
        CredentialButtonMode.AUTHORIZING -> OnboardingStrings.CREDENTIAL_WAITING
        CredentialButtonMode.VERIFIED -> OnboardingStrings.CREDENTIAL_VERIFIED
        CredentialButtonMode.HANDSHAKING -> OnboardingStrings.handshakeStageLabel(
            handshakeWaveState.stage ?: HermesOnboardingProgress.HANDSHAKING,
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = OnboardingStrings.CREDENTIAL_LABEL,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.3.sp,
                ),
                color = if (
                    mode == CredentialButtonMode.AUTHORIZING ||
                    mode == CredentialButtonMode.HANDSHAKING
                ) {
                    colorScheme.primary
                } else {
                    colorScheme.onSurfaceVariant
                },
                maxLines = 1,
            )
            when {
                mode == CredentialButtonMode.READY && onOpenInBrowserClick != null -> {
                    Text(
                        text = OnboardingStrings.CREDENTIAL_OPEN_IN_BROWSER,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                        color = colorScheme.primary,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(role = Role.Button, onClick = onOpenInBrowserClick)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
                mode == CredentialButtonMode.AUTHORIZING && diagnosticPort != null -> {
                    Text(
                        text = "${HermesLoopbackListener.LOOPBACK_HOST}:$diagnosticPort · " +
                            "${OnboardingStrings.WEBVIEW_AUTH_CONNECTIONS_PREFIX} $diagnosticConnectionCount",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetbrainsMono,
                        ),
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (mode == CredentialButtonMode.HANDSHAKING) {
            HandshakeStatusPanel(
                phaseText = OnboardingStrings.handshakeStageLabel(
                    handshakeWaveState.stage ?: HermesOnboardingProgress.HANDSHAKING,
                ),
                sessionId = handshakeWaveState.sessionId,
                onWaveStarted = onWaveStarted,
                onWaveCompleted = onWaveCompleted,
                isPulsing = handshakeWaveState.isPulsing,
            )
        } else {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clip(shape)
                .then(
                    if (mode == CredentialButtonMode.READY) {
                        Modifier.clickable(
                            role = Role.Button,
                            onClick = onAuthorizeClick,
                        )
                    } else {
                        Modifier
                    },
                ),
            shape = shape,
            color = containerColor,
            border = BorderStroke(
                width = if (mode == CredentialButtonMode.AUTHORIZING) 1.4.dp else 1.dp,
                color = borderColor,
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.UserCircle,
                        contentDescription = null,
                        tint = leadingIconTint,
                        modifier = Modifier.size(20.dp),
                    )

                    AnimatedContent(
                        targetState = primaryText,
                        transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier.weight(1f),
                        label = "cred_row_primary_text",
                    ) { displayedText ->
                        Text(
                            text = displayedText,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = if (
                                    mode == CredentialButtonMode.READY ||
                                    mode == CredentialButtonMode.HANDSHAKING ||
                                    isPostHandshakeVerified
                                ) {
                                    FontWeight.Medium
                                } else {
                                    FontWeight.Normal
                                },
                            ),
                            color = contentColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    when (mode) {
                        CredentialButtonMode.READY -> {
                            Icon(
                                imageVector = HugeIcons.ArrowRight01,
                                contentDescription = null,
                                tint = colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        CredentialButtonMode.AUTHORIZING -> {
                            Text(
                                text = OnboardingStrings.CREDENTIAL_CANCEL,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = colorScheme.primary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(role = Role.Button, onClick = onCancelAuthorize)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                        CredentialButtonMode.VERIFIED -> {
                            Icon(
                                imageVector = HugeIcons.Tick01,
                                contentDescription = null,
                                tint = if (isPostHandshakeVerified) {
                                    colorScheme.primary
                                } else {
                                    colorScheme.onSurfaceVariant.copy(alpha = 0.68f)
                                },
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        CredentialButtonMode.LOCKED,
                        CredentialButtonMode.HANDSHAKING,
                        -> Unit
                    }
                }
            }
        }
        }
    }
}

/**
 * 错误诊断面板：保留在登录按钮下方，出现/消失不改变输入框、凭据按钮与登录按钮位置。
 */
@Composable
internal fun ArchitecturalErrorPanel(
    error: OnboardingErrorDisplay,
    modifier: Modifier = Modifier,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = colorScheme.errorContainer.copy(alpha = 0.58f),
        border = BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.36f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(colorScheme.error),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.AlertCircle,
                        contentDescription = null,
                        tint = colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = error.title,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = colorScheme.onErrorContainer,
                    )
                }

                Text(
                    text = error.guidance,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onErrorContainer.copy(alpha = 0.88f),
                )

                val detail = error.detail?.trim()?.takeIf {
                    it.isNotEmpty() && it != error.title && it != error.guidance
                }
                if (detail != null) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetbrainsMono,
                            lineHeight = 16.sp,
                        ),
                        color = colorScheme.onErrorContainer.copy(alpha = 0.72f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (secondaryActionLabel != null && onSecondaryAction != null) {
                    Text(
                        text = secondaryActionLabel,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                        color = colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(role = Role.Button, onClick = onSecondaryAction)
                            .padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}

/**
 * 全宽实心金色登录按钮（还原至 0.12.0 / e98f46d4 常态实心圆角按钮 + 2ea67072 降透明金色禁用态）：
 * - 始终保持同一枚实心金色圆角按钮与白字「登录」，不带分段进度条、状态文字或边框形态变化；
 * - 未满足前置条件或握手期间均以低透明度金色不可点呈现，点击无任何副作用。
 */
@Composable
internal fun ArchitecturalLoginButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)

    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp),
        shape = shape,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colorScheme.primary,
            contentColor = colorScheme.onPrimary,
            disabledContainerColor = colorScheme.primary.copy(alpha = 0.38f),
            disabledContentColor = colorScheme.onPrimary.copy(alpha = 0.72f),
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                ),
                maxLines = 1,
            )
            Icon(
                imageVector = HugeIcons.Connect,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * 凭据行向右扫描脉冲波周期驱动器：
 * 通过 `infiniteRepeatable(tween(WAVE_CYCLE_MS, LinearEasing))` 驱动每波 900ms 向右扫过 + 250ms 波间静息，
 * 并在每波扫完与回绕起点时回调状态机推进 `waveIndex` / `wavesCompleted`，维持三波门控。
 */
@Composable
private fun CredentialSweepClockDriver(
    sessionId: Int,
    onWaveStarted: () -> Unit,
    onWaveCompleted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnWaveStarted by rememberUpdatedState(onWaveStarted)
    val currentOnWaveCompleted by rememberUpdatedState(onWaveCompleted)

    key(sessionId) {
        val infinite = rememberInfiniteTransition(label = "credential_sweep_wave")
        val cyclePhaseState = infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = OnboardingMotionSpec.WAVE_CYCLE_MS,
                    easing = LinearEasing,
                ),
                repeatMode = RepeatMode.Restart,
            ),
            label = "credential_sweep_cycle",
        )

        LaunchedEffect(sessionId) {
            var lastPhase = 0f
            var completedThisLap = false
            snapshotFlow { cyclePhaseState.value }.collect { phase ->
                if (phase < lastPhase - 0.25f) {
                    if (!completedThisLap) {
                        currentOnWaveCompleted()
                    }
                    completedThisLap = false
                    currentOnWaveStarted()
                }
                if (!completedThisLap && phase >= OnboardingMotionSpec.WAVE_ACTIVE_FRACTION) {
                    completedThisLap = true
                    currentOnWaveCompleted()
                }
                lastPhase = phase
            }
        }

        StructuralTelemetryBar(
            cyclePhaseProvider = { cyclePhaseState.value },
            modifier = modifier,
        )
    }
}
