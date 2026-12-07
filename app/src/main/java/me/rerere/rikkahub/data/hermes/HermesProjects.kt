package me.rerere.rikkahub.data.hermes

import android.app.Application
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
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

data class HermesProjectGroup(
    val id: String,
    val name: String,
    val repos: List<String> = emptyList(),
    val lanes: List<String> = emptyList(),
    val sessionCount: Int = 0,
    val previewSessions: List<HermesProjectSession> = emptyList(),
)

data class HermesProjectsTree(
    val projects: List<HermesProjectGroup> = emptyList(),
    val activeId: String? = null,
    val scopedSessionIds: Set<String> = emptySet(),
    val fetchedAtEpochMillis: Long = 0L,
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
)

data class HermesProjectCreateResult(
    val project: HermesProjectGroup? = null,
    val unsupported: Boolean = false,
    val errorMessage: String? = null,
) {
    val success: Boolean get() = project != null && errorMessage == null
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
 * - TODO: 写操作（`projects.create` / `projects.archive` / `projects.delete` / `projects.set_active`
 *   及会话归属变更）本轮未实现；后续实现时必须先调网关 RPC，成功后再强制刷新 `projects.tree`。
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
    private val projectSessionsLocks = ConcurrentHashMap<String, Mutex>()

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
        val persisted = runCatching {
            settingsStore.hermesProjectsCacheFlow.first()[key]
        }.getOrNull() ?: return null
        return persisted.toDomain().also { treeMemoryCache[key] = it }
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
            if (memCached != null && isWithinTtl(memCached.fetchedAtEpochMillis)) {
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
            if (!force && cached != null && isWithinTtl(cached.fetchedAtEpochMillis)) {
                return@withLock HermesProjectsFetchResult(
                    tree = cached,
                    fromCache = true,
                    isStale = false,
                )
            }
            try {
                val fresh = HermesProjectsRpc(context, provider, httpClient).use { rpc ->
                    rpc.fetchTree(
                        profile = profileName,
                        previewLimit = previewLimit,
                        sessionLimit = sessionLimit,
                    )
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
    ): HermesProjectSessionsFetchResult {
        val key = "${cacheKeyFor(provider, profileName)}|$projectId"
        if (!force) {
            val cached = projectSessionsMemoryCache[key]
            if (cached != null && isWithinTtl(cached.fetchedAtEpochMillis)) {
                return HermesProjectSessionsFetchResult(
                    sessions = cached.sessions,
                    fromCache = true,
                    isStale = false,
                )
            }
        }

        val mutex = projectSessionsLocks.computeIfAbsent(key) { Mutex() }
        return mutex.withLock {
            val cached = projectSessionsMemoryCache[key]
            if (!force && cached != null && isWithinTtl(cached.fetchedAtEpochMillis)) {
                return@withLock HermesProjectSessionsFetchResult(
                    sessions = cached.sessions,
                    fromCache = true,
                    isStale = false,
                )
            }
            try {
                val sessions = HermesProjectsRpc(context, provider, httpClient).use { rpc ->
                    rpc.fetchProjectSessions(projectId = projectId, profile = profileName)
                }
                projectSessionsMemoryCache[key] = CachedProjectSessions(
                    sessions = sessions,
                    fetchedAtEpochMillis = System.currentTimeMillis(),
                )
                HermesProjectSessionsFetchResult(
                    sessions = sessions,
                    fromCache = false,
                    isStale = false,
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

    suspend fun createProject(
        provider: ProviderSetting.Hermes,
        name: String,
        profileName: String? = null,
    ): HermesProjectCreateResult {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            return HermesProjectCreateResult(errorMessage = "项目名称不能为空")
        }
        return try {
            val created = HermesProjectsRpc(context, provider, httpClient).use { rpc ->
                rpc.createProject(name = trimmedName, profile = profileName)
            }
            val key = cacheKeyFor(provider, profileName)
            treeMemoryCache.remove(key)
            evictProjectSessionsForKey(key)
            HermesProjectCreateResult(project = created)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HermesRpcException) {
            if (e.isMethodNotFound()) {
                Log.i(TAG, "Hermes gateway does not expose projects.create")
                HermesProjectCreateResult(
                    unsupported = true,
                    errorMessage = "当前 Hermes 网关版本暂不支持新建项目",
                )
            } else {
                Log.w(TAG, "Hermes projects.create RPC failed for ${provider.id}", e)
                HermesProjectCreateResult(errorMessage = formatProjectError(e))
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to create Hermes project for ${provider.id}", e)
            HermesProjectCreateResult(errorMessage = formatProjectError(e))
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

    private fun formatProjectError(error: Throwable): String =
        error.message?.trim()?.takeIf { it.isNotEmpty() } ?: "Hermes 网关不可达"
}

/**
 * 轻量 JSON-RPC 客户端，复用 Hermes `/api/auth/ws-ticket` + `/api/ws` 认证握手，
 * 调用 `projects.tree` 与 `projects.project_sessions`。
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

    suspend fun createProject(
        name: String,
        profile: String? = null,
    ): HermesProjectGroup {
        val trimmedName = name.trim()
        require(trimmedName.isNotEmpty()) { "项目名称不能为空" }
        val result = call(
            method = "projects.create",
            params = buildJsonObject {
                put("name", trimmedName)
                profile?.trim()?.takeIf { it.isNotEmpty() }?.let { put("profile", it) }
            },
        )
        return parseCreatedProject(result, fallbackName = trimmedName)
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

        internal fun parseCreatedProject(
            result: JsonObject,
            fallbackName: String,
        ): HermesProjectGroup {
            val projectObj = result["project"] as? JsonObject
                ?: throw IOException("Hermes projects.create 响应缺少 project")
            val id = projectObj.text("id")?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IOException("Hermes projects.create 响应缺少 project.id")
            val name = projectObj.text("name")?.trim()?.takeIf { it.isNotEmpty() }
                ?: projectObj.text("label")?.trim()?.takeIf { it.isNotEmpty() }
                ?: fallbackName
            return HermesProjectGroup(
                id = id,
                name = name,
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
