package me.rerere.rikkahub.data.hermes

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "SideQuestionIndex"

/**
 * 一条侧问的展示视图：以服务端 `session.list` 的 `parent_session_id` 父子关系为准推导得出。
 *
 * 侧问会话本身是服务端独立分支会话，拥有完整的多轮历史；
 * 排序按服务端 `started_at` 升序，序号 `#1`、`#2`… 由排序位置算出，跨设备一致。
 * 本地 [SideQuestionIndex] 仅作为以 [serverSessionId] 为主键的缓存（标题覆盖、摘要、离线回落），
 * 不再作为「这条侧问存不存在」的权威依据。
 */
@Serializable
data class HermesSideQuestion(
    /** 侧问自己的服务端会话 ID（跨设备唯一主键）。 */
    val serverSessionId: String,
    /** 对应的本机 [me.rerere.rikkahub.data.model.Conversation.id] 字符串（按设备映射，非主键）。 */
    val conversationId: String,
    /** 所属主对话的本机 Conversation.id 字符串（供本机 UI 按对话 ID 过滤）。 */
    val parentConversationId: String,
    /** 该主对话下的序号：按服务端 started_at 升序位置算出（1 显示为 `#1`），跨设备一致。 */
    val ordinal: Int,
    /** 当前标题（优先本地重命名覆盖或服务端标题，默认 `侧问 #N`）。 */
    val title: String,
    val createdAtMillis: Long,
    /** 最近一次同步到的内容摘要（服务端 preview），用于搜索内容。 */
    val contentSnippet: String = "",
    /** 所属主对话的服务端 session key（服务端父子关系的权威键）。 */
    val parentServerSessionId: String = "",
) {
    val label: String get() = "#$ordinal"

    /** 搜索匹配：标题、序号、内容摘要任一命中。 */
    fun matches(query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return title.contains(q, ignoreCase = true) ||
            label.contains(q, ignoreCase = true) ||
            contentSnippet.contains(q, ignoreCase = true)
    }
}

/**
 * 按 [serverSessionId] 索引的本地偏好与离线回落缓存记录。
 *
 * - 只存本地偏好（重命名标题覆盖、摘要、已提升标记）及上次同步快照（用于 `session.list` 失败时回落展示）；
 * - 旧版纯本地条目若在首次服务端迁移时查不到，标记 [invalidated] = true 不再显示，保留记录供日志审计。
 */
@Serializable
data class SideQuestionCacheEntry(
    val serverSessionId: String,
    val parentServerSessionId: String = "",
    val lastConversationId: String = "",
    val lastParentConversationId: String = "",
    val titleOverride: String? = null,
    val lastServerTitle: String = "",
    val contentSnippet: String = "",
    val startedAtMillis: Long = 0L,
    val invalidated: Boolean = false,
    val promoted: Boolean = false,
    val scopeKey: String = "",
)

/** 服务端 `session.list` 同步行投影，供 [SideQuestionIndex.reconcileFromServer] 推导父子关系。 */
data class ServerSessionNode(
    val serverSessionId: String,
    val parentSessionId: String?,
    val conversationId: String,
    val title: String,
    val preview: String,
    val startedAtMillis: Long,
)

enum class SideQuestionSyncStatus {
    /** 尚未完成过首次服务端同步。 */
    INITIAL,
    /** 最近一次服务端 `session.list` 同步成功，列表以服务端为准。 */
    SYNCED,
    /** 最近一次服务端 `session.list` 失败，当前回落到本地缓存（可能不是最新）。 */
    FAILED_USING_CACHE,
}

data class SideQuestionSyncState(
    val status: SideQuestionSyncStatus = SideQuestionSyncStatus.INITIAL,
    val lastSyncedAtMillis: Long? = null,
    val lastError: String? = null,
) {
    val isStale: Boolean get() = status == SideQuestionSyncStatus.FAILED_USING_CACHE
    val isSynced: Boolean get() = status == SideQuestionSyncStatus.SYNCED
}

data class OptimisticRenameToken internal constructor(
    val serverSessionId: String,
    val previousEntry: HermesSideQuestion?,
    val previousCache: SideQuestionCacheEntry?,
)

interface SideQuestionStorage {
    fun getAll(): Map<String, String>
    fun put(key: String, value: String)
    fun remove(key: String)
}

private class SharedPrefsSideQuestionStorage(
    private val prefs: SharedPreferences,
) : SideQuestionStorage {
    override fun getAll(): Map<String, String> =
        prefs.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

    override fun put(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

/**
 * 左屏「所有对话」的可见性规则（纯函数，便于单测）。
 *
 * 侧问在服务端就是普通会话，左屏的分页流会把它一起捞出来；只有从侧问列表摘掉
 * （= 提升为主问）之后才允许进左屏。
 */
internal object SideQuestionListFilter {
    fun excludedConversationIds(entries: Collection<HermesSideQuestion>): Set<String> =
        entries.mapTo(HashSet()) { it.conversationId }

    fun excludedServerSessionIds(entries: Collection<HermesSideQuestion>): Set<String> =
        entries.mapNotNullTo(HashSet()) { it.serverSessionId.takeIf(String::isNotBlank) }

    fun isVisibleInConversationList(conversationId: String, excluded: Set<String>): Boolean =
        conversationId.isNotEmpty() && conversationId !in excluded
}

/**
 * 侧问状态与本地缓存中心（以服务端 `parent_session_id` 推导为准，本地持久化仅做缓存）：
 *
 * - 权威来源：服务端 `session.list` 返回的 `parent_session_id` 父子关系，按 `started_at` 升序排列并计算 `#1`/`#2`… 序号；
 * - 本地缓存：按 `serverSessionId` 索引（`"cache:<serverSessionId>"`），保存标题覆盖、内容摘要、提升状态与离线回落快照；
 * - 一次性迁移（v1 → v2）：首次成功拉取服务端列表时，将旧 `"side:<serverSessionId>"` 条目按 `serverSessionId` 合并：
 *   服务端存在的保留本地标题覆盖；服务端查不到的标记 `invalidated = true`（不物理删除），记录 orphan 计数并打日志，写入版本标记只跑一次；
 * - 失败回落：`session.list` 失败时回落到本地缓存，通过 [syncState] 明确标注 `FAILED_USING_CACHE`（可能不是最新），区分「确实没有侧问」和「拉不到」。
 */
class SideQuestionIndex internal constructor(
    private val storage: SideQuestionStorage,
) {
    constructor(context: Context) : this(
        SharedPrefsSideQuestionStorage(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        ),
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    /** 当前对外展示的活跃侧问（按 serverSessionId 索引）。 */
    private val activeByServerId = ConcurrentHashMap<String, HermesSideQuestion>()

    /** 每条活跃侧问所属的同步作用域（`providerId|profileKey`；空串表示未关联作用域的离线/本地条目）。 */
    private val scopeByServerId = ConcurrentHashMap<String, String>()

    /** 按 `serverSessionId` 索引的持久化本地缓存。 */
    private val cacheByServerId = ConcurrentHashMap<String, SideQuestionCacheEntry>()

    /** 尚未完成 v1→v2 迁移的旧版 `"side:"` 条目（按 `serverSessionId` 索引）。 */
    private val legacyByServerId = ConcurrentHashMap<String, HermesSideQuestion>()

    /** 本进程内已成功同步过服务端列表的作用域集合。 */
    private val syncedScopes = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var schemaVersion: Int = SCHEMA_VERSION_V1

    @Volatile
    private var migrationOrphanCountValue: Int = 0

    private val _all = MutableStateFlow<List<HermesSideQuestion>>(emptyList())

    /** 全部侧问（按创建时间正序、同父对话内按序号正序），供右屏与左屏过滤使用。 */
    val all: StateFlow<List<HermesSideQuestion>> = _all.asStateFlow()

    private val _syncState = MutableStateFlow(SideQuestionSyncState())

    /** 侧问同步状态：用于明确区分「确实没有侧问」「拉不到」「回落本地缓存（可能不是最新）」。 */
    val syncState: StateFlow<SideQuestionSyncState> = _syncState.asStateFlow()

    init {
        val stored = storage.getAll()
        schemaVersion = stored[KEY_SCHEMA_VERSION]?.toIntOrNull() ?: SCHEMA_VERSION_V1
        migrationOrphanCountValue = stored[KEY_MIGRATION_ORPHAN_COUNT]?.toIntOrNull() ?: 0

        for ((key, raw) in stored) {
            if (!key.startsWith(CACHE_KEY_PREFIX)) continue
            val entry = runCatching { json.decodeFromString<SideQuestionCacheEntry>(raw) }.getOrNull() ?: continue
            if (entry.serverSessionId.isBlank()) continue
            cacheByServerId[entry.serverSessionId] = entry
        }

        if (schemaVersion < CURRENT_SCHEMA_VERSION) {
            for ((key, raw) in stored) {
                if (!key.startsWith(LEGACY_KEY_PREFIX)) continue
                val entry = runCatching { json.decodeFromString<HermesSideQuestion>(raw) }.getOrNull() ?: continue
                if (entry.serverSessionId.isBlank()) continue
                legacyByServerId[entry.serverSessionId] = entry
                activeByServerId[entry.serverSessionId] = entry
                scopeByServerId[entry.serverSessionId] = ""
            }
        } else {
            restoreFallbackFromCacheLocked(scopeFilter = null)
        }

        publishLocked()
    }

    fun isMigrationCompleted(): Boolean = schemaVersion >= CURRENT_SCHEMA_VERSION

    fun migrationOrphanCount(): Int = migrationOrphanCountValue

    /** 左屏要排除的会话 ID 集合。 */
    fun conversationIds(): Set<String> = SideQuestionListFilter.excludedConversationIds(activeByServerId.values)

    /** 该会话是不是某个主对话的侧问（用于禁止侧问套侧问、隐藏「新建侧问」入口）。 */
    fun isSideQuestion(conversationId: String): Boolean =
        activeByServerId.values.any { it.conversationId == conversationId }

    fun of(parentConversationId: String): List<HermesSideQuestion> =
        activeByServerId.values
            .filter { it.parentConversationId == parentConversationId }
            .sortedWith(
                compareBy<HermesSideQuestion> { it.ordinal }
                    .thenBy { it.createdAtMillis }
                    .thenBy { it.serverSessionId },
            )

    fun byServerId(serverSessionId: String): HermesSideQuestion? =
        activeByServerId[serverSessionId]

    fun byConversationId(conversationId: String): HermesSideQuestion? =
        activeByServerId.values.firstOrNull { it.conversationId == conversationId }

    /** 该主对话下下一个序号：现有最大序号 + 1（新建侧问时的默认建议序号，服务端同步后以 started_at 位置为准）。 */
    fun nextOrdinal(parentConversationId: String): Int =
        (of(parentConversationId).maxOfOrNull { it.ordinal } ?: 0) + 1

    fun defaultTitle(parentConversationId: String): String = "侧问 #${nextOrdinal(parentConversationId)}"

    /**
     * 以服务端 `session.list` 返回的会话列表为准，推导侧问集合并与本地缓存合并：
     * 1. 若尚未完成 v1→v2 迁移，先执行一次性迁移（写入版本标记，保留匹配条目的本地标题覆盖，未匹配条目置 `invalidated = true` 并打 orphan 日志）；
     * 2. 按 `parent_session_id` 推导侧问（排除从侧问 fork 出来的二级分支如 Rikkahub3，以及已提升为主对话的条目）；
     * 3. 同一主对话下按 `started_at` 升序排列，序号 `#1`、`#2`… 由排序位置算出，跨设备一致；
     * 4. 更新按 `serverSessionId` 索引的本地缓存，并将同步状态置为 [SideQuestionSyncStatus.SYNCED]。
     */
    fun reconcileFromServer(
        scopeKey: String,
        nodes: List<ServerSessionNode>,
        resolveExistingParentConversationId: (parentServerSessionId: String) -> String?,
        isCompleteList: Boolean,
    ): List<HermesSideQuestion> = synchronized(lock) {
        val nodesById = nodes.associateBy { it.serverSessionId }

        if (schemaVersion < CURRENT_SCHEMA_VERSION) {
            runOneTimeMigrationLocked(scopeKey, nodesById)
        }

        val memo = HashMap<String, Boolean>(nodes.size)
        val visiting = HashSet<String>()

        val derivedNodes = nodes.filter { node ->
            isDerivedSideQuestionLocked(
                serverId = node.serverSessionId,
                nodesById = nodesById,
                memo = memo,
                visiting = visiting,
                resolveExistingParentConversationId = resolveExistingParentConversationId,
            )
        }
        val groupedByParent = derivedNodes.groupBy { it.parentSessionId!!.trim() }
        val derivedEntries = ArrayList<HermesSideQuestion>(derivedNodes.size)

        for ((parentServerId, children) in groupedByParent) {
            val parentConversationId = nodesById[parentServerId]?.conversationId
                ?: resolveExistingParentConversationId(parentServerId)
                ?: continue
            val sorted = children.sortedWith(
                compareBy<ServerSessionNode> { it.startedAtMillis }
                    .thenBy { it.serverSessionId },
            )
            sorted.forEachIndexed { index, child ->
                val ordinal = index + 1
                val existingCache = cacheByServerId[child.serverSessionId]
                val serverTitle = child.title.trim()
                val serverSnippet = listOf(child.title, child.preview)
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                    .trim()

                // 若服务端标题相对上次同步发生了变化（例如在另一台设备或网页端重命名），采纳服务端新标题；
                // 否则保留本地标题覆盖（含迁移保留下来的旧本地标题）。
                val serverTitleChanged = existingCache != null &&
                    serverTitle.isNotEmpty() &&
                    serverTitle != existingCache.lastServerTitle
                val effectiveTitleOverride = when {
                    serverTitleChanged -> null
                    existingCache?.titleOverride?.isNotBlank() == true -> existingCache.titleOverride
                    else -> null
                }
                val effectiveTitle = effectiveTitleOverride
                    ?: serverTitle.ifEmpty { "侧问 #$ordinal" }
                val effectiveSnippet = serverSnippet.ifEmpty { existingCache?.contentSnippet.orEmpty() }
                val effectiveStartedAt = child.startedAtMillis.takeIf { it > 0L }
                    ?: existingCache?.startedAtMillis
                    ?: 0L

                val updatedCache = SideQuestionCacheEntry(
                    serverSessionId = child.serverSessionId,
                    parentServerSessionId = parentServerId,
                    lastConversationId = child.conversationId,
                    lastParentConversationId = parentConversationId,
                    titleOverride = effectiveTitleOverride,
                    lastServerTitle = serverTitle.ifEmpty { existingCache?.lastServerTitle.orEmpty() },
                    contentSnippet = effectiveSnippet,
                    startedAtMillis = effectiveStartedAt,
                    invalidated = false,
                    promoted = false,
                    scopeKey = scopeKey,
                )
                cacheByServerId[child.serverSessionId] = updatedCache
                persistCacheLocked(updatedCache)

                derivedEntries.add(
                    HermesSideQuestion(
                        serverSessionId = child.serverSessionId,
                        conversationId = child.conversationId,
                        parentConversationId = parentConversationId,
                        ordinal = ordinal,
                        title = effectiveTitle,
                        createdAtMillis = effectiveStartedAt,
                        contentSnippet = effectiveSnippet,
                        parentServerSessionId = parentServerId,
                    ),
                )
            }
        }

        // 先写入最新服务端推导条目，再移除本作用域（及未绑定作用域）已不存在的旧条目，避免并发读取出现瞬时空窗。
        val derivedServerIds = HashSet<String>(derivedEntries.size)
        for (entry in derivedEntries) {
            derivedServerIds.add(entry.serverSessionId)
            activeByServerId[entry.serverSessionId] = entry
            scopeByServerId[entry.serverSessionId] = scopeKey
        }
        val toRemove = activeByServerId.keys.filter { id ->
            id !in derivedServerIds && (scopeByServerId[id].orEmpty().let { it == scopeKey || it.isEmpty() })
        }
        for (id in toRemove) {
            activeByServerId.remove(id)
            scopeByServerId.remove(id)
        }

        // 完整列表下清理已确认被服务端删除的普通缓存（保留 invalidated 的迁移孤儿记录供审计）。
        if (isCompleteList) {
            val staleCacheIds = cacheByServerId.values
                .filter { cached ->
                    cached.scopeKey == scopeKey &&
                        !cached.invalidated &&
                        cached.serverSessionId !in nodesById
                }
                .map { it.serverSessionId }
            for (staleId in staleCacheIds) {
                cacheByServerId.remove(staleId)
                storage.remove("$CACHE_KEY_PREFIX$staleId")
            }
        }

        syncedScopes.add(scopeKey)
        _syncState.value = SideQuestionSyncState(
            status = SideQuestionSyncStatus.SYNCED,
            lastSyncedAtMillis = System.currentTimeMillis(),
            lastError = null,
        )
        publishLocked()
        derivedEntries
    }

    /**
     * `session.list` 拉取失败时调用：保留或恢复本地缓存，并将同步状态标注为 [SideQuestionSyncStatus.FAILED_USING_CACHE]，
     * 确保 UI 标注「可能不是最新」而不误显示为「还没有侧问」。
     */
    fun markSyncFailed(scopeKey: String, errorMessage: String?) = synchronized(lock) {
        if (scopeKey !in syncedScopes) {
            restoreFallbackFromCacheLocked(scopeFilter = scopeKey)
        }
        _syncState.value = SideQuestionSyncState(
            status = SideQuestionSyncStatus.FAILED_USING_CACHE,
            lastSyncedAtMillis = _syncState.value.lastSyncedAtMillis,
            lastError = errorMessage?.takeIf { it.isNotBlank() },
        )
        publishLocked()
    }

    /** 切换账号/凭据时重置同步状态，等待新账号的首次 `session.list` 同步。 */
    fun resetSyncStateForCredentialChange() = synchronized(lock) {
        syncedScopes.clear()
        _syncState.value = SideQuestionSyncState(status = SideQuestionSyncStatus.INITIAL)
    }

    fun add(entry: HermesSideQuestion): HermesSideQuestion =
        addOptimistic(entry, scopeKey = "")

    /** 新建侧问成功后的乐观登记：写入内存活跃列表并更新以 `serverSessionId` 为键的本地缓存。 */
    fun addOptimistic(entry: HermesSideQuestion, scopeKey: String): HermesSideQuestion = synchronized(lock) {
        activeByServerId[entry.serverSessionId] = entry
        scopeByServerId[entry.serverSessionId] = scopeKey
        val existing = cacheByServerId[entry.serverSessionId]
        val cached = SideQuestionCacheEntry(
            serverSessionId = entry.serverSessionId,
            parentServerSessionId = entry.parentServerSessionId.ifBlank { existing?.parentServerSessionId.orEmpty() },
            lastConversationId = entry.conversationId,
            lastParentConversationId = entry.parentConversationId,
            titleOverride = null,
            lastServerTitle = entry.title.trim(),
            contentSnippet = entry.contentSnippet.ifBlank { existing?.contentSnippet.orEmpty() },
            startedAtMillis = entry.createdAtMillis,
            invalidated = false,
            promoted = false,
            scopeKey = scopeKey.ifBlank { existing?.scopeKey.orEmpty() },
        )
        cacheByServerId[entry.serverSessionId] = cached
        persistCacheLocked(cached)
        publishLocked()
        entry
    }

    /**
     * 乐观重命名：立即更新界面显示与本地缓存，并返回回滚凭证；
     * 服务端写入成功后调用 [commitServerRename]，失败时调用 [rollbackOptimisticRename]。
     */
    fun beginOptimisticRename(serverSessionId: String, newTitle: String): OptimisticRenameToken? = synchronized(lock) {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return@synchronized null
        val previousEntry = activeByServerId[serverSessionId]
        val previousCache = cacheByServerId[serverSessionId]
        if (previousEntry == null && previousCache == null) return@synchronized null

        if (previousEntry != null) {
            activeByServerId[serverSessionId] = previousEntry.copy(title = clean)
        }
        val updatedCache = (previousCache ?: SideQuestionCacheEntry(
            serverSessionId = serverSessionId,
            parentServerSessionId = previousEntry?.parentServerSessionId.orEmpty(),
            lastConversationId = previousEntry?.conversationId.orEmpty(),
            lastParentConversationId = previousEntry?.parentConversationId.orEmpty(),
            contentSnippet = previousEntry?.contentSnippet.orEmpty(),
            startedAtMillis = previousEntry?.createdAtMillis ?: 0L,
            scopeKey = scopeByServerId[serverSessionId].orEmpty(),
        )).copy(titleOverride = clean)
        cacheByServerId[serverSessionId] = updatedCache
        persistCacheLocked(updatedCache)
        publishLocked()
        OptimisticRenameToken(
            serverSessionId = serverSessionId,
            previousEntry = previousEntry,
            previousCache = previousCache,
        )
    }

    /** 服务端重命名确认后落定缓存（同步 `lastServerTitle` 并清除临时本地覆盖，便于跨设备同步后续改名）。 */
    fun commitServerRename(serverSessionId: String, confirmedTitle: String): HermesSideQuestion? = synchronized(lock) {
        val clean = confirmedTitle.trim()
        if (clean.isEmpty()) return@synchronized activeByServerId[serverSessionId]
        val existingEntry = activeByServerId[serverSessionId]
        val updatedEntry = existingEntry?.copy(title = clean)
        if (updatedEntry != null) {
            activeByServerId[serverSessionId] = updatedEntry
        }
        val existingCache = cacheByServerId[serverSessionId]
        if (existingCache != null || updatedEntry != null) {
            val updatedCache = (existingCache ?: SideQuestionCacheEntry(
                serverSessionId = serverSessionId,
                parentServerSessionId = updatedEntry?.parentServerSessionId.orEmpty(),
                lastConversationId = updatedEntry?.conversationId.orEmpty(),
                lastParentConversationId = updatedEntry?.parentConversationId.orEmpty(),
                contentSnippet = updatedEntry?.contentSnippet.orEmpty(),
                startedAtMillis = updatedEntry?.createdAtMillis ?: 0L,
                scopeKey = scopeByServerId[serverSessionId].orEmpty(),
            )).copy(
                titleOverride = null,
                lastServerTitle = clean,
            )
            cacheByServerId[serverSessionId] = updatedCache
            persistCacheLocked(updatedCache)
        }
        publishLocked()
        updatedEntry
    }

    /** 服务端重命名失败时回滚乐观更新。 */
    fun rollbackOptimisticRename(token: OptimisticRenameToken?) = synchronized(lock) {
        if (token == null) return@synchronized
        val serverId = token.serverSessionId
        if (token.previousEntry != null && activeByServerId.containsKey(serverId)) {
            activeByServerId[serverId] = token.previousEntry
        }
        if (token.previousCache != null) {
            cacheByServerId[serverId] = token.previousCache
            persistCacheLocked(token.previousCache)
        } else {
            cacheByServerId.remove(serverId)
            storage.remove("$CACHE_KEY_PREFIX$serverId")
        }
        publishLocked()
    }

    fun rename(serverSessionId: String, title: String): HermesSideQuestion? = synchronized(lock) {
        val existing = activeByServerId[serverSessionId] ?: return@synchronized null
        val clean = title.trim()
        if (clean.isEmpty()) return@synchronized existing
        val updated = existing.copy(title = clean)
        activeByServerId[serverSessionId] = updated
        val existingCache = cacheByServerId[serverSessionId]
        val updatedCache = (existingCache ?: SideQuestionCacheEntry(
            serverSessionId = serverSessionId,
            parentServerSessionId = existing.parentServerSessionId,
            lastConversationId = existing.conversationId,
            lastParentConversationId = existing.parentConversationId,
            contentSnippet = existing.contentSnippet,
            startedAtMillis = existing.createdAtMillis,
            scopeKey = scopeByServerId[serverSessionId].orEmpty(),
        )).copy(titleOverride = clean)
        cacheByServerId[serverSessionId] = updatedCache
        persistCacheLocked(updatedCache)
        publishLocked()
        updated
    }

    /** 同步到的内容摘要（服务端 preview），用于「按内容搜索」。 */
    fun updateSnippet(serverSessionId: String, snippet: String): HermesSideQuestion? = synchronized(lock) {
        val existing = activeByServerId[serverSessionId] ?: return@synchronized null
        val clean = snippet.trim()
        if (clean == existing.contentSnippet) return@synchronized existing
        val updated = existing.copy(contentSnippet = clean)
        activeByServerId[serverSessionId] = updated
        val existingCache = cacheByServerId[serverSessionId]
        if (existingCache != null) {
            val updatedCache = existingCache.copy(contentSnippet = clean)
            cacheByServerId[serverSessionId] = updatedCache
            persistCacheLocked(updatedCache)
        }
        publishLocked()
        updated
    }

    /**
     * 将侧问标记为已提升为主对话：立即从侧问列表摘除，并在缓存中持久化 `promoted = true`，
     * 避免后续 `session.list` 同步时因服务端仍带 `parent_session_id` 又把它吸回侧问列表。
     */
    fun markPromoted(serverSessionId: String): Boolean = synchronized(lock) {
        val existing = activeByServerId.remove(serverSessionId) ?: return@synchronized false
        val ownerScope = scopeByServerId.remove(serverSessionId).orEmpty()
        legacyByServerId.remove(serverSessionId)
        val existingCache = cacheByServerId[serverSessionId]
        val promotedCache = (existingCache ?: SideQuestionCacheEntry(
            serverSessionId = serverSessionId,
            parentServerSessionId = existing.parentServerSessionId,
            lastConversationId = existing.conversationId,
            lastParentConversationId = existing.parentConversationId,
            lastServerTitle = existing.title,
            contentSnippet = existing.contentSnippet,
            startedAtMillis = existing.createdAtMillis,
            scopeKey = ownerScope,
        )).copy(promoted = true, invalidated = false)
        cacheByServerId[serverSessionId] = promotedCache
        persistCacheLocked(promotedCache)
        publishLocked()
        true
    }

    /**
     * 当 `HermesSessionRegistry` 中的 `serverSessionId` 更新后，把陈旧的侧问条目修正到新 ID。
     * 若新 ID 已被另一条不同 `conversationId` 的侧问占用，拒绝覆盖并返回 null。
     */
    fun rebindServerSessionId(
        conversationId: String,
        newServerSessionId: String,
    ): HermesSideQuestion? = synchronized(lock) {
        val cleanNewId = newServerSessionId.trim()
        if (cleanNewId.isEmpty()) return@synchronized null
        val existing = activeByServerId.values.firstOrNull { it.conversationId == conversationId }
            ?: return@synchronized null
        if (existing.serverSessionId == cleanNewId) return@synchronized existing
        val conflict = activeByServerId[cleanNewId]
        if (conflict != null && conflict.conversationId != conversationId) {
            return@synchronized null
        }
        val oldId = existing.serverSessionId
        val ownerScope = scopeByServerId.remove(oldId).orEmpty()
        activeByServerId.remove(oldId)
        legacyByServerId.remove(oldId)
        val oldCache = cacheByServerId.remove(oldId)
        storage.remove("$CACHE_KEY_PREFIX$oldId")
        storage.remove("$LEGACY_KEY_PREFIX$oldId")

        val updated = existing.copy(serverSessionId = cleanNewId)
        activeByServerId[cleanNewId] = updated
        scopeByServerId[cleanNewId] = ownerScope
        val updatedCache = (oldCache ?: SideQuestionCacheEntry(
            serverSessionId = cleanNewId,
            parentServerSessionId = updated.parentServerSessionId,
            lastConversationId = updated.conversationId,
            lastParentConversationId = updated.parentConversationId,
            lastServerTitle = updated.title,
            contentSnippet = updated.contentSnippet,
            startedAtMillis = updated.createdAtMillis,
            scopeKey = ownerScope,
        )).copy(serverSessionId = cleanNewId)
        cacheByServerId[cleanNewId] = updatedCache
        persistCacheLocked(updatedCache)
        publishLocked()
        updated
    }

    fun remove(serverSessionId: String) = synchronized(lock) {
        activeByServerId.remove(serverSessionId)
        scopeByServerId.remove(serverSessionId)
        legacyByServerId.remove(serverSessionId)
        cacheByServerId.remove(serverSessionId)
        storage.remove("$CACHE_KEY_PREFIX$serverSessionId")
        storage.remove("$LEGACY_KEY_PREFIX$serverSessionId")
        publishLocked()
    }

    fun removeByConversationId(conversationId: String): Boolean = synchronized(lock) {
        val matchedKeys = HashSet<String>()
        activeByServerId.values
            .filter { it.conversationId == conversationId }
            .forEach { matchedKeys.add(it.serverSessionId) }
        cacheByServerId.values
            .filter { !it.invalidated && it.lastConversationId == conversationId }
            .forEach { matchedKeys.add(it.serverSessionId) }
        if (matchedKeys.isEmpty()) return@synchronized false
        for (serverId in matchedKeys) {
            activeByServerId.remove(serverId)
            scopeByServerId.remove(serverId)
            legacyByServerId.remove(serverId)
            cacheByServerId.remove(serverId)
            storage.remove("$CACHE_KEY_PREFIX$serverId")
            storage.remove("$LEGACY_KEY_PREFIX$serverId")
        }
        publishLocked()
        true
    }

    private fun isDerivedSideQuestionLocked(
        serverId: String,
        nodesById: Map<String, ServerSessionNode>,
        memo: MutableMap<String, Boolean>,
        visiting: MutableSet<String>,
        resolveExistingParentConversationId: (parentServerSessionId: String) -> String?,
    ): Boolean {
        memo[serverId]?.let { return it }
        val node = nodesById[serverId] ?: return false
        val parentId = node.parentSessionId?.trim()?.takeIf { it.isNotEmpty() } ?: run {
            memo[serverId] = false
            return false
        }
        if (parentId == serverId || cacheByServerId[serverId]?.promoted == true) {
            memo[serverId] = false
            return false
        }
        if (!visiting.add(serverId)) {
            memo[serverId] = false
            return false
        }
        val parentInServer = nodesById[parentId]
        val result = if (parentInServer != null) {
            // 侧问不能再下挂侧问：若父会话本身是侧问，则当前会话是从侧问 fork 出来的普通对话（如 Rikkahub3）。
            !isDerivedSideQuestionLocked(
                serverId = parentId,
                nodesById = nodesById,
                memo = memo,
                visiting = visiting,
                resolveExistingParentConversationId = resolveExistingParentConversationId,
            )
        } else {
            // 父会话不在本页列表中（例如早于 100 条上限或已被删除）：
            // 只有父会话能解析到本机已有主对话且父会话本身不是侧问时才归为侧问，避免孤儿会话被藏进不可见列表。
            val parentCache = cacheByServerId[parentId]
            val parentIsKnownSideQuestion = parentCache != null &&
                parentCache.parentServerSessionId.isNotBlank() &&
                !parentCache.promoted
            !parentIsKnownSideQuestion && resolveExistingParentConversationId(parentId) != null
        }
        visiting.remove(serverId)
        memo[serverId] = result
        return result
    }

    private fun runOneTimeMigrationLocked(
        scopeKey: String,
        nodesById: Map<String, ServerSessionNode>,
    ) {
        var matched = 0
        var orphans = 0
        for ((serverId, legacy) in legacyByServerId) {
            val serverNode = nodesById[serverId]
            if (serverNode != null) {
                matched++
                val existing = cacheByServerId[serverId]
                val localTitle = legacy.title.trim().takeIf { it.isNotEmpty() }
                val merged = SideQuestionCacheEntry(
                    serverSessionId = serverId,
                    parentServerSessionId = serverNode.parentSessionId.orEmpty(),
                    lastConversationId = serverNode.conversationId,
                    lastParentConversationId = legacy.parentConversationId,
                    titleOverride = existing?.titleOverride ?: localTitle,
                    lastServerTitle = serverNode.title.trim(),
                    contentSnippet = existing?.contentSnippet?.ifBlank { legacy.contentSnippet }
                        ?: legacy.contentSnippet,
                    startedAtMillis = serverNode.startedAtMillis.takeIf { it > 0L } ?: legacy.createdAtMillis,
                    invalidated = false,
                    promoted = existing?.promoted == true,
                    scopeKey = scopeKey,
                )
                cacheByServerId[serverId] = merged
                persistCacheLocked(merged)
            } else {
                orphans++
                // 服务端查不到的旧本地条目：标记失效不再显示，不直接删除，保留供审计。
                val orphanEntry = SideQuestionCacheEntry(
                    serverSessionId = serverId,
                    parentServerSessionId = legacy.parentServerSessionId,
                    lastConversationId = legacy.conversationId,
                    lastParentConversationId = legacy.parentConversationId,
                    titleOverride = legacy.title.trim().takeIf { it.isNotEmpty() },
                    lastServerTitle = "",
                    contentSnippet = legacy.contentSnippet,
                    startedAtMillis = legacy.createdAtMillis,
                    invalidated = true,
                    promoted = false,
                    scopeKey = "",
                )
                cacheByServerId[serverId] = orphanEntry
                persistCacheLocked(orphanEntry)
            }
        }
        legacyByServerId.clear()
        schemaVersion = CURRENT_SCHEMA_VERSION
        migrationOrphanCountValue = orphans
        storage.put(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION.toString())
        storage.put(KEY_MIGRATION_ORPHAN_COUNT, orphans.toString())
        logInfo(
            "SideQuestionIndex migration v1->v2 completed once: matched=$matched, orphans=$orphans (invalidated, retained)",
        )
    }

    private fun restoreFallbackFromCacheLocked(scopeFilter: String?) {
        val candidates = cacheByServerId.values.filter { cached ->
            !cached.invalidated &&
                !cached.promoted &&
                cached.serverSessionId.isNotBlank() &&
                cached.lastConversationId.isNotBlank() &&
                cached.lastParentConversationId.isNotBlank() &&
                (scopeFilter == null || cached.scopeKey.isEmpty() || cached.scopeKey == scopeFilter)
        }
        val grouped = candidates.groupBy { cached ->
            cached.parentServerSessionId.ifBlank { cached.lastParentConversationId }
        }
        for ((_, children) in grouped) {
            val sorted = children.sortedWith(
                compareBy<SideQuestionCacheEntry> { it.startedAtMillis }
                    .thenBy { it.serverSessionId },
            )
            sorted.forEachIndexed { index, cached ->
                val ordinal = index + 1
                val title = cached.titleOverride?.trim()?.takeIf { it.isNotEmpty() }
                    ?: cached.lastServerTitle.trim().takeIf { it.isNotEmpty() }
                    ?: "侧问 #$ordinal"
                activeByServerId[cached.serverSessionId] = HermesSideQuestion(
                    serverSessionId = cached.serverSessionId,
                    conversationId = cached.lastConversationId,
                    parentConversationId = cached.lastParentConversationId,
                    ordinal = ordinal,
                    title = title,
                    createdAtMillis = cached.startedAtMillis,
                    contentSnippet = cached.contentSnippet,
                    parentServerSessionId = cached.parentServerSessionId,
                )
                scopeByServerId[cached.serverSessionId] = cached.scopeKey
            }
        }
    }

    private fun publishLocked() {
        _all.value = activeByServerId.values.sortedWith(
            compareBy<HermesSideQuestion> { it.createdAtMillis }
                .thenBy { it.ordinal }
                .thenBy { it.serverSessionId },
        )
    }

    private fun persistCacheLocked(entry: SideQuestionCacheEntry) {
        storage.put("$CACHE_KEY_PREFIX${entry.serverSessionId}", json.encodeToString(entry))
    }

    private fun logInfo(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    companion object {
        private const val PREFS_NAME = "hermes_side_questions_v1"
        private const val LEGACY_KEY_PREFIX = "side:"
        private const val CACHE_KEY_PREFIX = "cache:"
        private const val KEY_SCHEMA_VERSION = "meta:schema_version"
        private const val KEY_MIGRATION_ORPHAN_COUNT = "meta:migration_orphan_count"
        private const val SCHEMA_VERSION_V1 = 1
        internal const val CURRENT_SCHEMA_VERSION = 2
    }
}
