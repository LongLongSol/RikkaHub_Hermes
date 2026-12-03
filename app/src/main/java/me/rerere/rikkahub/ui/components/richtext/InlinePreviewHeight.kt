package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Height of an inline preview: exactly what the document measured.
 *
 * The preview is not a capped window and has no expand step — the WebView reports its content
 * height through the bridge whenever the document resizes (a quiz revealing its answer, a map
 * zooming out), and the chat simply gives the preview that height, pushing the rest of the message
 * down and pulling it back when the document shrinks again.
 */
internal fun previewHeightPolicy(
    measuredHeightDp: Dp?,
    initialHeightDp: Dp = 120.dp,
): Dp {
    val naturalHeight = measuredHeightDp?.takeIf { it.value.isFinite() } ?: initialHeightDp
    return naturalHeight.coerceAtLeast(120.dp)
}