package me.rerere.rikkahub.ui.components.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import me.rerere.rikkahub.data.datastore.DEFAULT_USER_GREETING
import me.rerere.rikkahub.ui.context.LocalSettings

@Composable
fun Greeting(
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.headlineMedium,
    color: Color = Color.Unspecified,
    text: String? = LocalSettings.current.displaySetting.userGreeting,
) {
    val displayText = text?.trim().orEmpty().ifEmpty { DEFAULT_USER_GREETING }

    Text(
        text = displayText,
        style = style,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}
