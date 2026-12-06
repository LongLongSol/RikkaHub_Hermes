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

class ChatStatusIconBarTest {

    @Test
    fun `icons appear in fixed left-to-right order and only when content exists`() {
        val todo = HermesTodoState(
            items = listOf(
                HermesTodoItem(id = "1", content = "A", status = HermesTodoStatus.COMPLETED),
                HermesTodoItem(id = "2", content = "B", status = HermesTodoStatus.COMPLETED),
                HermesTodoItem(id = "3", content = "C", status = HermesTodoStatus.COMPLETED),
            ),
            revision = 1,
        )
        val bgTasks = listOf(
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
        val subagentTool = UIMessagePart.ServerTool(
            toolCallId = "sa-1",
            toolName = "delegate_task",
            status = ServerToolStatus.IN_PROGRESS,
            metadata = buildJsonObject {
                put(HermesToolMeta.KEY_KIND, "subagent")
                put(HermesToolMeta.KEY_SUBAGENT_GOAL, "检查测试日志")
                put(HermesToolMeta.KEY_SUBAGENT_STATUS, "running")
            },
        )
        val runningSubagents = listOf(
            ChatRunningSubagent(
                id = "sa-1",
                info = HermesToolMeta.extractSubagentInfo(subagentTool),
            ),
        )
        val metrics = HermesSessionMetrics(
            model = "anthropic/claude-sonnet-4",
            contextUsed = 42_000,
            contextMax = 100_000,
        )

        val allItems = buildChatStatusBarItems(
            todoState = todo,
            backgroundTasks = bgTasks,
            runningSubagents = runningSubagents,
            metrics = metrics,
        )

        assertEquals(
            listOf(
                ChatStatusPanel.TODO,
                ChatStatusPanel.BACKGROUND,
                ChatStatusPanel.SUBAGENT,
                ChatStatusPanel.USAGE,
            ),
            allItems.map { it.panel },
        )
        assertEquals("3/3", allItems[0].badge)
        assertEquals("1", allItems[1].badge)
        assertEquals("1", allItems[2].badge)
        assertEquals("42%", allItems[3].badge)
    }

    @Test
    fun `omits icons with no content including idle subagents`() {
        val items = buildChatStatusBarItems(
            todoState = HermesTodoState(items = emptyList(), revision = 0),
            backgroundTasks = emptyList(),
            runningSubagents = emptyList(),
            metrics = HermesSessionMetrics(contextPercent = 82),
        )

        assertEquals(listOf(ChatStatusPanel.USAGE), items.map { it.panel })
        assertEquals("82%", items.single().badge)
        assertTrue(items.single().isWarning)
        assertFalse(items.single().isError)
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
