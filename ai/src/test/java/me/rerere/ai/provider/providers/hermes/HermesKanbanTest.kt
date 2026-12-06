package me.rerere.ai.provider.providers.hermes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesKanbanTest {

    private fun payload(raw: String): JsonObject = Json.parseToJsonElement(raw) as JsonObject

    private val boardJson = """
        {
          "columns": [
            {"name": "triage", "tasks": []},
            {"name": "todo", "tasks": [{"id": "t_1", "title": "写报告", "status": "todo", "assignee": "default"}]},
            {"name": "running", "tasks": [{"id": "t_2", "title": "改样式", "status": "running", "latest_summary": "进行中"}]},
            {"name": "done", "tasks": [{"id": "t_3", "title": "做完了", "status": "done"}]}
          ],
          "tenants": [],
          "assignees": ["default"],
          "latest_event_id": 12,
          "now": 1796530000
        }
    """.trimIndent()

    @Test
    fun `parses every column and flattens tasks`() {
        val board = parseHermesKanbanBoard(payload(boardJson))

        assertEquals(3, board.tasks.size)
        assertEquals(listOf("t_1", "t_2", "t_3"), board.tasks.map { it.id })
        assertEquals("改样式", board.tasks[1].title)
        assertEquals("进行中", board.tasks[1].latestSummary)
        assertEquals("default", board.tasks[0].assignee)
    }

    @Test
    fun `open tasks exclude done and running is counted separately`() {
        val board = parseHermesKanbanBoard(payload(boardJson))

        assertEquals(listOf("t_1", "t_2"), board.openTasks.map { it.id })
        assertEquals(listOf("t_2"), board.runningTasks.map { it.id })
        assertFalse(board.isEmpty)
    }

    @Test
    fun `unknown payload shape degrades to an empty board`() {
        val board = parseHermesKanbanBoard(payload("""{"detail": "not found"}"""))

        assertTrue(board.isEmpty)
        assertEquals(0, board.openTasks.size)
    }

    @Test
    fun `rows without id are skipped instead of failing the read`() {
        val board = parseHermesKanbanBoard(
            payload(
                """
                {"columns": [{"name": "todo", "tasks": [{"title": "没有 id"}, {"id": "t_9", "title": "有 id", "status": "todo"}]}]}
                """.trimIndent(),
            ),
        )

        assertEquals(listOf("t_9"), board.tasks.map { it.id })
    }

    @Test
    fun `status labels are localised for the popup`() {
        assertEquals("执行中", hermesKanbanStatusLabel("running"))
        assertEquals("待办", hermesKanbanStatusLabel("TODO"))
        assertEquals("已完成", hermesKanbanStatusLabel("done"))
    }
}
