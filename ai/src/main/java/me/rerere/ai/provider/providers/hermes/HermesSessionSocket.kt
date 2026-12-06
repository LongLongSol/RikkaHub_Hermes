package me.rerere.ai.provider.providers.hermes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun hermesCapabilities(serverRequests: Boolean) = buildJsonObject {
    put("client", buildJsonObject {
        put("name", "rikkahub")
        put("version", "provider-1")
        put("kind", "mobile")
    })
    put("server_requests", serverRequests)
}

private fun IOException.hermesTransportFailure(status: Int? = null): IOException = when {
    this is HermesAuthException -> this
    status == 407 || message == "Failed to authenticate with proxy" ->
        IOException("Hermes 代理认证失败，请检查用户名和密码", this)
    this is ConnectException ->
        IOException("连接 Hermes 网关失败，请检查网络和代理设置", this)
    this is SocketTimeoutException ->
        IOException("连接 Hermes 网关超时，请检查服务器地址和网络", this)
    this is UnknownHostException ->
        IOException("无法解析 Hermes 服务器域名，请检查服务器地址和网络", this)
    this is SSLException ->
        IOException("HTTPS 证书校验失败，请检查服务器地址和证书配置", this)
    else -> this
}

internal suspend fun socketRequest(
    base: String,
    token: String,
    calls: Call.Factory,
    timeoutMs: Long,
    tokenResolver: (suspend (rejectedToken: String?) -> String?)? = null,
): Request {
    val firstToken = tokenResolver?.invoke(null)?.takeIf { it.isNotBlank() } ?: token
    val ticket = try {
        fetchWsTicket(base, firstToken, calls, timeoutMs)
    } catch (e: TicketUnauthorizedException) {
        val reloggedToken = tokenResolver?.invoke(firstToken)?.takeIf { it.isNotBlank() && it != firstToken }
            ?: throw e.causeException
        try {
            fetchWsTicket(base, reloggedToken, calls, timeoutMs)
        } catch (retryError: TicketUnauthorizedException) {
            throw retryError.causeException
        }
    }
    return try {
        Request.Builder()
            .url(base.replaceFirst("http", "ws") + "/api/ws")
            .header("Sec-WebSocket-Protocol", "hermes-gateway-v1, hermes-gateway-ticket.$ticket")
            .build()
    } catch (e: IllegalArgumentException) {
        throw IOException("无效的 Hermes 网关地址", e)
    }
}

private class TicketUnauthorizedException(val causeException: IOException) : IOException(causeException.message, causeException)

private suspend fun fetchWsTicket(
    base: String,
    token: String,
    calls: Call.Factory,
    timeoutMs: Long,
): String {
    val ticketRequest = try {
        Request.Builder()
            .url("$base/api/auth/ws-ticket")
            .apply {
                if (token.isNotBlank()) header("Authorization", "Bearer $token")
            }
            .post("".toRequestBody("application/json".toMediaType()))
            .build()
    } catch (e: IllegalArgumentException) {
        throw IOException("无效的 Hermes 网关地址", e)
    }
    val call = calls.newCall(ticketRequest)
    return withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<String> { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    HermesWireTrace.record {
                        put("kind", "http")
                        put("dir", "s->c")
                        put("method", "POST")
                        put("url", "$base/api/auth/ws-ticket")
                        put("ok", false)
                        put("error", e.message ?: e::class.java.simpleName)
                    }
                    if (cont.isActive) cont.resumeWithException(e.hermesTransportFailure())
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            HermesWireTrace.record {
                                put("kind", "http")
                                put("dir", "s->c")
                                put("method", "POST")
                                put("url", "$base/api/auth/ws-ticket")
                                put("status", it.code)
                                put("ok", it.isSuccessful)
                            }
                            if (!it.isSuccessful) {
                                val failure = IOException("取票失败：HTTP ${it.code}").hermesTransportFailure(it.code)
                                if (it.code == 401) {
                                    throw TicketUnauthorizedException(failure)
                                }
                                throw failure
                            }
                            val data = Json.parseToJsonElement(it.body.string()) as? JsonObject
                            val ticket = data?.string("ticket") ?: throw IOException("响应里没有 ticket")
                            if (cont.isActive) cont.resume(ticket)
                        }
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                }
            })
        }
    } ?: throw IOException("取票超时")
}

/**
 * 一次 JSON-RPC 错误响应。
 * [data] 是服务端的 `error.data`：`reason` 之外的 `revision` / `execution_generation`
 * 是 `session.mutate` 的冲突回执（`revision_conflict` / `stale_generation`），调用方据此重试一次。
 */
class HermesRpcException(
    val code: Long?,
    message: String,
    val data: JsonObject? = null,
) : IOException(message) {
    val reason: String? get() = data?.string("reason")

    fun intField(key: String): Int? = (data?.get(key) as? JsonPrimitive)?.intOrNull
}

/** A physical Hermes connection. RPC replies are matched by wire id, notifications by session id. */
internal class HermesSessionSocket(
    private val base: String,
    private val token: String,
    private val calls: Call.Factory = HermesGateway.ticketHttpClient,
    sockets: WebSocket.Factory? = null,
    private val ticketTimeoutMs: Long = HermesGateway.DEFAULT_TICKET_TIMEOUT_MS,
    private val connectTimeoutMs: Long = HermesGateway.DEFAULT_CONNECT_TIMEOUT_MS,
    attachmentSocket: HermesAttachmentSocket? = null,
    private val tokenResolver: (suspend (rejectedToken: String?) -> String?)? = null,
) {
    constructor(
        base: String,
        token: String,
        client: OkHttpClient,
        tokenResolver: (suspend (rejectedToken: String?) -> String?)? = null,
    ) : this(
        base = base,
        token = token,
        calls = HermesGateway.ticketClient(client),
        sockets = null,
        ticketTimeoutMs = HermesGateway.effectiveTicketTimeoutMs(client),
        connectTimeoutMs = HermesGateway.effectiveConnectTimeoutMs(client),
        attachmentSocket = HermesAttachmentSocket(client),
        tokenResolver = tokenResolver,
    )

    private val attachmentSocket = attachmentSocket
        ?: if (sockets == null) HermesAttachmentSocket(HermesGateway.httpClient) else null
    private val sockets = sockets ?: checkNotNull(this.attachmentSocket)
    internal val ticketCallFactory: Call.Factory get() = calls
    internal val webSocketFactory: WebSocket.Factory get() = sockets
    private val connectMutex = Mutex()
    private val lock = Any()
    private var current: Wire? = null
    private var closed = false

    suspend fun connect(): Wire = connectMutex.withLock {
        synchronized(lock) {
            if (closed) throw IOException("Hermes 连接已关闭")
            current?.let { if (!it.closed) return@withLock it }
        }
        val request = socketRequest(base, token, calls, ticketTimeoutMs, tokenResolver)
        val wire = synchronized(lock) {
            if (closed) throw IOException("Hermes 连接已关闭")
            Wire().also {
                current = it
                it.socket = sockets.newWebSocket(request, it)
            }
        }
        try {
            withTimeoutOrNull(connectTimeoutMs) { wire.ready.await() } ?: throw IOException("连接 Hermes 网关超时")
            wire
        } catch (e: Exception) {
            wire.disconnect(e)
            throw e
        }
    }

    fun close() {
        val wire = synchronized(lock) {
            if (closed) return
            closed = true
            current.also { current = null }
        }
        wire?.disconnect(IOException("Hermes 连接已关闭"), graceful = true)
        // Keep the frame writer alive while it flushes the queued Close.
        attachmentSocket?.finishClosing()
    }

    internal inner class Link(
        private val wire: Wire,
        var storedId: String?,
        val onFrame: (JsonObject) -> Unit,
        val onClosed: (Throwable) -> Unit,
    ) {
        var runtimeId: String? = null
        fun send(frame: JsonObject) = wire.send(this, frame)
        fun forgetReply(id: Long) = wire.forgetReply(this, id)
        fun detach(closeIfIdle: Boolean) = wire.detach(this, closeIfIdle)
    }

    private data class Reply(
        val link: Link?,
        val id: JsonPrimitive,
        val bindsSession: Boolean,
        val deferred: CompletableDeferred<JsonObject>? = null,
    )

    internal inner class Wire : WebSocketListener() {
        val ready = CompletableDeferred<Unit>()
        var readyFrame: JsonObject? = null
            private set
        val sessionAuthority: Boolean get() = readyFrame.hasSessionAuthority()
        var closed = false
            private set
        lateinit var socket: WebSocket
        private var nextId = 1L
        private val links = mutableSetOf<Link>()
        private val replies = mutableMapOf<Long, Reply>()
        // 帧构造与发送串行化，保证线上顺序与 id 分配一致，同时不占用 lock。
        private val sendLock = Any()

        fun attachedRuntime(storedId: String): String? = synchronized(lock) {
            links.firstOrNull { it.storedId == storedId }?.runtimeId
        }

        fun attach(storedId: String?, onFrame: (JsonObject) -> Unit, onClosed: (Throwable) -> Unit): Link =
            synchronized(lock) {
                if (closed) throw IOException("Hermes 连接已关闭")
                Link(this, storedId, onFrame, onClosed).also(links::add)
            }

        fun detach(link: Link, closeIfIdle: Boolean) {
            val idle = synchronized(lock) {
                if (!links.remove(link)) return
                replies.values.removeAll { it.link === link }
                val shouldClose = closeIfIdle && links.isEmpty() && replies.isEmpty()
                if (shouldClose) closed = true
                shouldClose
            }
            if (idle) closeTransport(graceful = true)
        }

        fun forgetReply(link: Link, id: Long) {
            val localId = JsonPrimitive(id)
            synchronized(lock) {
                replies.values.removeAll { it.link === link && it.id == localId }
            }
        }

        fun send(link: Link, frame: JsonObject): Boolean {
            val method = frame.string("method")
            if (method == null) {
                synchronized(sendLock) {
                    if (synchronized(lock) { closed || link !in links }) return false
                    return socket.send(frame.toString()).also { sent ->
                        if (sent) traceWs("c->s", frame)
                    }
                }
            }
            val id = frame["id"] as? JsonPrimitive ?: return false
            val wireId = synchronized(lock) {
                if (closed || link !in links) return false
                val assigned = nextId++
                replies[assigned] = Reply(link, id, method == "session.resume" || method == "session.create")
                assigned
            }
            synchronized(sendLock) {
                if (synchronized(lock) { closed || link !in links }) {
                    synchronized(lock) { replies.remove(wireId) }
                    return false
                }
                val wireFrame = JsonObject(frame + ("id" to JsonPrimitive(wireId)))
                return socket.send(wireFrame.toString()).also { sent ->
                    if (sent) traceWs("c->s", wireFrame)
                    else synchronized(lock) { replies.remove(wireId) }
                }
            }
        }

        suspend fun rpc(method: String, params: JsonObject): JsonObject {
            val deferred = CompletableDeferred<JsonObject>()
            val id = synchronized(lock) {
                if (closed) throw IOException("Hermes 连接已关闭")
                val assigned = nextId++
                replies[assigned] = Reply(null, JsonPrimitive(assigned), false, deferred)
                assigned
            }
            if (!sendWireRpc(id, method, params)) {
                synchronized(lock) { replies.remove(id) }
                throw IOException("发送失败：$method")
            }
            val frame = try {
                withTimeoutOrNull(30_000L) { deferred.await() } ?: throw IOException("Hermes 请求超时：$method")
            } finally {
                synchronized(lock) { replies.remove(id) }
            }
            val error = frame["error"] as? JsonObject
            if (error != null) {
                throw HermesRpcException((error["code"] as? JsonPrimitive)?.longOrNull,
                    error.string("message") ?: "Hermes 请求失败",
                    error["data"] as? JsonObject)
            }
            return frame["result"] as? JsonObject ?: throw IOException("Hermes 响应缺少 result")
        }

        private fun sendWireRpc(id: Long, method: String, params: JsonObject): Boolean =
            synchronized(sendLock) {
                if (synchronized(lock) { closed }) return false
                val frame = requestFrame(id, method, params)
                socket.send(frame.toString()).also { sent ->
                    if (sent) traceWs("c->s", frame)
                }
            }

        private fun traceWs(dir: String, frame: JsonObject) {
            HermesWireTrace.record {
                put("kind", "ws")
                put("dir", dir)
                put("base", base)
                put("frame", frame)
            }
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            HermesWireTrace.record {
                put("kind", "ws_lifecycle")
                put("event", "open")
                put("base", base)
                put("status", response.code)
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val frame = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
            traceWs("s->c", frame)
            val params = frame["params"] as? JsonObject
            val method = frame.string("method")
            if (method == "event" && params?.string("type") == "gateway.ready") {
                synchronized(lock) {
                    if (closed || ready.isCompleted) return
                    readyFrame = params["payload"] as? JsonObject
                    val capsFrame = requestFrame(nextId++, "client.capabilities", hermesCapabilities(true))
                    if (socket.send(capsFrame.toString())) {
                        traceWs("c->s", capsFrame)
                        ready.complete(Unit)
                    }
                }
                return
            }
            if (method == null) {
                val id = (frame["id"] as? JsonPrimitive)?.longOrNull ?: return
                val reply = synchronized(lock) {
                    val entry = replies.remove(id) ?: return
                    if (entry.bindsSession) {
                        val result = frame["result"] as? JsonObject
                        entry.link?.let { link ->
                            result?.string("session_id")?.let { link.runtimeId = it }
                            (result?.string("stored_session_id") ?: result?.string("session_key"))?.let {
                                link.storedId = it
                            }
                        }
                    }
                    entry
                }
                reply.deferred?.complete(frame)
                reply.link?.onFrame?.invoke(JsonObject(frame + ("id" to reply.id)))
                return
            }
            val sid = params?.string("session_id") ?: (params?.get("payload") as? JsonObject)?.string("session_id")
            val target = if (sid != null) synchronized(lock) {
                links.firstOrNull { it.runtimeId == sid || it.storedId == sid }
            } else {
                null
            }
            target?.onFrame?.invoke(frame)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            HermesWireTrace.record {
                put("kind", "ws_lifecycle")
                put("event", "failure")
                put("base", base)
                response?.code?.let { put("status", it) }
                put("error", t.message ?: t::class.java.simpleName)
            }
            disconnect((t as? IOException)?.hermesTransportFailure(response?.code) ?: t)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            HermesWireTrace.record {
                put("kind", "ws_lifecycle")
                put("event", "closing")
                put("base", base)
                put("code", code)
                put("reason", reason)
            }
            disconnect(IOException("连接被关闭（$code）"))
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            HermesWireTrace.record {
                put("kind", "ws_lifecycle")
                put("event", "closed")
                put("base", base)
                put("code", code)
                put("reason", reason)
            }
            disconnect(IOException("连接被关闭（$code）"))
        }

        fun disconnect(cause: Throwable, graceful: Boolean = false) {
            val (subscribers, pending) = synchronized(lock) {
                if (closed) return
                closed = true
                ready.completeExceptionally(cause)
                val snapshot = links.toList() to replies.values.toList()
                links.clear()
                replies.clear()
                snapshot
            }
            closeTransport(graceful)
            pending.forEach { it.deferred?.completeExceptionally(cause) }
            subscribers.forEach { it.onClosed(cause) }
        }

        private fun closeTransport(graceful: Boolean) {
            if (!graceful || !socket.close(1000, null)) socket.cancel()
        }
    }
}

private fun requestFrame(id: Long, method: String, params: JsonObject) = buildJsonObject {
    put("jsonrpc", "2.0")
    put("id", id)
    put("method", method)
    put("params", params)
}

internal fun JsonObject?.hasSessionAuthority(): Boolean =
    (this?.get("session_authority") as? JsonPrimitive)?.booleanOrNull == true
