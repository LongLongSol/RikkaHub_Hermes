package me.rerere.ai.provider.providers.hermes

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.WeakHashMap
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

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private const val ACTIVE_SESSION_CLOSE_WAIT_TIMEOUT_MS = 2_000L
private val ACTIVE_SESSION_CLOSE_POLL_DELAYS_MS = longArrayOf(100L, 200L, 300L, 400L, 500L, 500L)

data class HermesSessionSummary(
    val id: String,
    val title: String,
    val preview: String,
    val startedAt: Double,
    val messageCount: Int,
    val lastActive: Double = startedAt,
    val source: String = "",
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val unread: Boolean = false,
    val kind: String = "",
    val cronJobId: String? = null,
    val workspace: String? = null,
    val parentSessionId: String? = null,
) {
    val effectiveUpdatedAt: Double
        get() = lastActive.takeIf { it.isFinite() && it > 0.0 } ?: startedAt
}

data class HermesSessionFlagsResult(
    val session: HermesSessionSummary? = null,
    val pinned: Boolean? = null,
    val archived: Boolean? = null,
    val unread: Boolean? = null,
)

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

private fun JsonObject.boolFlag(key: String): Boolean {
    val primitive = this[key] as? JsonPrimitive ?: return false
    primitive.booleanOrNull?.let { return it }
    return primitive.intOrNull?.let { it != 0 } ?: false
}

fun parseHermesSessionSummary(row: JsonObject): HermesSessionSummary? {
    val id = row.string("id") ?: return null
    val startedAt = (row["started_at"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
    val lastActive = (row["last_active"] as? JsonPrimitive)?.doubleOrNull
        ?: (row["updated_at"] as? JsonPrimitive)?.doubleOrNull
        ?: startedAt
    val parentSessionId = (
        row.string("parent_session_id")
            ?: row.string("parentSessionId")
            ?: (row["metadata"] as? JsonObject)?.string("parent_session_id")
    )?.trim()?.takeIf { it.isNotEmpty() }
    return HermesSessionSummary(
        id = id,
        title = row.string("title").orEmpty(),
        preview = (row.string("last_reply") ?: row.string("preview")).orEmpty(),
        startedAt = startedAt,
        messageCount = (row["message_count"] as? JsonPrimitive)?.intOrNull ?: 0,
        lastActive = lastActive,
        source = row.string("source").orEmpty(),
        pinned = row.boolFlag("pinned"),
        archived = row.boolFlag("archived"),
        unread = row.boolFlag("unread"),
        kind = row.string("kind") ?: row.string("type").orEmpty(),
        cronJobId = row.string("cron_job_id") ?: row.string("job_id"),
        workspace = extractHermesWorkspaceName(row),
        parentSessionId = parentSessionId,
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

private class RestConflictException(val detail: String) : IOException(
    if (detail.isNotBlank()) "请求 Hermes 冲突（HTTP 409）：$detail" else "请求 Hermes 冲突（HTTP 409）",
)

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

    private val storedMutations = HermesStoredSessionMutations(socket)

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
            listViaRest(profile = profile, limit = limit, archived = null)
        } catch (_: HermesRestUnsupportedException) {
            null
        }
        val raw = restList ?: listViaWs(profile = profile)
        return raw.filterNot { isExcludedHermesSession(it) || it.archived }
    }

    /**
     * 仅走 REST 拉取活跃会话列表（用于获取服务端权威的 `pinned`/`archived`/`unread` 标记）；
     * 若服务端不支持 REST 列表接口则抛出 [HermesRestUnsupportedException]。
     */
    suspend fun listRest(profile: String? = null, limit: Int = 100): List<HermesSessionSummary> =
        listViaRest(profile = profile, limit = limit, archived = null)
            .filterNot { isExcludedHermesSession(it) || it.archived }

    /**
     * 走 Dashboard/Serve REST `GET /api/sessions?archived=only` 拉取已归档会话列表。
     * 若目标服务端不支持 `archived=only`（如仅暴露 `data` 数组的 `api_server.py`），抛出 [HermesRestUnsupportedException]。
     */
    suspend fun listArchived(profile: String? = null, limit: Int = 100): List<HermesSessionSummary> =
        listViaRest(profile = profile, limit = limit, archived = "only")
            .filter { it.archived && !isExcludedHermesSession(it) }

    /**
     * 更新单个会话的服务端侧栏标记（`pinned` / `archived` / `unread`），仅将非 null 键放入请求体。
     * 优先按 `gateway/platforms/api_server.py` 协议发送 `PATCH /api/sessions/{id}`；
     * 若命中 `hermes_cli/web_routers/sessions.py` 的乐观锁围栏（HTTP 409 `client_upgrade_required` /
     * `mutation_identity_required`），则先读取 `/mutation-snapshot` 再以带围栏的 `PATCH` 写入，失败抛异常不吞。
     */
    suspend fun setSessionFlags(
        sessionId: String,
        pinned: Boolean? = null,
        archived: Boolean? = null,
        unread: Boolean? = null,
        profile: String? = null,
    ): HermesSessionFlagsResult {
        require(pinned != null || archived != null || unread != null) {
            "At least one session flag (pinned, archived, unread) must be non-null"
        }
        val baseUrl = base.toHttpUrlOrNull() ?: throw IOException("无效的 Hermes 服务器地址")
        val url = baseUrl.newBuilder()
            .addPathSegments("api/sessions")
            .addPathSegment(sessionId)
            .build()
            .toString()
        val bareBody = buildJsonObject {
            pinned?.let { put("pinned", it) }
            archived?.let { put("archived", it) }
            unread?.let { put("unread", it) }
        }
        val parsed = try {
            restPatchJson(url, bareBody)
        } catch (conflict: RestConflictException) {
            val detailLower = conflict.detail.lowercase()
            if ("client_upgrade_required" !in detailLower && "mutation_identity_required" !in detailLower) {
                throw conflict
            }
            patchSessionFlagsWithFence(
                url = url,
                sessionId = sessionId,
                pinned = pinned,
                archived = archived,
                unread = unread,
                profile = profile,
            )
        }
        return parseSessionFlagsResult(
            parsed = parsed,
            requestedPinned = pinned,
            requestedArchived = archived,
            requestedUnread = unread,
        )
    }

    private suspend fun patchSessionFlagsWithFence(
        url: String,
        sessionId: String,
        pinned: Boolean?,
        archived: Boolean?,
        unread: Boolean?,
        profile: String?,
    ): JsonObject {
        suspend fun sendOnce(): JsonObject {
            val (revision, generation) = fetchMutationSnapshot(sessionId, profile)
            val fencedBody = buildJsonObject {
                put("request_id", newRequestId())
                put("expected_revision", revision)
                generation?.let { put("expected_generation", it) }
                profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
                pinned?.let { put("pinned", it) }
                archived?.let { put("archived", it) }
                unread?.let { put("unread", it) }
            }
            return restPatchJson(url, fencedBody)
        }
        return try {
            sendOnce()
        } catch (conflict: RestConflictException) {
            val detailLower = conflict.detail.lowercase()
            if ("revision_conflict" !in detailLower && "stale_generation" !in detailLower) {
                throw conflict
            }
            sendOnce()
        }
    }

    private suspend fun fetchMutationSnapshot(
        sessionId: String,
        profile: String?,
    ): Pair<Int, Int?> {
        val baseUrl = base.toHttpUrlOrNull() ?: throw IOException("无效的 Hermes 服务器地址")
        val url = baseUrl.newBuilder()
            .addPathSegments("api/sessions")
            .addPathSegment(sessionId)
            .addPathSegment("mutation-snapshot")
            .apply {
                profile?.takeIf { it.isNotBlank() }?.let { addQueryParameter("profile", it) }
            }
            .build()
            .toString()
        val obj = restGetJson(url)
        val revision = (obj["runtime_revision"] as? JsonPrimitive)?.intOrNull ?: 0
        val generation = (obj["runtime_generation"] as? JsonPrimitive)?.intOrNull
        return revision to generation
    }

    private fun parseSessionFlagsResult(
        parsed: JsonObject,
        requestedPinned: Boolean?,
        requestedArchived: Boolean?,
        requestedUnread: Boolean?,
    ): HermesSessionFlagsResult {
        val sessionObj = parsed["session"] as? JsonObject
        val parsedSummary = sessionObj?.let(::parseHermesSessionSummary)
        val effectivePinned = sessionObj?.let { if ("pinned" in it) it.boolFlag("pinned") else null }
            ?: (parsed["pinned"] as? JsonPrimitive)?.booleanOrNull
            ?: requestedPinned
        val effectiveArchived = sessionObj?.let { if ("archived" in it) it.boolFlag("archived") else null }
            ?: (parsed["archived"] as? JsonPrimitive)?.booleanOrNull
            ?: requestedArchived
        val effectiveUnread = sessionObj?.let { if ("unread" in it) it.boolFlag("unread") else null }
            ?: (parsed["unread"] as? JsonPrimitive)?.booleanOrNull
            ?: requestedUnread
        val effectiveSummary = parsedSummary?.copy(
            pinned = effectivePinned ?: parsedSummary.pinned,
            archived = effectiveArchived ?: parsedSummary.archived,
            unread = effectiveUnread ?: parsedSummary.unread,
        )
        return HermesSessionFlagsResult(
            session = effectiveSummary,
            pinned = effectivePinned,
            archived = effectiveArchived,
            unread = effectiveUnread,
        )
    }

    private suspend fun listViaRest(
        profile: String?,
        limit: Int,
        archived: String?,
    ): List<HermesSessionSummary> {
        val baseUrl = base.toHttpUrlOrNull() ?: throw IOException("无效的 Hermes 服务器地址")
        val url = baseUrl.newBuilder()
            .addPathSegments("api/sessions")
            .addQueryParameter("order", "recent")
            .addQueryParameter("limit", limit.coerceIn(1, 100).toString())
            .addQueryParameter("exclude_sources", HERMES_REST_EXCLUDE_SOURCES_PARAM)
            .apply {
                archived?.takeIf { it.isNotBlank() }?.let { addQueryParameter("archived", it) }
                profile?.takeIf { it.isNotBlank() }?.let { addQueryParameter("profile", it) }
            }
            .build()
        val obj = restGetJson(url.toString())
        val sessionsArray = obj["sessions"] as? JsonArray
        val dataArray = obj["data"] as? JsonArray
        if (archived == "only" && sessionsArray == null) {
            throw HermesRestUnsupportedException("服务端不支持按归档状态筛选会话")
        }
        val rows = sessionsArray ?: dataArray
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

    private suspend fun restPatchJson(url: String, body: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        val firstToken = tokenResolver.invoke(null)?.takeIf { it.isNotBlank() } ?: provider.apiKey
        try {
            executeRestPatchJson(url, body, firstToken)
        } catch (e: RestUnauthorizedException) {
            val refreshed = tokenResolver.invoke(firstToken)?.takeIf { it.isNotBlank() && it != firstToken }
                ?: throw HermesAuthException("Hermes 认证已失效，请重新登录（HTTP ${e.statusCode}）")
            try {
                executeRestPatchJson(url, body, refreshed)
            } catch (retryError: RestUnauthorizedException) {
                throw HermesAuthException("Hermes 认证已失效，请重新登录（HTTP ${retryError.statusCode}）")
            }
        }
    }

    private fun executeRestPatchJson(url: String, body: JsonObject, token: String): JsonObject {
        val request = Request.Builder()
            .url(url)
            .patch(body.toString().toRequestBody(JSON_MEDIA_TYPE))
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
                            put("method", "PATCH")
                            put("url", url)
                            put("status", response.code)
                        }
                        return parsed
                    }
                    401 -> {
                        HermesWireTrace.record {
                            put("kind", "http")
                            put("dir", "s->c")
                            put("method", "PATCH")
                            put("url", url)
                            put("status", 401)
                        }
                        throw RestUnauthorizedException(401)
                    }
                    403 -> {
                        HermesWireTrace.record {
                            put("kind", "http")
                            put("dir", "s->c")
                            put("method", "PATCH")
                            put("url", url)
                            put("status", 403)
                        }
                        throw HermesAuthException("没有权限修改 Hermes 会话（HTTP 403）")
                    }
                    405, 501 -> {
                        HermesWireTrace.record {
                            put("kind", "http")
                            put("dir", "s->c")
                            put("method", "PATCH")
                            put("url", url)
                            put("status", response.code)
                        }
                        throw HermesRestUnsupportedException("服务端不支持 REST 会话标记更新（HTTP ${response.code}）")
                    }
                    409 -> {
                        HermesWireTrace.record {
                            put("kind", "http")
                            put("dir", "s->c")
                            put("method", "PATCH")
                            put("url", url)
                            put("status", 409)
                        }
                        val detail = runCatching {
                            val err = Json.parseToJsonElement(text) as? JsonObject
                            err?.string("detail") ?: err?.string("message")
                        }.getOrNull().orEmpty()
                        throw RestConflictException(detail)
                    }
                    else -> {
                        HermesWireTrace.record {
                            put("kind", "http")
                            put("dir", "s->c")
                            put("method", "PATCH")
                            put("url", url)
                            put("status", response.code)
                        }
                        val detail = runCatching {
                            val err = Json.parseToJsonElement(text) as? JsonObject
                            val nested = err?.get("error") as? JsonObject
                            err?.string("detail")
                                ?: nested?.string("message")
                                ?: err?.string("message")
                        }.getOrNull()
                        throw IOException(detail?.let { "更新 Hermes 会话失败（HTTP ${response.code}）：$it" }
                            ?: "更新 Hermes 会话失败：HTTP ${response.code}")
                    }
                }
            }
        } catch (e: IOException) {
            throw when (e) {
                is HermesAuthException,
                is HermesRestUnsupportedException,
                is HermesSessionNotFoundException,
                is RestUnauthorizedException,
                is RestConflictException,
                -> e
                is SocketTimeoutException -> IOException("连接 Hermes 网关超时，请检查服务器地址和网络", e)
                is UnknownHostException -> IOException("无法解析 Hermes 服务器域名，请检查服务器地址和网络", e)
                is ConnectException -> IOException("连接 Hermes 网关失败，请检查网络和代理设置", e)
                is SSLException -> IOException("HTTPS 证书校验失败，请检查服务器地址和证书配置", e)
                else -> e
            }
        }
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
    ): JsonObject = storedMutations.mutate(
        socket.connect(), id, operation, payload, profile, requestId, expectedRevision, expectedGeneration,
    )

    /** 从父会话的当前转录派生独立会话，返回子会话的存储 ID。 */
    suspend fun branch(parentId: String, title: String, profile: String? = null): String =
        storedMutations.branch(parentId, title, profile)

    suspend fun renameStored(id: String, title: String, profile: String? = null): String =
        storedMutations.renameStored(id, title, profile)

    suspend fun attachedRuntimeId(id: String): String? = try {
        socket.connect().attachedRuntime(id)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    suspend fun delete(
        id: String,
        profile: String? = null,
        closeRuntimeFirst: Boolean = false,
        knownRuntimeId: String? = null,
    ) {
        val wire = socket.connect()
        val localRuntimeId = knownRuntimeId?.takeIf { it.isNotBlank() } ?: wire.attachedRuntime(id)
        val hasLocalRuntime = closeRuntimeFirst || localRuntimeId != null
        deleteWithActiveCloseRetry(
            wire = wire,
            id = id,
            profile = profile,
            closeBeforeFirstAttempt = hasLocalRuntime,
            knownRuntimeId = localRuntimeId,
        )
        clearLocalSessionMetadata(id, profile)
    }

    fun clearLocalSessionMetadata(id: String, profile: String? = null) {
        val key = sessionStorageKey(id, profile)
        val edit = storage.edit().remove(key).remove("$key:seq").remove("$key:epoch").remove("$key:rt")
        storage.all.keys.filter { it.startsWith("$key:attachment:") || it.startsWith("$key:uncertain:") }
            .forEach(edit::remove)
        edit.apply()
        if (lastOpenedSession(profile)?.id == id) {
            clearOpenedSession(profile)
        }
    }

    private suspend fun deleteWithActiveCloseRetry(
        wire: HermesSessionSocket.Wire,
        id: String,
        profile: String?,
        closeBeforeFirstAttempt: Boolean,
        knownRuntimeId: String?,
    ) {
        if (closeBeforeFirstAttempt) {
            closeActiveRuntimeAndWait(wire, storedId = id, profile = profile, knownRuntimeId = knownRuntimeId)
        }
        try {
            executeSessionDelete(wire, id, profile)
            return
        } catch (e: HermesRpcException) {
            if (!e.isActiveSessionDeleteError()) {
                throw e.toReadableDeleteException()
            }
            closeActiveRuntimeAndWait(wire, storedId = id, profile = profile, knownRuntimeId = knownRuntimeId)
            try {
                executeSessionDelete(wire, id, profile)
            } catch (retryError: HermesRpcException) {
                throw retryError.toReadableDeleteException()
            }
        }
    }

    private suspend fun executeSessionDelete(
        wire: HermesSessionSocket.Wire,
        id: String,
        profile: String?,
    ) {
        val result = wire.rpc("session.delete", buildJsonObject {
            put("session_id", id)
            profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
        })
        val deleted = result["deleted"] as? JsonPrimitive
        if (deleted != JsonPrimitive(id) && deleted != JsonPrimitive(true)) {
            throw IOException("Hermes 未确认删除会话")
        }
    }

    private suspend fun closeActiveRuntimeAndWait(
        wire: HermesSessionSocket.Wire,
        storedId: String,
        profile: String?,
        knownRuntimeId: String? = null,
    ) {
        val deadlineNanos = System.nanoTime() + ACTIVE_SESSION_CLOSE_WAIT_TIMEOUT_MS * 1_000_000L
        val activeBeforeClose = findActiveRuntimeIds(wire, storedId, profile)
        val initialTargets = buildList {
            activeBeforeClose.forEach(::add)
            knownRuntimeId?.takeIf { it.isNotBlank() && it !in this }?.let(::add)
            if (isEmpty()) add(storedId)
        }
        var closedAny = false
        for (runtimeId in initialTargets) {
            if (requestCloseRuntime(wire, runtimeId, profile)) {
                closedAny = true
            }
        }

        var attempt = 0
        while (true) {
            val remaining = findActiveRuntimeIds(wire, storedId, profile)
            if (remaining.isEmpty()) {
                if (!closedAny && attempt == 0) {
                    val leftMs = remainingMillis(deadlineNanos)
                    if (leftMs > 0L) delay(minOf(200L, leftMs))
                }
                return
            }
            val leftMs = remainingMillis(deadlineNanos)
            if (leftMs <= 0L) return
            val waitMs = minOf(
                ACTIVE_SESSION_CLOSE_POLL_DELAYS_MS[attempt.coerceAtMost(ACTIVE_SESSION_CLOSE_POLL_DELAYS_MS.lastIndex)],
                leftMs,
            )
            delay(waitMs)
            for (runtimeId in remaining) {
                if (requestCloseRuntime(wire, runtimeId, profile)) {
                    closedAny = true
                }
            }
            attempt++
        }
    }

    private suspend fun findActiveRuntimeIds(
        wire: HermesSessionSocket.Wire,
        storedId: String,
        profile: String?,
    ): List<String> {
        val result = try {
            wire.rpc("session.active_list", buildJsonObject {
                profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
            })
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            return emptyList()
        }
        val rows = result["sessions"] as? JsonArray ?: return emptyList()
        return rows.filterIsInstance<JsonObject>()
            .filter { row ->
                row.string("session_key") == storedId || row.string("id") == storedId
            }
            .mapNotNull { it.string("id")?.takeIf(String::isNotBlank) }
            .distinct()
    }

    private suspend fun requestCloseRuntime(
        wire: HermesSessionSocket.Wire,
        runtimeId: String,
        profile: String?,
    ): Boolean = try {
        val result = wire.rpc("session.close", buildJsonObject {
            put("session_id", runtimeId)
            profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
        })
        (result["closed"] as? JsonPrimitive)?.booleanOrNull == true
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        false
    }

    private fun remainingMillis(deadlineNanos: Long): Long =
        ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)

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

/** The public gateway can advertise session authority without exposing session.mutate. */
internal class HermesStoredSessionMutations(private val socket: HermesSessionSocket) {
    // A reconnect creates a new Wire. Share a missing session.mutate across branch and rename,
    // while keeping the availability of their separate legacy routes independent.
    private val unavailableRoutes = WeakHashMap<HermesSessionSocket.Wire, MutableSet<String>>()

    suspend fun branch(parentId: String, title: String, profile: String?): String {
        val wire = socket.connect()
        val childId = rpcWithFallback(
            wire,
            legacyRoute = "session.branch_stored",
            authority = {
                mutateWithFence(wire, parentId, "branch", title, profile).string("branched_session_id")
                    ?: throw IOException("Hermes 响应缺少分支会话 ID")
            },
            legacy = {
                val reply = wire.rpc("session.branch_stored", buildJsonObject {
                    put("parent_session_id", parentId)
                    put("source", "gui")
                    put("idempotency_key", newRequestId())
                    profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
                })
                reply.string("stored_session_id") ?: reply.string("session_id")
                    ?: throw IOException("Hermes 响应缺少分支会话 ID")
            },
        )
        try {
            renameStored(childId, title, profile)
        } catch (_: IOException) {
            // The branch already exists and its title is still available in the local index.
        }
        return childId
    }

    suspend fun renameStored(id: String, title: String, profile: String?): String {
        val wire = socket.connect()
        return rpcWithFallback(
            wire,
            legacyRoute = "session.resume / session.title",
            authority = {
                mutateWithFence(wire, id, "rename", title, profile).string("title") ?: title
            },
            legacy = {
                val runtimeId = wire.attachedRuntime(id) ?: wire.rpc("session.resume", buildJsonObject {
                    put("session_id", id)
                    put("omit_messages", true)
                    put("defer_history", true)
                    profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
                }).string("session_id") ?: throw IOException("Hermes 响应缺少运行时会话 ID")
                wire.rpc("session.title", buildJsonObject {
                    put("session_id", runtimeId)
                    put("title", title)
                }).string("title") ?: title
            },
        )
    }

    private suspend fun <T> rpcWithFallback(
        wire: HermesSessionSocket.Wire,
        legacyRoute: String,
        authority: suspend () -> T,
        legacy: suspend () -> T,
    ): T {
        val preferAuthority = synchronized(unavailableRoutes) {
            val unavailable = unavailableRoutes[wire].orEmpty()
            when {
                MUTATE_METHOD in unavailable -> false
                legacyRoute in unavailable -> true
                else -> wire.sessionAuthority
            }
        }
        val primary = if (preferAuthority) authority else legacy
        val fallback = if (preferAuthority) legacy else authority
        val primaryRoute = if (preferAuthority) MUTATE_METHOD else legacyRoute
        val fallbackRoute = if (preferAuthority) legacyRoute else MUTATE_METHOD
        val primaryError = try {
            return primary()
        } catch (e: HermesRpcException) {
            if (!e.isMethodNotFound()) throw e
            e
        }
        val result = try {
            fallback()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException(
                "$primaryRoute: ${primaryError.rpcFailureDetail()}; $fallbackRoute: ${e.rpcFailureDetail()}",
                e,
            ).apply { addSuppressed(primaryError) }
        }
        synchronized(unavailableRoutes) {
            val unavailable = unavailableRoutes.getOrPut(wire) { mutableSetOf() }
            unavailable.remove(fallbackRoute)
            unavailable.add(primaryRoute)
        }
        return result
    }

    private fun HermesRpcException.isMethodNotFound(): Boolean =
        code == -32601L || message.orEmpty().let {
            it.contains("unknown method", ignoreCase = true) ||
                it.contains("method not found", ignoreCase = true) ||
                "-32601" in it
        }

    private fun Exception.rpcFailureDetail(): String {
        val code = (this as? HermesRpcException)?.code
        val detail = message ?: javaClass.simpleName
        return if (code == null) detail else "($code) $detail"
    }

    private suspend fun mutateWithFence(
        wire: HermesSessionSocket.Wire,
        id: String,
        operation: String,
        title: String,
        profile: String?,
    ): JsonObject {
        val fence = fenceOf(wire, id, profile)
        return mutate(
            wire = wire,
            id = id,
            operation = operation,
            payload = buildJsonObject { put("title", title) },
            profile = profile,
            expectedRevision = fence?.first ?: 0,
            expectedGeneration = fence?.second ?: 0,
        )
    }

    suspend fun mutate(
        wire: HermesSessionSocket.Wire,
        id: String,
        operation: String,
        payload: JsonObject,
        profile: String?,
        requestId: String = newRequestId(),
        expectedRevision: Int,
        expectedGeneration: Int?,
    ): JsonObject {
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
            wire.rpc(MUTATE_METHOD, frame(expectedRevision, expectedGeneration))
        } catch (e: HermesRpcException) {
            val reason = e.reason.orEmpty()
            if (reason != "revision_conflict" && reason != "stale_generation") throw e
            val revision = e.intField("revision") ?: throw e
            val generation = e.intField("execution_generation") ?: expectedGeneration
            wire.rpc(MUTATE_METHOD, frame(revision, generation))
        }
    }

    private suspend fun fenceOf(
        wire: HermesSessionSocket.Wire,
        id: String,
        profile: String?,
    ): Pair<Int, Int?>? {
        val reply = try {
            wire.rpc("session.resume", buildJsonObject {
                put("session_id", id)
                put("omit_messages", true)
                put("defer_history", true)
                profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
            })
        } catch (_: IOException) {
            return null
        }
        return fenceValuesFrom(reply)
    }

    private companion object {
        const val MUTATE_METHOD = "session.mutate"
    }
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

private fun HermesRpcException.isActiveSessionDeleteError(): Boolean {
    if (code == 4023L) return true
    val msg = message?.lowercase().orEmpty()
    return "cannot delete an active session" in msg ||
        ("active session" in msg && "delete" in msg)
}

private fun HermesRpcException.toReadableDeleteException(): HermesRpcException {
    val raw = message?.trim().orEmpty()
    val lower = raw.lowercase()
    val readable = when {
        isActiveSessionDeleteError() ->
            "该会话仍在服务端活跃运行，尝试关闭运行时后仍无法删除，请稍后再试"
        code == 4007L || code == 404L || reason == "not_found" || "not found" in lower ->
            "服务端找不到该会话（可能已被删除）"
        code == 4006L ->
            "删除请求缺少会话 ID"
        code == 403L || reason == "permission_denied" || "permission" in lower ->
            "没有权限删除该会话"
        reason == "session_busy" || reason == "busy" || reason == "turn_running" ->
            "该会话正在回复中，请等本轮结束后再删除"
        code == 5036L && ("db" in lower || "database" in lower || "unavailable" in lower) ->
            "服务端数据库暂不可用，请稍后重试"
        raw.isNotBlank() ->
            if (code != null) "服务端拒绝删除（$code）：$raw" else "服务端拒绝删除：$raw"
        else ->
            if (code != null) "服务端拒绝删除（错误码 $code）" else "服务端拒绝删除会话"
    }
    return HermesRpcException(code = code, message = readable, data = data)
}
