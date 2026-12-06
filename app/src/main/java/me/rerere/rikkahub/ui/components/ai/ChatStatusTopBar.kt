package me.rerere.rikkahub.ui.components.ai

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.ai.provider.providers.hermes.HermesProcess
import me.rerere.ai.provider.providers.hermes.HermesProcessStatus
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
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.service.BackgroundShellTask
import me.rerere.ui.components.DotLoading

// 与顶部 TopAppBar 内 48dp 汉堡胶囊及输入栏视觉等高（整条 52dp = 40dp 胶囊 + 上下各 6dp）
private val STATUS_BAR_MIN_HEIGHT = 52.dp
private val STATUS_CHIP_MIN_HEIGHT = 40.dp
private val STATUS_CHIP_ICON_SIZE = 16.dp
private val STATUS_CHIP_CORNER_RADIUS = 28.dp

/**
 * 中屏顶部常驻状态条上的四个位（从左到右固定顺序）：
 * 上下文用量、待办进度、后台任务、子代理。
 *
 * 每个位点开后在它下方浮出面板（Popup，不占布局高度，聊天列表不跟着动）。
 */
enum class ChatStatusPanel {
    USAGE,
    TODO,
    BACKGROUND,
    SUBAGENT,
}

enum class ChatStatusSlotTone {
    NORMAL,
    ACTIVE,
    WARNING,
    ERROR,
}

data class ChatStatusTopSlot(
    val panel: ChatStatusPanel,
    val label: String,
    val badge: String,
    val enabled: Boolean,
    val tone: ChatStatusSlotTone = ChatStatusSlotTone.NORMAL,
)

data class ChatRunningSubagent(
    val id: String,
    val info: HermesSubagentInfo,
)

data class ExternalAgentProcess(
    val process: HermesProcess,
    val uptimeSeconds: Long?,
    val sampledAtMillis: Long?,
)

// 服务端 SubagentStatus（tui_gateway/contracts/common.py）仅 queued / running 为非终态，
// completed / failed / error / timeout / interrupted 均属 TERMINAL_SUBAGENT_STATUSES。
private val RUNNING_SUBAGENT_STATUSES = setOf("running", "queued")

/**
 * 提取当前会话中仍在运行的子 Agent（仅运行/排队态展示；全部结束后数量归零）。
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
            val running = part.status == ServerToolStatus.IN_PROGRESS &&
                normalizedStatus != null &&
                normalizedStatus in RUNNING_SUBAGENT_STATUSES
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
 * 组装顶部状态条的四个位：位置固定，只展示「图标 + 数字」，没内容时显示零值并置灰（不隐藏），避免宽度跳动。
 */
fun buildChatStatusTopSlots(
    metrics: HermesSessionMetrics?,
    todoState: HermesTodoState?,
    backgroundTasks: List<BackgroundShellTask>,
    runningSubagents: List<ChatRunningSubagent>,
): List<ChatStatusTopSlot> = buildStatusTopSlots(
    metrics,
    todoState,
    backgroundTasks.map { BackgroundTaskUi.Local(it) },
    runningSubagents,
)

private fun buildStatusTopSlots(
    metrics: HermesSessionMetrics?,
    todoState: HermesTodoState?,
    backgroundTasks: List<BackgroundTaskUi>,
    runningSubagents: List<ChatRunningSubagent>,
    externalAgents: List<ExternalAgentProcess> = emptyList(),
    countAllBackgroundTasks: Boolean = false,
): List<ChatStatusTopSlot> = listOf(
    buildUsageSlot(metrics),
    buildTodoSlot(todoState),
    buildBackgroundSlot(backgroundTasks, countAllBackgroundTasks),
    buildSubagentSlot(runningSubagents, externalAgents),
)

private fun buildUsageSlot(metrics: HermesSessionMetrics?): ChatStatusTopSlot {
    val pct = metrics?.effectiveContextPercent
    val badge = pct?.let { "$it%" }
        ?: metrics?.totalTokens?.takeIf { it > 0L }?.let { HermesSessionMetrics.formatTokens(it) }
        ?: "0%"
    val tone = when {
        pct == null -> ChatStatusSlotTone.NORMAL
        pct >= 90 -> ChatStatusSlotTone.ERROR
        pct >= 75 -> ChatStatusSlotTone.WARNING
        else -> ChatStatusSlotTone.NORMAL
    }
    return ChatStatusTopSlot(
        panel = ChatStatusPanel.USAGE,
        label = "上下文用量",
        badge = badge,
        enabled = metrics != null && metrics.hasAnyInfo,
        tone = tone,
    )
}

private fun formatCompactCount(count: Int): String = when {
    count < 1_000 -> count.toString()
    count < 10_000 -> {
        val tenths = count / 100
        val whole = tenths / 10
        val frac = tenths % 10
        if (frac == 0) "${whole}k" else "$whole.${frac}k"
    }

    count < 1_000_000 -> "${count / 1_000}k"
    else -> "${count / 1_000_000}M"
}

private fun buildTodoSlot(todoState: HermesTodoState?): ChatStatusTopSlot {
    val items = todoState?.items.orEmpty()
    val hasItems = items.isNotEmpty()
    val completed = todoState?.completedCount ?: 0
    val running = items.any { it.status == HermesTodoStatus.IN_PROGRESS }
    return ChatStatusTopSlot(
        panel = ChatStatusPanel.TODO,
        label = "待办",
        badge = "${formatCompactCount(completed)}/${formatCompactCount(items.size)}",
        enabled = hasItems,
        tone = if (running) ChatStatusSlotTone.ACTIVE else ChatStatusSlotTone.NORMAL,
    )
}

private fun buildBackgroundSlot(
    tasks: List<BackgroundTaskUi>,
    @Suppress("UNUSED_PARAMETER") countAllTasks: Boolean,
): ChatStatusTopSlot {
    val runningCount = tasks.count { it.status == BackgroundTaskStatus.RUNNING }
    return ChatStatusTopSlot(
        panel = ChatStatusPanel.BACKGROUND,
        label = "后台任务",
        badge = formatCompactCount(runningCount),
        enabled = runningCount > 0,
        tone = if (runningCount > 0) ChatStatusSlotTone.ACTIVE else ChatStatusSlotTone.NORMAL,
    )
}

private fun buildSubagentSlot(
    subagents: List<ChatRunningSubagent>,
    externalAgents: List<ExternalAgentProcess>,
): ChatStatusTopSlot {
    val runningSubagentCount = subagents.count {
        val status = it.info.status?.lowercase()
        status != null && status in RUNNING_SUBAGENT_STATUSES
    }
    val runningExternalCount = externalAgents.count { it.process.status == HermesProcessStatus.RUNNING }
    val total = runningSubagentCount + runningExternalCount
    return ChatStatusTopSlot(
        panel = ChatStatusPanel.SUBAGENT,
        label = "子代理",
        badge = formatCompactCount(total),
        enabled = total > 0,
        tone = if (total > 0) ChatStatusSlotTone.ACTIVE else ChatStatusSlotTone.NORMAL,
    )
}

/**
 * 中屏顶部（TopBar 下方）那条常驻状态条。
 */
@Composable
fun ChatStatusTopBar(
    metrics: HermesSessionMetrics?,
    todoState: HermesTodoState?,
    backgroundTasks: List<BackgroundTaskUi>,
    runningSubagents: List<ChatRunningSubagent>,
    expandedPanel: ChatStatusPanel?,
    onExpandedPanelChange: (ChatStatusPanel?) -> Unit,
    onStopBackgroundTask: suspend (BackgroundTaskUi) -> String?,
    onOpenBackgroundTasksSheet: () -> Unit,
    modifier: Modifier = Modifier,
    externalAgents: List<ExternalAgentProcess> = emptyList(),
) {
    val slots = remember(metrics, todoState, backgroundTasks, runningSubagents, externalAgents) {
        buildStatusTopSlots(
            metrics = metrics,
            todoState = todoState,
            backgroundTasks = backgroundTasks,
            runningSubagents = runningSubagents,
            externalAgents = externalAgents,
            countAllBackgroundTasks = true,
        )
    }

    BackHandler(enabled = expandedPanel != null) {
        onExpandedPanelChange(null)
    }

    var barHeightPx by remember { mutableIntStateOf(0) }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val panelWidth = (maxWidth - 24.dp).coerceAtMost(420.dp)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = STATUS_BAR_MIN_HEIGHT)
                .onGloballyPositioned { coordinates -> barHeightPx = coordinates.size.height }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            slots.forEach { slot ->
                ChatStatusSlotChip(
                    slot = slot,
                    selected = expandedPanel == slot.panel && (slot.panel != ChatStatusPanel.BACKGROUND || slot.enabled),
                    onClick = {
                        onExpandedPanelChange(if (expandedPanel == slot.panel) null else slot.panel)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        val activePanel = expandedPanel
        if (activePanel != null) {
            Popup(
                alignment = Alignment.TopStart,
                offset = IntOffset(0, barHeightPx),
                onDismissRequest = { onExpandedPanelChange(null) },
                properties = PopupProperties(focusable = true),
            ) {
                Surface(
                    modifier = Modifier
                        .width(panelWidth)
                        .heightIn(max = 360.dp),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    tonalElevation = 3.dp,
                    shadowElevation = 8.dp,
                ) {
                    StatusPanelContent(
                        panel = activePanel,
                        metrics = metrics,
                        todoState = todoState,
                        backgroundTasks = backgroundTasks,
                        runningSubagents = runningSubagents,
                        externalAgents = externalAgents,
                        onStopBackgroundTask = onStopBackgroundTask,
                        onOpenBackgroundTasksSheet = {
                            onExpandedPanelChange(null)
                            onOpenBackgroundTasksSheet()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusPanelContent(
    panel: ChatStatusPanel,
    metrics: HermesSessionMetrics?,
    todoState: HermesTodoState?,
    backgroundTasks: List<BackgroundTaskUi>,
    runningSubagents: List<ChatRunningSubagent>,
    externalAgents: List<ExternalAgentProcess>,
    onStopBackgroundTask: suspend (BackgroundTaskUi) -> String?,
    onOpenBackgroundTasksSheet: () -> Unit,
) {
    when (panel) {
        ChatStatusPanel.USAGE -> metrics?.let { StatusUsagePanelContent(metrics = it) }

        ChatStatusPanel.TODO -> todoState?.let { StatusTodoPanelContent(todoState = it) }

        ChatStatusPanel.BACKGROUND -> StatusBackgroundTasksPanelContent(
            tasks = backgroundTasks,
            onStopTask = onStopBackgroundTask,
            onOpenFullSheet = onOpenBackgroundTasksSheet,
        )

        ChatStatusPanel.SUBAGENT -> StatusSubagentPanelContent(runningSubagents, externalAgents, onStopBackgroundTask)
    }
}

@Composable
private fun ChatStatusSlotChip(
    slot: ChatStatusTopSlot,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val enabled = slot.enabled
    val disabledColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    val contentColor = when {
        !enabled -> disabledColor
        selected -> MaterialTheme.colorScheme.onSecondaryContainer
        slot.tone == ChatStatusSlotTone.ERROR -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val iconTint = when {
        !enabled -> disabledColor
        selected -> MaterialTheme.colorScheme.onSecondaryContainer
        slot.tone == ChatStatusSlotTone.ERROR -> MaterialTheme.colorScheme.error
        slot.tone == ChatStatusSlotTone.WARNING -> MaterialTheme.colorScheme.tertiary
        slot.tone == ChatStatusSlotTone.ACTIVE -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val containerColor = when {
        selected -> MaterialTheme.colorScheme.secondaryContainer
        slot.tone == ChatStatusSlotTone.ERROR -> MaterialTheme.colorScheme.errorContainer
        !enabled -> MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.6f)
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    val border = when {
        selected || slot.tone == ChatStatusSlotTone.ERROR -> null
        else -> BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (enabled) 0.5f else 0.28f),
        )
    }
    val desc = buildString {
        append(slot.label)
        append(' ')
        append(slot.badge)
        if (!enabled) append("（无内容）")
    }
    val shape = RoundedCornerShape(STATUS_CHIP_CORNER_RADIUS)

    Surface(
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = border,
        modifier = modifier
            .heightIn(min = STATUS_CHIP_MIN_HEIGHT)
            .clip(shape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .semantics { contentDescription = desc },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        ) {
            Icon(
                imageVector = slot.panel.icon(),
                contentDescription = null,
                modifier = Modifier.size(STATUS_CHIP_ICON_SIZE),
                tint = iconTint,
            )
            Text(
                text = slot.badge,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatusTodoPanelContent(todoState: HermesTodoState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 320.dp)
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
    tasks: List<BackgroundTaskUi>,
    onStopTask: suspend (BackgroundTaskUi) -> String?,
    onOpenFullSheet: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    var stopError by remember { mutableStateOf<String?>(null) }
    val runningCount = tasks.count { it.status == BackgroundTaskStatus.RUNNING }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 320.dp)
            .verticalScroll(scrollState)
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
            TextButton(onClick = onOpenFullSheet, enabled = tasks.isNotEmpty()) {
                Text("查看日志", style = MaterialTheme.typography.labelMedium)
            }
        }
        stopError?.let { error ->
            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (tasks.isEmpty()) {
            Text(
                text = stringResource(R.string.background_tasks_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
                    if (task.status == BackgroundTaskStatus.RUNNING) {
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
                    if (task is BackgroundTaskUi.Remote) {
                        Text(
                            text = task.statusText(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (task.status == BackgroundTaskStatus.RUNNING) {
                        IconButton(
                            onClick = {
                                scope.launch {
                                    val error = onStopTask(task)
                                    stopError = error
                                    if (error != null) scrollState.scrollTo(0)
                                }
                            },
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
private fun StatusSubagentPanelContent(
    subagents: List<ChatRunningSubagent>,
    externalAgents: List<ExternalAgentProcess>,
    onStopTask: suspend (BackgroundTaskUi) -> String?,
) {
    val runningCount = subagents.size + externalAgents.count { it.process.status == HermesProcessStatus.RUNNING }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 320.dp)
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
                    text = "运行中 $runningCount",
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
        externalAgents.asReversed().forEach { agent ->
            key(agent.process.session_id) {
                ExternalAgentProcessCard(agent, onStopTask)
            }
        }
    }
}

@Composable
private fun ExternalAgentProcessCard(agent: ExternalAgentProcess, onStopTask: suspend (BackgroundTaskUi) -> String?) {
    val process = agent.process
    val task = process.toBackgroundTaskUi()
    val scopedUptime = process.uptime_seconds?.takeIf { it >= 0 }
    val sampledUptime = agent.uptimeSeconds
    val sampledAt = agent.sampledAtMillis
    val running = process.status == HermesProcessStatus.RUNNING
    val scope = rememberCoroutineScope()
    var stopError by remember { mutableStateOf<String?>(null) }
    val uptime by produceState(scopedUptime ?: sampledUptime, scopedUptime, sampledUptime, sampledAt to running) {
        value = scopedUptime ?: sampledUptime
        if (scopedUptime == null && sampledUptime != null && sampledAt != null && running) {
            while (true) {
                value = sampledUptime + (SystemClock.elapsedRealtime() - sampledAt) / 1_000L
                delay(1_000L)
            }
        }
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = task.command,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f),
                )
                if (running) {
                    IconButton(onClick = { scope.launch { stopError = onStopTask(task) } }) {
                        Icon(
                            imageVector = HugeIcons.StopCircle,
                            contentDescription = "停止外部代理",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            Text(
                text = "${task.statusText()} · ${uptime?.let { "$it 秒" } ?: "时长未知"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = task.outputTail?.takeIf { it.isNotBlank() } ?: stringResource(R.string.background_tasks_no_output),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            stopError?.let { error ->
                Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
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
            .verticalScroll(rememberScrollState())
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
    ChatStatusPanel.USAGE -> HugeIcons.DashboardSpeed02
    ChatStatusPanel.TODO -> HugeIcons.CheckList
    ChatStatusPanel.BACKGROUND -> HugeIcons.ComputerTerminal01
    ChatStatusPanel.SUBAGENT -> HugeIcons.AiBrain01
}
