package me.rerere.rikkahub.ui.components.richtext

import android.annotation.SuppressLint
import android.content.ClipData
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.JavascriptInterface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import me.rerere.bettertext.highlight.CodeHighlighter
import me.rerere.bettertext.highlight.HighlightTextColorPalette
import me.rerere.bettertext.highlight.buildHighlightText
import me.rerere.bettertext.highlight.rememberHighlightedCode
import me.rerere.bettertext.text.BetterText
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Download04
import me.rerere.hugeicons.stroke.Eye
import me.rerere.hugeicons.stroke.View
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.modifier.onClick
import me.rerere.rikkahub.ui.theme.AtomOneDarkPalette
import me.rerere.rikkahub.ui.theme.AtomOneLightPalette
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.utils.toCssHex
import me.rerere.rikkahub.utils.toDp
import me.rerere.ui.webview.WebContent
import me.rerere.ui.webview.WebView
import me.rerere.ui.webview.WebViewContentCache
import me.rerere.ui.webview.WebViewState
import org.json.JSONObject
import java.lang.ref.WeakReference
import kotlin.time.Clock
import android.graphics.Color as AndroidColor
import android.view.View as AndroidView
import android.webkit.WebView as AndroidWebView

private const val COLLAPSE_LINES = 10
private const val HTML_PREVIEW_UPDATE_INTERVAL_MS = 120L
private val PREVIEWABLE_LANGUAGES = setOf("html", "svg")

@Composable
fun HighlightCodeBlock(
    code: String,
    language: String,
    modifier: Modifier = Modifier,
    completeCodeBlock: Boolean = true,
    style: TextStyle? = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    isStreaming: Boolean = !completeCodeBlock,
) {
    val settings = LocalSettings.current.displaySetting
    val complete = isCodeBlockComplete(completeCodeBlock, isStreaming)
    val normalizedLanguage = remember(language) { language.lowercase() }
    var manualPreviewMode by remember(normalizedLanguage) { mutableStateOf<Boolean?>(null) }
    val presentation = codeBlockPresentation(
        normalizedLanguage = normalizedLanguage,
        completeCodeBlock = complete,
        autoPreviewSvg = settings.autoPreviewSvg,
        autoPreviewHtmlSvg = settings.autoPreviewHtmlSvg,
        compactPreviewBorder = settings.enableCompactPreviewBorder,
        manualPreviewMode = manualPreviewMode,
    )
    if (presentation == CodeBlockPresentation.StreamingSource) {
        val sourceModifier = if (settings.codeBlockAutoWrap) {
            modifier
        } else {
            modifier.horizontalScroll(rememberScrollState())
        }
        val source = remember(code) { AnnotatedString(code) }
        SelectableContent {
            BetterText(
                text = source,
                modifier = sourceModifier.padding(horizontal = 12.dp, vertical = 8.dp),
                style = codeTextStyle(LocalTextStyle.current.merge(style)),
            )
        }
        return
    }

    if (presentation == CodeBlockPresentation.StreamingPlaceholder) {
        return
    }

    val previewMode = presentation != CodeBlockPresentation.Source
    val targetSvg = if (previewMode && normalizedLanguage == "svg") {
        remember(code, complete) { extractProgressiveSvg(code) ?: code.takeIf { complete } }
    } else {
        null
    }
    if (presentation == CodeBlockPresentation.ProgressiveSvg && targetSvg == null) {
        return
    }

    val showCard = presentation == CodeBlockPresentation.Source || presentation == CodeBlockPresentation.CardPreview
    val cardModifier = if (showCard) {
        Modifier
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.large)
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainer)
    } else {
        Modifier
    }
    // Keep previews at the same composition slot when the fence closes and the card header appears.
    Column(modifier = modifier.then(cardModifier)) {
        if (showCard) {
            CodeBlockHeader(
                code = code,
                language = language,
                normalizedLanguage = normalizedLanguage,
                previewMode = previewMode,
                onTogglePreviewMode = { manualPreviewMode = !previewMode },
            )
        }
        when {
            targetSvg != null -> StreamingSvgPreview(targetSvg, complete)
            !previewMode -> CodeBlockSource(
                code = code,
                language = language,
                style = style,
                autoWrap = settings.codeBlockAutoWrap,
                showLineNumbers = settings.showLineNumbers,
                autoCollapse = settings.codeBlockAutoCollapse,
            )
            normalizedLanguage == "mermaid" -> Mermaid(code)
            normalizedLanguage == "html" -> ProgressiveHtmlPreview(code, complete)
        }
    }
}

@Composable
private fun CodeBlockHeader(
    code: String,
    language: String,
    normalizedLanguage: String,
    previewMode: Boolean,
    onTogglePreviewMode: () -> Unit,
) {
    val clipboardManager = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val navController = LocalNavController.current
    val context = LocalContext.current
    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        uri?.let {
            scope.launch(Dispatchers.IO) {
                try {
                    context.contentResolver.openOutputStream(it, "wt")?.use { outputStream ->
                        outputStream.write(code.toByteArray(Charsets.UTF_8))
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    fun downloadCode() {
        val extension = when (normalizedLanguage) {
            "kotlin" -> "kt"
            "java" -> "java"
            "python" -> "py"
            "javascript" -> "js"
            "typescript" -> "ts"
            "cpp", "c++" -> "cpp"
            "c" -> "c"
            "html" -> "html"
            "css" -> "css"
            "xml" -> "xml"
            "json" -> "json"
            "yaml", "yml" -> "yml"
            "markdown", "md" -> "md"
            "sql" -> "sql"
            "sh", "bash" -> "sh"
            "svg" -> "svg"
            else -> "txt"
        }
        val timestamp = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
        createDocumentLauncher.launch("code_$timestamp.$extension")
    }

    val themeBackground = MaterialTheme.colorScheme.background
    fun openFullscreenPreview() {
        val content = buildFullscreenCodePreviewHtml(
            code = code,
            language = normalizedLanguage,
            background = themeBackground.toCssHex(),
        )
        val contentId = WebViewContentCache.store(context.cacheDir, content)
        navController.navigate(Screen.WebView(contentId = contentId))
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        HighlightCodeActions(
            language = language,
            scope = scope,
            clipboardManager = clipboardManager,
            code = code,
            onDownload = ::downloadCode,
            onFullscreen = ::openFullscreenPreview,
            previewMode = previewMode,
            canInlinePreview = normalizedLanguage in PREVIEWABLE_LANGUAGES,
            onTogglePreviewMode = onTogglePreviewMode,
        )
    }
}

@Composable
private fun CodeBlockSource(
    code: String,
    language: String,
    style: TextStyle?,
    autoWrap: Boolean,
    showLineNumbers: Boolean,
    autoCollapse: Boolean,
) {
    val colorPalette = if (LocalDarkMode.current) AtomOneDarkPalette else AtomOneLightPalette
    val scrollState = rememberScrollState()
    var isExpanded by remember(autoCollapse) { mutableStateOf(!autoCollapse) }
    val textStyle = LocalTextStyle.current.merge(style)
    val leadingLines = remember(code, autoCollapse) {
        if (autoCollapse) code.lineSequence().take(COLLAPSE_LINES + 1).toList() else emptyList()
    }
    val canCollapse = leadingLines.size > COLLAPSE_LINES
    val displayCode = if (!isExpanded && canCollapse) {
        remember(leadingLines) { leadingLines.take(COLLAPSE_LINES).joinToString("\n") }
    } else {
        code
    }
    val displayLines = remember(displayCode, showLineNumbers) {
        if (showLineNumbers) displayCode.lines() else emptyList()
    }

    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        if (showLineNumbers && autoWrap) {
            CodeBlockWithLineNumbersWrapped(
                displayLines = displayLines,
                language = language,
                textStyle = textStyle,
                colorPalette = colorPalette,
            )
        } else {
            CodeBlockDefault(
                displayCode = displayCode,
                displayLines = displayLines,
                language = language,
                textStyle = textStyle,
                colorPalette = colorPalette,
                autoWrap = autoWrap,
                showLineNumbers = showLineNumbers,
                scrollState = scrollState,
            )
        }
        Spacer(Modifier.height(4.dp))
        if (canCollapse) {
            Box(
                modifier = Modifier
                    .onClick { isExpanded = !isExpanded }
                    .fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (isExpanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.size(textStyle.fontSize.toDp()),
                    )
                    Text(
                        text = stringResource(
                            if (isExpanded) R.string.code_block_collapse else R.string.code_block_expand
                        ),
                        fontSize = textStyle.fontSize,
                        lineHeight = textStyle.lineHeight,
                    )
                }
            }
        }
    }
}

@Composable
private fun CodeBlockWithLineNumbersWrapped(
    displayLines: List<String>,
    language: String,
    textStyle: TextStyle,
    colorPalette: HighlightTextColorPalette,
) {
    val lineNumberWidth = remember(displayLines.size) {
        displayLines.size.toString().length
    }
    val codeStyle = codeTextStyle(textStyle)
    // 行号用普通的 Text，不参与选择；每行代码是一个 BetterText，选中多行时以换行连接
    SelectableContent {
        Column {
            displayLines.forEachIndexed { index, line ->
                Row(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = (index + 1).toString().padStart(lineNumberWidth, ' '),
                        fontSize = textStyle.fontSize,
                        lineHeight = textStyle.lineHeight,
                        fontFamily = JetbrainsMono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        softWrap = false,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    BetterText(
                        text = rememberHighlightedCode(line, language, colorPalette),
                        style = codeStyle,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun CodeBlockDefault(
    displayCode: String,
    displayLines: List<String>,
    language: String,
    textStyle: TextStyle,
    colorPalette: HighlightTextColorPalette,
    autoWrap: Boolean,
    showLineNumbers: Boolean,
    scrollState: ScrollState,
) {
    Row(
        modifier = Modifier.then(
            if (autoWrap) {
                Modifier
            } else {
                Modifier.horizontalScroll(scrollState)
            }
        )
    ) {
        // 行号列
        if (showLineNumbers) {
            val lineNumberWidth = remember(displayLines.size) {
                displayLines.size.toString().length
            }
            Column(
                modifier = Modifier.padding(end = 8.dp)
            ) {
                displayLines.forEachIndexed { index, _ ->
                    Text(
                        text = (index + 1).toString().padStart(lineNumberWidth, ' '),
                        fontSize = textStyle.fontSize,
                        lineHeight = textStyle.lineHeight,
                        fontFamily = JetbrainsMono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        softWrap = false,
                    )
                }
            }
        }

        // 代码列：在横向滚动里宽度不受限，不会折行；自动换行时按可用宽度折行
        SelectableContent {
            BetterText(
                text = rememberHighlightedCode(displayCode, language, colorPalette),
                modifier = Modifier.animateContentSize(),
                style = codeTextStyle(textStyle),
            )
        }
    }
}

/** 代码的文字样式：等宽字体、关掉连字；没有颜色时用 `LocalContentColor`，和 `Text` 一样 */
@Composable
private fun codeTextStyle(textStyle: TextStyle): TextStyle = textStyle.merge(
    TextStyle(
        color = textStyle.color.takeOrElse { LocalContentColor.current },
        fontFamily = JetbrainsMono,
        fontFeatureSettings = "'calt' 0, 'liga' 0, 'clig' 0",
    )
)

@Composable
private fun HighlightCodeActions(
    language: String,
    scope: CoroutineScope,
    clipboardManager: Clipboard,
    code: String,
    onDownload: () -> Unit,
    onFullscreen: () -> Unit,
    previewMode: Boolean,
    canInlinePreview: Boolean,
    onTogglePreviewMode: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = language,
            fontSize = 12.sp,
            lineHeight = 12.sp,
            fontFamily = JetbrainsMono,
            color = MaterialTheme.colorScheme.onSurfaceVariant
                .copy(alpha = 0.5f),
        )
        Spacer(Modifier.weight(1f))
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val iconSize = 16.dp
            val iconTint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)

            Icon(
                imageVector = HugeIcons.Download04,
                contentDescription = stringResource(id = R.string.chat_page_save),
                tint = iconTint,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .onClick { onDownload() }
                    .padding(4.dp)
                    .size(iconSize)
            )

            Icon(
                imageVector = HugeIcons.Copy01,
                contentDescription = stringResource(id = R.string.code_block_copy),
                tint = iconTint,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .onClick {
                        scope.launch {
                            clipboardManager.setClipEntry(ClipEntry(ClipData.newPlainText("code", code)))
                        }
                    }
                    .padding(4.dp)
                    .size(iconSize)
            )

            if (canInlinePreview) {
                Icon(
                    imageVector = if (previewMode) HugeIcons.Code else HugeIcons.View,
                    contentDescription = stringResource(
                        if (previewMode) R.string.code_block_view_source else R.string.code_block_preview
                    ),
                    tint = iconTint,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .onClick {
                            onTogglePreviewMode()
                        }
                        .padding(4.dp)
                        .size(iconSize)
                )

                Icon(
                    imageVector = HugeIcons.Eye,
                    contentDescription = stringResource(R.string.code_block_fullscreen_preview),
                    tint = iconTint,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .onClick { onFullscreen() }
                        .padding(4.dp)
                        .size(iconSize)
                )
            }
        }
    }
}

@Composable
internal fun FadingInlinePreview(
    isMeasured: Boolean,
    timeoutMillis: Long? = null,
    content: @Composable (Modifier) -> Unit,
) {
    var timedOut by remember { mutableStateOf(false) }
    if (timeoutMillis != null) {
        LaunchedEffect(isMeasured, timeoutMillis) {
            if (isMeasured) return@LaunchedEffect
            delay(timeoutMillis)
            timedOut = true
        }
    }
    val ready = isMeasured || timedOut
    val previewAlpha by animateFloatAsState(
        if (ready) 1f else 0f,
        tween(260, easing = LinearOutSlowInEasing),
        label = "Inline preview",
    )
    val needsLayer by remember { derivedStateOf { previewAlpha < 0.999f } }
    val fadeModifier = if (needsLayer) Modifier.graphicsLayer { alpha = previewAlpha } else Modifier
    content(fadeModifier)
}

internal fun AndroidWebView.configureInlinePreviewRendering() {
    setBackgroundColor(AndroidColor.TRANSPARENT)
    if (Build.VERSION.SDK_INT in Build.VERSION_CODES.S..Build.VERSION_CODES.S_V2) {
        // Keep the WebView draw functor out of the chat's offscreen layers on Android 12.
        setLayerType(AndroidView.LAYER_TYPE_SOFTWARE, null)
    }
}

@Composable
private fun ProgressiveHtmlPreview(code: String, complete: Boolean) {
    val currentCode by rememberUpdatedState(code)
    val currentComplete by rememberUpdatedState(complete)
    var streamingSnapshot by remember { mutableStateOf<ProgressiveHtmlSnapshot?>(null) }
    var shellMounted by remember { mutableStateOf(false) }
    var finalSnapshot by remember { mutableStateOf<ProgressiveHtmlSnapshot?>(null) }

    LaunchedEffect(complete) {
        if (complete) {
            if (shellMounted) {
                snapshotFlow { currentCode }.collectLatest { markup ->
                    finalSnapshot = withContext(Dispatchers.Default) { completeProgressiveHtml(markup) }
                }
            }
        } else {
            var lastParsed: String? = null
            var nextUpdateAt = 0L
            snapshotFlow { currentCode }.conflate().collect {
                delay((nextUpdateAt - SystemClock.uptimeMillis()).coerceAtLeast(0))
                val markup = currentCode
                if (markup == lastParsed) return@collect
                lastParsed = markup
                val snapshot = withContext(Dispatchers.Default) { extractProgressiveHtml(markup) }
                if (snapshot != null) streamingSnapshot = snapshot
                nextUpdateAt = SystemClock.uptimeMillis() + HTML_PREVIEW_UPDATE_INTERVAL_MS
            }
        }
    }

    if (!complete && streamingSnapshot == null) return

    // Keep the shell while the final snapshot is parsed. Changing documents keeps the measured height.
    val useShell = if (complete) shellMounted && finalSnapshot?.hasScript != true else true
    val content = if (useShell) {
        SideEffect { shellMounted = true }
        remember { buildStreamingHtmlShellHtml() }
    } else {
        remember(code) { injectInlineHtmlBridge(code) }
    }
    val state = InlinePreviewWebView(content)
    LaunchedEffect(state) {
        var nextUpdateAt = 0L
        snapshotFlow {
            when {
                !state.isPageFinished -> null
                currentComplete -> finalSnapshot?.takeUnless { it.hasScript }?.let { it to true }
                else -> streamingSnapshot?.let { it to false }
            }
        }.collectLatest { update ->
            val (snapshot, finished) = update ?: return@collectLatest
            // New snapshots replace the pending update without moving its deadline.
            if (!finished) delay((nextUpdateAt - SystemClock.uptimeMillis()).coerceAtLeast(0))
            val script = withContext(Dispatchers.Default) {
                "window.__updateHtml(${JSONObject.quote(snapshot.styles)}, ${JSONObject.quote(snapshot.bodyHtml)});"
            }
            state.evaluateJavascript(script)
            nextUpdateAt = SystemClock.uptimeMillis() + HTML_PREVIEW_UPDATE_INTERVAL_MS
        }
    }
}

@Composable
private fun StreamingSvgPreview(svg: String, complete: Boolean) {
    val shell = remember { buildStreamingSvgShellHtml() }
    val aspectRatio = remember { estimateSvgAspectRatio(svg)?.takeIf { it.isFinite() && it > 0f } }
    val currentSvg by rememberUpdatedState(svg)
    val currentComplete by rememberUpdatedState(complete)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val initialHeight = if (aspectRatio != null && maxWidth > 0.dp) {
            (maxWidth / aspectRatio).coerceAtLeast(24.dp)
        } else {
            120.dp
        }
        val state = InlinePreviewWebView(shell, timeoutMillis = 400, initialHeight = initialHeight)
        LaunchedEffect(state) {
            var nextUpdateAt = 0L
            snapshotFlow {
                if (state.isPageFinished) currentSvg to currentComplete else null
            }.collectLatest { update ->
                if (update == null) {
                    nextUpdateAt = 0
                    return@collectLatest
                }
                val (markup, finished) = update
                // Keep a fixed deadline as newer snapshots replace a pending streaming update.
                if (!finished) delay((nextUpdateAt - SystemClock.uptimeMillis()).coerceAtLeast(0))
                state.evaluateJavascript("window.__updateSvg(${JSONObject.quote(markup)});")
                nextUpdateAt = SystemClock.uptimeMillis() + 100
            }
        }
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun InlinePreviewWebView(
    content: String,
    timeoutMillis: Long? = null,
    initialHeight: Dp = 120.dp,
): WebViewState {
    val maxPreviewHeightDp = (LocalWindowInfo.current.containerDpSize.height * 0.7f).coerceAtLeast(120.dp)
    var measuredHeight by remember { mutableStateOf<Int?>(null) }
    val bridge = remember {
        InlinePreviewBridge { measuredHeight = it.coerceAtLeast(24) }
    }
    DisposableEffect(bridge) {
        onDispose { bridge.dispose() }
    }
    val document = remember(content) {
        WebContent.Data(data = content, baseUrl = "https://rikkahub.local", mimeType = "text/html")
    }
    val state = remember(bridge) {
        WebViewState(
            initialContent = document,
            interfaces = mapOf("AndroidPreviewBridge" to bridge),
            settings = {
                builtInZoomControls = false
                displayZoomControls = false
                useWideViewPort = true
                loadWithOverviewMode = true
            },
        )
    }
    SideEffect { state.content = document }

    FadingInlinePreview(isMeasured = measuredHeight != null, timeoutMillis = timeoutMillis) { fadeModifier ->
        WebView(
            state = state,
            modifier = fadeModifier
                .fillMaxWidth()
                .height((measuredHeight?.dp ?: initialHeight).coerceAtMost(maxPreviewHeightDp)),
            showLoadingIndicator = false,
            onCreated = { webView ->
                webView.configureInlinePreviewRendering()
                webView.setOnTouchListener { v, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> bridge.isInteractiveTouch = false
                        MotionEvent.ACTION_MOVE -> {
                            if (bridge.isInteractiveTouch) {
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                            }
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            bridge.isInteractiveTouch = false
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    }
                    false
                }
            },
            onUpdated = bridge::attach,
        )
    }
    return state
}

private class InlinePreviewBridge(private val onContentHeight: (Int) -> Unit) {
    private val callbacks = PreviewCallbacks()
    private var webViewRef: WeakReference<android.webkit.WebView>? = null

    @Volatile
    @JvmField
    var isInteractiveTouch: Boolean = false

    fun attach(view: android.webkit.WebView) {
        if (webViewRef?.get() !== view) webViewRef = WeakReference(view)
    }

    fun dispose() {
        callbacks.dispose()
        webViewRef = null
    }

    @JavascriptInterface
    fun onContentHeight(heightCssPx: Int) {
        callbacks.post { onContentHeight.invoke(heightCssPx) }
    }

    @JavascriptInterface
    fun setInteractiveTouch(interactive: Boolean) {
        isInteractiveTouch = interactive
        if (interactive) {
            callbacks.post {
                if (isInteractiveTouch) {
                    webViewRef?.get()?.parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
        }
    }
}

internal class PreviewCallbacks {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var disposed = false

    // A JavaScript call can race with disposal on the main thread.
    @Synchronized
    fun post(callback: () -> Unit) {
        if (!disposed) mainHandler.post { callback() }
    }

    @Synchronized
    fun dispose() {
        disposed = true
        mainHandler.removeCallbacksAndMessages(null)
    }
}

private val SVG_TAG_REGEX = Regex("""<svg\b([^>]*)>""", RegexOption.IGNORE_CASE)
private val SVG_VIEWBOX_REGEX = Regex("""viewBox\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val SVG_WIDTH_REGEX = Regex("""\bwidth\s*=\s*["']\s*([0-9]+(?:\.[0-9]+)?)\s*(?:px)?\s*["']""", RegexOption.IGNORE_CASE)
private val SVG_HEIGHT_REGEX = Regex("""\bheight\s*=\s*["']\s*([0-9]+(?:\.[0-9]+)?)\s*(?:px)?\s*["']""", RegexOption.IGNORE_CASE)

private val SVG_ELEMENT_START = Regex("""</?([\p{L}_:][\p{L}\p{N}_.:-]*)(?=[\s/>])""")
private val SVG_PROGRESSIVE_CONTAINERS = setOf("svg", "g", "a", "switch")
private val SVG_GRAPHICS = setOf(
    "circle", "ellipse", "foreignObject", "image", "line", "path", "polygon", "polyline", "rect", "text", "use",
)

private class OpenSvgElement(val name: String, val parent: OpenSvgElement?) {
    val canShowChildren: Boolean = name in SVG_PROGRESSIVE_CONTAINERS && (parent == null || parent.canShowChildren)
}

internal fun extractProgressiveSvg(rawCode: String): String? {
    var cursor = 0
    var rootStart = -1
    var open: OpenSvgElement? = null
    var hasGraphic = false
    var safeEnd = -1
    var safeOpen: OpenSvgElement? = null

    while (true) {
        val start = rawCode.indexOf('<', cursor)
        if (start < 0) break
        val delimiter = when {
            rawCode.startsWith("<!--", start) -> "-->"
            rawCode.startsWith("<![CDATA[", start) -> "]]>"
            rawCode.startsWith("<?", start) -> "?>"
            else -> null
        }
        if (delimiter != null) {
            val end = rawCode.indexOf(delimiter, start + 2)
            if (end < 0) break
            cursor = end + delimiter.length
            continue
        }
        val tag = SVG_ELEMENT_START.matchAt(rawCode, start)
        if (tag == null || (open == null && tag.groupValues[1] != "svg")) {
            if (open != null) break
            cursor = start + 1
            continue
        }
        val name = tag.groupValues[1]
        val end = findMarkupTagEnd(rawCode, tag.range.last + 1)
        if (end < 0) break
        cursor = end + 1
        val closing = rawCode[start + 1] == '/'
        val selfClosing = rawCode[end - 1] == '/'
        if (open == null) {
            if (closing) continue
            if (selfClosing) return null
            rootStart = start
            open = OpenSvgElement(name, parent = null)
            continue
        }
        if (closing) {
            if (open.name != name) break
            open = open.parent ?: return if (hasGraphic) rawCode.substring(rootStart, cursor) else null
        } else if (!selfClosing) {
            open = OpenSvgElement(name, open)
            continue
        }
        // Only complete elements directly inside progressive containers can advance the cutoff.
        if (open.canShowChildren) {
            hasGraphic = hasGraphic || name in SVG_GRAPHICS
            if (hasGraphic) {
                safeEnd = cursor
                safeOpen = open
            }
        }
    }

    if (safeEnd < 0) return null
    return buildString {
        append(rawCode, rootStart, safeEnd)
        var element = safeOpen
        while (element != null) {
            append("</").append(element.name).append('>')
            element = element.parent
        }
    }
}

internal fun estimateSvgAspectRatio(code: String): Float? {
    val attrs = SVG_TAG_REGEX.find(code)?.groupValues?.getOrNull(1) ?: return null
    SVG_VIEWBOX_REGEX.find(attrs)?.groupValues?.getOrNull(1)?.let { viewBox ->
        val parts = viewBox.trim().split(Regex("""[\s,]+""")).mapNotNull { it.toFloatOrNull() }
        if (parts.size == 4 && parts[2] > 0f && parts[3] > 0f) {
            return parts[2] / parts[3]
        }
    }
    val w = SVG_WIDTH_REGEX.find(attrs)?.groupValues?.getOrNull(1)?.toFloatOrNull()
    val h = SVG_HEIGHT_REGEX.find(attrs)?.groupValues?.getOrNull(1)?.toFloatOrNull()
    if (w != null && h != null && w > 0f && h > 0f) {
        return w / h
    }
    return null
}

internal fun isCodeBlockComplete(fenceClosed: Boolean, streaming: Boolean): Boolean =
    fenceClosed || !streaming

internal enum class CodeBlockPresentation {
    StreamingSource,
    StreamingPlaceholder,
    ProgressiveSvg,
    ProgressiveHtml,
    Source,
    InlinePreview,
    CardPreview,
}

internal fun codeBlockPresentation(
    normalizedLanguage: String,
    completeCodeBlock: Boolean,
    autoPreviewSvg: Boolean,
    autoPreviewHtmlSvg: Boolean,
    compactPreviewBorder: Boolean,
    manualPreviewMode: Boolean? = null,
): CodeBlockPresentation {
    val autoPreview = if (normalizedLanguage == "html") autoPreviewHtmlSvg else autoPreviewSvg
    if (!completeCodeBlock) {
        val preview = autoPreview && manualPreviewMode != false
        return when {
            normalizedLanguage == "svg" && preview -> CodeBlockPresentation.ProgressiveSvg
            normalizedLanguage == "html" && preview -> CodeBlockPresentation.ProgressiveHtml
            normalizedLanguage == "mermaid" -> CodeBlockPresentation.StreamingPlaceholder
            else -> CodeBlockPresentation.StreamingSource
        }
    }
    val preview = normalizedLanguage == "mermaid" ||
        (normalizedLanguage in PREVIEWABLE_LANGUAGES && (manualPreviewMode ?: autoPreview))
    return when {
        !preview -> CodeBlockPresentation.Source
        compactPreviewBorder -> CodeBlockPresentation.InlinePreview
        else -> CodeBlockPresentation.CardPreview
    }
}

private const val INLINE_TOUCH_NEGOTIATION_JS = """
  function isInteractiveTarget(startNode) {
    var el = startNode;
    if (el && el.nodeType !== 1) el = el.parentElement;
    while (el && el !== document && el !== document.body && el !== document.documentElement) {
      var tag = (el.tagName || '').toUpperCase();
      if (tag === 'CANVAS' || tag === 'SELECT' || tag === 'TEXTAREA') return true;
      if (tag === 'INPUT' && (el.type || '').toLowerCase() === 'range') return true;
      var cs = window.getComputedStyle ? window.getComputedStyle(el) : null;
      if (cs) {
        var ta = (cs.touchAction || '').toLowerCase();
        if (ta && ta !== 'auto') return true;
        var cursor = (cs.cursor || '').toLowerCase();
        if (cursor === 'grab' || cursor === 'grabbing' || cursor === 'move' || /-resize$/.test(cursor)) return true;
        var ox = cs.overflowX;
        if ((ox === 'auto' || ox === 'scroll') && el.scrollWidth > el.clientWidth + 1) return true;
        var oy = cs.overflowY;
        if ((oy === 'auto' || oy === 'scroll') && el.scrollHeight > el.clientHeight + 1) return true;
      }
      el = el.parentElement;
    }
    return false;
  }
  document.addEventListener('touchstart', function(e) {
    if (isInteractiveTarget(e.target)) {
      bridge.setInteractiveTouch(true);
    }
  }, { capture: true, passive: true });
"""

internal fun buildStreamingSvgShellHtml(): String = """
    <!DOCTYPE html>
    <html>
    <head>
      <meta name="viewport" content="width=device-width, initial-scale=1">
      <style>
        html, body { margin: 0; padding: 0; background: transparent; overflow: hidden; }
        body > svg { display: block; width: 100%; height: auto !important; max-width: 100%; }
        @keyframes rikkaSvgFadeIn { from { opacity: 0; } to { opacity: 1; } }
        .rikka-svg-enter { animation: rikkaSvgFadeIn 180ms ease-out both; }
      </style>
    </head>
    <body>
    <script>
      (function() {
        const bridge = window.AndroidPreviewBridge;
        if (!bridge) return;
        const svgNamespace = 'http://www.w3.org/2000/svg';
        const enterClass = 'rikka-svg-enter';
        const graphics = new Set([${(SVG_GRAPHICS + SVG_PROGRESSIVE_CONTAINERS).joinToString { "'$it'" }}]);
        const animated = new WeakSet();
        const parser = new DOMParser();
        let svg = null;
        let lastHeight = 0;
        let measurePending = false;

        function measure() {
          measurePending = false;
          if (!svg) return;
          const height = Math.ceil(svg.getBoundingClientRect().height);
          if (height > 0 && height !== lastHeight) {
            lastHeight = height;
            bridge.onContentHeight(height);
          }
        }
        function scheduleMeasure() {
          if (measurePending) return;
          measurePending = true;
          requestAnimationFrame(measure);
        }
        const observer = typeof ResizeObserver !== 'undefined' ? new ResizeObserver(scheduleMeasure) : null;
        window.addEventListener('resize', scheduleMeasure);
        $INLINE_TOUCH_NEGOTIATION_JS

        function fadeGraphic(node) {
          if (node.namespaceURI === svgNamespace && graphics.has(node.localName) && !node.classList.contains(enterClass)) {
            animated.add(node);
            node.classList.add(enterClass);
            node.addEventListener('animationend', function finish(event) {
              if (event.target !== node || event.animationName !== 'rikkaSvgFadeIn') return;
              node.removeEventListener('animationend', finish);
              animated.delete(node);
              node.classList.remove(enterClass);
            });
          }
        }

        function reconcile(current, next, fadeChildren) {
          if (current.nodeType !== 1) {
            if (current.nodeValue !== next.nodeValue) current.nodeValue = next.nodeValue;
            return;
          }
          if (animated.has(current)) next.classList.add(enterClass);
          for (const attr of Array.from(current.attributes)) {
            if (!next.hasAttributeNS(attr.namespaceURI, attr.localName)) {
              current.removeAttributeNS(attr.namespaceURI, attr.localName);
            }
          }
          for (const attr of next.attributes) {
            if (current.getAttributeNS(attr.namespaceURI, attr.localName) !== attr.value) {
              current.setAttributeNS(attr.namespaceURI, attr.name, attr.value);
            }
          }
          while (current.childNodes.length > next.childNodes.length) current.lastChild.remove();
          for (let i = 0; i < next.childNodes.length; i++) {
            const child = current.childNodes[i];
            const incoming = next.childNodes[i];
            if (child && child.nodeType === incoming.nodeType &&
                child.nodeName === incoming.nodeName && child.namespaceURI === incoming.namespaceURI) {
              reconcile(child, incoming, fadeChildren && graphics.has(child.localName));
            } else {
              const added = document.importNode(incoming, true);
              if (fadeChildren) fadeGraphic(added);
              if (child) current.replaceChild(added, child);
              else current.appendChild(added);
            }
          }
        }

        window.__updateSvg = function(markup) {
          let doc = parser.parseFromString(markup, 'image/svg+xml');
          if (doc.querySelector('parsererror') || doc.documentElement.localName !== 'svg') return;
          let next = doc.documentElement;
          if (!next.namespaceURI) {
            const serialized = new XMLSerializer().serializeToString(next);
            doc = parser.parseFromString(
              serialized.replace(/^<svg/, '<svg xmlns="' + svgNamespace + '"'),
              'image/svg+xml'
            );
            if (doc.querySelector('parsererror')) return;
            next = doc.documentElement;
          }
          if (next.namespaceURI !== svgNamespace) return;
          if (!next.hasAttribute('viewBox') && next.hasAttribute('width') && next.hasAttribute('height')) {
            const width = next.width.baseVal;
            const height = next.height.baseVal;
            if (width.unitType !== SVGLength.SVG_LENGTHTYPE_PERCENTAGE &&
                height.unitType !== SVGLength.SVG_LENGTHTYPE_PERCENTAGE &&
                width.value > 0 && height.value > 0) {
              next.setAttribute('viewBox', [0, 0, width.value, height.value].join(' '));
            }
          }
          if (svg) {
            reconcile(svg, next, true);
          } else {
            svg = document.importNode(next, true);
            for (const child of svg.children) fadeGraphic(child);
            document.body.appendChild(svg);
            if (observer) observer.observe(svg);
          }
          scheduleMeasure();
        };
      })();
    </script>
    </body>
    </html>
""".trimIndent()

internal fun buildStreamingHtmlShellHtml(): String = """
    <!DOCTYPE html>
    <html>
    <head>
      <meta charset="UTF-8">
      <meta name="viewport" content="width=device-width, initial-scale=1">
      <style>
        html, body { margin: 0; padding: 0; background: transparent; }
        body { display: flow-root; }
        @keyframes rikkaHtmlFadeIn {
          from { opacity: 0; transform: translateY(4px); }
          to { opacity: 1; transform: none; }
        }
        .rikka-html-enter { animation: rikkaHtmlFadeIn 180ms ease-out both; }
      </style>
      <style id="rikka-streaming-styles"></style>
      <script>
        document.addEventListener('DOMContentLoaded', function() {
          const bridge = window.AndroidPreviewBridge;
          if (!bridge) return;
          const root = document.getElementById('rikka-root');
          const styles = document.getElementById('rikka-streaming-styles');
          const template = document.createElement('template');
          const enterClass = 'rikka-html-enter';
          const animated = new WeakSet();
          let lastStyles = '';
          let lastBody = '';
          let lastHeight = 0;
          let measurePending = false;

          function scheduleMeasure() {
            if (measurePending) return;
            measurePending = true;
            requestAnimationFrame(function() {
              measurePending = false;
              const height = Math.ceil(root.getBoundingClientRect().height);
              if (height > 0 && Math.abs(height - lastHeight) >= 2) {
                lastHeight = height;
                bridge.onContentHeight(height);
              }
            });
          }
          if (typeof ResizeObserver !== 'undefined') {
            new ResizeObserver(scheduleMeasure).observe(root);
          }
          window.addEventListener('resize', scheduleMeasure);
          $INLINE_TOUCH_NEGOTIATION_JS

          root.addEventListener('animationend', function(event) {
            if (event.animationName === 'rikkaHtmlFadeIn' && animated.delete(event.target)) {
              event.target.classList.remove(enterClass);
            }
          });

          function reconcileChildren(parent, incoming) {
            while (parent.childNodes.length > incoming.childNodes.length) parent.lastChild.remove();
            for (let i = 0; i < incoming.childNodes.length; i++) {
              const child = parent.childNodes[i];
              const next = incoming.childNodes[i];
              if (child && child.nodeType === next.nodeType &&
                  child.nodeName === next.nodeName && child.namespaceURI === next.namespaceURI) {
                if (child.nodeType === 1) {
                  if (animated.has(child)) next.classList.add(enterClass);
                  for (const attr of Array.from(child.attributes)) {
                    if (!next.hasAttributeNS(attr.namespaceURI, attr.localName)) {
                      child.removeAttributeNS(attr.namespaceURI, attr.localName);
                    }
                  }
                  for (const attr of next.attributes) {
                    if (child.getAttributeNS(attr.namespaceURI, attr.localName) !== attr.value) {
                      child.setAttributeNS(attr.namespaceURI, attr.name, attr.value);
                    }
                  }
                  reconcileChildren(child, next);
                } else if (child.nodeValue !== next.nodeValue) {
                  child.nodeValue = next.nodeValue;
                }
              } else {
                const added = document.importNode(next, true);
                if (added.nodeType === 1) {
                  animated.add(added);
                  added.classList.add(enterClass);
                }
                if (child) parent.replaceChild(added, child);
                else parent.appendChild(added);
              }
            }
          }

          window.__updateHtml = function(stylesCss, bodyHtml) {
            if (stylesCss !== lastStyles) {
              styles.textContent = stylesCss;
              lastStyles = stylesCss;
            }
            if (bodyHtml !== lastBody) {
              template.innerHTML = bodyHtml;
              reconcileChildren(root, template.content);
              template.innerHTML = '';
              lastBody = bodyHtml;
            }
            scheduleMeasure();
          };
        });
      </script>
    </head>
    <body id="rikka-root"></body>
    </html>
""".trimIndent()

private const val INLINE_HTML_BRIDGE_SCRIPT = """
<script>
(function() {
  var bridge = window.AndroidPreviewBridge;
  if (!bridge) return;
  var lastHeight = 0;
  var measurePending = false;
  function measure() {
    measurePending = false;
    var body = document.body;
    if (!body) return;
    var maxBottom = 0;
    var bodyRect = body.getBoundingClientRect();
    var children = body.children;
    for (var i = 0; i < children.length; i++) {
      var child = children[i];
      if (child.tagName === 'SCRIPT' || child.tagName === 'STYLE') continue;
      var rect = child.getBoundingClientRect();
      if (rect.height > 0) {
        var bottom = rect.bottom - bodyRect.top;
        if (bottom > maxBottom) maxBottom = bottom;
      }
    }
    var style = window.getComputedStyle(body);
    var padBottom = parseFloat(style.paddingBottom) || 0;
    var h = maxBottom > 0
      ? Math.ceil(maxBottom + padBottom)
      : Math.ceil(bodyRect.height);
    if (h > 0 && Math.abs(h - lastHeight) >= 2) {
      lastHeight = h;
      bridge.onContentHeight(h);
    }
  }
  function scheduleMeasure() {
    if (measurePending) return;
    measurePending = true;
    requestAnimationFrame(measure);
  }
$INLINE_TOUCH_NEGOTIATION_JS
  window.addEventListener('DOMContentLoaded', scheduleMeasure);
  window.addEventListener('load', function() {
    scheduleMeasure();
    setTimeout(scheduleMeasure, 120);
  });
  if (typeof ResizeObserver !== 'undefined') {
    var ro = new ResizeObserver(scheduleMeasure);
    if (document.body) {
      ro.observe(document.body);
    } else {
      window.addEventListener('DOMContentLoaded', function() {
        if (document.body) ro.observe(document.body);
      });
    }
  }
  scheduleMeasure();
})();
</script>
"""

private val VIEWPORT_META_REGEX = Regex("""<meta\b[^>]*\bname\s*=\s*["']viewport["']""", RegexOption.IGNORE_CASE)
private val HEAD_OPEN_REGEX = Regex("""<head\b[^>]*>""", RegexOption.IGNORE_CASE)
private val HTML_OPEN_REGEX = Regex("""<html\b[^>]*>""", RegexOption.IGNORE_CASE)
private val BODY_CLOSE_REGEX = Regex("""</body\s*>""", RegexOption.IGNORE_CASE)
private val HTML_CLOSE_REGEX = Regex("""</html\s*>""", RegexOption.IGNORE_CASE)

internal fun injectInlineHtmlBridge(code: String): String {
    var html = code
    if (!VIEWPORT_META_REGEX.containsMatchIn(html)) {
        val viewportMeta = """<meta name="viewport" content="width=device-width, initial-scale=1.0">"""
        val headMatch = HEAD_OPEN_REGEX.find(html)
        val htmlMatch = HTML_OPEN_REGEX.find(html)
        html = when {
            headMatch != null -> html.substring(0, headMatch.range.last + 1) + viewportMeta + html.substring(headMatch.range.last + 1)
            htmlMatch != null -> html.substring(0, htmlMatch.range.last + 1) + "<head>$viewportMeta</head>" + html.substring(htmlMatch.range.last + 1)
            else -> "$viewportMeta\n$html"
        }
    }
    val bodyClose = BODY_CLOSE_REGEX.findAll(html).lastOrNull()
    if (bodyClose != null) {
        return html.substring(0, bodyClose.range.first) + INLINE_HTML_BRIDGE_SCRIPT + html.substring(bodyClose.range.first)
    }
    val htmlClose = HTML_CLOSE_REGEX.findAll(html).lastOrNull()
    if (htmlClose != null) {
        return html.substring(0, htmlClose.range.first) + INLINE_HTML_BRIDGE_SCRIPT + html.substring(htmlClose.range.first)
    }
    return html + INLINE_HTML_BRIDGE_SCRIPT
}

internal fun buildFullscreenCodePreviewHtml(
    code: String,
    language: String,
    background: String,
): String {
    if (language != "svg") return code
    return """
        <!DOCTYPE html>
        <html>
        <head>
          <meta name="viewport" content="width=device-width, initial-scale=1">
          <style>
            html, body { background: $background; }
            body {
              margin: 0;
              display: grid;
              grid-template-columns: minmax(0, 1fr);
              place-items: center;
              min-height: 100vh;
            }
            body > svg { display: block; max-width: 100%; max-height: 100vh; }
          </style>
        </head>
        <body>
        $code
        <script>
          {
            const svg = document.querySelector("body > svg");
            if (svg && !svg.hasAttribute("viewBox") && svg.hasAttribute("width") && svg.hasAttribute("height")) {
              const width = svg.width.baseVal;
              const height = svg.height.baseVal;
              if (width.unitType !== SVGLength.SVG_LENGTHTYPE_PERCENTAGE &&
                  height.unitType !== SVGLength.SVG_LENGTHTYPE_PERCENTAGE &&
                  width.value > 0 && height.value > 0) {
                svg.setAttribute("viewBox", [0, 0, width.value, height.value].join(" "));
              }
            }
          }
        </script>
        </body>
        </html>
    """.trimIndent()
}

class HighlightCodeVisualTransformation(
    val language: String,
    val highlighter: CodeHighlighter,
    val darkMode: Boolean
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val annotatedString = try {
            val colorPalette = if (darkMode) AtomOneDarkPalette else AtomOneLightPalette
            if (text.text.isEmpty()) {
                AnnotatedString("")
            } else {
                val tokens = highlighter.highlight(text.text, language)
                buildAnnotatedString {
                    tokens.forEach { token ->
                        buildHighlightText(token, colorPalette)
                    }
                }
            }
        } catch (e: Exception) {
            AnnotatedString(text.text)
        }

        return TransformedText(
            text = annotatedString,
            offsetMapping = OffsetMapping.Identity
        )
    }
}
