package me.rerere.rikkahub.ui.pages.onboarding.v3

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AlertCircle
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.CheckmarkCircle02
import me.rerere.hugeicons.stroke.ServerStack01
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.View
import me.rerere.hugeicons.stroke.ViewOff
import me.rerere.rikkahub.data.hermes.HermesConnectResult
import me.rerere.rikkahub.ui.theme.JetbrainsMono

/**
 * 精密双步测绘标尺：`01 网关定位` ───◆─── `02 身份核验`
 */
@Composable
internal fun ArchitecturalStepRuler(
    currentStep: Int,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val railProgress by animateFloatAsState(
        targetValue = if (currentStep == 1) 0.5f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "step_rail_progress",
    )

    val stepOneActive = currentStep == 1
    val stepTwoActive = currentStep >= 2

    val stepOneColor by animateColorAsState(
        targetValue = if (stepOneActive) colorScheme.primary else colorScheme.onSurfaceVariant,
        animationSpec = tween(220),
        label = "step_one_color",
    )
    val stepTwoColor by animateColorAsState(
        targetValue = if (stepTwoActive) colorScheme.primary else colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
        animationSpec = tween(220),
        label = "step_two_color",
    )

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = OnboardingStrings.STEP_ONE_INDEX,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = JetbrainsMono,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                ),
                color = stepOneColor,
                maxLines = 1,
            )
            Text(
                text = OnboardingStrings.STEP_ONE_TAG,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (stepOneActive) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = stepOneColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // 中央精密标尺轨道
        val trackColor = colorScheme.outlineVariant.copy(alpha = 0.7f)
        val activeColor = colorScheme.primary
        Canvas(
            modifier = Modifier
                .weight(1f)
                .widthIn(min = 24.dp)
                .height(12.dp),
        ) {
            val cy = size.height * 0.5f
            val nodeR = 3.2.dp.toPx()
            val startX = nodeR
            val endX = (size.width - nodeR).coerceAtLeast(startX)
            val span = endX - startX
            val activeEnd = startX + span * railProgress

            // 底层基线
            drawLine(
                color = trackColor,
                start = Offset(startX, cy),
                end = Offset(endX, cy),
                strokeWidth = 1.dp.toPx(),
            )
            // 激活主梁
            drawLine(
                color = activeColor,
                start = Offset(startX, cy),
                end = Offset(activeEnd, cy),
                strokeWidth = 1.8.dp.toPx(),
            )
            // 中点小刻度
            val midX = startX + span * 0.5f
            drawLine(
                color = if (railProgress >= 0.5f) activeColor else trackColor,
                start = Offset(midX, cy - 3.dp.toPx()),
                end = Offset(midX, cy + 3.dp.toPx()),
                strokeWidth = 1.dp.toPx(),
            )
            // 起点实心菱形
            val startDiamond = Path().apply {
                moveTo(startX, cy - nodeR)
                lineTo(startX + nodeR, cy)
                lineTo(startX, cy + nodeR)
                lineTo(startX - nodeR, cy)
                close()
            }
            drawPath(startDiamond, color = activeColor)

            // 终点菱形（到达第二步后实心锁亮）
            val endDiamond = Path().apply {
                moveTo(endX, cy - nodeR)
                lineTo(endX + nodeR, cy)
                lineTo(endX, cy + nodeR)
                lineTo(endX - nodeR, cy)
                close()
            }
            drawPath(
                endDiamond,
                color = if (railProgress > 0.96f) activeColor else trackColor,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = OnboardingStrings.STEP_TWO_INDEX,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = JetbrainsMono,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                ),
                color = stepTwoColor,
                maxLines = 1,
            )
            Text(
                text = OnboardingStrings.STEP_TWO_TAG,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (stepTwoActive) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = stepTwoColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 精密建筑输入框：
 * - 聚焦时边框加粗并点亮左上/右下直角工程角标
 * - 使用 heightIn(min = 56.dp)，在 1.3x 系统字体下不截断
 * - 内置 BringIntoViewRequester，软键盘弹出时自动滚入可视区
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
    isSuccessHint: Boolean = false,
    supportingText: String? = null,
    useMonospace: Boolean = false,
    isPassword: Boolean = false,
    passwordVisible: Boolean = false,
    onTogglePasswordVisibility: (() -> Unit)? = null,
    showClearButton: Boolean = false,
    focusRequester: FocusRequester? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val colorScheme = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val bringIntoViewRequester = remember { BringIntoViewRequester() }

    LaunchedEffect(isFocused) {
        if (isFocused) {
            delay(140)
            bringIntoViewRequester.bringIntoView()
        }
    }

    val borderColor by animateColorAsState(
        targetValue = when {
            isError -> colorScheme.error
            isFocused -> colorScheme.primary
            !enabled -> colorScheme.outlineVariant.copy(alpha = 0.45f)
            else -> colorScheme.outlineVariant
        },
        animationSpec = tween(180),
        label = "field_border_color",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (isFocused || isError) 1.5.dp else 1.dp,
        animationSpec = tween(180),
        label = "field_border_width",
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
            else -> colorScheme.onSurfaceVariant
        },
        animationSpec = tween(180),
        label = "field_icon_tint",
    )
    val cornerTickAlpha by animateFloatAsState(
        targetValue = if (isFocused || isError) 1f else 0f,
        animationSpec = tween(180),
        label = "field_tick_alpha",
    )
    val cornerTickColor = if (isError) colorScheme.error else colorScheme.primary

    val shape = RoundedCornerShape(10.dp)
    val textStyle = MaterialTheme.typography.bodyLarge.copy(
        fontFamily = if (useMonospace) JetbrainsMono else FontFamily.Default,
        color = if (enabled) colorScheme.onSurface else colorScheme.onSurface.copy(alpha = 0.55f),
        fontSize = if (useMonospace) 15.sp else MaterialTheme.typography.bodyLarge.fontSize,
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bringIntoViewRequester),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 字段标签行
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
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
            )
            if (isSuccessHint && !isError && supportingText != null) {
                Text(
                    text = supportingText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetbrainsMono,
                    ),
                    color = colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // 输入主体容器 + 聚焦角标
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(shape)
                .background(containerColor)
                .border(width = borderWidth, color = borderColor, shape = shape)
                .drawWithContent {
                    drawContent()
                    if (cornerTickAlpha > 0.01f) {
                        val arm = 8.dp.toPx()
                        val stroke = 2.dp.toPx()
                        val inset = 1.dp.toPx()
                        val tickColor = cornerTickColor.copy(alpha = cornerTickAlpha)
                        // 左上工程角标
                        drawLine(tickColor, Offset(inset, inset), Offset(inset + arm, inset), stroke)
                        drawLine(tickColor, Offset(inset, inset), Offset(inset, inset + arm), stroke)
                        // 右下工程角标
                        val r = size.width - inset
                        val b = size.height - inset
                        drawLine(tickColor, Offset(r, b), Offset(r - arm, b), stroke)
                        drawLine(tickColor, Offset(r, b), Offset(r, b - arm), stroke)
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .let { base ->
                                if (focusRequester != null) base.focusRequester(focusRequester) else base
                            },
                        enabled = enabled,
                        singleLine = true,
                        textStyle = textStyle,
                        cursorBrush = SolidColor(if (isError) colorScheme.error else colorScheme.primary),
                        visualTransformation = if (isPassword && !passwordVisible) {
                            PasswordVisualTransformation()
                        } else {
                            VisualTransformation.None
                        },
                        keyboardOptions = keyboardOptions,
                        keyboardActions = keyboardActions,
                        interactionSource = interactionSource,
                    )
                }

                // 尾端操作图标
                if (isPassword && onTogglePasswordVisibility != null) {
                    IconButton(
                        onClick = onTogglePasswordVisibility,
                        enabled = enabled,
                    ) {
                        Icon(
                            imageVector = if (passwordVisible) HugeIcons.ViewOff else HugeIcons.View,
                            contentDescription = if (passwordVisible) {
                                OnboardingStrings.TOGGLE_PASSWORD_HIDE
                            } else {
                                OnboardingStrings.TOGGLE_PASSWORD_SHOW
                            },
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                } else if (showClearButton && value.isNotEmpty() && enabled) {
                    IconButton(
                        onClick = { onValueChange("") },
                    ) {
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

        // 底部校验或辅助说明行
        if (supportingText != null && !(isSuccessHint && !isError)) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 2.dp),
            ) {
                if (isError) {
                    Icon(
                        imageVector = HugeIcons.AlertCircle,
                        contentDescription = null,
                        tint = colorScheme.error,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(14.dp),
                    )
                }
                Text(
                    text = supportingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isError) colorScheme.error else colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 第二屏顶部的只读网关坐标条：清晰展示已锁定的 Hermes 地址，点击可一键回退修改。
 */
@Composable
internal fun GatewayCoordinateStrip(
    serverUrl: String,
    enabled: Boolean,
    onEditClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    val compactHost = remember(serverUrl) { OnboardingValidator.formatCompactHost(serverUrl) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onEditClick,
            ),
        shape = shape,
        color = colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.8f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = HugeIcons.ServerStack01,
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = OnboardingStrings.TARGET_GATEWAY_LABEL,
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                )
                Text(
                    text = compactHost.ifEmpty { serverUrl },
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = JetbrainsMono,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (enabled) {
                Text(
                    text = OnboardingStrings.ACTION_EDIT_URL,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.Medium,
                    ),
                    color = colorScheme.primary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 错误诊断面板：按 HermesConnectResult.Failure.Reason 分类呈现，保留全部输入不清空。
 */
@Composable
internal fun ArchitecturalErrorPanel(
    failure: HermesConnectResult.Failure,
    onEditUrl: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val title = OnboardingStrings.failureTitle(failure.reason)
    val guidance = OnboardingStrings.failureGuidance(failure.reason)
    val detail = failure.detail?.trim()?.takeIf { it.isNotEmpty() && it != title }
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
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = colorScheme.onErrorContainer,
                    )
                }

                Text(
                    text = guidance,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onErrorContainer.copy(alpha = 0.88f),
                )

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

                if (onEditUrl != null) {
                    Row(
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(role = Role.Button, onClick = onEditUrl)
                            .padding(vertical = 4.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.ArrowLeft01,
                            contentDescription = null,
                            tint = colorScheme.error,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = OnboardingStrings.ACTION_EDIT_URL,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 连接中遥测面板：16 格建筑脉冲刻度条 + 分阶段握手文案。
 */
@Composable
internal fun ArchitecturalConnectingPanel(
    phaseText: String,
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
            StructuralTelemetryBar()
        }
    }
}

/**
 * 成功接入锁定面板。
 */
@Composable
internal fun ArchitecturalSuccessPanel(
    username: String,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = colorScheme.primaryContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.45f)),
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
                    .background(colorScheme.primary),
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.CheckmarkCircle02,
                    contentDescription = null,
                    tint = colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = OnboardingStrings.SUCCESS_TITLE,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = OnboardingStrings.successSubtitle(username),
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                    )
                }
            }
        }
    }
}

/**
 * 主操作按钮：支持常态、连接三柱几何脉冲、成功锁定态。
 */
@Composable
internal fun ArchitecturalPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    isSuccess: Boolean = false,
    trailingIcon: ImageVector? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)

    Button(
        onClick = onClick,
        enabled = enabled && !isLoading && !isSuccess,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp),
        shape = shape,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colorScheme.primary,
            contentColor = colorScheme.onPrimary,
            disabledContainerColor = if (isLoading || isSuccess) {
                colorScheme.primary.copy(alpha = if (isSuccess) 0.92f else 0.84f)
            } else {
                colorScheme.surfaceContainerHighest
            },
            disabledContentColor = if (isLoading || isSuccess) {
                colorScheme.onPrimary
            } else {
                colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
            },
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                isLoading -> {
                    StructuralButtonPulse(color = colorScheme.onPrimary)
                    Text(
                        text = OnboardingStrings.ACTION_CONNECTING,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.4.sp,
                        ),
                    )
                }
                isSuccess -> {
                    Icon(
                        imageVector = HugeIcons.Tick01,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = OnboardingStrings.SUCCESS_TITLE,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.4.sp,
                        ),
                    )
                }
                else -> {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.4.sp,
                        ),
                    )
                    if (trailingIcon != null) {
                        Icon(
                            imageVector = trailingIcon,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 次级工程描边按钮（用于第二屏「返回上一屏」）。
 */
@Composable
internal fun ArchitecturalBackButton(
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)

    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp),
        shape = shape,
        border = BorderStroke(
            width = 1.dp,
            color = if (enabled) {
                colorScheme.outlineVariant
            } else {
                colorScheme.outlineVariant.copy(alpha = 0.4f)
            },
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = colorScheme.onSurface,
            disabledContentColor = colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = HugeIcons.ArrowLeft01,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = OnboardingStrings.ACTION_BACK,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }
}
