package me.rerere.rikkahub.ui.pages.onboarding.v3

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import me.rerere.rikkahub.data.hermes.auth.HermesOnboardingProgress
import me.rerere.rikkahub.data.hermes.auth.HermesPkceAuth
import me.rerere.rikkahub.data.hermes.auth.HermesPkceAuthResult
import me.rerere.rikkahub.data.hermes.auth.HermesPkceAuthSession
import me.rerere.rikkahub.data.hermes.auth.HermesPkceErrorReason
import me.rerere.rikkahub.data.hermes.auth.HermesPkceSessionStartResult
import me.rerere.rikkahub.data.hermes.auth.HermesPkceToken
import me.rerere.rikkahub.data.hermes.auth.LoopbackCallbackPayload
import me.rerere.rikkahub.data.hermes.completeHermesPkceOnboarding
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import kotlin.math.min

private const val SUCCESS_HOLD_MS = 850L
private const val BROWSER_RETURN_GRACE_MS = 1_200L

private sealed interface CredentialState {
    data object Idle : CredentialState
    data object Authorizing : CredentialState
    data class Verified(val token: HermesPkceToken) : CredentialState
}

private sealed interface LoginState {
    data object Idle : LoginState
    data class Connecting(val stage: HermesOnboardingProgress) : LoginState
    data object Succeeded : LoginState
}

/**
 * 首次安装欢迎与 Hermes 网关单屏接入引导（方案 v3：几何结构生长与坍缩 + RFC 8252 浏览器 PKCE 授权）。
 */
@Composable
fun OnboardingScreen(onCompleted: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current

    var introCompleted by rememberSaveable { mutableStateOf(false) }
    val introProgress = remember { Animatable(if (introCompleted) 1f else 0f) }

    var serverUrl by rememberSaveable { mutableStateOf("") }
    var urlSubmitAttempted by rememberSaveable { mutableStateOf(false) }

    var credentialState by remember { mutableStateOf<CredentialState>(CredentialState.Idle) }
    var loginState by remember { mutableStateOf<LoginState>(LoginState.Idle) }
    var activeError by remember { mutableStateOf<OnboardingErrorDisplay?>(null) }
    var hasFailedLoginAttempt by remember { mutableStateOf(false) }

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
    val isConnecting = loginState is LoginState.Connecting
    val isSucceeded = loginState is LoginState.Succeeded
    val isLoginBusy = isConnecting || isSucceeded

    // 开场动画时间轴驱动（完整播完 2.25s，不提供跳过）
    LaunchedEffect(introCompleted) {
        if (introCompleted) {
            introProgress.snapTo(1f)
            return@LaunchedEffect
        }
        introProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = INTRO_TOTAL_DURATION_MS, easing = LinearEasing),
        )
        introCompleted = true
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
        loginState = LoginState.Connecting(HermesOnboardingProgress.HANDSHAKING)

        scope.launch {
            val result = completeHermesPkceOnboarding(
                token = token,
                onProgress = { stage ->
                    loginState = LoginState.Connecting(stage)
                },
            )
            when (result) {
                is HermesConnectResult.Success -> {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    loginState = LoginState.Succeeded
                    delay(SUCCESS_HOLD_MS)
                    onCompleted()
                }
                is HermesConnectResult.Failure -> {
                    hasFailedLoginAttempt = true
                    loginState = LoginState.Idle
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
        isSucceeded -> EmblemVisualState.SUCCESS
        isConnecting -> EmblemVisualState.CONNECTING
        activeError != null -> EmblemVisualState.ERROR
        isAuthorizing -> EmblemVisualState.AUTHORIZING
        verifiedToken != null -> EmblemVisualState.VERIFIED
        else -> EmblemVisualState.IDLE
    }

    val loginButtonProgress: HermesOnboardingProgress? = when (val state = loginState) {
        is LoginState.Connecting -> state.stage
        LoginState.Succeeded -> HermesOnboardingProgress.READY
        LoginState.Idle -> null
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

        // 1. 精密建筑底图
        ArchitecturalBlueprintBackground(
            isExpandedLandscape = isExpandedLandscape,
            collapseProgress = collapseProgress,
        )

        // 2. 单屏交互工作区（随坍缩末段错峰落位）
        if (contentReveal > 0.001f) {
            val formContent: @Composable () -> Unit = {
                SingleScreenOnboardingForm(
                    revealProgress = contentReveal,
                    isCompactHeight = isCompactHeight,
                    serverUrl = serverUrl,
                    onServerUrlChange = { updated ->
                        serverUrl = updated
                        activeError = null
                        val updatedNormalized = (
                            OnboardingValidator.validateServerUrl(updated) as? UrlValidationResult.Valid
                            )?.normalizedUrl
                        val currentVerified = credentialState as? CredentialState.Verified
                        if (currentVerified != null && currentVerified.token.baseUrl != updatedNormalized) {
                            credentialState = CredentialState.Idle
                        }
                    },
                    urlValidation = urlValidation,
                    urlSubmitAttempted = urlSubmitAttempted,
                    gatewayEditable = !isAuthorizing && !isLoginBusy,
                    credentialButtonMode = credentialButtonMode,
                    onAuthorizeClick = ::startInAppAuthorization,
                    onOpenInBrowserClick = if (validNormalizedUrl != null && !isAuthorizing && !isLoginBusy) {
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
                    loginEnabled = verifiedToken != null && !isAuthorizing && !isLoginBusy,
                    loginButtonProgress = loginButtonProgress,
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

        // 3. 开场几何生长与坍缩画布（无跳过按钮、无点击跳过，播完后移出组合树）
        if (!introCompleted) {
            Box(modifier = Modifier.fillMaxSize()) {
                StructuralIntroCanvas(
                    progress = progress,
                    isExpandedLandscape = isExpandedLandscape,
                    isCompactHeight = isCompactHeight,
                    targetPortraitCenter = targetPortraitCenter,
                )

                val wordmarkIn = ((progress - 0.56f) / 0.12f).coerceIn(0f, 1f)
                val wordmarkOut = 1f - ((progress - 0.72f) / 0.12f).coerceIn(0f, 1f)
                val wordmarkAlpha = wordmarkIn * wordmarkOut
                if (wordmarkAlpha > 0.01f) {
                    val wordmarkTopOffset = (min(scopeMaxWidth.value, scopeMaxHeight.value) * 0.56f)
                        .coerceIn(148f, 232f)
                        .dp
                    // 抵消 letterSpacing 尾随空白与首尾字形光学重心偏差，仅整体右移按墨迹居中
                    val wordmarkInkShiftPx = with(density) {
                        2.4.sp.toPx() * 0.5f + 2.5.dp.toPx()
                    }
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
                            modifier = Modifier.graphicsLayer {
                                translationX = wordmarkInkShiftPx
                            },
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
            }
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
    }
}

@Composable
private fun LandscapeMonumentPane(
    emblemState: EmblemVisualState,
    isCompactHeight: Boolean,
    revealProgress: Float,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val emblemAlpha = ((revealProgress - 0.22f) / 0.78f).coerceIn(0f, 1f)
    val metaAlpha = ((revealProgress - 0.35f) / 0.65f).coerceIn(0f, 1f)
    val wordmarkInkShiftPx = with(density) {
        2.0.sp.toPx() * 0.5f + 2.dp.toPx()
    }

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
    revealProgress: Float,
    isCompactHeight: Boolean,
    serverUrl: String,
    onServerUrlChange: (String) -> Unit,
    urlValidation: UrlValidationResult,
    urlSubmitAttempted: Boolean,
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
    loginButtonProgress: HermesOnboardingProgress?,
    onLoginClick: () -> Unit,
) {
    val headingAlpha = (revealProgress / 0.55f).coerceIn(0f, 1f)
    val fieldsAlpha = ((revealProgress - 0.16f) / 0.65f).coerceIn(0f, 1f)
    val actionAlpha = ((revealProgress - 0.30f) / 0.70f).coerceIn(0f, 1f)

    val trimmed = serverUrl.trim()
    val typingSchemePrefix = !urlSubmitAttempted && trimmed.isNotEmpty() && (
        "https://".startsWith(trimmed.lowercase()) ||
            "http://".startsWith(trimmed.lowercase())
        )
    val urlError = when (urlValidation) {
        is UrlValidationResult.Invalid -> !typingSchemePrefix
        UrlValidationResult.Empty -> urlSubmitAttempted
        is UrlValidationResult.Valid -> false
    }
    val urlReady = urlValidation is UrlValidationResult.Valid

    val urlSupportingText = when {
        urlError && urlValidation is UrlValidationResult.Invalid -> urlValidation.message
        urlError -> OnboardingStrings.VALIDATION_URL_EMPTY
        urlReady -> OnboardingStrings.GATEWAY_URL_READY
        else -> OnboardingStrings.GATEWAY_URL_HINT
    }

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
                    alpha = fieldsAlpha
                    translationY = (1f - fieldsAlpha) * 16f
                },
            verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 14.dp else 18.dp),
        ) {
            // 字段一：目标网关（保留左侧服务器图标）
            ArchitecturalTextField(
                value = serverUrl,
                onValueChange = onServerUrlChange,
                label = OnboardingStrings.GATEWAY_URL_LABEL,
                placeholder = OnboardingStrings.GATEWAY_URL_PLACEHOLDER,
                leadingIcon = HugeIcons.ServerStack01,
                enabled = gatewayEditable,
                isError = urlError,
                isSuccessHint = urlReady,
                supportingText = urlSupportingText,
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

            // 字段二：登录凭据按钮（保留左侧圆形头像图标）
            ArchitecturalCredentialButton(
                mode = credentialButtonMode,
                onAuthorizeClick = onAuthorizeClick,
                onCancelAuthorize = onCancelAuthorize,
                onOpenInBrowserClick = onOpenInBrowserClick,
                diagnosticPort = diagnosticPort,
                diagnosticConnectionCount = diagnosticConnectionCount,
            )

            // 错误反馈槽位（保留当前屏与输入，可随时重试；支持次要入口用系统浏览器打开）
            AnimatedVisibility(
                visible = activeError != null,
                enter = fadeIn(tween(200)) + expandVertically(tween(220)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(180)),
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

        // 登录按钮（全宽亮金色；点击后自身变为分段金色进度条 + 状态文字）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .graphicsLayer {
                    alpha = actionAlpha
                    translationY = (1f - actionAlpha) * 18f
                },
        ) {
            ArchitecturalLoginButton(
                text = loginButtonText,
                enabled = loginEnabled,
                activeProgress = loginButtonProgress,
                onClick = onLoginClick,
            )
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
