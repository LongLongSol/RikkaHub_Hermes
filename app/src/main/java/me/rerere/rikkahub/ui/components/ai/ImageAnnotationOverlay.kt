package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun ImageAnnotationOverlay(
    imageSize: Size,
    annotations: List<ImageAnnotation>,
    onPlace: ((Float, Float) -> Unit)?,
    onOpen: ((Int) -> Unit)?,
) {
    if (!imageSize.isSpecified || imageSize.isEmpty()) return
    val place by rememberUpdatedState(onPlace)
    val pinSize = 28.dp
    val pinRadius = with(LocalDensity.current) { pinSize.toPx() / 2 }

    // Sibling of the fitted image, inside the viewer's zoom/translation layer.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val frame = IntSize(constraints.maxWidth, constraints.maxHeight)
        if (frame.width == 0 || frame.height == 0) return@BoxWithConstraints
        val scale = ContentScale.Fit.computeScaleFactor(imageSize, Size(frame.width.toFloat(), frame.height.toFloat()))
        val width = imageSize.width * scale.scaleX
        val height = imageSize.height * scale.scaleY
        val origin = Alignment.Center.align(
            IntSize(width.roundToInt(), height.roundToInt()), frame, LayoutDirection.Ltr,
        )
        val placement = if (onPlace == null) Modifier else Modifier.pointerInput(origin, width, height) {
            detectTapGestures { tap ->
                val x = (tap.x - origin.x) / width
                val y = (tap.y - origin.y) / height
                if (x in 0f..1f && y in 0f..1f) place?.invoke(x, y)
            }
        }
        Box(Modifier.fillMaxSize().then(placement)) {
            annotations.forEachIndexed { index, annotation ->
                val action = if (onOpen == null) Modifier else Modifier.clickable { onOpen(index) }
                Box(
                    modifier = Modifier
                        .absoluteOffset {
                            IntOffset(
                                (origin.x + annotation.x * width - pinRadius).roundToInt(),
                                (origin.y + annotation.y * height - pinRadius).roundToInt(),
                            )
                        }
                        .size(pinSize)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .then(action),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = (index + 1).toString(),
                        color = MaterialTheme.colorScheme.onPrimary,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
