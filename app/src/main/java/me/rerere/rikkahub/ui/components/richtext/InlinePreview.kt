package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * An inline preview: a box with a height, holding the WebView while it is composed.
 *
 * There is deliberately no runtime attach/detach here. An earlier version switched the WebView
 * subtree on and off from `onVisibilityChanged` — a callback that runs during placement — and that
 * could remove the subtree after the parent had already built its placement list, crashing with
 * `LayoutNode should be attached to an owner`. LazyColumn owns the lifecycle instead: an item that
 * scrolls far away is disposed along with its WebView, and the WebView itself releases its renderer
 * outside the composition.
 */
@Composable
internal fun InlinePreview(
    measuredHeight: Dp?,
    modifier: Modifier = Modifier,
    timeoutMillis: Long? = null,
    initialHeight: Dp = 120.dp,
    content: @Composable (Modifier) -> Unit,
) {
    // The document owns the size: whatever the bridge last measured is the height, so a quiz that
    // reveals its answer grows the preview and pushes the rest of the message down; hiding the
    // answer gives that space back.
    val height = previewHeightPolicy(measuredHeight, initialHeight)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clipToBounds(),
    ) {
        FadingInlinePreview(isMeasured = measuredHeight != null, timeoutMillis = timeoutMillis) { fadeModifier ->
            content(Modifier.matchParentSize().then(fadeModifier))
        }
    }
}

@Composable
private fun FadingInlinePreview(
    isMeasured: Boolean,
    timeoutMillis: Long?,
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
    val previewAlpha = animateFloatAsState(
        if (ready) 1f else 0f,
        tween(260, easing = LinearOutSlowInEasing),
        label = "Inline preview",
    )
    // One modifier chain for the whole lifetime of the preview. Swapping a layer in and out while
    // the list scrolls replaces layout nodes in the middle of the measure pass, and reading the
    // alpha at draw time keeps the fade free of recomposition.
    content(Modifier.graphicsLayer { alpha = previewAlpha.value })
}