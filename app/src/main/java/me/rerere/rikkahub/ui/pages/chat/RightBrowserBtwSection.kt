package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.GitFork
import me.rerere.hugeicons.stroke.Message01
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.hermes.HermesSessionHub
import me.rerere.rikkahub.data.hermes.HermesSideQuestion
import me.rerere.rikkahub.data.hermes.SideQuestionSyncState
import me.rerere.ui.components.RikkaConfirmDialog
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 右屏「侧问」分区：列出当前主对话下的所有侧问。
 *
 * 每条侧问都是服务端上的一条独立分支会话 —— 创建那一刻把主对话的转录整体复制进新会话
 * （快照冻结），之后两边各写各的。所以点进去看到的是它自己的多轮历史，用的是主对话同一套
 * 消息渲染（思考折叠、工具卡、审批卡、diff 全都在），这里只负责列表与入口。
 */
@Composable
internal fun RightBrowserBtwSection(
    isHermes: Boolean,
    isSideQuestion: Boolean,
    sideQuestions: List<HermesSideQuestion>,
    error: String?,
    onOpen: (HermesSideQuestion) -> Unit,
    onRename: (HermesSideQuestion, String) -> Unit,
    onPromote: (HermesSideQuestion) -> Unit,
    onDelete: (HermesSideQuestion) -> Unit,
    deletingSideQuestionId: String?,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
    syncState: SideQuestionSyncState? = null,
    onRetrySync: (() -> Unit)? = null,
) {
    val hermesSessionHub = koinInject<HermesSessionHub>()
    val observedSyncState by hermesSessionHub.sideQuestions.syncState.collectAsStateWithLifecycle()
    val effectiveSyncState = syncState ?: observedSyncState
    val scope = rememberCoroutineScope()
    val retrySync: () -> Unit = {
        if (onRetrySync != null) {
            onRetrySync()
        } else {
            scope.launch {
                hermesSessionHub.refreshSideQuestionsForCurrentAssistant(force = true)
            }
        }
    }

    LaunchedEffect(isHermes) {
        if (isHermes) {
            hermesSessionHub.refreshSideQuestionsForCurrentAssistant(force = false)
        }
    }

    var renaming by remember { mutableStateOf<HermesSideQuestion?>(null) }
    var confirmingDelete by remember { mutableStateOf<HermesSideQuestion?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        if (error != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismissError) {
                        Text("知道了", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        if (isHermes && effectiveSyncState.isStale && sideQuestions.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.right_browser_btw_stale_cache_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = retrySync) {
                        Text(
                            text = stringResource(R.string.right_browser_btw_retry),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }

        if (sideQuestions.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Message01,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val emptyText = when {
                        !isHermes && !isSideQuestion -> stringResource(R.string.right_browser_btw_hermes_disconnected)
                        effectiveSyncState.isStale -> stringResource(R.string.right_browser_btw_sync_failed_empty)
                        else -> stringResource(R.string.right_browser_btw_empty)
                    }
                    Text(
                        text = emptyText,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    if ((isHermes || isSideQuestion) && effectiveSyncState.isStale) {
                        effectiveSyncState.lastError?.takeIf { it.isNotBlank() }?.let { reason ->
                            Text(
                                text = reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = retrySync) {
                            Text(text = stringResource(R.string.right_browser_btw_retry))
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(sideQuestions, key = { it.serverSessionId }) { entry ->
                    SideQuestionRow(
                        entry = entry,
                        onOpen = { onOpen(entry) },
                        onRename = { renaming = entry },
                        onPromote = { onPromote(entry) },
                        onDelete = { confirmingDelete = entry },
                        deleting = entry.conversationId == deletingSideQuestionId,
                        canDelete = deletingSideQuestionId == null,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }
            }
        }
    }

    renaming?.let { entry ->
        SideQuestionRenameDialog(
            entry = entry,
            onDismiss = { renaming = null },
            onConfirm = { title ->
                renaming = null
                onRename(entry, title)
            },
        )
    }

    confirmingDelete?.let { entry ->
        RikkaConfirmDialog(
            show = true,
            title = "删除侧问 ${entry.label}？",
            confirmText = stringResource(R.string.delete),
            dismissText = stringResource(R.string.cancel),
            onConfirm = {
                confirmingDelete = null
                onDelete(entry)
            },
            onDismiss = { confirmingDelete = null },
            text = { Text(stringResource(R.string.chat_page_delete_conversation_confirm)) },
        )
    }
}

@Composable
private fun SideQuestionRow(
    entry: HermesSideQuestion,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onPromote: () -> Unit,
    onDelete: () -> Unit,
    deleting: Boolean,
    canDelete: Boolean,
) {
    Surface(
        onClick = onOpen,
        enabled = !deleting,
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 2.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = entry.label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatSideQuestionTime(entry.createdAtMillis),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row {
                SideQuestionAction(
                    imageVector = HugeIcons.PencilEdit01,
                    label = "重命名侧问 ${entry.label}",
                    onClick = onRename,
                    enabled = !deleting,
                )
                SideQuestionAction(
                    imageVector = HugeIcons.GitFork,
                    label = "将侧问 ${entry.label} 转为主对话",
                    onClick = onPromote,
                    enabled = !deleting,
                )
                SideQuestionAction(
                    imageVector = HugeIcons.Delete01,
                    label = "删除侧问 ${entry.label}",
                    onClick = onDelete,
                    enabled = canDelete,
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun SideQuestionAction(
    imageVector: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = imageVector,
                contentDescription = label,
                modifier = Modifier.size(20.dp),
                tint = if (enabled) tint else tint.copy(alpha = 0.38f),
            )
        }
    }
}

@Composable
private fun SideQuestionRenameDialog(
    entry: HermesSideQuestion,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var draft by remember(entry.serverSessionId) { mutableStateOf(entry.title) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名侧问 ${entry.label}") },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                singleLine = true,
                label = { Text("标题") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onConfirm(draft) }),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(draft) },
                enabled = draft.isNotBlank(),
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

internal fun formatSideQuestionTime(millis: Long): String {
    if (millis <= 0L) return ""
    val formatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
    return Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(formatter)
}
