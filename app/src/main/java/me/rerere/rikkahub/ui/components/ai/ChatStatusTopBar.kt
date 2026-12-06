package me.rerere.rikkahub.ui.components.ai

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.launch
import me.rerere.ai.provider.providers.hermes.HermesConnectionState
import me.rerere.ai.provider.providers.hermes.HermesSessionMetrics
import me.rerere.ai.provider.providers.hermes.HermesSubagentInfo
import me.rerere.ai.provider.providers.hermes.HermesTodoItem
import me.rerere.ai.provider.providers.hermes.HermesTodoState
import me.rerere.ai.provider.providers.hermes.HermesTodoStatus
import me.rerere.ai.provider.providers.hermes.HermesToolMeta
import me.rerere.ai.provider.providers.hermes.hermesKanbanStatusLabel
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AiBrain01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.CloudServer
import me.rerere.hugeicons.stroke.ComputerTerminal01
import me.rerere.hugeicons.stroke.DashboardSpeed02
import me.rerere.hugeicons.stroke.Hourglass
import me.rerere.hugeicons.stroke.Layers01
import me.rerere.hugeicons.stroke.StopCircle
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.data.hermes.HermesKanbanUiState
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.service.BackgroundShellStatus
import me.rerere.rikkahub.service.BackgroundShellTask
import me.rerere.ui.components.DotLoading

/**
 * 中屏顶部常驻状态条上的六个位（从左到右固定顺序）：
 * 连接状态、上下文用量、待办进度、后台任务、子 Agent、看板任务。
 *
 * 每个位点开后在它下方浮出面板（Popup，不占布局高度，聊天列表不跟着动）。
 */
enum class ChatStatusPanel {
    CONNECTION,
    USAGE,
    TODO,
    BACKGROUND,
    SUBAGENT,
    KANBAN,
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
    val badge: String?,
    val enabled: Boolean,
    val tone: ChatStatusSlotTone = ChatStatusSlotTone.NORMAL,
)

data class ChatRunningSubagent(
    val id: String,
    val info: HermesSubagentInfo,
)

private val RUNNING_SUBAGENT_STATUSES = setOf("running", "queued", "in_progress", "starting")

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
 * 组装顶部状态条的六个位：位置固定，没内容时只置灰（不隐藏），避免宽度跳动。
 *
 * - 连接状态：永远有位；断线变红，点开面板里给重连。
 * - 上下文 / 待办 / 后台 / 子 Agent：没数据时置灰不可点。
 * - 看板：还没读到服务端结果前置灰；服务端没有该接口时仍可点开看提示。
 */
fun buildChatStatusTopSlots(
    connectionState: HermesConnectionState,
    metrics: HermesSessionMetrics?,
    todoState: HermesTodoState?,
    backgroundTasks: List<BackgroundShellTask>,
    runningSubagents: List<ChatRunningSubagent>,
    kanban: HermesKanbanUiState?,
): List<ChatStatusTopSlot> = listOf(
    buildConnectionSlot(connectionState, metrics, todoState),
    buildUsageSlot(metrics),
    buildTodoSlot(todoState),
    buildBackgroundSlot(backgroundTasks),
    buildSubagentSlot(runningSubagents),
    buildKanbanSlot(kanban),
)

private fun buildConnectionSlot(
    connectionState: HermesConnectionState,
    metrics: HermesSessionMetrics?,
    todoState: HermesTodoState?,
): ChatStatusTopSlot {
    val summary = buildHermesSessionStripSummary(connectionState, metrics, todoState)
    val tone = when {
        summary.isDisconnected -> ChatStatusSlotTone.ERROR
        summary.isConnecting -> ChatStatusSlotTone.ACTIVE
        else -> ChatStatusSlotTone.NORMAL
    }
    return ChatStatusTopSlot(
        panel = ChatStatusPanel.CONNECTION,
        label = summary.statusLabel,
        badge = null,
        enabled = true,
        tone = tone,
    )
}

private fun buildUsageSlot(metrics: HermesSessionMetrics?): ChatStatusTopSlot {
    val pct = metrics?.effectiveContextPercent
    val badge = pct?.let { "$it%" }
        ?: metrics?.totalTokens?.takeIf { it > 0L }?.let { HermesSessionMetrics.formatTokens(it) }
    val tone = when {
        pct == null -> ChatStatusSlotTone.NORMAL
        pct >= 90 -> ChatStatusSlotTone.ERROR
        pct >= 75 -> ChatStatusSlotTone.WARNING
        else -> ChatStatusSlotTone.NORMAL
    }
    return ChatStatusTopSlot(
        panel = ChatStatusPanel.USAGE,
        label = "上下文",
        badge = badge,
        enabled = metrics != null && metrics.hasAnyInfo,
        tone = tone,
    )
}

private fun buildTodoSlot(todoState: HermesTodoState?): ChatStatusTopSlot {
    val hasItems = todoState != null && !todoState.isEmpty
    val running = hasItems && todoState!!.items.any { it.status == HermesTodoStatus.IN_PROGRESS }
    return ChatStatusTopSlot(
        panel = ChatStatusPanel.TODO,
        label = "待办",
        badge = if (hasItems) "${todoState!!.completedCount}/${todoState.items.size}" else null,
        enabled = hasItems,
        tone = if (running) ChatStatusSlotTone.ACTIVE else ChatStatusSlotTone.NORMAL,
    )
}

private fun buildBackgroundSlot(tasks: List<BackgroundShellTask>): ChatStatusTopSlot {
    val runningCount = tasks.count { it.status == BackgroundShellStatus.RUNNING }
    return ChatStatusTopSlot(
        panel = ChatStatusPanel.BACKGROUND,
        label = "后台任务",
        badge = when {
            tasks.isEmpty() -> null
            runningCount > 0 -> "$runningCount"
            else -> "${tasks.size}"
        },
        enabled = tasks.isNotEmpty(),
        tone = if (runningCount > 0) ChatStatusSlotTone.ACTIVE else ChatStatusSlotTone.NORMAL,
    )
}

private fun buildSubagentSlot(subagents: List<ChatRunningSubagent>): ChatStatusTopSlot = ChatStatusTopSlot(
    panel = ChatStatusPanel.SUBAGENT,
    label = "子 Agent",
    badge = if (subagents.isEmpty()) null else "${subagents.size}",
    enabled = subagents.isNotEmpty(),
    tone = if (subagents.isEmpty()) ChatStatusSlotTone.NORMAL else ChatStatusSlotTone.ACTIVE,
)

private fun buildKanbanSlot(kanban: HermesKanbanUiState?): ChatStatusTopSlot {
    val count = kanban?.taskCount ?: 0
    val running = kanban?.runningCount ?: 0
    return ChatStatusTopSlot(
        panel = ChatStatusPanel.KANBAN,
        label = "看板",
        badge = "$count",
        // 还没问过服务端前置灰；问过之后即使服务端不支持也让点开看说明。
        enabled = kanban?.supported != null,
        tone = if (running > 0) ChatStatusSlotTone.ACTIVE else ChatStatusSlotTone.NORMAL,
    )
}

/**
 * 中屏顶部（TopBar 下方）那条常驻状态条。连接正常时也在，不隐藏。
 */
@Composable
fun ChatStatusTopBar(
    connectionState: HermesConnectionState,
    metrics: HermesSessionMetrics?,
    todoState: HermesTodoState?,
    backgroundTasks: List<BackgroundShellTask>,
    runningSubagents: List<ChatRunningSubagent>,
    kanban: HermesKanbanUiState?,
    expandedPanel: ChatStatusPanel?,
    onExpandedPanelChange: (ChatStatusPanel?) -> Unit,
    onRetryConnect: () -> Unit,
    onStopBackgroundTask: suspend (String) -> Unit,
    onOpenBackgroundTasksSheet: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val slots = remember(connectionState, metrics, todoState, backgroundTasks, runningSubagents, kanban) {
        buildChatStatusTopSlots(
            connectionState = connectionState,
            metrics = metrics,
            todoState = todoState,
            backgroundTasks = backgroundTasks,
            runningSubagents = runningSubagents,
            kanban = kanban,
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
                .padding(start = 12.dp, end = 12.dp, bottom = 2.dp)
                .onGloballyPositioned { coordinates -> barHeightPx = coordinates.size.height },
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            slots.forEach { slot ->
                ChatStatusSlotChip(
                    slot = slot,
                    selected = expandedPanel == slot.panel,
                    onClick = {
                        onExpandedPanelChange(if (expandedPanel == slot.panel) null else slot.panel)
                    },
                )
            }
            Spacer(Modifier.weight(1f))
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
                        connectionState = connectionState,
                        metrics = metrics,
                        todoState = todoState,
                        backgroundTasks = backgroundTasks,
                        runningSubagents = runningSubagents,
                        kanban = kanban,
                        onRetryConnect = onRetryConnect,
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
    connectionState: HermesConnectionState,
    metrics: HermesSessionMetrics?,
    todoState: HermesTodoState?,
    backgroundTasks: List<BackgroundShellTask>,
    runningSubagents: List<ChatRunningSubagent>,
    kanban: HermesKanbanUiState?,
    onRetryConnect: () -> Unit,
    onStopBackgroundTask: suspend (String) -> Unit,
    onOpenBackgroundTasksSheet: () -> Unit,
) {
    when (panel) {
        ChatStatusPanel.CONNECTION -> StatusConnectionPanelContent(
            connectionState = connectionState,
            metrics = metrics,
            todoState = todoState,
            onRetryConnect = onRetryConnect,
        )

        ChatStatusPanel.USAGE -> metrics?.let { StatusUsagePanelContent(metrics = it) }

        ChatStatusPanel.TODO -> todoState?.let { StatusTodoPanelContent(todoState = it) }

        ChatStatusPanel.BACKGROUND -> StatusBackgroundTasksPanelContent(
            tasks = backgroundTasks,
            onStopTask = onStopBackgroundTask,
            onOpenFullSheet = onOpenBackgroundTasksSheet,
        )

        ChatStatusPanel.SUBAGENT -> StatusSubagentPanelContent(subagents = runningSubagents)

        ChatStatusPanel.KANBAN -> StatusKanbanPanelContent(kanban = kanban)
    }
}

@Composable
private fun ChatStatusSlotChip(
    slot: ChatStatusTopSlot,
    selected: Boolean,
    onClick: () -> Unit,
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
        !enabled -> MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.5f)
        else -> MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.9f)
    }
    val desc = buildString {
        append(slot.label)
        slot.badge?.let { append(" $it") }
        if (!enabled) append("（无内容）")
    }
    val shape = RoundedCornerShape(50)

    Surface(
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier
            .clip(shape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .semantics { contentDescription = desc },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (slot.panel == ChatStatusPanel.CONNECTION) {
                if (slot.tone == ChatStatusSlotTone.ACTIVE) {
                    DotLoading(size = 7.dp)
                } else {
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(iconTint),
                    )
                }
            } else {
                Icon(
                    imageVector = slot.panel.icon(),
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = iconTint,
                )
            }
            Text(
                text = slot.badge ?: slot.label,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun StatusConnectionPanelContent(
    connectionState: HermesConnectionState,
    metrics: HermesSessionMetrics?,
    todoState: HermesTodoState?,
    onRetryConnect: () -> Unit,
) {
    val summary = remember(connectionState, metrics, todoState) {
        buildHermesSessionStripSummary(connectionState, metrics, todoState)
    }
    val detail = listOfNotNull(
        metrics?.let { formatHermesUsageSummary(it) },
        summary.todoLabel?.let { "待办 $it" },
    ).joinToString(" · ")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = "Hermes 连接", style = MaterialTheme.typography.titleSmallEmphasized)
            Text(
                text = summary.statusLabel,
                style = MaterialTheme.typography.labelMedium,
                color = if (summary.isDisconnected) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        if (detail.isNotBlank()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!summary.isConnected) {
            TextButton(onClick = onRetryConnect) {
                Text("重新连接", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun StatusKanbanPanelContent(kanban: HermesKanbanUiState?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 320.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val runningCount = kanban?.runningCount ?: 0
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = "看板任务", style = MaterialTheme.typography.titleSmallEmphasized)
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Text(
                    text = buildString {
                        append("未完成 ${kanban?.taskCount ?: 0}")
                        if (runningCount > 0) append(" · 执行中 $runningCount")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        val board = kanban?.board
        val errorText = kanban?.error
        when {
            kanban == null || kanban.supported == null -> StatusPanelHint("正在读取服务端看板…")
            kanban.supported == false -> StatusPanelHint("服务端未提供看板接口")
            errorText != null -> StatusPanelHint(errorText)
            board == null || board.isEmpty -> StatusPanelHint("看板上没有任务")
            else -> {
                val openTasks = board.openTasks
                if (openTasks.isEmpty()) {
                    StatusPanelHint("没有未完成的任务")
                }
                openTasks.forEach { task ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Text(
                                text = hermesKanbanStatusLabel(task.status),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                        Text(
                            text = task.title.ifBlank { task.id },
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPanelHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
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
    tasks: List<BackgroundShellTask>,
    onStopTask: suspend (String) -> Unit,
    onOpenFullSheet: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val runningCount = tasks.count { it.status == BackgroundShellStatus.RUNNING }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 320.dp)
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
    ChatStatusPanel.CONNECTION -> HugeIcons.CloudServer
    ChatStatusPanel.USAGE -> HugeIcons.DashboardSpeed02
    ChatStatusPanel.TODO -> HugeIcons.CheckList
    ChatStatusPanel.BACKGROUND -> HugeIcons.ComputerTerminal01
    ChatStatusPanel.SUBAGENT -> HugeIcons.AiBrain01
    ChatStatusPanel.KANBAN -> HugeIcons.Layers01
}
