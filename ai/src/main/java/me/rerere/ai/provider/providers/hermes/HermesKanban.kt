package me.rerere.ai.provider.providers.hermes

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 看板里「还没做完」的状态。服务端列名来自 `kanban_workflow.DEFAULT_WORKFLOW`：
 * triage / todo / scheduled / ready / running / blocked / review / done。
 */
val HERMES_KANBAN_OPEN_STATUSES: Set<String> = setOf(
    "triage",
    "todo",
    "scheduled",
    "ready",
    "running",
    "blocked",
    "review",
)

data class HermesKanbanTask(
    val id: String,
    val title: String,
    val status: String,
    val assignee: String? = null,
    val latestSummary: String? = null,
)

data class HermesKanbanBoard(
    val tasks: List<HermesKanbanTask> = emptyList(),
) {
    val openTasks: List<HermesKanbanTask> get() = tasks.filter { it.status in HERMES_KANBAN_OPEN_STATUSES }

    val runningTasks: List<HermesKanbanTask> get() = tasks.filter { it.status == "running" }

    val isEmpty: Boolean get() = tasks.isEmpty()
}

private fun JsonObject.kanbanString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }

private fun parseKanbanTask(row: JsonObject): HermesKanbanTask? {
    val id = row.kanbanString("id") ?: return null
    return HermesKanbanTask(
        id = id,
        title = row.kanbanString("title").orEmpty(),
        status = row.kanbanString("status") ?: "todo",
        assignee = row.kanbanString("assignee"),
        latestSummary = row.kanbanString("latest_summary"),
    )
}

/**
 * 解析 `GET /api/plugins/kanban/board` 的响应：`{"columns":[{"name":..,"tasks":[..]},..],..}`。
 * 只保留 UI 需要的字段；列名即任务状态，服务端已按列分组，这里再摊平回一维列表。
 */
fun parseHermesKanbanBoard(payload: JsonObject): HermesKanbanBoard {
    val columns = payload["columns"] as? JsonArray ?: return HermesKanbanBoard()
    val tasks = mutableListOf<HermesKanbanTask>()
    for (column in columns) {
        val columnObject = column as? JsonObject ?: continue
        val columnStatus = columnObject.kanbanString("name")
        val rows = columnObject["tasks"] as? JsonArray ?: continue
        for (row in rows) {
            val task = (row as? JsonObject)?.let(::parseKanbanTask) ?: continue
            tasks.add(
                if (columnStatus != null && task.status.isBlank()) task.copy(status = columnStatus) else task,
            )
        }
    }
    return HermesKanbanBoard(tasks = tasks)
}

/** 状态列的中文短标签，供顶部状态条浮窗使用。 */
fun hermesKanbanStatusLabel(status: String): String = when (status.lowercase()) {
    "triage" -> "待整理"
    "todo" -> "待办"
    "scheduled" -> "已排期"
    "ready" -> "可执行"
    "running" -> "执行中"
    "blocked" -> "受阻"
    "review" -> "待审查"
    "done" -> "已完成"
    "archived" -> "已归档"
    else -> status
}
