package me.rerere.rikkahub.ui.components.message

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.ai.ui.HERMES_DISPLAY_KIND_ASYNC_DELEGATION_COMPLETE
import me.rerere.ai.ui.HERMES_DISPLAY_KIND_FAILED_TURN
import me.rerere.ai.ui.HERMES_DISPLAY_KIND_INTERNAL_NOTIFICATION
import me.rerere.ai.ui.HERMES_DISPLAY_KIND_MODEL_SWITCH
import me.rerere.ai.ui.HERMES_DISPLAY_KIND_PROCESS_COMPLETE
import me.rerere.ai.ui.UIMessage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.rikkahub.R

private val MODEL_SWITCH_MARKER_REGEX = Regex(
    pattern = """^\[System:\s*The active model for this chat has changed to\s+(.+?)(?:\.\s+From this point forward[\s\S]*)?\]$""",
    option = RegexOption.IGNORE_CASE,
)

/**
 * Hermes 系统提示行：用于渲染 `process_complete`、`async_delegation_complete`、
 * `internal_notification`、`failed_turn`、`model_switch` 等由服务端写入的 `role=user` 通知行。
 *
 * 视觉上无气泡、无头像、无操作栏（不允许重试或分支），以居中/左对齐的小号灰字呈现；
 * 内容超出一行或包含换行时默认折叠为一行，点击可展开/收起全文。
 */
@Composable
fun ChatMessageSystemHint(
    message: UIMessage,
    modifier: Modifier = Modifier,
) {
    val displayText = resolveSystemHintText(message)
    var expanded by rememberSaveable(message.id.toString()) { mutableStateOf(false) }
    var canExpand by remember(displayText) { mutableStateOf(displayText.contains('\n')) }
    val hintColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(MaterialTheme.shapes.small)
            .then(
                if (canExpand) {
                    Modifier.clickable { expanded = !expanded }
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .animateContentSize(),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        verticalAlignment = if (expanded) Alignment.Top else Alignment.CenterVertically,
    ) {
        Text(
            text = displayText,
            style = MaterialTheme.typography.labelMedium,
            color = hintColor,
            textAlign = if (expanded) TextAlign.Start else TextAlign.Center,
            maxLines = if (expanded) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result ->
                if (!expanded) {
                    canExpand = result.hasVisualOverflow || displayText.contains('\n')
                }
            },
            modifier = Modifier.weight(1f, fill = false),
        )
        if (canExpand) {
            Icon(
                imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                contentDescription = null,
                tint = hintColor,
                modifier = Modifier
                    .padding(top = if (expanded) 1.dp else 0.dp)
                    .size(14.dp),
            )
        }
    }
}

@Composable
private fun resolveSystemHintText(message: UIMessage): String {
    val raw = remember(message.parts) { message.toText().trim() }
    val kind = message.displayKind?.trim()?.lowercase()
    if (kind == HERMES_DISPLAY_KIND_MODEL_SWITCH) {
        val extracted = extractModelSwitchTarget(raw)
        return when {
            extracted != null -> stringResource(R.string.hermes_system_hint_model_switched, extracted)
            raw.isNotEmpty() -> raw
            else -> stringResource(R.string.hermes_system_hint_model_switched_generic)
        }
    }
    if (raw.isNotEmpty()) return raw
    return when (kind) {
        HERMES_DISPLAY_KIND_PROCESS_COMPLETE -> stringResource(R.string.hermes_system_hint_process_complete)
        HERMES_DISPLAY_KIND_ASYNC_DELEGATION_COMPLETE -> stringResource(R.string.hermes_system_hint_async_delegation_complete)
        HERMES_DISPLAY_KIND_INTERNAL_NOTIFICATION -> stringResource(R.string.hermes_system_hint_internal_notification)
        HERMES_DISPLAY_KIND_FAILED_TURN -> stringResource(R.string.hermes_system_hint_failed_turn)
        else -> stringResource(R.string.hermes_system_hint_internal_notification)
    }
}

private fun extractModelSwitchTarget(raw: String): String? {
    val match = MODEL_SWITCH_MARKER_REGEX.find(raw) ?: return null
    val detail = match.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val viaIdx = detail.indexOf(" via provider ", ignoreCase = true)
    if (viaIdx < 0) return detail
    val model = detail.substring(0, viaIdx).trim()
    val provider = detail.substring(viaIdx + " via provider ".length).trim()
    return when {
        model.isEmpty() -> provider.takeIf { it.isNotEmpty() }
        provider.isEmpty() -> model
        else -> "$model ($provider)"
    }
}
