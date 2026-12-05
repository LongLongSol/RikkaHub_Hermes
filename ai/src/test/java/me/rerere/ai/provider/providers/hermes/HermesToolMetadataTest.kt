package me.rerere.ai.provider.providers.hermes

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesToolMetadataTest {

    @Test
    fun `classifyToolKind distinguishes skill, memory, subagent, terminal, file, and search`() {
        assertEquals(HermesToolKind.SKILL, HermesToolMeta.classifyToolKind("skill_view"))
        assertEquals(HermesToolKind.SKILL, HermesToolMeta.classifyToolKind("skills_list"))
        assertEquals(HermesToolKind.SKILL, HermesToolMeta.classifyToolKind("skill_manage"))
        assertEquals(HermesToolKind.MEMORY, HermesToolMeta.classifyToolKind("memory"))
        assertEquals(HermesToolKind.MEMORY, HermesToolMeta.classifyToolKind("session_search"))
        assertEquals(HermesToolKind.SUBAGENT, HermesToolMeta.classifyToolKind("delegate_task"))
        assertEquals(HermesToolKind.TERMINAL, HermesToolMeta.classifyToolKind("terminal"))
        assertEquals(HermesToolKind.FILE, HermesToolMeta.classifyToolKind("read_file"))
        assertEquals(HermesToolKind.SEARCH, HermesToolMeta.classifyToolKind("web_search"))
        assertEquals(HermesToolKind.GENERAL, HermesToolMeta.classifyToolKind("custom_plugin"))
    }

    @Test
    fun `extractArgSummary summarizes terminal, skill, memory, and multi-task delegate_task`() {
        assertEquals(
            "ls -la /tmp",
            HermesToolMeta.extractArgSummary("terminal", buildJsonObject { put("command", "ls -la /tmp\necho done") }),
        )
        assertEquals(
            "git-workflow",
            HermesToolMeta.extractArgSummary("skill_view", buildJsonObject { put("name", "git-workflow") }),
        )
        assertEquals(
            "add · MEMORY.md · remember deploy host",
            HermesToolMeta.extractArgSummary(
                "memory",
                buildJsonObject {
                    put("action", "add")
                    put("target", "MEMORY.md")
                    put("content", "remember deploy host")
                },
            ),
        )
        assertEquals(
            "2 项任务 · Audit tests",
            HermesToolMeta.extractArgSummary(
                "delegate_task",
                buildJsonObject {
                    put("tasks", JsonArray(listOf(
                        buildJsonObject { put("goal", "Audit tests") },
                        buildJsonObject { put("goal", "Check lint") },
                    )))
                },
            ),
        )
    }

    @Test
    fun `formatDuration formats sub-10s, seconds, and minutes cleanly`() {
        assertEquals("0.4s", HermesToolMeta.formatDuration(0.42))
        assertEquals("14s", HermesToolMeta.formatDuration(14.3))
        assertEquals("2m", HermesToolMeta.formatDuration(120.0))
        assertEquals("2m 5s", HermesToolMeta.formatDuration(125.0))
        assertNull(HermesToolMeta.formatDuration(-1.0))
        assertNull(HermesToolMeta.formatDuration(Double.NaN))
    }

    @Test
    fun `extractTurnCapabilities filters only skill and memory tools`() {
        val parts = listOf(
            UIMessagePart.ServerTool(
                toolCallId = "t1",
                toolName = "terminal",
                input = buildJsonObject { put("command", "pwd") },
                status = ServerToolStatus.COMPLETED,
            ),
            UIMessagePart.ServerTool(
                toolCallId = "t2",
                toolName = "skill_view",
                input = buildJsonObject { put("name", "android-debug") },
                status = ServerToolStatus.COMPLETED,
            ),
            UIMessagePart.ServerTool(
                toolCallId = "t3",
                toolName = "memory",
                input = buildJsonObject {
                    put("action", "search")
                    put("query", "ssh tunnel")
                },
                status = ServerToolStatus.COMPLETED,
            ),
            UIMessagePart.ServerTool(
                toolCallId = "t4",
                toolName = "delegate_task",
                input = buildJsonObject { put("goal", "Inspect logs") },
                status = ServerToolStatus.COMPLETED,
            ),
        )
        val caps = HermesToolMeta.extractTurnCapabilities(parts)
        assertEquals(2, caps.size)
        assertEquals(HermesToolKind.SKILL, caps[0].kind)
        assertEquals("android-debug", caps[0].title)
        assertEquals(HermesToolKind.MEMORY, caps[1].kind)
        assertTrue(caps[1].title.contains("ssh tunnel"))
        assertFalse(HermesToolMeta.isSubagent(parts[0] as UIMessagePart.ServerTool))
        assertTrue(HermesToolMeta.isSubagent(parts[3] as UIMessagePart.ServerTool))
    }
}
