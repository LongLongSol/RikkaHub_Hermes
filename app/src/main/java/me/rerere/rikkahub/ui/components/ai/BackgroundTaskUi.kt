package me.rerere.rikkahub.ui.components.ai

import me.rerere.ai.provider.providers.hermes.HermesProcess
import me.rerere.ai.provider.providers.hermes.HermesProcessStatus
import me.rerere.rikkahub.service.BackgroundShellStatus
import me.rerere.rikkahub.service.BackgroundShellTask

enum class BackgroundTaskStatus {
    RUNNING,
    EXITED,
    KILLED,
    UNKNOWN,
}

sealed interface BackgroundTaskUi {
    val id: String
    val command: String
    val status: BackgroundTaskStatus

    data class Local(val task: BackgroundShellTask) : BackgroundTaskUi {
        override val id = task.id
        override val command = task.command
        override val status = when (task.status) {
            BackgroundShellStatus.RUNNING -> BackgroundTaskStatus.RUNNING
            BackgroundShellStatus.EXITED -> BackgroundTaskStatus.EXITED
            BackgroundShellStatus.KILLED -> BackgroundTaskStatus.KILLED
        }
    }

    data class Remote(
        override val id: String,
        override val command: String,
        override val status: BackgroundTaskStatus,
        val outputTail: String?,
    ) : BackgroundTaskUi
}

internal fun HermesProcess.toBackgroundTaskUi() = BackgroundTaskUi.Remote(
    id = session_id,
    command = command,
    status = when (status) {
        HermesProcessStatus.RUNNING -> BackgroundTaskStatus.RUNNING
        HermesProcessStatus.EXITED -> BackgroundTaskStatus.EXITED
        null -> BackgroundTaskStatus.UNKNOWN
    },
    outputTail = output_tail,
)

internal fun BackgroundTaskUi.Remote.statusText(): String = when (status) {
    BackgroundTaskStatus.RUNNING -> "运行中"
    BackgroundTaskStatus.EXITED -> "已退出"
    BackgroundTaskStatus.KILLED -> "已停止"
    BackgroundTaskStatus.UNKNOWN -> "未知"
}
