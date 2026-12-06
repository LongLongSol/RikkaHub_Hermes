package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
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
) {
    val description = stringResource(R.string.chat_page_drawer_switch_assistant)
    val iconColor = MaterialTheme.colorScheme.onSurface
    val containerColor = MaterialTheme.colorScheme.primaryContainer

    AssistantPicker(
        settings = settings,
        onSelectAssistant = onSelectAssistant,
        onClickSetting = {},
        modifier = Modifier
            .size(48.dp)
            .clipToBounds()
            .semantics { contentDescription = description }
            .drawWithContent {
                drawCircle(containerColor, radius = 20.dp.toPx())
                val halfWidth = 7.dp.toPx()
                val halfHeight = 5.dp.toPx()
                val tip = center - Offset(0f, halfHeight)
                val triangle = Path().apply {
                    moveTo(tip.x, tip.y)
                    lineTo(center.x + halfWidth, center.y + halfHeight)
                    lineTo(center.x - halfWidth, center.y + halfHeight)
                    close()
                }
                drawPath(triangle, iconColor)
            }
            .layout { measurable, constraints ->
                // Keep the original picker row as the click target. Only its leading 48 dp
                // fit in the footer so the old label and avatar stay outside the button.
                val rowWidth = 200.dp.roundToPx()
                val row = measurable.measure(constraints.copy(minWidth = rowWidth, maxWidth = rowWidth))
                layout(constraints.maxWidth, row.height) {
                    row.placeRelative(0, 0)
                }
            },
    )
}
