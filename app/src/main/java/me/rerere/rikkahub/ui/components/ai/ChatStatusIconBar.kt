package me.rerere.rikkahub.ui.components.ai

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rerere.ai.provider.providers.hermes.HermesSessionMetrics
import me.rerere.ai.provider.providers.hermes.HermesSubagentInfo
import me.rerere.ai.provider.providers.hermes.HermesTodoItem
import me.rerere.ai.provider.providers.hermes.HermesTodoState
import me.rerere.ai.provider.providers.hermes.HermesTodoStatus
import me.rerere.ai.provider.providers.hermes.HermesToolMeta
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AiBrain01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.ComputerTerminal01
import me.rerere.hugeicons.stroke.DashboardSpeed02
import me.rerere.hugeicons.stroke.Hourglass
import me.rerere.hugeicons.stroke.StopCircle
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.service.BackgroundShellStatus
import me.rerere.rikkahub.service.BackgroundShellTask
import me.rerere.ui.components.DotLoading

enum class ChatStatusPanel {
    TODO,
    BACKGROUND,
    SUBAGENT,
    USAGE,
}

data class ChatRunningSubagent(
    val id: String,
    val info: HermesSubagentInfo,
)

data class ChatStatusBarIconItem(
    val panel: ChatStatusPanel,
    val label: String,
    val badge: String?,
    val isActiveStatus: Boolean = false,
    val isWarning: Boolean = false,
    val isError: Boolean = false,
)

private val RUNNING_SUBAGENT_STATUSES = setOf("running", "queued", "in_progress", "starting")

/**
 * 提取当前会话中仍在运行的子 Agent（仅运行/排队态展示；全部结束后不显示子 Agent 图标）。
 */
fun extractRunningSubagents(conversation: Conversation): List<ChatRunningSubagent> {
    val result = mutableListOf<ChatRunningSubagent>()
    for (node in conversation.messageNodes) {
        val message = node.messages.getOrNull(node.selectIndex) ?: continue
        message.parts.forEachIndexed { index, part ->
            if (part !is UIMessagePart.ServerTool) return@forEachIndexed
            if (!HermesToolMeta.isSubagent(part)) return@forEachIndexed
            val info = HermesToolMeta.extractSubagentInfo(part)
            val normalizedStatus = info.status?.lowercase()
            val running = part.status == ServerToolStatus.IN_PROGRESS ||
                (normalizedStatus != null && normalizedStatus in RUNNING_SUBAGENT_STATUSES)
            if (!running) return@forEachIndexed
            result.add(
                ChatRunningSubagent(
                    id = part.toolCallId.ifBlank { "${message.id}:$index" },
                    info = info,
                ),
            )
        }
    }
    return result
}

/**
 * 按固定从左到右顺序组装底部状态图标栏：任务清单、后台任务、子 agent、用量。
 * 仅有内容时才显示对应图标。
 */
fun buildChatStatusBarItems(
    todoState: HermesTodoState?,
    backgroundTasks: List<BackgroundShellTask>,
    runningSubagents: List<ChatRunningSubagent>,
    metrics: HermesSessionMetrics?,
): List<ChatStatusBarIconItem> = buildList {
    if (todoState != null && !todoState.isEmpty) {
        add(
            ChatStatusBarIconItem(
                panel = ChatStatusPanel.TODO,
                label = "任务清单",
                badge = "${todoState.completedCount}/${todoState.items.size}",
                isActiveStatus = todoState.items.any { it.status == HermesTodoStatus.IN_PROGRESS },
            ),
        )
    }

    if (backgroundTasks.isNotEmpty()) {
        val runningCount = backgroundTasks.count { it.status == BackgroundShellStatus.RUNNING }
        add(
            ChatStatusBarIconItem(
                panel = ChatStatusPanel.BACKGROUND,
                label = "后台任务",
                badge = if (runningCount > 0) "$runningCount" else "${backgroundTasks.size}",
                isActiveStatus = runningCount > 0,
            ),
        )
    }

    if (runningSubagents.isNotEmpty()) {
        add(
            ChatStatusBarIconItem(
                panel = ChatStatusPanel.SUBAGENT,
                label = "子 Agent",
                badge = "${runningSubagents.size}",
                isActiveStatus = true,
            ),
        )
    }

    if (metrics != null && metrics.hasAnyInfo) {
        val pct = metrics.effectiveContextPercent
        val badge = pct?.let { "$it%" }
            ?: metrics.totalTokens?.takeIf { it > 0L }?.let { HermesSessionMetrics.formatTokens(it) }
        add(
            ChatStatusBarIconItem(
                panel = ChatStatusPanel.USAGE,
                label = "用量",
                badge = badge,
                isWarning = (pct ?: 0) in 75..89,
                isError = (pct ?: 0) >= 90,
            ),
        )
    }
}

@Composable
fun ChatStatusIconBar(
    todoState: HermesTodoState?,
    backgroundTasks: List<BackgroundShellTask>,
    runningSubagents: List<ChatRunningSubagent>,
    metrics: HermesSessionMetrics?,
    expandedPanel: ChatStatusPanel?,
    onExpandedPanelChange: (ChatStatusPanel?) -> Unit,
    onStopBackgroundTask: suspend (String) -> Unit,
    onOpenBackgroundTasksSheet: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = remember(todoState, backgroundTasks, runningSubagents, metrics) {
        buildChatStatusBarItems(
            todoState = todoState,
            backgroundTasks = backgroundTasks,
            runningSubagents = runningSubagents,
            metrics = metrics,
        )
    }

    LaunchedEffect(items, expandedPanel) {
        if (expandedPanel != null && items.none { it.panel == expandedPanel }) {
            onExpandedPanelChange(null)
        }
    }

    if (items.isEmpty()) return

    BackHandler(enabled = expandedPanel != null) {
        onExpandedPanelChange(null)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { item ->
                val selected = expandedPanel == item.panel
                StatusBarIconChip(
                    item = item,
                    selected = selected,
                    onClick = {
                        onExpandedPanelChange(if (selected) null else item.panel)
                    },
                )
            }
        }

        AnimatedVisibility(
            visible = expandedPanel != null,
            enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
            exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
        ) {
            val activePanel = expandedPanel ?: return@AnimatedVisibility
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                when (activePanel) {
                    ChatStatusPanel.TODO -> todoState?.let {
                        StatusTodoPanelContent(todoState = it)
                    }

                    ChatStatusPanel.BACKGROUND -> StatusBackgroundTasksPanelContent(
                        tasks = backgroundTasks,
                        onStopTask = onStopBackgroundTask,
                        onOpenFullSheet = {
                            onExpandedPanelChange(null)
                            onOpenBackgroundTasksSheet()
                        },
                    )

                    ChatStatusPanel.SUBAGENT -> StatusSubagentPanelContent(
                        subagents = runningSubagents,
                    )

                    ChatStatusPanel.USAGE -> metrics?.let {
                        StatusUsagePanelContent(metrics = it)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBarIconChip(
    item: ChatStatusBarIconItem,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val containerColor = when {
        item.isError -> MaterialTheme.colorScheme.errorContainer
        selected -> MaterialTheme.colorScheme.secondaryContainer
        item.isWarning -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when {
        item.isError -> MaterialTheme.colorScheme.onErrorContainer
        selected -> MaterialTheme.colorScheme.onSecondaryContainer
        item.isWarning -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val iconTint = when {
        item.isError -> MaterialTheme.colorScheme.error
        selected -> MaterialTheme.colorScheme.onSecondaryContainer
        item.isWarning -> MaterialTheme.colorScheme.tertiary
        item.isActiveStatus -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val desc = buildString {
        append(item.label)
        item.badge?.let { append(" $it") }
    }

    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier.semantics { contentDescription = desc },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = item.panel.icon(),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = iconTint,
            )
            item.badge?.takeIf { it.isNotBlank() }?.let { badge ->
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun StatusTodoPanelContent(todoState: HermesTodoState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "任务清单",
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Text(
                    text = "${todoState.completedCount}/${todoState.items.size}",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        todoState.items.forEach { item ->
            StatusTodoRow(item)
        }
    }
}

@Composable
private fun StatusTodoRow(item: HermesTodoItem) {
    val startPad = if (!item.parent.isNullOrBlank()) 18.dp else 2.dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = startPad, top = 2.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (item.status) {
            HermesTodoStatus.COMPLETED -> Icon(
                imageVector = HugeIcons.Tick01,
                contentDescription = "已完成",
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.primary,
            )

            HermesTodoStatus.IN_PROGRESS -> DotLoading(size = 8.dp)
            HermesTodoStatus.PENDING -> Icon(
                imageVector = HugeIcons.Hourglass,
                contentDescription = "待执行",
                modifier = Modifier.size(13.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HermesTodoStatus.CANCELLED -> Icon(
                imageVector = HugeIcons.Cancel01,
                contentDescription = "已取消",
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.outline,
            )
        }
        val textColor = when (item.status) {
            HermesTodoStatus.IN_PROGRESS -> MaterialTheme.colorScheme.onSurface
            HermesTodoStatus.COMPLETED -> MaterialTheme.colorScheme.onSurfaceVariant
            HermesTodoStatus.PENDING -> MaterialTheme.colorScheme.onSurface
            HermesTodoStatus.CANCELLED -> MaterialTheme.colorScheme.outline
        }
        Text(
            text = item.content,
            style = MaterialTheme.typography.bodySmall,
            color = textColor,
            textDecoration = if (item.status == HermesTodoStatus.CANCELLED || item.status == HermesTodoStatus.COMPLETED) {
                TextDecoration.LineThrough
            } else {
                TextDecoration.None
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StatusBackgroundTasksPanelContent(
    tasks: List<BackgroundShellTask>,
    onStopTask: suspend (String) -> Unit,
    onOpenFullSheet: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val runningCount = tasks.count { it.status == BackgroundShellStatus.RUNNING }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "后台任务（运行中 $runningCount / 共 ${tasks.size}）",
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            TextButton(onClick = onOpenFullSheet) {
                Text("查看日志", style = MaterialTheme.typography.labelMedium)
            }
        }
        tasks.asReversed().forEach { task ->
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (task.status == BackgroundShellStatus.RUNNING) {
                        DotLoading(size = 8.dp)
                    } else {
                        Icon(
                            imageVector = HugeIcons.ComputerTerminal01,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = task.command.replace("\n", " ").trim(),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (task.status == BackgroundShellStatus.RUNNING) {
                        IconButton(
                            onClick = { scope.launch { onStopTask(task.id) } },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.StopCircle,
                                contentDescription = "停止后台任务",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusSubagentPanelContent(subagents: List<ChatRunningSubagent>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "子 Agent",
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Text(
                    text = "运行中 ${subagents.size}",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        subagents.forEach { item ->
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DotLoading(size = 8.dp)
                        Text(
                            text = item.info.goal,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    val detail = listOfNotNull(
                        item.info.model?.let(::shortHermesModelName),
                        item.info.currentTool?.takeIf { it.isNotBlank() }?.let { "当前：$it" },
                        item.info.toolCount?.takeIf { it > 0 }?.let { "已调用 $it 次" },
                    ).joinToString(" · ")
                    if (detail.isNotBlank()) {
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusUsagePanelContent(metrics: HermesSessionMetrics) {
    val modelLabel = remember(metrics.model) { shortHermesModelName(metrics.model) }
    val summary = remember(metrics) { formatHermesUsageSummary(metrics) }
    val pct = metrics.effectiveContextPercent
    val pctColor = when {
        pct == null -> MaterialTheme.colorScheme.primary
        pct >= 90 -> MaterialTheme.colorScheme.error
        pct >= 75 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = listOfNotNull(modelLabel, summary).joinToString(" · ").ifBlank { "会话用量" },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (pct != null) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = pctColor.copy(alpha = 0.14f),
                    contentColor = pctColor,
                ) {
                    Text(
                        text = "$pct%",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }

        if (pct != null) {
            LinearProgressIndicator(
                progress = { (pct / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = pctColor,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            metrics.model?.takeIf { it.isNotBlank() }?.let {
                StatusMetricPill("模型", it)
            }
            metrics.profileName?.takeIf { it.isNotBlank() }?.let {
                StatusMetricPill("Profile", it)
            }
            metrics.inputTokens?.let {
                StatusMetricPill("输入", HermesSessionMetrics.formatTokens(it))
            }
            metrics.outputTokens?.let {
                StatusMetricPill("输出", HermesSessionMetrics.formatTokens(it))
            }
            metrics.reasoningTokens?.takeIf { it > 0L }?.let {
                StatusMetricPill("推理", HermesSessionMetrics.formatTokens(it))
            }
            metrics.cacheHitPct?.let {
                StatusMetricPill("缓存命中", "$it%")
            }
            metrics.apiCalls?.takeIf { it > 0 }?.let {
                StatusMetricPill("调用", "${it} 次")
            }
            metrics.costUsd?.takeIf { it > 0.0 }?.let {
                StatusMetricPill("费用", HermesSessionMetrics.formatCost(it))
            }
            metrics.cwd?.takeIf { it.isNotBlank() }?.let { cwd ->
                val label = listOfNotNull(
                    cwd.substringAfterLast('/').ifBlank { cwd },
                    metrics.branch?.takeIf { it.isNotBlank() },
                ).joinToString(" @ ")
                StatusMetricPill("工作区", label)
            }
        }
    }
}

@Composable
private fun StatusMetricPill(label: String, value: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Text(
            text = "$label：$value",
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

private fun ChatStatusPanel.icon(): ImageVector = when (this) {
    ChatStatusPanel.TODO -> HugeIcons.CheckList
    ChatStatusPanel.BACKGROUND -> HugeIcons.ComputerTerminal01
    ChatStatusPanel.SUBAGENT -> HugeIcons.AiBrain01
    ChatStatusPanel.USAGE -> HugeIcons.DashboardSpeed02
}
