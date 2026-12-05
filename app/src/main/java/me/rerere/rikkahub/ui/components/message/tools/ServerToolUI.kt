package me.rerere.rikkahub.ui.components.message.tools

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.provider.providers.hermes.HermesToolKind
import me.rerere.ai.provider.providers.hermes.HermesToolMeta
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.ComputerTerminal01
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.FileEdit
import me.rerere.hugeicons.stroke.GlobalSearch
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.message.HermesSubagentStep
import me.rerere.rikkahub.ui.components.message.HermesToolBadge
import me.rerere.rikkahub.ui.components.message.HermesToolCodeBlock
import me.rerere.rikkahub.ui.components.message.formatServerToolValue
import me.rerere.rikkahub.ui.components.ui.ChainOfThoughtScope
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.utils.writeClipboardText
import me.rerere.ui.components.DotLoading
import me.rerere.ui.richtext.DiffAddedColor
import me.rerere.ui.richtext.DiffRemovedColor
import me.rerere.ui.richtext.DiffView

/**
 * 服务端工具步骤（[UIMessagePart.ServerTool]）的可扩展渲染器，
 * 与官方客户端工具注册表 [ToolUIRegistry] 保持对称的分发架构。
 */
interface ServerToolUIRenderer {
    fun matches(tool: UIMessagePart.ServerTool): Boolean

    @Composable
    fun ChainOfThoughtScope.Render(tool: UIMessagePart.ServerTool)
}

/** Hermes 子 Agent 步骤渲染器（实时折叠、进度胶囊、文件芯片、轨迹尾部与结论）。 */
private object HermesSubagentServerToolRenderer : ServerToolUIRenderer {
    override fun matches(tool: UIMessagePart.ServerTool): Boolean =
        HermesToolMeta.isSubagent(tool)

    @Composable
    override fun ChainOfThoughtScope.Render(tool: UIMessagePart.ServerTool) {
        HermesSubagentStep(tool)
    }
}

/**
 * 默认服务端工具卡片渲染器：
 * - 普通工具默认折叠，失败自动标红并展开；
 * - 命中文件变更（`patch` / 覆盖式 `write_file` / 携带 `inline_diff`）时内联展示红减绿增的行级 [DiffView] 与增删统计，
 *   点击卡片展开完整 Diff 与原始入参/结果；
 * - 进度 / 耗时胶囊、长输出折叠与一键复制。
 */
private object DefaultServerToolRenderer : ServerToolUIRenderer {
    private const val INLINE_DIFF_PREVIEW_MAX_LINES = 12

    override fun matches(tool: UIMessagePart.ServerTool): Boolean = true

    @Composable
    override fun ChainOfThoughtScope.Render(tool: UIMessagePart.ServerTool) {
        val loading = !tool.isFinished
        val failed = tool.status == ServerToolStatus.FAILED
        val kind = remember(tool.toolName, tool.metadata) {
            HermesToolMeta.classifyToolKind(tool.toolName, tool.metadata)
        }
        val color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
        var expanded by remember(tool.toolCallId) { mutableStateOf(false) }
        val (headline, detail) = remember(tool) { HermesToolMeta.extractHeadline(tool) }
        val progressText = remember(tool.metadata) {
            (tool.metadata?.get(HermesToolMeta.KEY_PROGRESS_TEXT) as? JsonPrimitive)
                ?.contentOrNull?.takeIf { it.isNotBlank() }
        }
        val durationText = remember(tool.metadata) { HermesToolMeta.formatDuration(tool.metadata) }
        val resolvedDiff = remember(tool) { resolveServerToolDiff(tool) }
        val badgeText = when {
            loading && progressText != null -> progressText
            !loading && durationText != null -> durationText
            failed -> "失败"
            else -> null
        }
        val stepIcon = when {
            failed -> HugeIcons.Cancel01
            resolvedDiff != null -> HugeIcons.FileEdit
            kind == HermesToolKind.TERMINAL -> HugeIcons.ComputerTerminal01
            kind == HermesToolKind.SEARCH -> HugeIcons.GlobalSearch
            kind == HermesToolKind.FILE -> HugeIcons.File02
            kind == HermesToolKind.SKILL -> HugeIcons.Sparkles
            kind == HermesToolKind.MEMORY -> HugeIcons.Brain02
            kind == HermesToolKind.APPROVAL -> HugeIcons.Tick01
            else -> HugeIcons.Tools
        }
        val hasContent = tool.input != null || tool.output != null || resolvedDiff != null
        ControlledChainOfThoughtStep(
            expanded = expanded,
            onExpandedChange = { expanded = it },
            contentVisible = expanded || resolvedDiff != null,
            icon = {
                if (loading) {
                    DotLoading(size = 10.dp)
                } else {
                    Icon(
                        imageVector = stepIcon,
                        contentDescription = if (failed) "Failed" else "Succeeded",
                        modifier = Modifier.size(16.dp),
                        tint = color,
                    )
                }
            },
            label = {
                Text(
                    text = if (detail.isNullOrBlank()) headline else "$headline · $detail",
                    style = MaterialTheme.typography.titleSmall,
                    color = color,
                    modifier = Modifier.shimmer(isLoading = loading),
                    maxLines = if (expanded) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            extra = if (resolvedDiff == null && badgeText == null) null else {
                {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        resolvedDiff?.let { diff ->
                            Text(
                                text = "+${diff.stats.additions}",
                                style = MaterialTheme.typography.labelSmall,
                                color = DiffAddedColor,
                            )
                            Text(
                                text = "-${diff.stats.deletions}",
                                style = MaterialTheme.typography.labelSmall,
                                color = DiffRemovedColor,
                            )
                        }
                        badgeText?.let { badge ->
                            HermesToolBadge(text = badge, isError = failed)
                        }
                    }
                }
            },
            content = if (!hasContent) null else {
                {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        resolvedDiff?.let { diff ->
                            ServerToolDiffBlock(
                                diff = diff,
                                expanded = expanded,
                                previewMaxLines = INLINE_DIFF_PREVIEW_MAX_LINES,
                            )
                        }
                        if (expanded) {
                            tool.input?.let { input ->
                                HermesToolCodeBlock(
                                    label = stringResource(R.string.chat_message_usage_input),
                                    text = remember(input) { formatServerToolValue(input) },
                                )
                            }
                            tool.output?.let { output ->
                                HermesToolCodeBlock(
                                    label = stringResource(R.string.chat_message_tool_call_result),
                                    text = remember(output) { formatServerToolValue(output) },
                                    isError = failed,
                                )
                            }
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun ServerToolDiffBlock(
    diff: ServerToolDiff,
    expanded: Boolean,
    previewMaxLines: Int,
) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "变更预览",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "+${diff.stats.additions}",
                        style = MaterialTheme.typography.labelSmall,
                        color = DiffAddedColor,
                    )
                    Text(
                        text = "-${diff.stats.deletions}",
                        style = MaterialTheme.typography.labelSmall,
                        color = DiffRemovedColor,
                    )
                }
                IconButton(
                    onClick = {
                        context.writeClipboardText(diff.unifiedDiff)
                        Toast.makeText(context, "已复制变更预览", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.size(24.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Copy01,
                        contentDescription = "复制变更预览",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (expanded) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    DiffView(
                        diff = diff.unifiedDiff,
                        modifier = Modifier.fillMaxWidth(),
                        showFileHeader = true,
                    )
                }
            } else {
                DiffView(
                    diff = diff.unifiedDiff,
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = previewMaxLines,
                    showFileHeader = false,
                )
            }
        }
    }
}

/** 服务端工具渲染器注册表，按注册顺序匹配，未命中专用渲染器时回退到 [DefaultServerToolRenderer]。 */
object ServerToolUIRegistry {
    private val renderers: List<ServerToolUIRenderer> = listOf(
        HermesSubagentServerToolRenderer,
    )

    fun resolve(tool: UIMessagePart.ServerTool): ServerToolUIRenderer =
        renderers.firstOrNull { it.matches(tool) } ?: DefaultServerToolRenderer
}
