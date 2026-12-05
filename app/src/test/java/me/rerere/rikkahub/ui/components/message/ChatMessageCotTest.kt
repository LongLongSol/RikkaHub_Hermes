package me.rerere.rikkahub.ui.components.message

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Instant

class ChatMessageCotTest {

    @Test
    fun `consecutive reasoning and server tools including failures collapse into one ThinkingBlock`() {
        val t0 = Instant.fromEpochMilliseconds(1_700_000_000_000L)
        val t1 = Instant.fromEpochMilliseconds(1_700_000_001_000L)
        val parts = listOf(
            UIMessagePart.Reasoning("思考读取文件", createdAt = t0, finishedAt = t1),
            UIMessagePart.ServerTool(
                toolCallId = "tc-1",
                toolName = "read_file",
                input = buildJsonObject { put("path", "a.md") },
                status = ServerToolStatus.COMPLETED,
            ),
            UIMessagePart.Text("   \n  "),
            UIMessagePart.Reasoning("再读第二个文件", createdAt = t1, finishedAt = t1),
            UIMessagePart.ServerTool(
                toolCallId = "tc-2",
                toolName = "read_file",
                input = buildJsonObject { put("path", "b.md") },
                status = ServerToolStatus.FAILED,
            ),
            UIMessagePart.ServerTool(
                toolCallId = "tc-3",
                toolName = "terminal",
                input = buildJsonObject { put("command", "uname -a") },
                status = ServerToolStatus.COMPLETED,
            ),
            UIMessagePart.Text("最终总结正文"),
        )

        val blocks = parts.groupMessageParts()
        assertEquals(2, blocks.size)
        val thinking = blocks[0] as MessagePartBlock.ThinkingBlock
        assertEquals(5, thinking.steps.size)
        assertTrue(thinking.steps[0] is ThinkingStep.ReasoningStep)
        assertEquals("tc-1", (thinking.steps[1] as ThinkingStep.ServerToolStep).tool.toolCallId)
        assertTrue(thinking.steps[2] is ThinkingStep.ReasoningStep)
        val failedStep = thinking.steps[3] as ThinkingStep.ServerToolStep
        assertEquals("tc-2", failedStep.tool.toolCallId)
        assertEquals(ServerToolStatus.FAILED, failedStep.tool.status)
        assertEquals("tc-3", (thinking.steps[4] as ThinkingStep.ServerToolStep).tool.toolCallId)

        val content = blocks[1] as MessagePartBlock.ContentBlock
        assertEquals("最终总结正文", (content.part as UIMessagePart.Text).text)
    }

    @Test
    fun `non-blank assistant text splits surrounding server tools into separate ThinkingBlocks`() {
        val parts = listOf(
            UIMessagePart.ServerTool(
                toolCallId = "tc-1",
                toolName = "read_file",
                status = ServerToolStatus.COMPLETED,
            ),
            UIMessagePart.Text("中间说明"),
            UIMessagePart.ServerTool(
                toolCallId = "tc-2",
                toolName = "terminal",
                status = ServerToolStatus.COMPLETED,
            ),
        )

        val blocks = parts.groupMessageParts()
        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is MessagePartBlock.ThinkingBlock)
        assertTrue(blocks[1] is MessagePartBlock.ContentBlock)
        assertTrue(blocks[2] is MessagePartBlock.ThinkingBlock)
    }
}
