package me.rerere.rikkahub.ui.components.message.tools

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.providers.hermes.HermesToolMeta
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.ui.richtext.DiffStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ServerToolDiffTest {

    @Test
    fun `extractRecentConversationDiffs returns patch and overwrite write_file in reverse chronological order`() {
        val t1 = LocalDateTime(2026, 12, 6, 1, 10, 0)
        val t2 = LocalDateTime(2026, 12, 6, 1, 15, 0)
        val realPatchDiff = """
            --- a//home/ants/demo-a.md
            +++ b//home/ants/demo-a.md
            @@ -1,4 +1,5 @@
             # Demo A
            -- old item
            +- new item
            +- extra item
             tail
        """.trimIndent()
        val overwriteInlineDiff = buildString {
            append("  ┊ review diff\n")
            append("\u001B[38;2;218;165;32ma//home/ants/demo-b.md → b//home/ants/demo-b.md\u001B[0m\n")
            append("\u001B[38;2;139;134;130m@@ -1,3 +1,3 @@\u001B[0m\n")
            append("\u001B[38;2;184;134;11m line1\u001B[0m\n")
            append("\u001B[38;2;255;255;255;48;2;112;24;24m-old2\u001B[0m\n")
            append("\u001B[38;2;255;255;255;48;2;19;87;20m+new2\u001B[0m\n")
            append("\u001B[38;2;184;134;11m line3\u001B[0m")
        }

        val conversation = conversationWithMessages(
            UIMessage(
                role = MessageRole.ASSISTANT,
                createdAt = t1,
                finishedAt = t1,
                parts = listOf(
                    UIMessagePart.ServerTool(
                        toolCallId = "tc-patch-1",
                        toolName = "patch",
                        input = buildJsonObject {
                            put("path", "/home/ants/demo-a.md")
                            put("old_string", "- old item")
                            put("new_string", "- new item\n- extra item")
                        },
                        output = buildJsonObject {
                            put("success", true)
                            put("diff", realPatchDiff)
                            put("files_modified", buildJsonArray { add(JsonPrimitive("/home/ants/demo-a.md")) })
                        },
                        status = ServerToolStatus.COMPLETED,
                    ),
                ),
            ),
            UIMessage(
                role = MessageRole.ASSISTANT,
                createdAt = t2,
                finishedAt = t2,
                parts = listOf(
                    UIMessagePart.ServerTool(
                        toolCallId = "tc-write-overwrite",
                        toolName = "write_file",
                        input = buildJsonObject {
                            put("path", "/home/ants/demo-b.md")
                            put("content", "line1\nnew2\nline3")
                        },
                        output = buildJsonObject {
                            put("bytes_written", 16)
                            put("verified", true)
                        },
                        status = ServerToolStatus.COMPLETED,
                        metadata = buildJsonObject {
                            put(HermesToolMeta.KEY_INLINE_DIFF, overwriteInlineDiff)
                        },
                    ),
                ),
            ),
        )

        val entries = extractRecentConversationDiffs(conversation)
        assertEquals(2, entries.size)

        // 最新修改排在最前
        assertEquals("demo-b.md", entries[0].displayName)
        assertEquals("/home/ants/demo-b.md", entries[0].path)
        assertEquals(DiffStats(additions = 1, deletions = 1), entries[0].stats)
        assertEquals(t2, entries[0].timestamp)
        assertFalse(entries[0].unifiedDiff.contains("\u001B["))
        assertFalse(entries[0].unifiedDiff.contains("┊"))

        assertEquals("demo-a.md", entries[1].displayName)
        assertEquals("/home/ants/demo-a.md", entries[1].path)
        assertEquals(DiffStats(additions = 2, deletions = 1), entries[1].stats)
        assertEquals(t1, entries[1].timestamp)
    }

    @Test
    fun `extractRecentConversationDiffs synthesizes patch diff from old_string and new_string when output diff absent`() {
        val t = LocalDateTime(2026, 12, 6, 2, 0, 0)
        val conversation = conversationWithMessages(
            UIMessage(
                role = MessageRole.ASSISTANT,
                createdAt = t,
                finishedAt = t,
                parts = listOf(
                    UIMessagePart.ServerTool(
                        toolCallId = "tc-patch-args",
                        toolName = "patch",
                        input = buildJsonObject {
                            put("path", "src/App.kt")
                            put("old_string", "val mode = \"old\"\nval keep = true")
                            put("new_string", "val mode = \"new\"\nval keep = true")
                        },
                        output = buildJsonObject { put("success", true) },
                        status = ServerToolStatus.COMPLETED,
                    ),
                ),
            ),
        )

        val entries = extractRecentConversationDiffs(conversation)
        assertEquals(1, entries.size)
        assertEquals("App.kt", entries[0].displayName)
        assertEquals("src/App.kt", entries[0].path)
        assertEquals(DiffStats(additions = 1, deletions = 1), entries[0].stats)
        assertTrue(entries[0].unifiedDiff.contains("-val mode = \"old\""))
        assertTrue(entries[0].unifiedDiff.contains("+val mode = \"new\""))
    }

    @Test
    fun `extractRecentConversationDiffs filters first-write, failed, no-change, and non-edit tools`() {
        val t = LocalDateTime(2026, 12, 6, 2, 5, 0)
        val firstWriteInlineDiff = buildString {
            append("  ┊ review diff\n")
            append("\u001B[38;2;218;165;32ma/new.md → b/new.md\u001B[0m\n")
            append("\u001B[38;2;139;134;130m@@ -0,0 +1,2 @@\u001B[0m\n")
            append("\u001B[38;2;255;255;255;48;2;19;87;20m+# Title\u001B[0m\n")
            append("\u001B[38;2;255;255;255;48;2;19;87;20m+hello\u001B[0m")
        }
        val conversation = conversationWithMessages(
            UIMessage(
                role = MessageRole.ASSISTANT,
                createdAt = t,
                finishedAt = t,
                parts = listOf(
                    // 首次创建（仅 path + content）
                    UIMessagePart.ServerTool(
                        toolCallId = "w1",
                        toolName = "write_file",
                        input = buildJsonObject {
                            put("path", "/tmp/brand-new.md")
                            put("content", "# Hello")
                        },
                        output = buildJsonObject { put("bytes_written", 7) },
                        status = ServerToolStatus.COMPLETED,
                    ),
                    // 首次创建（带 0,0 inline_diff）
                    UIMessagePart.ServerTool(
                        toolCallId = "w2",
                        toolName = "write_file",
                        input = buildJsonObject {
                            put("path", "/tmp/new.md")
                            put("content", "# Title\nhello")
                        },
                        status = ServerToolStatus.COMPLETED,
                        metadata = buildJsonObject {
                            put(HermesToolMeta.KEY_INLINE_DIFF, firstWriteInlineDiff)
                        },
                    ),
                    // 失败的 patch
                    UIMessagePart.ServerTool(
                        toolCallId = "p-fail",
                        toolName = "patch",
                        input = buildJsonObject {
                            put("path", "a.txt")
                            put("old_string", "a")
                            put("new_string", "b")
                        },
                        output = buildJsonObject { put("error", "not found") },
                        status = ServerToolStatus.FAILED,
                    ),
                    // 无变更 patch
                    UIMessagePart.ServerTool(
                        toolCallId = "p-noop",
                        toolName = "patch",
                        input = buildJsonObject {
                            put("path", "a.txt")
                            put("old_string", "a")
                            put("new_string", "b")
                        },
                        output = buildJsonObject {
                            put("success", true)
                            put("no_change", true)
                        },
                        status = ServerToolStatus.COMPLETED,
                    ),
                    // 非文件编辑工具（memory）
                    UIMessagePart.ServerTool(
                        toolCallId = "mem-1",
                        toolName = "memory",
                        input = buildJsonObject {
                            put("action", "replace")
                            put("old_text", "old")
                            put("content", "new")
                        },
                        status = ServerToolStatus.COMPLETED,
                    ),
                ),
            ),
        )

        assertTrue(extractRecentConversationDiffs(conversation).isEmpty())
    }

    @Test
    fun `extractRecentConversationDiffs caps results to latest 10 entries`() {
        val parts = (1..14).map { idx ->
            UIMessagePart.ServerTool(
                toolCallId = "tc-$idx",
                toolName = "patch",
                input = buildJsonObject {
                    put("path", "/tmp/file-$idx.txt")
                    put("old_string", "old-$idx")
                    put("new_string", "new-$idx")
                },
                status = ServerToolStatus.COMPLETED,
            )
        }
        val conversation = conversationWithMessages(
            UIMessage(
                role = MessageRole.ASSISTANT,
                createdAt = LocalDateTime(2026, 12, 6, 2, 10, 0),
                finishedAt = LocalDateTime(2026, 12, 6, 2, 10, 0),
                parts = parts,
            ),
        )

        val entries = extractRecentConversationDiffs(conversation)
        assertEquals(RECENT_CONVERSATION_DIFF_LIMIT, entries.size)
        assertEquals("file-14.txt", entries.first().displayName)
        assertEquals("file-5.txt", entries.last().displayName)
    }

    @Test
    fun `extractRecentConversationDiffs reads only selected branch of MessageNode`() {
        val t = LocalDateTime(2026, 12, 6, 2, 12, 0)
        val branch0 = UIMessage(
            role = MessageRole.ASSISTANT,
            createdAt = t,
            finishedAt = t,
            parts = listOf(
                UIMessagePart.ServerTool(
                    toolCallId = "b0",
                    toolName = "patch",
                    input = buildJsonObject {
                        put("path", "/tmp/branch0.txt")
                        put("old_string", "a")
                        put("new_string", "b")
                    },
                    status = ServerToolStatus.COMPLETED,
                ),
            ),
        )
        val branch1 = UIMessage(
            role = MessageRole.ASSISTANT,
            createdAt = t,
            finishedAt = t,
            parts = listOf(
                UIMessagePart.ServerTool(
                    toolCallId = "b1",
                    toolName = "patch",
                    input = buildJsonObject {
                        put("path", "/tmp/branch1.txt")
                        put("old_string", "x")
                        put("new_string", "y")
                    },
                    status = ServerToolStatus.COMPLETED,
                ),
            ),
        )
        val conversation = Conversation(
            id = Uuid.random(),
            assistantId = Uuid.random(),
            messageNodes = listOf(MessageNode(messages = listOf(branch0, branch1), selectIndex = 1)),
        )

        val entries = extractRecentConversationDiffs(conversation)
        assertEquals(1, entries.size)
        assertEquals("branch1.txt", entries.single().displayName)
    }

    @Test
    fun `formatDiffEntryTime formats same-day and cross-day timestamps cleanly`() {
        val today = LocalDate(2026, 12, 6)
        assertEquals(
            "02:09",
            formatDiffEntryTime(LocalDateTime(2026, 12, 6, 2, 9, 30), today),
        )
        assertEquals(
            "12-05 23:45",
            formatDiffEntryTime(LocalDateTime(2026, 12, 5, 23, 45, 0), today),
        )
    }

    private fun conversationWithMessages(vararg messages: UIMessage): Conversation =
        Conversation(
            id = Uuid.random(),
            assistantId = Uuid.random(),
            messageNodes = messages.map { MessageNode.of(it) },
        )
}
