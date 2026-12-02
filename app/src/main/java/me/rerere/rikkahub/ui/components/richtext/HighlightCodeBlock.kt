package me.rerere.rikkahub.ui.components.richtext

import android.annotation.SuppressLint
import android.content.ClipData
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.webkit.JavascriptInterface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
import me.rerere.ui.webview.WebView
import me.rerere.ui.webview.WebViewContentCache
import me.rerere.ui.webview.rememberWebViewState
import java.lang.ref.WeakReference
import kotlin.time.Clock

private const val COLLAPSE_LINES = 10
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
    val manualPreviewMode = if (complete) {
        remember(code, normalizedLanguage) { mutableStateOf<Boolean?>(null) }
    } else {
        null
    }
    val presentation = codeBlockPresentation(
        normalizedLanguage = normalizedLanguage,
        completeCodeBlock = complete,
        autoPreviewSvg = settings.autoPreviewSvg,
        compactPreviewBorder = settings.enableCompactPreviewBorder,
        manualPreviewMode = manualPreviewMode?.value,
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

    if (presentation == CodeBlockPresentation.InlinePreview) {
        CodeBlockPreviewContent(code, normalizedLanguage, modifier.fillMaxWidth())
        return
    }

    val canInlinePreview = normalizedLanguage in PREVIEWABLE_LANGUAGES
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
        val content = buildCodePreviewHtml(
            code = code,
            language = normalizedLanguage,
            background = themeBackground.toCssHex(),
            inline = false,
        )
        val contentId = WebViewContentCache.store(context.cacheDir, content)
        navController.navigate(Screen.WebView(contentId = contentId))
    }

    val previewMode = presentation == CodeBlockPresentation.CardPreview
    Column(
        modifier = modifier
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.large)
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainer),
    ) {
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
                canInlinePreview = canInlinePreview,
                onTogglePreviewMode = {
                    manualPreviewMode?.value = !previewMode
                },
            )
        }
        if (previewMode) {
            CodeBlockPreviewContent(code, normalizedLanguage, Modifier.fillMaxWidth())
        } else {
            CodeBlockSource(
                code = code,
                language = language,
                style = style,
                autoWrap = settings.codeBlockAutoWrap,
                showLineNumbers = settings.showLineNumbers,
                autoCollapse = settings.codeBlockAutoCollapse,
            )
        }
    }
}

@Composable
private fun CodeBlockPreviewContent(code: String, language: String, modifier: Modifier) {
    if (language == "mermaid") {
        Mermaid(code = code, modifier = modifier)
    } else {
        CodeBlockPreview(code = code, language = language, modifier = modifier)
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

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun CodeBlockPreview(
    code: String,
    language: String,
    modifier: Modifier = Modifier,
) {
    val maxPreviewHeightDp = (LocalWindowInfo.current.containerDpSize.height * 0.7f).coerceAtLeast(120.dp)
    val content = remember(code, language) {
        buildCodePreviewHtml(code = code, language = language, inline = true)
    }
    val svgAspectRatio = remember(code, language) {
        if (language == "svg") estimateSvgAspectRatio(code)?.takeIf { it.isFinite() && it > 0f } else null
    }
    var measuredHeight by remember(content) { mutableStateOf<Int?>(null) }
    val bridge = remember(content) {
        InlinePreviewBridge { measuredHeight = it.coerceAtLeast(24) }
    }
    val currentBridge by rememberUpdatedState(bridge)
    DisposableEffect(bridge) {
        onDispose { bridge.dispose() }
    }
    val state = rememberWebViewState(
        data = content,
        baseUrl = "https://rikkahub.local",
        mimeType = "text/html",
        interfaces = remember(bridge) { mapOf("AndroidPreviewBridge" to bridge) },
        settings = {
            builtInZoomControls = false
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
        },
    )

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val initialHeight = if (svgAspectRatio != null && maxWidth > 0.dp) {
            (maxWidth / svgAspectRatio).coerceAtLeast(24.dp)
        } else {
            120.dp
        }
        WebView(
            state = state,
            modifier = Modifier
                .fillMaxWidth()
                .height((measuredHeight?.dp ?: initialHeight).coerceAtMost(maxPreviewHeightDp)),
            onCreated = { webView ->
                webView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                webView.setOnTouchListener { v, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> currentBridge.isInteractiveTouch = false
                        MotionEvent.ACTION_MOVE -> {
                            if (currentBridge.isInteractiveTouch) {
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                            }
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            currentBridge.isInteractiveTouch = false
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    }
                    false
                }
            },
            onUpdated = bridge::attach,
        )
    }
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

internal fun shouldAutoPreviewCodeBlock(
    normalizedLanguage: String,
    autoPreviewSvg: Boolean,
    completeCodeBlock: Boolean,
): Boolean = normalizedLanguage in PREVIEWABLE_LANGUAGES && autoPreviewSvg && completeCodeBlock

internal enum class CodeBlockPresentation {
    StreamingSource,
    Source,
    InlinePreview,
    CardPreview,
}

internal fun codeBlockPresentation(
    normalizedLanguage: String,
    completeCodeBlock: Boolean,
    autoPreviewSvg: Boolean,
    compactPreviewBorder: Boolean,
    manualPreviewMode: Boolean? = null,
): CodeBlockPresentation {
    if (!completeCodeBlock) return CodeBlockPresentation.StreamingSource
    val preview = normalizedLanguage == "mermaid" ||
        shouldAutoPreviewCodeBlock(normalizedLanguage, manualPreviewMode ?: autoPreviewSvg, completeCodeBlock)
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

private const val INLINE_HTML_BRIDGE_SCRIPT = """
<script>
(function() {
  var bridge = window.AndroidPreviewBridge;
  if (!bridge) return;
  var lastHeight = 0;
  function measure() {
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
      : Math.ceil(body.scrollHeight || document.documentElement.scrollHeight || 0);
    if (h > 0 && Math.abs(h - lastHeight) >= 2) {
      lastHeight = h;
      bridge.onContentHeight(h);
    }
  }
$INLINE_TOUCH_NEGOTIATION_JS
  window.addEventListener('DOMContentLoaded', measure);
  window.addEventListener('load', function() {
    measure();
    setTimeout(measure, 120);
  });
  if (typeof ResizeObserver !== 'undefined') {
    var ro = new ResizeObserver(measure);
    if (document.body) {
      ro.observe(document.body);
    } else {
      window.addEventListener('DOMContentLoaded', function() {
        if (document.body) ro.observe(document.body);
      });
    }
  }
  measure();
})();
</script>
"""

private val VIEWPORT_META_REGEX = Regex("""<meta\b[^>]*\bname\s*=\s*["']viewport["']""", RegexOption.IGNORE_CASE)
private val HEAD_OPEN_REGEX = Regex("""<head\b[^>]*>""", RegexOption.IGNORE_CASE)
private val HTML_OPEN_REGEX = Regex("""<html\b[^>]*>""", RegexOption.IGNORE_CASE)
private val BODY_CLOSE_REGEX = Regex("""</body\s*>""", RegexOption.IGNORE_CASE)
private val HTML_CLOSE_REGEX = Regex("""</html\s*>""", RegexOption.IGNORE_CASE)

private fun injectInlineHtmlBridge(code: String): String {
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

internal fun buildCodePreviewHtml(
    code: String,
    language: String,
    background: String = "transparent",
    inline: Boolean = true,
): String {
    if (language != "svg") {
        return if (language == "html" && inline) injectInlineHtmlBridge(code) else code
    }

    if (!inline) {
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

    return """
        <!DOCTYPE html>
        <html>
        <head>
          <meta name="viewport" content="width=device-width, initial-scale=1">
          <style>
            html, body {
              margin: 0;
              padding: 0;
              background: $background;
              overflow: hidden;
            }
            body > svg {
              display: block;
              width: 100%;
              height: auto !important;
              max-width: 100%;
            }
          </style>
        </head>
        <body>
        $code
        <script>
          (function() {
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
            const bridge = window.AndroidPreviewBridge;
            if (!bridge) return;
            let lastHeight = 0;
            function measure() {
              const target = svg || document.body;
              if (!target) return;
              const h = Math.ceil(target.getBoundingClientRect().height || document.documentElement.scrollHeight || 0);
              if (h > 0 && Math.abs(h - lastHeight) >= 2) {
                lastHeight = h;
                bridge.onContentHeight(h);
              }
            }
            if (typeof ResizeObserver !== "undefined") {
              const ro = new ResizeObserver(measure);
              ro.observe(svg || document.body);
            }
            $INLINE_TOUCH_NEGOTIATION_JS
            window.addEventListener("load", measure);
            measure();
          })();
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
