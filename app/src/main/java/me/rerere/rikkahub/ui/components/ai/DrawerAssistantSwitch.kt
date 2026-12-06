package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant

@Composable
internal fun DrawerAssistantSwitch(
    settings: Settings,
    onSelectAssistant: (Assistant) -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.chat_page_drawer_switch_assistant)
    val iconColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)

    AssistantPicker(
        settings = settings,
        onSelectAssistant = onSelectAssistant,
        onClickSetting = {},
        modifier = modifier
            .width(48.dp)
            .heightIn(min = 48.dp)
            .clipToBounds()
            .semantics { contentDescription = description }
            .drawWithContent {
                val halfWidth = 4.5.dp.toPx()
                val halfHeight = 2.5.dp.toPx()
                val chevron = Path().apply {
                    moveTo(center.x - halfWidth, center.y + halfHeight)
                    lineTo(center.x, center.y - halfHeight)
                    lineTo(center.x + halfWidth, center.y + halfHeight)
                }
                drawPath(
                    path = chevron,
                    color = iconColor,
                    style = Stroke(
                        width = 1.6.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
            .layout { measurable, constraints ->
                // Keep the original picker row as the click target. Only its leading 48 dp
                // fit in the footer so the old label and avatar stay outside the button.
                val slotWidth = constraints.maxWidth
                val rowWidth = maxOf(200.dp.roundToPx(), slotWidth)
                val row = measurable.measure(constraints.copy(minWidth = rowWidth, maxWidth = rowWidth))
                layout(slotWidth, row.height) {
                    row.placeRelative(0, 0)
                }
            },
    )
}
