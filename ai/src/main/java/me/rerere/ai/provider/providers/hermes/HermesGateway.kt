package me.rerere.ai.provider.providers.hermes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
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
    val id: JsonPrimitive,
    val method: String,
    val params: JsonObject,
    val conversationId: String,
    val connectionKey: String,
    private val respond: suspend (HermesAsk, JsonObject) -> Boolean,
) {
    val isApproval: Boolean get() = method == "approval"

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

    suspend fun answer(result: JsonObject) = respond(this, result)
}

private fun JsonObject.string(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }

/** 每次拨号重新取票。持久会话 ID 跨连接保留，运行时 ID 以当前连接的回执为准。 */
class HermesGateway(
    baseUrl: String,
    private val token: String,
    private val conversationId: String,
    initialStoredId: String?,
    private val saveSessionId: (String) -> Unit,
) {
    data class RequestKey(val connectionKey: String, val conversationId: String, val id: JsonPrimitive)

    companion object {
        private val httpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
        private val pendingRequests = MutableStateFlow<Map<RequestKey, HermesAsk>>(emptyMap())
        val pending = pendingRequests.asStateFlow()
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val base = baseUrl.trimEnd('/')
    private val connectionKey = HermesProvider.sessionKey(base, token)
    private val connectionMutex = Mutex()
    private val stateLock = Any()
    private var connection: Connection? = null
    private var turn: Turn? = null
    private var storedSessionId = initialStoredId
    private var stopped = false

    suspend fun ensureConnected() {
        connectIfNeeded(recovering = false)
    }

    private suspend fun connectIfNeeded(recovering: Boolean): Connection? {
        connectionMutex.withLock {
            val storedId = synchronized(stateLock) {
                if (recovering && stopped) return null
                if (!recovering) stopped = false
                connection?.takeIf { it.ready.isCompleted }?.let { return it }
                storedSessionId
            }
            val method = if (storedId == null) "session.create" else "session.resume"
            val params = buildJsonObject {
                put("source", "gui")
                if (storedId != null) {
                    put("session_id", storedId)
                    put("omit_messages", true)
                    put("defer_history", true)
                }
            }
            return openConnection(method, params, storedId, recovering)
        }
    }

    suspend fun watchConnection(retryLimit: Int? = null) {
        var failures = 0
        while (true) {
            try {
                val current = connectIfNeeded(recovering = true) ?: return
                current.disconnected.await()
                failures = 0
            } catch (e: TimeoutCancellationException) {
                if (retryLimit != null && ++failures >= retryLimit) {
                    throw IOException("恢复 Hermes 会话超时", e)
                }
            } catch (e: IOException) {
                if (retryLimit != null && ++failures >= retryLimit) throw e
            }
            delay(1_000L * (failures + 1))
        }
    }

    private suspend fun openConnection(
        method: String,
        params: JsonObject,
        storedId: String?,
        recovering: Boolean,
    ): Connection? {
        val ticket = withContext(Dispatchers.IO) { fetchTicket() }
        val wsUrl = base.replaceFirst("http", "ws") + "/api/ws"
        val req = Request.Builder()
            .url(wsUrl)
            .header("Sec-WebSocket-Protocol", "hermes-gateway-v1, hermes-gateway-ticket.$ticket")
            .build()
        val current = synchronized(stateLock) {
            if (recovering && stopped) return null
            Connection(method, params, storedId).also {
                connection = it
                it.socket = httpClient.newWebSocket(req, it)
            }
        }
        try {
            withTimeout(30_000L) { current.ready.await() }
        } catch (e: Exception) {
            synchronized(stateLock) { current.disconnect(e) }
            throw e
        }
        return current
    }

    private fun fetchTicket(): String {
        val req = Request.Builder()
            .url("$base/api/auth/ws-ticket")
            .header("Authorization", "Bearer $token")
            .post("".toRequestBody("application/json".toMediaType()))
            .build()
        val call = httpClient.newCall(req)
        call.timeout().timeout(20, TimeUnit.SECONDS)
        call.execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw IOException("取票失败：HTTP ${res.code}")
            val result = try {
                json.parseToJsonElement(body) as? JsonObject
            } catch (e: IllegalArgumentException) {
                throw IOException("取票响应不是 JSON 对象", e)
            }
            return result?.string("ticket") ?: throw IOException("响应里没有 ticket")
        }
    }

    private inner class Connection(
        private val sessionMethod: String,
        private val sessionParams: JsonObject,
        private val resumeId: String?,
    ) : WebSocketListener() {
        val ready = CompletableDeferred<Unit>()
        val disconnected = CompletableDeferred<Unit>()
        var socket: WebSocket? = null
        private var sessionId: String? = null
        private var nextId = 4L
        private var executionGeneration: JsonPrimitive? = null
        private var canonical = false
        private var resumedRunning = false
        private val requests = mutableMapOf<JsonPrimitive, RequestState>()
        private val replies = mutableMapOf<Long, CompletableDeferred<JsonObject>>()
        private val approvalReplies = mutableMapOf<Long, RequestState>()
        private val settledDuringResume = mutableSetOf<JsonPrimitive>()

        override fun onMessage(webSocket: WebSocket, text: String) {
            val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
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
                method != "approval" && method != "clarify" -> -32601 to "Unsupported server request"
                params == null -> -32602 to "Invalid request parameters"
                sessionId != null && params.string("session_id") != sessionId ->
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
            registerRequest(id, method, checkNotNull(params))
        }

        private fun registerRequest(
            id: JsonPrimitive,
            method: String,
            params: JsonObject,
            viaRpc: Boolean = false,
        ) {
            if (id in requests || id in settledDuringResume) return
            val ask = HermesAsk(id, method, params, conversationId, connectionKey, ::answer)
            val request = RequestState(ask, viaRpc, turn)
            requests[id] = request
            request.turn?.startRequest(request)
            pendingRequests.update { it + (ask.key to ask) }
        }

        private suspend fun answer(ask: HermesAsk, result: JsonObject): Boolean {
            val attempt = synchronized(stateLock) {
                val request = requests[ask.id] ?: return false
                if (request.ask !== ask || request.attempt != null) return false
                val choice = result.string("choice")
                val rpcId = if (request.viaRpc) nextId++ else null
                val pending = AnswerAttempt(choice, rpcId)
                request.attempt = pending
                try {
                    if (rpcId == null) {
                        replyToRequest(ask.id, "result", result)
                    } else {
                        approvalReplies[rpcId] = request
                        send(rpcId, "approval.respond", sessionParams {
                            if (canonical) {
                                put("prompt_id", ask.id)
                                val generation = ask.params["execution_generation"] ?: executionGeneration
                                put("execution_generation", generation ?: throw IOException("缺少审批所属轮次"))
                            } else {
                                put("request_id", ask.id)
                            }
                            put("choice", choice)
                        })
                    }
                } catch (_: IOException) {
                    completeAnswer(request, confirmed = false)
                }
                request to pending
            }
            val (request, pending) = attempt
            try {
                return withTimeoutOrNull(10_000L) { pending.confirmed.await() } == true
            } finally {
                synchronized(stateLock) {
                    if (request.attempt === pending) completeAnswer(request, confirmed = false)
                }
            }
        }

        private fun completeAnswer(request: RequestState, confirmed: Boolean) {
            val attempt = request.attempt ?: return
            request.attempt = null
            attempt.rpcId?.let { approvalReplies.remove(it) }
            // A reverse request only confirms that it was resolved, without identifying the responder.
            val summary = when {
                !confirmed -> "发送失败"
                !request.viaRpc -> "服务器已处理"
                attempt.choice == "deny" -> "已拒绝"
                else -> "已允许"
            }
            if (confirmed) removeRequest(request)
            request.turn?.recordRequest(request, summary, failed = !confirmed || attempt.choice == "deny")
            attempt.confirmed.complete(confirmed)
        }

        private fun replyToRequest(id: JsonPrimitive, key: String, value: JsonObject) {
            val reply = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put(key, value)
            }
            if (socket?.send(reply.toString()) != true) throw IOException("回传 Hermes 请求结果失败")
        }

        private fun removeRequest(request: RequestState) {
            val ask = request.ask
            if (!requests.remove(ask.id, request)) return
            pendingRequests.update { pending ->
                if (pending[ask.key] === ask) pending - ask.key else pending
            }
        }

        private fun settleRequest(id: JsonPrimitive, reason: String?) {
            if (!ready.isCompleted) settledDuringResume.add(id)
            val request = requests[id] ?: return
            removeRequest(request)
            if (request.attempt != null) {
                if (reason != "resolved" || !request.viaRpc) {
                    completeAnswer(request, confirmed = reason == "resolved")
                }
                return
            }
            val summary = when (reason) {
                "timeout" -> "等待超时"
                "resolved" -> "已在其他客户端处理"
                "interrupted" -> "已中断"
                else -> "请求已撤回"
            }
            request.turn?.recordRequest(request, summary, failed = reason != "resolved")
        }

        private fun handleReply(obj: JsonObject) {
            val id = (obj["id"] as? JsonPrimitive)?.longOrNull ?: return
            if (replies.remove(id)?.complete(obj) == true) return
            val error = obj["error"] as? JsonObject
            val result = obj["result"] as? JsonObject
            approvalReplies.remove(id)?.let { request ->
                val confirmed = error == null && (result?.string("status") == "resolved" ||
                    ((result?.get("resolved") as? JsonPrimitive)?.longOrNull ?: 0L) > 0)
                completeAnswer(request, confirmed)
                return
            }
            when (id) {
                2L -> {
                    if (sessionId != null) return
                    if (error != null) throw IOException(error.string("message") ?: "会话连接失败")
                    val data = result ?: throw IOException("响应里没有会话结果")
                    sessionId = data.string("session_id") ?: throw IOException("响应里没有 session_id")
                    val stored = data.string("stored_session_id") ?: resumeId
                        ?: throw IOException("响应里没有 stored_session_id")
                    if (stored != storedSessionId) {
                        saveSessionId(stored)
                        storedSessionId = stored
                    }
                    executionGeneration = data.requestId("execution_generation")
                    canonical = data["authority_epoch"] != null
                    if (resumeId == null) {
                        ready.complete(Unit)
                        return
                    }
                    resumedRunning = (data["running"] as? JsonPrimitive)?.booleanOrNull != false
                    (data["open_requests"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { entry ->
                        val requestId = entry.requestId("id") ?: return@forEach
                        val method = entry.string("method") ?: return@forEach
                        if (method != "approval" && method != "clarify") return@forEach
                        val params = entry["params"] as? JsonObject ?: return@forEach
                        registerRequest(requestId, method, params)
                    }
                    send(3L, "approval.pending", sessionParams())
                }

                3L -> {
                    if (error != null && error.requestId("code")?.longOrNull != -32601L) {
                        throw IOException(error.string("message") ?: "读取待审批请求失败")
                    }
                    (result?.get("approvals") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { entry ->
                        val approvalId = entry.requestId("request_id") ?: return@forEach
                        if (requests.values.none { it.ask.params.requestId("request_id") == approvalId }) {
                            registerRequest(approvalId, "approval", entry, viaRpc = true)
                        }
                    }
                    settledDuringResume.clear()
                    if (!resumedRunning && requests.isEmpty()) finishTurn(null)
                    ready.complete(Unit)
                }

                turn?.requestId -> {
                    if (error != null) failTurn(IOException(error.string("message") ?: "提交失败"))
                }
            }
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
            val (id, response) = synchronized(stateLock) {
                val id = nextId++
                send(id, method, params)
                id to deferredReply(id)
            }
            try {
                return response.await()
            } finally {
                synchronized(stateLock) { replies.remove(id) }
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

                "request.cancel" -> payload?.requestId("id")?.let { settleRequest(it, payload.string("reason")) }
                "approval.request" -> payload?.requestId("prompt_id")?.let {
                    registerRequest(it, "approval", payload, viaRpc = true)
                }
                "approval.settled" -> payload?.requestId("prompt_id")?.let { settleRequest(it, "resolved") }
                "message.delta" -> payload?.string("text")?.let { turn?.text(it) }
                "reasoning.delta" -> payload?.string("text")?.let { turn?.reasoning(it) }
                "tool.start" -> payload?.let { turn?.toolStart(it) }
                "tool.complete" -> payload?.let { turn?.toolComplete(it) }
                "message.complete", "turn.end" -> finishTurn(payload?.string("text"))

                "error", "turn.error" -> {
                    failTurn(IOException(payload?.string("message") ?: "网关报错"))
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
            if (connection === this) connection = null
            for (request in requests.values.toList()) {
                completeAnswer(request, confirmed = false)
                removeRequest(request)
            }
            approvalReplies.values.toSet().forEach { completeAnswer(it, confirmed = false) }
            replies.values.forEach { it.completeExceptionally(cause) }
            replies.clear()
            ready.completeExceptionally(cause)
            disconnected.complete(Unit)
            if (!graceful || socket?.close(1000, null) != true) socket?.cancel()
            socket = null
        }

        fun submit(text: String): Flow<StreamChunk> {
            if (sessionId == null) throw IOException("会话尚未连接")
            check(turn == null && requests.isEmpty()) { "Hermes 会话仍有轮次或审批等待处理" }
            val current = Turn(nextId++)
            send(current.requestId, "prompt.submit", sessionParams {
                put("text", text)
                put("submission_id", UUID.randomUUID().toString())
            })
            turn = current
            return current.events.receiveAsFlow()
        }

        fun clearRequests(summary: String) {
            for (request in requests.values.toList()) {
                removeRequest(request)
                if (request.attempt == null) {
                    request.turn?.recordRequest(request, summary, failed = true)
                } else {
                    completeAnswer(request, confirmed = false)
                }
            }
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

    private val HermesAsk.key get() = RequestKey(connectionKey, conversationId, id)

    private fun JsonObject.requestId(key: String): JsonPrimitive? =
        (get(key) as? JsonPrimitive)?.takeIf { value ->
            value != JsonNull && (value.isString || value.booleanOrNull == null)
        }

    private class RequestState(val ask: HermesAsk, val viaRpc: Boolean, val turn: Turn?) {
        var attempt: AnswerAttempt? = null
    }

    private class AnswerAttempt(val choice: String?, val rpcId: Long?) {
        val confirmed = CompletableDeferred<Boolean>()
    }

    private inner class Turn(val requestId: Long) {
        val events = Channel<StreamChunk>(Channel.UNLIMITED)
        val finished = CompletableDeferred<Unit>()
        private val requestIds = mutableSetOf<JsonPrimitive>()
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

        fun startRequest(request: RequestState) {
            val ask = request.ask
            if (!requestIds.add(ask.id)) return
            endText()
            endReasoning()
            events.trySend(StreamChunk.ServerToolStart(
                id = "hermes-request:${ask.id}",
                toolName = if (ask.isApproval) "审批" else "澄清",
                input = ask.description.takeIf { it.isNotBlank() }?.let(::JsonPrimitive),
            ))
        }

        fun recordRequest(request: RequestState, summary: String, failed: Boolean = false) {
            startRequest(request)
            events.trySend(StreamChunk.ServerToolEnd(
                id = "hermes-request:${request.ask.id}",
                status = if (failed) ServerToolStatus.FAILED else ServerToolStatus.COMPLETED,
                metadata = buildJsonObject { put("summary", summary) },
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

    fun submit(text: String): Flow<StreamChunk> = synchronized(stateLock) {
        val current = connection ?: throw IOException("网关未连接")
        current.submit(text)
    }

    suspend fun interrupt() {
        val active = synchronized(stateLock) { turn } ?: return
        var acknowledged = false
        try {
            withTimeoutOrNull(8_000L) {
                ensureConnected()
                val current = synchronized(stateLock) {
                    if (turn !== active) null else connection
                } ?: return@withTimeoutOrNull
                acknowledged = current.interrupt()
                if (acknowledged) active.finished.await()
            }
        } catch (_: IOException) {
            // The persisted session can still be resumed after a failed interrupt.
        } finally {
            synchronized(stateLock) {
                stopped = acknowledged && turn !== active
                if (turn === active) failTurn(IOException("Hermes 中断未确认"))
                connection?.disconnect(IOException("停止 Hermes 轮次"), graceful = acknowledged)
            }
        }
    }

    internal fun close() {
        synchronized(stateLock) {
            val cause = IOException("Hermes 连接已关闭")
            connection?.disconnect(cause, graceful = true)
            failTurn(cause)
        }
    }

    private fun finishTurn(text: String?) {
        val active = turn
        connection?.clearRequests("本轮已结束")
        active?.finish(text)
        active?.finished?.complete(Unit)
        turn = null
    }

    fun failTurn(cause: Throwable) {
        synchronized(stateLock) {
            val active = turn ?: return
            active.events.close(cause)
            active.finished.complete(Unit)
            turn = null
        }
    }
}
