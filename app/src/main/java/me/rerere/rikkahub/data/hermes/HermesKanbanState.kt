package me.rerere.rikkahub.data.hermes

import me.rerere.ai.provider.providers.hermes.HermesKanbanBoard

/**
 * 顶部状态条里「看板任务」那一格的数据。
 *
 * [supported] 为 null 表示还没问过服务端；false 表示服务端没有 kanban 读接口
 * （旧的 Hermes 版本），此时图标置灰、浮窗提示「服务端未提供」。
 */
data class HermesKanbanUiState(
    val loading: Boolean = false,
    val supported: Boolean? = null,
    val board: HermesKanbanBoard = HermesKanbanBoard(),
    val error: String? = null,
) {
    val taskCount: Int get() = board.openTasks.size

    val runningCount: Int get() = board.runningTasks.size
}
