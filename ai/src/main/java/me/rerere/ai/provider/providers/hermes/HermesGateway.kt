package me.rerere.ai.provider.providers.hermes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.StreamChunk
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

class HermesAsk internal constructor(
    val id: String,
    val method: String,
    val params: JsonObject,
    val conversationId: String,
    val connectionKey: String,
    private val respond: (HermesAsk, JsonObject) -> Unit,
) {
    fun answer(result: JsonObject) = respond(this, result)
}

/** 每次拨号重新取票。持久会话 ID 跨连接保留，运行时 ID 以当前连接的回执为准。 */
class HermesGateway(
    baseUrl: String,
    private val token: String,
) {
    companion object {
        private val pendingRequests = MutableStateFlow<List<HermesAsk>>(emptyList())
        val pending = pendingRequests.asStateFlow()
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private val base = baseUrl.trimEnd('/')
    private val connectionKey = HermesProvider.sessionKey(base, token)
    private val connectionMutex = Mutex()
    private val stateLock = Any()
    private var connection: Connection? = null
    private var closed = false

    @Volatile
    var storedSessionId: String? = null
        private set

    suspend fun ensureConnected() {
        connectionMutex.withLock {
            if (synchronized(stateLock) { connection?.sessionId != null }) return
            val storedId = storedSessionId
            if (storedId == null) connect() else resumeLocked(storedId)
        }
    }

    suspend fun resume(storedId: String) {
        connectionMutex.withLock {
            if (synchronized(stateLock) { connection?.sessionId != null && storedSessionId == storedId }) {
                return
            }
            resumeLocked(storedId)
        }
    }

    private suspend fun connect() {
        openConnection("session.create", buildJsonObject { put("source", "gui") })
    }

    private suspend fun resumeLocked(storedId: String) {
        openConnection("session.resume", buildJsonObject {
            put("session_id", storedId)
            put("source", "gui")
            put("omit_messages", true)
            put("defer_history", true)
        }, storedId)
    }

    private suspend fun openConnection(method: String, params: JsonObject, storedId: String? = null) {
        val ticket = withContext(Dispatchers.IO) { fetchTicket() }
        val wsUrl = base.replaceFirst("http", "ws") + "/api/ws"
        val req = Request.Builder()
            .url(wsUrl)
            .header("Sec-WebSocket-Protocol", "hermes-gateway-v1, hermes-gateway-ticket.$ticket")
            .build()
        val current = synchronized(stateLock) {
            if (closed) throw IOException("网关已关闭")
            connection?.disconnect(IOException("连接已替换"))
            Connection(method, params, storedId).also {
                connection = it
                it.socket = http.newWebSocket(req, it)
            }
        }
        try {
            withTimeout(30_000L) { current.ready.await() }
        } catch (e: Exception) {
            synchronized(stateLock) { current.disconnect(e) }
            throw e
        }
    }

    private fun fetchTicket(): String {
        val req = Request.Builder()
            .url("$base/api/auth/ws-ticket")
            .header("Authorization", "Bearer $token")
            .post("".toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw IOException("取票失败：HTTP ${res.code}")
            return (json.parseToJsonElement(body) as? JsonObject)?.string("ticket")
                ?: throw IOException("响应里没有 ticket")
        }
    }

    private inner class Connection(
        private val sessionMethod: String,
        private val sessionParams: JsonObject,
        private val resumeId: String?,
    ) : WebSocketListener() {
        val ready = CompletableDeferred<Unit>()
        var socket: WebSocket? = null
        var sessionId: String? = null
        private var nextId = 3L
        private var turn: Turn? = null
        private val requests = mutableMapOf<String, HermesAsk>()

        override fun onMessage(webSocket: WebSocket, text: String) {
            val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
            synchronized(stateLock) {
                if (connection !== this) return
                try {
                    val method = obj.string("method")
                    val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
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

        private fun handleServerRequest(id: String, method: String, rawParams: JsonElement?) {
            if (method != "approval" && method != "clarify") return
            val params = rawParams as? JsonObject ?: return
            if (params.string("session_id") != sessionId || id in requests) return
            val conversationId = turn?.conversationId ?: return
            val ask = HermesAsk(id, method, params, conversationId, connectionKey, ::answer)
            requests[id] = ask
            pendingRequests.update { it + ask }
        }

        private fun answer(ask: HermesAsk, result: JsonObject) {
            synchronized(stateLock) {
                if (requests[ask.id] !== ask) return
                val reply = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", ask.id)
                    put("result", result)
                }
                if (socket?.send(reply.toString()) == true) {
                    removeRequest(ask.id)
                } else {
                    disconnect(IOException("发送失败：${ask.method}"))
                }
            }
        }

        private fun removeRequest(id: String) {
            val ask = requests.remove(id) ?: return
            pendingRequests.update { it - ask }
        }

        private fun handleReply(obj: JsonObject) {
            val id = (obj["id"] as? JsonPrimitive)?.longOrNull ?: return
            val error = obj["error"] as? JsonObject
            when (id) {
                2L -> {
                    if (ready.isCompleted) return
                    if (error != null) throw IOException(error.string("message") ?: "会话连接失败")
                    val result = obj["result"] as? JsonObject ?: throw IOException("响应里没有会话结果")
                    val runtimeId = result.string("session_id")
                        ?: throw IOException("响应里没有 session_id")
                    storedSessionId = result.string("stored_session_id") ?: resumeId
                        ?: throw IOException("响应里没有 stored_session_id")
                    sessionId = runtimeId
                    ready.complete(Unit)
                }

                turn?.requestId -> {
                    if (error != null) throw IOException(error.string("message") ?: "提交失败")
                }
            }
        }

        private fun handleEvent(params: JsonObject) {
            val eventSessionId = params.string("session_id")
            if (sessionId != null && eventSessionId != null && eventSessionId != sessionId) return
            val payload = params["payload"] as? JsonObject
            when (params.string("type")) {
                "gateway.ready" -> {
                    send(1L, "client.capabilities", buildJsonObject {
                        put("client", buildJsonObject {
                            put("name", "rikkahub")
                            put("version", "provider-1")
                            put("kind", "mobile")
                        })
                        put("server_requests", true)
                    })
                    send(2L, sessionMethod, sessionParams)
                }

                "request.cancel" -> payload?.string("id")?.let(::removeRequest)
                // TODO: 处理 approval.pending 对跨轮次审批的维持。
                "message.delta" -> payload?.string("text")?.let { turn?.text(it) }
                "reasoning.delta" -> payload?.string("text")?.let { turn?.reasoning(it) }
                "tool.start" -> payload?.let { turn?.toolStart(it) }
                "tool.complete" -> payload?.let { turn?.toolComplete(it) }
                "message.complete", "turn.end" -> {
                    turn?.finish(payload?.string("text"))
                    turn = null
                }

                "error", "turn.error" -> throw IOException(payload?.string("message") ?: "网关报错")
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

        fun disconnect(cause: Throwable) {
            if (connection === this) connection = null
            if (requests.isNotEmpty()) {
                val disconnectedRequests = requests.values.toSet()
                requests.clear()
                pendingRequests.update { it - disconnectedRequests }
            }
            ready.completeExceptionally(cause)
            turn?.events?.close(cause)
            turn = null
            socket?.cancel()
            socket = null
        }

        fun submit(text: String, conversationId: String?): Flow<StreamChunk> {
            val sid = sessionId ?: throw IOException("会话尚未连接")
            check(turn == null) { "会话已有请求正在运行" }
            val current = Turn(nextId++, conversationId)
            turn = current
            send(current.requestId, "prompt.submit", buildJsonObject {
                put("session_id", sid)
                put("text", text)
                put("submission_id", UUID.randomUUID().toString())
            })
            return current.events.receiveAsFlow()
        }

        private fun send(id: Long, method: String, params: JsonObject) {
            val request = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }
            if (socket?.send(request.toString()) != true) throw IOException("发送失败：$method")
        }
    }

    private inner class Turn(val requestId: Long, val conversationId: String?) {
        val events = Channel<StreamChunk>(Channel.UNLIMITED)
        private val toolIds = mutableSetOf<String>()
        private var textId: String? = null
        private var reasoningId: String? = null
        private var hasText = false

        fun text(delta: String) {
            endReasoning()
            val id = textId ?: UUID.randomUUID().toString().also { textId = it }
            events.trySend(StreamChunk.TextDelta(id, delta))
            hasText = true
        }

        fun reasoning(delta: String) {
            endText()
            val id = reasoningId ?: UUID.randomUUID().toString().also {
                reasoningId = it
                events.trySend(StreamChunk.ReasoningStart(it))
            }
            events.trySend(StreamChunk.ReasoningDelta(id, delta))
        }

        fun toolStart(payload: JsonObject) {
            val id = payload.string("tool_id") ?: payload.string("tool_call_id") ?: return
            val name = payload.string("name") ?: payload.string("tool_name") ?: return
            if (!toolIds.add(id)) return
            endText()
            endReasoning()
            events.trySend(StreamChunk.ServerToolStart(
                id = id,
                toolName = name,
                input = payload["args"].unlessNull() ?: payload["args_text"].unlessNull(),
                metadata = payload["context"].unlessNull()?.let { JsonObject(mapOf("context" to it)) },
            ))
        }

        fun toolComplete(payload: JsonObject) {
            val id = payload.string("tool_id") ?: payload.string("tool_call_id") ?: return
            if (id !in toolIds) toolStart(payload)
            val result = payload["result"].unlessNull()
            val resultObject = result as? JsonObject
            val failed = (payload["is_error"] as? JsonPrimitive)?.booleanOrNull ?: resultObject.indicatesFailure()
            events.trySend(StreamChunk.ServerToolEnd(
                id = id,
                input = payload["args"].unlessNull(),
                output = result ?: payload["result_text"].unlessNull(),
                status = if (failed) ServerToolStatus.FAILED else ServerToolStatus.COMPLETED,
                metadata = payload["summary"].unlessNull()?.let { JsonObject(mapOf("summary" to it)) },
            ))
        }

        fun finish(finalText: String?) {
            if (!hasText && finalText != null) text(finalText)
            endText()
            endReasoning()
            events.trySend(StreamChunk.Finish())
            events.close()
        }

        private fun endText() {
            textId?.let { events.trySend(StreamChunk.TextEnd(it)) }
            textId = null
        }

        private fun endReasoning() {
            reasoningId?.let { events.trySend(StreamChunk.ReasoningEnd(it)) }
            reasoningId = null
        }
    }

    private fun JsonElement?.unlessNull() = takeUnless { it == JsonNull }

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

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }

    suspend fun submit(text: String, conversationId: String? = null): Flow<StreamChunk> = synchronized(stateLock) {
        val current = connection ?: throw IOException("网关未连接")
        current.submit(text, conversationId)
    }

    fun close() {
        synchronized(stateLock) {
            closed = true
            connection?.disconnect(IOException("网关已关闭"))
        }
    }
}
