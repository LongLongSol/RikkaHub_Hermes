package me.rerere.rikkahub.ui.components.ai

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import me.rerere.rikkahub.utils.writeClipboardText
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

private val SUBAGENT_BADGE_AGY_BG = Color(0xFF2563EB)
private val SUBAGENT_BADGE_CODEX_BG = Color(0xFF059669)
private val SUBAGENT_BADGE_HERMES_BG = Color(0xFFDC2626)
private val SUBAGENT_BADGE_UNKNOWN_BG = Color(0xFF6B7280)
private val SUBAGENT_ROW_HEIGHT = 42.dp
private val SUBAGENT_ROW_CORNER_RADIUS = 12.dp
private val SUBAGENT_BADGE_CORNER_RADIUS = 4.dp
private const val SUBAGENT_MODEL_MAX_CHARS = 18
private const val SUBAGENT_SUMMARY_MAX_CHARS = 20
private const val SUBAGENT_UNKNOWN_BADGE_MAX_CHARS = 12

private val SHELL_ENV_ASSIGNMENT = Regex("^[A-Za-z_][A-Za-z0-9_]*=.*")
private val SHELL_COMMAND_SEPARATORS = setOf("&&", "||", ";", "|")
private val SHELL_OUTPUT_REDIRECTIONS = setOf(">", ">>", "1>", "1>>", "2>", "2>>", "&>")
private val SHELL_FD_REDIRECTIONS = setOf("2>&1", "1>&2", ">&2", ">&1")
private val AGENT_CLI_SUBCOMMANDS = setOf("exec", "run", "chat", "ask", "agent")
private val KNOWN_EFFORT_LEVELS = setOf(
    "none",
    "off",
    "minimal",
    "min",
    "low",
    "medium",
    "med",
    "high",
    "xhigh",
    "max",
    "auto",
    "default",
)
private val EXTERNAL_VALUE_TAKING_FLAGS = setOf(
    "-C",
    "--cd",
    "--cwd",
    "--dir",
    "--workdir",
    "--workspace",
    "-o",
    "--output",
    "--output-last-message",
    "--output-format",
    "-s",
    "--sandbox",
    "-a",
    "--ask-for-approval",
    "--approval-mode",
    "--color",
    "--add-dir",
    "-i",
    "--image",
    "--max-turns",
    "--permission-mode",
    "--session-id",
    "--resume",
    "--allowedTools",
    "--disallowedTools",
    "--mcp-config",
    "--system-prompt",
    "--append-system-prompt",
    "--profile",
    "--provider",
    "--base-url",
    "--api-key",
    "--timeout",
    "--max-tokens",
    "--temperature",
    "--format",
    "--log",
    "--log-file",
)

internal data class SubagentBadgeSpec(
    val label: String,
    val background: Color,
    val contentColor: Color = Color.White,
)

internal data class ParsedExternalAgentCommand(
    val badge: SubagentBadgeSpec,
    val modelAndEffort: String?,
    val summary: String?,
)

private val HERMES_SUBAGENT_BADGE = SubagentBadgeSpec(
    label = "Hermes",
    background = SUBAGENT_BADGE_HERMES_BG,
)

@Composable
private fun StatusSubagentPanelContent(
    subagents: List<ChatRunningSubagent>,
    externalAgents: List<ExternalAgentProcess>,
    onStopTask: suspend (BackgroundTaskUi) -> String?,
) {
    val activeSubagents = remember(subagents) {
        subagents.filter {
            val status = it.info.status?.lowercase()
            status != null && status in RUNNING_SUBAGENT_STATUSES
        }
    }
    val activeExternalAgents = remember(externalAgents) {
        externalAgents.filter { it.process.status == HermesProcessStatus.RUNNING }
    }
    val runningCount = activeSubagents.size + activeExternalAgents.size
    var expandedIds by remember { mutableStateOf(emptySet<String>()) }

    // 复用既有 SystemClock.elapsedRealtime() + 1 秒间隔采样节奏（整个面板共享单协程，不启每帧计时器）
    val nowElapsedMillis by produceState(
        initialValue = SystemClock.elapsedRealtime(),
        key1 = runningCount > 0,
    ) {
        value = SystemClock.elapsedRealtime()
        if (runningCount > 0) {
            while (true) {
                delay(1_000L)
                value = SystemClock.elapsedRealtime()
            }
        }
    }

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
        activeSubagents.forEach { item ->
            val rowKey = "subagent:${item.id}"
            key(rowKey) {
                ServerSubagentStripRow(
                    item = item,
                    expanded = rowKey in expandedIds,
                    nowElapsedMillis = nowElapsedMillis,
                    onToggleExpand = {
                        expandedIds = if (rowKey in expandedIds) expandedIds - rowKey else expandedIds + rowKey
                    },
                )
            }
        }
        activeExternalAgents.asReversed().forEach { agent ->
            val rowKey = "external:${agent.process.session_id}"
            key(rowKey) {
                ExternalAgentStripRow(
                    agent = agent,
                    expanded = rowKey in expandedIds,
                    nowElapsedMillis = nowElapsedMillis,
                    onToggleExpand = {
                        expandedIds = if (rowKey in expandedIds) expandedIds - rowKey else expandedIds + rowKey
                    },
                    onStopTask = onStopTask,
                )
            }
        }
    }
}

@Composable
private fun ServerSubagentStripRow(
    item: ChatRunningSubagent,
    expanded: Boolean,
    nowElapsedMillis: Long,
    onToggleExpand: () -> Unit,
) {
    val info = item.info
    val modelText = remember(info.model) { formatSubagentModelAndEffort(info.model, null) }
    val summaryText = remember(info.goal) { formatServerSubagentGoalSummary(info.goal) }
    val baseDurationSeconds = info.durationSeconds
        ?.takeIf { it.isFinite() && it >= 0.0 }
        ?.toLong()
    val durationAnchorMillis = remember(item.id, baseDurationSeconds) {
        SystemClock.elapsedRealtime()
    }
    val elapsedSeconds = baseDurationSeconds?.let { base ->
        val delta = ((nowElapsedMillis - durationAnchorMillis) / 1_000L).coerceAtLeast(0L)
        base + delta
    }

    SubagentExpandableStrip(
        badge = HERMES_SUBAGENT_BADGE,
        modelAndEffort = modelText,
        summary = summaryText,
        durationText = formatSubagentDuration(elapsedSeconds),
        expanded = expanded,
        onToggleExpand = onToggleExpand,
    ) {
        SubagentCopyableMonospaceBlock(
            label = stringResource(R.string.subagent_panel_goal_label),
            content = info.goal,
        )
        info.childSessionId?.takeIf { it.isNotBlank() }?.let { sessionId ->
            SubagentDetailField(
                label = stringResource(R.string.subagent_panel_child_session_label),
                value = sessionId,
            )
        }
        info.currentTool?.takeIf { it.isNotBlank() }?.let { tool ->
            SubagentDetailField(
                label = stringResource(R.string.subagent_panel_current_tool_label),
                value = tool,
            )
        }
    }
}

@Composable
private fun ExternalAgentStripRow(
    agent: ExternalAgentProcess,
    expanded: Boolean,
    nowElapsedMillis: Long,
    onToggleExpand: () -> Unit,
    onStopTask: suspend (BackgroundTaskUi) -> String?,
) {
    val process = agent.process
    val task = remember(process) { process.toBackgroundTaskUi() }
    val parsed = remember(process.command) { parseExternalAgentCommand(process.command) }
    val running = process.status == HermesProcessStatus.RUNNING
    val scopedUptime = process.uptime_seconds?.takeIf { it >= 0L }
    val scopedAnchorMillis = remember(process.session_id, scopedUptime) {
        SystemClock.elapsedRealtime()
    }
    val elapsedSeconds = computeExternalAgentElapsedSeconds(
        scopedUptime = scopedUptime,
        scopedAnchorMillis = scopedAnchorMillis,
        sampledUptime = agent.uptimeSeconds,
        sampledAtMillis = agent.sampledAtMillis,
        running = running,
        nowElapsedMillis = nowElapsedMillis,
    )
    val scope = rememberCoroutineScope()
    var confirmingStop by remember(expanded) { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    var stopError by remember { mutableStateOf<String?>(null) }

    SubagentExpandableStrip(
        badge = parsed.badge,
        modelAndEffort = parsed.modelAndEffort,
        summary = parsed.summary,
        durationText = formatSubagentDuration(elapsedSeconds),
        expanded = expanded,
        onToggleExpand = onToggleExpand,
    ) {
        SubagentCopyableMonospaceBlock(
            label = stringResource(R.string.subagent_panel_command_label),
            content = process.command,
        )
        process.cwd?.takeIf { it.isNotBlank() }?.let { cwd ->
            SubagentDetailField(
                label = stringResource(R.string.subagent_panel_cwd_label),
                value = cwd,
            )
        }
        stopError?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (running) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (confirmingStop) {
                    Text(
                        text = stringResource(R.string.subagent_panel_stop_confirm_prompt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { confirmingStop = false },
                        enabled = !stopping,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 32.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.cancel),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                stopping = true
                                val error = onStopTask(task)
                                stopError = error
                                stopping = false
                                if (error == null) {
                                    confirmingStop = false
                                }
                            }
                        },
                        enabled = !stopping,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 32.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (stopping) {
                                    R.string.background_tasks_stopping
                                } else {
                                    R.string.subagent_panel_stop_confirm_action
                                },
                            ),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = {
                            stopError = null
                            confirmingStop = true
                        },
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 32.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.subagent_panel_stop_action),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubagentExpandableStrip(
    badge: SubagentBadgeSpec,
    modelAndEffort: String?,
    summary: String?,
    durationText: String,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    expandedContent: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(SUBAGENT_ROW_CORNER_RADIUS)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SUBAGENT_ROW_HEIGHT)
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(SUBAGENT_BADGE_CORNER_RADIUS),
                    color = badge.background,
                    contentColor = badge.contentColor,
                ) {
                    Text(
                        text = badge.label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!modelAndEffort.isNullOrBlank()) {
                        Text(
                            text = modelAndEffort,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!summary.isNullOrBlank()) {
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Text(
                    text = durationText,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (expanded) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    expandedContent()
                }
            }
        }
    }
}

@Composable
private fun SubagentCopyableMonospaceBlock(
    label: String,
    content: String,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val copiedToast = stringResource(R.string.subagent_panel_copied)
    val commandStyle = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        lineHeight = 16.sp,
    )
    // 最多显示 6 行文本，超出在块内部滚动，不撑高长条外框
    val maxBlockHeight = with(LocalDensity.current) { 96.sp.toDp() } + 12.dp
    val blockShape = RoundedCornerShape(8.dp)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            shape = blockShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .clip(blockShape)
                .combinedClickable(
                    onClick = {},
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        context.writeClipboardText(content)
                        Toast.makeText(context, copiedToast, Toast.LENGTH_SHORT).show()
                    },
                ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxBlockHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Text(
                    text = content,
                    style = commandStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun SubagentDetailField(
    label: String,
    value: String,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val copiedToast = stringResource(R.string.subagent_panel_copied)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = {},
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    context.writeClipboardText(value)
                    Toast.makeText(context, copiedToast, Toast.LENGTH_SHORT).show()
                },
            ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

internal fun formatSubagentDuration(seconds: Long?): String {
    if (seconds == null || seconds < 0L) return "--:--"
    val hours = seconds / 3_600L
    val minutes = (seconds % 3_600L) / 60L
    val secs = seconds % 60L
    val mm = minutes.toString().padStart(2, '0')
    val ss = secs.toString().padStart(2, '0')
    return if (hours > 0L) "$hours:$mm:$ss" else "$mm:$ss"
}

internal fun computeExternalAgentElapsedSeconds(
    scopedUptime: Long?,
    scopedAnchorMillis: Long,
    sampledUptime: Long?,
    sampledAtMillis: Long?,
    running: Boolean,
    nowElapsedMillis: Long,
): Long? {
    val validSampled = sampledUptime?.takeIf { it >= 0L }
    if (validSampled != null && sampledAtMillis != null) {
        if (!running) return validSampled
        val delta = ((nowElapsedMillis - sampledAtMillis) / 1_000L).coerceAtLeast(0L)
        return validSampled + delta
    }
    val validScoped = scopedUptime?.takeIf { it >= 0L }
    if (validScoped != null) {
        if (!running) return validScoped
        val delta = ((nowElapsedMillis - scopedAnchorMillis) / 1_000L).coerceAtLeast(0L)
        return validScoped + delta
    }
    return validSampled
}

internal fun formatSubagentModelAndEffort(
    rawModel: String?,
    rawEffort: String?,
): String? {
    val shortModel = rawModel
        ?.trim()
        ?.trim('"', '\'')
        ?.substringAfterLast('/')
        ?.takeIf { it.isNotBlank() }
        ?.let { truncateSingleLine(it, SUBAGENT_MODEL_MAX_CHARS) }
    val cleanEffort = rawEffort
        ?.trim()
        ?.trim('"', '\'')
        ?.takeIf { it.isNotBlank() }
    return when {
        shortModel != null && cleanEffort != null -> "$shortModel $cleanEffort"
        shortModel != null -> shortModel
        cleanEffort != null -> cleanEffort
        else -> null
    }
}

internal fun formatServerSubagentGoalSummary(goal: String): String? {
    val cleaned = normalizeSingleLine(goal)
    if (cleaned.isEmpty()) return null
    return truncateSingleLine(cleaned, SUBAGENT_SUMMARY_MAX_CHARS)
}

internal fun parseExternalAgentCommand(command: String): ParsedExternalAgentCommand {
    val tokens = unwrapExecutableTokens(tokenizeShellCommand(command))
    val executableToken = tokens.firstOrNull()
    val badge = resolveExternalAgentBadge(executableToken)
    val executableLower = executableToken?.substringAfterLast('/')?.lowercase().orEmpty()
    val args = tokens.drop(1)

    var model: String? = null
    var effort: String? = null
    val explicitPrompts = mutableListOf<String>()
    val positionalArgs = mutableListOf<String>()
    val fallbackPaths = mutableListOf<String>()

    var index = 0
    if (args.size > 1 && args[0].lowercase() in AGENT_CLI_SUBCOMMANDS) {
        index = 1
    }

    var afterDoubleDash = false
    while (index < args.size) {
        val token = args[index]
        if (token in SHELL_COMMAND_SEPARATORS) break
        if (token in SHELL_FD_REDIRECTIONS) {
            index++
            continue
        }
        if (token in SHELL_OUTPUT_REDIRECTIONS) {
            index += 2
            continue
        }
        if (token.startsWith(">") || token.startsWith("1>") || token.startsWith("2>") || token.startsWith("&>")) {
            index++
            continue
        }
        if (token == "<") {
            args.getOrNull(index + 1)?.takeIf { it.isNotBlank() }?.let(fallbackPaths::add)
            index += 2
            continue
        }
        if (token.startsWith("<") && token.length > 1) {
            token.substring(1).takeIf { it.isNotBlank() }?.let(fallbackPaths::add)
            index++
            continue
        }
        if (!afterDoubleDash && token == "--") {
            afterDoubleDash = true
            index++
            continue
        }
        if (!afterDoubleDash && token.startsWith("-")) {
            when {
                token == "--model" || token == "-m" -> {
                    val next = args.getOrNull(index + 1)
                    if (next != null && !next.startsWith("-")) {
                        model = next
                        index += 2
                    } else {
                        index++
                    }
                }

                token.startsWith("--model=") -> {
                    model = token.substringAfter('=').takeIf { it.isNotBlank() } ?: model
                    index++
                }

                token.startsWith("-m=") -> {
                    model = token.substringAfter('=').takeIf { it.isNotBlank() } ?: model
                    index++
                }

                token == "--effort" || token == "--reasoning-effort" || token == "--reasoning_effort" -> {
                    val next = args.getOrNull(index + 1)
                    if (next != null && !next.startsWith("-")) {
                        effort = next
                        index += 2
                    } else {
                        index++
                    }
                }

                token.startsWith("--effort=") ||
                    token.startsWith("--reasoning-effort=") ||
                    token.startsWith("--reasoning_effort=") ||
                    token.startsWith("--reasoning=") ||
                    token.startsWith("--thinking=") -> {
                    effort = token.substringAfter('=').takeIf { it.isNotBlank() } ?: effort
                    index++
                }

                token == "--reasoning" || token == "--thinking" -> {
                    val next = args.getOrNull(index + 1)
                    if (next != null && next.lowercase() in KNOWN_EFFORT_LEVELS) {
                        effort = next
                        index += 2
                    } else {
                        index++
                    }
                }

                token == "-c" || token == "--config" -> {
                    val entry = args.getOrNull(index + 1)
                    if (entry != null && !entry.startsWith("-")) {
                        val (cfgModel, cfgEffort) = parseConfigOverride(entry)
                        if (cfgModel != null) model = model ?: cfgModel
                        if (cfgEffort != null) effort = effort ?: cfgEffort
                        index += 2
                    } else {
                        index++
                    }
                }

                token.startsWith("--config=") -> {
                    val (cfgModel, cfgEffort) = parseConfigOverride(token.substringAfter('='))
                    if (cfgModel != null) model = model ?: cfgModel
                    if (cfgEffort != null) effort = effort ?: cfgEffort
                    index++
                }

                token == "--prompt" || token == "--task" || token == "--message" -> {
                    val next = args.getOrNull(index + 1)
                    if (next != null && !next.startsWith("-")) {
                        explicitPrompts.add(next)
                        index += 2
                    } else {
                        index++
                    }
                }

                token.startsWith("--prompt=") || token.startsWith("--task=") || token.startsWith("--message=") -> {
                    token.substringAfter('=').takeIf { it.isNotBlank() }?.let(explicitPrompts::add)
                    index++
                }

                token == "--prompt-file" || token == "--task-file" || token == "-f" || token == "--file" -> {
                    val next = args.getOrNull(index + 1)
                    if (next != null && !next.startsWith("-")) {
                        fallbackPaths.add(next)
                        index += 2
                    } else {
                        index++
                    }
                }

                token.startsWith("--prompt-file=") || token.startsWith("--task-file=") || token.startsWith("--file=") -> {
                    token.substringAfter('=').takeIf { it.isNotBlank() }?.let(fallbackPaths::add)
                    index++
                }

                token == "-" -> {
                    index++
                }

                token in EXTERNAL_VALUE_TAKING_FLAGS || (token == "-p" && executableLower == "codex") -> {
                    val next = args.getOrNull(index + 1)
                    index += if (next != null && !next.startsWith("-")) 2 else 1
                }

                else -> {
                    index++
                }
            }
            continue
        }

        val cleaned = normalizeSingleLine(token)
        if (cleaned.isNotEmpty() && cleaned != "-") {
            positionalArgs.add(cleaned)
        }
        index++
    }

    val rawSummary = explicitPrompts.firstNotNullOfOrNull { normalizeSingleLine(it).takeIf(String::isNotEmpty) }
        ?: positionalArgs.firstOrNull { !isLikelyPathToken(it) }
        ?: positionalArgs.firstNotNullOfOrNull(::extractFilenameFromToken)
        ?: fallbackPaths.firstNotNullOfOrNull(::extractFilenameFromToken)

    return ParsedExternalAgentCommand(
        badge = badge,
        modelAndEffort = formatSubagentModelAndEffort(model, effort),
        summary = rawSummary?.let { truncateSingleLine(it, SUBAGENT_SUMMARY_MAX_CHARS) },
    )
}

private fun parseConfigOverride(entry: String): Pair<String?, String?> {
    val eqIndex = entry.indexOf('=')
    if (eqIndex <= 0) return null to null
    val key = entry.substring(0, eqIndex).trim().lowercase()
    val value = entry.substring(eqIndex + 1).trim().trim('"', '\'').takeIf { it.isNotBlank() }
        ?: return null to null
    return when (key) {
        "model" -> value to null
        "model_reasoning_effort", "reasoning_effort", "effort" -> null to value
        else -> null to null
    }
}

private fun resolveExternalAgentBadge(executableToken: String?): SubagentBadgeSpec {
    val rawName = executableToken
        ?.trim()
        ?.substringAfterLast('/')
        ?.takeIf { it.isNotBlank() }
        ?: return SubagentBadgeSpec(label = "?", background = SUBAGENT_BADGE_UNKNOWN_BG)
    return when (rawName.lowercase()) {
        "agy", "antigravity" -> SubagentBadgeSpec(label = "Agy", background = SUBAGENT_BADGE_AGY_BG)
        "codex" -> SubagentBadgeSpec(label = "CodeX", background = SUBAGENT_BADGE_CODEX_BG)
        "hermes" -> SubagentBadgeSpec(label = "Hermes", background = SUBAGENT_BADGE_HERMES_BG)
        else -> SubagentBadgeSpec(
            label = truncateSingleLine(rawName, SUBAGENT_UNKNOWN_BADGE_MAX_CHARS),
            background = SUBAGENT_BADGE_UNKNOWN_BG,
        )
    }
}

private fun tokenizeShellCommand(raw: String): List<String> {
    val result = mutableListOf<String>()
    val current = StringBuilder()
    var quote: Char? = null
    var i = 0

    fun flush() {
        if (current.isNotEmpty()) {
            result.add(current.toString())
            current.setLength(0)
        }
    }

    while (i < raw.length) {
        val ch = raw[i]
        when {
            quote != null -> {
                if (ch == quote) {
                    quote = null
                } else if (quote == '"' && ch == '\\' && i + 1 < raw.length) {
                    val next = raw[i + 1]
                    if (next == '"' || next == '\\') {
                        current.append(next)
                        i++
                    } else {
                        current.append(ch)
                    }
                } else {
                    current.append(ch)
                }
            }

            ch == '\'' || ch == '"' -> {
                quote = ch
            }

            ch == '\\' && i + 1 < raw.length -> {
                current.append(raw[i + 1])
                i++
            }

            ch.isWhitespace() -> {
                flush()
            }

            ch == '&' && i + 1 < raw.length && raw[i + 1] == '&' -> {
                flush()
                result.add("&&")
                i++
            }

            ch == '|' && i + 1 < raw.length && raw[i + 1] == '|' -> {
                flush()
                result.add("||")
                i++
            }

            ch == ';' || ch == '|' -> {
                flush()
                result.add(ch.toString())
            }

            else -> {
                current.append(ch)
            }
        }
        i++
    }
    flush()
    return result
}

private fun unwrapExecutableTokens(tokens: List<String>): List<String> {
    var index = 0
    while (index < tokens.size) {
        val token = tokens[index]
        when {
            token == "cd" -> {
                val sepIdx = (index + 1 until tokens.size).firstOrNull {
                    tokens[it] == "&&" || tokens[it] == ";"
                }
                if (sepIdx != null) {
                    index = sepIdx + 1
                } else {
                    break
                }
            }

            token == "exec" -> {
                index++
            }

            token == "env" -> {
                index++
                while (index < tokens.size) {
                    val next = tokens[index]
                    if (next == "-u" && index + 1 < tokens.size) {
                        index += 2
                    } else if (next.startsWith("-") || SHELL_ENV_ASSIGNMENT.matches(next)) {
                        index++
                    } else {
                        break
                    }
                }
            }

            SHELL_ENV_ASSIGNMENT.matches(token) -> {
                index++
            }

            else -> {
                break
            }
        }
    }
    val remaining = tokens.subList(index, tokens.size)
    val stopAt = remaining.indexOfFirst { it in SHELL_COMMAND_SEPARATORS }
    return if (stopAt >= 0) remaining.subList(0, stopAt) else remaining
}

private fun isLikelyPathToken(token: String): Boolean {
    val t = token.trim()
    if (t.isEmpty() || t.any { it.isWhitespace() }) return false
    return t.startsWith("/") || t.startsWith("./") || t.startsWith("../") || t.startsWith("~/") || '/' in t
}

private fun extractFilenameFromToken(token: String): String? {
    val trimmed = normalizeSingleLine(token).trimEnd('/')
    if (trimmed.isEmpty()) return null
    val name = trimmed.substringAfterLast('/')
    return name.takeIf { it.isNotBlank() }
}

private fun normalizeSingleLine(raw: String): String = raw
    .replace(Regex("[\\r\\n]+"), " ")
    .replace(Regex("\\s+"), " ")
    .trim()

private fun truncateSingleLine(raw: String, maxChars: Int): String {
    val cleaned = normalizeSingleLine(raw)
    return if (cleaned.length <= maxChars) cleaned else cleaned.take(maxChars) + "…"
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
