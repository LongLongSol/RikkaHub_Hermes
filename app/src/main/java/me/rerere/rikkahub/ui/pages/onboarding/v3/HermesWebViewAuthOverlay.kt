package me.rerere.rikkahub.ui.pages.onboarding.v3

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AlertCircle
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Earth
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.rikkahub.data.hermes.auth.HermesPkceAuth
import me.rerere.rikkahub.data.hermes.auth.HermesPkceAuthSession
import me.rerere.rikkahub.data.hermes.auth.HermesWebViewAuthPolicy
import me.rerere.rikkahub.data.hermes.auth.LoopbackCallbackPayload
import me.rerere.rikkahub.data.hermes.auth.WebViewNavigationDecision
import me.rerere.rikkahub.ui.theme.JetbrainsMono

/**
 * 应用内 WebView 登录全屏覆层（供首次引导页与网络设置页共用）：
 * - 加载与外部浏览器完全一致的 PKCE `authorizeUrl`；
 * - 通过 [HermesWebViewAuthPolicy] 拦截回环回调 URL（不实际访问本机 127.0.0.1），
 *   仅放行用户填写的网关 origin，其余外链转交系统浏览器；
 * - 禁用原生 JS 对话框、权限/相机/文件上传及 `addJavascriptInterface`；
 * - 标题栏展示回环端口（如 `127.0.0.1:41234`）并在右侧实时展示回环连接计数；
 * - 关闭或离开组合树时停止加载、从父容器移除并 `destroy()`。
 */
@Composable
internal fun HermesWebViewAuthOverlay(
    session: HermesPkceAuthSession,
    isExchanging: Boolean,
    onCallbackIntercepted: (LoopbackCallbackPayload) -> Unit,
    onOpenInSystemBrowser: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val connectionCount by session.acceptedConnectionCount.collectAsStateWithLifecycle()

    var webViewRef by remember(session.authorizeUrl) { mutableStateOf<WebView?>(null) }
    var loadingProgress by remember(session.authorizeUrl) { mutableIntStateOf(0) }
    var isPageLoading by remember(session.authorizeUrl) { mutableStateOf(true) }
    var webLoadError by remember(session.authorizeUrl) { mutableStateOf<String?>(null) }

    val currentOnCallbackIntercepted by rememberUpdatedState(onCallbackIntercepted)
    val currentIsExchanging by rememberUpdatedState(isExchanging)
    val gatewayHostLabel = remember(session.baseUrl) {
        OnboardingValidator.formatCompactHost(session.baseUrl)
    }

    BackHandler(enabled = true) {
        val currentWebView = webViewRef
        if (!isExchanging && currentWebView != null && currentWebView.canGoBack()) {
            currentWebView.goBack()
        } else {
            onCancel()
        }
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        color = colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // 顶部标题栏：左关闭 | 中标题+回环端口小字 | 右连接计数+刷新+系统浏览器打开
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = onCancel,
                    enabled = !isExchanging,
                ) {
                    Icon(
                        imageVector = HugeIcons.Cancel01,
                        contentDescription = OnboardingStrings.WEBVIEW_AUTH_CLOSE,
                        tint = colorScheme.onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = if (gatewayHostLabel.isNotBlank()) {
                            "${OnboardingStrings.WEBVIEW_AUTH_TITLE} · $gatewayHostLabel"
                        } else {
                            OnboardingStrings.WEBVIEW_AUTH_TITLE
                        },
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = session.loopbackAddress,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetbrainsMono,
                            fontSize = 11.sp,
                        ),
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // 标题栏右侧：实时回环连接计数（方便排查外部浏览器是否打进来）
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, colorScheme.outlineVariant),
                ) {
                    Text(
                        text = "${OnboardingStrings.WEBVIEW_AUTH_CONNECTIONS_PREFIX} $connectionCount",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetbrainsMono,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = if (connectionCount > 0) colorScheme.primary else colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        maxLines = 1,
                    )
                }

                IconButton(
                    onClick = {
                        webLoadError = null
                        webViewRef?.reload()
                    },
                    enabled = !isExchanging,
                ) {
                    Icon(
                        imageVector = HugeIcons.Refresh01,
                        contentDescription = OnboardingStrings.WEBVIEW_AUTH_RELOAD,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }

                IconButton(
                    onClick = onOpenInSystemBrowser,
                    enabled = !isExchanging,
                ) {
                    Icon(
                        imageVector = HugeIcons.Earth,
                        contentDescription = OnboardingStrings.CREDENTIAL_OPEN_IN_BROWSER,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (isExchanging) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = colorScheme.primary,
                    trackColor = colorScheme.surfaceContainerHighest,
                )
            } else if (isPageLoading && loadingProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { (loadingProgress / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = colorScheme.primary,
                    trackColor = colorScheme.surfaceContainerHighest,
                )
            } else {
                HorizontalDivider(
                    thickness = 1.dp,
                    color = colorScheme.outlineVariant.copy(alpha = 0.55f),
                )
            }

            if (webLoadError != null && !isExchanging) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = colorScheme.errorContainer.copy(alpha = 0.7f),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.AlertCircle,
                            contentDescription = null,
                            tint = colorScheme.error,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = webLoadError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(
                            onClick = {
                                webLoadError = null
                                webViewRef?.reload()
                            },
                        ) {
                            Text(OnboardingStrings.WEBVIEW_AUTH_RETRY)
                        }
                        TextButton(onClick = onOpenInSystemBrowser) {
                            Text(OnboardingStrings.CREDENTIAL_OPEN_IN_BROWSER)
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                key(session.authorizeUrl) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { viewContext ->
                            createAuthWebView(
                                viewContext = viewContext,
                                session = session,
                                onProgressChanged = { progress ->
                                    loadingProgress = progress
                                },
                                onPageLoadingChanged = { loading ->
                                    isPageLoading = loading
                                    if (loading) {
                                        webLoadError = null
                                    }
                                },
                                onLoadError = { message ->
                                    if (!currentIsExchanging) {
                                        webLoadError = message
                                    }
                                },
                                onCallbackIntercepted = { payload ->
                                    currentOnCallbackIntercepted(payload)
                                },
                                onOpenExternalUrl = { externalUrl ->
                                    HermesPkceAuth.launchAuthorizationBrowser(context, externalUrl)
                                },
                            ).also { created ->
                                webViewRef = created
                            }
                        },
                        onRelease = { webView ->
                            if (webViewRef === webView) {
                                webViewRef = null
                            }
                            destroyAuthWebView(webView)
                        },
                    )
                }

                if (isExchanging) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colorScheme.background.copy(alpha = 0.82f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, colorScheme.outlineVariant),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = colorScheme.primary,
                                )
                                Text(
                                    text = OnboardingStrings.WEBVIEW_AUTH_EXCHANGING,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createAuthWebView(
    viewContext: android.content.Context,
    session: HermesPkceAuthSession,
    onProgressChanged: (Int) -> Unit,
    onPageLoadingChanged: (Boolean) -> Unit,
    onLoadError: (String) -> Unit,
    onCallbackIntercepted: (LoopbackCallbackPayload) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
): WebView = WebView(viewContext).apply {
    layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    )
    isFocusable = true
    isFocusableInTouchMode = true

    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        allowFileAccess = false
        allowContentAccess = false
        setGeolocationEnabled(false)
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    }

    CookieManager.getInstance().apply {
        setAcceptCookie(true)
        setAcceptThirdPartyCookies(this@apply, false)
    }

    // 不弹原生 JS 对话框，不支持相机/麦克风权限与文件上传，仅同步加载进度
    webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            onProgressChanged(newProgress)
        }

        override fun onJsAlert(
            view: WebView?,
            url: String?,
            message: String?,
            result: JsResult?,
        ): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsConfirm(
            view: WebView?,
            url: String?,
            message: String?,
            result: JsResult?,
        ): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsPrompt(
            view: WebView?,
            url: String?,
            message: String?,
            defaultValue: String?,
            result: JsPromptResult?,
        ): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsBeforeUnload(
            view: WebView?,
            url: String?,
            message: String?,
            result: JsResult?,
        ): Boolean {
            result?.cancel()
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            request?.deny()
        }
    }

    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?,
        ): Boolean {
            val targetUrl = request?.url?.toString()
            return when (
                val decision = HermesWebViewAuthPolicy.evaluateNavigation(
                    targetUrl = targetUrl,
                    gatewayBaseUrl = session.baseUrl,
                    expectedLoopbackPort = session.loopbackPort,
                    isForMainFrame = request?.isForMainFrame ?: true,
                )
            ) {
                is WebViewNavigationDecision.InterceptLoopbackCallback -> {
                    view?.stopLoading()
                    onCallbackIntercepted(decision.payload)
                    true
                }
                WebViewNavigationDecision.AllowInWebView -> false
                is WebViewNavigationDecision.OpenInExternalBrowser -> {
                    onOpenExternalUrl(decision.url)
                    true
                }
                WebViewNavigationDecision.Block -> true
            }
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            val decision = HermesWebViewAuthPolicy.evaluateNavigation(
                targetUrl = url,
                gatewayBaseUrl = session.baseUrl,
                expectedLoopbackPort = session.loopbackPort,
                isForMainFrame = true,
            )
            if (decision is WebViewNavigationDecision.InterceptLoopbackCallback) {
                view?.stopLoading()
                onCallbackIntercepted(decision.payload)
                return
            }
            onPageLoadingChanged(true)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            onPageLoadingChanged(false)
            onProgressChanged(100)
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?,
        ) {
            if (request?.isForMainFrame != true) return
            val decision = HermesWebViewAuthPolicy.evaluateNavigation(
                targetUrl = request.url?.toString(),
                gatewayBaseUrl = session.baseUrl,
                expectedLoopbackPort = session.loopbackPort,
                isForMainFrame = true,
            )
            if (decision is WebViewNavigationDecision.InterceptLoopbackCallback) return
            onPageLoadingChanged(false)
            val desc = error?.description?.toString()?.takeIf { it.isNotBlank() }
            onLoadError(desc ?: "页面加载失败（错误码 ${error?.errorCode ?: -1}）")
        }

        override fun onReceivedSslError(
            view: WebView?,
            handler: SslErrorHandler?,
            error: SslError?,
        ) {
            handler?.cancel()
            onPageLoadingChanged(false)
            onLoadError("HTTPS 证书校验失败，请检查服务端证书配置或改用系统浏览器打开")
        }
    }

    loadUrl(session.authorizeUrl)
}

private fun destroyAuthWebView(webView: WebView) {
    webView.stopLoading()
    webView.webViewClient = WebViewClient()
    webView.webChromeClient = null
    webView.clearHistory()
    (webView.parent as? ViewGroup)?.removeView(webView)
    webView.removeAllViews()
    webView.destroy()
}
