package me.rerere.rikkahub.ui.components.richtext

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.utils.escapeHtml
import me.rerere.rikkahub.utils.toCssHex
import me.rerere.ui.webview.WEB_VIEW_ASSET_URL
import me.rerere.ui.webview.WEB_VIEW_BASE_URL
import me.rerere.ui.webview.WebView
import me.rerere.ui.webview.rememberWebViewState

@Composable
fun Mermaid(
    code: String,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val darkMode = LocalDarkMode.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val maxPreviewHeightDp = (LocalWindowInfo.current.containerDpSize.height * 0.7f).coerceAtLeast(120.dp)
    val maxPreviewHeightInt = maxPreviewHeightDp.value.toInt().coerceAtLeast(120)
    var contentHeightDp by remember(code, colorScheme, darkMode) {
        mutableStateOf(120.dp.coerceAtMost(maxPreviewHeightDp))
    }

    val jsInterface = remember(code, colorScheme, darkMode, maxPreviewHeightInt) {
        MermaidInterface(
            onContentHeight = { heightCssPx ->
                val clamped = heightCssPx.coerceIn(24, maxPreviewHeightInt)
                mainHandler.post {
                    contentHeightDp = clamped.dp
                }
            }
        )
    }

    val html = remember(code, colorScheme, darkMode) {
        buildMermaidHtml(
            code = code,
            colorScheme = colorScheme,
        )
    }

    val webViewState = rememberWebViewState(
        data = html,
        baseUrl = WEB_VIEW_BASE_URL,
        mimeType = "text/html",
        encoding = "UTF-8",
        interfaces = mapOf(
            "AndroidInterface" to jsInterface
        ),
        settings = {
            builtInZoomControls = false
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }
    )

    WebView(
        state = webViewState,
        modifier = modifier
            .fillMaxWidth()
            .height(contentHeightDp.coerceAtMost(maxPreviewHeightDp)),
        onCreated = { it.setBackgroundColor(android.graphics.Color.TRANSPARENT) },
        onUpdated = { it.setBackgroundColor(android.graphics.Color.TRANSPARENT) },
    )
}

private class MermaidInterface(
    private val onContentHeight: (Int) -> Unit
) {
    @JavascriptInterface
    fun onContentHeight(heightCssPx: Int) {
        onContentHeight.invoke(heightCssPx)
    }
}

private fun buildMermaidHtml(
    code: String,
    colorScheme: ColorScheme,
): String {
    val primaryColor = colorScheme.primaryContainer.toCssHex()
    val secondaryColor = colorScheme.secondaryContainer.toCssHex()
    val tertiaryColor = colorScheme.tertiaryContainer.toCssHex()
    val background = colorScheme.background.toCssHex()
    val surface = colorScheme.surface.toCssHex()
    val onPrimary = colorScheme.onPrimaryContainer.toCssHex()
    val onSecondary = colorScheme.onSecondaryContainer.toCssHex()
    val onTertiary = colorScheme.onTertiaryContainer.toCssHex()
    val onBackground = colorScheme.onBackground.toCssHex()
    val errorColor = colorScheme.error.toCssHex()
    val onErrorColor = colorScheme.onError.toCssHex()

    return """
        <!DOCTYPE html>
        <html>
        <head>
            <meta charset="UTF-8">
            <meta name="viewport" content="width=device-width, initial-scale=1.0">
            <script src="${WEB_VIEW_ASSET_URL}/html/mermaid.min.js"></script>
            <style>
                html, body {
                    margin: 0;
                    padding: 0;
                    background: transparent;
                    overflow: hidden;
                }
                .mermaid {
                    width: 100%;
                    margin: 0;
                    padding: 0;
                }
                .mermaid svg {
                    display: block;
                    width: 100%;
                    height: auto !important;
                    max-width: 100%;
                    background: transparent !important;
                }
            </style>
        </head>
        <body>
            <pre class="mermaid">
                ${code.escapeHtml()}
            </pre>
            <script>
              (function() {
                var lastHeight = 0;
                function reportHeight() {
                  var svg = document.querySelector('.mermaid svg');
                  var el = svg || document.querySelector('.mermaid') || document.body;
                  if (!el) return;
                  var h = Math.ceil(el.getBoundingClientRect().height);
                  if (h > 0 && Math.abs(h - lastHeight) >= 2) {
                    lastHeight = h;
                    if (window.AndroidInterface) window.AndroidInterface.onContentHeight(h);
                  }
                }
                mermaid.initialize({
                      startOnLoad: true,
                      theme: 'base',
                      themeVariables: {
                          primaryColor: '${primaryColor}',
                          primaryTextColor: '${onPrimary}',
                          primaryBorderColor: '${primaryColor}',

                          secondaryColor: '${secondaryColor}',
                          secondaryTextColor: '${onSecondary}',
                          secondaryBorderColor: '${secondaryColor}',

                          tertiaryColor: '${tertiaryColor}',
                          tertiaryTextColor: '${onTertiary}',
                          tertiaryBorderColor: '${tertiaryColor}',

                          background: '${background}',
                          mainBkg: '${primaryColor}',
                          secondBkg: '${secondaryColor}',

                          lineColor: '${onBackground}',
                          textColor: '${onBackground}',

                          nodeBkg: '${surface}',
                          nodeBorder: '${primaryColor}',
                          clusterBkg: '${surface}',
                          clusterBorder: '${primaryColor}',

                          actorBorder: '${primaryColor}',
                          actorBkg: '${surface}',
                          actorTextColor: '${onBackground}',
                          actorLineColor: '${primaryColor}',

                          taskBorderColor: '${primaryColor}',
                          taskBkgColor: '${primaryColor}',
                          taskTextLightColor: '${onPrimary}',
                          taskTextDarkColor: '${onBackground}',

                          labelColor: '${onBackground}',
                          errorBkgColor: '${errorColor}',
                          errorTextColor: '${onErrorColor}'
                      }
                });
                if (typeof ResizeObserver !== 'undefined') {
                  var ro = new ResizeObserver(reportHeight);
                  ro.observe(document.body);
                }
                if (typeof MutationObserver !== 'undefined') {
                  var mo = new MutationObserver(reportHeight);
                  mo.observe(document.body, { childList: true, subtree: true, attributes: true });
                }
                window.addEventListener('load', function() {
                  reportHeight();
                  setTimeout(reportHeight, 150);
                });
              })();
            </script>
        </body>
        </html>
    """.trimIndent()
}
