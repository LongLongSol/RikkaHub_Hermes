package me.rerere.ai.provider.providers.hermes

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessagePart
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

/**
 * 自动化/内部会话来源集合（对齐 Hermes 服务端 `hermes_cli/sessions_cmd.py` 的 `_AUTOMATED_SOURCES`
 * 与 `web_routers/sessions.py` 的 `exclude_sources=cron` 及子代理过滤规则）。
 */
val HERMES_EXCLUDED_SESSION_SOURCES: Set<String> = setOf(
    "cron",
    "cronjob",
    "cron_job",
    "scheduled",
    "schedule",
    "timer",
    "webhook",
    "push",
    "kanban",
    "tool",
    "oneshot",
    "subagent",
)

private val HERMES_REST_EXCLUDE_SOURCES_PARAM =
    listOf("cron", "webhook", "push", "kanban", "tool", "oneshot").joinToString(",")

data class HermesSessionSummary(
    val id: String,
    val title: String,
    val preview: String,
    val startedAt: Double,
    val messageCount: Int,
    val lastActive: Double = startedAt,
    val source: String = "",
    val pinned: Boolean = false,
    val kind: String = "",
    val cronJobId: String? = null,
    val workspace: String? = null,
) {
    val effectiveUpdatedAt: Double
        get() = lastActive.takeIf { it.isFinite() && it > 0.0 } ?: startedAt
}

/**
 * 规范化 Hermes workspace / project 名称：
 * - 去除首尾空白；
 * - 若是路径形式（如 `/home/ants/work/testproject/`），取最后一级目录名；
 * - 空串、`.`、`..` 或 `default`（忽略大小写）视为无 workspace，返回 null（归到默认项目）。
 */
fun normalizeHermesWorkspaceName(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val withoutTrailingSlash = trimmed.trimEnd('/', '\\')
    if (withoutTrailingSlash.isEmpty()) return null
    val segment = withoutTrailingSlash.substringAfterLast('/').substringAfterLast('\\').trim()
    if (segment.isEmpty() || segment == "." || segment == "..") return null
    if (segment.equals("default", ignoreCase = true)) return null
    return segment
}

private fun extractWorkspaceFromElement(element: JsonElement?): String? = when (element) {
    is JsonPrimitive -> element.takeIf { it.isString }?.contentOrNull?.let(::normalizeHermesWorkspaceName)
    is JsonObject -> {
        val raw = element.string("name")
            ?: element.string("display_name")
            ?: element.string("label")
            ?: element.string("slug")
            ?: element.string("path")
            ?: element.string("cwd")
            ?: element.string("id")
        normalizeHermesWorkspaceName(raw)
    }
    else -> null
}

internal fun extractHermesWorkspaceName(row: JsonObject): String? {
    extractWorkspaceFromElement(row["workspace"])?.let { return it }
    normalizeHermesWorkspaceName(row.string("workspace_name"))?.let { return it }
    normalizeHermesWorkspaceName(row.string("project_name"))?.let { return it }
    extractWorkspaceFromElement(row["project"])?.let { return it }
    normalizeHermesWorkspaceName(row.string("workspace_path"))?.let { return it }
    normalizeHermesWorkspaceName(row.string("workspace_id"))?.let { return it }
    val metadata = row["metadata"] as? JsonObject
    if (metadata != null) {
        extractWorkspaceFromElement(metadata["workspace"])?.let { return it }
        normalizeHermesWorkspaceName(metadata.string("workspace_name"))?.let { return it }
        normalizeHermesWorkspaceName(metadata.string("project_name"))?.let { return it }
        extractWorkspaceFromElement(metadata["project"])?.let { return it }
        normalizeHermesWorkspaceName(metadata.string("workspace_path"))?.let { return it }
    }
    return null
}

/**
 * 判断该 Hermes 会话是否属于定时任务或自动化内部会话，应从聊天历史中过滤掉。
 */
fun isExcludedHermesSession(summary: HermesSessionSummary): Boolean {
    val source = summary.source.trim().lowercase()
    if (source in HERMES_EXCLUDED_SESSION_SOURCES || source.startsWith("cron")) return true
    val kind = summary.kind.trim().lowercase()
    if (kind in HERMES_EXCLUDED_SESSION_SOURCES || kind.startsWith("cron")) return true
    if (!summary.cronJobId.isNullOrBlank()) return true
    if (source.isEmpty()) {
        val idLower = summary.id.trim().lowercase()
        if (idLower.startsWith("cron_") || idLower.startsWith("cron:") || idLower.startsWith("cron-")) {
            return true
        }
    }
    return false
}

fun parseHermesSessionSummary(row: JsonObject): HermesSessionSummary? {
    val id = row.string("id") ?: return null
    val startedAt = (row["started_at"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
    val lastActive = (row["last_active"] as? JsonPrimitive)?.doubleOrNull
        ?: (row["updated_at"] as? JsonPrimitive)?.doubleOrNull
        ?: startedAt
    return HermesSessionSummary(
        id = id,
        title = row.string("title").orEmpty(),
        preview = (row.string("last_reply") ?: row.string("preview")).orEmpty(),
        startedAt = startedAt,
        messageCount = (row["message_count"] as? JsonPrimitive)?.intOrNull ?: 0,
        lastActive = lastActive,
        source = row.string("source").orEmpty(),
        pinned = (row["pinned"] as? JsonPrimitive)?.booleanOrNull == true,
        kind = row.string("kind") ?: row.string("type").orEmpty(),
        cronJobId = row.string("cron_job_id") ?: row.string("job_id"),
        workspace = extractHermesWorkspaceName(row),
    )
}

data class HermesMessagesPage(
    val sessionId: String,
    val rows: List<JsonObject>,
    val limit: Int,
    val offset: Int,
    val order: String,
    val returned: Int,
    val orderHonored: Boolean,
    val notFound: Boolean = false,
) {
    val hasMore: Boolean
        get() = !notFound && orderHonored && limit > 0 && returned >= limit
}

class HermesRestUnsupportedException(message: String) : IOException(message)

private class HermesSessionNotFoundException(message: String) : IOException(message)

private fun newRequestId(): String = java.util.UUID.randomUUID().toString().replace("-", "")

private class RestUnauthorizedException(val statusCode: Int) : IOException("HTTP $statusCode")

data class HermesOpenedSession(
    val id: String,
    val title: String,
)

/** Server session directory and chat gateways sharing one authenticated connection. */
class HermesSessions(
    context: Context,
    private val provider: ProviderSetting.Hermes,
    private val client: OkHttpClient = HermesGateway.httpClient,
) : Closeable {
    private val storage = HermesProvider.preferences(context)
    private val connKey = HermesProvider.connectionKey(provider)
    private val keyPrefix = "$connKey:server:"
    private val base = provider.baseUrl.trimEnd('/')
    private val restClient = HermesGateway.ticketClient(client)
    private val tokenResolver = HermesProvider.tokenResolver(context, provider, client)
    private val socket = HermesSessionSocket(
        base = base,
        token = provider.apiKey,
        client = client,
        tokenResolver = tokenResolver,
    )

    suspend fun profiles(): List<HermesProfileSummary> {
        val wire = socket.connect()
        return try {
            val result = wire.rpc("profiles.list", buildJsonObject {
                put("include_sessions", false)
            })
            parseHermesProfiles(result)
        } catch (e: HermesRpcException) {
            if (e.code == -32601L) emptyList() else throw e
        }
    }

    /**
     * 拉取服务端会话列表（自动过滤定时任务与内部自动化会话）。
     * 优先走 REST `GET /api/sessions?order=recent&exclude_sources=...`（SQL 层即过滤 cron 并返回 `last_active`），
     * 若旧版网关不支持该 REST 路由则自动回退到 WS `session.list` 并在客户端按同样规则过滤。
     */
    suspend fun list(profile: String? = null, limit: Int = 100): List<HermesSessionSummary> {
        val restList = try {
            listViaRest(profile = profile, limit = limit)
        } catch (_: HermesRestUnsupportedException) {
            null
        }
        val raw = restList ?: listViaWs(profile = profile)
        return raw.filterNot(::isExcludedHermesSession)
    }

    private suspend fun listViaRest(profile: String?, limit: Int): List<HermesSessionSummary> {
        val baseUrl = base.toHttpUrlOrNull() ?: throw IOException("无效的 Hermes 服务器地址")
        val url = baseUrl.newBuilder()
            .addPathSegments("api/sessions")
            .addQueryParameter("order", "recent")
            .addQueryParameter("limit", limit.coerceIn(1, 100).toString())
            .addQueryParameter("exclude_sources", HERMES_REST_EXCLUDE_SOURCES_PARAM)
            .apply {
                profile?.takeIf { it.isNotBlank() }?.let { addQueryParameter("profile", it) }
            }
            .build()
        val obj = restGetJson(url.toString())
        val rows = obj["sessions"] as? JsonArray
            ?: throw IOException("Hermes 响应缺少会话列表")
        return rows.filterIsInstance<JsonObject>().mapNotNull(::parseHermesSessionSummary)
    }

    private suspend fun listViaWs(profile: String?): List<HermesSessionSummary> {
        val wire = socket.connect()
        val rows = wire.rpc("session.list", buildJsonObject {
            if (wire.sessionAuthority) {
                put("scope", "stored")
                put("picker", true)
            }
            profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
        })["sessions"] as? JsonArray
            ?: throw IOException("Hermes 响应缺少会话列表")
        return rows.filterIsInstance<JsonObject>().mapNotNull(::parseHermesSessionSummary)
    }

    /**
     * 懒加载拉取单个会话的一页历史消息（倒序分页 `order=latest`，返回数组按时间正序排列）。
     * 若服务端不支持该接口则抛出 [HermesRestUnsupportedException]，调用方可回退到 WS 全量恢复后客户端分页。
     */
    suspend fun fetchMessagesPage(
        id: String,
        profile: String? = null,
        limit: Int = 30,
        offset: Int = 0,
    ): HermesMessagesPage {
        val baseUrl = base.toHttpUrlOrNull() ?: throw IOException("无效的 Hermes 服务器地址")
        val clampedLimit = limit.coerceIn(1, 500)
        val clampedOffset = offset.coerceAtLeast(0)
        val url = baseUrl.newBuilder()
            .addPathSegments("api/sessions")
            .addPathSegment(id)
            .addPathSegment("messages")
            .addQueryParameter("limit", clampedLimit.toString())
            .addQueryParameter("offset", clampedOffset.toString())
            .addQueryParameter("order", "latest")
            .addQueryParameter("include_compacted", "true")
            .apply {
                profile?.takeIf { it.isNotBlank() }?.let { addQueryParameter("profile", it) }
            }
            .build()
        val obj = try {
            restGetJson(url.toString())
        } catch (_: HermesSessionNotFoundException) {
            return HermesMessagesPage(
                sessionId = id,
                rows = emptyList(),
                limit = clampedLimit,
                offset = clampedOffset,
                order = "latest",
                returned = 0,
                orderHonored = false,
                notFound = true,
            )
        }
        return parseHermesMessagesPage(
            fallbackSessionId = id,
            requestedLimit = clampedLimit,
            requestedOffset = clampedOffset,
            payload = obj,
        )
    }

    /**
     * 读取服务端看板（`GET /api/plugins/kanban/board`，Hermes 的 kanban 是内置插件，路由前缀为 `/api/plugins/kanban/`）。
     * 旧版服务端没有这个插件路由时抛 [HermesRestUnsupportedException]，调用方据此显示占位。
     */
    suspend fun kanbanBoard(profile: String? = null): HermesKanbanBoard {
        val baseUrl = base.toHttpUrlOrNull() ?: throw IOException("无效的 Hermes 服务器地址")
        val url = baseUrl.newBuilder()
            .addPathSegments("api/plugins/kanban/board")
            .apply {
                profile?.takeIf { it.isNotBlank() }?.let { addQueryParameter("profile", it) }
            }
            .build()
        return parseHermesKanbanBoard(restGetJson(url.toString()))
    }

    private suspend fun restGetJson(url: String): JsonObject = withContext(Dispatchers.IO) {
        val firstToken = tokenResolver.invoke(null)?.takeIf { it.isNotBlank() } ?: provider.apiKey
        try {
            executeRestGetJson(url, firstToken)
        } catch (e: RestUnauthorizedException) {
            val refreshed = tokenResolver.invoke(firstToken)?.takeIf { it.isNotBlank() && it != firstToken }
                ?: throw HermesAuthException("Hermes 认证已失效，请重新登录（HTTP ${e.statusCode}）")
            try {
                executeRestGetJson(url, refreshed)
            } catch (retryError: RestUnauthorizedException) {
                throw HermesAuthException("Hermes 认证已失效，请重新登录（HTTP ${retryError.statusCode}）")
            }
        }
    }

    private fun executeRestGetJson(url: String, token: String): JsonObject {
        val request = Request.Builder()
            .url(url)
            .get()
            .apply {
                if (token.isNotBlank()) header("Authorization", "Bearer $token")
            }
            .build()
        try {
            restClient.newCall(request).execute().use { response ->
                val text = response.body.string()
                when (response.code) {
                    in 200..299 -> {
                        val parsed = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                            ?: throw IOException("Hermes 返回了无效的 JSON 响应")
                        HermesWireTrace.record {
                            put("kind", "http")
                            put("dir", "s->c")
                            put("method", "GET")
                            put("url", url)
                            put("status", response.code)
                            (parsed["sessions"] as? JsonArray)?.let { put("sessions_count", it.size) }
                            (parsed["messages"] as? JsonArray)?.let { put("messages_count", it.size) }
                            (parsed["pagination"] as? JsonObject)?.let { put("pagination", it) }
                            parsed.string("session_id")?.let { put("session_id", it) }
                        }
                        return parsed
                    }
                    401 -> {
                        HermesWireTrace.record {
                            put("kind", "http")
                            put("dir", "s->c")
                            put("method", "GET")
                            put("url", url)
                            put("status", 401)
                        }
                        throw RestUnauthorizedException(401)
                    }
                    403 -> {
                        HermesWireTrace.record {
                            put("kind", "http")
                            put("dir", "s->c")
                            put("method", "GET")
                            put("url", url)
                            put("status", 403)
                        }
                        throw HermesAuthException("没有权限访问 Hermes 服务器（HTTP 403）")
                    }
                    405, 501 -> {
                        HermesWireTrace.record {
                            put("kind", "http")
                            put("dir", "s->c")
                            put("method", "GET")
                            put("url", url)
                            put("status", response.code)
                        }
                        throw HermesRestUnsupportedException("服务端不支持 REST 接口（HTTP ${response.code}）")
                    }
                    404 -> {
                        HermesWireTrace.record {
                            put("kind", "http")
                            put("dir", "s->c")
                            put("method", "GET")
                            put("url", url)
                            put("status", 404)
                        }
                        val detail = runCatching {
                            (Json.parseToJsonElement(text) as? JsonObject)?.string("detail")
                        }.getOrNull()?.lowercase().orEmpty()
                        if ("session" in detail && "not found" in detail) {
                            throw HermesSessionNotFoundException("会话不存在：$detail")
                        }
                        throw HermesRestUnsupportedException("服务端未提供该 REST 接口（HTTP 404）")
                    }
                    else -> {
                        HermesWireTrace.record {
                            put("kind", "http")
                            put("dir", "s->c")
                            put("method", "GET")
                            put("url", url)
                            put("status", response.code)
                        }
                        val detail = runCatching {
                            val err = Json.parseToJsonElement(text) as? JsonObject
                            err?.string("detail") ?: err?.string("message")
                        }.getOrNull()
                        throw IOException(detail?.let { "请求 Hermes 失败（HTTP ${response.code}）：$it" }
                            ?: "请求 Hermes 失败：HTTP ${response.code}")
                    }
                }
            }
        } catch (e: IOException) {
            throw when (e) {
                is HermesAuthException,
                is HermesRestUnsupportedException,
                is HermesSessionNotFoundException,
                is RestUnauthorizedException,
                -> e
                is SocketTimeoutException -> IOException("连接 Hermes 网关超时，请检查服务器地址和网络", e)
                is UnknownHostException -> IOException("无法解析 Hermes 服务器域名，请检查服务器地址和网络", e)
                is ConnectException -> IOException("连接 Hermes 网关失败，请检查网络和代理设置", e)
                is SSLException -> IOException("HTTPS 证书校验失败，请检查服务器地址和证书配置", e)
                else -> e
            }
        }
    }

    suspend fun create(requestId: String, profile: String? = null): HermesSessionSummary {
        val wire = socket.connect()
        suspend fun createWithKey(key: String) = wire.rpc("session.create", buildJsonObject {
            put("source", "gui")
            put(key, requestId)
            profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
        })
        val primaryKey = if (wire.sessionAuthority) "request_id" else "idempotency_key"
        val fallbackKey = if (primaryKey == "request_id") "idempotency_key" else "request_id"
        val result = try {
            createWithKey(primaryKey)
        } catch (e: HermesRpcException) {
            if (e.code != 4000L || primaryKey !in e.message.orEmpty()) throw e
            createWithKey(fallbackKey)
        }
        val id = result.string("stored_session_id") ?: result.string("session_key") ?: result.string("session_id")
            ?: throw IOException("Hermes 响应缺少新会话 ID")
        return HermesSessionSummary(id, result.string("title").orEmpty(), "", 0.0, 0)
    }

    suspend fun rename(id: String, title: String, profile: String? = null): String {
        val wire = socket.connect()
        val runtimeId = wire.attachedRuntime(id) ?: wire.rpc("session.resume", buildJsonObject {
            put("session_id", id)
            put("omit_messages", true)
            put("defer_history", true)
            profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
        }).string("session_id") ?: throw IOException("Hermes 响应缺少运行时会话 ID")
        wire.rpc("session.activate", buildJsonObject {
            put("session_id", runtimeId)
            put("omit_messages", true)
        })
        return wire.rpc("session.title", buildJsonObject {
            put("session_id", runtimeId)
            put("title", title)
        }).string("title") ?: throw IOException("Hermes 响应缺少新标题")
    }

    /**
     * `session.mutate`：canonical 传输上唯一的会话变更入口（标题、分支、归档等）。
     * `expected_revision` / `expected_generation` 是乐观锁；冲突时服务端把新的栅栏值放在
     * `error.data.revision` / `error.data.execution_generation` 里，这里按官方契约重试一次。
     */
    suspend fun mutate(
        id: String,
        operation: String,
        payload: JsonObject = JsonObject(emptyMap()),
        profile: String? = null,
        requestId: String = newRequestId(),
        expectedRevision: Int = 0,
        expectedGeneration: Int? = null,
    ): JsonObject {
        val wire = socket.connect()
        fun frame(revision: Int, generation: Int?) = buildJsonObject {
            put("session_id", id)
            put("request_id", requestId)
            put("operation", operation)
            put("expected_revision", revision)
            generation?.let { put("expected_generation", it) }
            put("payload", payload)
            profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
        }
        return try {
            wire.rpc("session.mutate", frame(expectedRevision, expectedGeneration))
        } catch (e: HermesRpcException) {
            val reason = e.reason.orEmpty()
            if (reason != "revision_conflict" && reason != "stale_generation") throw e
            val revision = e.intField("revision") ?: throw e
            val generation = e.intField("execution_generation") ?: expectedGeneration
            wire.rpc("session.mutate", frame(revision, generation))
        }
    }

    /**
     * 读会话当前的乐观锁栅栏值（`revision`、`execution_generation`）。
     *
     * `session.mutate` 对 `rename` / `branch` 等操作强制要求这两个字段
     * （`persistence/sqlite/authority/_mutation.py`：缺任何一个直接 `invalid_params`），
     * 而网关不替客户端补。值只能从服务端拿：`session.resume` 回包把它们放在顶层
     * （有的版本嵌在 `handle` 里，两种都认）。
     *
     * 取不到时返回 null —— 调用方退回 0，让 [mutate] 的 `revision_conflict`/
     * `stale_generation` 重试从服务端把真值带回来再打一次。
     */
    private suspend fun fenceOf(
        wire: HermesSessionSocket.Wire,
        id: String,
        profile: String? = null,
    ): Pair<Int, Int?>? {
        val reply = runCatching {
            wire.rpc("session.resume", buildJsonObject {
                put("session_id", id)
                put("omit_messages", true)
                put("defer_history", true)
                profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
            })
        }.getOrNull() ?: return null
        return fenceValuesFrom(reply)
    }

    /**
     * 从 `parentId` 派生一个独立会话：服务端把**当前那一刻**的整条活跃转录复制进新会话，
     * 之后父子各写各的，互不影响 —— 这就是侧问要的「快照冻结」。返回新会话的存储 ID。
     *
     * 两条路，按这条连接实际挂了谁走（`gateway.ready.session_authority`）：
     * 1. 没挂 authority（App 的公网 `/api/ws`，即 legacy/tui 派发）：`session.branch_stored`
     *    （`tui_gateway/contracts/sessions.py`）。服务端自己读父会话转录并复制，客户端不过历史。
     *    —— 线上网关实测：这条连接上 `session.mutate` 回 `unknown method`，`branch_stored` 可用。
     * 2. 挂了 authority（本地 ticket / canonical 路由）：`session.mutate operation=branch`，
     *    要求 `expected_revision` / `expected_generation`；先 [fenceOf] 读，读不到用 0 猜，
     *    让服务端把真值随冲突回执带回来重打（[mutate] 里的重试）。
     *    —— 这条连接上 `branch_stored` 反向为 `unknown method`（`ws_legacy_fallback.py` 把
     *    `session.*` 排除在回退之外），所以不能当首选。
     *
     * 两条路的子会话标题都由服务端谱系命名，建完再按 [renameStored] 改成客户端要的名字；
     * 改名失败不影响分支本身（本地索引仍有标题），但不会再静默吞掉服务端的拒绝原因。
     */
    suspend fun branch(
        parentId: String,
        title: String,
        profile: String? = null,
    ): String {
        val wire = socket.connect()
        val childId = if (wire.sessionAuthority) {
            val fence = fenceOf(wire, parentId, profile)
            mutate(
                id = parentId,
                operation = "branch",
                payload = buildJsonObject { put("title", title) },
                profile = profile,
                expectedRevision = fence?.first ?: 0,
                expectedGeneration = fence?.second ?: 0,
            ).string("branched_session_id")
        } else {
            val reply = wire.rpc("session.branch_stored", buildJsonObject {
                put("parent_session_id", parentId)
                put("source", "gui")
                put("idempotency_key", newRequestId())
                profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
            })
            reply.string("stored_session_id") ?: reply.string("session_id")
        } ?: throw IOException("Hermes 响应缺少分支会话 ID")
        runCatching { renameStored(childId, title, profile = profile) }
        return childId
    }

    /**
     * 改标题。同样按连接挂没挂 authority 分两条路：
     * 1. legacy/tui（App 公网连接）：`session.resume` 拿运行时会话 ID → `session.title`
     *    （`session.title` 只认活着的运行时会话，已 attach 的直接用缓存的运行时 ID）。
     * 2. authority：`session.mutate operation=rename`，带 [fenceOf] 读到的栅栏值 —— 不传时
     *    服务端回 `invalid_params`（`data.fields=["expected_revision"]`），以前这里被 runCatching
     *    吞掉，只有本地标题生效，下一次会话同步又被服务端标题盖回去。
     */
    suspend fun renameStored(id: String, title: String, profile: String? = null): String {
        val wire = socket.connect()
        if (wire.sessionAuthority) {
            val fence = fenceOf(wire, id, profile)
            return mutate(
                id = id,
                operation = "rename",
                payload = buildJsonObject { put("title", title) },
                profile = profile,
                expectedRevision = fence?.first ?: 0,
                expectedGeneration = fence?.second ?: 0,
            ).string("title") ?: title
        }
        val runtimeId = wire.attachedRuntime(id) ?: wire.rpc("session.resume", buildJsonObject {
            put("session_id", id)
            put("omit_messages", true)
            put("defer_history", true)
            profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
        }).string("session_id") ?: throw IOException("Hermes 响应缺少运行时会话 ID")
        return wire.rpc("session.title", buildJsonObject {
            put("session_id", runtimeId)
            put("title", title)
        }).string("title") ?: title
    }

    suspend fun delete(id: String, profile: String? = null) {
        val result = socket.connect().rpc("session.delete", buildJsonObject {
            put("session_id", id)
            profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
        })
        val deleted = result["deleted"] as? JsonPrimitive
        if (deleted != JsonPrimitive(id) && deleted != JsonPrimitive(true)) {
            throw IOException("Hermes 未确认删除会话")
        }
        val key = sessionStorageKey(id, profile)
        val edit = storage.edit().remove(key).remove("$key:seq").remove("$key:epoch").remove("$key:rt")
        storage.all.keys.filter { it.startsWith("$key:attachment:") || it.startsWith("$key:uncertain:") }
            .forEach(edit::remove)
        edit.apply()
        if (lastOpenedSession(profile)?.id == id) {
            clearOpenedSession(profile)
        }
    }

    fun localAttachmentResolver(id: String, profile: String? = null): (String) -> UIMessagePart? {
        val key = sessionStorageKey(id, profile)
        return { ref ->
            val encoded = storage.getString("$key:attachment:$ref", null)
                ?: storage.getString("$key:attachment:image:${ref.substringAfterLast('/')}", null)
            encoded?.let { json ->
                runCatching { Json.decodeFromString<UIMessagePart>(json) }.getOrNull()
                    ?.takeIf { part ->
                        val url = when (part) {
                            is UIMessagePart.Image -> part.url
                            is UIMessagePart.Document -> part.url
                            else -> ""
                        }
                        Uri.parse(url).path?.let { File(it).isFile } == true
                    }
            }
        }
    }

    fun gateway(
        id: String,
        profile: String? = null,
        requestScopeOverride: String? = null,
        deferInitialHistory: Boolean = false,
        onStoredSessionId: ((String?) -> Unit)? = null,
    ): HermesGateway {
        val key = sessionStorageKey(id, profile)
        return HermesGateway(
            baseUrl = provider.baseUrl,
            token = provider.apiKey,
            conversationId = requestScopeOverride ?: requestScope(id),
            initialStoredId = storage.getString(key, null) ?: id,
            ticketCallFactory = HermesGateway.ticketClient(client),
            webSocketFactory = socket.webSocketFactory,
            ticketTimeoutMs = HermesGateway.effectiveTicketTimeoutMs(client),
            connectTimeoutMs = HermesGateway.effectiveConnectTimeoutMs(client),
            initialReplayState = HermesProvider.loadReplayState(storage, key),
            saveReplayState = { HermesProvider.persistReplayState(storage, key, it) },
            sharedSocket = socket,
            isAttachmentQueueUncertain = { runtime -> storage.getBoolean("$key:uncertain:$runtime", false) },
            markAttachmentQueueUncertain = { runtime -> storage.edit().putBoolean("$key:uncertain:$runtime", true).commit() },
            localAttachment = localAttachmentResolver(id, profile),
            tokenResolver = tokenResolver,
            connectionKeyOverride = connKey,
            profile = profile?.takeIf { it.isNotBlank() },
            deferInitialHistory = deferInitialHistory,
        ) { stored ->
            if (!storage.edit().putString(key, stored).commit()) throw IOException("无法保存 Hermes 会话 ID")
            onStoredSessionId?.invoke(stored)
        }
    }

    fun gatewayForNewSession(
        localKey: String,
        profile: String? = null,
        requestScope: String = localKey,
        onStoredSessionId: ((String?) -> Unit)? = null,
    ): HermesGateway {
        val key = sessionStorageKey("local:$localKey", profile)
        val initialStored = storage.getString(key, null)
        val boundServerKey = AtomicReference(initialStored?.let { sessionStorageKey(it, profile) })
        return HermesGateway(
            baseUrl = provider.baseUrl,
            token = provider.apiKey,
            conversationId = requestScope,
            initialStoredId = initialStored,
            ticketCallFactory = HermesGateway.ticketClient(client),
            webSocketFactory = socket.webSocketFactory,
            ticketTimeoutMs = HermesGateway.effectiveTicketTimeoutMs(client),
            connectTimeoutMs = HermesGateway.effectiveConnectTimeoutMs(client),
            initialReplayState = HermesProvider.loadReplayState(storage, key),
            saveReplayState = { state ->
                HermesProvider.persistReplayState(storage, key, state)
                boundServerKey.get()?.let { sKey -> HermesProvider.persistReplayState(storage, sKey, state) }
            },
            sharedSocket = socket,
            isAttachmentQueueUncertain = { runtime -> storage.getBoolean("$key:uncertain:$runtime", false) },
            markAttachmentQueueUncertain = { runtime -> storage.edit().putBoolean("$key:uncertain:$runtime", true).commit() },
            localAttachment = localAttachmentResolver("local:$localKey", profile),
            tokenResolver = tokenResolver,
            connectionKeyOverride = connKey,
            profile = profile?.takeIf { it.isNotBlank() },
            deferInitialHistory = false,
        ) { stored ->
            val edit = storage.edit()
            if (stored == null) {
                edit.remove(key)
                boundServerKey.set(null)
            } else {
                edit.putString(key, stored)
                val serverKey = sessionStorageKey(stored, profile)
                edit.putString(serverKey, stored)
                boundServerKey.set(serverKey)
            }
            if (!edit.commit()) throw IOException("无法保存 Hermes 会话 ID")
            if (stored != null) {
                val serverKey = sessionStorageKey(stored, profile)
                val currentReplay = HermesProvider.loadReplayState(storage, key)
                if (currentReplay.lastSeenSeq > 0L || currentReplay.replayEpoch != null) {
                    HermesProvider.persistReplayState(storage, serverKey, currentReplay)
                }
            }
            onStoredSessionId?.invoke(stored)
        }
    }

    fun rememberAttachment(id: String, ref: String, part: UIMessagePart, profile: String? = null) {
        val key = "${sessionStorageKey(id, profile)}:attachment:"
        val encoded = Json.encodeToString<UIMessagePart>(part)
        val edit = storage.edit().putString(key + ref, encoded)
        // Native-media admission moves the staged file to a digest directory and keeps its basename.
        if (part is UIMessagePart.Image) edit.putString("${key}image:${ref.substringAfterLast('/')}", encoded)
        edit.apply()
    }

    fun savedSelectedProfile(): String? =
        storage.getString("$connKey:selected_profile", null)?.takeIf { it.isNotBlank() }

    fun rememberSelectedProfile(profileName: String?) {
        val editor = storage.edit()
        val clean = profileName?.trim()?.takeIf { it.isNotBlank() }
        if (clean == null) editor.remove("$connKey:selected_profile")
        else editor.putString("$connKey:selected_profile", clean)
        editor.apply()
    }

    fun lastOpenedSession(profile: String? = null): HermesOpenedSession? {
        val scope = openedSessionScope(profile)
        val id = storage.getString("$scope:id", null)?.takeIf { it.isNotBlank() } ?: return null
        val title = storage.getString("$scope:title", "").orEmpty()
        return HermesOpenedSession(id = id, title = title)
    }

    fun rememberOpenedSession(id: String, title: String, profile: String? = null) {
        val scope = openedSessionScope(profile)
        storage.edit()
            .putString("$scope:id", id)
            .putString("$scope:title", title)
            .apply()
    }

    fun clearOpenedSession(profile: String? = null) {
        val scope = openedSessionScope(profile)
        storage.edit()
            .remove("$scope:id")
            .remove("$scope:title")
            .apply()
    }

    fun requestScope(id: String) = "server:$id"

    private fun sessionStorageKey(id: String, profile: String?): String =
        if (profile.isNullOrBlank()) keyPrefix + id else "$keyPrefix$profile:$id"

    private fun openedSessionScope(profile: String?): String =
        if (profile.isNullOrBlank()) "$connKey:active_session" else "$connKey:active_session:$profile"

    override fun close() = socket.close()
}

/**
 * 从 `session.resume` 回包里取乐观锁栅栏值。值可能在顶层，也可能嵌在 `handle` / `session` 里
 * （不同网关版本两种都出现过）；没有 `revision` 就当没读到，交给调用方退回 0 猜一次。
 */
internal fun fenceValuesFrom(reply: JsonObject): Pair<Int, Int?>? {
    val nested = reply["handle"] as? JsonObject ?: reply["session"] as? JsonObject
    fun value(key: String): Int? =
        (reply[key] as? JsonPrimitive)?.intOrNull
            ?: (nested?.get(key) as? JsonPrimitive)?.intOrNull
    val revision = value("revision") ?: return null
    return revision to value("execution_generation")
}

internal fun parseHermesMessagesPage(
    fallbackSessionId: String,
    requestedLimit: Int,
    requestedOffset: Int,
    payload: JsonObject,
): HermesMessagesPage {
    val rows = (payload["messages"] as? JsonArray)
        .orEmpty()
        .filterIsInstance<JsonObject>()
    val pagination = payload["pagination"] as? JsonObject
    val limit = (pagination?.get("limit") as? JsonPrimitive)?.intOrNull ?: requestedLimit
    val offset = (pagination?.get("offset") as? JsonPrimitive)?.intOrNull ?: requestedOffset
    val order = pagination?.string("order").orEmpty()
    val returned = (pagination?.get("returned") as? JsonPrimitive)?.intOrNull ?: rows.size
    val orderHonored = order.equals("latest", ignoreCase = true)
    return HermesMessagesPage(
        sessionId = payload.string("session_id") ?: fallbackSessionId,
        rows = rows,
        limit = limit,
        offset = offset,
        order = order,
        returned = returned,
        orderHonored = orderHonored,
    )
}
