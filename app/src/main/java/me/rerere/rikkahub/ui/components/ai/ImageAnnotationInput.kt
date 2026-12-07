package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.jvziyaoyao.scale.zoomable.zoomable.ZoomableViewState
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowUp02
import me.rerere.hugeicons.stroke.Delete02
import me.rerere.rikkahub.R

@Composable
internal fun ImageAnnotationInput(
    position: Offset,
    zoom: ZoomableViewState,
    initialText: String,
    onConfirm: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val text = rememberTextFieldState(initialText, TextRange(initialText.length))
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val placeholder = stringResource(R.string.image_preview_annotation_text)
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(focusRequester) {
        focusRequester.requestFocus()
        keyboard?.show()
    }
    DisposableEffect(keyboard) {
        onDispose { keyboard?.hide() }
    }

    Layout(
        modifier = Modifier.fillMaxSize().zIndex(2f),
        content = {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, colors.outlineVariant),
                shadowElevation = 4.dp,
            ) {
                Row(
                    modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    BasicTextField(
                        state = text,
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 12.dp)
                            .focusRequester(focusRequester)
                            .enterToSendKeyHandler(
                                onSend = { if (text.text.isNotBlank()) onConfirm(text.text.toString().trim()) },
                                onNewLine = {
                                    text.edit {
                                        val start = selection.min
                                        replace(start, selection.max, "\n")
                                        selection = TextRange(start + 1)
                                    }
                                },
                            ),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                        cursorBrush = SolidColor(colors.primary),
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 1, maxHeightInLines = 5),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Send,
                        ),
                        onKeyboardAction = {
                            if (text.text.isNotBlank()) onConfirm(text.text.toString().trim())
                        },
                        decorator = { innerTextField ->
                            Box {
                                if (text.text.isEmpty()) {
                                    Text(placeholder, color = colors.onSurfaceVariant, maxLines = 1)
                                }
                                innerTextField()
                            }
                        },
                    )
                    IconButton(onClick = onDelete) {
                        Icon(
                            HugeIcons.Delete02,
                            contentDescription = stringResource(R.string.delete),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    ImageAnnotationSendButton(
                        enabled = text.text.isNotBlank(),
                        onClick = { onConfirm(text.text.toString().trim()) },
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val margin = 8.dp.roundToPx().coerceAtMost(width / 2)
        val reservedTop = 56.dp.roundToPx()
        val reservedBottom = 64.dp.roundToPx()
        val reserveControls = height >= reservedTop + reservedBottom + 52.dp.roundToPx()
        val top = if (reserveControls) reservedTop else 0
        val bottom = height - if (reserveControls) reservedBottom else 0
        val capsuleWidth = (width - margin * 2).coerceAtMost(352.dp.roundToPx())
        val capsule = measurables.single().measure(
            Constraints(minWidth = capsuleWidth, maxWidth = capsuleWidth, maxHeight = bottom - top),
        )
        val gap = 12.dp.toPx()
        val pinRadius = AnnotationPinSize.toPx() / 2

        layout(width, height) {
            // Match Scale's center-pivot transform. Keep the capsule in viewport
            // coordinates so zooming the image never scales the field or its controls.
            val scale = zoom.scale.value
            val x = (position.x - 0.5f) * zoom.displayWidth * scale
            val y = (position.y - 0.5f) * zoom.displayHeight * scale
            val radians = Math.toRadians(zoom.rotation.value.toDouble())
            val pinX = width / 2f + zoom.offsetX.value + (x * cos(radians) - y * sin(radians)).toFloat()
            val pinY = height / 2f + zoom.offsetY.value + (x * sin(radians) + y * cos(radians)).toFloat()
            val clearance = pinRadius * scale + gap
            val below = (pinY + clearance).roundToInt()
            val above = (pinY - clearance).roundToInt() - capsule.height
            val left = (pinX - capsule.width / 2f).roundToInt().coerceIn(margin, width - margin - capsule.width)
            val preferredTop = if (below + capsule.height <= bottom) below else above
            capsule.place(left, preferredTop.coerceIn(top, bottom - capsule.height))
        }
    }
}

// ChatInput's send control is file-private. Keep the arrow, footprint and colors
// identical to its send state while providing a separate delete action.
@Composable
private fun ImageAnnotationSendButton(enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(if (enabled) colors.primary else colors.surfaceContainerHigh)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                HugeIcons.ArrowUp02,
                contentDescription = stringResource(R.string.send),
                tint = if (enabled) colors.onPrimary else colors.onSurface.copy(alpha = 0.38f),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
