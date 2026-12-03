package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import me.rerere.rikkahub.R

/** How long a preview stays attached after it leaves the viewport. */
private const val PREVIEW_DETACH_DELAY_MS = 600L

/**
 * Decides whether an inline preview keeps a live WebView.
 *
 * [visible] is written from the placement phase by `onVisibilityChanged`; [attached] is what the
 * composition reads. They are separate on purpose: reporting visibility must not change the
 * composition tree while a layout pass is running. Adding or removing the WebView subtree from
 * inside placement detaches layout nodes that are still being measured and placed, which fails with
 * `LayoutNode should be attached to an owner`.
 */
internal class InlinePreviewViewportState {
    internal val visible = mutableStateOf(false)

    // Starts attached so a preview never ends up blank if a visibility report is missed; the
    // collector below only releases it after it has stayed off screen.
    var attached by mutableStateOf(true)
        internal set
}

@Composable
internal fun InlinePreview(
    viewportState: InlinePreviewViewportState,
    measuredHeight: Dp?,
    modifier: Modifier = Modifier,
    timeoutMillis: Long? = null,
    initialHeight: Dp = 120.dp,
    content: @Composable (Modifier) -> Unit,
) {
    // Attach from a coroutine, never from the placement callback, and detach only after the preview
    // has stayed off screen. Scrolling therefore cannot oscillate the subtree every frame.
    LaunchedEffect(viewportState) {
        snapshotFlow { viewportState.visible.value }
            .distinctUntilChanged()
            .collect { visible ->
                if (visible) {
                    viewportState.attached = true
                } else if (viewportState.attached) {
                    delay(PREVIEW_DETACH_DELAY_MS)
                    if (!viewportState.visible.value) viewportState.attached = false
                }
            }
    }

    var expanded by rememberSaveable { mutableStateOf(false) }
    val windowHeight = LocalWindowInfo.current.containerDpSize.height
    val height = previewHeightPolicy(measuredHeight, windowHeight, expanded, initialHeight)
    val capped = isPreviewCapped(measuredHeight, windowHeight, expanded)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            // Keep the document from painting outside the window once it is collapsed again.
            .clipToBounds()
            .onVisibilityChanged(minFractionVisible = 0f) { viewportState.visible.value = it },
    ) {
        if (viewportState.attached) {
            FadingInlinePreview(isMeasured = measuredHeight != null, timeoutMillis = timeoutMillis) { fadeModifier ->
                content(Modifier.matchParentSize().then(fadeModifier))
            }
            if (capped || expanded) {
                val surface = MaterialTheme.colorScheme.surface
                if (capped) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(64.dp)
                            .background(Brush.verticalGradient(listOf(surface.copy(alpha = 0f), surface))),
                    )
                }
                FilledTonalButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp),
                ) {
                    Text(
                        stringResource(
                            if (expanded) R.string.code_block_collapse else R.string.code_block_expand
                        )
                    )
                }
            }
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