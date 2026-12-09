package me.rerere.rikkahub.ui.pages.onboarding.v3

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

    /** 凭据已验证：文案变为「登录凭据已验证」并退回灰态不可点 */
    VERIFIED,
}

internal data class OnboardingErrorDisplay(
    val title: String,
    val guidance: String,
    val detail: String? = null,
)

/**
 * 精密建筑输入框（用于「目标网关」字段）：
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
    showClearButton: Boolean = false,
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
            !enabled -> colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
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
                        drawLine(tickColor, Offset(inset, inset), Offset(inset + arm, inset), stroke)
                        drawLine(tickColor, Offset(inset, inset), Offset(inset, inset + arm), stroke)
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
 * 字段二「登录凭据」按钮（非输入框）：
 * - 左侧固定保留圆形头像图标 [HugeIcons.UserCircle]
 * - 初始 LOCKED：灰色、不可点
 * - 网关有效后 READY：底色与目标网关输入框同档（surfaceContainerLow），明显区分于下方亮金色「登录」按钮
 * - 授权等待 AUTHORIZING：同档底色 + 细线高亮，右侧提供「取消」出口，绝不卡死
 * - 授权回来 VERIFIED：文案变「登录凭据已验证」并退回灰色不可点，表示该动作已完成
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
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)

    val containerColor by animateColorAsState(
        targetValue = when (mode) {
            CredentialButtonMode.LOCKED -> colorScheme.surfaceContainerHighest.copy(alpha = 0.65f)
            CredentialButtonMode.READY -> colorScheme.surfaceContainerLow
            CredentialButtonMode.AUTHORIZING -> colorScheme.surfaceContainer
            CredentialButtonMode.VERIFIED -> colorScheme.surfaceContainerHighest.copy(alpha = 0.65f)
        },
        animationSpec = tween(220),
        label = "cred_btn_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = when (mode) {
            CredentialButtonMode.LOCKED -> colorScheme.outlineVariant.copy(alpha = 0.45f)
            CredentialButtonMode.READY -> colorScheme.outlineVariant
            CredentialButtonMode.AUTHORIZING -> colorScheme.primary.copy(alpha = 0.52f)
            CredentialButtonMode.VERIFIED -> colorScheme.outlineVariant.copy(alpha = 0.45f)
        },
        animationSpec = tween(220),
        label = "cred_btn_border",
    )
    val contentColor by animateColorAsState(
        targetValue = when (mode) {
            CredentialButtonMode.LOCKED -> colorScheme.onSurfaceVariant.copy(alpha = 0.52f)
            CredentialButtonMode.READY -> colorScheme.onSurface
            CredentialButtonMode.AUTHORIZING -> colorScheme.onSurface
            CredentialButtonMode.VERIFIED -> colorScheme.onSurfaceVariant.copy(alpha = 0.68f)
        },
        animationSpec = tween(220),
        label = "cred_btn_fg",
    )
    val leadingIconTint by animateColorAsState(
        targetValue = when (mode) {
            CredentialButtonMode.LOCKED -> colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
            CredentialButtonMode.READY -> colorScheme.onSurfaceVariant
            CredentialButtonMode.AUTHORIZING -> colorScheme.primary
            CredentialButtonMode.VERIFIED -> colorScheme.onSurfaceVariant.copy(alpha = 0.62f)
        },
        animationSpec = tween(220),
        label = "cred_icon_tint",
    )

    val primaryText = when (mode) {
        CredentialButtonMode.LOCKED, CredentialButtonMode.READY -> OnboardingStrings.CREDENTIAL_FETCH
        CredentialButtonMode.AUTHORIZING -> OnboardingStrings.CREDENTIAL_WAITING
        CredentialButtonMode.VERIFIED -> OnboardingStrings.CREDENTIAL_VERIFIED
    }
    val supportingHint = when (mode) {
        CredentialButtonMode.LOCKED -> OnboardingStrings.CREDENTIAL_HINT_LOCKED
        CredentialButtonMode.READY -> OnboardingStrings.CREDENTIAL_HINT_READY
        CredentialButtonMode.AUTHORIZING -> null
        CredentialButtonMode.VERIFIED -> null
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = OnboardingStrings.CREDENTIAL_LABEL,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.3.sp,
                ),
                color = if (mode == CredentialButtonMode.AUTHORIZING) {
                    colorScheme.primary
                } else {
                    colorScheme.onSurfaceVariant
                },
            )
            if (mode == CredentialButtonMode.READY && onOpenInBrowserClick != null) {
                Text(
                    text = OnboardingStrings.CREDENTIAL_OPEN_IN_BROWSER,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Medium,
                    ),
                    color = colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable(role = Role.Button, onClick = onOpenInBrowserClick)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.UserCircle,
                    contentDescription = null,
                    tint = leadingIconTint,
                    modifier = Modifier.size(20.dp),
                )

                Text(
                    text = primaryText,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = if (mode == CredentialButtonMode.READY) {
                            FontWeight.Medium
                        } else {
                            FontWeight.Normal
                        },
                    ),
                    color = contentColor,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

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
                            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.68f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    CredentialButtonMode.LOCKED -> Unit
                }
            }
        }

        if (supportingHint != null) {
            Text(
                text = supportingHint,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        } else if (mode == CredentialButtonMode.AUTHORIZING && diagnosticPort != null) {
            Text(
                text = "${OnboardingStrings.WEBVIEW_AUTH_LOOPBACK_PREFIX} " +
                    "${HermesLoopbackListener.LOOPBACK_HOST}:$diagnosticPort · " +
                    "${OnboardingStrings.WEBVIEW_AUTH_CONNECTIONS_PREFIX} $diagnosticConnectionCount",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetbrainsMono,
                ),
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}

/**
 * 错误诊断面板：保留在当前屏、不清空已填地址，支持授权错误与连接错误两种来源。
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
 * 全宽亮金色登录按钮：
 * - 常态：亮金色（primary）全宽主按钮（凭据未验证时为灰态不可点）
 * - 连接中 / 就绪：按钮自身平滑变形为内置连接条（左：分段式金色进度条，右：状态文字），不另起独立进度框
 */
@Composable
internal fun ArchitecturalLoginButton(
    text: String,
    enabled: Boolean,
    activeProgress: HermesOnboardingProgress?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val inProgress = activeProgress != null

    AnimatedContent(
        targetState = inProgress,
        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(160)) },
        modifier = modifier.fillMaxWidth(),
        label = "login_button_morph",
    ) { connecting ->
        if (connecting) {
            val stage = activeProgress ?: HermesOnboardingProgress.HANDSHAKING
            val isReady = stage == HermesOnboardingProgress.READY

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp),
                shape = shape,
                color = colorScheme.surfaceContainerLow,
                border = BorderStroke(
                    width = if (isReady) 1.5.dp else 1.2.dp,
                    color = colorScheme.primary.copy(alpha = if (isReady) 0.9f else 0.55f),
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    SegmentedLoginProgressTrack(
                        progress = stage.fraction,
                        isReady = isReady,
                        modifier = Modifier.weight(1f),
                    )
                    AnimatedContent(
                        targetState = stage.statusLabel,
                        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                        label = "login_stage_text",
                    ) { statusText ->
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontFamily = JetbrainsMono,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.5.sp,
                            ),
                            color = colorScheme.primary,
                            maxLines = 1,
                        )
                    }
                }
            }
        } else {
            Button(
                onClick = onClick,
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp),
                shape = shape,
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colorScheme.primary,
                    contentColor = colorScheme.onPrimary,
                    disabledContainerColor = colorScheme.surfaceContainerHighest,
                    disabledContentColor = colorScheme.onSurfaceVariant.copy(alpha = 0.52f),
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
                    )
                    Icon(
                        imageVector = HugeIcons.Connect,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
