package me.rerere.rikkahub.ui.components.ai

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.providers.hermes.HermesConnectionState
import me.rerere.ai.provider.providers.hermes.HermesKanbanBoard
import me.rerere.ai.provider.providers.hermes.HermesKanbanTask
import me.rerere.ai.provider.providers.hermes.HermesSessionMetrics
import me.rerere.ai.provider.providers.hermes.HermesTodoItem
import me.rerere.ai.provider.providers.hermes.HermesTodoState
import me.rerere.ai.provider.providers.hermes.HermesTodoStatus
import me.rerere.ai.provider.providers.hermes.HermesToolMeta
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.hermes.HermesKanbanUiState
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.service.BackgroundShellStatus
import me.rerere.rikkahub.service.BackgroundShellTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ChatStatusTopBarTest {

    private val todoState = HermesTodoState(
        items = listOf(
            HermesTodoItem(id = "1", content = "A", status = HermesTodoStatus.COMPLETED),
            HermesTodoItem(id = "2", content = "B", status = HermesTodoStatus.COMPLETED),
            HermesTodoItem(id = "3", content = "C", status = HermesTodoStatus.COMPLETED),
        ),
        revision = 1,
    )

    private val backgroundTasks = listOf(
        BackgroundShellTask(
            id = "bg-1",
            conversationId = Uuid.random(),
            workspaceId = "ws-1",
            command = "npm run dev",
            logPath = "/tmp/bg.log",
            startedAt = 1000L,
            status = BackgroundShellStatus.RUNNING,
        ),
        BackgroundShellTask(
            id = "bg-2",
            conversationId = Uuid.random(),
            workspaceId = "ws-1",
            command = "echo done",
            logPath = "/tmp/bg2.log",
            startedAt = 900L,
            status = BackgroundShellStatus.EXITED,
            exitCode = 0,
        ),
    )

    private val subagentTool = UIMessagePart.ServerTool(
        toolCallId = "sa-1",
        toolName = "delegate_task",
        status = ServerToolStatus.IN_PROGRESS,
        metadata = buildJsonObject {
            put(HermesToolMeta.KEY_KIND, "subagent")
            put(HermesToolMeta.KEY_SUBAGENT_GOAL, "检查测试日志")
            put(HermesToolMeta.KEY_SUBAGENT_STATUS, "running")
        },
    )

    private val runningSubagents = listOf(
        ChatRunningSubagent(
            id = "sa-1",
            info = HermesToolMeta.extractSubagentInfo(subagentTool),
        ),
    )

    private val kanban = HermesKanbanUiState(
        supported = true,
        board = HermesKanbanBoard(
            tasks = listOf(
                HermesKanbanTask(id = "t_1", title = "写报告", status = "running"),
                HermesKanbanTask(id = "t_2", title = "改样式", status = "todo"),
                HermesKanbanTask(id = "t_3", title = "已经做完的", status = "done"),
            ),
        ),
    )

    @Test
    fun `top bar keeps six slots in fixed order`() {
        val slots = buildChatStatusTopSlots(
            connectionState = HermesConnectionState.CONNECTED,
            metrics = HermesSessionMetrics(
                model = "anthropic/claude-sonnet-4",
                contextUsed = 42_000,
                contextMax = 100_000,
            ),
            todoState = todoState,
            backgroundTasks = backgroundTasks,
            runningSubagents = runningSubagents,
            kanban = kanban,
        )

        assertEquals(
            listOf(
                ChatStatusPanel.CONNECTION,
                ChatStatusPanel.USAGE,
                ChatStatusPanel.TODO,
                ChatStatusPanel.BACKGROUND,
                ChatStatusPanel.SUBAGENT,
                ChatStatusPanel.KANBAN,
            ),
            slots.map { it.panel },
        )
        assertEquals("42%", slots[1].badge)
        assertEquals("3/3", slots[2].badge)
        assertEquals("1", slots[3].badge)
        assertEquals("1", slots[4].badge)
        // 看板只数没做完的（running + todo），done 不算
        assertEquals("2", slots[5].badge)
        assertTrue(slots.all { it.enabled })
    }

    @Test
    fun `slots without content stay in place but are disabled`() {
        val slots = buildChatStatusTopSlots(
            connectionState = HermesConnectionState.CONNECTED,
            metrics = null,
            todoState = HermesTodoState(items = emptyList(), revision = 0),
            backgroundTasks = emptyList(),
            runningSubagents = emptyList(),
            kanban = null,
        )

        assertEquals(6, slots.size)
        assertTrue("连接位永远可点", slots[0].enabled)
        assertFalse(slots[1].enabled)
        assertFalse(slots[2].enabled)
        assertFalse(slots[3].enabled)
        assertFalse(slots[4].enabled)
        // 还没读到服务端结果前，看板位也是灰的
        assertFalse(slots[5].enabled)
        assertEquals("0", slots[5].badge)
    }

    @Test
    fun `kanban slot stays clickable when server has no kanban api`() {
        val slots = buildChatStatusTopSlots(
            connectionState = HermesConnectionState.CONNECTED,
            metrics = null,
            todoState = null,
            backgroundTasks = emptyList(),
            runningSubagents = emptyList(),
            kanban = HermesKanbanUiState(supported = false),
        )

        val kanbanSlot = slots.single { it.panel == ChatStatusPanel.KANBAN }
        assertTrue("服务端没接口时仍要能点开看提示", kanbanSlot.enabled)
        assertEquals("0", kanbanSlot.badge)
    }

    @Test
    fun `connection slots turn red when disconnected and usage warns near the limit`() {
        val slots = buildChatStatusTopSlots(
            connectionState = HermesConnectionState.DISCONNECTED,
            metrics = HermesSessionMetrics(contextPercent = 82),
            todoState = null,
            backgroundTasks = emptyList(),
            runningSubagents = emptyList(),
            kanban = null,
        )

        assertEquals(ChatStatusSlotTone.ERROR, slots[0].tone)
        assertEquals("已断开", slots[0].label)
        assertEquals(ChatStatusSlotTone.WARNING, slots[1].tone)
        assertEquals("82%", slots[1].badge)
    }

    @Test
    fun `extractRunningSubagents only keeps active subagents and ignores completed ones`() {
        val running = UIMessagePart.ServerTool(
            toolCallId = "sa-running",
            toolName = "delegate_task",
            status = ServerToolStatus.IN_PROGRESS,
            metadata = buildJsonObject {
                put(HermesToolMeta.KEY_KIND, "subagent")
                put(HermesToolMeta.KEY_SUBAGENT_GOAL, "运行中子任务")
                put(HermesToolMeta.KEY_SUBAGENT_STATUS, "running")
            },
        )
        val completed = UIMessagePart.ServerTool(
            toolCallId = "sa-done",
            toolName = "delegate_task",
            status = ServerToolStatus.COMPLETED,
            metadata = buildJsonObject {
                put(HermesToolMeta.KEY_KIND, "subagent")
                put(HermesToolMeta.KEY_SUBAGENT_GOAL, "已完成子任务")
                put(HermesToolMeta.KEY_SUBAGENT_STATUS, "completed")
            },
        )
        val conversation = Conversation.ofId(
            id = Uuid.random(),
            assistantId = Uuid.random(),
        ).copy(
            title = "Subagents",
            messageNodes = listOf(
                MessageNode.of(
                    UIMessage(
                        role = MessageRole.ASSISTANT,
                        parts = listOf(running, completed),
                    ),
                ),
            ),
        )

        val extracted = extractRunningSubagents(conversation)
        assertEquals(1, extracted.size)
        assertEquals("sa-running", extracted.single().id)
        assertEquals("运行中子任务", extracted.single().info.goal)
    }
}
