package me.rerere.rikkahub.ui.components.message.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import me.rerere.hugeicons.stroke.File02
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
import me.rerere.ui.components.DotLoading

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
 * - 默认折叠，失败自动标红并展开；
 * - 进度 / 耗时胶囊；
 * - 展开后展示入参、内联 Diff 变更预览、长输出折叠与一键复制。
 */
private object DefaultServerToolRenderer : ServerToolUIRenderer {
    override fun matches(tool: UIMessagePart.ServerTool): Boolean = true

    @Composable
    override fun ChainOfThoughtScope.Render(tool: UIMessagePart.ServerTool) {
        val loading = !tool.isFinished
        val failed = tool.status == ServerToolStatus.FAILED
        val kind = remember(tool.toolName, tool.metadata) {
            HermesToolMeta.classifyToolKind(tool.toolName, tool.metadata)
        }
        val color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
        var expanded by remember(tool.toolCallId, failed) { mutableStateOf(failed) }
        val (headline, detail) = remember(tool) { HermesToolMeta.extractHeadline(tool) }
        val progressText = remember(tool.metadata) {
            (tool.metadata?.get(HermesToolMeta.KEY_PROGRESS_TEXT) as? JsonPrimitive)
                ?.contentOrNull?.takeIf { it.isNotBlank() }
        }
        val durationText = remember(tool.metadata) { HermesToolMeta.formatDuration(tool.metadata) }
        val inlineDiff = remember(tool.metadata) {
            (tool.metadata?.get(HermesToolMeta.KEY_INLINE_DIFF) as? JsonPrimitive)
                ?.contentOrNull?.takeIf { it.isNotBlank() }
        }
        val badgeText = when {
            loading && progressText != null -> progressText
            !loading && durationText != null -> durationText
            else -> null
        }
        val stepIcon = when {
            failed -> HugeIcons.Cancel01
            kind == HermesToolKind.TERMINAL -> HugeIcons.ComputerTerminal01
            kind == HermesToolKind.SEARCH -> HugeIcons.GlobalSearch
            kind == HermesToolKind.FILE -> HugeIcons.File02
            kind == HermesToolKind.SKILL -> HugeIcons.Sparkles
            kind == HermesToolKind.MEMORY -> HugeIcons.Brain02
            kind == HermesToolKind.APPROVAL -> HugeIcons.Tick01
            else -> HugeIcons.Tools
        }
        ControlledChainOfThoughtStep(
            expanded = expanded,
            onExpandedChange = { expanded = it },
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
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            extra = badgeText?.let { badge ->
                {
                    HermesToolBadge(text = badge, isError = failed)
                }
            },
            content = if (tool.input == null && tool.output == null && inlineDiff == null) null else {
                {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        tool.input?.let { input ->
                            HermesToolCodeBlock(
                                label = stringResource(R.string.chat_message_usage_input),
                                text = remember(input) { formatServerToolValue(input) },
                            )
                        }
                        inlineDiff?.let { diff ->
                            HermesToolCodeBlock(
                                label = "变更预览",
                                text = diff,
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
            },
        )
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
