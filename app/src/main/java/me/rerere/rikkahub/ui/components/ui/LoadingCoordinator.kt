package me.rerere.rikkahub.ui.components.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * 单个区域的加载快照。
 *
 * - [isLoading] 表示该区域当前是否存在至少一个活跃来源；
 * - [activeSources] 按注册顺序记录该区域去重后的活跃来源名；
 * - [activeHostId] 标识该区域内唯一负责渲染骨架层的宿主，确保单区域最多一层骨架。
 */
data class RegionLoadingState(
    val isLoading: Boolean = false,
    val message: String? = null,
    val activeSource: String? = null,
    val activeSources: Set<String> = emptySet(),
    val activeHostId: Long? = null,
)

/**
 * 按区域登记的加载协调器：
 * - **区域内去重**：同一区域内按 [source] 去重，重复 `showRegion` 不会叠加；同一区域同时挂载多个宿主时，
 *   仅优先级最高（同优先级取最新挂载）的唯一宿主渲染骨架层（单区域最多一层骨架）。
 * - **区域间并发**：不同区域各自维护独立状态桶，互不互斥，可同时在各自区域展示骨架。
 * - **全局兜底**：保留 [REGION_GLOBAL] 与旧版 [show]/[hide]/[setVisible]/[isLoading] 接口，默认不渲染。
 */
object LoadingCoordinator {
    const val REGION_GLOBAL = "global"
    const val REGION_DRAWER_LIST = "drawer_list"
    const val REGION_DRAWER_PROJECT = "drawer_project"
    const val REGION_SKILL_LIST = "skill_list"
    const val REGION_MODEL_PANEL = "model_panel"
    const val REGION_MCP_LIST = "mcp_list"
    const val REGION_RIGHT_BROWSER = "right_browser"
    const val REGION_STATS_PAGE = "stats_page"
    const val REGION_WORKSPACE_EDITOR = "workspace_editor"
    const val REGION_SETTING_MODEL = "setting_model"
    const val REGION_SETTING_PROVIDER = "setting_provider"
    const val REGION_SETTING_PROVIDER_REMOTE_MODELS = "setting_provider_remote_models"
    const val REGION_SETTING_MCP = "setting_mcp"
    const val REGION_SETTING_WEB = "setting_web"
    const val REGION_SETTING_SEARCH_DETAIL = "setting_search_detail"

    private data class HostEntry(
        val id: Long,
        val priority: Int,
    )

    private class RegionBucket {
        val activeSources = LinkedHashMap<String, String?>()
        val hosts = ArrayList<HostEntry>()
        val state = MutableStateFlow(RegionLoadingState())
    }

    private val lock = Any()
    private val buckets = HashMap<String, RegionBucket>()
    private val nextHostId = AtomicLong(1L)

    private val _activeRegions = MutableStateFlow<Set<String>>(emptySet())
    val activeRegions: StateFlow<Set<String>> = _activeRegions.asStateFlow()

    // 保留全局兜底接口对应的状态流（仅反映 REGION_GLOBAL，不被局部区域触发）
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _activeSource = MutableStateFlow<String?>(null)
    val activeSource: StateFlow<String?> = _activeSource.asStateFlow()

    private val _activeHostId = MutableStateFlow<Long?>(null)
    val activeHostId: StateFlow<Long?> = _activeHostId.asStateFlow()

    fun showRegion(region: String, source: String = region, message: String? = null) {
        val cleanRegion = region.trim()
        val cleanSource = source.trim()
        if (cleanRegion.isEmpty() || cleanSource.isEmpty()) return
        val cleanMessage = message?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            val bucket = getOrCreateBucketLocked(cleanRegion)
            bucket.activeSources.remove(cleanSource)
            bucket.activeSources[cleanSource] = cleanMessage
            publishBucketLocked(cleanRegion, bucket)
        }
    }

    fun hideRegion(region: String, source: String = region) {
        val cleanRegion = region.trim()
        val cleanSource = source.trim()
        if (cleanRegion.isEmpty() || cleanSource.isEmpty()) return
        synchronized(lock) {
            val bucket = buckets[cleanRegion] ?: return
            if (bucket.activeSources.remove(cleanSource) != null) {
                publishBucketLocked(cleanRegion, bucket)
            }
        }
    }

    fun setRegionVisible(
        region: String,
        visible: Boolean,
        source: String = region,
        message: String? = null,
    ) {
        if (visible) {
            showRegion(region = region, source = source, message = message)
        } else {
            hideRegion(region = region, source = source)
        }
    }

    fun clearRegion(region: String) {
        val cleanRegion = region.trim()
        if (cleanRegion.isEmpty()) return
        synchronized(lock) {
            val bucket = buckets[cleanRegion] ?: return
            if (bucket.activeSources.isEmpty()) return
            bucket.activeSources.clear()
            publishBucketLocked(cleanRegion, bucket)
        }
    }

    fun regionState(region: String): StateFlow<RegionLoadingState> {
        val cleanRegion = region.trim().ifEmpty { REGION_GLOBAL }
        return synchronized(lock) {
            getOrCreateBucketLocked(cleanRegion).state.asStateFlow()
        }
    }

    fun isRegionLoading(region: String): Boolean {
        val cleanRegion = region.trim()
        if (cleanRegion.isEmpty()) return false
        return synchronized(lock) {
            buckets[cleanRegion]?.activeSources?.isNotEmpty() == true
        }
    }

    inline fun <T> withRegionLoading(
        region: String,
        source: String = region,
        message: String? = null,
        block: () -> T,
    ): T {
        showRegion(region = region, source = source, message = message)
        return try {
            block()
        } finally {
            hideRegion(region = region, source = source)
        }
    }

    /** 全局兜底接口（默认不启用渲染，保留以兼容尚未区域化的调用方）。 */
    fun show(source: String, message: String? = null) {
        showRegion(region = REGION_GLOBAL, source = source, message = message)
    }

    /** 全局兜底接口。 */
    fun hide(source: String) {
        hideRegion(region = REGION_GLOBAL, source = source)
    }

    /** 全局兜底接口。 */
    fun setVisible(source: String, visible: Boolean, message: String? = null) {
        setRegionVisible(region = REGION_GLOBAL, visible = visible, source = source, message = message)
    }

    fun clearAll() {
        synchronized(lock) {
            var changed = false
            for ((region, bucket) in buckets) {
                if (bucket.activeSources.isNotEmpty()) {
                    bucket.activeSources.clear()
                    publishBucketLocked(region, bucket)
                    changed = true
                }
            }
            if (changed) {
                publishActiveRegionsLocked()
            }
        }
    }

    inline fun <T> withLoading(
        source: String,
        message: String? = null,
        block: () -> T,
    ): T = withRegionLoading(region = REGION_GLOBAL, source = source, message = message, block = block)

    internal fun allocateHostId(): Long = nextHostId.getAndIncrement()

    internal fun registerRegionHost(region: String, hostId: Long, priority: Int = 0) {
        val cleanRegion = region.trim().ifEmpty { REGION_GLOBAL }
        synchronized(lock) {
            val bucket = getOrCreateBucketLocked(cleanRegion)
            bucket.hosts.removeAll { it.id == hostId }
            bucket.hosts.add(HostEntry(id = hostId, priority = priority))
            publishBucketLocked(cleanRegion, bucket)
        }
    }

    internal fun unregisterRegionHost(region: String, hostId: Long) {
        val cleanRegion = region.trim().ifEmpty { REGION_GLOBAL }
        synchronized(lock) {
            val bucket = buckets[cleanRegion] ?: return
            if (bucket.hosts.removeAll { it.id == hostId }) {
                publishBucketLocked(cleanRegion, bucket)
            }
        }
    }

    internal fun registerHost(hostId: Long, priority: Int = 0) {
        registerRegionHost(region = REGION_GLOBAL, hostId = hostId, priority = priority)
    }

    internal fun unregisterHost(hostId: Long) {
        unregisterRegionHost(region = REGION_GLOBAL, hostId = hostId)
    }

    private fun getOrCreateBucketLocked(region: String): RegionBucket =
        buckets.getOrPut(region) { RegionBucket() }

    private fun publishBucketLocked(region: String, bucket: RegionBucket) {
        val loading = bucket.activeSources.isNotEmpty()
        val activeSource = bucket.activeSources.keys.lastOrNull()
        val message = bucket.activeSources.values.lastOrNull { !it.isNullOrBlank() }
        val activeHostId = resolveActiveHostId(bucket.hosts)
        bucket.state.value = RegionLoadingState(
            isLoading = loading,
            message = message,
            activeSource = activeSource,
            activeSources = bucket.activeSources.keys.toSet(),
            activeHostId = activeHostId,
        )
        if (region == REGION_GLOBAL) {
            _isLoading.value = loading
            _activeSource.value = activeSource
            _message.value = message
            _activeHostId.value = activeHostId
        }
        publishActiveRegionsLocked()
    }

    private fun publishActiveRegionsLocked() {
        _activeRegions.value = buckets.entries
            .filter { it.value.activeSources.isNotEmpty() }
            .map { it.key }
            .toSet()
    }

    private fun resolveActiveHostId(hosts: List<HostEntry>): Long? {
        var best: HostEntry? = null
        for (entry in hosts) {
            if (best == null || entry.priority >= best.priority) {
                best = entry
            }
        }
        return best?.id
    }
}
