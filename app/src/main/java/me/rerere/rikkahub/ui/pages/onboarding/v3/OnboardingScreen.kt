package me.rerere.rikkahub.ui.pages.onboarding.v3

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ServerStack01
import me.rerere.rikkahub.data.hermes.HermesConnectResult
import me.rerere.rikkahub.data.hermes.auth.HermesPkceAuth
import me.rerere.rikkahub.data.hermes.auth.HermesPkceAuthResult
import me.rerere.rikkahub.data.hermes.auth.HermesPkceAuthSession
import me.rerere.rikkahub.data.hermes.auth.HermesPkceErrorReason
import me.rerere.rikkahub.data.hermes.auth.HermesPkceSessionStartResult
import me.rerere.rikkahub.data.hermes.auth.HermesPkceToken
import me.rerere.rikkahub.data.hermes.auth.LoopbackCallbackPayload
import me.rerere.rikkahub.data.hermes.completeHermesPkceOnboarding
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import kotlin.math.hypot
import kotlin.math.min

private const val BROWSER_RETURN_GRACE_MS = 1_200L

private sealed interface CredentialState {
    data object Idle : CredentialState
    data object Authorizing : CredentialState
    data class Verified(val token: HermesPkceToken) : CredentialState
}

/**
 * 首次安装欢迎与 Hermes 网关单屏接入引导（方案 v3：GPU 渲染层位移 + 脉冲涟漪波三波门控 + RFC 8252 浏览器 PKCE 授权）。
 */
@Composable
fun OnboardingScreen(
    onCompleted: () -> Unit,
    onBeginExitTransition: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    val currentOnCompleted by rememberUpdatedState(onCompleted)
    val currentOnBeginExitTransition by rememberUpdatedState(onBeginExitTransition)

    var introCompleted by rememberSaveable { mutableStateOf(false) }
    val growthProgress = remember { Animatable(if (introCompleted) 1f else 0f) }
    val collapseProgress = remember { Animatable(if (introCompleted) 1f else 0f) }
    val revealProgress = remember { Animatable(if (introCompleted) 1f else 0f) }

    var serverUrl by rememberSaveable { mutableStateOf("") }
    var urlSubmitAttempted by rememberSaveable { mutableStateOf(false) }
    var isUrlFocused by remember { mutableStateOf(false) }
    var isUrlTypingSettled by remember { mutableStateOf(true) }

    var credentialState by remember { mutableStateOf<CredentialState>(CredentialState.Idle) }
    var activeError by remember { mutableStateOf<OnboardingErrorDisplay?>(null) }
    var hasFailedLoginAttempt by remember { mutableStateOf(false) }

    val waveMachine = remember { LoginWaveStateMachine() }
    val waveState by waveMachine.state.collectAsStateWithLifecycle()
    val convergeProgress = remember { Animatable(0f) }

    var authJob by remember { mutableStateOf<Job?>(null) }
    var exchangeJob by remember { mutableStateOf<Job?>(null) }
    var returnGraceJob by remember { mutableStateOf<Job?>(null) }
    var browserLaunched by remember { mutableStateOf(false) }
    var pausedInBrowser by remember { mutableStateOf(false) }
    var activeWebViewSession by remember { mutableStateOf<HermesPkceAuthSession?>(null) }
    var webViewExchanging by remember { mutableStateOf(false) }

    val activeLoopbackPort by HermesPkceAuth.activeLoopbackPort.collectAsStateWithLifecycle()
    val activeLoopbackConnections by HermesPkceAuth.activeLoopbackConnectionCount.collectAsStateWithLifecycle()

    val urlValidation = remember(serverUrl) { OnboardingValidator.validateServerUrl(serverUrl) }
    val validNormalizedUrl = (urlValidation as? UrlValidationResult.Valid)?.normalizedUrl

    val isAuthorizing = credentialState is CredentialState.Authorizing
    val verifiedToken = (credentialState as? CredentialState.Verified)?.token
        ?.takeIf { it.baseUrl == validNormalizedUrl }
    val isLoginBusy = waveState.isBusy

    // 输入错误防抖：保持焦点且距上次按键 < 800ms 时不显示错误浮窗
    LaunchedEffect(serverUrl, isUrlFocused) {
        if (!isUrlFocused || serverUrl.isEmpty() || urlValidation is UrlValidationResult.Valid) {
            isUrlTypingSettled = true
            return@LaunchedEffect
        }
        isUrlTypingSettled = false
        delay(OnboardingMotionSpec.INPUT_ERROR_DEBOUNCE_MS)
        isUrlTypingSettled = true
    }

    // 脉冲波门控满足后的合拢（320ms）→ 退场衔接（380ms）编排
    LaunchedEffect(waveState.phase) {
        when (waveState.phase) {
            LoginWavePhase.CONVERGING -> {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                convergeProgress.snapTo(0f)
                convergeProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = OnboardingMotionSpec.CONVERGE_DURATION_MS,
                        easing = OnboardingMotionSpec.WaveConvergeEasing,
                    ),
                )
                waveMachine.onConvergenceFinished()
            }
            LoginWavePhase.EXITING -> {
                val beginExit = currentOnBeginExitTransition
                if (beginExit != null) {
                    beginExit()
                } else {
                    delay(OnboardingMotionSpec.EXIT_TRANSITION_DURATION_MS.toLong())
                    waveMachine.onExitTransitionFinished()
                    currentOnCompleted()
                }
            }
            LoginWavePhase.IDLE -> {
                convergeProgress.snapTo(0f)
            }
            LoginWavePhase.PULSING, LoginWavePhase.COMPLETED -> Unit
        }
    }

    // 组件离屏时确保释放所有挂起的 loopback 监听端口
    DisposableEffect(Unit) {
        onDispose {
            returnGraceJob?.cancel()
            authJob?.cancel()
            exchangeJob?.cancel()
            activeWebViewSession?.close()
            activeWebViewSession = null
        }
    }

    fun handleAuthResult(result: HermesPkceAuthResult) {
        returnGraceJob?.cancel()
        returnGraceJob = null
        browserLaunched = false
        pausedInBrowser = false
        webViewExchanging = false
        activeWebViewSession?.close()
        activeWebViewSession = null

        when (result) {
            is HermesPkceAuthResult.Success -> {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                credentialState = CredentialState.Verified(result.token)
                activeError = null
            }
            is HermesPkceAuthResult.Failure -> {
                credentialState = CredentialState.Idle
                activeError = OnboardingErrorDisplay(
                    title = OnboardingStrings.pkceFailureTitle(result.reason),
                    guidance = result.message,
                    detail = result.detail,
                )
            }
        }
    }

    fun cancelAuthorization(showNoCallbackError: Boolean) {
        returnGraceJob?.cancel()
        returnGraceJob = null
        val pendingAuth = authJob
        authJob = null
        val pendingExchange = exchangeJob
        exchangeJob = null
        browserLaunched = false
        pausedInBrowser = false
        webViewExchanging = false
        activeWebViewSession?.close()
        activeWebViewSession = null
        pendingAuth?.cancel()
        pendingExchange?.cancel()
        if (credentialState is CredentialState.Authorizing) {
            credentialState = CredentialState.Idle
        }
        if (showNoCallbackError) {
            activeError = OnboardingErrorDisplay(
                title = OnboardingStrings.ERROR_NO_BROWSER_CALLBACK_TITLE,
                guidance = OnboardingStrings.ERROR_NO_BROWSER_CALLBACK_GUIDANCE,
            )
        }
    }

    // 监听返回应用：若用户打开浏览器遇到 404 Unknown provider 或手动返回未触发回调，宽限期后优雅退回可重试态
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    if (credentialState is CredentialState.Authorizing && browserLaunched) {
                        pausedInBrowser = true
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (credentialState is CredentialState.Authorizing && pausedInBrowser) {
                        returnGraceJob?.cancel()
                        returnGraceJob = scope.launch {
                            delay(BROWSER_RETURN_GRACE_MS)
                            if (credentialState is CredentialState.Authorizing) {
                                cancelAuthorization(showNoCallbackError = true)
                            }
                        }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    fun startInAppAuthorization() {
        if (isAuthorizing || isLoginBusy) return
        urlSubmitAttempted = true
        val targetUrl = validNormalizedUrl ?: return
        serverUrl = targetUrl
        focusManager.clearFocus()
        activeError = null
        hasFailedLoginAttempt = false
        browserLaunched = false
        pausedInBrowser = false
        webViewExchanging = false
        returnGraceJob?.cancel()
        returnGraceJob = null
        exchangeJob?.cancel()
        exchangeJob = null
        activeWebViewSession?.close()
        activeWebViewSession = null
        credentialState = CredentialState.Authorizing

        authJob?.cancel()
        authJob = scope.launch {
            try {
                val session = when (val started = HermesPkceAuth.startAuthorizationSession(targetUrl)) {
                    is HermesPkceSessionStartResult.Ready -> started.session
                    is HermesPkceSessionStartResult.Failure -> {
                        handleAuthResult(started.failure)
                        return@launch
                    }
                }
                activeWebViewSession = session

                // 后台保持回环监听活跃：实时统计外部连接数，并兼容用户在内嵌页点击「用系统浏览器打开」后的回环回传
                val payload = try {
                    session.awaitLoopbackCallback(timeoutMs = HermesPkceAuth.WEBVIEW_LOOPBACK_TIMEOUT_MS)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }

                if (payload != null && session.claimCallback()) {
                    webViewExchanging = true
                    session.close()
                    val result = session.completeCallback(
                        code = payload.code,
                        state = payload.state,
                        error = payload.error,
                        errorDescription = payload.errorDescription,
                    )
                    handleAuthResult(result)
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                authJob = null
            }
        }
    }

    fun handleWebViewCallbackIntercepted(payload: LoopbackCallbackPayload) {
        val session = activeWebViewSession ?: return
        if (!session.claimCallback()) return
        webViewExchanging = true
        authJob?.cancel()
        authJob = null
        session.close()

        exchangeJob?.cancel()
        exchangeJob = scope.launch {
            try {
                val result = session.completeCallback(
                    code = payload.code,
                    state = payload.state,
                    error = payload.error,
                    errorDescription = payload.errorDescription,
                )
                handleAuthResult(result)
            } catch (e: CancellationException) {
                throw e
            } finally {
                exchangeJob = null
            }
        }
    }

    fun openCurrentWebViewSessionInBrowser() {
        val session = activeWebViewSession ?: return
        val launchResult = HermesPkceAuth.launchAuthorizationBrowser(context, session.authorizeUrl)
        if (launchResult.isFailure) {
            handleAuthResult(
                HermesPkceAuthResult.Failure(
                    reason = HermesPkceErrorReason.BROWSER_UNAVAILABLE,
                    message = "无法打开系统浏览器，请确认设备已安装浏览器应用",
                    detail = launchResult.exceptionOrNull()?.message,
                ),
            )
        }
    }

    fun startBrowserAuthorization() {
        if (isAuthorizing || isLoginBusy) return
        urlSubmitAttempted = true
        val targetUrl = validNormalizedUrl ?: return
        serverUrl = targetUrl
        focusManager.clearFocus()
        activeError = null
        hasFailedLoginAttempt = false
        browserLaunched = false
        pausedInBrowser = false
        webViewExchanging = false
        returnGraceJob?.cancel()
        returnGraceJob = null
        exchangeJob?.cancel()
        exchangeJob = null
        activeWebViewSession?.close()
        activeWebViewSession = null
        credentialState = CredentialState.Authorizing

        authJob?.cancel()
        authJob = scope.launch {
            try {
                val result = HermesPkceAuth.authorizeInBrowser(
                    context = context,
                    baseUrl = targetUrl,
                    onBrowserLaunched = { browserLaunched = true },
                )
                handleAuthResult(result)
            } catch (e: CancellationException) {
                throw e
            } finally {
                authJob = null
            }
        }
    }

    fun submitLogin() {
        if (isLoginBusy || isAuthorizing) return
        val token = verifiedToken ?: return
        focusManager.clearFocus()
        activeError = null
        waveMachine.startConnecting()

        scope.launch {
            val result = completeHermesPkceOnboarding(
                token = token,
                onProgress = { stage ->
                    waveMachine.onStageChanged(stage)
                },
            )
            when (result) {
                is HermesConnectResult.Success -> {
                    waveMachine.onConnectionReady()
                }
                is HermesConnectResult.Failure -> {
                    hasFailedLoginAttempt = true
                    waveMachine.onConnectionFailed()
                    if (result.reason == HermesConnectResult.Reason.BAD_CREDENTIALS) {
                        // 令牌被服务端拒绝时退回可重新获取凭据态，保留已填网关地址
                        credentialState = CredentialState.Idle
                    }
                    activeError = OnboardingErrorDisplay(
                        title = OnboardingStrings.connectFailureTitle(result.reason),
                        guidance = OnboardingStrings.connectFailureGuidance(result.reason),
                        detail = result.detail,
                    )
                }
            }
        }
    }

    val credentialButtonMode = when {
        isAuthorizing -> CredentialButtonMode.AUTHORIZING
        verifiedToken != null -> CredentialButtonMode.VERIFIED
        validNormalizedUrl != null -> CredentialButtonMode.READY
        else -> CredentialButtonMode.LOCKED
    }

    val emblemState = when {
        waveState.isConverging || waveState.isExitingOrCompleted -> EmblemVisualState.SUCCESS
        waveState.isPulsing -> EmblemVisualState.CONNECTING
        activeError != null -> EmblemVisualState.ERROR
        isAuthorizing -> EmblemVisualState.AUTHORIZING
        verifiedToken != null -> EmblemVisualState.VERIFIED
        else -> EmblemVisualState.IDLE
    }

    val inputFeedback = GatewayInputFeedbackPolicy.evaluate(
        validation = urlValidation,
        isFocused = isUrlFocused,
        hasTypingSettled = isUrlTypingSettled,
        submitAttempted = urlSubmitAttempted,
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isExpandedLandscape = maxWidth >= 720.dp && maxWidth > maxHeight
        val scopeMaxWidth = maxWidth
        val scopeMaxHeight = maxHeight
        val isCompactHeight = maxHeight < 500.dp
        val horizontalPadding = if (maxWidth >= 600.dp) 32.dp else 24.dp
        val topHeaderPadding = if (isCompactHeight) 14.dp else 24.dp
        val portraitEmblemSize = if (isCompactHeight) 44.dp else 52.dp

        val density = LocalDensity.current
        val statusBarTopPx = WindowInsets.statusBars.getTop(density).toFloat()

        val viewportWidthPx = with(density) { scopeMaxWidth.toPx() }
        val viewportHeightPx = with(density) { scopeMaxHeight.toPx() }

        val startCenter = remember(viewportWidthPx, viewportHeightPx) {
            Offset(viewportWidthPx * 0.5f, viewportHeightPx * 0.45f)
        }
        val startRadiusPx = remember(viewportWidthPx, viewportHeightPx, isExpandedLandscape) {
            min(viewportWidthPx, viewportHeightPx) * if (isExpandedLandscape) 0.20f else 0.24f
        }

        val targetPortraitCenter = remember(
            scopeMaxWidth,
            horizontalPadding,
            topHeaderPadding,
            portraitEmblemSize,
            statusBarTopPx,
            density,
        ) {
            with(density) {
                val maxColWidthPx = 480.dp.toPx()
                val fullWidthPx = scopeMaxWidth.toPx()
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

        val endCenter = remember(isExpandedLandscape, viewportWidthPx, viewportHeightPx, targetPortraitCenter) {
            if (isExpandedLandscape) {
                Offset(viewportWidthPx * 0.21f, viewportHeightPx * 0.44f)
            } else {
                targetPortraitCenter
            }
        }
        val endRadiusPx = remember(isExpandedLandscape, isCompactHeight, density) {
            with(density) {
                if (isExpandedLandscape) {
                    if (isCompactHeight) 46.dp.toPx() else 74.dp.toPx()
                } else {
                    if (isCompactHeight) 19.5.dp.toPx() else 23.dp.toPx()
                }
            }
        }
        val collapseDurationMs = remember(startCenter, endCenter, viewportWidthPx, viewportHeightPx) {
            val travelDistancePx = hypot(
                (endCenter.x - startCenter.x).toDouble(),
                (endCenter.y - startCenter.y).toDouble(),
            ).toFloat()
            OnboardingMotionSpec.computeCollapseDurationMs(
                travelDistancePx = travelDistancePx,
                viewportSpanPx = maxOf(viewportWidthPx, viewportHeightPx),
            )
        }

        // 开场动画分相驱动：原地生长 → GPU graphicsLayer 坍缩位移（420-520ms）+ 错峰显影
        LaunchedEffect(introCompleted) {
            if (introCompleted) {
                growthProgress.snapTo(1f)
                collapseProgress.snapTo(1f)
                revealProgress.snapTo(1f)
                return@LaunchedEffect
            }
            growthProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = OnboardingMotionSpec.INTRO_GROWTH_DURATION_MS,
                    easing = LinearEasing,
                ),
            )
            val revealJob = launch {
                delay(OnboardingMotionSpec.INTRO_REVEAL_DELAY_MS)
                revealProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = OnboardingMotionSpec.INTRO_REVEAL_DURATION_MS,
                        easing = OnboardingMotionSpec.RevealEasing,
                    ),
                )
            }
            collapseProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = collapseDurationMs,
                    easing = OnboardingMotionSpec.CollapseEasing,
                ),
            )
            revealJob.join()
            introCompleted = true
        }

        // 1. 精密建筑底图（静态网格缓存，竖屏动画期零重绘）
        ArchitecturalBlueprintBackground(
            isExpandedLandscape = isExpandedLandscape,
            collapseProgressProvider = { collapseProgress.value },
        )

        // 2. 单屏交互工作区（首帧即预挂载并隐藏于 graphicsLayer，避免位移中途突然插入表单造成卡顿掉帧）
        val formContent: @Composable () -> Unit = {
            SingleScreenOnboardingForm(
                revealProgressProvider = { revealProgress.value },
                isCompactHeight = isCompactHeight,
                serverUrl = serverUrl,
                onServerUrlChange = { updated ->
                    serverUrl = updated
                    urlSubmitAttempted = false
                    activeError = null
                    val updatedNormalized = (
                        OnboardingValidator.validateServerUrl(updated) as? UrlValidationResult.Valid
                        )?.normalizedUrl
                    val currentVerified = credentialState as? CredentialState.Verified
                    if (currentVerified != null && currentVerified.token.baseUrl != updatedNormalized) {
                        credentialState = CredentialState.Idle
                    }
                },
                onUrlFocusChanged = { focused -> isUrlFocused = focused },
                inputFeedback = inputFeedback,
                gatewayEditable = introCompleted && !isAuthorizing && !isLoginBusy,
                credentialButtonMode = credentialButtonMode,
                onAuthorizeClick = ::startInAppAuthorization,
                onOpenInBrowserClick = if (introCompleted && validNormalizedUrl != null && !isAuthorizing && !isLoginBusy) {
                    ::startBrowserAuthorization
                } else {
                    null
                },
                onCancelAuthorize = { cancelAuthorization(showNoCallbackError = false) },
                diagnosticPort = activeLoopbackPort,
                diagnosticConnectionCount = activeLoopbackConnections,
                activeError = activeError,
                loginButtonText = if (hasFailedLoginAttempt) {
                    OnboardingStrings.ACTION_RETRY_LOGIN
                } else {
                    OnboardingStrings.ACTION_LOGIN
                },
                loginEnabled = introCompleted && verifiedToken != null && !isAuthorizing && !isLoginBusy,
                waveState = waveState,
                convergeProgressProvider = { convergeProgress.value },
                onWaveStarted = waveMachine::onWaveStarted,
                onWaveCompleted = waveMachine::onWaveCompleted,
                onLoginClick = ::submitLogin,
            )
        }

        if (isExpandedLandscape) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                LandscapeMonumentPane(
                    emblemState = emblemState,
                    isCompactHeight = isCompactHeight,
                    collapseProgressProvider = { collapseProgress.value },
                    revealProgressProvider = { revealProgress.value },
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
                        collapseProgressProvider = { collapseProgress.value },
                        revealProgressProvider = { revealProgress.value },
                    )

                    Spacer(modifier = Modifier.height(if (isCompactHeight) 14.dp else 20.dp))

                    HorizontalDivider(
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.graphicsLayer {
                            alpha = 0.65f * revealProgress.value
                        },
                    )

                    Spacer(modifier = Modifier.height(if (isCompactHeight) 16.dp else 24.dp))

                    formContent()
                }
            }
        }

        // 3. 开场几何生长与 GPU 坍缩覆层（播完后移出组合树，期间零重组、零重排）
        if (!introCompleted) {
            StructuralIntroOverlay(
                growthProgressProvider = { growthProgress.value },
                collapseProgressProvider = { collapseProgress.value },
                isExpandedLandscape = isExpandedLandscape,
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
                startCenter = startCenter,
                startRadiusPx = startRadiusPx,
                endCenter = endCenter,
                endRadiusPx = endRadiusPx,
            )
        }

        // 4. 应用内 WebView 登录覆层（CredentialState.Authorizing 期间展示，成功/失败/取消后立即销毁并回到本屏）
        val currentWebViewSession = activeWebViewSession
        if (isAuthorizing && currentWebViewSession != null) {
            HermesWebViewAuthOverlay(
                session = currentWebViewSession,
                isExchanging = webViewExchanging,
                onCallbackIntercepted = ::handleWebViewCallbackIntercepted,
                onOpenInSystemBrowser = ::openCurrentWebViewSessionInBrowser,
                onCancel = { cancelAuthorization(showNoCallbackError = false) },
            )
        }
    }
}

@Composable
private fun PortraitArchitecturalHeader(
    emblemState: EmblemVisualState,
    emblemSize: Dp,
    collapseProgressProvider: () -> Float,
    revealProgressProvider: () -> Float,
) {
    val colorScheme = MaterialTheme.colorScheme

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier.graphicsLayer {
                alpha = ((collapseProgressProvider() - 0.76f) / 0.24f).coerceIn(0f, 1f)
            },
        ) {
            HermesStructuralEmblem(
                visualState = emblemState,
                size = emblemSize,
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .graphicsLayer {
                    val textAlpha = ((revealProgressProvider() - 0.05f) / 0.80f).coerceIn(0f, 1f)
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
    }
}

@Composable
private fun LandscapeMonumentPane(
    emblemState: EmblemVisualState,
    isCompactHeight: Boolean,
    collapseProgressProvider: () -> Float,
    revealProgressProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val wordmarkInkShiftPx = with(density) {
        2.0.sp.toPx() * 0.5f + 2.dp.toPx()
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier.graphicsLayer {
                alpha = ((collapseProgressProvider() - 0.76f) / 0.24f).coerceIn(0f, 1f)
            },
        ) {
            HermesStructuralEmblem(
                visualState = emblemState,
                size = if (isCompactHeight) 104.dp else 168.dp,
            )
        }

        Spacer(modifier = Modifier.height(if (isCompactHeight) 14.dp else 24.dp))

        Column(
            modifier = Modifier.graphicsLayer {
                val metaAlpha = ((revealProgressProvider() - 0.20f) / 0.75f).coerceIn(0f, 1f)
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
                modifier = Modifier.graphicsLayer {
                    translationX = wordmarkInkShiftPx
                },
            )
            Text(
                text = OnboardingStrings.BRAND_SUBTITLE,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SingleScreenOnboardingForm(
    revealProgressProvider: () -> Float,
    isCompactHeight: Boolean,
    serverUrl: String,
    onServerUrlChange: (String) -> Unit,
    onUrlFocusChanged: (Boolean) -> Unit,
    inputFeedback: GatewayInputFeedback,
    gatewayEditable: Boolean,
    credentialButtonMode: CredentialButtonMode,
    onAuthorizeClick: () -> Unit,
    onOpenInBrowserClick: (() -> Unit)?,
    onCancelAuthorize: () -> Unit,
    diagnosticPort: Int?,
    diagnosticConnectionCount: Int,
    activeError: OnboardingErrorDisplay?,
    loginButtonText: String,
    loginEnabled: Boolean,
    waveState: LoginWaveState,
    convergeProgressProvider: () -> Float,
    onWaveStarted: () -> Unit,
    onWaveCompleted: () -> Unit,
    onLoginClick: () -> Unit,
) {
    var lastError by remember { mutableStateOf<OnboardingErrorDisplay?>(null) }
    SideEffect {
        if (activeError != null) lastError = activeError
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 16.dp else 20.dp),
    ) {
        Box(
            modifier = Modifier.graphicsLayer {
                val headingAlpha = (revealProgressProvider() / 0.60f).coerceIn(0f, 1f)
                alpha = headingAlpha
                translationY = (1f - headingAlpha) * 14f
            },
        ) {
            PageHeadingBlock(
                title = OnboardingStrings.PAGE_TITLE,
                subtitle = OnboardingStrings.PAGE_SUBTITLE,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    val fieldsAlpha = ((revealProgressProvider() - 0.14f) / 0.68f).coerceIn(0f, 1f)
                    alpha = fieldsAlpha
                    translationY = (1f - fieldsAlpha) * 16f
                },
            verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 16.dp else 20.dp),
        ) {
            // 字段一：目标网关（固定高度，浮窗提示不占布局空间）
            ArchitecturalTextField(
                value = serverUrl,
                onValueChange = onServerUrlChange,
                label = OnboardingStrings.GATEWAY_URL_LABEL,
                placeholder = OnboardingStrings.GATEWAY_URL_PLACEHOLDER,
                leadingIcon = HugeIcons.ServerStack01,
                enabled = gatewayEditable,
                isError = inputFeedback.showErrorStyle,
                floatingBadgeText = inputFeedback.floatingBadgeText,
                onFocusChanged = onUrlFocusChanged,
                useMonospace = true,
                showClearButton = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (credentialButtonMode == CredentialButtonMode.READY) {
                            onAuthorizeClick()
                        }
                    },
                ),
            )

            // 字段二：登录凭据按钮（固定高度，状态切换不引起下方登录按钮移位）
            ArchitecturalCredentialButton(
                mode = credentialButtonMode,
                onAuthorizeClick = onAuthorizeClick,
                onCancelAuthorize = onCancelAuthorize,
                onOpenInBrowserClick = onOpenInBrowserClick,
                diagnosticPort = diagnosticPort,
                diagnosticConnectionCount = diagnosticConnectionCount,
            )
        }

        // 登录按钮（全宽亮金色；连接时内置脉冲涟漪波与固定居中状态文字）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .graphicsLayer {
                    val actionAlpha = ((revealProgressProvider() - 0.28f) / 0.72f).coerceIn(0f, 1f)
                    alpha = actionAlpha
                    translationY = (1f - actionAlpha) * 18f
                },
        ) {
            ArchitecturalLoginButton(
                text = loginButtonText,
                enabled = loginEnabled,
                waveState = waveState,
                convergeProgressProvider = convergeProgressProvider,
                onWaveStarted = onWaveStarted,
                onWaveCompleted = onWaveCompleted,
                onClick = onLoginClick,
            )
        }

        // 错误诊断面板置于最末，出现或消失均不挤压上方输入区与按钮位置
        AnimatedVisibility(
            visible = activeError != null,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(150)),
        ) {
            (activeError ?: lastError)?.let { error ->
                ArchitecturalErrorPanel(
                    error = error,
                    secondaryActionLabel = if (onOpenInBrowserClick != null) {
                        OnboardingStrings.CREDENTIAL_OPEN_IN_BROWSER
                    } else {
                        null
                    },
                    onSecondaryAction = onOpenInBrowserClick,
                )
            }
        }
    }
}

@Composable
private fun PageHeadingBlock(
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
