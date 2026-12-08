package me.rerere.rikkahub.ui.pages.onboarding.v3

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.min
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Connect
import me.rerere.hugeicons.stroke.Key01
import me.rerere.hugeicons.stroke.Link01
import me.rerere.hugeicons.stroke.UserCircle
import me.rerere.rikkahub.data.hermes.HermesConnectResult
import me.rerere.rikkahub.data.hermes.HermesGatewayInput
import me.rerere.rikkahub.data.hermes.completeHermesOnboarding
import me.rerere.rikkahub.ui.theme.JetbrainsMono

private const val SUCCESS_HOLD_MS = 950L
private const val PHASE_CYCLE_MS = 950L

private sealed interface ConnectionState {
    data object Idle : ConnectionState
    data object Connecting : ConnectionState
    data class Failed(val failure: HermesConnectResult.Failure) : ConnectionState
    data class Succeeded(val username: String) : ConnectionState
}

/**
 * 首次安装欢迎与 Hermes 网关两步接入引导（方案 v3：几何结构生长与坍缩）。
 */
@Composable
fun OnboardingScreen(onCompleted: () -> Unit) {
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current

    var introCompleted by rememberSaveable { mutableStateOf(false) }
    var skipRequested by remember { mutableStateOf(false) }
    val introProgress = remember { Animatable(if (introCompleted) 1f else 0f) }

    var step by rememberSaveable { mutableIntStateOf(1) }
    var serverUrl by rememberSaveable { mutableStateOf("") }
    var urlSubmitAttempted by rememberSaveable { mutableStateOf(false) }
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var credentialSubmitAttempted by rememberSaveable { mutableStateOf(false) }
    var connectionState by remember { mutableStateOf<ConnectionState>(ConnectionState.Idle) }
    var connectingPhaseIndex by remember { mutableIntStateOf(0) }

    val passwordFocusRequester = remember { FocusRequester() }
    val usernameFocusRequester = remember { FocusRequester() }

    val urlValidation = remember(serverUrl) { OnboardingValidator.validateServerUrl(serverUrl) }
    val isConnecting = connectionState is ConnectionState.Connecting
    val isSucceeded = connectionState is ConnectionState.Succeeded
    val isLocked = isConnecting || isSucceeded

    // 开场动画时间轴驱动（支持跳过并快速坍缩入场）
    LaunchedEffect(introCompleted, skipRequested) {
        if (introCompleted) {
            introProgress.snapTo(1f)
            return@LaunchedEffect
        }
        if (skipRequested) {
            if (introProgress.value < 0.73f) {
                introProgress.snapTo(0.73f)
            }
            introProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = INTRO_SKIP_COLLAPSE_MS, easing = LinearEasing),
            )
            introCompleted = true
        } else {
            introProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = INTRO_TOTAL_DURATION_MS, easing = LinearEasing),
            )
            introCompleted = true
        }
    }

    // 连接中阶段文案循环
    LaunchedEffect(isConnecting) {
        if (!isConnecting) {
            connectingPhaseIndex = 0
            return@LaunchedEffect
        }
        while (true) {
            delay(PHASE_CYCLE_MS)
            connectingPhaseIndex = (connectingPhaseIndex + 1) % OnboardingStrings.CONNECTING_PHASES.size
        }
    }

    // 返回键在第二屏回退到第一屏，连接中/成功锁定期间禁止中断
    BackHandler(enabled = introCompleted && step == 2 && !isLocked) {
        focusManager.clearFocus()
        if (connectionState is ConnectionState.Failed) {
            connectionState = ConnectionState.Idle
        }
        step = 1
    }

    fun proceedToStepTwo() {
        urlSubmitAttempted = true
        if (urlValidation is UrlValidationResult.Valid) {
            serverUrl = urlValidation.normalizedUrl
            focusManager.clearFocus()
            if (connectionState is ConnectionState.Failed) {
                connectionState = ConnectionState.Idle
            }
            step = 2
        }
    }

    fun returnToStepOne() {
        if (isLocked) return
        focusManager.clearFocus()
        if (connectionState is ConnectionState.Failed) {
            connectionState = ConnectionState.Idle
        }
        step = 1
    }

    fun submitConnect() {
        if (isLocked) return
        credentialSubmitAttempted = true

        val cleanUser = username.trim()
        if (cleanUser.isEmpty()) {
            usernameFocusRequester.requestFocus()
            return
        }
        if (password.isEmpty()) {
            passwordFocusRequester.requestFocus()
            return
        }

        val currentUrlValidation = OnboardingValidator.validateServerUrl(serverUrl)
        if (currentUrlValidation !is UrlValidationResult.Valid) {
            connectionState = ConnectionState.Failed(
                HermesConnectResult.Failure(
                    reason = HermesConnectResult.Reason.INVALID_URL,
                    detail = (currentUrlValidation as? UrlValidationResult.Invalid)?.message,
                ),
            )
            return
        }

        focusManager.clearFocus()
        connectionState = ConnectionState.Connecting
        scope.launch {
            val result = completeHermesOnboarding(
                HermesGatewayInput(
                    serverUrl = currentUrlValidation.normalizedUrl,
                    username = cleanUser,
                    password = password,
                ),
            )
            when (result) {
                is HermesConnectResult.Success -> {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    connectionState = ConnectionState.Succeeded(result.username)
                    delay(SUCCESS_HOLD_MS)
                    onCompleted()
                }
                is HermesConnectResult.Failure -> {
                    connectionState = ConnectionState.Failed(result)
                }
            }
        }
    }

    val emblemState = when (connectionState) {
        is ConnectionState.Connecting -> EmblemVisualState.CONNECTING
        is ConnectionState.Failed -> EmblemVisualState.ERROR
        is ConnectionState.Succeeded -> EmblemVisualState.SUCCESS
        ConnectionState.Idle -> if (step == 1) EmblemVisualState.STEP_ONE else EmblemVisualState.STEP_TWO
    }

    val stageStatusLabel = when (connectionState) {
        is ConnectionState.Connecting -> OnboardingStrings.STAGE_STATUS_CONNECTING
        is ConnectionState.Failed -> OnboardingStrings.STAGE_STATUS_ERROR
        is ConnectionState.Succeeded -> OnboardingStrings.STAGE_STATUS_READY
        ConnectionState.Idle -> if (step == 1) {
            OnboardingStrings.STAGE_STATUS_IDLE
        } else {
            OnboardingStrings.STAGE_STATUS_CREDENTIALS
        }
    }

    val progress = introProgress.value
    val collapseProgress = ((progress - 0.73f) / 0.27f).coerceIn(0f, 1f)
    val contentReveal = ((progress - 0.78f) / 0.22f).coerceIn(0f, 1f)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isExpandedLandscape = maxWidth >= 720.dp && maxWidth > maxHeight
        // 内层 lambda 里访问不到 BoxWithConstraintsScope，先在本作用域取出来
        val scopeMaxWidth = maxWidth
        val scopeMaxHeight = maxHeight
        val isCompactHeight = maxHeight < 500.dp
        val horizontalPadding = if (maxWidth >= 600.dp) 32.dp else 24.dp
        val topHeaderPadding = if (isCompactHeight) 14.dp else 24.dp
        val portraitEmblemSize = if (isCompactHeight) 44.dp else 52.dp

        val density = LocalDensity.current
        val statusBarTopPx = WindowInsets.statusBars.getTop(density).toFloat()

        // 计算竖屏模式下真实页眉徽标中心坐标，保证开场结构坍缩精准落位交接
        val targetPortraitCenter = remember(
            maxWidth,
            horizontalPadding,
            topHeaderPadding,
            portraitEmblemSize,
            statusBarTopPx,
            density,
        ) {
            with(density) {
                val maxColWidthPx = 480.dp.toPx()
                val fullWidthPx = maxWidth.toPx()
                val colLeftPx = if (fullWidthPx > maxColWidthPx) {
                    (fullWidthPx - maxColWidthPx) * 0.5f
                } else {
                    0f
                }
                val x = colLeftPx + horizontalPadding.toPx() + portraitEmblemSize.toPx() * 0.5f
                val y = statusBarTopPx + topHeaderPadding.toPx() + portraitEmblemSize.toPx() * 0.5f
                Offset(x, y)
            }
        }

        // 1. 精密建筑底图
        ArchitecturalBlueprintBackground(
            isExpandedLandscape = isExpandedLandscape,
            collapseProgress = collapseProgress,
        )

        // 2. 真实交互界面（随坍缩末段错峰落位）
        if (contentReveal > 0.001f) {
            val formContent: @Composable () -> Unit = {
                OnboardingWorkspaceContent(
                    step = step,
                    revealProgress = contentReveal,
                    isCompactHeight = isCompactHeight,
                    serverUrl = serverUrl,
                    onServerUrlChange = { updated ->
                        serverUrl = updated
                        if (connectionState is ConnectionState.Failed) {
                            connectionState = ConnectionState.Idle
                        }
                    },
                    urlValidation = urlValidation,
                    urlSubmitAttempted = urlSubmitAttempted,
                    onProceedToStepTwo = ::proceedToStepTwo,
                    username = username,
                    onUsernameChange = { updated ->
                        username = updated
                        if (connectionState is ConnectionState.Failed) {
                            connectionState = ConnectionState.Idle
                        }
                    },
                    password = password,
                    onPasswordChange = { updated ->
                        password = updated
                        if (connectionState is ConnectionState.Failed) {
                            connectionState = ConnectionState.Idle
                        }
                    },
                    passwordVisible = passwordVisible,
                    onTogglePasswordVisible = { passwordVisible = !passwordVisible },
                    credentialSubmitAttempted = credentialSubmitAttempted,
                    connectionState = connectionState,
                    connectingPhaseText = OnboardingStrings.CONNECTING_PHASES[connectingPhaseIndex],
                    usernameFocusRequester = usernameFocusRequester,
                    passwordFocusRequester = passwordFocusRequester,
                    onReturnToStepOne = ::returnToStepOne,
                    onSubmitConnect = ::submitConnect,
                )
            }

            if (isExpandedLandscape) {
                // 平板 / 宽屏横版：左侧建筑几何展板 + 右侧表单工作区
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding(),
                ) {
                    LandscapeMonumentPane(
                        emblemState = emblemState,
                        statusLabel = stageStatusLabel,
                        serverUrl = if (step == 2) serverUrl else "",
                        isCompactHeight = isCompactHeight,
                        revealProgress = contentReveal,
                        modifier = Modifier
                            .weight(0.42f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(
                                horizontal = 28.dp,
                                vertical = if (isCompactHeight) 16.dp else 24.dp,
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .weight(0.58f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(
                                horizontal = if (isCompactHeight) 24.dp else 36.dp,
                                vertical = if (isCompactHeight) 16.dp else 24.dp,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .widthIn(max = 460.dp)
                                .fillMaxWidth(),
                        ) {
                            formContent()
                        }
                    }
                }
            } else {
                // 手机竖屏 / 紧凑横屏 / 中屏平板竖屏：单栏精密建筑流
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 480.dp)
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(
                                start = horizontalPadding,
                                end = horizontalPadding,
                                top = topHeaderPadding,
                                bottom = 24.dp,
                            ),
                    ) {
                        PortraitArchitecturalHeader(
                            emblemState = emblemState,
                            emblemSize = portraitEmblemSize,
                            statusLabel = stageStatusLabel,
                            revealProgress = contentReveal,
                        )

                        Spacer(modifier = Modifier.height(if (isCompactHeight) 14.dp else 20.dp))

                        HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(
                                alpha = 0.65f * contentReveal,
                            ),
                        )

                        Spacer(modifier = Modifier.height(if (isCompactHeight) 16.dp else 24.dp))

                        formContent()
                    }
                }
            }
        }

        // 3. 开场几何生长与坍缩画布（完成后彻底移出组合树）
        if (!introCompleted) {
            val skipInteraction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = skipInteraction,
                        indication = null,
                        enabled = progress > 0.08f && !skipRequested,
                        onClick = { skipRequested = true },
                    ),
            ) {
                StructuralIntroCanvas(
                    progress = progress,
                    isExpandedLandscape = isExpandedLandscape,
                    isCompactHeight = isCompactHeight,
                    targetPortraitCenter = targetPortraitCenter,
                )

                // 转阶段浮现、坍缩期淡出的等宽建筑字标
                val wordmarkIn = ((progress - 0.56f) / 0.12f).coerceIn(0f, 1f)
                val wordmarkOut = (1f - ((progress - 0.72f) / 0.12f).coerceIn(0f, 1f))
                val wordmarkAlpha = wordmarkIn * wordmarkOut
                if (wordmarkAlpha > 0.01f) {
                    val wordmarkTopOffset = (min(scopeMaxWidth.value, scopeMaxHeight.value) * 0.56f)
                        .coerceIn(148f, 232f)
                        .dp
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(top = wordmarkTopOffset)
                            .graphicsLayer {
                                alpha = wordmarkAlpha
                                translationY = (1f - wordmarkIn) * 14f
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = OnboardingStrings.BRAND_CODE,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontFamily = JetbrainsMono,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 2.4.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = OnboardingStrings.BRAND_SUBTITLE,
                            style = MaterialTheme.typography.bodySmall.copy(
                                letterSpacing = 1.2.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // 右上角极克制的跳过入口（0.25s 后显现，坍缩期自动淡出）
                val skipVisible = progress > 0.11f && progress < 0.74f && !skipRequested
                androidx.compose.animation.AnimatedVisibility(
                    visible = skipVisible,
                    enter = fadeIn(tween(220)),
                    exit = fadeOut(tween(150)),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(top = 16.dp, end = 20.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.clickable(
                            role = Role.Button,
                            onClick = { skipRequested = true },
                        ),
                    ) {
                        Text(
                            text = OnboardingStrings.SKIP_INTRO,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 0.6.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PortraitArchitecturalHeader(
    emblemState: EmblemVisualState,
    emblemSize: Dp,
    statusLabel: String,
    revealProgress: Float,
) {
    val colorScheme = MaterialTheme.colorScheme
    val emblemAlpha = ((revealProgress - 0.25f) / 0.75f).coerceIn(0f, 1f)
    val textAlpha = ((revealProgress - 0.15f) / 0.85f).coerceIn(0f, 1f)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(modifier = Modifier.graphicsLayer { alpha = emblemAlpha }) {
            HermesStructuralEmblem(
                visualState = emblemState,
                size = emblemSize,
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .graphicsLayer {
                    alpha = textAlpha
                    translationY = (1f - textAlpha) * 10f
                },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = OnboardingStrings.BRAND_CODE,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = JetbrainsMono,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.0.sp,
                ),
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = OnboardingStrings.BRAND_SUBTITLE,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        StatusTagChip(
            label = statusLabel,
            isError = emblemState == EmblemVisualState.ERROR,
            isActive = emblemState == EmblemVisualState.CONNECTING || emblemState == EmblemVisualState.SUCCESS,
            modifier = Modifier.graphicsLayer { alpha = textAlpha },
        )
    }
}

@Composable
private fun LandscapeMonumentPane(
    emblemState: EmblemVisualState,
    statusLabel: String,
    serverUrl: String,
    isCompactHeight: Boolean,
    revealProgress: Float,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val emblemAlpha = ((revealProgress - 0.22f) / 0.78f).coerceIn(0f, 1f)
    val metaAlpha = ((revealProgress - 0.35f) / 0.65f).coerceIn(0f, 1f)

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(modifier = Modifier.graphicsLayer { alpha = emblemAlpha }) {
            HermesStructuralEmblem(
                visualState = emblemState,
                size = if (isCompactHeight) 104.dp else 168.dp,
            )
        }

        Spacer(modifier = Modifier.height(if (isCompactHeight) 14.dp else 24.dp))

        Column(
            modifier = Modifier.graphicsLayer {
                alpha = metaAlpha
                translationY = (1f - metaAlpha) * 12f
            },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = OnboardingStrings.BRAND_CODE,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = JetbrainsMono,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 2.sp,
                ),
                color = colorScheme.onSurface,
            )
            Text(
                text = OnboardingStrings.BRAND_SUBTITLE,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
            StatusTagChip(
                label = statusLabel,
                isError = emblemState == EmblemVisualState.ERROR,
                isActive = emblemState == EmblemVisualState.CONNECTING || emblemState == EmblemVisualState.SUCCESS,
            )
            if (serverUrl.isNotBlank()) {
                Text(
                    text = OnboardingValidator.formatCompactHost(serverUrl),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetbrainsMono,
                    ),
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun StatusTagChip(
    label: String,
    isError: Boolean,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val borderColor = when {
        isError -> colorScheme.error.copy(alpha = 0.55f)
        isActive -> colorScheme.primary.copy(alpha = 0.55f)
        else -> colorScheme.outlineVariant
    }
    val containerColor = when {
        isError -> colorScheme.errorContainer.copy(alpha = 0.5f)
        isActive -> colorScheme.primaryContainer.copy(alpha = 0.55f)
        else -> colorScheme.surfaceContainerLow
    }
    val textColor = when {
        isError -> colorScheme.error
        isActive -> colorScheme.primary
        else -> colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetbrainsMono,
                fontWeight = FontWeight.Medium,
            ),
            color = textColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun OnboardingWorkspaceContent(
    step: Int,
    revealProgress: Float,
    isCompactHeight: Boolean,
    serverUrl: String,
    onServerUrlChange: (String) -> Unit,
    urlValidation: UrlValidationResult,
    urlSubmitAttempted: Boolean,
    onProceedToStepTwo: () -> Unit,
    username: String,
    onUsernameChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    passwordVisible: Boolean,
    onTogglePasswordVisible: () -> Unit,
    credentialSubmitAttempted: Boolean,
    connectionState: ConnectionState,
    connectingPhaseText: String,
    usernameFocusRequester: FocusRequester,
    passwordFocusRequester: FocusRequester,
    onReturnToStepOne: () -> Unit,
    onSubmitConnect: () -> Unit,
) {
    val rulerAlpha = (revealProgress / 0.55f).coerceIn(0f, 1f)
    val bodyAlpha = ((revealProgress - 0.18f) / 0.65f).coerceIn(0f, 1f)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 16.dp else 22.dp),
    ) {
        Box(
            modifier = Modifier.graphicsLayer {
                alpha = rulerAlpha
                translationY = (1f - rulerAlpha) * 14f
            },
        ) {
            ArchitecturalStepRuler(currentStep = step)
        }

        Box(
            modifier = Modifier.graphicsLayer {
                alpha = bodyAlpha
                translationY = (1f - bodyAlpha) * 18f
            },
        ) {
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    if (targetState > initialState) {
                        (slideInHorizontally(tween(260)) { it / 7 } + fadeIn(tween(220))) togetherWith
                            (slideOutHorizontally(tween(190)) { -it / 7 } + fadeOut(tween(150)))
                    } else {
                        (slideInHorizontally(tween(260)) { -it / 7 } + fadeIn(tween(220))) togetherWith
                            (slideOutHorizontally(tween(190)) { it / 7 } + fadeOut(tween(150)))
                    }
                },
                label = "onboarding_step_content",
            ) { currentStep ->
                if (currentStep == 1) {
                    StepOneServerUrlForm(
                        serverUrl = serverUrl,
                        onServerUrlChange = onServerUrlChange,
                        urlValidation = urlValidation,
                        submitAttempted = urlSubmitAttempted,
                        isCompactHeight = isCompactHeight,
                        onNext = onProceedToStepTwo,
                    )
                } else {
                    StepTwoCredentialsForm(
                        serverUrl = serverUrl,
                        username = username,
                        onUsernameChange = onUsernameChange,
                        password = password,
                        onPasswordChange = onPasswordChange,
                        passwordVisible = passwordVisible,
                        onTogglePasswordVisible = onTogglePasswordVisible,
                        submitAttempted = credentialSubmitAttempted,
                        connectionState = connectionState,
                        connectingPhaseText = connectingPhaseText,
                        isCompactHeight = isCompactHeight,
                        usernameFocusRequester = usernameFocusRequester,
                        passwordFocusRequester = passwordFocusRequester,
                        onBack = onReturnToStepOne,
                        onConnect = onSubmitConnect,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepOneServerUrlForm(
    serverUrl: String,
    onServerUrlChange: (String) -> Unit,
    urlValidation: UrlValidationResult,
    submitAttempted: Boolean,
    isCompactHeight: Boolean,
    onNext: () -> Unit,
) {
    val trimmed = serverUrl.trim()
    val typingSchemePrefix = !submitAttempted && trimmed.isNotEmpty() && (
        "https://".startsWith(trimmed.lowercase()) ||
            "http://".startsWith(trimmed.lowercase())
        )
    val isError = when (urlValidation) {
        is UrlValidationResult.Invalid -> !typingSchemePrefix
        UrlValidationResult.Empty -> submitAttempted
        is UrlValidationResult.Valid -> false
    }
    val isReady = urlValidation is UrlValidationResult.Valid

    val supportingText = when {
        isError && urlValidation is UrlValidationResult.Invalid -> urlValidation.message
        isError -> OnboardingStrings.VALIDATION_URL_EMPTY
        isReady -> OnboardingStrings.SERVER_URL_READY
        else -> OnboardingStrings.SERVER_URL_HINT
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 16.dp else 22.dp),
    ) {
        StepHeadingBlock(
            title = OnboardingStrings.STEP_ONE_TITLE,
            subtitle = OnboardingStrings.STEP_ONE_SUBTITLE,
        )

        ArchitecturalTextField(
            value = serverUrl,
            onValueChange = onServerUrlChange,
            label = OnboardingStrings.SERVER_URL_LABEL,
            placeholder = OnboardingStrings.SERVER_URL_PLACEHOLDER,
            leadingIcon = HugeIcons.Link01,
            isError = isError,
            isSuccessHint = isReady,
            supportingText = supportingText,
            useMonospace = true,
            showClearButton = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
            keyboardActions = KeyboardActions(
                onNext = { onNext() },
                onDone = { onNext() },
            ),
        )

        ArchitecturalPrimaryButton(
            text = OnboardingStrings.ACTION_NEXT,
            onClick = onNext,
            enabled = isReady || serverUrl.isNotBlank(),
            trailingIcon = HugeIcons.ArrowRight01,
        )
    }
}

@Composable
private fun StepTwoCredentialsForm(
    serverUrl: String,
    username: String,
    onUsernameChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    passwordVisible: Boolean,
    onTogglePasswordVisible: () -> Unit,
    submitAttempted: Boolean,
    connectionState: ConnectionState,
    connectingPhaseText: String,
    isCompactHeight: Boolean,
    usernameFocusRequester: FocusRequester,
    passwordFocusRequester: FocusRequester,
    onBack: () -> Unit,
    onConnect: () -> Unit,
) {
    val isConnecting = connectionState is ConnectionState.Connecting
    val isSucceeded = connectionState is ConnectionState.Succeeded
    val isLocked = isConnecting || isSucceeded
    val failure = (connectionState as? ConnectionState.Failed)?.failure
    val success = connectionState as? ConnectionState.Succeeded

    var lastFailure by remember { mutableStateOf<HermesConnectResult.Failure?>(null) }
    var lastSuccess by remember { mutableStateOf<ConnectionState.Succeeded?>(null) }
    SideEffect {
        if (failure != null) lastFailure = failure
        if (success != null) lastSuccess = success
    }

    val usernameError = submitAttempted && username.trim().isEmpty()
    val passwordError = submitAttempted && password.isEmpty()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 14.dp else 18.dp),
    ) {
        StepHeadingBlock(
            title = OnboardingStrings.STEP_TWO_TITLE,
            subtitle = OnboardingStrings.STEP_TWO_SUBTITLE,
        )

        GatewayCoordinateStrip(
            serverUrl = serverUrl,
            enabled = !isLocked,
            onEditClick = onBack,
        )

        ArchitecturalTextField(
            value = username,
            onValueChange = onUsernameChange,
            label = OnboardingStrings.USERNAME_LABEL,
            placeholder = OnboardingStrings.USERNAME_PLACEHOLDER,
            leadingIcon = HugeIcons.UserCircle,
            enabled = !isLocked,
            isError = usernameError,
            supportingText = if (usernameError) OnboardingStrings.VALIDATION_USERNAME_EMPTY else null,
            focusRequester = usernameFocusRequester,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
            ),
            keyboardActions = KeyboardActions(
                onNext = { passwordFocusRequester.requestFocus() },
            ),
        )

        ArchitecturalTextField(
            value = password,
            onValueChange = onPasswordChange,
            label = OnboardingStrings.PASSWORD_LABEL,
            placeholder = OnboardingStrings.PASSWORD_PLACEHOLDER,
            leadingIcon = HugeIcons.Key01,
            enabled = !isLocked,
            isError = passwordError,
            supportingText = if (passwordError) OnboardingStrings.VALIDATION_PASSWORD_EMPTY else null,
            isPassword = true,
            passwordVisible = passwordVisible,
            onTogglePasswordVisibility = onTogglePasswordVisible,
            focusRequester = passwordFocusRequester,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = { onConnect() },
            ),
        )

        // 状态反馈槽位：连接中遥测 / 错误诊断 / 成功锁定
        AnimatedVisibility(
            visible = isConnecting,
            enter = fadeIn(tween(200)) + expandVertically(tween(220)),
            exit = fadeOut(tween(150)) + shrinkVertically(tween(180)),
        ) {
            ArchitecturalConnectingPanel(phaseText = connectingPhaseText)
        }

        AnimatedVisibility(
            visible = failure != null,
            enter = fadeIn(tween(200)) + expandVertically(tween(220)),
            exit = fadeOut(tween(150)) + shrinkVertically(tween(180)),
        ) {
            (failure ?: lastFailure)?.let { currentFailure ->
                val canJumpEditUrl = currentFailure.reason == HermesConnectResult.Reason.INVALID_URL ||
                    currentFailure.reason == HermesConnectResult.Reason.UNREACHABLE
                ArchitecturalErrorPanel(
                    failure = currentFailure,
                    onEditUrl = if (canJumpEditUrl) onBack else null,
                )
            }
        }

        AnimatedVisibility(
            visible = success != null,
            enter = fadeIn(tween(220)) + expandVertically(tween(240)),
            exit = fadeOut(tween(150)),
        ) {
            (success ?: lastSuccess)?.let { currentSuccess ->
                ArchitecturalSuccessPanel(username = currentSuccess.username)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ArchitecturalPrimaryButton(
                text = if (failure != null) {
                    OnboardingStrings.ACTION_RETRY
                } else {
                    OnboardingStrings.ACTION_CONNECT
                },
                onClick = onConnect,
                enabled = username.isNotBlank() && password.isNotEmpty(),
                isLoading = isConnecting,
                isSuccess = isSucceeded,
                trailingIcon = HugeIcons.Connect,
            )

            ArchitecturalBackButton(
                onClick = onBack,
                enabled = !isLocked,
            )
        }
    }
}

@Composable
private fun StepHeadingBlock(
    title: String,
    subtitle: String,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.4).sp,
            ),
            color = colorScheme.onSurface,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium.copy(
                lineHeight = 21.sp,
            ),
            color = colorScheme.onSurfaceVariant,
        )
    }
}
