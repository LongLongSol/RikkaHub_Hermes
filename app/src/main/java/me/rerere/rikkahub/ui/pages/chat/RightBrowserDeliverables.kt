package me.rerere.rikkahub.ui.pages.chat

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.ui.DiffMetadata
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.metadataAs
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.File02
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.ui.components.message.tools.formatDiffEntryTime
import me.rerere.rikkahub.ui.components.message.tools.resolveServerToolDiff
import me.rerere.rikkahub.utils.writeClipboardText
import me.rerere.ui.richtext.DiffView
import kotlin.time.Clock

enum class DeliverablePreviewKind {
    FULL_CONTENT,
    DIFF,
    SNIPPET,
}

data class ConversationDeliverable(
    val path: String,
    val displayName: String,
    val directory: String?,
    val lastToolName: String,
    val createdInSession: Boolean,
    val editCount: Int,
    val lastUpdatedAt: LocalDateTime,
    val previewContent: String?,
    val previewKind: DeliverablePreviewKind?,
)

private val DELIVERABLE_CREATE_TOOLS = setOf(
    "write_file",
    "create_file",
    "workspace_write_file",
)

private val DELIVERABLE_EDIT_TOOLS = setOf(
    "patch",
    "edit_file",
    "apply_patch",
    "replace_in_file",
    "append_file",
    "insert_lines",
    "delete_lines",
    "workspace_edit_file",
)

/**
 * 从当前会话的编辑/写入类工具调用中提取产生或修改过的文件清单：
 * - 按标准化路径去重，累计改动次数并保留最新内容或 Diff 作为预览；
 * - 覆盖 Hermes `write_file`/`patch`/`edit_file` 与本地 `workspace_write_file`/`workspace_edit_file`；
 * - 过滤失败的工具调用，按最近更新时间倒序排列。
 */
fun extractConversationDeliverables(conversation: Conversation): List<ConversationDeliverable> {
    data class MutableRecord(
        val path: String,
        var lastToolName: String,
        val createdInSession: Boolean,
        var editCount: Int,
        var lastUpdatedAt: LocalDateTime,
        var latestOrder: Int,
        var previewContent: String?,
        var previewKind: DeliverablePreviewKind?,
    )

    val byPath = LinkedHashMap<String, MutableRecord>()
    var order = 0

    for (node in conversation.messageNodes) {
        val message = node.messages.getOrNull(node.selectIndex) ?: continue
        val timestamp = message.finishedAt ?: message.createdAt

        for (part in message.parts) {
            when (part) {
                is UIMessagePart.ServerTool -> {
                    if (part.status == ServerToolStatus.FAILED) continue
                    val normalizedTool = part.toolName.trim().lowercase()
                    val isCreate = normalizedTool in DELIVERABLE_CREATE_TOOLS
                    val isEdit = normalizedTool in DELIVERABLE_EDIT_TOOLS
                    val diff = if (isCreate || isEdit) resolveServerToolDiff(part) else null
                    if (!isCreate && !isEdit && diff == null) continue

                    val inputObj = parseDeliverableJsonObject(part.input)
                    val outputObj = parseDeliverableJsonObject(part.output)
                    val path = extractDeliverablePath(inputObj, outputObj, diff?.unifiedDiff) ?: continue

                    val fullContent = if (isCreate) {
                        inputObj?.deliverableString("content") ?: inputObj?.deliverableString("text")
                    } else {
                        null
                    }
                    val snippetFallback = inputObj?.deliverableString("new_string")
                        ?: inputObj?.deliverableString("new_text")
                        ?: (part.output as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }

                    val (preview, kind) = when {
                        !fullContent.isNullOrEmpty() -> fullContent to DeliverablePreviewKind.FULL_CONTENT
                        diff != null -> diff.unifiedDiff to DeliverablePreviewKind.DIFF
                        !snippetFallback.isNullOrBlank() -> snippetFallback to DeliverablePreviewKind.SNIPPET
                        else -> null to null
                    }

                    val existing = byPath[path]
                    if (existing == null) {
                        byPath[path] = MutableRecord(
                            path = path,
                            lastToolName = part.toolName,
                            createdInSession = isCreate,
                            editCount = 1,
                            lastUpdatedAt = timestamp,
                            latestOrder = order++,
                            previewContent = preview,
                            previewKind = kind,
                        )
                    } else {
                        existing.lastToolName = part.toolName
                        existing.editCount += 1
                        existing.lastUpdatedAt = timestamp
                        existing.latestOrder = order++
                        if (preview != null && kind != null) {
                            existing.previewContent = preview
                            existing.previewKind = kind
                        }
                    }
                }

                is UIMessagePart.Tool -> {
                    val normalizedTool = part.toolName.trim().lowercase()
                    val isCreate = normalizedTool == "workspace_write_file"
                    val isEdit = normalizedTool == "workspace_edit_file"
                    if (!isCreate && !isEdit) continue

                    val inputObj = parseDeliverableJsonObject(part.inputAsJson())
                    val diffText = part.output.firstOrNull()?.metadataAs<DiffMetadata>()?.diff
                    val path = extractDeliverablePath(inputObj, null, diffText) ?: continue
                    val fullContent = if (isCreate) {
                        inputObj?.deliverableString("content") ?: inputObj?.deliverableString("text")
                    } else {
                        null
                    }
                    val snippet = inputObj?.deliverableString("new_text") ?: inputObj?.deliverableString("new_string")

                    val (preview, kind) = when {
                        !fullContent.isNullOrEmpty() -> fullContent to DeliverablePreviewKind.FULL_CONTENT
                        !diffText.isNullOrBlank() -> diffText to DeliverablePreviewKind.DIFF
                        !snippet.isNullOrBlank() -> snippet to DeliverablePreviewKind.SNIPPET
                        else -> null to null
                    }

                    val existing = byPath[path]
                    if (existing == null) {
                        byPath[path] = MutableRecord(
                            path = path,
                            lastToolName = part.toolName,
                            createdInSession = isCreate,
                            editCount = 1,
                            lastUpdatedAt = timestamp,
                            latestOrder = order++,
                            previewContent = preview,
                            previewKind = kind,
                        )
                    } else {
                        existing.lastToolName = part.toolName
                        existing.editCount += 1
                        existing.lastUpdatedAt = timestamp
                        existing.latestOrder = order++
                        if (preview != null && kind != null) {
                            existing.previewContent = preview
                            existing.previewKind = kind
                        }
                    }
                }

                else -> Unit
            }
        }
    }

    return byPath.values
        .sortedByDescending { it.latestOrder }
        .map { rec ->
            val displayName = rec.path.substringAfterLast('/').ifBlank { rec.path }
            val directory = rec.path.substringBeforeLast('/', "").takeIf { it.isNotBlank() && it != rec.path }
            ConversationDeliverable(
                path = rec.path,
                displayName = displayName,
                directory = directory,
                lastToolName = rec.lastToolName,
                createdInSession = rec.createdInSession,
                editCount = rec.editCount,
                lastUpdatedAt = rec.lastUpdatedAt,
                previewContent = rec.previewContent,
                previewKind = rec.previewKind,
            )
        }
}

@Composable
internal fun RightBrowserDeliverablesSection(
    deliverables: List<ConversationDeliverable>,
    onSelectDeliverable: (ConversationDeliverable) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val today = remember { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date }

    if (deliverables.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.File02,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "暂无交付文件",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "本会话中新建或修改的文件会自动汇总在这里，支持预览与复制路径。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "deliverables_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "文件交付（${deliverables.size}）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "点开预览内容或复制路径",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        items(deliverables, key = { it.path }) { item ->
            val timeText = remember(item.lastUpdatedAt, today) {
                formatDiffEntryTime(item.lastUpdatedAt, today)
            }
            val badgeText = when {
                item.createdInSession && item.editCount == 1 -> "新建"
                item.editCount > 1 -> "修改 ×${item.editCount}"
                else -> "修改"
            }

            Surface(
                onClick = { onSelectDeliverable(item) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = HugeIcons.File02,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = item.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ) {
                                Text(
                                    text = badgeText,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                        }
                        Text(
                            text = "${item.path} · $timeText",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    IconButton(
                        onClick = {
                            context.writeClipboardText(item.path)
                            Toast.makeText(context, "已复制路径", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Copy01,
                            contentDescription = "复制路径",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DeliverablePreviewSheet(
    entry: ConversationDeliverable,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val today = remember { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date }
    val timeText = remember(entry.lastUpdatedAt, today) {
        formatDiffEntryTime(entry.lastUpdatedAt, today)
    }
    val previewTitle = when (entry.previewKind) {
        DeliverablePreviewKind.FULL_CONTENT -> "文件内容预览"
        DeliverablePreviewKind.DIFF -> "最新变更 Diff 预览"
        DeliverablePreviewKind.SNIPPET -> "最新写入片段"
        null -> null
    }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Expanded,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.82f)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = entry.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${entry.path} · $timeText",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = {
                        context.writeClipboardText(entry.path)
                        Toast.makeText(context, "已复制路径", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Icon(
                        imageVector = HugeIcons.Copy01,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("复制路径")
                }

                if (!entry.previewContent.isNullOrBlank()) {
                    FilledTonalButton(
                        onClick = {
                            context.writeClipboardText(entry.previewContent)
                            Toast.makeText(context, "已复制内容", Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Text("复制内容")
                    }
                }
            }

            if (previewTitle != null) {
                Text(
                    text = previewTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
            ) {
                when {
                    entry.previewContent.isNullOrBlank() -> {
                        Text(
                            text = "该工具调用未附带文件内容预览，可复制路径后查看原文件。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }

                    entry.previewKind == DeliverablePreviewKind.DIFF -> {
                        DiffView(
                            diff = entry.previewContent,
                            modifier = Modifier.fillMaxWidth(),
                            showFileHeader = true,
                        )
                    }

                    else -> {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = entry.previewContent,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.size(16.dp))
            }
        }
    }
}

private fun parseDeliverableJsonObject(element: JsonElement?): JsonObject? = when (element) {
    is JsonObject -> element
    is JsonPrimitive -> if (element.isString) {
        val trimmed = element.content.trim()
        if (trimmed.startsWith("{")) {
            runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
        } else {
            null
        }
    } else {
        null
    }

    else -> null
}

private fun extractDeliverablePath(
    inputObj: JsonObject?,
    outputObj: JsonObject?,
    unifiedDiff: String?,
): String? {
    val direct = inputObj?.deliverableString("path")
        ?: inputObj?.deliverableString("file_path")
        ?: inputObj?.deliverableString("target_path")
        ?: inputObj?.deliverableString("filename")
        ?: outputObj?.deliverableString("resolved_path")
        ?: (outputObj?.get("files_modified") as? JsonArray)
            ?.firstOrNull()
            ?.let { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
    if (!direct.isNullOrBlank()) return direct.trim()

    if (!unifiedDiff.isNullOrBlank()) {
        for (line in unifiedDiff.lineSequence()) {
            if (line.startsWith("+++ ")) {
                val raw = line.removePrefix("+++ ").trim()
                if (raw == "/dev/null") continue
                val clean = raw.removePrefix("b/").trim()
                if (clean.isNotEmpty()) return clean
            }
        }
    }
    return null
}

private fun JsonObject.deliverableString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
