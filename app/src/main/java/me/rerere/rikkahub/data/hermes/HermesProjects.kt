package me.rerere.rikkahub.data.hermes

import android.app.Application
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAuthClient
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.ai.provider.providers.hermes.HermesRpcException
import me.rerere.ai.provider.providers.hermes.HermesSessionSummary
import me.rerere.ai.provider.providers.hermes.parseHermesSessionSummary
import me.rerere.common.http.await
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.RequestLoggingInterceptor
import me.rerere.rikkahub.data.datastore.HermesProjectCacheItem
import me.rerere.rikkahub.data.datastore.HermesProjectSessionCache
import me.rerere.rikkahub.data.datastore.HermesProjectsTreeCache
import me.rerere.rikkahub.data.datastore.SettingsStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.logging.HttpLoggingInterceptor
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private const val TAG = "HermesProjects"
const val HERMES_PROJECTS_CACHE_TTL_MS = 60_000L
/** 服务端 project_tree 里「未归入任何项目」的兜底桶 id。 */
internal const val NO_PROJECT_BUCKET_ID = "__no_project__"
private const val DEFAULT_PREVIEW_LIMIT = 5
private const val DEFAULT_SESSION_LIMIT = 2000
private const val DEFAULT_PROJECT_SESSIONS_LIMIT = 5000
private const val RPC_TIMEOUT_MS = 30_000L
private const val CACHE_KEY_VERSION = "v2"

data class HermesProjectSession(
    val id: String,
    val title: String,
    val preview: String = "",
    val startedAt: Double = 0.0,
    val lastActive: Double = startedAt,
    val messageCount: Int = 0,
    val source: String = "",
    val pinned: Boolean = false,
) {
    fun displayTitle(fallback: String): String =
        title.trim()
            .ifBlank { preview.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(48).orEmpty() }
            .ifBlank { fallback }

    fun toSessionSummary(): HermesSessionSummary = HermesSessionSummary(
        id = id,
        title = title,
        preview = preview,
        startedAt = startedAt,
        messageCount = messageCount,
        lastActive = lastActive,
        source = source,
        pinned = pinned,
    )
}

data class HermesProjectFolder(
    val path: String?,
    val label: String?,
    val isPrimary: Boolean?,
)

private fun isAutoProjectId(id: String): Boolean = '/' in id || '\\' in id

data class HermesProjectGroup(
    val id: String,
    val name: String,
    val repos: List<String> = emptyList(),
    val lanes: List<String> = emptyList(),
    val sessionCount: Int = 0,
    val previewSessions: List<HermesProjectSession> = emptyList(),
    val isAuto: Boolean = isAutoProjectId(id),
    val description: String? = null,
    val folders: List<HermesProjectFolder>? = null,
    val archived: Boolean = false,
    val sessionIds: Set<String>? = null,
) {
    fun sessionDirectory(): String? {
        val paths = folders.orEmpty().filter { it.path != null }
        return paths.firstOrNull { it.isPrimary == true }?.path ?: paths.firstOrNull()?.path
    }

    fun withRecord(record: HermesProjectGroup): HermesProjectGroup = copy(
        name = record.name,
        description = record.description,
        folders = record.folders,
        archived = record.archived,
    )
}

data class HermesProjectsTree(
    val projects: List<HermesProjectGroup> = emptyList(),
    val activeId: String? = null,
    val scopedSessionIds: Set<String> = emptySet(),
    val fetchedAtEpochMillis: Long = 0L,
    val archivedProjects: List<HermesProjectGroup> = emptyList(),
    val checkedProjectRecords: Boolean = false,
)

data class HermesProjectsFetchResult(
    val tree: HermesProjectsTree?,
    val fromCache: Boolean,
    val isStale: Boolean,
    val unsupported: Boolean = false,
    val errorMessage: String? = null,
)

data class HermesProjectSessionsFetchResult(
    val sessions: List<HermesProjectSession>,
    val fromCache: Boolean,
    val isStale: Boolean,
    val errorMessage: String? = null,
    val project: HermesProjectGroup? = null,
)

sealed class HermesProjectChange(
    val projectId: String?,
    val affectsGrouping: Boolean = false,
) {
    data class Create(
        val name: String,
        val primaryPath: String?,
        val description: String?,
        val use: Boolean,
    ) : HermesProjectChange(null, affectsGrouping = primaryPath != null)

    data class Update(val id: String, val name: String? = null, val description: String? = null) :
        HermesProjectChange(id)

    data class SetActive(val id: String, val clear: Boolean) : HermesProjectChange(id)
    data class Archive(val id: String, val restore: Boolean = false) : HermesProjectChange(id, affectsGrouping = true)
    data class Delete(val id: String) : HermesProjectChange(id, affectsGrouping = true)

    sealed class FolderChange(id: String) : HermesProjectChange(id, affectsGrouping = true) {
        data class Add(val id: String, val path: String, val label: String?) : FolderChange(id)
        data class Remove(val id: String, val path: String) : FolderChange(id)
        data class SetPrimary(val id: String, val path: String) : FolderChange(id)
    }
}

data class HermesProjectChangeResult(
    val tree: HermesProjectsTree? = null,
    val errorMessage: String? = null,
)

internal data class HermesProjectRecords(
    val projects: List<HermesProjectGroup>,
    val activeId: String?,
)

private fun HermesProjectsTree.withRecords(records: HermesProjectRecords): HermesProjectsTree {
    val treeProjects = projects.associateBy { it.id }
    val visible = records.projects.filterNot { it.archived }.map { record ->
        treeProjects[record.id]?.withRecord(record) ?: record
    } + projects.filter { it.isAuto }
    val visibleIds = visible.mapTo(HashSet()) { it.id }
    val removed = projects.filterNot { it.id in visibleIds }
    val scopedIds = when {
        removed.isEmpty() -> scopedSessionIds
        removed.all { it.sessionIds != null } -> scopedSessionIds - removed.flatMap { it.sessionIds.orEmpty() }.toSet()
        // The persistent cache has no per-project membership. Keep unclassified sessions visible in Recents.
        else -> scopedSessionIds.intersect(visible.flatMap { project -> project.previewSessions.map { it.id } }.toSet())
    }
    return copy(
        projects = visible,
        activeId = records.activeId?.takeIf { it in visibleIds },
        scopedSessionIds = scopedIds,
        archivedProjects = records.projects.filter { it.archived },
        checkedProjectRecords = true,
    )
}

fun HermesProjectsTree.toCache(): HermesProjectsTreeCache = HermesProjectsTreeCache(
    projects = projects.map { project ->
        HermesProjectCacheItem(
            id = project.id,
            name = project.name,
            repos = project.repos,
            lanes = project.lanes,
            sessionCount = project.sessionCount,
            previewSessions = project.previewSessions.map { session ->
                HermesProjectSessionCache(
                    id = session.id,
                    title = session.title,
                    preview = session.preview,
                    startedAt = session.startedAt,
                    lastActive = session.lastActive,
                    messageCount = session.messageCount,
                    source = session.source,
                    pinned = session.pinned,
                )
            },
        )
    },
    activeId = activeId,
    scopedSessionIds = scopedSessionIds.toList(),
    fetchedAtEpochMillis = fetchedAtEpochMillis,
)

fun HermesProjectsTreeCache.toDomain(): HermesProjectsTree {
    val domainProjects = projects.mapNotNull { item ->
        val id = item.id.trim()
        if (id.isEmpty() || id == NO_PROJECT_BUCKET_ID) return@mapNotNull null
        HermesProjectGroup(
            id = id,
            name = item.name.trim().ifEmpty { id },
            repos = item.repos,
            lanes = item.lanes,
            sessionCount = item.sessionCount.coerceAtLeast(0),
            previewSessions = item.previewSessions.mapNotNull { session ->
                val sessionId = session.id.trim()
                if (sessionId.isEmpty()) return@mapNotNull null
                HermesProjectSession(
                    id = sessionId,
                    title = session.title,
                    preview = session.preview,
                    startedAt = session.startedAt,
                    lastActive = session.lastActive,
                    messageCount = session.messageCount,
                    source = session.source,
                    pinned = session.pinned,
                )
            }.distinctBy { it.id },
        )
    }.distinctBy { it.id }
    val validProjectIds = domainProjects.mapTo(HashSet(domainProjects.size)) { it.id }
    val safeActiveId = activeId?.trim()?.takeIf { it.isNotEmpty() && it != NO_PROJECT_BUCKET_ID && it in validProjectIds }
    val safeScopedIds = if (domainProjects.isEmpty()) {
        emptySet()
    } else {
        scopedSessionIds.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toSet()
    }
    return HermesProjectsTree(
        projects = domainProjects,
        activeId = safeActiveId,
        scopedSessionIds = safeScopedIds,
        fetchedAtEpochMillis = fetchedAtEpochMillis,
    )
}

/**
 * Hermes 项目分组读同步与两级缓存（内存 + DataStore）：
 * - 分组事实的唯一权威在 Hermes 网关（`projects.tree` 与 `projects.project_sessions`），
 *   客户端仅做展示与缓存，不在本地另建会与服务端冲突的分组；
 * - 60 秒内复用内存/DataStore 缓存，避免每次切会话或频繁展开抽屉重复拉取；
 * - 网关不可达时保留缓存并标记 `isStale = true`，供 UI 标注可能是旧数据；
 * - 项目写操作以 RPC 回执更新已加载的项目，项目树同步负责刷新会话分组。
 */
class HermesProjectsStore(
    private val context: Application,
    private val settingsStore: SettingsStore,
    private val httpClient: OkHttpClient,
    private val ttlMs: Long = HERMES_PROJECTS_CACHE_TTL_MS,
) {
    private data class CachedProjectSessions(
        val sessions: List<HermesProjectSession>,
        val fetchedAtEpochMillis: Long,
    )

    private val treeMemoryCache = ConcurrentHashMap<String, HermesProjectsTree>()
    private val projectSessionsMemoryCache = ConcurrentHashMap<String, CachedProjectSessions>()
    private val treeRefreshLocks = ConcurrentHashMap<String, Mutex>()

    fun cacheKeyFor(provider: ProviderSetting.Hermes, profileName: String? = null): String =
        "${provider.id}|${provider.baseUrl.trimEnd('/')}|${hermesProfileKey(profileName)}|$CACHE_KEY_VERSION"

    private fun legacyCacheKeyFor(provider: ProviderSetting.Hermes): String =
        "${provider.id}|${provider.baseUrl.trimEnd('/')}"

    /** 读取已有缓存（先内存后 DataStore），不触发网络请求。 */
    suspend fun loadCachedTree(
        provider: ProviderSetting.Hermes,
        profileName: String? = null,
    ): HermesProjectsTree? {
        val key = cacheKeyFor(provider, profileName)
        treeMemoryCache[key]?.let { return it }
        val persisted = try {
            settingsStore.hermesProjectsCacheFlow.first()[key]
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not read Hermes project cache", e)
            null
        } ?: return null
        val tree = persisted.toDomain()
        return treeMemoryCache.putIfAbsent(key, tree) ?: tree
    }

    /**
     * 拉取或复用缓存的 `projects.tree`。
     * 在 [ttlMs] 窗口内且 `force = false` 时直接复用缓存，不发 RPC；
     * 拿到服务端新数据后整份覆盖内存与持久化缓存，并清理对应单项目会话缓存，绝不做本地合并。
     */
    suspend fun fetchOrRefreshTree(
        provider: ProviderSetting.Hermes,
        profileName: String? = null,
        force: Boolean = false,
        previewLimit: Int = DEFAULT_PREVIEW_LIMIT,
        sessionLimit: Int = DEFAULT_SESSION_LIMIT,
    ): HermesProjectsFetchResult {
        val key = cacheKeyFor(provider, profileName)
        if (!force) {
            val memCached = treeMemoryCache[key]
            if (memCached?.checkedProjectRecords == true && isWithinTtl(memCached.fetchedAtEpochMillis)) {
                return HermesProjectsFetchResult(
                    tree = memCached,
                    fromCache = true,
                    isStale = false,
                )
            }
        }

        val mutex = treeRefreshLocks.computeIfAbsent(key) { Mutex() }
        return mutex.withLock {
            val cached = loadCachedTree(provider, profileName)
            if (!force && cached?.checkedProjectRecords == true && isWithinTtl(cached.fetchedAtEpochMillis)) {
                return@withLock HermesProjectsFetchResult(
                    tree = cached,
                    fromCache = true,
                    isStale = false,
                )
            }
            try {
                val fresh = HermesProjectsRpc(context, provider, httpClient).use { rpc ->
                    val overview = rpc.fetchTree(
                        profile = profileName,
                        previewLimit = previewLimit,
                        sessionLimit = sessionLimit,
                    )
                    try {
                        overview.withRecords(rpc.listProjects(profileName))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not load Hermes project records", e)
                        val cachedProjects = cached?.projects.orEmpty().associateBy { it.id }
                        overview.copy(
                            projects = overview.projects.map { project ->
                                cachedProjects[project.id]?.let { record ->
                                    project.copy(description = record.description, folders = record.folders)
                                } ?: project
                            },
                            archivedProjects = cached?.archivedProjects.orEmpty(),
                            checkedProjectRecords = true,
                        )
                    }
                }
                treeMemoryCache[key] = fresh
                evictProjectSessionsForKey(key)
                settingsStore.updateHermesProjectsCache(key, fresh.toCache())
                // 清理旧版未带 profile/版本号的缓存键，避免残留含兜底桶 scopedSessionIds 的脏缓存
                try {
                    settingsStore.updateHermesProjectsCache(legacyCacheKeyFor(provider), null)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // best-effort cleanup
                }
                HermesProjectsFetchResult(
                    tree = fresh,
                    fromCache = false,
                    isStale = false,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: HermesRpcException) {
                if (e.isMethodNotFound()) {
                    Log.i(TAG, "Hermes gateway does not expose projects.tree, skipping project groups")
                    treeMemoryCache.remove(key)
                    evictProjectSessionsForKey(key)
                    try {
                        settingsStore.updateHermesProjectsCache(key, null)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // best-effort cleanup
                    }
                    HermesProjectsFetchResult(
                        tree = null,
                        fromCache = false,
                        isStale = false,
                        unsupported = true,
                    )
                } else {
                    Log.w(TAG, "Hermes projects.tree RPC failed for ${provider.id}", e)
                    HermesProjectsFetchResult(
                        tree = cached,
                        fromCache = cached != null,
                        isStale = cached != null,
                        errorMessage = formatProjectError(e),
                    )
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Failed to refresh Hermes projects.tree for ${provider.id}", e)
                HermesProjectsFetchResult(
                    tree = cached,
                    fromCache = cached != null,
                    isStale = cached != null,
                    errorMessage = formatProjectError(e),
                )
            }
        }
    }

    /**
     * 拉取指定项目下的完整会话列表（`projects.project_sessions`），带 60 秒内存缓存；
     * 拿到服务端新数据后直接覆盖旧缓存；网关不可达时回退到最近缓存或 `projects.tree` 里的预览并标注 `isStale = true`。
     */
    suspend fun loadProjectSessions(
        provider: ProviderSetting.Hermes,
        projectId: String,
        profileName: String? = null,
        fallbackPreview: List<HermesProjectSession> = emptyList(),
        force: Boolean = false,
        includeProject: Boolean = false,
    ): HermesProjectSessionsFetchResult {
        val treeKey = cacheKeyFor(provider, profileName)
        val key = "$treeKey|$projectId"
        if (!force && !includeProject) {
            val cached = projectSessionsMemoryCache[key]
            if (cached != null && isWithinTtl(cached.fetchedAtEpochMillis)) {
                return HermesProjectSessionsFetchResult(
                    sessions = cached.sessions,
                    fromCache = true,
                    isStale = false,
                )
            }
        }

        val mutex = treeRefreshLocks.computeIfAbsent(treeKey) { Mutex() }
        return mutex.withLock {
            val cached = projectSessionsMemoryCache[key]
            if (!force && !includeProject && cached != null && isWithinTtl(cached.fetchedAtEpochMillis)) {
                return@withLock HermesProjectSessionsFetchResult(
                    sessions = cached.sessions,
                    fromCache = true,
                    isStale = false,
                )
            }
            try {
                val (sessions, record) = HermesProjectsRpc(context, provider, httpClient).use { rpc ->
                    val sessions = rpc.fetchProjectSessions(projectId = projectId, profile = profileName)
                    val record = if (includeProject) {
                        try {
                            rpc.getProject(projectId, profileName)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Could not load Hermes project record for $projectId", e)
                            null
                        }
                    } else {
                        null
                    }
                    sessions to record
                }
                projectSessionsMemoryCache[key] = CachedProjectSessions(
                    sessions = sessions,
                    fetchedAtEpochMillis = System.currentTimeMillis(),
                )
                HermesProjectSessionsFetchResult(
                    sessions = sessions,
                    fromCache = false,
                    isStale = false,
                    project = record,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Failed to load Hermes project_sessions for $projectId", e)
                val fallback = cached?.sessions ?: fallbackPreview
                HermesProjectSessionsFetchResult(
                    sessions = fallback,
                    fromCache = cached != null || fallbackPreview.isNotEmpty(),
                    isStale = cached != null || fallbackPreview.isNotEmpty(),
                    errorMessage = formatProjectError(e),
                )
            }
        }
    }

    suspend fun changeProject(
        provider: ProviderSetting.Hermes,
        profileName: String?,
        change: HermesProjectChange,
    ): HermesProjectChangeResult {
        val key = cacheKeyFor(provider, profileName)
        return treeRefreshLocks.computeIfAbsent(key) { Mutex() }.withLock {
            val cached = loadCachedTree(provider, profileName) ?: HermesProjectsTree()
            val updated = try {
                HermesProjectsRpc(context, provider, httpClient).use { rpc ->
                    rpc.changeProject(cached, change, profileName)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Hermes project write failed for ${provider.id}", e)
                return@withLock HermesProjectChangeResult(
                    errorMessage = formatProjectError(e, pathInput = change is HermesProjectChange.FolderChange),
                )
            }

            treeMemoryCache[key] = updated
            if (change.affectsGrouping) evictProjectSessionsForKey(key)
            withContext(NonCancellable) {
                try {
                    settingsStore.updateHermesProjectsCache(key, updated.toCache())
                } catch (e: Exception) {
                    Log.w(TAG, "Could not persist the updated Hermes project cache", e)
                }
            }
            HermesProjectChangeResult(tree = updated)
        }
    }

    fun getCachedProjectSessions(
        provider: ProviderSetting.Hermes,
        projectId: String,
        profileName: String? = null,
    ): List<HermesProjectSession>? =
        projectSessionsMemoryCache["${cacheKeyFor(provider, profileName)}|$projectId"]?.sessions

    fun invalidateMemoryCache() {
        treeMemoryCache.clear()
        projectSessionsMemoryCache.clear()
    }

    private fun evictProjectSessionsForKey(treeCacheKey: String) {
        val prefix = "$treeCacheKey|"
        projectSessionsMemoryCache.keys.removeAll { it.startsWith(prefix) }
    }

    private fun isWithinTtl(fetchedAtEpochMillis: Long): Boolean {
        if (fetchedAtEpochMillis <= 0L) return false
        val age = System.currentTimeMillis() - fetchedAtEpochMillis
        return age in 0 until ttlMs
    }

    private fun HermesRpcException.isMethodNotFound(): Boolean =
        code == -32601L || message.orEmpty().let {
            it.contains("unknown method", ignoreCase = true) ||
                it.contains("method not found", ignoreCase = true) ||
                "-32601" in it
        }

    private fun formatProjectError(error: Throwable, pathInput: Boolean = false): String {
        val rpc = error as? HermesRpcException
        return when {
            rpc?.code == 5062L -> context.getString(R.string.chat_page_hermes_project_not_found)
            rpc?.code == 5063L -> if (pathInput) {
                context.getString(R.string.chat_page_hermes_project_invalid_path)
            } else {
                val detail = rpc.message?.trim()?.takeIf { it.isNotEmpty() }
                if (detail == null) {
                    context.getString(R.string.chat_page_hermes_project_invalid_input)
                } else {
                    context.getString(R.string.chat_page_hermes_project_invalid_detail, detail)
                }
            }
            rpc?.code == 5061L -> {
                val detail = rpc.message?.trim()?.takeIf { it.isNotEmpty() }
                if (detail == null) {
                    context.getString(R.string.chat_page_hermes_project_operation_failed)
                } else {
                    context.getString(R.string.chat_page_hermes_project_failure_detail, detail)
                }
            }
            rpc?.isMethodNotFound() == true -> context.getString(R.string.chat_page_hermes_project_operation_unsupported)
            else -> context.getString(R.string.chat_page_hermes_project_operation_failed)
        }
    }
}

/**
 * 轻量 JSON-RPC 客户端，复用 Hermes `/api/auth/ws-ticket` + `/api/ws` 认证握手，
 * 调用项目树、项目记录与会话列表 RPC。
 */
internal class HermesProjectsRpc(
    context: Application,
    private val provider: ProviderSetting.Hermes,
    private val client: OkHttpClient,
) : AutoCloseable {
    private val credentials = HermesCredentialStore.forContext(context)
    private val baseUrl = provider.baseUrl.trimEnd('/')
    private val callMutex = Mutex()
    private lateinit var token: String
    private lateinit var socket: WebSocket
    private val ready = CompletableDeferred<Unit>()
    private var nextId = 0L
    @Volatile
    private var pending: Pair<Long, CompletableDeferred<JsonObject>>? = null

    suspend fun fetchTree(
        profile: String? = null,
        previewLimit: Int = DEFAULT_PREVIEW_LIMIT,
        sessionLimit: Int = DEFAULT_SESSION_LIMIT,
    ): HermesProjectsTree {
        val result = call(
            method = "projects.tree",
            params = buildJsonObject {
                profile?.trim()?.takeIf { it.isNotEmpty() }?.let { put("profile", it) }
                put("preview_limit", previewLimit)
                put("session_limit", sessionLimit)
            },
        )
        return parseProjectsTree(result, fetchedAtEpochMillis = System.currentTimeMillis())
    }

    suspend fun fetchProjectSessions(
        projectId: String,
        profile: String? = null,
        sessionLimit: Int = DEFAULT_PROJECT_SESSIONS_LIMIT,
    ): List<HermesProjectSession> {
        val result = call(
            method = "projects.project_sessions",
            params = buildJsonObject {
                put("project_id", projectId)
                profile?.trim()?.takeIf { it.isNotEmpty() }?.let { put("profile", it) }
                put("session_limit", sessionLimit)
            },
        )
        return parseProjectSessions(result)
    }

    private fun projectParams(profile: String?, fields: JsonObjectBuilder.() -> Unit = {}) =
        buildJsonObject {
            profile?.trim()?.takeIf { it.isNotEmpty() }?.let { put("profile", it) }
            fields()
        }

    suspend fun createSession(cwd: String, profile: String?): HermesSessionSummary {
        val requestId = "project-chat:${java.util.UUID.randomUUID()}"
        suspend fun create(key: String) = call("session.create", projectParams(profile) {
            put("source", "gui")
            put(key, requestId)
            put("cwd", cwd)
            put("cwd_explicit", true)
        })
        val result = try {
            create("request_id")
        } catch (e: HermesRpcException) {
            if (e.code != 4000L || "request_id" !in e.message.orEmpty()) throw e
            create("idempotency_key")
        }
        val id = result.text("stored_session_id") ?: result.text("session_key") ?: result.text("session_id")
            ?: throw IOException("Missing created session ID")
        return HermesSessionSummary(id, result.text("title").orEmpty(), "", 0.0, 0)
    }

    suspend fun findStoredSession(id: String, profile: String?): HermesProjectSession? {
        var cursor: String? = null
        do {
            val result = call("session.list", projectParams(profile) {
                put("scope", "stored")
                put("picker", true)
                put("query", id)
                cursor?.let { put("cursor", it) }
            })
            val rows = result["sessions"] as? JsonArray ?: throw IOException("Missing stored session list")
            rows.filterIsInstance<JsonObject>().firstNotNullOfOrNull { row ->
                parseProjectSession(row)?.takeIf { it.id == id }
            }?.let { return it }
            val next = result.text("next_cursor")?.takeIf { it.isNotBlank() }
            if (next == cursor) return null
            cursor = next
        } while (cursor != null)
        return null
    }

    suspend fun listProjects(profile: String?): HermesProjectRecords =
        parseRecords(call("projects.list", projectParams(profile)))

    suspend fun getProject(id: String, profile: String?): HermesProjectGroup =
        parseRecord(call("projects.get", projectParams(profile) { put("id", id) }))

    suspend fun changeProject(
        tree: HermesProjectsTree,
        change: HermesProjectChange,
        profile: String?,
    ): HermesProjectsTree {
        val response = when (change) {
            is HermesProjectChange.Create -> call("projects.create", projectParams(profile) {
                put("name", change.name)
                change.primaryPath?.let { put("primary_path", it) }
                change.description?.let { put("description", it) }
                put("use", change.use)
            })
            is HermesProjectChange.Update -> call("projects.update", projectParams(profile) {
                put("id", change.id)
                change.name?.let { put("name", it) }
                change.description?.let { put("description", it) }
            })
            is HermesProjectChange.SetActive -> call("projects.set_active", projectParams(profile) {
                if (!change.clear) put("id", change.id)
            })
            is HermesProjectChange.Archive -> call("projects.archive", projectParams(profile) {
                put("id", change.id)
                if (change.restore) put("restore", true)
            })
            is HermesProjectChange.Delete -> call("projects.delete", projectParams(profile) {
                put("id", change.id)
            })
            is HermesProjectChange.FolderChange.Add -> call("projects.add_folder", projectParams(profile) {
                put("id", change.id)
                put("path", change.path)
                change.label?.let { put("label", it) }
            })
            is HermesProjectChange.FolderChange.Remove -> call("projects.remove_folder", projectParams(profile) {
                put("id", change.id)
                put("path", change.path)
            })
            is HermesProjectChange.FolderChange.SetPrimary -> call("projects.set_primary", projectParams(profile) {
                put("id", change.id)
                put("path", change.path)
            })
        }
        return when (change) {
            is HermesProjectChange.Archive, is HermesProjectChange.Delete -> tree.withRecords(parseRecords(response))
            is HermesProjectChange.SetActive -> tree.copy(activeId = parseActiveId(response))
            else -> {
                val record = parseRecord(response)
                val existing = tree.projects.firstOrNull { it.id == record.id }
                val updated = existing?.withRecord(record) ?: record
                tree.copy(
                    projects = if (existing == null) tree.projects + updated else tree.projects.map {
                        if (it.id == record.id) updated else it
                    },
                    activeId = if (change is HermesProjectChange.Create && change.use) record.id else tree.activeId,
                )
            }
        }
    }

    private suspend fun call(method: String, params: JsonObject): JsonObject = callMutex.withLock {
        if (!::socket.isInitialized) connect()
        val id = ++nextId
        val reply = CompletableDeferred<JsonObject>()
        pending = id to reply
        try {
            val sent = socket.send(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("method", method)
                    put("params", params)
                }.toString(),
            )
            if (!sent) throw IOException("发送 Hermes RPC 失败：$method")
            val frame = withTimeoutOrNull(RPC_TIMEOUT_MS) { reply.await() }
                ?: throw IOException("Hermes RPC 超时：$method")
            val error = frame["error"] as? JsonObject
            if (error != null) {
                throw HermesRpcException(
                    (error["code"] as? JsonPrimitive)?.longOrNull,
                    error.text("message") ?: "Hermes RPC 失败：$method",
                    error["data"] as? JsonObject,
                )
            }
            frame["result"] as? JsonObject ?: throw IOException("Hermes RPC 响应缺少 result：$method")
        } finally {
            pending = null
        }
    }

    private suspend fun connect() {
        token = HermesAuthClient.resolveSessionToken(credentials, provider, client).orEmpty()
        val ticket = post("/api/auth/ws-ticket", buildJsonObject {}).text("ticket")
            ?: throw IOException("Hermes 未返回 WebSocket 票据")
        val request = Request.Builder()
            .url("$baseUrl/api/ws")
            .header("Sec-WebSocket-Protocol", "hermes-gateway-v1, hermes-gateway-ticket.$ticket")
            .build()
        val socketClient = client.newBuilder().apply {
            // 避免短生命周期 WS 票据落进日志拦截器
            interceptors().removeAll { it is HttpLoggingInterceptor }
            networkInterceptors().removeAll { it is RequestLoggingInterceptor }
        }.build()
        socket = socketClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val frame = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
                    if (frame.text("method") == "event" &&
                        (frame["params"] as? JsonObject)?.text("type") == "gateway.ready"
                    ) {
                        ready.complete(Unit)
                    }
                    val id = (frame["id"] as? JsonPrimitive)?.longOrNull
                    pending?.takeIf { it.first == id }?.second?.complete(frame)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    fail(IOException("Hermes WebSocket 已关闭：$code"))
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    fail(IOException("Hermes WebSocket 已关闭：$code"))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail(t)

                private fun fail(error: Throwable) {
                    ready.completeExceptionally(error)
                    pending?.second?.completeExceptionally(error)
                }
            },
        )
        withTimeoutOrNull(RPC_TIMEOUT_MS) { ready.await() }
            ?: throw IOException("Hermes WebSocket 握手超时")
    }

    private suspend fun post(path: String, body: JsonObject): JsonObject {
        suspend fun send(): Response {
            val request = Request.Builder()
                .url(baseUrl + path)
                .apply {
                    if (token.isNotBlank()) header("Authorization", "Bearer $token")
                }
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val call = client.newCall(request)
            call.timeout().timeout(30, TimeUnit.SECONDS)
            return call.await()
        }
        var response = send()
        if (response.code == 401) {
            response.close()
            token = HermesAuthClient.resolveSessionToken(credentials, provider, client, token)
                ?: throw IOException("Hermes 凭据被拒绝")
            response = send()
        }
        return response.use {
            withContext(Dispatchers.IO) {
                if (!it.isSuccessful) throw IOException("Hermes $path 返回 HTTP ${it.code}")
                Json.parseToJsonElement(it.body.string()) as? JsonObject
                    ?: throw IOException("Hermes $path 返回了无效 JSON")
            }
        }
    }

    override fun close() {
        if (::socket.isInitialized) socket.close(1000, null)
    }

    companion object {
        internal fun parseProjectsTree(
            result: JsonObject,
            fetchedAtEpochMillis: Long,
        ): HermesProjectsTree {
            val rawProjects = (result["projects"] as? JsonArray).orEmpty()
            val realProjects = ArrayList<HermesProjectGroup>()
            val seenProjectIds = HashSet<String>()
            val realProjectSessionIds = LinkedHashSet<String>()
            val noProjectSessionIds = LinkedHashSet<String>()

            for (element in rawProjects) {
                val row = element as? JsonObject ?: continue
                val id = row.text("id")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val isNoProjectBucket = id == NO_PROJECT_BUCKET_ID ||
                    row.bool("isNoProject") == true ||
                    row.bool("is_no_project") == true

                val previews = extractPreviewSessions(row)
                val nodeSessionIds = collectProjectSessionIds(row, previews)

                // 服务端的 __no_project__（isNoProject = true，label = Home）是「未归入任何项目」的兜底桶，
                // 不作为项目分组渲染，且其成员会话必须留在近期列表里、绝不能被 scopedSessionIds 排除。
                if (isNoProjectBucket) {
                    noProjectSessionIds.addAll(nodeSessionIds)
                    continue
                }

                if (!seenProjectIds.add(id)) {
                    realProjectSessionIds.addAll(nodeSessionIds)
                    continue
                }

                val name = row.text("label")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: row.text("name")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: id
                val reposArray = row["repos"] as? JsonArray
                val repos = reposArray?.mapNotNull(::extractElementLabel).orEmpty()
                val lanes = buildList {
                    (row["lanes"] as? JsonArray)?.mapNotNullTo(this, ::extractElementLabel)
                    reposArray?.filterIsInstance<JsonObject>()?.forEach { repoObj ->
                        (repoObj["groups"] as? JsonArray)?.mapNotNullTo(this, ::extractElementLabel)
                    }
                }.distinct()
                val sessionCount = (row["sessionCount"] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0)
                    ?: (row["session_count"] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0)
                    ?: maxOf(nodeSessionIds.size, previews.size)

                realProjectSessionIds.addAll(nodeSessionIds)
                realProjects.add(
                    HermesProjectGroup(
                        id = id,
                        name = name,
                        repos = repos,
                        lanes = lanes,
                        sessionCount = sessionCount,
                        previewSessions = previews,
                        isAuto = row.bool("isAuto") ?: isAutoProjectId(id),
                        folders = row.text("path")?.takeIf { row.bool("isAuto") == true }?.let {
                            listOf(HermesProjectFolder(path = it, label = null, isPrimary = true))
                        },
                        sessionIds = nodeSessionIds,
                    ),
                )
            }

            val rawActiveId = (result.text("active_id") ?: result.text("activeId"))
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it != NO_PROJECT_BUCKET_ID }
            val activeId = rawActiveId?.takeIf { it in seenProjectIds }

            // 服务端 projects.tree 的顶层 scoped_session_ids 会把 __no_project__ 兜底桶的会话也算进去；
            // 只按「真实项目认领的 sessionIds / 预览会话」计算排除集并剔除兜底桶成员，绝不全量信任 scoped_session_ids。
            val scopedSessionIds = if (realProjects.isEmpty()) {
                emptySet()
            } else {
                realProjectSessionIds.filterTo(LinkedHashSet()) { it !in noProjectSessionIds }
            }

            return HermesProjectsTree(
                projects = realProjects,
                activeId = activeId,
                scopedSessionIds = scopedSessionIds,
                fetchedAtEpochMillis = fetchedAtEpochMillis,
            )
        }

        internal fun parseProjectSessions(result: JsonObject): List<HermesProjectSession> {
            val project = result["project"] as? JsonObject
            if (project != null) {
                val hydrated = extractHydratedRepoSessions(project)
                val rows = hydrated.ifEmpty { extractPreviewSessions(project) }
                return rows
                    .distinctBy { it.id }
                    .sortedByDescending { maxOf(it.lastActive, it.startedAt) }
            }
            if ("project" in result) {
                return emptyList()
            }
            val flatRows = (result["sessions"] as? JsonArray)
                ?: (result["items"] as? JsonArray)
                ?: return emptyList()
            return flatRows.filterIsInstance<JsonObject>()
                .mapNotNull(::parseProjectSession)
                .distinctBy { it.id }
                .sortedByDescending { maxOf(it.lastActive, it.startedAt) }
        }

        private fun parseActiveId(result: JsonObject): String? {
            if ("active_id" !in result) throw IOException("Missing projects active_id")
            return result.text("active_id")?.trim()?.takeIf { it.isNotEmpty() }
        }

        private fun parseRecords(result: JsonObject): HermesProjectRecords {
            val projects = result["projects"] as? JsonArray ?: throw IOException("Missing projects list")
            return HermesProjectRecords(
                projects = projects.mapNotNull { (it as? JsonObject)?.let(::parseProjectRecord) }.distinctBy { it.id },
                activeId = parseActiveId(result),
            )
        }

        private fun parseRecord(result: JsonObject): HermesProjectGroup =
            (result["project"] as? JsonObject)?.let(::parseProjectRecord)
                ?: throw IOException("Missing project record")

        private fun parseProjectRecord(row: JsonObject): HermesProjectGroup? {
            val id = row.text("id")?.trim()?.takeIf { it.isNotEmpty() && it != NO_PROJECT_BUCKET_ID } ?: return null
            val primaryPath = row.text("primary_path")?.takeIf { it.isNotBlank() }
            val folders = (row["folders"] as? JsonArray)?.map { element ->
                val folder = element as? JsonObject
                val path = folder?.text("path")?.takeIf { it.isNotBlank() }
                HermesProjectFolder(
                    path = path,
                    label = folder?.text("label")?.takeIf { it.isNotBlank() },
                    isPrimary = if (primaryPath != null) path == primaryPath else folder?.bool("is_primary"),
                )
            }
            return HermesProjectGroup(
                id = id,
                name = row.text("name")?.trim()?.takeIf { it.isNotEmpty() } ?: id,
                isAuto = false,
                description = row.text("description"),
                folders = folders,
                archived = row.bool("archived") == true,
            )
        }

        internal fun parseProjectSession(row: JsonObject): HermesProjectSession? {
            val summary = parseHermesSessionSummary(row) ?: run {
                val fallbackId = row.text("session_id")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                parseHermesSessionSummary(JsonObject(row + ("id" to JsonPrimitive(fallbackId))))
            } ?: return null
            return HermesProjectSession(
                id = summary.id,
                title = summary.title,
                preview = summary.preview,
                startedAt = summary.startedAt,
                lastActive = summary.effectiveUpdatedAt,
                messageCount = summary.messageCount,
                source = summary.source,
                pinned = summary.pinned,
            )
        }

        private fun extractPreviewSessions(row: JsonObject): List<HermesProjectSession> {
            val previewArray = (row["previewSessions"] as? JsonArray)
                ?: (row["preview_sessions"] as? JsonArray)
                ?: return emptyList()
            return previewArray
                .filterIsInstance<JsonObject>()
                .mapNotNull(::parseProjectSession)
                .distinctBy { it.id }
        }

        private fun extractHydratedRepoSessions(projectRow: JsonObject): List<HermesProjectSession> {
            val repos = projectRow["repos"] as? JsonArray ?: return emptyList()
            val sessions = ArrayList<HermesProjectSession>()
            for (repoElement in repos) {
                val repoObj = repoElement as? JsonObject ?: continue
                val groups = repoObj["groups"] as? JsonArray ?: continue
                for (groupElement in groups) {
                    val groupObj = groupElement as? JsonObject ?: continue
                    val laneSessions = groupObj["sessions"] as? JsonArray ?: continue
                    for (sessionElement in laneSessions) {
                        val sessionObj = sessionElement as? JsonObject ?: continue
                        parseProjectSession(sessionObj)?.let(sessions::add)
                    }
                }
            }
            return sessions
        }

        private fun collectProjectSessionIds(
            row: JsonObject,
            previews: List<HermesProjectSession>,
        ): Set<String> {
            val ids = LinkedHashSet<String>()
            val rawSessionIds = (row["sessionIds"] as? JsonArray)
                ?: (row["session_ids"] as? JsonArray)
            rawSessionIds?.forEach { element ->
                (element as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(ids::add)
            }
            previews.forEach { session ->
                if (session.id.isNotBlank()) ids.add(session.id)
            }
            extractHydratedRepoSessions(row).forEach { session ->
                if (session.id.isNotBlank()) ids.add(session.id)
            }
            return ids
        }

        private fun extractElementLabel(element: JsonElement): String? = when (element) {
            is JsonPrimitive -> element.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            is JsonObject -> {
                (element.text("label")
                    ?: element.text("name")
                    ?: element.text("path")
                    ?: element.text("id"))
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
            else -> null
        }
    }
}

private fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull
