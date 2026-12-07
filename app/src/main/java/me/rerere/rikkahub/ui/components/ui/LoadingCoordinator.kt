package me.rerere.rikkahub.ui.components.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * 进程级加载遮罩协调器：
 * - 不同来源按 [source] 注册 `show` / `hide`，同一时刻界面只渲染一个遮罩；
 * - [message] 始终取最近激活且带有非空说明的来源消息；
 * - 宿主去重（[registerHost] / [unregisterHost]）：即使多个页面/弹层同时挂载 [GlobalLoadingOverlay]，
 *   进程内也仅由优先级最高（同优先级取最新挂载）的唯一宿主真正渲染遮罩。
 */
object LoadingCoordinator {
    private data class HostEntry(
        val id: Long,
        val priority: Int,
    )

    private val lock = Any()
    private val activeSources = LinkedHashMap<String, String?>()
    private val hosts = ArrayList<HostEntry>()
    private val nextHostId = AtomicLong(1L)

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _activeSource = MutableStateFlow<String?>(null)
    val activeSource: StateFlow<String?> = _activeSource.asStateFlow()

    private val _activeHostId = MutableStateFlow<Long?>(null)
    val activeHostId: StateFlow<Long?> = _activeHostId.asStateFlow()

    fun show(source: String, message: String? = null) {
        val cleanSource = source.trim()
        if (cleanSource.isEmpty()) return
        val cleanMessage = message?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            activeSources.remove(cleanSource)
            activeSources[cleanSource] = cleanMessage
            publishStateLocked()
        }
    }

    fun hide(source: String) {
        val cleanSource = source.trim()
        if (cleanSource.isEmpty()) return
        synchronized(lock) {
            if (activeSources.remove(cleanSource) != null) {
                publishStateLocked()
            }
        }
    }

    fun setVisible(source: String, visible: Boolean, message: String? = null) {
        if (visible) {
            show(source, message)
        } else {
            hide(source)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            if (activeSources.isEmpty()) return
            activeSources.clear()
            publishStateLocked()
        }
    }

    inline fun <T> withLoading(
        source: String,
        message: String? = null,
        block: () -> T,
    ): T {
        show(source, message)
        return try {
            block()
        } finally {
            hide(source)
        }
    }

    internal fun allocateHostId(): Long = nextHostId.getAndIncrement()

    internal fun registerHost(hostId: Long, priority: Int = 0) {
        synchronized(lock) {
            hosts.removeAll { it.id == hostId }
            hosts.add(HostEntry(id = hostId, priority = priority))
            publishActiveHostLocked()
        }
    }

    internal fun unregisterHost(hostId: Long) {
        synchronized(lock) {
            if (hosts.removeAll { it.id == hostId }) {
                publishActiveHostLocked()
            }
        }
    }

    private fun publishStateLocked() {
        val loading = activeSources.isNotEmpty()
        _isLoading.value = loading
        _activeSource.value = activeSources.keys.lastOrNull()
        _message.value = activeSources.values.lastOrNull { !it.isNullOrBlank() }
    }

    private fun publishActiveHostLocked() {
        var best: HostEntry? = null
        for (entry in hosts) {
            if (best == null || entry.priority >= best.priority) {
                best = entry
            }
        }
        _activeHostId.value = best?.id
    }
}
