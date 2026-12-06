package me.rerere.rikkahub.ui.pages.chat

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class RightBrowserDeliverablesTest {

    @Test
    fun `extracts created and modified files deduplicated in reverse chronological order`() {
        val createTool = UIMessagePart.ServerTool(
            toolCallId = "t1",
            toolName = "write_file",
            status = ServerToolStatus.COMPLETED,
            input = buildJsonObject {
                put("path", "/tmp/report.md")
                put("content", "# Report\nLine 1\n")
            },
            output = buildJsonObject { put("created", true) },
        )
        val patchTool = UIMessagePart.ServerTool(
            toolCallId = "t2",
            toolName = "patch",
            status = ServerToolStatus.COMPLETED,
            input = buildJsonObject {
                put("path", "/tmp/app.kt")
                put("old_string", "val x = 1")
                put("new_string", "val x = 2")
            },
            output = buildJsonObject {
                put("diff", "--- a/tmp/app.kt\n+++ b/tmp/app.kt\n@@ -1,1 +1,1 @@\n-val x = 1\n+val x = 2")
            },
        )
        val secondPatchReport = UIMessagePart.ServerTool(
            toolCallId = "t3",
            toolName = "patch",
            status = ServerToolStatus.COMPLETED,
            input = buildJsonObject {
                put("path", "/tmp/report.md")
                put("old_string", "Line 1")
                put("new_string", "Line 1 updated")
            },
            output = buildJsonObject {
                put("diff", "--- a/tmp/report.md\n+++ b/tmp/report.md\n@@ -1,2 +1,2 @@\n # Report\n-Line 1\n+Line 1 updated")
            },
        )
        val failedWrite = UIMessagePart.ServerTool(
            toolCallId = "t4",
            toolName = "write_file",
            status = ServerToolStatus.FAILED,
            input = buildJsonObject {
                put("path", "/tmp/failed.txt")
                put("content", "oops")
            },
        )
        val readOnly = UIMessagePart.ServerTool(
            toolCallId = "t5",
            toolName = "read_file",
            status = ServerToolStatus.COMPLETED,
            input = buildJsonObject { put("path", "/tmp/ignored.md") },
        )

        val conversation = Conversation.ofId(
            id = Uuid.random(),
            assistantId = Uuid.random(),
        ).copy(
            title = "Deliverables",
            messageNodes = listOf(
                MessageNode.of(
                    UIMessage(
                        role = MessageRole.ASSISTANT,
                        parts = listOf(createTool, patchTool, secondPatchReport, failedWrite, readOnly),
                    ),
                ),
            ),
        )

        val items = extractConversationDeliverables(conversation)
        assertEquals(2, items.size)

        // /tmp/report.md was touched last (t3), so it comes first with editCount = 2
        assertEquals("/tmp/report.md", items[0].path)
        assertEquals("report.md", items[0].displayName)
        assertTrue(items[0].createdInSession)
        assertEquals(2, items[0].editCount)
        assertEquals(DeliverablePreviewKind.DIFF, items[0].previewKind)

        // /tmp/app.kt was touched at t2
        assertEquals("/tmp/app.kt", items[1].path)
        assertEquals("app.kt", items[1].displayName)
        assertEquals(1, items[1].editCount)
        assertEquals(DeliverablePreviewKind.DIFF, items[1].previewKind)
    }

    @Test
    fun `first-time write_file exposes full content preview`() {
        val write = UIMessagePart.ServerTool(
            toolCallId = "w1",
            toolName = "write_file",
            status = ServerToolStatus.COMPLETED,
            input = buildJsonObject {
                put("path", "/workspace/notes.txt")
                put("content", "hello deliverables")
            },
        )
        val conversation = Conversation.ofId(
            id = Uuid.random(),
            assistantId = Uuid.random(),
        ).copy(
            title = "Single write",
            messageNodes = listOf(
                MessageNode.of(
                    UIMessage(role = MessageRole.ASSISTANT, parts = listOf(write)),
                ),
            ),
        )

        val items = extractConversationDeliverables(conversation)
        assertEquals(1, items.size)
        assertEquals(DeliverablePreviewKind.FULL_CONTENT, items.single().previewKind)
        assertEquals("hello deliverables", items.single().previewContent)
    }
}
