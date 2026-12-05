package me.rerere.rikkahub.ui.components.message.tools

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.provider.providers.hermes.HermesToolMeta
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ui.richtext.DiffStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerToolDiffTest {

    @Test
    fun `patch uses structured output diff with real line numbers`() {
        val realDiff = """
            --- a//home/ants/demo-diff.md
            +++ b//home/ants/demo-diff.md
            @@ -1,5 +1,6 @@
             # 演示文件
             
             - 第一项：保持原样
            -- 第二项：这一行会被改掉
            +- 第二项：这一行被改成了新的内容
            +- 第四项：这是新加的一行
             - 第三项：保持原样
        """.trimIndent()
        val tool = UIMessagePart.ServerTool(
            toolCallId = "call_patch_1",
            toolName = "patch",
            input = buildJsonObject {
                put("path", "/home/ants/demo-diff.md")
                put("old_string", "- 第二项：这一行会被改掉")
                put("new_string", "- 第二项：这一行被改成了新的内容\n- 第四项：这是新加的一行")
            },
            output = buildJsonObject {
                put("success", true)
                put("diff", realDiff)
                put("files_modified", buildJsonArray { add(JsonPrimitive("/home/ants/demo-diff.md")) })
            },
            status = ServerToolStatus.COMPLETED,
        )

        val resolved = resolveServerToolDiff(tool)
        assertNotNull(resolved)
        assertEquals(realDiff, resolved!!.unifiedDiff)
        assertEquals(DiffStats(additions = 2, deletions = 1), resolved.stats)
        assertEquals("/home/ants/demo-diff.md", resolved.path)
    }

    @Test
    fun `patch falls back to DiffUtils from path old_string and new_string`() {
        val tool = UIMessagePart.ServerTool(
            toolCallId = "call_patch_2",
            toolName = "patch",
            input = buildJsonObject {
                put("path", "src/App.kt")
                put("old_string", "val mode = \"old\"\nval keep = true")
                put("new_string", "val mode = \"new\"\nval keep = true")
            },
            output = buildJsonObject {
                put("success", true)
            },
            status = ServerToolStatus.COMPLETED,
        )

        val resolved = resolveServerToolDiff(tool)
        assertNotNull(resolved)
        assertEquals(DiffStats(additions = 1, deletions = 1), resolved!!.stats)
        assertTrue(resolved.unifiedDiff.contains("-val mode = \"old\""))
        assertTrue(resolved.unifiedDiff.contains("+val mode = \"new\""))
        assertTrue(resolved.unifiedDiff.startsWith("--- a/src/App.kt\n+++ b/src/App.kt"))
    }

    @Test
    fun `patch while in progress previews diff from old_string and new_string`() {
        val tool = UIMessagePart.ServerTool(
            toolCallId = "call_patch_running",
            toolName = "patch",
            input = buildJsonObject {
                put("path", "notes.md")
                put("old_string", "alpha")
                put("new_string", "beta")
            },
            status = ServerToolStatus.IN_PROGRESS,
        )

        val resolved = resolveServerToolDiff(tool)
        assertNotNull(resolved)
        assertEquals(DiffStats(additions = 1, deletions = 1), resolved!!.stats)
    }

    @Test
    fun `patch handles raw unified diff text output`() {
        val rawDiff = """
            --- a/hello.txt
            +++ b/hello.txt
            @@ -1,2 +1,2 @@
            -hello
            +hello hermes
             world
        """.trimIndent()
        val tool = UIMessagePart.ServerTool(
            toolCallId = "call_patch_raw",
            toolName = "patch",
            input = buildJsonObject { put("path", "hello.txt") },
            output = JsonPrimitive(rawDiff),
            status = ServerToolStatus.COMPLETED,
        )

        val resolved = resolveServerToolDiff(tool)
        assertNotNull(resolved)
        assertEquals(DiffStats(additions = 1, deletions = 1), resolved!!.stats)
    }

    @Test
    fun `patch strips ANSI sequences and review header from Hermes inline_diff`() {
        val ansiInlineDiff = buildString {
            append("  ┊ review diff\n")
            append("\u001B[38;2;218;165;32ma/demo-diff.md → b/demo-diff.md\u001B[0m\n")
            append("\u001B[38;2;139;134;130m@@ -1,4 +1,5 @@\u001B[0m\n")
            append("\u001B[38;2;184;134;11m # 演示文件\u001B[0m\n")
            append("\u001B[38;2;255;255;255;48;2;112;24;24m-- 第二项：旧\u001B[0m\n")
            append("\u001B[38;2;255;255;255;48;2;19;87;20m+- 第二项：新\u001B[0m\n")
            append("\u001B[38;2;255;255;255;48;2;19;87;20m+- 第三项：新增\u001B[0m")
        }
        val tool = UIMessagePart.ServerTool(
            toolCallId = "call_patch_ansi",
            toolName = "patch",
            input = buildJsonObject { put("path", "demo-diff.md") },
            status = ServerToolStatus.COMPLETED,
            metadata = buildJsonObject {
                put(HermesToolMeta.KEY_INLINE_DIFF, ansiInlineDiff)
            },
        )

        val resolved = resolveServerToolDiff(tool)
        assertNotNull(resolved)
        assertFalse(resolved!!.unifiedDiff.contains("\u001B["))
        assertFalse(resolved.unifiedDiff.contains("┊"))
        assertTrue(resolved.unifiedDiff.startsWith("--- a/demo-diff.md\n+++ b/demo-diff.md"))
        assertEquals(DiffStats(additions = 2, deletions = 1), resolved.stats)
    }

    @Test
    fun `patch returns null when failed or no_change or identical strings`() {
        val failedTool = UIMessagePart.ServerTool(
            toolCallId = "call_patch_fail",
            toolName = "patch",
            input = buildJsonObject {
                put("path", "a.txt")
                put("old_string", "a")
                put("new_string", "b")
            },
            output = buildJsonObject { put("error", "old_string not found") },
            status = ServerToolStatus.FAILED,
        )
        assertNull(resolveServerToolDiff(failedTool))

        val noChangeTool = UIMessagePart.ServerTool(
            toolCallId = "call_patch_noop",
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
        )
        assertNull(resolveServerToolDiff(noChangeTool))

        val identicalTool = UIMessagePart.ServerTool(
            toolCallId = "call_patch_same",
            toolName = "patch",
            input = buildJsonObject {
                put("path", "a.txt")
                put("old_string", "same")
                put("new_string", "same")
            },
            status = ServerToolStatus.COMPLETED,
        )
        assertNull(resolveServerToolDiff(identicalTool))
    }

    @Test
    fun `write_file first creation with path and content only does not show diff`() {
        val tool = UIMessagePart.ServerTool(
            toolCallId = "call_write_new_1",
            toolName = "write_file",
            input = buildJsonObject {
                put("path", "/tmp/new-file.md")
                put("content", "# Hello\nWorld\n")
            },
            output = buildJsonObject {
                put("bytes_written", 14)
                put("dirs_created", true)
                put("verified", true)
            },
            status = ServerToolStatus.COMPLETED,
        )

        assertNull(resolveServerToolDiff(tool))
    }

    @Test
    fun `write_file first creation with Hermes 0-0 inline_diff does not show diff`() {
        val firstWriteInlineDiff = buildString {
            append("  ┊ review diff\n")
            append("\u001B[38;2;218;165;32ma/cache/scratch/demo-diff.md → b/cache/scratch/demo-diff.md\u001B[0m\n")
            append("\u001B[38;2;139;134;130m@@ -0,0 +1,3 @@\u001B[0m\n")
            append("\u001B[38;2;255;255;255;48;2;19;87;20m+# 演示文件\u001B[0m\n")
            append("\u001B[38;2;255;255;255;48;2;19;87;20m+\u001B[0m\n")
            append("\u001B[38;2;255;255;255;48;2;19;87;20m+- 第一项\u001B[0m")
        }
        val tool = UIMessagePart.ServerTool(
            toolCallId = "call_write_new_2",
            toolName = "write_file",
            input = buildJsonObject {
                put("path", "/home/ants/.hermes/cache/scratch/demo-diff.md")
                put("content", "# 演示文件\n\n- 第一项")
            },
            output = buildJsonObject {
                put("bytes_written", 28)
                put("dirs_created", true)
                put("verified", true)
            },
            status = ServerToolStatus.COMPLETED,
            metadata = buildJsonObject {
                put(HermesToolMeta.KEY_INLINE_DIFF, firstWriteInlineDiff)
            },
        )

        assertNull(resolveServerToolDiff(tool))
    }

    @Test
    fun `write_file overwrite with Hermes inline_diff renders diff`() {
        val overwriteInlineDiff = buildString {
            append("  ┊ review diff\n")
            append("\u001B[38;2;218;165;32ma/demo-diff.md → b/demo-diff.md\u001B[0m\n")
            append("\u001B[38;2;139;134;130m@@ -1,3 +1,3 @@\u001B[0m\n")
            append("\u001B[38;2;184;134;11m line1\u001B[0m\n")
            append("\u001B[38;2;255;255;255;48;2;112;24;24m-old2\u001B[0m\n")
            append("\u001B[38;2;255;255;255;48;2;19;87;20m+new2\u001B[0m\n")
            append("\u001B[38;2;184;134;11m line3\u001B[0m")
        }
        val tool = UIMessagePart.ServerTool(
            toolCallId = "call_write_overwrite_1",
            toolName = "write_file",
            input = buildJsonObject {
                put("path", "demo-diff.md")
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
        )

        val resolved = resolveServerToolDiff(tool)
        assertNotNull(resolved)
        assertEquals(DiffStats(additions = 1, deletions = 1), resolved!!.stats)
        assertTrue(resolved.unifiedDiff.contains("-old2"))
        assertTrue(resolved.unifiedDiff.contains("+new2"))
    }

    @Test
    fun `write_file overwrite appending lines to existing file renders diff`() {
        val appendDiff = """
            --- a/demo.txt
            +++ b/demo.txt
            @@ -1,2 +1,3 @@
             line1
             line2
            +line3
        """.trimIndent()
        val tool = UIMessagePart.ServerTool(
            toolCallId = "call_write_append",
            toolName = "write_file",
            input = buildJsonObject {
                put("path", "demo.txt")
                put("content", "line1\nline2\nline3")
            },
            status = ServerToolStatus.COMPLETED,
            metadata = buildJsonObject {
                put(HermesToolMeta.KEY_INLINE_DIFF, appendDiff)
            },
        )

        val resolved = resolveServerToolDiff(tool)
        assertNotNull(resolved)
        assertEquals(DiffStats(additions = 1, deletions = 0), resolved!!.stats)
    }

    @Test
    fun `write_file overwrite with old_content generates diff via DiffUtils`() {
        val tool = UIMessagePart.ServerTool(
            toolCallId = "call_write_old_content",
            toolName = "write_file",
            input = buildJsonObject {
                put("path", "config.yml")
                put("old_content", "enabled: false\nport: 8080")
                put("content", "enabled: true\nport: 8080")
            },
            status = ServerToolStatus.COMPLETED,
        )

        val resolved = resolveServerToolDiff(tool)
        assertNotNull(resolved)
        assertEquals(DiffStats(additions = 1, deletions = 1), resolved!!.stats)
        assertTrue(resolved.unifiedDiff.contains("-enabled: false"))
        assertTrue(resolved.unifiedDiff.contains("+enabled: true"))
    }

    @Test
    fun `write_file with explicit created flag suppresses diff`() {
        val tool = UIMessagePart.ServerTool(
            toolCallId = "call_write_created_flag",
            toolName = "write_file",
            input = buildJsonObject {
                put("path", "brand-new.txt")
                put("content", "hello")
            },
            output = buildJsonObject {
                put("created", true)
                put("diff", "--- a/brand-new.txt\n+++ b/brand-new.txt\n@@ -1 +1 @@\n-x\n+hello")
            },
            status = ServerToolStatus.COMPLETED,
        )

        assertNull(resolveServerToolDiff(tool))
    }

    @Test
    fun `non-edit tools like memory do not falsely render diff from old_text`() {
        val memoryTool = UIMessagePart.ServerTool(
            toolCallId = "call_mem_1",
            toolName = "memory",
            input = buildJsonObject {
                put("action", "replace")
                put("target", "MEMORY.md")
                put("old_text", "old fact")
                put("content", "new fact")
            },
            status = ServerToolStatus.COMPLETED,
        )

        assertNull(resolveServerToolDiff(memoryTool))
    }
}
