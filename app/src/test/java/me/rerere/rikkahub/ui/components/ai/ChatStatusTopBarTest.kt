package me.rerere.rikkahub.ui.components.ai

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.providers.hermes.HermesSessionMetrics
import me.rerere.ai.provider.providers.hermes.HermesTodoItem
import me.rerere.ai.provider.providers.hermes.HermesTodoState
import me.rerere.ai.provider.providers.hermes.HermesTodoStatus
import me.rerere.ai.provider.providers.hermes.HermesToolMeta
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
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
            HermesTodoItem(id = "3", content = "C", status = HermesTodoStatus.IN_PROGRESS),
            HermesTodoItem(id = "4", content = "D", status = HermesTodoStatus.PENDING),
            HermesTodoItem(id = "5", content = "E", status = HermesTodoStatus.PENDING),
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

    @Test
    fun `top bar keeps four numeric slots in fixed order without connection`() {
        val slots = buildChatStatusTopSlots(
            metrics = HermesSessionMetrics(
                model = "anthropic/claude-sonnet-4",
                contextUsed = 42_000,
                contextMax = 100_000,
            ),
            todoState = todoState,
            backgroundTasks = backgroundTasks,
            runningSubagents = runningSubagents,
        )

        assertEquals(
            listOf(
                ChatStatusPanel.USAGE,
                ChatStatusPanel.TODO,
                ChatStatusPanel.BACKGROUND,
                ChatStatusPanel.SUBAGENT,
            ),
            slots.map { it.panel },
        )
        assertEquals("42%", slots[0].badge)
        assertEquals("2/5", slots[1].badge)
        assertEquals(ChatStatusSlotTone.ACTIVE, slots[1].tone)
        assertEquals("1", slots[2].badge)
        assertEquals("1", slots[3].badge)
        assertTrue(slots.all { it.enabled })
    }

    @Test
    fun `slots without content stay in place with zero badges and are disabled`() {
        val slots = buildChatStatusTopSlots(
            metrics = null,
            todoState = HermesTodoState(items = emptyList(), revision = 0),
            backgroundTasks = emptyList(),
            runningSubagents = emptyList(),
        )

        assertEquals(4, slots.size)
        assertEquals("0%", slots[0].badge)
        assertEquals("0/0", slots[1].badge)
        assertEquals("0", slots[2].badge)
        assertEquals("0", slots[3].badge)
        assertFalse(slots[0].enabled)
        assertFalse(slots[1].enabled)
        assertFalse(slots[2].enabled)
        assertFalse(slots[3].enabled)
    }

    @Test
    fun `usage warns near the limit and turns error at 90 percent`() {
        val warningSlots = buildChatStatusTopSlots(
            metrics = HermesSessionMetrics(contextPercent = 82),
            todoState = null,
            backgroundTasks = emptyList(),
            runningSubagents = emptyList(),
        )
        val errorSlots = buildChatStatusTopSlots(
            metrics = HermesSessionMetrics(contextPercent = 92),
            todoState = null,
            backgroundTasks = emptyList(),
            runningSubagents = emptyList(),
        )

        assertEquals(ChatStatusSlotTone.WARNING, warningSlots[0].tone)
        assertEquals("82%", warningSlots[0].badge)
        assertEquals(ChatStatusSlotTone.ERROR, errorSlots[0].tone)
        assertEquals("92%", errorSlots[0].badge)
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
