package me.rerere.ui.webview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

private const val TAG = "WebView"
private val mainHandler = Handler(Looper.getMainLooper())
private val releasedWebViewClient = object : WebViewClient() {
    // A shared renderer can exit while this view is waiting for deferred destruction.
    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
        (view as? ComposeWebView)?.release(rendererGone = true)
        return true
    }
}

private fun WebView?.isInactive(state: WebViewState): Boolean =
    (this as? ComposeWebView)?.let { it.isReleased || it.boundState !== state } ?: true

private class MyWebChromeClient(
    private val state: WebViewState,
    private val webView: WebView,
) : WebChromeClient() {
    override fun onProgressChanged(view: WebView?, newProgress: Int) {
        if (view.isInactive(state)) return
        state.loadingProgress = newProgress / 100f
    }

    override fun onReceivedTitle(view: WebView?, title: String?) {
        if (view.isInactive(state)) return
        super.onReceivedTitle(view, title)
        state.pageTitle = title
    }

    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
        if (webView.isInactive(state)) return false
        state.pushConsoleMessage(consoleMessage)
        if (consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR || consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.WARNING) {
            Log.e(
                TAG,
                "onConsoleMessage:  ${consoleMessage.message()}  ${consoleMessage.lineNumber()}  ${consoleMessage.sourceId()}"
            )
        }
        return super.onConsoleMessage(consoleMessage)
    }
}

private class MyWebViewClient(private val state: WebViewState) : WebViewClient() {
    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
        Log.w(TAG, "WebView renderer exited (crashed=${detail?.didCrash()})")
        (view as? ComposeWebView)?.release(rendererGone = true)
        return true
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        if (view.isInactive(state)) return null
        return WebViewLocalAssets.intercept(view.context.applicationContext, request.url)
            ?: super.shouldInterceptRequest(view, request)
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        if (view.isInactive(state)) return
        super.onPageStarted(view, url, favicon)
        state.isPageFinished = false
        state.isLoading = true
        state.currentUrl = url // Update current URL
    }

    override fun onReceivedError(view: WebView?, request: WebResourceRequest, error: WebResourceError) {
        if (view.isInactive(state)) return
        if (request.isForMainFrame) {
            state.isLoading = false
            state.loadingProgress = 0f
        }
        super.onReceivedError(view, request, error)
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        if (view.isInactive(state)) return
        super.onPageFinished(view, url)
        state.isLoading = false
        state.loadingProgress = 0f // Reset progress when finished
        state.pageTitle = view?.title // Update title
        state.canGoBack = view?.canGoBack() == true
        state.canGoForward = view?.canGoForward() == true
        state.isPageFinished = true
    }
}

private class WebViewHost(
    context: Context,
    child: ComposeWebView,
    viewport: WebViewViewport?,
) : FrameLayout(context) {
    val webView: ComposeWebView?
        get() = when (val content = getChildAt(0)) {
            is ViewportSoftwareLayer -> content.webView as? ComposeWebView
            else -> content as? ComposeWebView
        }

    init {
        // Inline previews request software rendering in onCreated on Android 12 and 12L.
        val content = if (viewport != null && child.layerType == View.LAYER_TYPE_SOFTWARE) {
            ViewportSoftwareLayer(context, child, viewport::clip).also { viewport.layer = it }
        } else {
            child
        }
        addView(content, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }
}

private class ComposeWebView(context: Context) : ViewportSoftwareLayer.ContentView(context) {
    @Volatile
    var isReleased: Boolean = false
        private set

    @Volatile
    var boundState: WebViewState? = null
    var loadedContent: WebContent? = null
    var registeredInterfaces: Map<String, Any> = emptyMap()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        !isReleased && super.dispatchTouchEvent(event)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (isReleased) {
            setMeasuredDimension(0, 0)
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (!isReleased) super.onLayout(changed, left, top, right, bottom)
    }

    override fun onDraw(canvas: Canvas) {
        if (!isReleased) super.onDraw(canvas)
    }

    override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
        if (!isReleased) super.evaluateJavascript(script, resultCallback)
    }

    fun detachState() {
        boundState?.let { state ->
            if (state.webView === this) {
                state.webView = null
                state.isPageFinished = false
            }
        }
        boundState = null
    }

    fun release(rendererGone: Boolean = false) {
        if (isReleased) return
        isReleased = true
        try {
            (parent as? ViewportSoftwareLayer)?.clearViewport()
            visibility = View.GONE
            isFocusable = false
            clearFocus()
            setOnTouchListener(null)

            if (!rendererGone) {
                webViewClient = releasedWebViewClient
                stopLoading()
                onPause()
                registeredInterfaces.keys.forEach(::removeJavascriptInterface)
                webChromeClient = null
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "WebView cleanup failed before removal", error)
        } finally {
            // Always queue destruction once, even if WebView cleanup fails.
            scheduleDestruction()
            registeredInterfaces = emptyMap()
            boundState?.takeIf { it.webView === this }?.let { state ->
                state.isLoading = false
                state.loadingProgress = 0f
            }
            detachState()
            loadedContent = null
            tag = null
        }
    }

    private fun scheduleDestruction() {
        // Remove only our child, outside the current Compose layout or WebView callback.
        mainHandler.post {
            when (val host = parent) {
                is ViewportSoftwareLayer -> host.removeView(this)
                is WebViewHost -> host.removeView(this)
            }
            Choreographer.getInstance().postFrameCallback {
                // The frame callback runs before traversal. Post back after the frame.
                mainHandler.post {
                    if (parent == null && !isAttachedToWindow) destroy()
                }
            }
        }
    }
}

@Composable
fun WebView(
    state: WebViewState,
    modifier: Modifier = Modifier,
    onCreated: (WebView) -> Unit = {},
    onUpdated: (WebView) -> Unit = {},
) = WebView(state, modifier, onCreated, showLoadingIndicator = true, onUpdated = onUpdated)

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun WebView(
    state: WebViewState,
    modifier: Modifier = Modifier,
    onCreated: (WebView) -> Unit = {},
    showLoadingIndicator: Boolean = true,
    onUpdated: (WebView) -> Unit = {},
) {
    val viewport = if (Build.VERSION.SDK_INT in Build.VERSION_CODES.S..Build.VERSION_CODES.S_V2) {
        remember { WebViewViewport() }
    } else {
        null
    }
    Box(modifier = modifier) {
        AndroidView(
            factory = { context ->
                val webView = ComposeWebView(context)
                try {
                    webView.webViewClient = releasedWebViewClient
                    onCreated(webView)
                    WebViewHost(context, webView, viewport).apply {
                        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                    }
                } catch (error: RuntimeException) {
                    viewport?.layer = null
                    webView.release()
                    throw error
                }
            },
            modifier = Modifier.fillMaxWidth().then(viewport?.modifier ?: Modifier),
            onRelease = {
                viewport?.layer = null
                it.webView?.release()
            },
            update = { host ->
                val webView = host.webView ?: return@AndroidView
                if (webView.isReleased) return@AndroidView
                if (webView.boundState !== state) {
                    val previousState = webView.boundState
                    webView.detachState()
                    webView.boundState = state
                    state.webView = webView
                    webView.webChromeClient = MyWebChromeClient(state, webView)
                    webView.webViewClient = MyWebViewClient(state)
                    if (previousState == null || previousState.settings !== state.settings) {
                        webView.settings.allowContentAccess = true
                        webView.settings.domStorageEnabled = true
                        webView.settings.apply(state.settings)
                    }
                }

                val interfaces = state.interfaces
                if (webView.registeredInterfaces !== interfaces) {
                    for ((name, instance) in webView.registeredInterfaces) {
                        if (interfaces[name] !== instance) webView.removeJavascriptInterface(name)
                    }
                    for ((name, instance) in interfaces) {
                        if (webView.registeredInterfaces[name] !== instance) webView.addJavascriptInterface(instance, name)
                    }
                    webView.registeredInterfaces = interfaces
                }

                val javaScriptEnabled = state.javaScriptEnabled
                if (webView.settings.javaScriptEnabled != javaScriptEnabled) {
                    webView.settings.javaScriptEnabled = javaScriptEnabled
                }

                val content = state.content
                val forceReload = state.forceReload
                when (content) {
                    is WebContent.Url -> {
                        if (content.url.isNotEmpty() && (content != webView.loadedContent || forceReload)) {
                            state.isPageFinished = false
                            webView.loadUrl(content.url, content.additionalHttpHeaders)
                            webView.loadedContent = content
                            state.forceReload = false
                        }
                    }

                    is WebContent.Data -> {
                        if (content != webView.loadedContent || forceReload) {
                            state.isPageFinished = false
                            webView.loadDataWithBaseURL(
                                content.baseUrl,
                                content.data,
                                content.mimeType,
                                content.encoding,
                                content.historyUrl
                            )
                            webView.loadedContent = content
                            state.forceReload = false
                        }
                        state.lastLoadedData = content
                    }

                    WebContent.NavigatorOnly -> Unit
                }
                onUpdated(webView)
            }
        )

        if (showLoadingIndicator && state.isLoading) {
            LinearProgressIndicator(
                progress = { state.loadingProgress },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

// --- State and Content Definition ---
sealed class WebContent {
    data class Url(
        val url: String,
        val additionalHttpHeaders: Map<String, String> = emptyMap(),
        val clearHistory: Boolean = false
    ) : WebContent()

    data class Data(
        val data: String,
        val baseUrl: String? = null,
        val encoding: String = "utf-8",
        val mimeType: String? = null,
        val historyUrl: String? = null
    ) : WebContent()

    data object NavigatorOnly : WebContent()
}

@Stable // Mark as Stable for better Compose performance
class WebViewState(
    initialContent: WebContent = WebContent.NavigatorOnly,
    val interfaces: Map<String, Any> = emptyMap(),
    val settings: WebSettings.() -> Unit = {}
) {
    // --- Content State ---
    var content: WebContent by mutableStateOf(initialContent)
    internal var forceReload: Boolean by mutableStateOf(false) // Internal state to force URL reload if needed
    internal var lastLoadedData: WebContent.Data? = null

    // --- Loading State ---
    var isLoading: Boolean by mutableStateOf(false)
        internal set // Only WebViewClients should modify this
    var isPageFinished: Boolean by mutableStateOf(false)
        internal set
    var loadingProgress: Float by mutableFloatStateOf(0f)
        internal set

    // --- Page Information ---
    var pageTitle: String? by mutableStateOf(null)
        internal set
    var currentUrl: String? by mutableStateOf(null)
        internal set

    // --- Navigation State ---
    var canGoBack: Boolean by mutableStateOf(false)
        internal set
    var canGoForward: Boolean by mutableStateOf(false)
        internal set

    // --- Console Message ---
    var consoleMessages: List<ConsoleMessage> by mutableStateOf(emptyList())
        internal set

    // --- Settings ---
    var javaScriptEnabled: Boolean by mutableStateOf(true) // Example setting

    // --- WebView Instance ---
    // Hold the WebView instance internally to perform actions.
    // Be cautious with this reference, ensure it doesn't leak context.
    var webView: WebView? by mutableStateOf(null)
        internal set

    // --- Public Actions ---

    fun evaluateJavascript(script: String) {
        webView?.evaluateJavascript(script, null)
    }

    fun loadUrl(
        url: String,
        additionalHttpHeaders: Map<String, String> = emptyMap()
    ) {
        // Determine if reload is needed: same URL or explicit force flag set elsewhere
        forceReload =
            (content is WebContent.Url && (content as WebContent.Url).url == url) || forceReload
        content = WebContent.Url(url, additionalHttpHeaders)
    }

    fun loadData(
        data: String,
        baseUrl: String? = null,
        encoding: String = "utf-8",
        mimeType: String? = null,
        historyUrl: String? = null
    ) {
        content = WebContent.Data(data, baseUrl, encoding, mimeType, historyUrl)
    }

    // --- Navigation Methods ---
    fun goBack() {
        webView?.goBack()
    }

    fun goForward() {
        webView?.goForward()
    }

    fun reload() {
        val view = webView
        if (content is WebContent.Data || view == null) {
            forceReload = true
        } else {
            view.reload()
        }
    }

    fun stopLoading() {
        webView?.stopLoading()
    }

    fun clearHistory() {
        webView?.clearHistory()
    }

    fun pushConsoleMessage(message: ConsoleMessage) {
        consoleMessages = consoleMessages + message
        if (consoleMessages.size > 64) { // Limit to 64 messages
            consoleMessages = consoleMessages.takeLast(64)
        }
    }
}

@Composable
fun rememberWebViewState(
    url: String = "about:blank",
    additionalHttpHeaders: Map<String, String> = emptyMap(),
    interfaces: Map<String, Any> = emptyMap(),
    settings: WebSettings.() -> Unit = {},
) = remember(url, additionalHttpHeaders, interfaces) {
    WebViewState(
        initialContent = WebContent.Url(url, additionalHttpHeaders),
        interfaces = interfaces,
        settings = settings
    )
}

@Composable
fun rememberWebViewState(
    data: String,
    baseUrl: String? = null,
    encoding: String = "utf-8",
    mimeType: String? = null,
    historyUrl: String? = null,
    interfaces: Map<String, Any> = emptyMap(),
    settings: WebSettings.() -> Unit = {},
) = remember(data, baseUrl, encoding, mimeType, historyUrl, interfaces) {
    WebViewState(
        initialContent = WebContent.Data(data, baseUrl, encoding, mimeType, historyUrl),
        interfaces = interfaces,
        settings = settings
    )
}
