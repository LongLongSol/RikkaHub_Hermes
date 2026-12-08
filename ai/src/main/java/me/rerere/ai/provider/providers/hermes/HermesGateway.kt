package me.rerere.ai.provider.providers.hermes

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.util.calculateImageTargetSize
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

class HermesAttachmentQueueException(cause: Throwable? = null) : IOException(
    "图片队列状态未确认，已尝试清理仍失败，请重试或开启新会话",
    cause,
)

private const val MAX_UPLOAD_IMAGE_EDGE = 1600
private const val MAX_UPLOAD_IMAGE_BYTES = 2 * 1024 * 1024

private fun JsonObject.imageQueueCount(): Long? = (get("count") as? JsonPrimitive)?.longOrNull

private fun HermesAttachment.compressImageForUpload(): ByteArray? {
    val url = (part as? UIMessagePart.Image)?.url ?: return null
    if (!url.startsWith("file:")) return null
    return try {
        File(URI(url)).compressHermesUploadImage()
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

private fun File.compressHermesUploadImage(): ByteArray? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(absolutePath, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width <= 0 || height <= 0) return null
    val longestEdge = maxOf(width, height)
    if (longestEdge <= MAX_UPLOAD_IMAGE_EDGE && length() <= MAX_UPLOAD_IMAGE_BYTES) return null

    val target = calculateImageTargetSize(
        width, height, MAX_UPLOAD_IMAGE_EDGE, MAX_UPLOAD_IMAGE_EDGE.toLong() * MAX_UPLOAD_IMAGE_EDGE,
    )
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (longestEdge / (inSampleSize * 2) >= MAX_UPLOAD_IMAGE_EDGE) inSampleSize *= 2
    }
    val bitmap = BitmapFactory.decodeFile(absolutePath, options) ?: return null
    try {
        val matrix = Matrix().apply {
            setScale(target.width.toFloat() / bitmap.width, target.height.toFloat() / bitmap.height)
            val orientation = runCatching {
                ExifInterface(absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    postRotate(90f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    postRotate(270f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
                else -> Unit
            }
        }
        val upload = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        try {
            val bytes = ByteArrayOutputStream()
            for (quality in 85 downTo 55 step 10) {
                bytes.reset()
                if (!upload.compress(Bitmap.CompressFormat.JPEG, quality, bytes)) return null
                if (bytes.size() <= MAX_UPLOAD_IMAGE_BYTES || quality == 55) return bytes.toByteArray()
            }
        } finally {
            if (upload !== bitmap) upload.recycle()
        }
    } finally {
        bitmap.recycle()
    }
    return null
}

sealed interface HermesAnswerResult {
    data object Confirmed : HermesAnswerResult
    data object Submitted : HermesAnswerResult
    data object SendFailed : HermesAnswerResult
    data object HandledElsewhere : HermesAnswerResult
    data class Cancelled(val summary: String) : HermesAnswerResult
    data class Unconfirmed(val message: String = "发送失败") : HermesAnswerResult
}

data class HermesReplayState(
    val lastSeenSeq: Long = 0L,
    val replayEpoch: String? = null,
    val runtimeSessionId: String? = null,
)

data class HermesTranscriptMessage(
    val role: String,
    val text: String,
)

data class HermesTranscriptSnapshot(
    val messages: List<HermesTranscriptMessage>,
    val running: Boolean,
    val uiMessages: List<UIMessage> = emptyList(),
    val deferredHistory: Boolean = false,
    val totalMessageCount: Int? = null,
    val requiresTailRefresh: Boolean = false,
)

/** Hermes 服务端 `hermes_constants.VALID_REASONING_EFFORTS` + `none`（`agent/reasoning_effort.py::EFFORT_LADDER`）。 */
val HERMES_REASONING_EFFORT_VALUES: List<String> = listOf(
    "none",
    "minimal",
    "low",
    "medium",
    "high",
    "xhigh",
    "max",
    "ultra",
)

data class HermesModelCapability(
    val fast: Boolean = false,
    val ultrafast: Boolean = false,
    val daybreak: Boolean = false,
    val reasoning: Boolean = true,
    val canDisableReasoning: Boolean? = null,
)

data class HermesModelPricing(
    val input: String = "",
    val output: String = "",
    val cache: String? = null,
    val free: Boolean = false,
)

data class HermesModelOptionProvider(
    val slug: String,
    val name: String,
    val models: List<String>,
    val totalModels: Int? = null,
    val isCurrent: Boolean = false,
    val isUserDefined: Boolean = false,
    val aliases: List<String> = emptyList(),
    val authenticated: Boolean? = null,
    val warning: String? = null,
    val featuredModels: List<String> = emptyList(),
    val unavailableModels: Set<String> = emptySet(),
    val capabilities: Map<String, HermesModelCapability> = emptyMap(),
    val pricing: Map<String, HermesModelPricing> = emptyMap(),
) {
    fun matchesProvider(id: String): Boolean {
        val clean = id.trim()
        if (clean.isEmpty()) return false
        return slug == clean || name == clean || clean in aliases
    }
}

data class HermesModelOptionsResult(
    val providers: List<HermesModelOptionProvider>,
    val model: String,
    val provider: String,
)

data class HermesModelSwitchOutcome(
    val applied: Boolean,
    val model: String? = null,
    val provider: String? = null,
    val deferred: Boolean = false,
    val confirmRequired: Boolean = false,
    val confirmToken: String? = null,
    val confirmMessage: String? = null,
    val warning: String? = null,
)

/**
 * `prompt.submit` 截断重发参数（对应服务端 `PromptSubmitParams`）。
 * `confirmTruncate` 必须为 true，且至少指定 `truncateBeforeRowId`（首选）、
 * `truncateBeforeMessageId`、`truncateBeforeUserOrdinal`（旧协议）三者之一。
 */
data class HermesPromptTruncation(
    val truncateBeforeRowId: Long? = null,
    val truncateBeforeMessageId: String? = null,
    val truncateBeforeUserOrdinal: Int? = null,
    val confirmTruncate: Boolean = true,
    val confirmEmptyTruncate: Boolean? = null,
    val confirmDeepTruncate: Boolean? = null,
    val rebindSurvivorRowIds: List<Long>? = null,
) {
    init {
        require(confirmTruncate) { "截断重发必须设置 confirmTruncate = true" }
        require(
            truncateBeforeRowId != null ||
                !truncateBeforeMessageId.isNullOrBlank() ||
                truncateBeforeUserOrdinal != null,
        ) {
            "截断重发至少需要指定 truncateBeforeRowId、truncateBeforeMessageId 或 truncateBeforeUserOrdinal 之一"
        }
    }
}

/** `prompt.submit` 响应结构（对应服务端 `PromptSubmitResult`）。 */
data class HermesPromptSubmitResult(
    val status: String? = null,
    val voiceStopped: Boolean? = null,
    val userRowId: Long? = null,
    val survivorUserRowIds: List<Long?>? = null,
    val survivorRowIdMap: Map<String, Long?>? = null,
    val turnIsolation: Boolean? = null,
    val admissionId: String? = null,
    val forwarded: Boolean? = null,
)

/** `message.complete` 事件附带的持久化行回执（对应服务端 `PersistedTurn`）。 */
data class HermesPersistedTurn(
    val rowIds: List<Long> = emptyList(),
    val complete: Boolean = false,
    val userRowId: Long? = null,
    val finalAssistantRowId: Long? = null,
    val userRowIds: List<Long>? = null,
)

/** 带提交回执与 `message.complete` 持久化行回执的实时流式轮次。 */
data class HermesLiveTurn(
    val chunks: Flow<StreamChunk>,
    val awaitSubmitResult: suspend () -> HermesPromptSubmitResult? = { null },
    val awaitPersistedTurn: suspend () -> HermesPersistedTurn? = { null },
)

/** 带服务端截断回执（用于重绑 `rowId`）的流式轮次。 */
data class HermesTruncatedTurn(
    val chunks: Flow<StreamChunk>,
    val submitResult: HermesPromptSubmitResult,
    val awaitPersistedTurn: suspend () -> HermesPersistedTurn? = { null },
)

/** `session.branch` / `session.branch_whole` / `session.branch_stored` / `session.mutate(branch)` 的分支结果。 */
data class HermesBranchResult(
    val sessionId: String,
    val storedSessionId: String,
    val title: String? = null,
    val parent: String? = null,
    val messageCount: Int = 0,
    val messagesOmitted: Boolean = false,
    val messages: List<UIMessage> = emptyList(),
)

class HermesAsk internal constructor(
    val id: JsonPrimitive,
    val method: String,
    val params: JsonObject,
    val conversationId: String,
    val connectionKey: String,
    private val respond: suspend (HermesAsk, JsonObject) -> HermesAnswerResult,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val expiresAtEpochMs: Long? = null,
    val expired: Boolean = false,
    val expiredAnswers: JsonObject? = null,
    private val onDismissExpired: (() -> Unit)? = null,
) {
    val isApproval: Boolean get() = method == "approval"

    fun isExpiredAt(nowEpochMs: Long = System.currentTimeMillis()): Boolean =
        expired || (expiresAtEpochMs != null && nowEpochMs >= expiresAtEpochMs)

    fun remainingMsAt(nowEpochMs: Long = System.currentTimeMillis()): Long? =
        expiresAtEpochMs?.let { (it - nowEpochMs).coerceAtLeast(0L) }

    fun dismissExpired() {
        onDismissExpired?.invoke()
    }

    val description: String
        get() {
            if (!isApproval) return (params["questions"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonObject)?.string("question") }.joinToString("\n")
            val target = when (params.string("kind")) {
                "access" -> {
                    val access = when (params.string("access")) {
                        "read" -> "读取"
                        "read_write" -> "读写"
                        else -> null
                    }
                    listOfNotNull(access, params.string("path")).joinToString(" ")
                }
                "network" -> listOfNotNull(params.string("label"), params.string("host"))
                    .distinct().joinToString(" · ")
                else -> params.string("command")
            }
            return listOfNotNull(params.string("description"), target, params.string("risk"))
                .filter { it.isNotBlank() }.distinct().joinToString("\n")
        }

    suspend fun answer(result: JsonObject): HermesAnswerResult = respond(this, result)

    internal fun asExpired(
        answers: JsonObject?,
        onDismiss: () -> Unit,
    ): HermesAsk = HermesAsk(
        id = id,
        method = method,
        params = params,
        conversationId = conversationId,
        connectionKey = connectionKey,
        respond = { _, _ -> HermesAnswerResult.Cancelled("提问已过期，已标记为未回答") },
        createdAtEpochMs = createdAtEpochMs,
        expiresAtEpochMs = expiresAtEpochMs,
        expired = true,
        expiredAnswers = answers,
        onDismissExpired = onDismiss,
    )
}

internal fun JsonObject.string(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }

/** 每次拨号重新取票。持久会话 ID 跨连接保留，运行时 ID 以当前连接的回执为准。 */
class HermesGateway internal constructor(
    baseUrl: String,
    private val token: String,
    private val conversationId: String,
    initialStoredId: String?,
    private val ephemeral: Boolean = false,
    private val ticketCallFactory: Call.Factory = ticketHttpClient,
    private val webSocketFactory: WebSocket.Factory = httpClient,
    private val ticketTimeoutMs: Long = DEFAULT_TICKET_TIMEOUT_MS,
    private val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    private val interruptTimeoutMs: Long = DEFAULT_INTERRUPT_TIMEOUT_MS,
    private val answerAckTimeoutMs: Long = DEFAULT_ANSWER_ACK_TIMEOUT_MS,
    private val clarifyTimeoutMs: Long = DEFAULT_CLARIFY_TIMEOUT_MS,
    private val retryBaseDelayMs: Long = DEFAULT_RETRY_BASE_DELAY_MS,
    initialReplayState: HermesReplayState = HermesReplayState(),
    private val saveReplayState: (HermesReplayState) -> Unit = {},
    private val sharedSocket: HermesSessionSocket? = null,
    private val localAttachment: (String) -> UIMessagePart? = { null },
    private val isAttachmentQueueUncertain: (String) -> Boolean = { false },
    private val markAttachmentQueueUncertain: (String) -> Unit = {},
    private val tokenResolver: (suspend (rejectedToken: String?) -> String?)? = null,
    private val connectionKeyOverride: String? = null,
    private val profile: String? = null,
    private val deferInitialHistory: Boolean = false,
    private val saveSessionId: (String?) -> Unit,
) {
    constructor(
        baseUrl: String,
        token: String,
        conversationId: String,
        initialStoredId: String?,
        ephemeral: Boolean = false,
        client: OkHttpClient = httpClient,
        initialReplayState: HermesReplayState = HermesReplayState(),
        saveReplayState: (HermesReplayState) -> Unit = {},
        tokenResolver: (suspend (rejectedToken: String?) -> String?)? = null,
        connectionKeyOverride: String? = null,
        profile: String? = null,
        deferInitialHistory: Boolean = false,
        saveSessionId: (String?) -> Unit,
    ) : this(
        baseUrl = baseUrl,
        token = token,
        conversationId = conversationId,
        initialStoredId = initialStoredId,
        ephemeral = ephemeral,
        ticketCallFactory = ticketClient(client),
        webSocketFactory = webSocketClient(client),
        ticketTimeoutMs = effectiveTicketTimeoutMs(client),
        connectTimeoutMs = effectiveConnectTimeoutMs(client),
        initialReplayState = initialReplayState,
        saveReplayState = saveReplayState,
        tokenResolver = tokenResolver,
        connectionKeyOverride = connectionKeyOverride,
        profile = profile,
        deferInitialHistory = deferInitialHistory,
        saveSessionId = saveSessionId,
    )

    data class RequestKey(val connectionKey: String, val conversationId: String, val id: JsonPrimitive)

    /** Cron jobs belong to a profile and do not require a chat session. */
    class Cron(
        context: Context,
        provider: ProviderSetting.Hermes,
        client: OkHttpClient,
        private val profile: String?,
    ) : Closeable {
        class JobSavedException(message: String) : IOException(message)

        private val socket = HermesSessionSocket(
            base = provider.baseUrl.trimEnd('/'),
            token = provider.apiKey,
            client = client,
            tokenResolver = HermesProvider.tokenResolver(context, provider, client),
        )

        suspend fun manage(action: String, fields: JsonObjectBuilder.() -> Unit): JsonObject {
            val result = socket.connect().rpc("cron.manage", buildJsonObject {
                put("action", action)
                profile?.let { put("profile", it) }
                fields()
            })
            if ((result["success"] as? JsonPrimitive)?.booleanOrNull != true) {
                val message = result.string("error") ?: "Hermes cron.manage failed"
                if (action == "add" && (result["job_saved"] as? JsonPrimitive)?.booleanOrNull == true) {
                    throw JobSavedException(message)
                }
                throw IOException(message)
            }
            if (action == "list" && profile != null && result.string("scoped") != profile) {
                throw IOException("Hermes did not confirm the cron profile: $profile")
            }
            return result
        }

        override fun close() = socket.close()
    }

    companion object {
        /** Only return process IDs already verified by the chat's process.list, with elapsed seconds when available. */
        suspend fun listSessionAgentUptimes(
            context: Context,
            provider: ProviderSetting.Hermes,
            client: OkHttpClient,
            profile: String?,
            storedSessionId: String?,
            ownedIds: Set<String>,
        ): Map<String, Long?> {
            if (ownedIds.isEmpty()) return emptyMap()
            val socket = HermesSessionSocket(
                base = provider.baseUrl.trimEnd('/'),
                token = provider.apiKey,
                client = client,
                tokenResolver = HermesProvider.tokenResolver(context, provider, client),
            )
            try {
                return withTimeoutOrNull(PROCESS_LIST_TIMEOUT_MS) {
                    val wire = socket.connect()
                    try {
                        val result = wire.rpc("agents.list", buildJsonObject {
                            profile?.let { put("profile", it) }
                        })
                        agentUptimes(result, ownedIds) { row -> (row["uptime"] as? JsonPrimitive)?.longOrNull }
                    } catch (e: HermesRpcException) {
                        // The shared gateway does not route the registry-wide legacy method.
                        if (e.code != -32601L || !wire.sessionAuthority || storedSessionId == null) throw e
                        val result = wire.rpc("process.list", buildJsonObject {
                            put("session_id", storedSessionId)
                            profile?.let { put("profile", it) }
                        })
                        val now = System.currentTimeMillis() / 1_000.0
                        agentUptimes(result, ownedIds) { row ->
                            val started = (row["started_epoch"] as? JsonPrimitive)?.doubleOrNull
                            val ended = when (row.string("status")) {
                                "running" -> now
                                "exited" -> (row["exited_at"] as? JsonPrimitive)?.doubleOrNull
                                else -> null
                            }
                            if (started != null && ended != null && ended >= started) (ended - started).toLong() else null
                        }
                    }
                } ?: throw IOException("Hermes 外部代理列表请求超时")
            } finally {
                socket.close()
            }
        }

        private fun agentUptimes(
            result: JsonObject,
            ownedIds: Set<String>,
            uptime: (JsonObject) -> Long?,
        ): Map<String, Long?> {
            val processes = result["processes"] as? JsonArray
                ?: throw IOException("Hermes 外部代理响应缺少 processes 数组")
            return buildMap {
                for (row in processes.filterIsInstance<JsonObject>()) {
                    val id = (row["session_id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                    if (id != null && id in ownedIds) put(id, uptime(row)?.takeIf { it >= 0 })
                }
            }
        }

        /** A bare @ can discover legacy gateway hints before a draft has a session. */
        suspend fun draftReferenceHints(
            context: Context,
            provider: ProviderSetting.Hermes,
            client: OkHttpClient,
            profile: String?,
        ): JsonObject {
            val socket = HermesSessionSocket(
                base = provider.baseUrl.trimEnd('/'),
                token = provider.apiKey,
                client = client,
                tokenResolver = HermesProvider.tokenResolver(context, provider, client),
            )
            try {
                return socket.connect().rpc("complete.path", buildJsonObject {
                    put("word", "@")
                    profile?.let { put("profile", it) }
                })
            } finally {
                socket.close()
            }
        }

        /** Composer RPCs use their own authenticated wire without reattaching an active chat. */
        fun openComposerRpc(
            context: Context,
            provider: ProviderSetting.Hermes,
            client: OkHttpClient,
            profile: String?,
            draftId: String,
            storedSessionId: () -> String?,
            onSessionCreated: (String) -> Unit,
            onReconnected: (() -> Unit)? = null,
        ): Pair<Closeable, suspend (String, JsonObject) -> JsonObject> {
            val socket = HermesSessionSocket(
                base = provider.baseUrl.trimEnd('/'),
                token = provider.apiKey,
                client = client,
                tokenResolver = HermesProvider.tokenResolver(context, provider, client),
            )
            val createMutex = Mutex()
            val wireLock = Any()
            var lastWire: HermesSessionSocket.Wire? = null
            val request: suspend (String, JsonObject) -> JsonObject = { method, fields ->
                val wire = socket.connect()
                val reconnected = synchronized(wireLock) {
                    val prev = lastWire
                    lastWire = wire
                    prev != null && prev !== wire
                }
                if (reconnected) {
                    onReconnected?.invoke()
                }
                suspend fun runtimeId(storedId: String): String {
                    if (wire.sessionAuthority) return storedId
                    return (wire.rpc("session.active_list", buildJsonObject {
                        profile?.let { put("profile", it) }
                    })["sessions"] as? JsonArray)
                        ?.filterIsInstance<JsonObject>()
                        ?.singleOrNull { it.string("session_key") == storedId }
                        ?.string("id") ?: throw IOException("Hermes 会话尚未连接")
                }
                val storedId = storedSessionId()
                val sessionId = when {
                    storedId != null -> runtimeId(storedId)

                    method == "command.dispatch" || (method == "complete.path" && wire.sessionAuthority) ->
                        createMutex.withLock {
                            val bound = storedSessionId()
                            if (bound != null) {
                                runtimeId(bound)
                            } else {
                                withContext(NonCancellable) {
                                    val result = wire.rpc("session.create", buildJsonObject {
                                        put("source", "gui")
                                        put(
                                            if (wire.sessionAuthority) "request_id" else "idempotency_key",
                                            "rikka-composer-$draftId",
                                        )
                                        profile?.let { put("profile", it) }
                                    })
                                    val runtime = result.string("session_id")
                                        ?: throw IOException("Hermes 响应缺少运行时会话 ID")
                                    onSessionCreated(result.string("stored_session_id") ?: runtime)
                                    runtime
                                }
                            }
                        }

                    else -> null
                }
                currentCoroutineContext().ensureActive()
                wire.rpc(method, buildJsonObject {
                    sessionId?.let { put("session_id", it) }
                    profile?.let { put("profile", it) }
                    fields.forEach { (key, value) -> put(key, value) }
                })
            }
            return Closeable { socket.close() } to request
        }

        /** 读取 Hermes 服务端 `model.options` 的真实服务商与模型清单（含能力位与价格）。 */
        suspend fun fetchModelOptions(
            context: Context,
            provider: ProviderSetting.Hermes,
            client: OkHttpClient,
            profile: String? = null,
            storedSessionId: String? = null,
            explicitOnly: Boolean = true,
            includeUnconfigured: Boolean = false,
            refresh: Boolean = false,
        ): HermesModelOptionsResult {
            val socket = HermesSessionSocket(
                base = provider.baseUrl.trimEnd('/'),
                token = provider.apiKey,
                client = client,
                tokenResolver = HermesProvider.tokenResolver(context, provider, client),
            )
            try {
                val wire = socket.connect()
                val cleanProfile = profile?.trim()?.takeIf { it.isNotEmpty() }
                val sessionId = resolveOptionalSessionIdForRead(wire, storedSessionId, cleanProfile)
                val result = wire.rpc("model.options", buildJsonObject {
                    sessionId?.let { put("session_id", it) }
                    cleanProfile?.let { put("profile", it) }
                    put("explicit_only", explicitOnly)
                    put("include_unconfigured", includeUnconfigured)
                    put("refresh", refresh)
                })
                return parseModelOptionsResult(result)
            } finally {
                socket.close()
            }
        }

        /**
         * 复用同一条 WebSocket 连接一次性拉取 `model.options` 与 `config.get(reasoning)`，
         * 避免模型面板冷加载时重复取票与两次 WSS 握手；推理强度读取失败时降级返回 null 不影响模型列表。
         */
        suspend fun fetchModelOptionsAndEffort(
            context: Context,
            provider: ProviderSetting.Hermes,
            client: OkHttpClient,
            profile: String? = null,
            storedSessionId: String? = null,
            explicitOnly: Boolean = true,
            includeUnconfigured: Boolean = false,
            refresh: Boolean = false,
        ): Pair<HermesModelOptionsResult, String?> {
            val socket = HermesSessionSocket(
                base = provider.baseUrl.trimEnd('/'),
                token = provider.apiKey,
                client = client,
                tokenResolver = HermesProvider.tokenResolver(context, provider, client),
            )
            try {
                val wire = socket.connect()
                val cleanProfile = profile?.trim()?.takeIf { it.isNotEmpty() }
                val sessionId = resolveOptionalSessionIdForRead(wire, storedSessionId, cleanProfile)
                val optionsResult = wire.rpc("model.options", buildJsonObject {
                    sessionId?.let { put("session_id", it) }
                    cleanProfile?.let { put("profile", it) }
                    put("explicit_only", explicitOnly)
                    put("include_unconfigured", includeUnconfigured)
                    put("refresh", refresh)
                })
                val options = parseModelOptionsResult(optionsResult)
                val effort = try {
                    val effortResult = wire.rpc("config.get", buildJsonObject {
                        put("key", "reasoning")
                        sessionId?.let { put("session_id", it) }
                        cleanProfile?.let { put("profile", it) }
                    })
                    effortResult.string("value")?.trim()?.lowercase()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                return options to effort
            } finally {
                socket.close()
            }
        }

        /** 读取当前会话或 profile 的真实 `reasoning` 强度档位（`config.get key=reasoning`）。 */
        suspend fun fetchReasoningEffort(
            context: Context,
            provider: ProviderSetting.Hermes,
            client: OkHttpClient,
            profile: String? = null,
            storedSessionId: String? = null,
        ): String? {
            val socket = HermesSessionSocket(
                base = provider.baseUrl.trimEnd('/'),
                token = provider.apiKey,
                client = client,
                tokenResolver = HermesProvider.tokenResolver(context, provider, client),
            )
            try {
                val wire = socket.connect()
                val cleanProfile = profile?.trim()?.takeIf { it.isNotEmpty() }
                val sessionId = resolveOptionalSessionIdForRead(wire, storedSessionId, cleanProfile)
                val result = wire.rpc("config.get", buildJsonObject {
                    put("key", "reasoning")
                    sessionId?.let { put("session_id", it) }
                    cleanProfile?.let { put("profile", it) }
                })
                return result.string("value")?.trim()?.lowercase()
            } finally {
                socket.close()
            }
        }

        /**
         * 将选中的真实模型（及可选上游服务商、推理强度）写回 Hermes 会话：
         * - 尚未创建服务端会话的草稿：`session.create` 直接携带 `model`/`provider`/`reasoning`（或旧协议 `reasoning_effort`）；
         * - 已有会话且服务端启用 `session_authority`：走带乐观锁栅栏的 `session.mutate operation=model`；
         * - 已有会话且服务端为旧 TUI sidecar：走 `config.set key=model`。
         */
        suspend fun applySessionModel(
            context: Context,
            provider: ProviderSetting.Hermes,
            client: OkHttpClient,
            profile: String? = null,
            draftId: String,
            storedSessionId: String?,
            onSessionCreated: (String) -> Unit,
            model: String,
            upstreamProvider: String,
            reasoningEffort: String? = null,
            confirmToken: String? = null,
            confirmExpensiveModel: Boolean = false,
        ): HermesModelSwitchOutcome {
            val cleanModel = model.trim()
            if (cleanModel.isEmpty()) throw IOException("模型名不能为空")
            val cleanUpstream = upstreamProvider.trim()
            val cleanProfile = profile?.trim()?.takeIf { it.isNotEmpty() }
            val cleanEffort = reasoningEffort?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            val socket = HermesSessionSocket(
                base = provider.baseUrl.trimEnd('/'),
                token = provider.apiKey,
                client = client,
                tokenResolver = HermesProvider.tokenResolver(context, provider, client),
            )
            try {
                val wire = socket.connect()
                if (storedSessionId.isNullOrBlank()) {
                    return withContext(NonCancellable) {
                        val createResult = wire.rpc("session.create", buildJsonObject {
                            put("source", "gui")
                            put(
                                if (wire.sessionAuthority) "request_id" else "idempotency_key",
                                "rikka-model-$draftId-${UUID.randomUUID()}",
                            )
                            cleanProfile?.let { put("profile", it) }
                            put("model", cleanModel)
                            if (cleanUpstream.isNotEmpty()) put("provider", cleanUpstream)
                            cleanEffort?.let {
                                put(if (wire.sessionAuthority) "reasoning" else "reasoning_effort", it)
                            }
                        })
                        val runtime = createResult.string("session_id")
                            ?: throw IOException("Hermes 响应缺少会话 ID")
                        onSessionCreated(createResult.string("stored_session_id") ?: runtime)
                        val info = createResult["info"] as? JsonObject
                        HermesModelSwitchOutcome(
                            applied = true,
                            model = info?.string("model") ?: cleanModel,
                            provider = info?.string("provider") ?: cleanUpstream.ifEmpty { null },
                        )
                    }
                }
                if (wire.sessionAuthority) {
                    val resumeReply = wire.rpc("session.resume", buildJsonObject {
                        put("session_id", storedSessionId)
                        put("omit_messages", true)
                        put("defer_history", true)
                        cleanProfile?.let { put("profile", it) }
                    })
                    val fence = fenceValuesFrom(resumeReply)
                    val payload = buildJsonObject {
                        put("model", cleanModel)
                        if (cleanUpstream.isNotEmpty()) put("provider", cleanUpstream)
                        cleanEffort?.let { put("reasoning", it) }
                        confirmToken?.trim()?.takeIf { it.isNotEmpty() }?.let { put("confirm", it) }
                    }
                    val result = mutateSessionWithRetry(
                        wire = wire,
                        sessionId = storedSessionId,
                        operation = "model",
                        payload = payload,
                        profile = cleanProfile,
                        expectedRevision = fence?.first ?: 0,
                        expectedGeneration = fence?.second ?: 0,
                    )
                    val needsConfirm = result.string("status") == "confirmation_required" ||
                        (result["confirm_required"] as? JsonPrimitive)?.booleanOrNull == true
                    if (needsConfirm) {
                        return HermesModelSwitchOutcome(
                            applied = false,
                            model = result.string("target_model") ?: cleanModel,
                            provider = result.string("target_provider") ?: cleanUpstream.ifEmpty { null },
                            confirmRequired = true,
                            confirmToken = result.string("confirm"),
                            confirmMessage = result.string("confirm_message") ?: result.string("warning"),
                        )
                    }
                    return HermesModelSwitchOutcome(
                        applied = true,
                        model = result.string("model") ?: cleanModel,
                        provider = result.string("provider") ?: cleanUpstream.ifEmpty { null },
                        deferred = result.string("status") == "deferred",
                        warning = result.string("warning"),
                    )
                }
                val runtimeId = resolveLegacyRuntimeIdOrResume(wire, storedSessionId, cleanProfile)
                val switchValue = buildString {
                    append(cleanModel)
                    if (cleanUpstream.isNotEmpty()) append(" --provider ").append(cleanUpstream)
                    append(" --session")
                    if (cleanEffort != null) append(" --reasoning ").append(cleanEffort)
                }
                val result = wire.rpc("config.set", buildJsonObject {
                    put("session_id", runtimeId)
                    put("key", "model")
                    put("value", switchValue)
                    if (confirmExpensiveModel) put("confirm_expensive_model", true)
                    cleanProfile?.let { put("profile", it) }
                })
                val needsConfirm = (result["confirm_required"] as? JsonPrimitive)?.booleanOrNull == true
                if (needsConfirm) {
                    return HermesModelSwitchOutcome(
                        applied = false,
                        model = result.string("value") ?: cleanModel,
                        provider = cleanUpstream.ifEmpty { null },
                        confirmRequired = true,
                        confirmMessage = result.string("confirm_message") ?: result.string("warning"),
                    )
                }
                return HermesModelSwitchOutcome(
                    applied = true,
                    model = result.string("value") ?: cleanModel,
                    provider = cleanUpstream.ifEmpty { null },
                    deferred = (result["deferred"] as? JsonPrimitive)?.booleanOrNull == true,
                    warning = result.string("warning"),
                )
            } finally {
                socket.close()
            }
        }

        /**
         * 将选中的推理强度档位写回 Hermes 会话：
         * - 尚未创建服务端会话的草稿：`session.create` 携带 `reasoning`（或旧协议 `reasoning_effort`）；
         * - 已有会话且 `session_authority`：走 `session.mutate operation=reasoning`（全局范围走 `config.set key=reasoning scope=global`）；
         * - 旧 TUI sidecar：走 `config.set key=reasoning`。
         */
        suspend fun applyReasoningEffort(
            context: Context,
            provider: ProviderSetting.Hermes,
            client: OkHttpClient,
            profile: String? = null,
            draftId: String?,
            storedSessionId: String?,
            onSessionCreated: ((String) -> Unit)? = null,
            effort: String,
            globalScope: Boolean = false,
        ): String {
            val cleanEffort = effort.trim().lowercase()
            if (cleanEffort !in HERMES_REASONING_EFFORT_VALUES) {
                throw IOException("不支持的推理强度档位：$effort")
            }
            val cleanProfile = profile?.trim()?.takeIf { it.isNotEmpty() }
            val socket = HermesSessionSocket(
                base = provider.baseUrl.trimEnd('/'),
                token = provider.apiKey,
                client = client,
                tokenResolver = HermesProvider.tokenResolver(context, provider, client),
            )
            try {
                val wire = socket.connect()
                if (!globalScope && storedSessionId.isNullOrBlank()) {
                    if (draftId == null || onSessionCreated == null) {
                        throw IOException("当前会话尚未初始化")
                    }
                    return withContext(NonCancellable) {
                        val createResult = wire.rpc("session.create", buildJsonObject {
                            put("source", "gui")
                            put(
                                if (wire.sessionAuthority) "request_id" else "idempotency_key",
                                "rikka-reasoning-$draftId-${UUID.randomUUID()}",
                            )
                            cleanProfile?.let { put("profile", it) }
                            put(if (wire.sessionAuthority) "reasoning" else "reasoning_effort", cleanEffort)
                        })
                        val runtime = createResult.string("session_id")
                            ?: throw IOException("Hermes 响应缺少会话 ID")
                        onSessionCreated(createResult.string("stored_session_id") ?: runtime)
                        cleanEffort
                    }
                }
                if (wire.sessionAuthority) {
                    val targetSession = storedSessionId?.takeIf { it.isNotBlank() }
                        ?: throw IOException("共享网关需要活跃会话才能修改推理强度")
                    val resumeReply = wire.rpc("session.resume", buildJsonObject {
                        put("session_id", targetSession)
                        put("omit_messages", true)
                        put("defer_history", true)
                        cleanProfile?.let { put("profile", it) }
                    })
                    if (globalScope) {
                        val result = wire.rpc("config.set", buildJsonObject {
                            put("session_id", targetSession)
                            put("key", "reasoning")
                            put("value", cleanEffort)
                            put("scope", "global")
                            cleanProfile?.let { put("profile", it) }
                        })
                        return result.string("value")?.trim()?.lowercase() ?: cleanEffort
                    }
                    val fence = fenceValuesFrom(resumeReply)
                    val result = mutateSessionWithRetry(
                        wire = wire,
                        sessionId = targetSession,
                        operation = "reasoning",
                        payload = buildJsonObject { put("effort", cleanEffort) },
                        profile = cleanProfile,
                        expectedRevision = fence?.first ?: 0,
                        expectedGeneration = fence?.second ?: 0,
                    )
                    return result.string("effort")?.trim()?.lowercase() ?: cleanEffort
                }
                val runtimeId = storedSessionId?.takeIf { it.isNotBlank() }?.let {
                    resolveLegacyRuntimeIdOrResume(wire, it, cleanProfile)
                }
                val result = wire.rpc("config.set", buildJsonObject {
                    runtimeId?.let { put("session_id", it) }
                    put("key", "reasoning")
                    put("value", cleanEffort)
                    put("scope", if (globalScope) "global" else "session")
                    cleanProfile?.let { put("profile", it) }
                })
                return result.string("value")?.trim()?.lowercase() ?: cleanEffort
            } finally {
                socket.close()
            }
        }

        private suspend fun resolveOptionalSessionIdForRead(
            wire: HermesSessionSocket.Wire,
            storedSessionId: String?,
            profile: String?,
        ): String? {
            val stored = storedSessionId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return if (wire.sessionAuthority) {
                try {
                    wire.rpc("session.resume", buildJsonObject {
                        put("session_id", stored)
                        put("omit_messages", true)
                        put("defer_history", true)
                        profile?.let { put("profile", it) }
                    })
                    stored
                } catch (_: IOException) {
                    null
                }
            } else {
                try {
                    (wire.rpc("session.active_list", buildJsonObject {
                        profile?.let { put("profile", it) }
                    })["sessions"] as? JsonArray)
                        ?.filterIsInstance<JsonObject>()
                        ?.singleOrNull { it.string("session_key") == stored }
                        ?.string("id")
                } catch (_: IOException) {
                    null
                }
            }
        }

        private suspend fun resolveLegacyRuntimeIdOrResume(
            wire: HermesSessionSocket.Wire,
            storedSessionId: String,
            profile: String?,
        ): String {
            val active = (wire.rpc("session.active_list", buildJsonObject {
                profile?.let { put("profile", it) }
            })["sessions"] as? JsonArray)
                ?.filterIsInstance<JsonObject>()
                ?.singleOrNull { it.string("session_key") == storedSessionId }
                ?.string("id")
            if (active != null) return active
            val resumed = wire.rpc("session.resume", buildJsonObject {
                put("session_id", storedSessionId)
                put("omit_messages", true)
                put("defer_history", true)
                profile?.let { put("profile", it) }
            })
            return resumed.string("session_id") ?: throw IOException("Hermes 会话恢复失败")
        }

        /**
         * 对已落盘会话创建整会话分支（`session.branch_stored`），不经客户端转发历史；
         * 若服务端启用 `session_authority`，优先尝试 `session.mutate operation=branch`
         *（可选 `title` / `throughMessageId`），网关未暴露 `session.mutate`（`-32601`）时回退到 `session.branch_stored`。
         */
        suspend fun branchStoredSession(
            context: Context,
            provider: ProviderSetting.Hermes,
            client: OkHttpClient,
            parentSessionId: String,
            profile: String? = null,
            title: String? = null,
            throughMessageId: Long? = null,
            source: String = "gui",
            cwd: String? = null,
            cols: Int? = null,
            idempotencyKey: String = "rikka-branch-stored-${UUID.randomUUID()}",
        ): HermesBranchResult {
            val cleanParent = parentSessionId.trim()
            require(cleanParent.isNotEmpty()) { "parentSessionId 不能为空" }
            if (throughMessageId != null) {
                require(throughMessageId > 0L) { "throughMessageId 必须大于 0" }
            }
            val cleanProfile = profile?.trim()?.takeIf { it.isNotEmpty() }
            val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            val socket = HermesSessionSocket(
                base = provider.baseUrl.trimEnd('/'),
                token = provider.apiKey,
                client = client,
                tokenResolver = HermesProvider.tokenResolver(context, provider, client),
            )
            try {
                val wire = socket.connect()
                if (wire.sessionAuthority) {
                    try {
                        val snapshot = wire.rpc("session.resume", buildJsonObject {
                            put("session_id", cleanParent)
                            put("omit_messages", true)
                            put("defer_history", true)
                            cleanProfile?.let { put("profile", it) }
                        })
                        val fence = fenceValuesFrom(snapshot)
                        val payload = buildJsonObject {
                            cleanTitle?.let { put("title", it) }
                            throughMessageId?.let { put("through_message_id", it) }
                        }
                        val mutated = mutateSessionWithRetry(
                            wire = wire,
                            sessionId = cleanParent,
                            operation = "branch",
                            payload = payload,
                            profile = cleanProfile,
                            expectedRevision = fence?.first ?: 0,
                            expectedGeneration = fence?.second ?: 0,
                        )
                        return parseBranchResult(
                            result = mutated,
                            fallbackParent = cleanParent,
                            fallbackTitle = cleanTitle,
                        )
                    } catch (e: HermesRpcException) {
                        if (e.code != -32601L) throw e
                    }
                }
                val result = wire.rpc("session.branch_stored", buildJsonObject {
                    put("parent_session_id", cleanParent)
                    cleanProfile?.let { put("profile", it) }
                    cols?.let { put("cols", it) }
                    source.takeIf { it.isNotBlank() }?.let { put("source", it) }
                    cwd?.takeIf { it.isNotBlank() }?.let { put("cwd", it) }
                    idempotencyKey.takeIf { it.isNotBlank() }?.let { put("idempotency_key", it) }
                })
                return parseBranchResult(
                    result = result,
                    fallbackParent = cleanParent,
                    fallbackTitle = cleanTitle,
                )
            } finally {
                socket.close()
            }
        }

        suspend fun moveSessionToWorkspace(
            context: Context,
            provider: ProviderSetting.Hermes,
            client: OkHttpClient,
            profile: String?,
            sessionId: String,
            cwd: String,
        ) {
            val socket = HermesSessionSocket(
                base = provider.baseUrl.trimEnd('/'),
                token = provider.apiKey,
                client = client,
                tokenResolver = HermesProvider.tokenResolver(context, provider, client),
            )
            try {
                val wire = socket.connect()
                if (!wire.sessionAuthority) throw IOException("Hermes session authority is unavailable")
                val snapshot = wire.rpc("session.resume", buildJsonObject {
                    put("session_id", sessionId)
                    put("omit_messages", true)
                    put("defer_history", true)
                    profile?.let { put("profile", it) }
                })
                val fence = fenceValuesFrom(snapshot)
                    ?: throw IOException("Hermes did not return the session revision")
                val generation = fence.second
                    ?: throw IOException("Hermes did not return the execution generation")
                mutateSessionWithRetry(
                    wire = wire,
                    sessionId = sessionId,
                    operation = "workspace",
                    payload = buildJsonObject { put("cwd", cwd) },
                    profile = profile,
                    expectedRevision = fence.first,
                    expectedGeneration = generation,
                )
            } finally {
                socket.close()
            }
        }

        private suspend fun mutateSessionWithRetry(
            wire: HermesSessionSocket.Wire,
            sessionId: String,
            operation: String,
            payload: JsonObject,
            profile: String?,
            expectedRevision: Int,
            expectedGeneration: Int?,
        ): JsonObject {
            fun frame(revision: Int, generation: Int?) = buildJsonObject {
                put("session_id", sessionId)
                val uuid = UUID.randomUUID()
                val requestId = if (operation == "workspace") "move-to-project:$uuid" else uuid.toString().replace("-", "")
                put("request_id", requestId)
                put("operation", operation)
                put("expected_revision", revision)
                generation?.let { put("expected_generation", it) }
                put("payload", payload)
                profile?.let { put("profile", it) }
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

        private fun parsePromptSubmitResult(result: JsonObject): HermesPromptSubmitResult {
            val survivorUserRowIds = (result["survivor_user_row_ids"] as? JsonArray)?.map { element ->
                (element as? JsonPrimitive)?.takeIf { it != JsonNull }?.longOrNull?.takeIf { it > 0L }
            }
            val survivorRowIdMap = (result["survivor_row_id_map"] as? JsonObject)?.mapValues { (_, value) ->
                (value as? JsonPrimitive)?.takeIf { it != JsonNull }?.longOrNull?.takeIf { it > 0L }
            }
            return HermesPromptSubmitResult(
                status = result.string("status"),
                voiceStopped = (result["voice_stopped"] as? JsonPrimitive)?.booleanOrNull,
                userRowId = (result["user_row_id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L },
                survivorUserRowIds = survivorUserRowIds,
                survivorRowIdMap = survivorRowIdMap,
                turnIsolation = (result["turn_isolation"] as? JsonPrimitive)?.booleanOrNull,
                admissionId = result.string("admission_id"),
                forwarded = (result["forwarded"] as? JsonPrimitive)?.booleanOrNull,
            )
        }

        private fun parsePersistedTurn(raw: JsonObject?): HermesPersistedTurn? {
            if (raw == null) return null
            val rowIds = (raw["row_ids"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.longOrNull?.takeIf { id -> id > 0L } }
            val userRowIds = (raw["user_row_ids"] as? JsonArray)?.mapNotNull {
                (it as? JsonPrimitive)?.longOrNull?.takeIf { id -> id > 0L }
            }
            val userRowId = (raw["user_row_id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L }
                ?: userRowIds?.lastOrNull()
            val finalAssistantRowId = (raw["final_assistant_row_id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L }
            val complete = (raw["complete"] as? JsonPrimitive)?.booleanOrNull == true
            if (rowIds.isEmpty() && userRowId == null && finalAssistantRowId == null && userRowIds == null) return null
            return HermesPersistedTurn(
                rowIds = rowIds,
                complete = complete,
                userRowId = userRowId,
                finalAssistantRowId = finalAssistantRowId,
                userRowIds = userRowIds,
            )
        }

        private fun parseBranchResult(
            result: JsonObject,
            fallbackParent: String? = null,
            fallbackTitle: String? = null,
            localAttachment: (String) -> UIMessagePart? = { null },
        ): HermesBranchResult {
            val branchedId = result.string("branched_session_id")
            if (branchedId != null) {
                return HermesBranchResult(
                    sessionId = branchedId,
                    storedSessionId = branchedId,
                    title = result.string("title") ?: fallbackTitle,
                    parent = result.string("session_id") ?: fallbackParent,
                    messageCount = (result["copied_messages"] as? JsonPrimitive)?.intOrNull ?: 0,
                    messagesOmitted = true,
                    messages = emptyList(),
                )
            }
            val runtimeId = result.string("session_id")
                ?: throw IOException("Hermes 分支响应缺少 session_id")
            val storedId = result.string("stored_session_id") ?: runtimeId
            val omitted = (result["messages_omitted"] as? JsonPrimitive)?.booleanOrNull == true
            val messages = if (omitted || result["messages"] !is JsonArray) {
                emptyList()
            } else {
                decodeHermesHistory(
                    snapshot = result,
                    sessionKey = storedId,
                    localAttachment = localAttachment,
                )
            }
            return HermesBranchResult(
                sessionId = runtimeId,
                storedSessionId = storedId,
                title = result.string("title") ?: fallbackTitle,
                parent = result.string("parent") ?: fallbackParent,
                messageCount = (result["message_count"] as? JsonPrimitive)?.intOrNull ?: messages.size,
                messagesOmitted = omitted,
                messages = messages,
            )
        }

        private fun parseModelOptionsResult(result: JsonObject): HermesModelOptionsResult {
            val rows = (result["providers"] as? JsonArray)
                ?: throw IOException("Hermes model.options 响应缺少 providers 列表")
            val providers = rows.filterIsInstance<JsonObject>().mapNotNull { row ->
                val slug = row.string("slug") ?: return@mapNotNull null
                val name = row.string("name") ?: slug
                val models = (row["models"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.trim() }
                    .filter { it.isNotEmpty() }
                val aliases = (row["aliases"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.trim() }
                    .filter { it.isNotEmpty() }
                val featured = (row["featured_models"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.trim() }
                    .filter { it.isNotEmpty() }
                val unavailable = (row["unavailable_models"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
                val capsObj = row["capabilities"] as? JsonObject
                val capabilities = buildMap {
                    capsObj?.forEach { (modelName, el) ->
                        val obj = el as? JsonObject ?: return@forEach
                        put(
                            modelName,
                            HermesModelCapability(
                                fast = (obj["fast"] as? JsonPrimitive)?.booleanOrNull == true,
                                ultrafast = (obj["ultrafast"] as? JsonPrimitive)?.booleanOrNull == true,
                                daybreak = (obj["daybreak"] as? JsonPrimitive)?.booleanOrNull == true,
                                reasoning = (obj["reasoning"] as? JsonPrimitive)?.booleanOrNull != false,
                                canDisableReasoning = (obj["can_disable_reasoning"] as? JsonPrimitive)?.booleanOrNull,
                            ),
                        )
                    }
                }
                val pricingObj = row["pricing"] as? JsonObject
                val pricing = buildMap {
                    pricingObj?.forEach { (modelName, el) ->
                        val obj = el as? JsonObject ?: return@forEach
                        put(
                            modelName,
                            HermesModelPricing(
                                input = obj.string("input").orEmpty(),
                                output = obj.string("output").orEmpty(),
                                cache = obj.string("cache"),
                                free = (obj["free"] as? JsonPrimitive)?.booleanOrNull == true,
                            ),
                        )
                    }
                }
                HermesModelOptionProvider(
                    slug = slug,
                    name = name,
                    models = models,
                    totalModels = (row["total_models"] as? JsonPrimitive)?.intOrNull,
                    isCurrent = (row["is_current"] as? JsonPrimitive)?.booleanOrNull == true,
                    isUserDefined = (row["is_user_defined"] as? JsonPrimitive)?.booleanOrNull == true,
                    aliases = aliases,
                    authenticated = (row["authenticated"] as? JsonPrimitive)?.booleanOrNull,
                    warning = row.string("warning"),
                    featuredModels = featured,
                    unavailableModels = unavailable,
                    capabilities = capabilities,
                    pricing = pricing,
                )
            }
            return HermesModelOptionsResult(
                providers = providers,
                model = result.string("model").orEmpty(),
                provider = result.string("provider").orEmpty(),
            )
        }

        private const val TAG = "HermesGateway"
        internal const val DEFAULT_TICKET_TIMEOUT_MS = 15_000L
        internal const val DEFAULT_CONNECT_TIMEOUT_MS = 30_000L
        private const val DEFAULT_INTERRUPT_TIMEOUT_MS = 8_000L
        private const val PROCESS_LIST_TIMEOUT_MS = 5_000L
        private const val PROCESS_KILL_TIMEOUT_MS = 30_000L
        internal const val ATTACHMENT_UPLOAD_TIMEOUT_MS = 300_000L
        internal const val ATTACHMENT_CONTROL_TIMEOUT_MS = 60_000L
        internal const val ATTACHMENT_SUBMIT_ACK_TIMEOUT_MS = 120_000L
        private const val ATTACHMENT_QUEUE_PROBE_TIMEOUT_MS = 3_000L
        private const val ATTACHMENT_QUEUE_RETRY_WINDOW_MS = 30_000L
        private const val MAX_ATTACHMENT_QUEUE_ATTEMPTS = 2
        private const val DEFAULT_ANSWER_ACK_TIMEOUT_MS = 10_000L
        const val DEFAULT_CLARIFY_TIMEOUT_MS = 3 * 60 * 1000L
        private const val DEFAULT_RETRY_BASE_DELAY_MS = 1_000L
        private const val DEFAULT_WS_PING_INTERVAL_MS = 25_000L
        private const val MAX_RETRY_BACKOFF_MS = 15_000L
        private const val MAX_SETTLED_OUTCOMES = 64

        private val DEFAULT_APPROVAL_CHOICES = JsonArray(
            listOf("once", "session", "always", "deny").map(::JsonPrimitive),
        )

        internal val httpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()

        internal val ticketHttpClient = httpClient.newBuilder()
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .pingInterval(0, TimeUnit.SECONDS)
            .build()

        internal fun ticketClient(base: OkHttpClient): OkHttpClient = base.newBuilder()
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()

        internal fun webSocketClient(base: OkHttpClient): OkHttpClient = base.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(
                base.pingIntervalMillis.takeIf { it > 0 }?.toLong() ?: DEFAULT_WS_PING_INTERVAL_MS,
                TimeUnit.MILLISECONDS,
            )
            .build()

        internal fun effectiveTicketTimeoutMs(base: OkHttpClient): Long =
            maxOf(DEFAULT_TICKET_TIMEOUT_MS, base.connectTimeoutMillis.toLong())

        internal fun effectiveConnectTimeoutMs(base: OkHttpClient): Long =
            maxOf(DEFAULT_CONNECT_TIMEOUT_MS, base.connectTimeoutMillis.toLong())

        private val pendingRequests = MutableStateFlow<Map<RequestKey, HermesAsk>>(emptyMap())
        val pending = pendingRequests.asStateFlow()
    }

    private class SessionInvalidatedException(message: String) : IOException(message)

    private class WatcherHandle(val retryLimit: Int?) {
        val outcome = CompletableDeferred<Throwable?>()
        var failures = 0
    }

    private sealed interface RecoveryEvent {
        data class TurnResumed(val turn: ResumedTurn) : RecoveryEvent
        data class TranscriptRebuilt(val snapshot: HermesTranscriptSnapshot) : RecoveryEvent
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val base = baseUrl.trimEnd('/')
    private val connectionKey = connectionKeyOverride ?: HermesProvider.sessionKey(base, token)
    private val connectionMutex = Mutex()
    private val submissionMutex = Mutex()
    private val stateLock = Any()
    private var attachmentQueueStorage: SharedPreferences? = null
    private val attachmentQueues = mutableMapOf<String, Set<String>?>()
    private val attachmentQueueAttempts = mutableMapOf<String, Pair<Long, Int>>()
    private val unsupportedAttachmentQueueMethods = mutableSetOf<String>()
    private val watcherExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        logWarn("Uncaught watcher error for $conversationId: ${throwable.message}")
    }
    private val watcherScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + watcherExceptionHandler)
    private val disconnectedApprovals = mutableSetOf<RequestState>()
    private val recoveryEventsChannel = Channel<RecoveryEvent>(Channel.UNLIMITED)

    class ResumedTurn internal constructor(
        val chunks: Flow<StreamChunk>,
        private val onCancelBeforeCollect: suspend () -> Unit,
        private val onAbandonBeforeCollect: (Throwable) -> Unit,
        private val onAwaitPersistedTurn: suspend () -> HermesPersistedTurn? = { null },
    ) {
        suspend fun cancelBeforeCollect() = onCancelBeforeCollect()
        fun abandonBeforeCollect(cause: Throwable) = onAbandonBeforeCollect(cause)
        suspend fun awaitPersistedTurn(): HermesPersistedTurn? = onAwaitPersistedTurn()
    }

    private var connection: Connection? = null
    private var turn: Turn? = null
    private var storedSessionId = initialStoredId
    private var lastSeenSeq: Long = initialReplayState.lastSeenSeq.coerceAtLeast(0L)
    private var replayEpoch: String? = initialReplayState.replayEpoch?.takeIf { it.isNotBlank() }
    private var watermarkSessionId: String? = initialReplayState.runtimeSessionId?.takeIf { it.isNotBlank() }
    private var lastTurnEnded = false
    private var hasTranscriptSnapshotObserver = false
    private var closed = false
    private var watcherJob: Job? = null
    private val watchers = mutableSetOf<WatcherHandle>()
    private var hasConnectedOnce = false
    data class HermesBtwResult(
        val taskId: String,
        val question: String,
        val answer: String,
    )

    private val btwWaiters = mutableMapOf<String, CompletableDeferred<HermesBtwResult>>()
    private val earlyBtwResults = LinkedHashMap<String, HermesBtwResult>()

    private val _connectionState = MutableStateFlow(HermesConnectionState.IDLE)
    val connectionState: StateFlow<HermesConnectionState> = _connectionState.asStateFlow()
    private val _sessionMetrics = MutableStateFlow<HermesSessionMetrics?>(null)
    val sessionMetrics: StateFlow<HermesSessionMetrics?> = _sessionMetrics.asStateFlow()
    private val _todoState = MutableStateFlow<HermesTodoState?>(null)
    val todoState: StateFlow<HermesTodoState?> = _todoState.asStateFlow()
    private val _processRefreshVersion = MutableStateFlow(0L)
    val processRefreshVersion: StateFlow<Long> = _processRefreshVersion.asStateFlow()
    val isTurnActive: Boolean get() = synchronized(stateLock) { turn != null }
    val currentStoredSessionId: String?
        get() = synchronized(stateLock) { storedSessionId }

    fun requestProcessRefresh() {
        _processRefreshVersion.update { it + 1 }
    }

    internal fun currentReplayState(): HermesReplayState = synchronized(stateLock) {
        HermesReplayState(
            lastSeenSeq = lastSeenSeq,
            replayEpoch = replayEpoch,
            runtimeSessionId = watermarkSessionId,
        )
    }

    private fun logInfo(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    private fun logWarn(message: String) {
        runCatching { Log.w(TAG, message) }
    }

    private fun persistReplayStateLocked() {
        if (ephemeral) return
        val snapshot = HermesReplayState(
            lastSeenSeq = lastSeenSeq,
            replayEpoch = replayEpoch,
            runtimeSessionId = watermarkSessionId,
        )
        runCatching { saveReplayState(snapshot) }
    }

    /**
     * 同步服务端 replay_epoch。若 epoch 发生变化（网关重启），立即清空本地水位并持久化。
     * 返回 true 表示发生了 epoch 变更并已重置水位。
     */
    private fun adoptReplayEpochLocked(incoming: String?): Boolean {
        val normalized = incoming?.takeIf { it.isNotBlank() } ?: return false
        val previous = replayEpoch
        if (previous == normalized) return false
        replayEpoch = normalized
        if (previous != null) {
            lastSeenSeq = 0L
            watermarkSessionId = null
            persistReplayStateLocked()
            logInfo("replay_epoch changed ($previous -> $normalized), cleared seq watermark for $conversationId")
            return true
        }
        persistReplayStateLocked()
        return false
    }

    private fun resetWatermarkLocked(newSeq: Long = 0L, runtimeSid: String? = null) {
        val clamped = newSeq.coerceAtLeast(0L)
        if (lastSeenSeq == clamped && watermarkSessionId == runtimeSid) return
        lastSeenSeq = clamped
        watermarkSessionId = runtimeSid
        persistReplayStateLocked()
    }

    private fun advanceWatermarkLocked(seq: Long, runtimeSid: String?): Boolean {
        if (seq <= lastSeenSeq) return false
        lastSeenSeq = seq
        if (!runtimeSid.isNullOrBlank()) {
            watermarkSessionId = runtimeSid
        }
        persistReplayStateLocked()
        return true
    }

    suspend fun ensureConnected() {
        connectIfNeeded() ?: throw IOException("Hermes 连接已关闭")
    }

    private suspend fun connectIfNeeded(): Connection? {
        connectionMutex.withLock {
            val (existing, storedId) = synchronized(stateLock) {
                if (closed) return null
                val readyConn = connection?.takeIf {
                    it.ready.isCompleted && !it.ready.isCancelled && !it.disconnected.isCompleted
                }
                readyConn to storedSessionId
            }
            if (existing != null) return existing
            if (storedId == null) {
                return openConnection("session.create", null)
            }
            return try {
                openConnection(
                    method = "session.resume",
                    storedId = storedId,
                )
            } catch (e: SessionInvalidatedException) {
                if (sharedSocket != null) throw e
                invalidateStoredSession(e)
                if (synchronized(stateLock) { closed }) return null
                openConnection("session.create", null)
            }
        }
    }

    private fun createSessionParams(): JsonObject = buildJsonObject {
        put("source", "gui")
        profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
    }

    private fun resumeSessionParams(storedId: String, includeMessages: Boolean): JsonObject = buildJsonObject {
        put("source", "gui")
        put("session_id", storedId)
        put("omit_messages", !includeMessages)
        put("defer_history", !includeMessages)
        profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
    }

    /** truncated 兜底全量重建：不带 omit_messages / defer_history，让服务端返回完整会话历史。 */
    private fun fullResumeSessionParams(storedId: String, displayProjection: Boolean = false): JsonObject = buildJsonObject {
        put("source", "gui")
        put("session_id", storedId)
        if (displayProjection) put("display_projection", true)
        profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
    }

    private fun ingestSessionMetaLocked(data: JsonObject) {
        (data["info"] as? JsonObject)?.let { info ->
            _sessionMetrics.value = mergeHermesSessionMetrics(_sessionMetrics.value, info)
        }
        if (data["usage"] is JsonObject) {
            _sessionMetrics.value = mergeHermesSessionMetrics(_sessionMetrics.value, data)
        }
        (data["todo_state"] as? JsonObject)?.let { todo ->
            _todoState.value = mergeHermesTodoState(_todoState.value, todo)
        }
    }

    private fun invalidateStoredSession(cause: Throwable) {
        val shouldClear = synchronized(stateLock) {
            val hadId = storedSessionId != null
            storedSessionId = null
            lastSeenSeq = 0L
            replayEpoch = null
            watermarkSessionId = null
            lastTurnEnded = false
            persistReplayStateLocked()
            failTurn(IOException("Hermes 会话已失效，已重建新会话", cause))
            hadId
        }
        if (shouldClear) {
            runCatching { saveSessionId(null) }
        }
    }

    /**
     * 订阅唯一的连接保活循环。多个调用方（页面恢复 + 活跃轮次）共享同一个 watcherJob，
     * 避免并发抢占 connectionMutex 和重复取票。
     */
    suspend fun watchConnection(retryLimit: Int? = null) {
        val handle = WatcherHandle(retryLimit)
        val registered = synchronized(stateLock) {
            if (closed) return
            watchers.add(handle)
            ensureWatcherLocked()
            true
        }
        if (!registered) return
        try {
            val error = handle.outcome.await() ?: return
            throw error
        } finally {
            val jobToCancel = synchronized(stateLock) {
                watchers.remove(handle)
                if (watchers.isEmpty()) {
                    val job = watcherJob
                    watcherJob = null
                    job
                } else {
                    null
                }
            }
            jobToCancel?.cancel()
        }
    }

    suspend fun collectResumedTurns(
        onTranscriptSnapshot: ((HermesTranscriptSnapshot) -> Unit)? = null,
        collector: (ResumedTurn) -> Unit,
    ) {
        if (onTranscriptSnapshot != null) {
            synchronized(stateLock) { hasTranscriptSnapshotObserver = true }
        }
        try {
            for (event in recoveryEventsChannel) {
                when (event) {
                    is RecoveryEvent.TranscriptRebuilt -> onTranscriptSnapshot?.invoke(event.snapshot)
                    is RecoveryEvent.TurnResumed -> collector(event.turn)
                }
            }
        } finally {
            if (onTranscriptSnapshot != null) {
                synchronized(stateLock) { hasTranscriptSnapshotObserver = false }
            }
        }
    }

    private fun ensureWatcherLocked() {
        if (closed || watchers.isEmpty()) return
        if (watcherJob?.isActive == true) return
        watcherJob = watcherScope.launch {
            runWatcherLoop()
        }
    }

    private suspend fun runWatcherLoop() {
        val myJob = currentCoroutineContext()[Job]
        var backoffStep = 0
        var fatalError: Throwable? = null
        try {
            while (currentCoroutineContext().isActive) {
                val current = try {
                    connectIfNeeded() ?: return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: HermesAuthException) {
                    fatalError = e
                    synchronized(stateLock) {
                        if (!closed) _connectionState.value = HermesConnectionState.DISCONNECTED
                        watchers.forEach { it.outcome.complete(e) }
                        watchers.clear()
                    }
                    return
                } catch (e: IOException) {
                    backoffStep++
                    val shouldContinue = synchronized(stateLock) {
                        val iterator = watchers.iterator()
                        while (iterator.hasNext()) {
                            val watcher = iterator.next()
                            watcher.failures++
                            if (watcher.retryLimit != null && watcher.failures >= watcher.retryLimit) {
                                iterator.remove()
                                watcher.outcome.complete(e)
                            }
                        }
                        watchers.isNotEmpty() && !closed
                    }
                    if (!shouldContinue) return
                    delay(minOf(retryBaseDelayMs * (backoffStep + 1), MAX_RETRY_BACKOFF_MS))
                    continue
                } catch (e: Throwable) {
                    fatalError = e
                    synchronized(stateLock) {
                        watchers.forEach { it.outcome.complete(e) }
                        watchers.clear()
                    }
                    return
                }
                backoffStep = 0
                synchronized(stateLock) {
                    watchers.forEach { it.failures = 0 }
                }
                current.disconnected.await()
                val shouldContinue = synchronized(stateLock) { watchers.isNotEmpty() && !closed }
                if (!shouldContinue) return
                delay(retryBaseDelayMs)
            }
        } finally {
            synchronized(stateLock) {
                if (watcherJob === myJob) {
                    watcherJob = null
                    if (fatalError == null && watchers.isNotEmpty() && !closed) ensureWatcherLocked()
                }
            }
        }
    }

    private suspend fun openConnection(
        method: String,
        storedId: String?,
    ): Connection? {
        synchronized(stateLock) {
            if (closed) return null
            _connectionState.value = if (hasConnectedOnce) {
                HermesConnectionState.RECONNECTING
            } else {
                HermesConnectionState.CONNECTING
            }
        }
        val wire = try {
            sharedSocket?.connect()
        } catch (e: Exception) {
            synchronized(stateLock) {
                if (!closed && connection == null) {
                    _connectionState.value = if (watchers.isNotEmpty()) {
                        HermesConnectionState.RECONNECTING
                    } else {
                        HermesConnectionState.DISCONNECTED
                    }
                }
            }
            throw e
        }
        val request = if (wire == null) {
            try {
                socketRequest(base, token, ticketCallFactory, ticketTimeoutMs, tokenResolver)
            } catch (e: Exception) {
                synchronized(stateLock) {
                    if (!closed && connection == null) {
                        _connectionState.value = if (watchers.isNotEmpty()) {
                            HermesConnectionState.RECONNECTING
                        } else {
                            HermesConnectionState.DISCONNECTED
                        }
                    }
                }
                throw e
            }
        } else {
            null
        }
        val current = synchronized(stateLock) {
            if (closed) return null
            Connection(method, storedId).also {
                connection = it
                if (wire != null) {
                    it.attach(wire)
                } else {
                    it.socket = webSocketFactory.newWebSocket(checkNotNull(request), it)
                }
            }
        }
        try {
            withTimeoutOrNull(connectTimeoutMs) { current.ready.await() }
                ?: throw IOException("连接 Hermes 网关超时")
        } catch (e: Exception) {
            synchronized(stateLock) { current.disconnect(e) }
            throw e
        }
        return current
    }

    private inner class Connection(
        private val sessionMethod: String,
        private val resumeId: String?,
    ) : WebSocketListener() {
        val ready = CompletableDeferred<Unit>()
        val disconnected = CompletableDeferred<Unit>()
        var socket: WebSocket? = null
        private var link: HermesSessionSocket.Link? = null
        private val authoritativeResume = sharedSocket != null && resumeId != null && turn == null && !deferInitialHistory
        private var serverSnapshot: JsonObject? = null
        private var deferredMessageCount: Int? = null
        private var deferredSnapshotEmitted = false

        private var sessionId: String? = null
        private var nextId = 10L
        private var executionGeneration: JsonPrimitive? = null
        private var canonical = false
        private var sessionAuthority = false
        private var initialResumeOmittedMessages = false
        private var replayingEvents = authoritativeResume
        private var requestedLastSeen = 0L
        private var truncatedRebuildPerformed = false
        private var truncatedSnapshotMessages: List<HermesTranscriptMessage> = emptyList()
        private var pendingTruncatedOpenRequests: JsonArray? = null
        private val parkedLiveEvents = mutableListOf<JsonObject>()
        private var resumedRunning: Boolean? = null
        private var resumedFinalText: String? = null
        private var sawLiveEventDuringResume = false
        private var sawLiveEventAfterFullResume = false
        private var justFinishedTurn = false
        private val requests = mutableMapOf<JsonPrimitive, RequestState>()
        private val replies = mutableMapOf<Long, CompletableDeferred<JsonObject>>()
        private val approvalReplies = mutableMapOf<Long, RequestState>()
        private val settledDuringResume = mutableSetOf<JsonPrimitive>()
        private val settledOutcomes = LinkedHashMap<JsonPrimitive, HermesAnswerResult>()

        fun attach(wire: HermesSessionSocket.Wire) {
            try {
                link = wire.attach(
                    storedId = resumeId,
                    onFrame = ::receive,
                    onClosed = { cause -> synchronized(stateLock) { disconnect(cause) } },
                )
                beginSession(wire.readyFrame)
            } catch (e: IOException) {
                disconnect(e)
            }
        }

        private fun sendFrame(frame: JsonObject): Boolean =
            link?.send(frame) ?: (socket?.send(frame.toString()) == true)

        override fun onMessage(webSocket: WebSocket, text: String) {
            val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
            receive(obj)
        }

        private fun receive(obj: JsonObject) {
            synchronized(stateLock) {
                if (connection !== this) return
                try {
                    val method = obj.string("method")
                    val id = obj.requestId("id")
                    when {
                        method != null && id != null -> handleServerRequest(id, method, obj["params"])
                        method == "event" -> handleEvent(obj["params"] as? JsonObject ?: return)
                        else -> handleReply(obj)
                    }
                } catch (e: IOException) {
                    disconnect(e)
                }
            }
        }

        private fun handleServerRequest(id: JsonPrimitive, method: String, rawParams: JsonElement?) {
            val params = rawParams as? JsonObject
            val error = when {
                ephemeral -> -32601 to "Server requests disabled"
                method != "approval" && method != "clarify" -> -32601 to "Unsupported server request"
                params == null -> -32602 to "Invalid request parameters"
                sessionId != null && !matchesSession(params.string("session_id")) ->
                    4404 to "No active chat for this request"
                else -> null
            }
            if (error != null) {
                replyToRequest(id, "error", buildJsonObject {
                    put("code", error.first)
                    put("message", error.second)
                })
                return
            }
            val validParams = checkNotNull(params)
            validParams.requestId("execution_generation")?.let { executionGeneration = it }
            justFinishedTurn = false
            lastTurnEnded = false
            val normalized = normalizeApprovalParams(method, validParams, id)
            registerRequest(id, method, normalized)
            if (turn == null && ready.isCompleted) ensureResumedTurn()
        }

        private fun registerOpenRequests(openRequests: JsonArray?) {
            openRequests.orEmpty().filterIsInstance<JsonObject>().forEach { entry ->
                val requestId = entry.requestId("id")
                    ?: entry.requestId("prompt_id")
                    ?: entry.requestId("request_id")
                    ?: return@forEach
                val method = entry.string("method") ?: return@forEach
                if (method != "approval" && method != "clarify") return@forEach
                val rawParams = entry["params"] as? JsonObject ?: buildJsonObject {}
                val enriched = buildJsonObject {
                    rawParams.forEach { (key, value) -> put(key, value) }
                    if (rawParams.requestId("prompt_id") == null) {
                        entry.requestId("prompt_id")?.let { put("prompt_id", it) }
                    }
                    if (rawParams.requestId("request_id") == null) {
                        entry.requestId("request_id")?.let { put("request_id", it) }
                    }
                    if (rawParams["execution_generation"].unlessNull() == null) {
                        entry["execution_generation"].unlessNull()?.let { put("execution_generation", it) }
                    }
                }
                val extraIds = listOfNotNull(
                    entry.requestId("prompt_id"),
                    entry.requestId("request_id"),
                )
                registerRequest(
                    requestId,
                    method,
                    normalizeApprovalParams(method, enriched, requestId),
                    extraIds = extraIds,
                )
            }
        }

        private fun registerRequest(
            id: JsonPrimitive,
            method: String,
            params: JsonObject,
            viaRpc: Boolean = false,
            extraIds: List<JsonPrimitive> = emptyList(),
        ) {
            if (ephemeral) return
            val candidateIds = buildList {
                add(id)
                params.requestId("prompt_id")?.let { if (it !in this) add(it) }
                params.requestId("request_id")?.let { if (it !in this) add(it) }
                extraIds.forEach { if (it !in this) add(it) }
            }
            if (candidateIds.any { it in settledDuringResume }) return
            val existing = findRequest(candidateIds)
            if (existing != null) {
                existing.addAliases(candidateIds)
                if (disconnectedApprovals.remove(existing)) requests[existing.ask.id] = existing
                existing.turn?.startRequest(existing)
                return
            }
            val now = System.currentTimeMillis()
            val expiresAt = if (method == "clarify") {
                val effectiveTimeoutMs = resolveClarifyTimeoutMs(params, clarifyTimeoutMs)
                now + effectiveTimeoutMs
            } else {
                null
            }
            val ask = HermesAsk(
                id = id,
                method = method,
                params = params,
                conversationId = conversationId,
                connectionKey = connectionKey,
                respond = ::answer,
                createdAtEpochMs = now,
                expiresAtEpochMs = expiresAt,
            )
            val request = RequestState(ask, viaRpc, turn, candidateIds)
            requests[id] = request
            request.turn?.startRequest(request)
            pendingRequests.update { it + (ask.key to ask) }
            if (expiresAt != null) {
                val delayMs = (expiresAt - now).coerceAtLeast(0L) + 250L
                request.expiryJob = watcherScope.launch {
                    delay(delayMs)
                    expireClarifyRequest(request, null)
                }
            }
        }

        private fun findRequest(candidateIds: List<JsonPrimitive>): RequestState? =
            candidateIds.firstNotNullOfOrNull { requests[it] }
                ?: requests.values.firstOrNull { existing -> existing.allIds().any { it in candidateIds } }
                ?: disconnectedApprovals.firstOrNull { existing -> existing.allIds().any { it in candidateIds } }

        private fun findRequest(id: JsonPrimitive): RequestState? =
            requests[id] ?: requests.values.firstOrNull { id in it.allIds() }
                ?: disconnectedApprovals.firstOrNull { id in it.allIds() }

        private fun normalizeApprovalParams(
            method: String,
            params: JsonObject,
            fallbackId: JsonPrimitive,
        ): JsonObject {
            if (method != "approval") return params
            val nestedParams = params["params"] as? JsonObject
            val merged = if (nestedParams != null) {
                buildJsonObject {
                    nestedParams.forEach { (key, value) -> put(key, value) }
                    params.forEach { (key, value) ->
                        if (key != "params") put(key, value)
                    }
                }
            } else {
                params
            }
            return buildJsonObject {
                merged.forEach { (key, value) -> put(key, value) }
                val hasPromptId = merged.requestId("prompt_id") != null
                if (!hasPromptId && canonical) {
                    put("prompt_id", fallbackId)
                }
                if (merged["execution_generation"].unlessNull() == null && executionGeneration != null) {
                    put("execution_generation", executionGeneration!!)
                }
                if (merged.string("session_id") == null && sessionId != null) {
                    put("session_id", sessionId!!)
                }
                val existingChoices = (merged["choices"] as? JsonArray)?.takeIf { it.isNotEmpty() }
                if (existingChoices == null) {
                    val allowed = (merged["allowed_choices"] as? JsonArray)?.takeIf { it.isNotEmpty() }
                    put("choices", allowed ?: DEFAULT_APPROVAL_CHOICES)
                }
            }
        }

        private suspend fun answer(ask: HermesAsk, result: JsonObject): HermesAnswerResult {
            val started: AnswerStart = synchronized(stateLock) {
                val request = requests[ask.id]
                if (request == null) {
                    val candidateIds = buildList {
                        add(ask.id)
                        ask.params.requestId("prompt_id")?.let { if (it !in this) add(it) }
                        ask.params.requestId("request_id")?.let { if (it !in this) add(it) }
                    }
                    val settled = candidateIds.firstNotNullOfOrNull { settledOutcomes[it] }
                    val msg = if (disconnected.isCompleted) "连接已断开，请重试" else "发送失败"
                    return@synchronized AnswerStart.Immediate(settled ?: HermesAnswerResult.Unconfirmed(msg))
                }
                if (request.ask !== ask) {
                    return@synchronized AnswerStart.Immediate(HermesAnswerResult.Unconfirmed("发送失败"))
                }
                if (!ask.isApproval && result.string("outcome") == "timed_out") {
                    return@synchronized AnswerStart.Immediate(expireClarifyLocked(request, result))
                }
                request.attempt?.let { inFlight ->
                    return@synchronized AnswerStart.InFlight(request, inFlight, owner = false)
                }
                val choice = result.string("choice")
                val rpcId = if (request.viaRpc) nextId++ else null
                val pending = AnswerAttempt(choice, rpcId, result)
                request.attempt = pending
                if (ask.isApproval) {
                    hideRequestCard(ask)
                    if (request.turn == null) request.turn = ensureResumedTurn()
                }
                try {
                    if (rpcId == null) {
                        replyToRequest(ask.id, "result", result)
                    } else {
                        val promptId = ask.params.requestId("prompt_id")
                        val requestId = ask.params.requestId("request_id")
                        val generation = ask.params["execution_generation"].unlessNull() ?: executionGeneration
                        if (canonical && generation == null) {
                            return@synchronized AnswerStart.Immediate(
                                finishUnsentApproval(request, pending, "缺少审批所属轮次"),
                            )
                        }
                        val params = sessionParams {
                            if (canonical || promptId != null) {
                                put("prompt_id", promptId ?: ask.id)
                                requestId?.let { put("request_id", it) }
                                generation?.let { put("execution_generation", it) }
                            } else {
                                put("request_id", requestId ?: ask.id)
                            }
                            put("choice", choice)
                        }
                        pending.approvalParams = params
                        approvalReplies[rpcId] = request
                        send(rpcId, "approval.respond", params)
                    }
                } catch (e: IOException) {
                    if (ask.isApproval) {
                        return@synchronized AnswerStart.Immediate(restoreApprovalAfterSendFailure(request, pending))
                    }
                    val message = e.message?.takeIf { it.isNotBlank() && !it.startsWith("发送失败：") } ?: "发送失败"
                    return@synchronized AnswerStart.Immediate(
                        abandonAttempt(request, pending, HermesAnswerResult.Unconfirmed(message)),
                    )
                }
                if (ask.isApproval) {
                    recordApprovalSubmission(request, pending)
                    val deadline = watcherScope.launch {
                        delay(answerAckTimeoutMs)
                        synchronized(stateLock) {
                            resolveUnconfirmedAttempt(request, pending, "未收到服务端确认")
                        }
                    }
                    pending.outcome.invokeOnCompletion { deadline.cancel() }
                }
                AnswerStart.InFlight(request, pending, owner = true)
            }
            if (started is AnswerStart.Immediate) return started.result
            val inFlight = started as AnswerStart.InFlight
            val request = inFlight.request
            val pending = inFlight.attempt
            if (ask.isApproval) return pending.outcome.await()
            if (!inFlight.owner) {
                return withTimeoutOrNull(answerAckTimeoutMs) { pending.outcome.await() }
                    ?: HermesAnswerResult.Unconfirmed("未收到服务端确认，请重试")
            }
            try {
                return withTimeoutOrNull(answerAckTimeoutMs) { pending.outcome.await() }
                    ?: synchronized(stateLock) {
                        resolveUnconfirmedAttempt(request, pending, "未收到服务端确认，请重试")
                    }
            } finally {
                synchronized(stateLock) {
                    if (request.attempt === pending) {
                        resolveUnconfirmedAttempt(request, pending, "未收到服务端确认，请重试")
                    }
                }
            }
        }

        private fun finishUnsentApproval(
            request: RequestState,
            attempt: AnswerAttempt,
            message: String,
        ): HermesAnswerResult {
            val outcome = abandonAttempt(request, attempt, HermesAnswerResult.Unconfirmed(message))
            removeRequest(request)
            recordSettledOutcome(request, outcome)
            request.turn?.recordRequest(request, message, failed = true)
            return outcome
        }

        private fun restoreApprovalAfterSendFailure(
            request: RequestState,
            attempt: AnswerAttempt,
        ): HermesAnswerResult {
            val outcome = abandonAttempt(request, attempt, HermesAnswerResult.SendFailed)
            val ask = request.ask
            if (requests[ask.id] === request) {
                pendingRequests.update { it + (ask.key to ask) }
            }
            request.turn?.recordRequest(request, "发送失败，请重试", failed = true)
            return outcome
        }

        private fun recordApprovalSubmission(request: RequestState, attempt: AnswerAttempt, detail: String? = null) {
            val summary = attempt.approvalSummary(detail)
            val activeTurn = request.turn ?: return
            if (attempt.recordedSummary == summary) return
            attempt.recordedSummary = summary
            activeTurn.recordRequest(request, summary)
        }

        private fun abandonAttempt(
            request: RequestState,
            pending: AnswerAttempt,
            result: HermesAnswerResult,
        ): HermesAnswerResult {
            if (request.attempt !== pending) {
                return pending.outcome.completedOrNull() ?: result
            }
            forgetApprovalReply(pending)
            request.attempt = null
            pending.outcome.complete(result)
            return result
        }

        private fun resolveUnconfirmedAttempt(
            request: RequestState,
            pending: AnswerAttempt,
            message: String,
        ): HermesAnswerResult {
            if (request.attempt !== pending) {
                return pending.outcome.completedOrNull() ?: HermesAnswerResult.Unconfirmed(message)
            }
            val settlement = request.pendingServerSettlement
            if (settlement != null) {
                if (request.ask.isApproval && settlement.reason == "resolved" &&
                    pending.rpcId?.let { approvalReplies[it] === request } == true
                ) {
                    pending.outcome.complete(HermesAnswerResult.Submitted)
                    recordApprovalSubmission(request, pending)
                    return pending.outcome.completedOrNull() ?: HermesAnswerResult.Submitted
                }
                return finalizeFromServerSettlement(request, settlement)
            }
            if (request.ask.isApproval) {
                // 服务端发起的 JSON-RPC 请求只收答复，本身没有第二次回执。
                val outcome = if (request.viaRpc) HermesAnswerResult.Unconfirmed(message) else HermesAnswerResult.Submitted
                if (pending.outcome.complete(outcome) && request.viaRpc) {
                    recordApprovalSubmission(request, pending, "未收到服务端确认")
                }
                // 保留对应关系，晚到的回执或结算事件仍可更新同一条时间线。
                return pending.outcome.completedOrNull() ?: outcome
            }
            return abandonAttempt(request, pending, HermesAnswerResult.Unconfirmed(message))
        }

        private fun recordSettledOutcome(request: RequestState, outcome: HermesAnswerResult) {
            for (id in request.allIds()) {
                settledOutcomes[id] = outcome
            }
            while (settledOutcomes.size > MAX_SETTLED_OUTCOMES) {
                val eldest = settledOutcomes.keys.firstOrNull() ?: break
                settledOutcomes.remove(eldest)
            }
        }

        private fun finalizeFromServerSettlement(
            request: RequestState,
            settlement: ServerSettlement,
        ): HermesAnswerResult {
            val attempt = request.attempt
            attempt?.let(::forgetApprovalReply)
            request.attempt = null
            request.pendingServerSettlement = null
            removeRequest(request)
            val display = serverSettlementDisplay(
                settlement = settlement,
                isViaRpc = request.viaRpc,
                hadLocalAttempt = attempt != null,
                ask = request.ask,
                attemptPayload = attempt?.payload,
            )
            recordSettledOutcome(request, display.outcome)
            if (request.ask.isApproval && display.outcome == HermesAnswerResult.Confirmed && attempt != null) {
                recordApprovalSubmission(request, attempt)
            } else {
                request.turn?.recordRequest(request, display.summary, failed = display.failed)
            }
            if (!request.ask.isApproval && settlement.reason == "timeout") {
                publishExpiredClarifyCard(request.ask, attempt?.payload?.get("answers") as? JsonObject)
            }
            attempt?.outcome?.complete(display.outcome)
            return display.outcome
        }

        private fun handleApprovalRespondReply(
            request: RequestState,
            result: JsonObject?,
            error: JsonObject?,
        ) {
            val attempt = request.attempt ?: return
            val retryParams = if (request.pendingServerSettlement == null) {
                approvalParamsAfterFieldRejection(attempt.approvalParams, error)
            } else {
                null
            }
            if (retryParams != null) {
                val retryId = nextId++
                attempt.rpcId = retryId
                attempt.approvalParams = retryParams
                approvalReplies[retryId] = request
                try {
                    send(retryId, "approval.respond", retryParams)
                } catch (_: IOException) {
                    restoreApprovalAfterSendFailure(request, attempt)
                }
                return
            }
            when (classifyApprovalReply(result, error, request.pendingServerSettlement)) {
                ApprovalReplyKind.CONFIRMED -> {
                    request.attempt = null
                    request.pendingServerSettlement = null
                    removeRequest(request)
                    recordSettledOutcome(request, HermesAnswerResult.Confirmed)
                    recordApprovalSubmission(request, attempt)
                    attempt.outcome.complete(HermesAnswerResult.Confirmed)
                }

                ApprovalReplyKind.HANDLED_ELSEWHERE -> {
                    request.attempt = null
                    request.pendingServerSettlement = null
                    removeRequest(request)
                    recordSettledOutcome(request, HermesAnswerResult.HandledElsewhere)
                    request.turn?.recordRequest(request, "已在其他客户端处理", failed = false)
                    attempt.outcome.complete(HermesAnswerResult.HandledElsewhere)
                }

                ApprovalReplyKind.CANCELLED -> {
                    val reason = error.cancelReason() ?: result.cancelReason()
                    val settlement = reason?.let { ServerSettlement(it, handledByOther = false) }
                        ?: request.pendingServerSettlement
                        ?: ServerSettlement("cancelled", handledByOther = false)
                    finalizeFromServerSettlement(request, settlement)
                }

                ApprovalReplyKind.UNCONFIRMED -> {
                    val sessionGone = error?.isSessionGoneError() == true
                    val message = error?.string("message") ?: "未收到服务端确认"
                    resolveUnconfirmedAttempt(request, attempt, message)
                    if (sessionGone) {
                        disconnect(IOException(message))
                    }
                }
            }
        }

        private fun approvalParamsAfterFieldRejection(params: JsonObject?, error: JsonObject?): JsonObject? {
            if (params == null || "prompt_id" !in params || "request_id" !in params || error == null) return null
            // 两种严格网关都会在执行前拒绝额外字段；重发时仍保留该网关认可的精确 ID。
            val code = error.requestId("code")?.longOrNull
            val data = error["data"] as? JsonObject
            val fields = data?.get("fields") as? JsonArray
            val message = error.string("message").orEmpty()
            return when {
                code == 4001L && data?.string("reason") == "invalid_params" &&
                    fields?.singleOrNull() == JsonPrimitive("request_id") -> JsonObject(params - "request_id")
                code == 4000L && (message.startsWith("invalid params for approval.respond: prompt_id:") ||
                    message.startsWith("invalid params for approval.respond: execution_generation:")) ->
                    JsonObject(params - setOf("prompt_id", "execution_generation"))
                else -> null
            }
        }

        private fun replyToRequest(id: JsonPrimitive, key: String, value: JsonObject) {
            val reply = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put(key, value)
            }
            if (!sendFrame(reply)) throw IOException("回传 Hermes 请求结果失败")
        }

        private fun removeRequest(request: RequestState) {
            request.expiryJob?.cancel()
            request.expiryJob = null
            val ask = request.ask
            disconnectedApprovals.remove(request)
            if (!requests.remove(ask.id, request)) return
            hideRequestCard(ask)
        }

        private fun forgetApprovalReply(attempt: AnswerAttempt) {
            val id = attempt.rpcId ?: return
            // 跨重连保留的审批可能还带着旧连接的 RPC ID。
            if (approvalReplies[id]?.attempt === attempt) {
                approvalReplies.remove(id)
                link?.forgetReply(id)
            }
        }

        private fun hideRequestCard(ask: HermesAsk) {
            pendingRequests.update { pending ->
                if (pending[ask.key] === ask) pending - ask.key else pending
            }
        }

        private fun publishExpiredClarifyCard(ask: HermesAsk, partialAnswers: JsonObject?) {
            lateinit var expiredAsk: HermesAsk
            expiredAsk = ask.asExpired(answers = partialAnswers) {
                pendingRequests.update { pending ->
                    if (pending[expiredAsk.key] === expiredAsk) pending - expiredAsk.key else pending
                }
            }
            pendingRequests.update { it + (expiredAsk.key to expiredAsk) }
        }

        private fun clearExpiredCardsForConversation() {
            pendingRequests.update { pending ->
                pending.filterValues { !(it.expired && it.connectionKey == connectionKey && it.conversationId == conversationId) }
            }
        }

        private fun expireClarifyRequest(request: RequestState, payload: JsonObject?): HermesAnswerResult =
            synchronized(stateLock) {
                if (connection !== this) {
                    return@synchronized HermesAnswerResult.Cancelled("提问已过期，已标记为未回答")
                }
                expireClarifyLocked(request, payload)
            }

        private fun expireClarifyLocked(request: RequestState, payload: JsonObject?): HermesAnswerResult {
            val ask = request.ask
            if (requests[ask.id] !== request) {
                return settledOutcomes[ask.id] ?: HermesAnswerResult.Cancelled("提问已过期，已标记为未回答")
            }
            val attempt = request.attempt
            request.attempt = null
            request.pendingServerSettlement = null
            attempt?.rpcId?.let { approvalReplies.remove(it) }
            removeRequest(request)
            val timeoutPayload = payload ?: buildJsonObject {
                put("answers", buildJsonObject {})
                put("outcome", "timed_out")
            }
            runCatching { replyToRequest(ask.id, "result", timeoutPayload) }
            val outcome = HermesAnswerResult.Cancelled("提问已过期，已标记为未回答")
            recordSettledOutcome(request, outcome)
            request.turn?.recordRequest(request, "已过期（未回答）", failed = true)
            publishExpiredClarifyCard(ask, timeoutPayload["answers"] as? JsonObject)
            attempt?.outcome?.complete(outcome)
            return outcome
        }

        private fun settleRequest(id: JsonPrimitive, reason: String?, payload: JsonObject? = null) {
            if (!ready.isCompleted) settledDuringResume.add(id)
            val request = findRequest(id) ?: return
            val normalizedReason = normalizeSettleReason(reason)
            val handledByOther = payload.indicatesOtherResponder() ||
                (request.ask.isApproval && payload?.string("status")?.lowercase() in
                    setOf("resolved_elsewhere", "other_client", "handled_elsewhere", "already_resolved"))
            val settlement = ServerSettlement(normalizedReason, handledByOther)
            val attempt = request.attempt
            if (attempt != null) {
                if (normalizedReason == "resolved" && !handledByOther &&
                    attempt.rpcId?.let { approvalReplies[it] === request } == true
                ) {
                    // 等待 approval.respond 回执以区分本端抢答成功还是其他客户端抢先。
                    request.pendingServerSettlement = settlement
                    if (attempt.outcome.isCompleted) {
                        recordApprovalSubmission(request, attempt)
                    }
                    return
                }
                finalizeFromServerSettlement(request, settlement)
                return
            }
            removeRequest(request)
            val display = serverSettlementDisplay(
                settlement = settlement,
                isViaRpc = request.viaRpc,
                hadLocalAttempt = false,
                ask = request.ask,
                attemptPayload = null,
            )
            recordSettledOutcome(request, display.outcome)
            request.turn?.recordRequest(request, display.summary, failed = display.failed)
            if (!request.ask.isApproval && settlement.reason == "timeout") {
                publishExpiredClarifyCard(request.ask, null)
            }
        }

        private fun handleReply(obj: JsonObject) {
            val id = (obj["id"] as? JsonPrimitive)?.longOrNull ?: return
            if (replies.remove(id)?.complete(obj) == true) return
            val error = obj["error"] as? JsonObject
            val result = obj["result"] as? JsonObject
            approvalReplies.remove(id)?.let { request ->
                handleApprovalRespondReply(request, result, error)
                return
            }
            when {
                id == 2L -> {
                    if (sessionId != null) return
                    if (error != null) {
                        if (resumeId != null && error.isInvalidSessionError()) {
                            throw SessionInvalidatedException(error.string("message") ?: "会话已失效")
                        }
                        throw IOException(error.string("message") ?: "会话连接失败")
                    }
                    val data = result ?: throw IOException("响应里没有会话结果")
                    sessionId = data.string("session_id") ?: throw IOException("响应里没有 session_id")
                    val stored = data.string("stored_session_id") ?: data.string("session_key") ?: resumeId
                        ?: throw IOException("响应里没有 stored_session_id")
                    if (!ephemeral && (stored != storedSessionId || authoritativeResume)) {
                        saveSessionId(stored)
                        storedSessionId = stored
                    }
                    data.requestId("execution_generation")?.let { executionGeneration = it }
                    if (data["authority_epoch"].unlessNull() != null) canonical = true
                    adoptReplayEpochLocked(data.string("replay_epoch"))
                    ingestSessionMetaLocked(data)
                    if (resumeId == null) {
                        resetWatermarkLocked(0L, sessionId)
                        lastTurnEnded = false
                        hasConnectedOnce = true
                        requestProcessRefresh()
                        _connectionState.value = HermesConnectionState.CONNECTED
                        ready.complete(Unit)
                        return
                    }
                    if (authoritativeResume) serverSnapshot = data
                    deferredMessageCount = (data["message_count"] as? JsonPrimitive)?.intOrNull
                    resumedRunning = parseResumedRunning(data)
                    if (resumedRunning == true) lastTurnEnded = false
                    resumedFinalText = if (authoritativeResume || deferInitialHistory) {
                        data.inflightText() ?: extractResumedAssistantText(data, turn?.promptText)
                    } else {
                        extractResumedAssistantText(data, turn?.promptText)
                    }
                    registerOpenRequests(data["open_requests"] as? JsonArray)
                    // 暂停即时事件分发，等待 session.events.since 按 seq 顺序补齐，避免实时帧抢跑导致丢帧/乱序。
                    replayingEvents = true
                    if ((authoritativeResume || deferInitialHistory) && watermarkSessionId != null && watermarkSessionId != sessionId) {
                        resetWatermarkLocked(runtimeSid = sessionId)
                    }
                    if (deferInitialHistory && turn == null && resumedRunning != true && lastSeenSeq == 0L) {
                        data.snapshotSequence()?.let { seq ->
                            if (seq > 0L) advanceWatermarkLocked(seq, sessionId)
                        }
                    }
                    requestedLastSeen = lastSeenSeq
                    logInfo("session.events.since send: session_id=$sessionId last_seen=$requestedLastSeen")
                    send(3L, "session.events.since", sessionParams {
                        put("last_seen", requestedLastSeen)
                        if (sessionAuthority) replayEpoch?.let { put("replay_epoch", it) }
                    })
                }

                id == 3L -> {
                    if (error != null) {
                        if (error.isInvalidSessionError()) {
                            throw SessionInvalidatedException(error.string("message") ?: "会话已失效")
                        }
                        val code = error.requestId("code")?.longOrNull
                        logWarn("session.events.since failed: code=$code msg=${error.string("message")}")
                        if (code == -32601L && !deferInitialHistory && turn != null && initialResumeOmittedMessages && resumeId != null) {
                            send(4L, "session.resume", fullResumeSessionParams(resumeId, sessionAuthority))
                            return
                        }
                        publishServerSnapshot()
                        if (deferInitialHistory && !deferredSnapshotEmitted) {
                            deferredSnapshotEmitted = true
                            recoveryEventsChannel.trySend(
                                RecoveryEvent.TranscriptRebuilt(
                                    HermesTranscriptSnapshot(
                                        messages = emptyList(),
                                        running = resumedRunning == true || requests.isNotEmpty(),
                                        deferredHistory = true,
                                        totalMessageCount = deferredMessageCount,
                                        requiresTailRefresh = false,
                                    ),
                                ),
                            )
                        }
                        replayingEvents = false
                        drainParkedLiveEvents()
                        if (turn != null && !sawLiveEventDuringResume && !resumedFinalText.isNullOrEmpty()) {
                            turn?.catchUpText(resumedFinalText!!)
                        }
                        send(5L, "approval.pending", sessionParams())
                        return
                    }
                    val data = result ?: buildJsonObject {}
                    val respEpoch = data.string("replay_epoch") ?: data.string("epoch")
                    val epochChanged = adoptReplayEpochLocked(respEpoch)
                    val rawEvents = (data["events"] as? JsonArray).orEmpty().mapNotNull(::normalizeReplayEvent)
                    val latestSeq = (data["latest_seq"] as? JsonPrimitive)?.longOrNull
                        ?: (data["last_sequence"] as? JsonPrimitive)?.longOrNull
                    val truncated = (data["truncated"] as? JsonPrimitive)?.booleanOrNull == true ||
                        (data["snapshot_required"] as? JsonPrimitive)?.booleanOrNull == true ||
                        (epochChanged && requestedLastSeen > 0L)
                    val openReqs = data["open_requests"] as? JsonArray
                    logInfo(
                        "session.events.since reply: session_id=$sessionId last_seen=$requestedLastSeen " +
                            "count=${rawEvents.size} latest_seq=$latestSeq truncated=$truncated " +
                            "epoch=$respEpoch open_requests=${openReqs?.size ?: 0}",
                    )
                    // Some gateways omit a snapshot sequence. Re-read after replay when there is
                    // a gap so the replayed historical turns are covered by a server transcript.
                    val maxEventSeq = rawEvents.maxOfOrNull { (it["seq"] as? JsonPrimitive)?.longOrNull ?: 0L } ?: 0L
                    val replayHead = maxOf(latestSeq ?: 0L, maxEventSeq)
                    // 初次以 deferInitialHistory=true 挂载已存在且处于空闲的会话时，历史消息由 REST 分页按需拉取；
                    // 此时 last_seen=0 仅用于同步服务端当前 replayHead 水位（真实网关 session.resume 不返回 latest_seq）
                    // 与最新元数据（用量/Todo），避免把已结束历史轮次重放为重复回复或触发冗余的二次 offset=0 请求。
                    val isInitialDeferredCursorSync =
                        deferInitialHistory && turn == null && requestedLastSeen == 0L && resumedRunning != true
                    if (isInitialDeferredCursorSync) {
                        val headSeq = maxOf(if (epochChanged) 0L else lastSeenSeq, replayHead)
                        if (epochChanged) {
                            resetWatermarkLocked(headSeq, sessionId)
                        } else if (headSeq > lastSeenSeq) {
                            advanceWatermarkLocked(headSeq, sessionId)
                        }
                        for (event in rawEvents) {
                            val evPayload = event["payload"] as? JsonObject ?: continue
                            when (event.string("type")) {
                                "session.info", "session.usage" -> {
                                    _sessionMetrics.value = mergeHermesSessionMetrics(_sessionMetrics.value, evPayload)
                                }
                                "todo.updated" -> {
                                    _todoState.value = mergeHermesTodoState(_todoState.value, evPayload)
                                }
                            }
                        }
                        if (!deferredSnapshotEmitted) {
                            deferredSnapshotEmitted = true
                            recoveryEventsChannel.trySend(
                                RecoveryEvent.TranscriptRebuilt(
                                    HermesTranscriptSnapshot(
                                        messages = emptyList(),
                                        running = requests.isNotEmpty(),
                                        deferredHistory = true,
                                        totalMessageCount = deferredMessageCount,
                                        requiresTailRefresh = false,
                                    ),
                                ),
                            )
                        }
                        registerOpenRequests(openReqs)
                        replayingEvents = false
                        drainParkedLiveEvents()
                        send(5L, "approval.pending", sessionParams())
                        return
                    }
                    val snapshotNeedsFence = serverSnapshot != null && serverSnapshot?.snapshotSequence() == null &&
                        replayHead > requestedLastSeen
                    val runtimeSessionSwitchedDuringTurn =
                        turn != null &&
                            initialResumeOmittedMessages &&
                            watermarkSessionId != null &&
                            watermarkSessionId != sessionId &&
                            (rawEvents.isEmpty() || (latestSeq != null && latestSeq < requestedLastSeen))
                    if ((truncated || snapshotNeedsFence || runtimeSessionSwitchedDuringTurn) && resumeId != null) {
                        val headSeq = maxOf(if (epochChanged || runtimeSessionSwitchedDuringTurn) 0L else lastSeenSeq, replayHead)
                        if (epochChanged || runtimeSessionSwitchedDuringTurn) {
                            resetWatermarkLocked(headSeq, sessionId)
                        } else if (headSeq > lastSeenSeq) {
                            advanceWatermarkLocked(headSeq, sessionId)
                        }
                        if (deferInitialHistory) {
                            val reason = if (runtimeSessionSwitchedDuringTurn) "runtime session switched ($watermarkSessionId -> $sessionId)" else "truncated"
                            logInfo("session.events.since $reason under deferredHistory -> requesting REST tail refresh stored=$resumeId head_seq=$headSeq")
                            registerOpenRequests(openReqs)
                            deferredSnapshotEmitted = true
                            recoveryEventsChannel.trySend(
                                RecoveryEvent.TranscriptRebuilt(
                                    HermesTranscriptSnapshot(
                                        messages = emptyList(),
                                        running = resumedRunning == true || requests.isNotEmpty(),
                                        deferredHistory = true,
                                        totalMessageCount = deferredMessageCount,
                                        requiresTailRefresh = true,
                                    ),
                                ),
                            )
                            replayingEvents = false
                            drainParkedLiveEvents()
                            if (turn != null && !sawLiveEventDuringResume && !resumedFinalText.isNullOrEmpty()) {
                                turn?.catchUpText(resumedFinalText!!)
                            }
                            send(5L, "approval.pending", sessionParams())
                            return
                        }
                        pendingTruncatedOpenRequests = openReqs
                        val reason = when {
                            runtimeSessionSwitchedDuringTurn -> "runtime session switched ($watermarkSessionId -> $sessionId)"
                            truncated -> "truncated"
                            else -> "snapshot has no sequence"
                        }
                        logInfo("session.events.since $reason -> full session.resume stored=$resumeId head_seq=$headSeq")
                        send(4L, "session.resume", fullResumeSessionParams(resumeId, sessionAuthority))
                        return
                    }
                    if (rawEvents.isEmpty() && latestSeq != null && latestSeq < lastSeenSeq &&
                        watermarkSessionId != null && watermarkSessionId != sessionId
                    ) {
                        logInfo(
                            "runtime session switched ($watermarkSessionId -> $sessionId, " +
                                "latest_seq=$latestSeq < last_seen=$lastSeenSeq), resetting seq watermark",
                        )
                        resetWatermarkLocked(latestSeq, sessionId)
                    }
                    val coveredSeq = serverSnapshot?.snapshotSequence()
                    if (coveredSeq != null) advanceWatermarkLocked(coveredSeq, sessionId)
                    publishServerSnapshot()
                    if (deferInitialHistory && !deferredSnapshotEmitted) {
                        deferredSnapshotEmitted = true
                        recoveryEventsChannel.trySend(
                            RecoveryEvent.TranscriptRebuilt(
                                HermesTranscriptSnapshot(
                                    messages = emptyList(),
                                    running = resumedRunning == true || requests.isNotEmpty(),
                                    deferredHistory = true,
                                    totalMessageCount = deferredMessageCount,
                                    requiresTailRefresh = false,
                                ),
                            ),
                        )
                    }
                    val orderedEvents = rawEvents.sortedWith(
                        compareBy<JsonObject> { (it["seq"] as? JsonPrimitive)?.longOrNull ?: Long.MAX_VALUE },
                    )
                    replayingEvents = false
                    for (event in orderedEvents) {
                        handleEvent(event)
                    }
                    registerOpenRequests(openReqs)
                    drainParkedLiveEvents()
                    if (turn != null && !sawLiveEventDuringResume && !resumedFinalText.isNullOrEmpty()) {
                        turn?.catchUpText(resumedFinalText!!)
                    }
                    send(5L, "approval.pending", sessionParams())
                }

                id == 4L -> {
                    if (error != null) {
                        if (error.isInvalidSessionError()) {
                            throw SessionInvalidatedException(error.string("message") ?: "会话已失效")
                        }
                        throw IOException(error.string("message") ?: "全量恢复会话失败")
                    }
                    val data = result ?: throw IOException("全量恢复响应里没有结果")
                    data.string("session_id")?.let { sessionId = it }
                    val stored = data.string("stored_session_id") ?: data.string("session_key") ?: resumeId
                    if (!ephemeral && stored != null && stored != storedSessionId) {
                        saveSessionId(stored)
                        storedSessionId = stored
                    }
                    data.requestId("execution_generation")?.let { executionGeneration = it }
                    if (data["authority_epoch"].unlessNull() != null) canonical = true
                    adoptReplayEpochLocked(data.string("replay_epoch"))
                    ingestSessionMetaLocked(data)
                    val snapshotSeq = data.snapshotSequence()
                    if (snapshotSeq != null && snapshotSeq > lastSeenSeq) {
                        advanceWatermarkLocked(snapshotSeq, sessionId)
                    }
                    resumedRunning = parseResumedRunning(data)
                    if (resumedRunning == true) lastTurnEnded = false
                    resumedFinalText = if (authoritativeResume) data.inflightText()
                    else extractResumedAssistantText(data, turn?.promptText)
                    if (authoritativeResume) {
                        serverSnapshot = data
                        publishServerSnapshot()
                    }
                    truncatedSnapshotMessages = extractTranscriptMessages(data)
                    truncatedRebuildPerformed = true
                    registerOpenRequests(data["open_requests"] as? JsonArray)
                    registerOpenRequests(pendingTruncatedOpenRequests)
                    pendingTruncatedOpenRequests = null
                    if (turn != null) {
                        if (!resumedFinalText.isNullOrEmpty()) {
                            turn?.catchUpText(resumedFinalText!!)
                        }
                        if (!ephemeral && resumedRunning == false) {
                            // 断线期间若轮次在服务端已结束（可能漏掉了 tool.complete），在轮次收尾后用 REST 尾页同步完整工具结果与正文。
                            recoveryEventsChannel.trySend(
                                RecoveryEvent.TranscriptRebuilt(
                                    HermesTranscriptSnapshot(
                                        messages = emptyList(),
                                        running = false,
                                        deferredHistory = true,
                                        totalMessageCount = deferredMessageCount,
                                        requiresTailRefresh = true,
                                    ),
                                ),
                            )
                        }
                    } else if (!ephemeral) {
                        if (!authoritativeResume && truncatedSnapshotMessages.isNotEmpty()) {
                            recoveryEventsChannel.trySend(
                                RecoveryEvent.TranscriptRebuilt(
                                    HermesTranscriptSnapshot(
                                        messages = truncatedSnapshotMessages,
                                        running = resumedRunning == true || requests.isNotEmpty(),
                                    ),
                                ),
                            )
                        }
                        if (!hasTranscriptSnapshotObserver && resumedRunning == true) {
                            val resumed = ensureResumedTurn()
                            if (!resumedFinalText.isNullOrEmpty()) {
                                resumed?.catchUpText(resumedFinalText!!)
                            }
                        }
                    }
                    replayingEvents = false
                    val prevSawLive = sawLiveEventDuringResume
                    sawLiveEventDuringResume = false
                    drainParkedLiveEvents()
                    sawLiveEventAfterFullResume = sawLiveEventDuringResume
                    sawLiveEventDuringResume = prevSawLive || sawLiveEventAfterFullResume
                    send(5L, "approval.pending", sessionParams())
                }

                id == 5L -> {
                    if (error != null && error.requestId("code")?.longOrNull != -32601L) {
                        if (error.isInvalidSessionError()) {
                            throw SessionInvalidatedException(error.string("message") ?: "会话已失效")
                        }
                        throw IOException(error.string("message") ?: "读取待审批请求失败")
                    }
                    result?.requestId("execution_generation")?.let { executionGeneration = it }
                    if (result?.get("authority_epoch").unlessNull() != null) canonical = true
                    val entries = ((result?.get("approvals") ?: result?.get("pending") ?: result?.get("requests")) as? JsonArray)
                        .orEmpty()
                        .filterIsInstance<JsonObject>()
                    entries.forEach { entry ->
                        val nested = entry["params"] as? JsonObject
                        val promptId = entry.requestId("prompt_id") ?: nested?.requestId("prompt_id")
                        val requestId = entry.requestId("request_id") ?: nested?.requestId("request_id")
                        val rawId = entry.requestId("id") ?: nested?.requestId("id")
                        val approvalId = (promptId ?: requestId ?: rawId) ?: return@forEach
                        val candidateIds = listOfNotNull(approvalId, promptId, requestId, rawId).distinct()
                        val normalized = normalizeApprovalParams("approval", entry, approvalId)
                        registerRequest(
                            approvalId,
                            "approval",
                            normalized,
                            viaRpc = true,
                            extraIds = candidateIds,
                        )
                    }
                    settledDuringResume.clear()
                    val activeIds = requests.values.flatMap { it.allIds() }.toSet()
                    if (requests.isNotEmpty()) {
                        justFinishedTurn = false
                        lastTurnEnded = false
                    }
                    if (turn != null) {
                        turn?.reconcileResolvedRequests(activeIds)
                        val noNewLiveAfterSnapshot =
                            if (truncatedRebuildPerformed) !sawLiveEventAfterFullResume else !sawLiveEventDuringResume
                        if (resumedRunning == false && requests.isEmpty() && noNewLiveAfterSnapshot) {
                            finishTurn(resumedFinalText)
                        }
                    } else if (!ephemeral && !justFinishedTurn && (resumedRunning == true || requests.isNotEmpty())) {
                        val resumed = ensureResumedTurn()
                        if (deferInitialHistory && !sawLiveEventDuringResume && !resumedFinalText.isNullOrEmpty()) {
                            resumed?.catchUpText(resumedFinalText!!)
                        }
                    } else if (truncatedRebuildPerformed && resumedRunning == false && requests.isEmpty()) {
                        lastTurnEnded = true
                    }
                    hasConnectedOnce = true
                    requestProcessRefresh()
                    _connectionState.value = HermesConnectionState.CONNECTED
                    ready.complete(Unit)
                }

                turn?.submitConnection === this && id == turn?.requestId -> {
                    result?.requestId("execution_generation")?.let { executionGeneration = it }
                    if (error != null) {
                        val failure = HermesRpcException(
                            (error["code"] as? JsonPrimitive)?.longOrNull,
                            error.string("message") ?: "提交失败",
                            error["data"] as? JsonObject,
                        )
                        turn?.submitAck?.completeExceptionally(failure)
                        turn?.submitReply?.completeExceptionally(failure)
                        turn?.submitResultDeferred?.complete(null)
                        failTurn(failure)
                        if (error.isInvalidSessionError()) {
                            disconnect(failure)
                        }
                    } else {
                        val replyObj = result ?: buildJsonObject {}
                        turn?.submitAck?.complete(Unit)
                        turn?.submitReply?.complete(replyObj)
                        turn?.submitResultDeferred?.complete(parsePromptSubmitResult(replyObj))
                    }
                }
            }
        }

        private fun matchesSession(eventSessionId: String?): Boolean {
            if (eventSessionId == null || sessionId == null) return true
            return eventSessionId == sessionId || eventSessionId == storedSessionId
        }

        private fun sessionParams(fields: JsonObjectBuilder.() -> Unit = {}) =
            buildJsonObject {
                put("session_id", sessionId)
                fields()
            }

        private fun deferredReply(id: Long) = CompletableDeferred<JsonObject>().also { replies[id] = it }

        suspend fun interrupt(): Boolean {
            val reply = rpc("turn.interrupt", sessionParams())
            val error = reply["error"] as? JsonObject ?: return true
            val code = (error["code"] as? JsonPrimitive)?.longOrNull
            if (code != -32601L) return false
            return rpc("session.interrupt", sessionParams())["error"] == null
        }

        private suspend fun rpc(method: String, params: JsonObject): JsonObject {
            val target = synchronized(stateLock) {
                if (disconnected.isCompleted || connection !== this) {
                    throw IOException("发送失败：$method")
                }
                val id = nextId++
                val reply = deferredReply(id)
                RpcTarget(id, reply)
            }
            if (!sendRpcFrame(target, method, params)) {
                synchronized(stateLock) { replies.remove(target.id) }
                throw IOException("发送失败：$method")
            }
            try {
                return target.response.await()
            } finally {
                synchronized(stateLock) {
                    if (replies.remove(target.id) != null) link?.forgetReply(target.id)
                }
            }
        }

        private fun sendRpcFrame(target: RpcTarget, method: String, params: JsonObject): Boolean {
            val request = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", target.id)
                put("method", method)
                put("params", params)
            }
            return sendFrame(request)
        }

        private fun drainParkedLiveEvents() {
            while (parkedLiveEvents.isNotEmpty()) {
                val next = parkedLiveEvents.removeAt(0)
                handleEvent(next)
            }
        }

        private fun normalizeReplayEvent(element: JsonElement): JsonObject? {
            val obj = element as? JsonObject ?: return null
            if (obj.string("type") != null) return obj
            val nested = obj["params"] as? JsonObject ?: return null
            return nested.takeIf { it.string("type") != null }
        }

        private fun parseResumedRunning(data: JsonObject): Boolean? =
            (data["running"] as? JsonPrimitive)?.booleanOrNull
                ?: when (data.string("status")?.lowercase()) {
                    "running", "active", "streaming", "in_progress" -> true
                    "idle", "completed", "finished", "stopped" -> false
                    else -> null
                }

        private fun ensureResumedTurn(): Turn? {
            if (ephemeral) return null
            turn?.let { return it }
            justFinishedTurn = false
            lastTurnEnded = false
            val resumed = Turn(requestId = null, submitConnection = null, promptText = null)
            turn = resumed
            for (request in requests.values) {
                if (request.turn == null || request.turn?.finished?.isCompleted == true) {
                    request.turn = resumed
                    resumed.startRequest(request)
                }
            }
            recoveryEventsChannel.trySend(
                RecoveryEvent.TurnResumed(
                    ResumedTurn(
                        chunks = resumed.events.receiveAsFlow(),
                        onCancelBeforeCollect = { interruptIfActive(resumed) },
                        onAbandonBeforeCollect = { cause -> failTurnIfActive(resumed, cause) },
                        onAwaitPersistedTurn = { resumed.persistedTurnDeferred.await() },
                    ),
                ),
            )
            return resumed
        }

        private fun JsonObject.snapshotSequence(): Long? =
            (get("last_sequence") as? JsonPrimitive)?.longOrNull ?: (get("latest_seq") as? JsonPrimitive)?.longOrNull

        private fun JsonObject.inflightText(): String? =
            (get("inflight") as? JsonObject)?.string("assistant") ?: string("partial_text")

        private fun publishServerSnapshot() {
            val data = serverSnapshot ?: return
            serverSnapshot = null
            val running = resumedRunning == true
            val messages = decodeHermesHistory(
                snapshot = data,
                sessionKey = storedSessionId ?: resumeId,
                localAttachment = localAttachment,
            )
            val last = messages.lastOrNull()
            val partial = data.inflightText().takeIf { running }
            val partialTrailingCount = if (partial != null && last != null) {
                trailingPartialPartCount(last.parts, partial)
            } else {
                0
            }
            val streamPartial = partialTrailingCount > 0 ||
                (partial != null && splitLeakedThinkingText(partial).let { it.reasoning.isEmpty() && it.text.isEmpty() })
            val initial = if (partialTrailingCount > 0 && last != null) {
                messages.dropLast(1) + last.copy(parts = last.parts.dropLast(partialTrailingCount))
            } else {
                messages
            }
            recoveryEventsChannel.trySend(
                RecoveryEvent.TranscriptRebuilt(HermesTranscriptSnapshot(emptyList(), running, initial)),
            )
            if (running) {
                val active = ensureResumedTurn()
                if (streamPartial && partial != null) active?.text(partial)
                else active?.seedText(partial)
            } else {
                lastTurnEnded = true
            }
        }

        private fun beginSession(payload: JsonObject?) {
            sessionAuthority = sharedSocket != null && payload.hasSessionAuthority()
            if (!sessionAuthority) adoptReplayEpochLocked(payload?.string("replay_epoch"))
            if (sharedSocket == null) send(1L, "client.capabilities", hermesCapabilities(!ephemeral))
            val params = if (sessionMethod == "session.resume" && resumeId != null) {
                val includeMessages = if (deferInitialHistory) {
                    false
                } else {
                    authoritativeResume || (turn != null && replayEpoch == null && lastSeenSeq == 0L)
                }
                initialResumeOmittedMessages = !includeMessages
                if (authoritativeResume) fullResumeSessionParams(resumeId, sessionAuthority)
                else resumeSessionParams(resumeId, includeMessages = includeMessages)
            } else {
                createSessionParams()
            }
            send(2L, sessionMethod, params)
        }

        private fun handleEvent(params: JsonObject) {
            val type = params.string("type")
            if (type == "gateway.ready") {
                beginSession(params["payload"] as? JsonObject)
                return
            }
            val eventSessionId = params.string("session_id")
            if (!matchesSession(eventSessionId)) return
            if (replayingEvents) {
                parkedLiveEvents.add(params)
                return
            }
            adoptReplayEpochLocked(params.string("replay_epoch"))
            val seq = (params["seq"] as? JsonPrimitive)?.longOrNull
            if (seq != null && seq > 0L) {
                if (!advanceWatermarkLocked(seq, sessionId ?: params.string("session_id"))) {
                    return
                }
            }
            val payload = params["payload"] as? JsonObject
            payload?.requestId("execution_generation")?.let { executionGeneration = it }
            if (payload?.get("authority_epoch").unlessNull() != null) canonical = true
            when (type) {
                "terminal.close" -> if (eventSessionId != null) requestProcessRefresh()
                "message.start", "tool.complete", "message.complete", "turn.end", "turn.error" ->
                    requestProcessRefresh()
            }
            when (type) {
                "request.cancel" -> payload?.requestId("id")?.let {
                    settleRequest(it, payload.string("reason"), payload)
                }

                "approval.request" -> {
                    val body = payload ?: return
                    val id = body.requestId("prompt_id")
                        ?: body.requestId("request_id")
                        ?: body.requestId("id")
                        ?: return
                    sawLiveEventDuringResume = true
                    justFinishedTurn = false
                    lastTurnEnded = false
                    val normalized = normalizeApprovalParams("approval", body, id)
                    registerRequest(id, "approval", normalized, viaRpc = true)
                    if (turn == null && ready.isCompleted) ensureResumedTurn()
                }

                "approval.settled" -> {
                    val body = payload ?: return
                    val id = body.requestId("prompt_id")
                        ?: body.requestId("request_id")
                        ?: body.requestId("id")
                        ?: return
                    settleRequest(id, body.settledReason(), body)
                }

                "approval.cancelled" -> {
                    val body = payload ?: return
                    val reason = body.string("reason") ?: "审批已取消"
                    val ids = (body["request_ids"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>()
                    if (ids.isNotEmpty()) {
                        ids.forEach { settleRequest(it, reason, body) }
                    } else {
                        (requests.values + disconnectedApprovals).filter { it.ask.isApproval }.map { it.ask.id }.forEach {
                            settleRequest(it, reason, body)
                        }
                    }
                }

                "turn.start", "message.start" -> {
                    sawLiveEventDuringResume = true
                    justFinishedTurn = false
                    lastTurnEnded = false
                    if (!ready.isCompleted) resumedRunning = true
                    if (turn == null && ready.isCompleted) ensureResumedTurn()
                }

                "message.delta" -> payload?.string("text")?.let { delta ->
                    val active = turn ?: run {
                        if (justFinishedTurn || lastTurnEnded) return
                        ensureResumedTurn()
                    } ?: return
                    sawLiveEventDuringResume = true
                    active.text(delta)
                }

                "reasoning.delta", "thinking.delta" -> payload?.string("text")?.let { delta ->
                    val active = turn ?: run {
                        if (justFinishedTurn || lastTurnEnded) return
                        ensureResumedTurn()
                    } ?: return
                    sawLiveEventDuringResume = true
                    active.reasoning(delta)
                }

                "reasoning.available" -> payload?.string("text")?.let { text ->
                    val active = turn ?: run {
                        if (justFinishedTurn || lastTurnEnded) return
                        ensureResumedTurn()
                    } ?: return
                    sawLiveEventDuringResume = true
                    active.reasoningAvailable(text)
                }

                "tool.start" -> payload?.let {
                    val active = turn ?: run {
                        if (justFinishedTurn || lastTurnEnded) return
                        ensureResumedTurn()
                    } ?: return
                    sawLiveEventDuringResume = true
                    active.toolStart(it)
                }

                "tool.progress" -> payload?.let {
                    val active = turn ?: run {
                        if (justFinishedTurn || lastTurnEnded) return
                        ensureResumedTurn()
                    } ?: return
                    sawLiveEventDuringResume = true
                    active.toolProgress(it)
                }

                "tool.complete" -> payload?.let {
                    val active = turn ?: run {
                        if (justFinishedTurn || lastTurnEnded) return
                        ensureResumedTurn()
                    } ?: return
                    sawLiveEventDuringResume = true
                    active.toolComplete(it)
                    val completedName = (it.string("name") ?: it.string("tool_name"))?.lowercase()
                    if (completedName == "clarify") {
                        val resultObj = it["result"] as? JsonObject
                        val reason = if (resultObj?.string("outcome") == "timed_out") "timeout" else "resolved"
                        requests.values.filter { req -> !req.ask.isApproval }.map { req -> req.ask.id }.forEach { reqId ->
                            settleRequest(reqId, reason, it)
                        }
                    }
                }

                "subagent.spawn_requested", "subagent.start", "subagent.progress", "subagent.tool" -> payload?.let {
                    val active = turn ?: run {
                        if (justFinishedTurn || lastTurnEnded) return
                        ensureResumedTurn()
                    } ?: return
                    sawLiveEventDuringResume = true
                    active.subagentUpdate(type, it)
                }

                "subagent.complete" -> payload?.let {
                    val active = turn ?: run {
                        if (justFinishedTurn || lastTurnEnded) return
                        ensureResumedTurn()
                    } ?: return
                    sawLiveEventDuringResume = true
                    active.subagentComplete(it)
                }

                "session.info", "session.usage" -> {
                    _sessionMetrics.value = mergeHermesSessionMetrics(_sessionMetrics.value, payload)
                }

                "todo.updated" -> {
                    _todoState.value = mergeHermesTodoState(_todoState.value, payload)
                }

                "btw.complete" -> payload?.let {
                    val taskId = it.string("task_id")?.trim().orEmpty()
                    val answerText = it.string("text")?.trim().orEmpty()
                    val questionText = it.string("question")?.trim().orEmpty()
                    if (taskId.isNotEmpty()) {
                        val result = HermesBtwResult(
                            taskId = taskId,
                            question = questionText,
                            answer = answerText,
                        )
                        val waiter = btwWaiters.remove(taskId)
                        if (waiter != null) {
                            waiter.complete(result)
                        } else {
                            if (earlyBtwResults.size >= 32) {
                                val iter = earlyBtwResults.entries.iterator()
                                if (iter.hasNext()) {
                                    iter.next()
                                    iter.remove()
                                }
                            }
                            earlyBtwResults[taskId] = result
                        }
                    }
                }

                "message.complete" -> {
                    if (payload != null && (payload["usage"] is JsonObject || payload["input_tokens"] != null || payload["total_tokens"] != null)) {
                        _sessionMetrics.value = mergeHermesSessionMetrics(_sessionMetrics.value, payload)
                    }
                    val text = payload?.string("text")
                    val status = payload?.string("status")?.lowercase()
                    val errorMsg = payload?.string("error") ?: payload?.string("failure_reason")
                    val persistedTurn = parsePersistedTurn(payload?.get("persisted_turn") as? JsonObject)
                    if (status == "error" && text.isNullOrEmpty() && !errorMsg.isNullOrBlank()) {
                        sawLiveEventDuringResume = true
                        justFinishedTurn = true
                        lastTurnEnded = true
                        clearRequests("本轮出错")
                        failTurn(IOException(errorMsg))
                    } else if (turn != null) {
                        sawLiveEventDuringResume = true
                        justFinishedTurn = true
                        lastTurnEnded = true
                        finishTurn(text, persistedTurn)
                    } else if (!text.isNullOrEmpty() && !justFinishedTurn && !lastTurnEnded && !ephemeral) {
                        sawLiveEventDuringResume = true
                        ensureResumedTurn()
                        justFinishedTurn = true
                        lastTurnEnded = true
                        finishTurn(text, persistedTurn)
                    } else {
                        justFinishedTurn = true
                        lastTurnEnded = true
                    }
                }

                "turn.end" -> {
                    sawLiveEventDuringResume = true
                    justFinishedTurn = true
                    lastTurnEnded = true
                    if (turn != null) {
                        finishTurn(payload?.string("text"))
                    }
                }

                "error", "turn.error" -> {
                    justFinishedTurn = true
                    lastTurnEnded = true
                    val failure = IOException(payload?.string("message") ?: "网关报错")
                    clearRequests("本轮出错")
                    failTurn(failure)
                    if (payload?.isInvalidSessionError() == true) {
                        disconnect(failure)
                    }
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            synchronized(stateLock) { disconnect(t) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            synchronized(stateLock) {
                webSocket.close(1000, null)
                socket = null
                disconnect(IOException("连接被关闭（$code）"))
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            synchronized(stateLock) { disconnect(IOException("连接被关闭（$code）")) }
        }

        fun disconnect(cause: Throwable, graceful: Boolean = false) {
            val wasActive = connection === this
            if (wasActive) {
                connection = null
                if (!closed) {
                    _connectionState.value = if (watchers.isNotEmpty()) {
                        HermesConnectionState.RECONNECTING
                    } else {
                        HermesConnectionState.DISCONNECTED
                    }
                }
            }
            replayingEvents = false
            parkedLiveEvents.clear()
            pendingTruncatedOpenRequests = null
            val allRequests = (requests.values + approvalReplies.values).toSet()
            for (request in allRequests) {
                val pending = request.attempt
                if (pending != null) {
                    forgetApprovalReply(pending)
                    resolveUnconfirmedAttempt(request, pending, "连接已断开，请重试")
                }
                val keepSubmission = wasActive && !closed && request.ask.isApproval && request.attempt != null
                removeRequest(request)
                if (keepSubmission) disconnectedApprovals.add(request)
            }
            approvalReplies.clear()
            replies.values.forEach { it.completeExceptionally(cause) }
            replies.clear()
            if (wasActive) {
                btwWaiters.values.forEach { it.completeExceptionally(cause) }
                btwWaiters.clear()
            }
            turn?.takeIf { it.submitConnection === this }?.submitAck?.completeExceptionally(cause)
            turn?.takeIf { it.submitConnection === this }?.submitReply?.completeExceptionally(cause)
            turn?.takeIf { it.submitConnection === this }?.submitResultDeferred?.complete(null)
            if (ephemeral) failTurn(cause)
            ready.completeExceptionally(cause)
            disconnected.complete(Unit)
            if (!graceful || socket?.close(1000, null) != true) socket?.cancel()
            socket = null
            link?.detach(closeIfIdle = graceful)
            link = null
        }

        suspend fun btwRpc(question: String): String {
            val response = withTimeoutOrNull(30_000L) {
                rpc("prompt.btw", sessionParams {
                    put("text", question)
                })
            } ?: throw IOException("Hermes 侧问请求超时")
            val error = response["error"] as? JsonObject
            if (error != null) {
                throw HermesRpcException(
                    (error["code"] as? JsonPrimitive)?.longOrNull,
                    error.string("message") ?: "Hermes 侧问请求失败",
                )
            }
            val result = response["result"] as? JsonObject
                ?: throw IOException("Hermes 侧问响应缺少结果")
            return result.string("task_id")?.takeIf { it.isNotBlank() }
                ?: throw IOException("Hermes 侧问响应缺少 task_id")
        }

        suspend fun attachmentRpc(method: String, fields: JsonObjectBuilder.() -> Unit = {}): JsonObject {
            val timeoutMs = when (method) {
                "image.attach_bytes", "file.attach" -> ATTACHMENT_UPLOAD_TIMEOUT_MS
                "image.list", "image.queue" -> ATTACHMENT_QUEUE_PROBE_TIMEOUT_MS
                else -> ATTACHMENT_CONTROL_TIMEOUT_MS
            }
            val response = withTimeoutOrNull(timeoutMs) { rpc(method, sessionParams(fields)) }
                ?: throw SocketTimeoutException(
                    when (method) {
                        "image.attach_bytes" -> "图片上传超时，可重试"
                        "file.attach" -> "文件上传超时，可重试"
                        else -> "Hermes 附件请求超时：$method"
                    },
                )
            val error = response["error"] as? JsonObject
            if (error != null) {
                throw HermesRpcException((error["code"] as? JsonPrimitive)?.longOrNull,
                    error.string("message") ?: "Hermes 附件请求失败")
            }
            return response["result"] as? JsonObject ?: throw IOException("Hermes 响应缺少附件结果")
        }

        @Volatile
        private var processListUnsupported: HermesRpcException? = null

        suspend fun listProcesses(): List<HermesProcess> {
            processListUnsupported?.let { throw it }
            val result = try {
                processRpc("process.list", PROCESS_LIST_TIMEOUT_MS)
            } catch (e: HermesRpcException) {
                if (e.code == -32601L) processListUnsupported = e
                throw e
            }
            return parseHermesProcesses(result)
        }

        suspend fun killProcess(processId: String) {
            val result = processRpc("process.kill", PROCESS_KILL_TIMEOUT_MS) {
                put("process_id", processId)
            }
            result.string("scope_stop_failed")?.let {
                throw IOException(result.string("error") ?: "Hermes 无法停止进程所属的 systemd scope：$it")
            }
            when (result.string("status")) {
                "killed", "already_exited" -> Unit
                "error", "not_found" -> throw IOException(result.string("error") ?: "Hermes 终止进程失败")
                else -> throw IOException("Hermes process.kill 返回了无法识别的状态")
            }
        }

        private suspend fun processRpc(
            method: String,
            timeoutMs: Long,
            fields: JsonObjectBuilder.() -> Unit = {},
        ): JsonObject {
            val response = withTimeoutOrNull(timeoutMs) { rpc(method, sessionParams(fields)) }
                ?: throw IOException("Hermes 请求超时：$method")
            val error = response["error"] as? JsonObject
            if (error != null) {
                throw HermesRpcException(
                    (error["code"] as? JsonPrimitive)?.longOrNull,
                    error.string("message") ?: "Hermes 请求失败：$method",
                    error["data"] as? JsonObject,
                )
            }
            return response["result"] as? JsonObject ?: throw IOException("Hermes 响应缺少 result：$method")
        }

        val explicitAttachments get() = sessionAuthority

        val isSessionAuthority get() = sessionAuthority

        private suspend fun checkedRpc(
            method: String,
            params: JsonObject,
            timeoutMs: Long = connectTimeoutMs,
        ): JsonObject {
            val response = withTimeoutOrNull(timeoutMs) { rpc(method, params) }
                ?: throw SocketTimeoutException("Hermes 请求超时：$method")
            val error = response["error"] as? JsonObject
            if (error != null) {
                throw HermesRpcException(
                    (error["code"] as? JsonPrimitive)?.longOrNull,
                    error.string("message") ?: "Hermes 请求失败：$method",
                    error["data"] as? JsonObject,
                )
            }
            return response["result"] as? JsonObject ?: throw IOException("Hermes 响应缺少 result：$method")
        }

        suspend fun mutateOnConnection(operation: String, payload: JsonObject): JsonObject {
            val targetSession = synchronized(stateLock) {
                storedSessionId?.takeIf { it.isNotBlank() } ?: sessionId?.takeIf { it.isNotBlank() }
            } ?: throw IOException("会话尚未连接")
            val cleanProfile = profile?.trim()?.takeIf { it.isNotEmpty() }
            val resumeResult = checkedRpc(
                method = "session.resume",
                params = buildJsonObject {
                    put("session_id", targetSession)
                    put("omit_messages", true)
                    put("defer_history", true)
                    cleanProfile?.let { put("profile", it) }
                },
            )
            val fence = fenceValuesFrom(resumeResult)
            val initialRevision = fence?.first ?: 0
            val initialGeneration = fence?.second ?: 0
            fun frame(revision: Int, generation: Int?) = buildJsonObject {
                put("session_id", targetSession)
                put("request_id", UUID.randomUUID().toString().replace("-", ""))
                put("operation", operation)
                put("expected_revision", revision)
                generation?.let { put("expected_generation", it) }
                put("payload", payload)
                cleanProfile?.let { put("profile", it) }
            }
            val result = try {
                checkedRpc("session.mutate", frame(initialRevision, initialGeneration))
            } catch (e: HermesRpcException) {
                val reason = e.reason.orEmpty()
                if (reason != "revision_conflict" && reason != "stale_generation") throw e
                val revision = e.intField("revision") ?: throw e
                val generation = e.intField("execution_generation") ?: initialGeneration
                checkedRpc("session.mutate", frame(revision, generation))
            }
            result.requestId("execution_generation")?.let { gen ->
                synchronized(stateLock) { executionGeneration = gen }
            }
            return result
        }

        suspend fun branchSession(
            name: String? = null,
            count: Int? = null,
            whole: Boolean = count == null,
            throughMessageId: Long? = null,
            idempotencyKey: String = "rikka-branch-${UUID.randomUUID()}",
        ): HermesBranchResult {
            val cleanName = name?.trim()?.takeIf { it.isNotEmpty() }
            val cleanProfile = profile?.trim()?.takeIf { it.isNotEmpty() }
            val fallbackParent = synchronized(stateLock) { storedSessionId ?: sessionId }
            if (sessionAuthority) {
                if (!whole && throughMessageId == null) {
                    throw IOException("缺少目标消息的服务端行 ID，无法在该位置创建分支")
                }
                try {
                    val mutated = mutateOnConnection(
                        operation = "branch",
                        payload = buildJsonObject {
                            cleanName?.let { put("title", it) }
                            throughMessageId?.let { put("through_message_id", it) }
                        },
                    )
                    return parseBranchResult(
                        result = mutated,
                        fallbackParent = fallbackParent,
                        fallbackTitle = cleanName,
                        localAttachment = localAttachment,
                    )
                } catch (e: HermesRpcException) {
                    if (e.code != -32601L) throw e
                }
            }
            val useWhole = whole && count == null
            if (!useWhole && count == null) {
                throw IOException("较早历史尚未加载完整，无法在该消息处创建分支，请先向上加载全部历史")
            }
            val method = if (useWhole) "session.branch_whole" else "session.branch"
            val result = checkedRpc(
                method = method,
                params = sessionParams {
                    cleanProfile?.let { put("profile", it) }
                    cleanName?.let { put("name", it) }
                    if (!useWhole) count?.let { put("count", it) }
                    idempotencyKey.takeIf { it.isNotBlank() }?.let { put("idempotency_key", it) }
                },
            )
            return parseBranchResult(
                result = result,
                fallbackParent = fallbackParent,
                fallbackTitle = cleanName,
                localAttachment = localAttachment,
            )
        }

        fun attachmentQueueRuntime(): String? = sessionId.takeUnless { sessionAuthority }

        /** Returns the runtime whose queue still needs to be checked by the next upload. */
        suspend fun checkAttachmentQueue(hasImage: Boolean): String? {
            val runtime = attachmentQueueRuntime() ?: return null
            val knownPaths = uncertainAttachmentPaths(runtime) ?: return null
            val now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
            val (started, attempts) = attachmentQueueAttempts[runtime]
                ?.takeIf { now - it.first < ATTACHMENT_QUEUE_RETRY_WINDOW_MS } ?: (now to 0)
            if (attempts >= MAX_ATTACHMENT_QUEUE_ATTEMPTS) throw HermesAttachmentQueueException()
            attachmentQueueAttempts[runtime] = started to (attempts + 1)

            val listedPaths = listAttachmentQueue()
            val paths = listedPaths ?: knownPaths
            var remaining: Long? = null
            if (paths.isNotEmpty()) {
                val failedPaths = mutableSetOf<String>()
                for (path in paths) {
                    val result = runCatching { detachImage(path) }
                    val error = result.exceptionOrNull()
                    if (error != null) {
                        if (error is CancellationException) throw error
                        failedPaths.add(path)
                        continue
                    }
                    remaining = result.getOrThrow().imageQueueCount()
                }
                if (failedPaths.isNotEmpty() && remaining != 0L) {
                    markAttachmentQueueUncertain(runtime, failedPaths)
                    throw HermesAttachmentQueueException()
                }
            }
            if (remaining == 0L || (remaining == null && listedPaths != null)) {
                clearAttachmentQueueUncertain(runtime)
                return null
            }
            if (paths.isNotEmpty()) markAttachmentQueueUncertain(runtime, emptySet())
            if (hasImage) return runtime

            // Legacy text-only submits can consume staged images and have no upload count to check.
            val count = remaining ?: runCatching { detachImage("rikka-queue-check-${UUID.randomUUID()}") }
                .getOrElse {
                    if (it is CancellationException) throw it
                    throw HermesAttachmentQueueException(it)
                }.imageQueueCount()
            if (count != 0L) throw HermesAttachmentQueueException()
            clearAttachmentQueueUncertain(runtime)
            return null
        }

        suspend fun detachImage(path: String): JsonObject = attachmentRpc("image.detach") { put("path", path) }

        private suspend fun listAttachmentQueue(): Set<String>? {
            for (method in listOf("image.list", "image.queue")) {
                if (method in unsupportedAttachmentQueueMethods) continue
                val result = runCatching { attachmentRpc(method) }.getOrElse {
                    if (it is CancellationException) throw it
                    if (it is HermesRpcException && it.code == -32601L) unsupportedAttachmentQueueMethods.add(method)
                    null
                }
                val entries = (result?.get("images") ?: result?.get("paths") ?: result?.get("queue")
                    ?: result?.get("attachments")) as? JsonArray ?: continue
                val paths = entries.mapNotNull { entry ->
                    when (entry) {
                        is JsonObject -> entry.string("path")
                        is JsonPrimitive -> entry.takeIf { it.isString }?.contentOrNull
                        else -> null
                    }?.takeIf(String::isNotBlank)
                }
                val count = result?.imageQueueCount()
                if (paths.size == entries.size && (count == null || count == paths.size.toLong())) {
                    return paths.toSet()
                }
            }
            return null
        }

        fun checkCanSubmit() {
            if (sessionId == null) throw IOException("会话尚未连接")
            check(turn == null && requests.isEmpty()) { "Hermes 会话仍有轮次或审批等待处理" }
        }

        fun submit(
            text: String,
            images: List<JsonObject> = emptyList(),
            ack: CompletableDeferred<Unit>? = null,
            truncation: HermesPromptTruncation? = null,
            reply: CompletableDeferred<JsonObject>? = null,
        ): Flow<StreamChunk> = submitTurn(
            text = text,
            images = images,
            ack = ack,
            truncation = truncation,
            reply = reply,
        ).chunks

        fun submitTurn(
            text: String,
            images: List<JsonObject> = emptyList(),
            ack: CompletableDeferred<Unit>? = null,
            truncation: HermesPromptTruncation? = null,
            reply: CompletableDeferred<JsonObject>? = null,
        ): HermesLiveTurn {
            checkCanSubmit()
            clearExpiredCardsForConversation()
            justFinishedTurn = false
            lastTurnEnded = false
            val current = Turn(
                requestId = nextId++,
                submitConnection = this,
                promptText = text,
                submitAck = ack,
                submitReply = reply,
            )
            turn = current
            try {
                send(current.requestId!!, "prompt.submit", sessionParams {
                    put("text", text)
                    if (sessionAuthority && truncation == null) {
                        put("submission_id", UUID.randomUUID().toString())
                        if (images.isNotEmpty()) put("attachments", JsonArray(images))
                    }
                    if (truncation != null) {
                        put("confirm_truncate", truncation.confirmTruncate)
                        truncation.truncateBeforeRowId?.let { put("truncate_before_row_id", it) }
                        truncation.truncateBeforeMessageId?.takeIf { it.isNotBlank() }
                            ?.let { put("truncate_before_message_id", it) }
                        truncation.truncateBeforeUserOrdinal?.let { put("truncate_before_user_ordinal", it) }
                        truncation.confirmEmptyTruncate?.let { put("confirm_empty_truncate", it) }
                        truncation.confirmDeepTruncate?.let { put("confirm_deep_truncate", it) }
                        truncation.rebindSurvivorRowIds?.let { ids ->
                            put("rebind_survivor_row_ids", JsonArray(ids.map(::JsonPrimitive)))
                        }
                    }
                })
            } catch (e: IOException) {
                failTurn(e)
                throw e
            }
            return HermesLiveTurn(
                chunks = current.events.receiveAsFlow(),
                awaitSubmitResult = { current.submitResultDeferred.await() },
                awaitPersistedTurn = { current.persistedTurnDeferred.await() },
            )
        }

        fun clearRequests(summary: String) {
            val allRequests = (requests.values + approvalReplies.values + disconnectedApprovals).toSet()
            for (request in allRequests) {
                val pending = request.attempt
                removeRequest(request)
                if (pending == null) {
                    request.turn?.recordRequest(request, summary, failed = true)
                } else {
                    val settlement = request.pendingServerSettlement
                    if (settlement != null) {
                        finalizeFromServerSettlement(request, settlement)
                    } else if (request.ask.isApproval) {
                        forgetApprovalReply(pending)
                        val outcome = resolveUnconfirmedAttempt(request, pending, "未收到服务端确认")
                        request.attempt = null
                        recordSettledOutcome(request, outcome)
                    } else {
                        request.attempt = null
                        pending.rpcId?.let { approvalReplies.remove(it) }
                        val outcome = HermesAnswerResult.Cancelled(summary)
                        recordSettledOutcome(request, outcome)
                        request.turn?.recordRequest(request, summary, failed = true)
                        pending.outcome.complete(outcome)
                    }
                }
            }
            approvalReplies.clear()
        }

        private fun send(id: Long, method: String, params: JsonObject) {
            val request = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }
            if (!sendFrame(request)) throw IOException("发送失败：$method")
        }
    }

    private val HermesAsk.key get() = RequestKey(connectionKey, conversationId, id)

    private fun JsonObject.requestId(key: String): JsonPrimitive? =
        (get(key) as? JsonPrimitive)?.takeIf { value ->
            value != JsonNull && (value.isString || value.booleanOrNull == null)
        }

    private class RpcTarget(
        val id: Long,
        val response: CompletableDeferred<JsonObject>,
    )

    private data class ServerSettlement(val reason: String?, val handledByOther: Boolean)

    private data class SettlementDisplay(
        val summary: String,
        val failed: Boolean,
        val outcome: HermesAnswerResult,
    )

    private enum class ApprovalReplyKind {
        CONFIRMED,
        HANDLED_ELSEWHERE,
        CANCELLED,
        UNCONFIRMED,
    }

    private sealed interface AnswerStart {
        data class Immediate(val result: HermesAnswerResult) : AnswerStart
        data class InFlight(val request: RequestState, val attempt: AnswerAttempt, val owner: Boolean) : AnswerStart
    }

    private class RequestState(
        val ask: HermesAsk,
        val viaRpc: Boolean,
        var turn: Turn?,
        initialIds: List<JsonPrimitive>,
    ) {
        var attempt: AnswerAttempt? = null
        var pendingServerSettlement: ServerSettlement? = null
        var expiryJob: Job? = null
        private val aliasIds = LinkedHashSet<JsonPrimitive>(initialIds)

        fun addAliases(ids: Collection<JsonPrimitive>) {
            aliasIds.addAll(ids)
        }

        fun allIds(): List<JsonPrimitive> = aliasIds.toList()
    }

    private class AnswerAttempt(val choice: String?, var rpcId: Long?, val payload: JsonObject? = null) {
        val outcome = CompletableDeferred<HermesAnswerResult>()
        var approvalParams: JsonObject? = null
        var recordedSummary: String? = null

        fun approvalSummary(detail: String? = null): String {
            val decision = when (choice) {
                "deny" -> "拒绝"
                "always" -> "总是允许"
                "session" -> "本会话允许"
                else -> "允许"
            }
            return if (detail == null) "已提交：$decision" else "已提交：$decision（$detail）"
        }
    }

    private inner class Turn(
        val requestId: Long?,
        val submitConnection: Connection?,
        val promptText: String?,
        val submitAck: CompletableDeferred<Unit>? = null,
        val submitReply: CompletableDeferred<JsonObject>? = null,
    ) {
        val events = Channel<StreamChunk>(Channel.UNLIMITED)
        val finished = CompletableDeferred<Unit>()
        val submitResultDeferred = CompletableDeferred<HermesPromptSubmitResult?>()
        val persistedTurnDeferred = CompletableDeferred<HermesPersistedTurn?>()
        private val requestToolCallIds = mutableMapOf<JsonPrimitive, String>()
        private val openRequests = mutableMapOf<String, Set<JsonPrimitive>>()
        private val toolIds = mutableSetOf<String>()
        private var textId: String? = null
        private var reasoningId: String? = null
        private var reasoningHasContent = false
        private var reasoningTrailingNewlines = 0
        private var leakedReasoningStarted = false
        private val emittedText = StringBuilder()
        private val textFilter = LeakedThinkingTextFilter(
            onText = ::emitTextDelta,
            onReasoning = ::emitLeakedReasoningDelta,
            onReasoningDone = ::endReasoning,
        )

        fun seedText(text: String?) {
            if (!text.isNullOrEmpty() && emittedText.isEmpty()) {
                emittedText.append(text)
                textFilter.markMidBlock()
            }
        }

        fun text(delta: String) {
            if (delta.isEmpty()) return
            emittedText.append(delta)
            textFilter.feed(delta)
        }

        fun reasoning(delta: String) {
            endText()
            emitReasoningDelta(delta)
        }

        fun reasoningAvailable(text: String) {
            if (text.isEmpty()) return
            reasoning(text)
            endReasoning()
        }

        private fun emitTextDelta(delta: String) {
            if (delta.isEmpty()) return
            endReasoning()
            val id = textId ?: UUID.randomUUID().toString().also { textId = it }
            events.trySend(StreamChunk.TextDelta(id, delta))
        }

        private fun emitLeakedReasoningDelta(delta: String) {
            if (delta.isEmpty()) return
            if (!leakedReasoningStarted) {
                leakedReasoningStarted = true
                if (reasoningId != null && reasoningHasContent && reasoningTrailingNewlines < 2) {
                    val separator = if (reasoningTrailingNewlines == 1) "\n" else "\n\n"
                    emitReasoningDelta(separator)
                }
            }
            emitReasoningDelta(delta)
        }

        private fun emitReasoningDelta(delta: String) {
            if (delta.isEmpty()) return
            val id = reasoningId ?: UUID.randomUUID().toString().also {
                reasoningId = it
                events.trySend(StreamChunk.ReasoningStart(it))
            }
            events.trySend(StreamChunk.ReasoningDelta(id, delta))
            reasoningHasContent = true
            reasoningTrailingNewlines = countTrailingNewlines(delta, reasoningTrailingNewlines)
        }

        fun toolStart(payload: JsonObject) {
            val id = payload.string("tool_id") ?: payload.string("tool_call_id") ?: return
            val name = payload.string("name") ?: payload.string("tool_name") ?: return
            if (!toolIds.add(id)) return
            endText()
            endReasoning()
            val input = payload["args"].unlessNull() ?: payload["args_text"].unlessNull()
            val metadata = HermesToolMeta.buildToolMetadata(
                toolName = name,
                input = input,
                context = payload.string("context") ?: payload.string("preview"),
                labels = payload["labels"].unlessNull(),
            )
            events.trySend(StreamChunk.ServerToolStart(
                id = id,
                toolName = name,
                input = input,
                metadata = metadata,
            ))
        }

        fun toolProgress(payload: JsonObject) {
            val id = payload.string("tool_id") ?: payload.string("tool_call_id") ?: return
            val name = payload.string("name") ?: payload.string("tool_name") ?: ""
            if (id !in toolIds && name.isNotBlank()) {
                toolIds.add(id)
                endText()
                endReasoning()
            }
            val percent = (payload["percent"] as? JsonPrimitive)?.intOrNull
            val progress = (payload["progress"] as? JsonPrimitive)?.doubleOrNull
            val total = (payload["total"] as? JsonPrimitive)?.doubleOrNull
            val message = payload.string("message")
            val progressText = listOfNotNull(
                percent?.let { "$it%" } ?: if (progress != null && total != null && total > 0.0) {
                    "${progress.toInt()}/${total.toInt()}"
                } else {
                    null
                },
                message,
            ).joinToString(" · ").takeIf { it.isNotBlank() } ?: return
            val metadata = HermesToolMeta.buildToolMetadata(
                toolName = name,
                progressText = progressText,
            )
            events.trySend(StreamChunk.ServerToolStart(
                id = id,
                toolName = name,
                metadata = metadata,
            ))
        }

        fun toolComplete(payload: JsonObject) {
            val id = payload.string("tool_id") ?: payload.string("tool_call_id") ?: return
            val name = payload.string("name") ?: payload.string("tool_name").orEmpty()
            if (id !in toolIds) toolStart(payload)
            val result = payload["result"].unlessNull()
            val resultObject = result as? JsonObject
            val failed = (payload["is_error"] as? JsonPrimitive)?.booleanOrNull ?: resultObject.indicatesFailure()
            val input = payload["args"].unlessNull()
            val metadata = HermesToolMeta.buildToolMetadata(
                toolName = name,
                input = input,
                summary = payload.string("summary"),
                durationSeconds = (payload["duration_s"] as? JsonPrimitive)?.doubleOrNull,
                inlineDiff = payload.string("inline_diff"),
                labels = payload["labels"].unlessNull(),
                clearProgress = true,
            )
            events.trySend(StreamChunk.ServerToolEnd(
                id = id,
                input = input,
                output = result ?: payload["result_text"].unlessNull(),
                status = if (failed) ServerToolStatus.FAILED else ServerToolStatus.COMPLETED,
                metadata = metadata,
            ))
        }

        private fun subagentId(payload: JsonObject): String {
            val raw = payload.string("subagent_id")
                ?: payload.string("delegation_id")
                ?: payload.string("child_session_id")
                ?: "task-${(payload["task_index"] as? JsonPrimitive)?.intOrNull ?: 0}"
            return "hermes-subagent:$raw"
        }

        private fun buildSubagentMetadata(eventType: String, payload: JsonObject): JsonObject = buildJsonObject {
            put(HermesToolMeta.KEY_KIND, HermesToolKind.SUBAGENT.wireValue)
            payload.string("goal")?.let { put(HermesToolMeta.KEY_SUBAGENT_GOAL, it) }
            val status = payload.string("status") ?: when (eventType) {
                "subagent.spawn_requested" -> "queued"
                "subagent.complete" -> "completed"
                else -> "running"
            }
            put(HermesToolMeta.KEY_SUBAGENT_STATUS, status)
            payload.string("model")?.let { put(HermesToolMeta.KEY_SUBAGENT_MODEL, it) }
            (payload["tool_count"] as? JsonPrimitive)?.intOrNull?.let { put(HermesToolMeta.KEY_SUBAGENT_TOOL_COUNT, it) }
            (payload["duration_seconds"] as? JsonPrimitive)?.doubleOrNull?.let { put(HermesToolMeta.KEY_DURATION_S, it) }
            payload.string("tool_name")?.let { put(HermesToolMeta.KEY_SUBAGENT_CURRENT_TOOL, it) }
            (payload.string("tool_preview") ?: payload.string("text"))?.let {
                put(HermesToolMeta.KEY_SUBAGENT_CURRENT_PREVIEW, it)
            }
            payload.string("summary")?.let { put(HermesToolMeta.KEY_SUMMARY, it) }
            payload.string("child_session_id")?.let { put(HermesToolMeta.KEY_SUBAGENT_CHILD_SESSION, it) }
            (payload["files_read"] as? JsonArray)?.let { put(HermesToolMeta.KEY_SUBAGENT_FILES_READ, it) }
            (payload["files_written"] as? JsonArray)?.let { put(HermesToolMeta.KEY_SUBAGENT_FILES_WRITTEN, it) }
            (payload["output_tail"] as? JsonArray)?.let { put(HermesToolMeta.KEY_SUBAGENT_OUTPUT_TAIL, it) }
        }

        fun subagentUpdate(eventType: String, payload: JsonObject) {
            val id = subagentId(payload)
            if (toolIds.add(id)) {
                endText()
                endReasoning()
            }
            events.trySend(StreamChunk.ServerToolStart(
                id = id,
                toolName = "子 Agent",
                input = payload.string("goal")?.let { buildJsonObject { put("goal", it) } },
                metadata = buildSubagentMetadata(eventType, payload),
            ))
        }

        fun subagentComplete(payload: JsonObject) {
            val id = subagentId(payload)
            if (toolIds.add(id)) {
                endText()
                endReasoning()
                events.trySend(StreamChunk.ServerToolStart(
                    id = id,
                    toolName = "子 Agent",
                    input = payload.string("goal")?.let { buildJsonObject { put("goal", it) } },
                    metadata = buildSubagentMetadata("subagent.complete", payload),
                ))
            }
            val statusText = payload.string("status")?.lowercase()
            val failed = statusText in setOf("failed", "error", "cancelled", "canceled", "interrupted", "timeout")
            events.trySend(StreamChunk.ServerToolEnd(
                id = id,
                output = payload.string("summary")?.let(::JsonPrimitive) ?: payload["output_tail"].unlessNull(),
                status = if (failed) ServerToolStatus.FAILED else ServerToolStatus.COMPLETED,
                metadata = buildSubagentMetadata("subagent.complete", payload),
            ))
        }

        fun startRequest(request: RequestState): String {
            val ids = request.allIds()
            val existingToolId = ids.firstNotNullOfOrNull { requestToolCallIds[it] }
            if (existingToolId != null) {
                ids.forEach { requestToolCallIds[it] = existingToolId }
                openRequests[existingToolId]?.let { existing ->
                    openRequests[existingToolId] = existing + ids
                }
                return existingToolId
            }
            val ask = request.ask
            val toolCallId = "hermes-request:${ask.id}"
            ids.forEach { requestToolCallIds[it] = toolCallId }
            openRequests[toolCallId] = ids.toSet()
            endText()
            endReasoning()
            events.trySend(StreamChunk.ServerToolStart(
                id = toolCallId,
                toolName = if (ask.isApproval) "审批" else "提问",
                input = ask.description.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            ))
            return toolCallId
        }

        fun recordRequest(request: RequestState, summary: String, failed: Boolean = false) {
            val toolCallId = startRequest(request)
            openRequests.remove(toolCallId)
            events.trySend(StreamChunk.ServerToolEnd(
                id = toolCallId,
                status = if (failed) ServerToolStatus.FAILED else ServerToolStatus.COMPLETED,
                metadata = buildJsonObject { put("summary", summary) },
            ))
        }

        fun reconcileResolvedRequests(activeIds: Set<JsonPrimitive>) {
            val resolvedToolIds = openRequests.entries
                .filter { (_, ids) -> ids.none { it in activeIds } }
                .map { it.key }
            for (toolCallId in resolvedToolIds) {
                openRequests.remove(toolCallId)
                events.trySend(StreamChunk.ServerToolEnd(
                    id = toolCallId,
                    status = ServerToolStatus.COMPLETED,
                    metadata = buildJsonObject { put("summary", "服务器已处理") },
                ))
            }
        }

        fun catchUpText(snapshot: String) {
            if (snapshot.isEmpty()) return
            val emitted = emittedText.toString()
            when {
                emitted.isEmpty() -> text(snapshot)
                snapshot.length > emitted.length && snapshot.startsWith(emitted) ->
                    text(snapshot.substring(emitted.length))
            }
        }

        fun finish(finalText: String?) {
            if (!finalText.isNullOrEmpty()) {
                catchUpText(finalText)
            }
            endText()
            endReasoning()
            events.trySend(StreamChunk.Finish())
            events.close()
        }

        private fun endText() {
            textFilter.finishBlock()
            leakedReasoningStarted = false
            textId?.let { events.trySend(StreamChunk.TextEnd(it)) }
            textId = null
        }

        private fun endReasoning() {
            reasoningId?.let { events.trySend(StreamChunk.ReasoningEnd(it)) }
            reasoningId = null
            reasoningHasContent = false
            reasoningTrailingNewlines = 0
            leakedReasoningStarted = false
        }
    }

    private fun JsonElement?.unlessNull() = takeUnless { it == JsonNull }

    private fun JsonObject.isSessionGoneError(): Boolean {
        val text = errorText()
        if (text.isBlank()) return false
        return "session_not_found" in text ||
            "session not found" in text ||
            "no such session" in text ||
            "unknown session" in text ||
            "invalid session" in text ||
            "missing session" in text ||
            "会话不存在" in text ||
            "会话已失效" in text ||
            ("session" in text && (
                "not found" in text ||
                    "does not exist" in text ||
                    "expired" in text ||
                    "deleted" in text ||
                    "gone" in text ||
                    "closed" in text ||
                    "invalid" in text
                ))
    }

    private fun JsonObject.isInvalidSessionError(): Boolean {
        val code = (get("code") as? JsonPrimitive)?.longOrNull
        if (code in setOf(401L, 403L, 4401L, 4403L, 429L, 500L, 502L, 503L, 504L, -32601L)) return false
        val text = errorText()
        if ("unauthorized" in text || "forbidden" in text || "permission" in text ||
            "rate limit" in text || "internal error" in text
        ) {
            return false
        }
        if (code in setOf(404L, 4404L, 410L, 4410L, -32004L)) return true
        if (text.isBlank()) return false
        return isSessionGoneError() || "not found" in text || "does not exist" in text
    }

    private fun JsonObject.errorText(): String = listOfNotNull(
        string("message"),
        (get("data") as? JsonPrimitive)?.contentOrNull,
        (get("data") as? JsonObject)?.string("code"),
        (get("data") as? JsonObject)?.string("reason"),
        (get("data") as? JsonObject)?.string("message"),
    ).joinToString(" ").lowercase()

    private fun JsonObject?.indicatesOtherResponder(): Boolean {
        if (this == null) return false
        if ((get("handled_by_other") as? JsonPrimitive)?.booleanOrNull == true) return true
        if ((get("other_client") as? JsonPrimitive)?.booleanOrNull == true) return true
        val reason = string("reason")?.lowercase()
        if (reason in setOf("resolved_elsewhere", "other_client", "handled_elsewhere", "already_resolved")) {
            return true
        }
        val responder = (string("resolved_by") ?: string("responder"))?.lowercase()
        return responder == "other" || responder == "other_client"
    }

    private fun JsonObject.settledReason(): String? {
        val raw = string("reason") ?: string("status") ?: return "resolved"
        return normalizeSettleReason(raw)
    }

    private fun normalizeSettleReason(raw: String?): String? = when (raw?.lowercase()) {
        null -> null
        "resolved", "approved", "denied", "allowed", "settled", "completed",
        "resolved_elsewhere", "other_client", "handled_elsewhere", "already_resolved" -> "resolved"
        "timeout", "timed_out", "expired" -> "timeout"
        "interrupted" -> "interrupted"
        else -> raw.lowercase()
    }

    private fun JsonObject?.cancelReason(): String? {
        if (this == null) return null
        val text = listOfNotNull(string("reason"), string("status"), errorText())
            .joinToString(" ")
            .lowercase()
        return when {
            "timeout" in text || "timed_out" in text || "timed out" in text || "expired" in text -> "timeout"
            "interrupted" in text -> "interrupted"
            "cancel" in text || "withdraw" in text -> "cancelled"
            else -> null
        }
    }

    private fun resolveClarifyTimeoutMs(params: JsonObject, capMs: Long): Long {
        val fromMs = (params["timeout_ms"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L }
        val fromSec = (params["timeout_s"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { (it * 1000.0).toLong() }
        val serverTimeout = fromMs ?: fromSec ?: capMs
        return minOf(serverTimeout, capMs).coerceAtLeast(1L)
    }

    private fun clarifyAnswerSummary(payload: JsonObject?): String {
        val answers = payload?.get("answers") as? JsonObject ?: return "已回答"
        if (answers.isEmpty()) return "已跳过"
        val skippedCount = answers.values.count { it == JsonNull }
        return when {
            skippedCount == answers.size -> "已跳过"
            skippedCount > 0 -> "已回答（含跳过）"
            else -> "已回答"
        }
    }

    private fun serverSettlementDisplay(
        settlement: ServerSettlement,
        isViaRpc: Boolean,
        hadLocalAttempt: Boolean,
        ask: HermesAsk? = null,
        attemptPayload: JsonObject? = null,
    ): SettlementDisplay = when (settlement.reason) {
        "timeout" -> if (ask != null && !ask.isApproval) {
            SettlementDisplay("已过期（未回答）", failed = true, HermesAnswerResult.Cancelled("提问已过期，已标记为未回答"))
        } else {
            SettlementDisplay("等待超时", failed = true, HermesAnswerResult.Cancelled("等待超时"))
        }
        "interrupted" -> SettlementDisplay("已中断", failed = true, HermesAnswerResult.Cancelled("已中断"))
        "resolved" -> when {
            !hadLocalAttempt || settlement.handledByOther -> SettlementDisplay(
                summary = "已在其他客户端处理",
                failed = false,
                outcome = HermesAnswerResult.HandledElsewhere,
            )
            ask != null && !ask.isApproval -> SettlementDisplay(
                summary = clarifyAnswerSummary(attemptPayload),
                failed = false,
                outcome = HermesAnswerResult.Confirmed,
            )
            !isViaRpc -> SettlementDisplay(
                summary = "服务器已处理",
                failed = false,
                outcome = HermesAnswerResult.Confirmed,
            )
            else -> SettlementDisplay(
                summary = "服务器已处理",
                failed = false,
                outcome = HermesAnswerResult.Confirmed,
            )
        }
        else -> SettlementDisplay("请求已撤回", failed = true, HermesAnswerResult.Cancelled("请求已撤回"))
    }

    private fun classifyApprovalReply(
        result: JsonObject?,
        error: JsonObject?,
        settlement: ServerSettlement?,
    ): ApprovalReplyKind {
        if (error == null) {
            val status = result?.string("status")?.lowercase()
            val resolvedCount = (result?.get("resolved") as? JsonPrimitive)?.longOrNull
            val resolvedBool = (result?.get("resolved") as? JsonPrimitive)?.booleanOrNull
            val okBool = (result?.get("ok") as? JsonPrimitive)?.booleanOrNull
            val acceptedBool = (result?.get("accepted") as? JsonPrimitive)?.booleanOrNull
            val appliedBool = (result?.get("applied") as? JsonPrimitive)?.booleanOrNull
            val alreadyResolved =
                (result?.get("already_resolved") as? JsonPrimitive)?.booleanOrNull == true ||
                    (result?.get("already_settled") as? JsonPrimitive)?.booleanOrNull == true
            val handledByOther = result.indicatesOtherResponder()
            val resultCancel = result.cancelReason()
            return when {
                status in setOf("timeout", "timed_out", "expired", "interrupted", "cancelled", "canceled", "withdrawn") ||
                    resultCancel != null -> ApprovalReplyKind.CANCELLED

                alreadyResolved || handledByOther ||
                    status in setOf(
                        "already_resolved",
                        "already_settled",
                        "already_handled",
                        "settled",
                        "stale",
                        "not_found",
                        "not_pending",
                        "missing",
                        "noop",
                        "ignored",
                        "superseded",
                        "conflict",
                        "duplicate",
                    ) ||
                    resolvedCount == 0L ||
                    resolvedBool == false -> ApprovalReplyKind.HANDLED_ELSEWHERE

                (status in setOf("resolved", "accepted", "approved", "denied", "applied", "ok")) ||
                    (resolvedCount != null && resolvedCount > 0L) ||
                    resolvedBool == true ||
                    okBool == true ||
                    acceptedBool == true ||
                    appliedBool == true -> ApprovalReplyKind.CONFIRMED

                settlement?.reason == "resolved" -> ApprovalReplyKind.HANDLED_ELSEWHERE
                settlement != null -> ApprovalReplyKind.CANCELLED
                else -> ApprovalReplyKind.UNCONFIRMED
            }
        }
        if (error.cancelReason() != null) return ApprovalReplyKind.CANCELLED
        if (settlement != null) {
            return if (settlement.reason == "resolved") {
                ApprovalReplyKind.HANDLED_ELSEWHERE
            } else {
                ApprovalReplyKind.CANCELLED
            }
        }
        if (error.isSessionGoneError()) {
            return ApprovalReplyKind.UNCONFIRMED
        }
        val code = (error["code"] as? JsonPrimitive)?.longOrNull
        val text = error.errorText()
        return when {
            code == 409L || code == 4409L || code == 404L || code == 4404L || code == 410L ||
                "already resolved" in text ||
                "already settled" in text ||
                "already answered" in text ||
                "already handled" in text ||
                "already decided" in text ||
                "already completed" in text ||
                "handled by another" in text ||
                "other client" in text ||
                "superseded" in text ||
                "stale" in text ||
                "conflict" in text ||
                "not pending" in text ||
                "no pending" in text ||
                "not found" in text ||
                "unknown prompt" in text ||
                "unknown request" in text ||
                "no such approval" in text ||
                "no active approval" in text -> ApprovalReplyKind.HANDLED_ELSEWHERE

            else -> ApprovalReplyKind.UNCONFIRMED
        }
    }

    private fun extractTranscriptMessages(data: JsonObject): List<HermesTranscriptMessage> {
        val messages = (data["messages"] as? JsonArray)
            ?.filterIsInstance<JsonObject>()
            .orEmpty()
        if (messages.isEmpty()) return emptyList()
        val result = mutableListOf<HermesTranscriptMessage>()
        for (message in messages) {
            val role = message.string("role")?.lowercase() ?: continue
            if (role != "user" && role != "assistant") continue
            val text = message.extractMessageText()
            if (text.isEmpty()) continue
            if (role == "assistant" && result.lastOrNull()?.role == "assistant") {
                val prev = result.removeAt(result.lastIndex)
                result.add(prev.copy(text = prev.text + text))
            } else {
                result.add(HermesTranscriptMessage(role = role, text = text))
            }
        }
        return result
    }

    private fun extractResumedAssistantText(data: JsonObject, promptText: String?): String? {
        data.string("final_text")?.let { return it }
        data.string("last_assistant_text")?.let { return it }
        data.string("partial_text")?.let { return it }
        data.string("current_text")?.let { return it }
        val messages = (data["messages"] as? JsonArray)
            ?.filterIsInstance<JsonObject>()
            .orEmpty()
        if (messages.isEmpty()) return null
        val targetPrompt = promptText?.trim()
        val lastUserIndex = messages.indexOfLast { it.string("role") == "user" }
        if (lastUserIndex < 0) return null
        if (!targetPrompt.isNullOrEmpty() &&
            messages[lastUserIndex].extractMessageText().trim() != targetPrompt
        ) {
            return null
        }
        if (lastUserIndex >= messages.lastIndex) return null
        val assistantText = messages.subList(lastUserIndex + 1, messages.size)
            .filter { it.string("role") == "assistant" }
            .map { it.extractMessageText() }
            .filter { it.isNotEmpty() }
            .joinToString("")
        return assistantText.takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.extractMessageText(): String {
        string("text")?.let { return it }
        return when (val content = get("content")) {
            is JsonPrimitive -> content.contentOrNull.orEmpty()
            is JsonArray -> content.filterIsInstance<JsonObject>()
                .filter { it.string("type") == null || it.string("type") == "text" }
                .mapNotNull { it.string("text") ?: it.string("content") }
                .joinToString("")
            else -> ""
        }
    }

    private fun <T> CompletableDeferred<T>.completedOrNull(): T? =
        if (isCompleted && !isCancelled) runCatching { getCompleted() }.getOrNull() else null

    private fun JsonObject?.indicatesFailure(): Boolean {
        if (this == null) return false
        val error = get("error").unlessNull()
        val exitCode = (get("exit_code") as? JsonPrimitive)?.longOrNull ?: 0L
        val status = string("status")?.lowercase()
        return exitCode != 0L || status == "failed" || status == "error" ||
            (get("success") as? JsonPrimitive)?.booleanOrNull == false ||
            error is JsonObject || string("error")?.isNotBlank() == true ||
            string("user_summary")?.isNotBlank() == true
    }

    /** Wire queue recovery to the same preferences used by the session directory. */
    fun persistAttachmentQueueRecovery(context: Context) {
        attachmentQueueStorage = HermesProvider.preferences(context)
    }

    private fun attachmentQueueKeys(runtime: String): List<String> {
        val prefix = "$connectionKey:server:" + (profile?.takeIf(String::isNotBlank)?.let { "$it:" } ?: "")
        return listOfNotNull("local:$conversationId", currentStoredSessionId)
            .distinct()
            .map { "$prefix$it:uncertain:$runtime" }
    }

    private fun uncertainAttachmentPaths(runtime: String): Set<String>? {
        val storage = attachmentQueueStorage
        if (storage == null) {
            if (runtime in attachmentQueues) return attachmentQueues[runtime]
            return emptySet<String>().takeIf { isAttachmentQueueUncertain(runtime) }
        }
        val keys = attachmentQueueKeys(runtime).filter { storage.getBoolean(it, false) }
        if (keys.isEmpty()) return null
        return keys.flatMap { storage.getStringSet("$it:paths", null).orEmpty() }.toSet()
    }

    private fun markAttachmentQueueUncertain(runtime: String, paths: Set<String>) {
        val storage = attachmentQueueStorage
        if (storage == null) {
            attachmentQueues[runtime] = paths
            markAttachmentQueueUncertain(runtime)
            return
        }
        val keys = attachmentQueueKeys(runtime)
        val edit = storage.edit()
        for (key in keys.dropLast(1)) edit.remove(key).remove("$key:paths")
        val key = keys.last()
        edit.putBoolean(key, true).putStringSet("$key:paths", paths).commit()
    }

    private fun clearAttachmentQueueUncertain(runtime: String) {
        val storage = attachmentQueueStorage
        if (storage == null) {
            attachmentQueues[runtime] = null
        } else {
            val edit = storage.edit()
            for (key in attachmentQueueKeys(runtime)) edit.remove(key).remove("$key:paths")
            edit.commit()
        }
        attachmentQueueAttempts.remove(runtime)
    }

    suspend fun submit(text: String): Flow<StreamChunk> = submitLive(text).chunks

    suspend fun submitLive(text: String): HermesLiveTurn = submissionMutex.withLock {
        val current = synchronized(stateLock) {
            (connection ?: throw IOException("网关未连接")).also { it.checkCanSubmit() }
        }
        withContext(Dispatchers.IO) { current.checkAttachmentQueue(hasImage = false) }
        synchronized(stateLock) {
            if (connection !== current) throw IOException("发送期间 Hermes 连接已断开")
            current.submitTurn(text)
        }
    }

    /**
     * 截断指定历史位置并重新提交用户输入（对应服务端 `prompt.submit` 截断参数）。
     *
     * - `tui_gateway` 连接：发送 `prompt.submit`（带 `confirm_truncate = true` 与目标定位参数），
     *   等待服务端回执并解析 [HermesPromptSubmitResult]（含 `userRowId`、`survivorUserRowIds`、`survivorRowIdMap`）。
     * - `session_authority` 连接：`prompt.submit` 不接受截断字段，先调用 `session.mutate(operation=rewind)`
     *   按 `truncateBeforeRowId` 回退，再提交 `prompt.submit`；网关未暴露 `session.mutate`（`-32601`）时自动回退到
     *   `prompt.submit` 截断参数。
     */
    suspend fun submitWithTruncation(
        text: String,
        truncation: HermesPromptTruncation,
    ): HermesTruncatedTurn = submissionMutex.withLock {
        val current = connectIfNeeded() ?: throw IOException("网关未连接")
        synchronized(stateLock) { current.checkCanSubmit() }
        withContext(Dispatchers.IO) { current.checkAttachmentQueue(hasImage = false) }
        var rewindApplied = false
        if (current.isSessionAuthority) {
            val targetRowId = truncation.truncateBeforeRowId
                ?: throw IOException("session_authority 截断重发需要 truncateBeforeRowId")
            try {
                current.mutateOnConnection(
                    operation = "rewind",
                    payload = buildJsonObject { put("target_message_id", targetRowId) },
                )
                rewindApplied = true
            } catch (e: HermesRpcException) {
                if (e.code != -32601L) throw e
            }
        }
        val submitReply = CompletableDeferred<JsonObject>()
        val liveTurn = synchronized(stateLock) {
            if (connection !== current) throw IOException("发送期间 Hermes 连接已断开")
            current.submitTurn(
                text = text,
                truncation = if (rewindApplied) null else truncation,
                reply = submitReply,
            )
        }
        val replyObj = withTimeoutOrNull(connectTimeoutMs) { submitReply.await() } ?: run {
            val timeout = SocketTimeoutException("截断重发超时，未收到服务端确认")
            failTurn(timeout)
            throw timeout
        }
        HermesTruncatedTurn(
            chunks = liveTurn.chunks,
            submitResult = parsePromptSubmitResult(replyObj),
            awaitPersistedTurn = liveTurn.awaitPersistedTurn,
        )
    }

    /**
     * 从当前活跃会话创建分支：
     * - `whole = true` 且未指定 [count] 时调用 `session.branch_whole`（不回传消息体）；
     * - 否则调用 `session.branch`（可通过 [count] 仅保留前 N 条可见历史）；
     * - `session_authority` 连接优先走 `session.mutate operation=branch`（支持 [throughMessageId]），
     *   未暴露 `session.mutate`（`-32601`）时自动回退。
     */
    suspend fun branchSession(
        name: String? = null,
        count: Int? = null,
        whole: Boolean = count == null,
        throughMessageId: Long? = null,
        idempotencyKey: String = "rikka-branch-${UUID.randomUUID()}",
    ): HermesBranchResult {
        if (count != null) require(count > 0) { "分支消息数 count 必须大于 0" }
        if (throughMessageId != null) require(throughMessageId > 0L) { "分支截断点 throughMessageId 必须大于 0" }
        val current = connectIfNeeded() ?: throw IOException("Hermes 连接已关闭")
        return current.branchSession(
            name = name,
            count = count,
            whole = whole,
            throughMessageId = throughMessageId,
            idempotencyKey = idempotencyKey,
        )
    }

    suspend fun submitAttachments(
        text: String,
        attachments: List<HermesAttachment>,
        remembered: (String, UIMessagePart) -> Unit,
    ): Flow<StreamChunk> = submitAttachmentsLive(text, attachments, remembered).chunks

    suspend fun submitAttachmentsLive(
        text: String,
        attachments: List<HermesAttachment>,
        remembered: (String, UIMessagePart) -> Unit,
    ): HermesLiveTurn = withContext(Dispatchers.IO) {
        submissionMutex.withLock { submitAttachmentsLocked(text, attachments, remembered) }
    }

    private suspend fun submitAttachmentsLocked(
        text: String,
        attachments: List<HermesAttachment>,
        remembered: (String, UIMessagePart) -> Unit,
    ): HermesLiveTurn {
        if (attachments.count(HermesAttachment::isImage) > 10) {
            throw IOException("Hermes 每条消息最多支持 10 张图片。")
        }
        val current = connectIfNeeded() ?: throw IOException("网关未连接")
        synchronized(stateLock) { current.checkCanSubmit() }
        val explicit = current.explicitAttachments
        val queueRuntime = current.attachmentQueueRuntime()
        val images = mutableListOf<JsonObject>()
        val queuedPaths = mutableListOf<String>()
        val refs = mutableListOf<String>()
        val localParts = mutableMapOf<String, UIMessagePart>()
        var imageRequestPending = false
        var unexpectedQueueCount = false
        val ack = CompletableDeferred<Unit>()
        return try {
            if (!explicit) current.attachmentRpc("session.activate") { put("omit_messages", true) }
            val verifyQueueRuntime = current.checkAttachmentQueue(attachments.any(HermesAttachment::isImage))
            for (attachment in attachments.filterNot { it.isImage }) {
                val dataUrl = "data:${attachment.mime};base64,${attachment.readBase64()}"
                val result = current.attachmentRpc("file.attach") {
                    put("data_url", dataUrl)
                    put("name", attachment.name)
                }
                val ref = result.string("ref_text")?.takeIf { it.startsWith("@file:") }
                    ?: throw IOException("Hermes 未返回文件引用")
                refs.add(ref)
                localParts[ref.removePrefix("@file:").referenceValue()] = attachment.part
            }
            for (attachment in attachments.filter { it.isImage }) {
                val compressed = attachment.compressImageForUpload()
                val filename = if (compressed != null) "${attachment.name.substringBeforeLast('.')}.jpg" else attachment.name
                val data = compressed?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: attachment.readBase64()
                currentCoroutineContext().ensureActive()
                imageRequestPending = !explicit
                val result = try {
                    current.attachmentRpc("image.attach_bytes") {
                        put("filename", filename)
                        put("content_base64", data)
                    }
                } catch (e: HermesRpcException) {
                    imageRequestPending = false
                    throw e
                }
                val path = result.string("path")?.takeIf { it.isNotBlank() }
                    ?: throw IOException("Hermes 未返回图片路径")
                imageRequestPending = false
                if (explicit) {
                    val mime = result.string("mime") ?: throw IOException("Hermes 未返回图片格式")
                    images.add(buildJsonObject {
                        put("path", path)
                        put("mime", mime)
                    })
                } else {
                    queuedPaths.add(path)
                    val count = result.imageQueueCount()
                    if ((count != null || verifyQueueRuntime != null) && count != queuedPaths.size.toLong()) {
                        unexpectedQueueCount = true
                        throw HermesAttachmentQueueException()
                    }
                }
                localParts[path] = attachment.part
            }
            val prompt = (listOf(
                text.ifBlank { if (images.isNotEmpty() || queuedPaths.isNotEmpty()) "请查看附件图片。" else "" },
            ) + refs).filter(String::isNotBlank).joinToString("\n")
            val liveTurn = synchronized(stateLock) {
                if (connection !== current) throw IOException("上传期间 Hermes 连接已断开")
                current.submitTurn(prompt, images, ack)
            }
            withTimeoutOrNull(ATTACHMENT_SUBMIT_ACK_TIMEOUT_MS) { ack.await() } ?: run {
                val hasImages = images.isNotEmpty() || queuedPaths.isNotEmpty()
                val timeout = SocketTimeoutException(
                    if (hasImages) "图片上传超时，未收到发送确认，可重试" else "附件上传超时，未收到发送确认，可重试",
                )
                failTurn(timeout)
                throw timeout
            }
            verifyQueueRuntime?.let(::clearAttachmentQueueUncertain)
            localParts.forEach(remembered)
            liveTurn
        } catch (e: Exception) {
            val failedPaths = withContext(NonCancellable) {
                queuedPaths.asReversed().filter { path ->
                    runCatching { current.detachImage(path) }.isFailure
                }.toSet()
            }
            if (queueRuntime != null && (imageRequestPending || unexpectedQueueCount || failedPaths.isNotEmpty())) {
                markAttachmentQueueUncertain(queueRuntime, failedPaths)
                if (e !is CancellationException && e !is SocketTimeoutException && e !is HermesAttachmentQueueException) {
                    throw HermesAttachmentQueueException(e)
                }
            }
            throw e
        }
    }

    /**
     * 发起 Hermes 原生侧问（`prompt.btw`），在当前会话快照上独立回答并等待 `btw.complete` 事件返回。
     * 不占用主对话轮次、不中断正在进行的回复、也不会写回主对话消息列表。
     */
    suspend fun askBtw(question: String, timeoutMs: Long = 120_000L): HermesBtwResult {
        val cleanQuestion = question.trim()
        require(cleanQuestion.isNotEmpty()) { "侧问内容不能为空" }
        val current = connectIfNeeded() ?: throw IOException("Hermes 连接已关闭")
        val taskId = current.btwRpc(cleanQuestion)
        val deferred = synchronized(stateLock) {
            val early = earlyBtwResults.remove(taskId)
            if (early != null) {
                return early.copy(question = early.question.ifBlank { cleanQuestion })
            }
            CompletableDeferred<HermesBtwResult>().also { btwWaiters[taskId] = it }
        }
        return try {
            val completed = withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: throw IOException("等待 Hermes 侧问回复超时")
            completed.copy(question = completed.question.ifBlank { cleanQuestion })
        } finally {
            synchronized(stateLock) {
                btwWaiters.remove(taskId)
            }
        }
    }

    /** Read the live session without creating or reconnecting one for a poll. */
    suspend fun listProcesses(): List<HermesProcess> {
        val current = requireProcessConnection()
        val processes = current.listProcesses()
        synchronized(stateLock) {
            if (connection !== current) throw IOException("Hermes 会话连接已更换")
        }
        return processes
    }

    /** Kill one process by its process.list session_id. The caller receives RPC and process errors. */
    suspend fun killProcess(processId: String) {
        require(processId.isNotBlank()) { "进程 ID 不能为空" }
        requireProcessConnection().killProcess(processId)
        requestProcessRefresh()
    }

    private fun requireProcessConnection(): Connection = synchronized(stateLock) {
        connection?.takeIf { _connectionState.value == HermesConnectionState.CONNECTED }
            ?: throw IOException("Hermes 会话未连接")
    }

    suspend fun interrupt() {
        val active = synchronized(stateLock) { turn } ?: return
        interruptTurn(active)
    }

    private suspend fun interruptIfActive(expected: Turn) {
        val active = synchronized(stateLock) { turn.takeIf { it === expected } } ?: return
        interruptTurn(active)
    }

    private suspend fun interruptTurn(active: Turn) {
        var lastConnection: Connection? = null
        try {
            withTimeoutOrNull(interruptTimeoutMs) {
                while (synchronized(stateLock) { turn === active && !closed }) {
                    val current = try {
                        connectIfNeeded()
                    } catch (_: IOException) {
                        if (synchronized(stateLock) { turn !== active || closed }) break
                        delay(500L)
                        continue
                    } ?: break
                    lastConnection = current
                    if (synchronized(stateLock) { turn !== active }) break
                    val sentAck = try {
                        current.interrupt()
                    } catch (_: IOException) {
                        false
                    }
                    if (synchronized(stateLock) { turn !== active }) break
                    if (sentAck) {
                        val ended = select {
                            active.finished.onAwait { true }
                            current.disconnected.onAwait { false }
                        }
                        if (ended) break
                    } else if (!current.disconnected.isCompleted) {
                        break
                    }
                }
            }
        } finally {
            synchronized(stateLock) {
                if (turn === active) {
                    failTurn(IOException("Hermes 中断未确认"))
                    // 仅当服务端未在超时内收尾本轮时，断开真正卡住的那条连接；
                    // 绝不停止恢复协程，也不打断并发重连中的新连接或已确认的健康连接。
                    if (lastConnection != null && connection === lastConnection) {
                        lastConnection.disconnect(IOException("停止 Hermes 轮次"), graceful = false)
                    }
                }
            }
        }
    }

    private fun failTurnIfActive(expected: Turn, cause: Throwable) {
        synchronized(stateLock) {
            if (turn !== expected) return
            failTurn(cause)
        }
    }

    fun close() {
        val jobToCancel = synchronized(stateLock) {
            closed = true
            _connectionState.value = HermesConnectionState.IDLE
            val cause = IOException("Hermes 连接已关闭")
            watchers.forEach { it.outcome.complete(null) }
            watchers.clear()
            val job = watcherJob
            watcherJob = null
            connection?.disconnect(cause, graceful = true)
            disconnectedApprovals.clear()
            btwWaiters.values.forEach { it.completeExceptionally(cause) }
            btwWaiters.clear()
            earlyBtwResults.clear()
            failTurn(cause)
            recoveryEventsChannel.close()
            job
        }
        jobToCancel?.cancel()
        watcherScope.cancel()
        pendingRequests.update { pending ->
            pending.filterValues { !(it.expired && it.connectionKey == connectionKey && it.conversationId == conversationId) }
        }
    }

    private fun finishTurn(text: String?, persistedTurn: HermesPersistedTurn? = null) {
        val active = turn
        connection?.clearRequests("本轮已结束")
        active?.submitAck?.complete(Unit)
        active?.submitReply?.complete(buildJsonObject {})
        active?.submitResultDeferred?.complete(null)
        active?.persistedTurnDeferred?.complete(persistedTurn)
        active?.finish(text)
        active?.finished?.complete(Unit)
        turn = null
    }

    fun failTurn(cause: Throwable) {
        synchronized(stateLock) {
            val active = turn ?: return
            active.submitAck?.completeExceptionally(cause)
            active.submitReply?.completeExceptionally(cause)
            active.submitResultDeferred?.complete(null)
            active.persistedTurnDeferred?.complete(null)
            active.events.close(cause)
            active.finished.complete(Unit)
            turn = null
        }
    }
}

/**
 * 防御 Hermes 服务端正文块开头混入缺少闭合 `>` 的残缺思考标记（如 `<thinking...`）。
 *
 * 仅在每个新正文块开头探测：命中 `<thinking` / `<think` / `<reasoning`（大小写不敏感、且紧随字符不是 `>`）时，
 * 丢弃该残缺标记，将紧随其后的第一段（至首个空行，或最多 [maxReasoningChars] 个字符 / 块结束）路由到 reasoning 通道，
 * 其余内容照常作为正文发出；完整标签（`<thinking>` 等）与不确定边界一律退回正文，避免吞掉正常回答。
 */
internal class LeakedThinkingTextFilter(
    private val onText: (String) -> Unit,
    private val onReasoning: (String) -> Unit,
    private val onReasoningDone: () -> Unit,
    private val maxReasoningChars: Int = MAX_REASONING_CHARS,
) {
    private enum class State {
        PROBING,
        REASONING_PARAGRAPH,
        PASSTHROUGH,
    }

    private var state: State = State.PROBING
    private val probeBuffer = StringBuilder()
    private val pendingBreak = StringBuilder()
    private var reasoningCharsEmitted = 0

    fun markMidBlock() {
        if (state == State.PROBING && probeBuffer.isEmpty()) {
            state = State.PASSTHROUGH
        }
    }

    fun feed(delta: String) {
        if (delta.isEmpty()) return
        when (state) {
            State.PASSTHROUGH -> onText(delta)
            State.PROBING -> {
                probeBuffer.append(delta)
                resolveProbe(eof = false)
            }
            State.REASONING_PARAGRAPH -> feedReasoningParagraph(delta)
        }
    }

    fun finishBlock() {
        when (state) {
            State.PROBING -> {
                if (probeBuffer.isNotEmpty()) {
                    resolveProbe(eof = true)
                }
            }
            State.REASONING_PARAGRAPH -> flushReasoningParagraph()
            State.PASSTHROUGH -> Unit
        }
        reset()
    }

    private fun reset() {
        state = State.PROBING
        probeBuffer.clear()
        pendingBreak.clear()
        reasoningCharsEmitted = 0
    }

    private fun resolveProbe(eof: Boolean) {
        if (probeBuffer.isEmpty()) return
        val raw = probeBuffer.toString()
        var start = 0
        while (start < raw.length && raw[start].isAsciiWhitespace()) {
            start++
        }
        if (start == raw.length) {
            if (eof || raw.length > MAX_LEADING_WHITESPACE) {
                flushProbeAsText(raw)
            }
            return
        }
        if (start > MAX_LEADING_WHITESPACE) {
            flushProbeAsText(raw)
            return
        }

        val lower = raw.substring(start).lowercase(Locale.ROOT)
        when {
            lower.startsWith(TAG_THINKING) -> {
                handleMatchedTag(raw, start, lower, TAG_THINKING, eof)
            }
            lower.startsWith(TAG_REASONING) -> {
                handleMatchedTag(raw, start, lower, TAG_REASONING, eof)
            }
            lower.startsWith(TAG_THINK) -> {
                if (TAG_THINKING.startsWith(lower)) {
                    if (!eof) return
                    if (lower.length == TAG_THINK.length) {
                        probeBuffer.clear()
                        state = State.PASSTHROUGH
                    } else {
                        enterReasoningParagraph(raw.substring(start + TAG_THINK.length), eof = true)
                    }
                } else {
                    handleMatchedTag(raw, start, lower, TAG_THINK, eof)
                }
            }
            TAG_THINKING.startsWith(lower) || TAG_REASONING.startsWith(lower) -> {
                if (eof) flushProbeAsText(raw)
            }
            else -> flushProbeAsText(raw)
        }
    }

    private fun handleMatchedTag(
        raw: String,
        start: Int,
        lower: String,
        tag: String,
        eof: Boolean,
    ) {
        if (lower.length == tag.length) {
            if (eof) {
                probeBuffer.clear()
                state = State.PASSTHROUGH
            }
            return
        }
        if (lower[tag.length] == '>') {
            flushProbeAsText(raw)
        } else {
            enterReasoningParagraph(raw.substring(start + tag.length), eof)
        }
    }

    private fun flushProbeAsText(raw: String) {
        probeBuffer.clear()
        state = State.PASSTHROUGH
        onText(raw)
    }

    private fun enterReasoningParagraph(remainder: String, eof: Boolean) {
        probeBuffer.clear()
        state = State.REASONING_PARAGRAPH
        reasoningCharsEmitted = 0
        pendingBreak.clear()
        if (remainder.isNotEmpty()) {
            feedReasoningParagraph(remainder)
        }
        if (eof && state == State.REASONING_PARAGRAPH) {
            flushReasoningParagraph()
        }
    }

    private fun feedReasoningParagraph(chunk: String) {
        if (chunk.isEmpty()) return
        val data = if (pendingBreak.isEmpty()) {
            chunk
        } else {
            val combined = pendingBreak.toString() + chunk
            pendingBreak.clear()
            combined
        }

        val remaining = maxReasoningChars - reasoningCharsEmitted
        if (remaining <= 0) {
            state = State.PASSTHROUGH
            onReasoningDone()
            onText(data)
            return
        }

        val lfIndex = data.indexOf("\n\n").takeIf { it in 0..remaining }
        val crlfIndex = data.indexOf("\r\n\r\n").takeIf { it in 0..remaining }
        val breakIndex: Int
        val breakLen: Int
        when {
            lfIndex != null && (crlfIndex == null || lfIndex < crlfIndex) -> {
                breakIndex = lfIndex
                breakLen = 2
            }
            crlfIndex != null -> {
                breakIndex = crlfIndex
                breakLen = 4
            }
            else -> {
                breakIndex = -1
                breakLen = 0
            }
        }

        if (breakIndex >= 0) {
            if (breakIndex > 0) {
                emitReasoning(data.substring(0, breakIndex))
            }
            state = State.PASSTHROUGH
            onReasoningDone()
            val after = data.substring(breakIndex + breakLen)
            if (after.isNotEmpty()) {
                onText(after)
            }
            return
        }

        val holdLen = trailingBreakPrefixLength(data)
        if (data.length > remaining || (data.length == remaining && holdLen == 0)) {
            var cut = remaining
            if (cut > 0 && cut < data.length && data[cut - 1].isHighSurrogate() && data[cut].isLowSurrogate()) {
                cut -= 1
            }
            if (cut > 0) {
                emitReasoning(data.substring(0, cut))
            }
            state = State.PASSTHROUGH
            onReasoningDone()
            val rest = data.substring(cut)
            if (rest.isNotEmpty()) {
                onText(rest)
            }
            return
        }

        val emitLen = data.length - holdLen
        if (emitLen > 0) {
            emitReasoning(data.substring(0, emitLen))
        }
        if (holdLen > 0) {
            pendingBreak.append(data.substring(emitLen))
        }
    }

    private fun flushReasoningParagraph() {
        if (pendingBreak.isNotEmpty()) {
            val tail = pendingBreak.toString()
            pendingBreak.clear()
            emitReasoning(tail)
        }
    }

    private fun emitReasoning(text: String) {
        if (text.isEmpty()) return
        reasoningCharsEmitted += text.length
        onReasoning(text)
    }

    private fun Char.isAsciiWhitespace(): Boolean =
        this == ' ' || this == '\t' || this == '\r' || this == '\n'

    private fun trailingBreakPrefixLength(s: String): Int = when {
        s.endsWith("\r\n\r") -> 3
        s.endsWith("\r\n") -> 2
        s.endsWith("\n") || s.endsWith("\r") -> 1
        else -> 0
    }

    companion object {
        internal const val MAX_REASONING_CHARS = 400
        private const val MAX_LEADING_WHITESPACE = 8
        private const val TAG_THINKING = "<thinking"
        private const val TAG_THINK = "<think"
        private const val TAG_REASONING = "<reasoning"
    }
}

internal data class LeakedThinkingSplit(
    val reasoning: String,
    val text: String,
)

/**
 * 复用 [LeakedThinkingTextFilter] 对完整助手正文执行同款残缺思考标签清理，
 * 保证历史快照解析与实时流使用完全一致的边界与分流规则。
 */
internal fun splitLeakedThinkingText(
    input: String,
    maxReasoningChars: Int = LeakedThinkingTextFilter.MAX_REASONING_CHARS,
): LeakedThinkingSplit {
    if (input.isEmpty()) return LeakedThinkingSplit(reasoning = "", text = "")
    val reasoning = StringBuilder()
    val text = StringBuilder()
    val filter = LeakedThinkingTextFilter(
        onText = { text.append(it) },
        onReasoning = { reasoning.append(it) },
        onReasoningDone = {},
        maxReasoningChars = maxReasoningChars,
    )
    filter.feed(input)
    filter.finishBlock()
    return LeakedThinkingSplit(
        reasoning = reasoning.toString(),
        text = text.toString(),
    )
}

internal fun mergeReasoningSegments(existing: String, leaked: String): String {
    if (existing.isEmpty()) return leaked
    if (leaked.isEmpty()) return existing
    val trailingNewlines = countTrailingNewlines(existing)
    val separator = when {
        trailingNewlines >= 2 -> ""
        trailingNewlines == 1 -> "\n"
        else -> "\n\n"
    }
    return existing + separator + leaked
}

internal fun countTrailingNewlines(text: String, previous: Int = 0): Int {
    var count = 0
    for (i in text.length - 1 downTo 0) {
        if (text[i] == '\n') {
            count++
        } else if (text[i] != '\r') {
            return count
        }
    }
    return previous + count
}

private fun trailingPartialPartCount(parts: List<UIMessagePart>, partial: String): Int {
    val split = splitLeakedThinkingText(partial)
    return when {
        split.reasoning.isNotEmpty() && split.text.isNotEmpty() -> {
            val size = parts.size
            if (size >= 2 &&
                (parts[size - 2] as? UIMessagePart.Reasoning)?.reasoning == split.reasoning &&
                (parts[size - 1] as? UIMessagePart.Text)?.text == split.text
            ) {
                2
            } else {
                0
            }
        }
        split.reasoning.isNotEmpty() -> {
            if ((parts.lastOrNull() as? UIMessagePart.Reasoning)?.reasoning == split.reasoning) 1 else 0
        }
        split.text.isNotEmpty() -> {
            if ((parts.lastOrNull() as? UIMessagePart.Text)?.text == split.text) 1 else 0
        }
        else -> 0
    }
}
