package me.rerere.rikkahub.data.hermes.auth

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal sealed interface WebViewNavigationDecision {
    /** 命中本机回环授权回调：拦截并不加载，提取 query 参数走统一换码流程。 */
    data class InterceptLoopbackCallback(val payload: LoopbackCallbackPayload) : WebViewNavigationDecision

    /** 属于用户填写的网关 origin：允许在 WebView 内加载。 */
    data object AllowInWebView : WebViewNavigationDecision

    /** 非网关 origin 的外部 http(s) 链接：阻止 WebView 加载，转交系统浏览器打开。 */
    data class OpenInExternalBrowser(val url: String) : WebViewNavigationDecision

    /** 非法 scheme、回环非回调路径或非主帧跨源：拦截丢弃，既不加载也不拉起外部浏览器。 */
    data object Block : WebViewNavigationDecision
}

/**
 * 应用内 WebView 授权导航安全策略与本机回环回调拦截判定。
 */
internal object HermesWebViewAuthPolicy {

    /**
     * 判定 WebView 导航目标的处置方式：
     * 1. 本机回环回调：仅当 `scheme == "http"`、`host == "127.0.0.1"`（[HermesLoopbackListener.LOOPBACK_HOST]）、
     *    `port == expectedLoopbackPort` 且主帧路径为 `/callback`（[HermesLoopbackListener.CALLBACK_PATH]）时，
     *    拦截不加载并解析 query 参数（`code`/`state`/`error`/`error_description`）；
     *    同端口非 `/callback` 路径或子帧命中回环一律 [WebViewNavigationDecision.Block]。
     * 2. 网关同源放行：仅允许与用户填写的 [gatewayBaseUrl] 具有完全一致 `(scheme, host, port)` 的 URL 在 WebView 内加载；
     *    若开发者本地调试网关本身为 `http://127.0.0.1:8000`，因端口与随机回环端口不同，不会误拦。
     * 3. 其他 `http`/`https` 外链：主帧转交系统浏览器（[WebViewNavigationDecision.OpenInExternalBrowser]），子帧直接丢弃。
     * 4. 其他 scheme（如 `file://`、`content://`、`javascript:`、`intent://`、`data:` 等）：一律丢弃。
     */
    fun evaluateNavigation(
        targetUrl: String?,
        gatewayBaseUrl: String,
        expectedLoopbackPort: Int,
        isForMainFrame: Boolean = true,
    ): WebViewNavigationDecision {
        val raw = targetUrl?.trim().orEmpty()
        if (raw.isEmpty()) return WebViewNavigationDecision.Block

        val target = raw.toHttpUrlOrNull() ?: return WebViewNavigationDecision.Block
        val gateway = gatewayBaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return WebViewNavigationDecision.Block

        if (isLoopbackCallbackTarget(target, expectedLoopbackPort)) {
            if (!isForMainFrame) {
                return WebViewNavigationDecision.Block
            }
            val normalizedPath = target.encodedPath.trimEnd('/').ifEmpty { "/" }
            if (normalizedPath == HermesLoopbackListener.CALLBACK_PATH) {
                val params = HermesLoopbackListener.parseQueryParams(target.encodedQuery.orEmpty())
                val payload = LoopbackCallbackPayload(
                    code = params["code"]?.takeIf { it.isNotBlank() },
                    state = params["state"]?.takeIf { it.isNotBlank() },
                    error = params["error"]?.takeIf { it.isNotBlank() },
                    errorDescription = params["error_description"]?.takeIf { it.isNotBlank() },
                )
                return WebViewNavigationDecision.InterceptLoopbackCallback(payload)
            }
            return WebViewNavigationDecision.Block
        }

        if (isSameOrigin(target, gateway)) {
            return WebViewNavigationDecision.AllowInWebView
        }

        return if (isForMainFrame) {
            WebViewNavigationDecision.OpenInExternalBrowser(raw)
        } else {
            WebViewNavigationDecision.Block
        }
    }

    internal fun isLoopbackCallbackTarget(url: HttpUrl, expectedLoopbackPort: Int): Boolean {
        if (!url.scheme.equals("http", ignoreCase = true)) return false
        if (!url.host.equals(HermesLoopbackListener.LOOPBACK_HOST, ignoreCase = true)) return false
        return expectedLoopbackPort > 0 && url.port == expectedLoopbackPort
    }

    internal fun isSameOrigin(a: HttpUrl, b: HttpUrl): Boolean =
        a.scheme.equals(b.scheme, ignoreCase = true) &&
            a.host.equals(b.host, ignoreCase = true) &&
            a.port == b.port
}
