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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.rerere.rikkahub.R

private const val OFFSCREEN_PREVIEW_LIMIT = 3
private var composedPreviewCount by mutableIntStateOf(0)
private val releaseOffscreenPreviews by derivedStateOf { composedPreviewCount > OFFSCREEN_PREVIEW_LIMIT }

internal class InlinePreviewViewportState {
    var intersectsViewport by mutableStateOf(false)
    val shouldAttach: Boolean
        get() = !releaseOffscreenPreviews || intersectsViewport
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
    DisposableEffect(Unit) {
        // Keep counting the placeholders so releasing a view cannot immediately reattach it.
        composedPreviewCount++
        onDispose { composedPreviewCount-- }
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val windowHeight = LocalWindowInfo.current.containerDpSize.height
    val height = previewHeightPolicy(measuredHeight, windowHeight, expanded, initialHeight)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .onVisibilityChanged(minFractionVisible = 0f) { viewportState.intersectsViewport = it },
    ) {
        if (viewportState.shouldAttach) {
            FadingInlinePreview(isMeasured = measuredHeight != null, timeoutMillis = timeoutMillis) { fadeModifier ->
                content(Modifier.matchParentSize().then(fadeModifier))
            }
            if (measuredHeight != null && height < measuredHeight) {
                val surface = MaterialTheme.colorScheme.surface
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(64.dp)
                        .background(Brush.verticalGradient(listOf(surface.copy(alpha = 0f), surface))),
                )
                FilledTonalButton(
                    onClick = { expanded = true },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp),
                ) {
                    Text(stringResource(R.string.code_block_expand))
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
    val previewAlpha by animateFloatAsState(
        if (ready) 1f else 0f,
        tween(260, easing = LinearOutSlowInEasing),
        label = "Inline preview",
    )
    val needsLayer by remember { derivedStateOf { previewAlpha < 0.999f } }
    val fadeModifier = if (needsLayer) Modifier.graphicsLayer { alpha = previewAlpha } else Modifier
    content(fadeModifier)
}
