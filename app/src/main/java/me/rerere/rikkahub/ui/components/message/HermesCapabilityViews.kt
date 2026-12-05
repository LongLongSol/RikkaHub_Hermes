package me.rerere.rikkahub.ui.components.message

import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.provider.providers.hermes.HermesCapabilityItem
import me.rerere.ai.provider.providers.hermes.HermesToolKind
import me.rerere.ai.provider.providers.hermes.HermesToolMeta
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.Route01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.ui.components.ui.ChainOfThoughtScope
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.writeClipboardText
import me.rerere.ui.components.DotLoading

internal const val HERMES_TOOL_FOLD_LINES = 8
internal const val HERMES_TOOL_FOLD_CHARS = 400

internal data class FoldedToolText(
    val preview: String,
    val fullText: String,
    val totalLines: Int,
    val totalChars: Int,
    val isFolded: Boolean,
)

internal fun foldLongToolText(
    raw: String,
    maxLines: Int = HERMES_TOOL_FOLD_LINES,
    maxChars: Int = HERMES_TOOL_FOLD_CHARS,
): FoldedToolText {
    val normalized = raw.replace("\r\n", "\n")
    val lines = normalized.split('\n')
    val totalLines = lines.size
    val totalChars = normalized.length
    if (totalLines <= maxLines && totalChars <= maxChars) {
        return FoldedToolText(
            preview = normalized,
            fullText = normalized,
            totalLines = totalLines,
            totalChars = totalChars,
            isFolded = false,
        )
    }
    val byLines = lines.take(maxLines).joinToString("\n")
    val clipped = if (byLines.length > maxChars) byLines.take(maxChars).trimEnd() else byLines
    return FoldedToolText(
        preview = "$clipped\n…",
        fullText = normalized,
        totalLines = totalLines,
        totalChars = totalChars,
        isFolded = true,
    )
}

internal fun formatServerToolValue(value: JsonElement): String =
    (value as? JsonPrimitive)?.contentOrNull ?: JsonInstantPretty.encodeToString(value)

@Composable
internal fun HermesToolCodeBlock(
    label: String,
    text: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
) {
    val context = LocalContext.current
    val folded = remember(text) { foldLongToolText(text) }
    var expanded by remember(text) { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                    if (folded.isFolded) {
                        Text(
                            text = "${folded.totalLines} 行 · ${folded.totalChars} 字",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(
                    onClick = {
                        context.writeClipboardText(folded.fullText)
                        Toast.makeText(context, "已复制$label", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.size(24.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Copy01,
                        contentDescription = "复制$label",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (expanded && folded.isFolded) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = folded.fullText,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Text(
                    text = if (folded.isFolded) folded.preview else folded.fullText,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (folded.isFolded) {
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(
                        text = if (expanded) "收起长输出" else "展开全部（共 ${folded.totalLines} 行）",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

@Composable
internal fun HermesToolBadge(
    text: String,
    isError: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        contentColor = if (isError) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChainOfThoughtScope.HermesSubagentStep(tool: UIMessagePart.ServerTool) {
    val loading = !tool.isFinished
    val failed = tool.status == ServerToolStatus.FAILED
    val info = remember(tool) { HermesToolMeta.extractSubagentInfo(tool) }
    var expanded by remember(tool.toolCallId, failed) { mutableStateOf(failed) }
    val color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val duration = remember(info.durationSeconds) { HermesToolMeta.formatDuration(info.durationSeconds) }
    val badgeText = remember(loading, failed, info.toolCount, duration, info.status) {
        val statusLabel = when {
            loading -> info.currentTool?.let { "执行 $it" } ?: "运行中"
            failed -> "失败"
            else -> "已完成"
        }
        listOfNotNull(
            statusLabel,
            info.toolCount?.takeIf { it > 0 }?.let { "${it} 工具" },
            duration,
        ).joinToString(" · ")
    }

    ControlledChainOfThoughtStep(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        icon = {
            if (loading) {
                DotLoading(size = 10.dp)
            } else {
                Icon(
                    imageVector = if (failed) HugeIcons.Cancel01 else HugeIcons.Route01,
                    contentDescription = if (failed) "子 Agent 失败" else "子 Agent",
                    modifier = Modifier.size(16.dp),
                    tint = color,
                )
            }
        },
        label = {
            Text(
                text = "子 Agent · ${info.goal}",
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = color,
                modifier = Modifier.shimmer(isLoading = loading),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        extra = {
            HermesToolBadge(text = badgeText, isError = failed)
        },
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val metaLine = listOfNotNull(
                    info.model?.let { "模型：$it" },
                    info.childSessionId?.let { "子会话：${it.take(12)}" },
                ).joinToString(" · ")
                if (metaLine.isNotBlank()) {
                    Text(
                        text = metaLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (loading && !info.currentPreview.isNullOrBlank()) {
                    Text(
                        text = "当前：${info.currentPreview}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (info.filesRead.isNotEmpty() || info.filesWritten.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        info.filesWritten.take(6).forEach { file ->
                            HermesSubagentFileChip(label = "写 ${file.substringAfterLast('/')}")
                        }
                        info.filesRead.take(6).forEach { file ->
                            HermesSubagentFileChip(label = "读 ${file.substringAfterLast('/')}")
                        }
                    }
                }
                if (info.outputTail.isNotEmpty()) {
                    val tailText = remember(info.outputTail) {
                        info.outputTail.joinToString("\n") { entry ->
                            val mark = if (entry.isError) "✗" else "✓"
                            "$mark ${entry.tool}: ${entry.preview}"
                        }
                    }
                    HermesToolCodeBlock(label = "子 Agent 轨迹", text = tailText, isError = failed)
                }
                val subagentSummary = info.summary
                if (!subagentSummary.isNullOrBlank()) {
                    HermesToolCodeBlock(label = "子 Agent 结论", text = subagentSummary, isError = failed)
                } else if (tool.output != null && info.outputTail.isEmpty()) {
                    HermesToolCodeBlock(
                        label = "子 Agent 输出",
                        text = remember(tool.output) { formatServerToolValue(tool.output!!) },
                        isError = failed,
                    )
                }
            }
        },
    )
}

@Composable
private fun HermesSubagentFileChip(label: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = HugeIcons.File02,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HermesTurnCapabilitiesBar(
    parts: List<UIMessagePart>,
    modifier: Modifier = Modifier,
) {
    val capabilities = remember(parts) { HermesToolMeta.extractTurnCapabilities(parts) }
    if (capabilities.isEmpty()) return

    val skills = remember(capabilities) { capabilities.filter { it.kind == HermesToolKind.SKILL } }
    val memories = remember(capabilities) { capabilities.filter { it.kind == HermesToolKind.MEMORY } }
    var expanded by remember(capabilities.size) { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { expanded = !expanded }
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (memories.isNotEmpty()) {
                        CapabilitySummaryPill(
                            icon = HugeIcons.Brain02,
                            label = if (memories.size == 1) {
                                "记忆 · ${memories.first().title}"
                            } else {
                                "本轮记忆 ×${memories.size}"
                            },
                        )
                    }
                    if (skills.isNotEmpty()) {
                        CapabilitySummaryPill(
                            icon = HugeIcons.Sparkles,
                            label = if (skills.size == 1) {
                                "技能 · ${skills.first().title}"
                            } else {
                                "本轮技能 ×${skills.size}"
                            },
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = if (expanded) "收起本轮记忆与技能" else "展开本轮记忆与技能",
                    modifier = Modifier.size(16.dp),
                )
            }

            if (expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    capabilities.forEach { item ->
                        CapabilityDetailRow(item)
                    }
                }
            }
        }
    }
}

@Composable
private fun CapabilitySummaryPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CapabilityDetailRow(item: HermesCapabilityItem) {
    val failed = item.status == ServerToolStatus.FAILED
    val running = item.status == ServerToolStatus.IN_PROGRESS
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (item.kind == HermesToolKind.MEMORY) HugeIcons.Brain02 else HugeIcons.Sparkles,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = listOfNotNull(item.subtitle, item.title).joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (running) {
                    DotLoading(size = 8.dp)
                } else {
                    Icon(
                        imageVector = if (failed) HugeIcons.Cancel01 else HugeIcons.Tick01,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                    )
                }
            }
            item.tool.input?.let { input ->
                HermesToolCodeBlock(
                    label = "入参",
                    text = remember(input) { formatServerToolValue(input) },
                )
            }
            item.tool.output?.let { output ->
                HermesToolCodeBlock(
                    label = "结果",
                    text = remember(output) { formatServerToolValue(output) },
                    isError = failed,
                )
            }
        }
    }
}
