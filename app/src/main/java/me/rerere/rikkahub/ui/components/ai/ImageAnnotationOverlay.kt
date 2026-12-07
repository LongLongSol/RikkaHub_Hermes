package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal val AnnotationPinSize = 28.dp

@Composable
internal fun ImageAnnotationOverlay(
    imageSize: Size,
    annotations: List<ImageAnnotation>,
    draftPosition: Offset?,
    draggedIndex: Int?,
    draggedPosition: Offset?,
    onPlace: ((Offset) -> Unit)?,
    onOpen: ((Int) -> Unit)?,
    onDrag: (Int, Offset) -> Unit,
    onDragEnd: (Int, Offset?) -> Unit,
) {
    if (!imageSize.isSpecified || imageSize.isEmpty()) return
    val place by rememberUpdatedState(onPlace)
    val open by rememberUpdatedState(onOpen)
    val move by rememberUpdatedState(onDrag)
    val endMove by rememberUpdatedState(onDragEnd)
    val pinRadius = with(LocalDensity.current) { AnnotationPinSize.toPx() / 2 }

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
                val position = Offset((tap.x - origin.x) / width, (tap.y - origin.y) / height)
                if (position.x in 0f..1f && position.y in 0f..1f) place?.invoke(position)
            }
        }
        Box(Modifier.fillMaxSize().then(placement)) {
            annotations.forEachIndexed { index, annotation ->
                val storedPosition by rememberUpdatedState(Offset(annotation.x, annotation.y))
                val position = draggedPosition?.takeIf { index == draggedIndex } ?: storedPosition
                val interaction = if (onOpen == null) Modifier else Modifier
                    .semantics {
                        role = Role.Button
                        onClick {
                            open?.invoke(index)
                            true
                        }
                    }
                    .pointerInput(index, width, height) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            var dragPosition = storedPosition
                            var pending = Offset.Zero
                            var moved = false
                            var released = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (change.isConsumed) break
                                    val delta = change.positionChange()
                                    // A gesture starting on the probe belongs to it from
                                    // the first movement, ahead of the parent zoom and pager.
                                    event.changes.forEach { it.consume() }
                                    pending += delta
                                    if (moved || pending.getDistance() > viewConfiguration.touchSlop) {
                                        moved = true
                                        dragPosition = Offset(
                                            (dragPosition.x + pending.x / width).coerceIn(0f, 1f),
                                            (dragPosition.y + pending.y / height).coerceIn(0f, 1f),
                                        )
                                        pending = Offset.Zero
                                        move(index, dragPosition)
                                    }
                                    if (!change.pressed) {
                                        if (!moved) open?.invoke(index)
                                        released = true
                                        break
                                    }
                                }
                            } finally {
                                if (moved) endMove(index, dragPosition.takeIf { released })
                            }
                        }
                    }
                Box(
                    modifier = Modifier
                        .absoluteOffset {
                            IntOffset(
                                (origin.x + position.x * width - pinRadius).roundToInt(),
                                (origin.y + position.y * height - pinRadius).roundToInt(),
                            )
                        }
                        .size(AnnotationPinSize)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .then(interaction),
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
            // Pin for the annotation being typed: no stored text yet, so it is
            // drawn from a raw normalized position instead of an ImageAnnotation.
            draftPosition?.let { draft ->
                Box(
                    modifier = Modifier
                        .absoluteOffset {
                            IntOffset(
                                (origin.x + draft.x * width - pinRadius).roundToInt(),
                                (origin.y + draft.y * height - pinRadius).roundToInt(),
                            )
                        }
                        .size(AnnotationPinSize)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = (annotations.size + 1).toString(),
                        color = MaterialTheme.colorScheme.onPrimary,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
