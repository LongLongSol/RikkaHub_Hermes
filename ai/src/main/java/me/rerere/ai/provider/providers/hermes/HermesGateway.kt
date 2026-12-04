package me.rerere.ai.provider.providers.hermes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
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

/**
 * 到一个 Hermes 网关的最小客户端：取票 → 升级 WebSocket → 建会话 → 提交 → 收增量。
 *
 * 每帧是一个完整 JSON 对象，没有换行分隔；票据 30 秒一次性，每次拨号重新取。
 */
class HermesGateway(
    private val baseUrl: String,
    private val token: String,
) {
    sealed interface Event {
        data class Delta(val text: String) : Event
        data object Done : Event
        data class Failed(val message: String) : Event
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private val channel = Channel<Event>(Channel.UNLIMITED)
    private val ready = CompletableDeferred<Unit>()
    private val session = CompletableDeferred<String>()
    private val base = baseUrl.trimEnd('/')

    private var socket: WebSocket? = null
    private var nextId = 1L

    fun events(): Flow<Event> = channel.receiveAsFlow()

    /** 取票、升级，等 gateway.ready 与 session.create 的返回。 */
    suspend fun connect() {
        val ticket = withContext(Dispatchers.IO) { fetchTicket() }
        val wsUrl = base.replaceFirst("http", "ws") + "/api/ws"
        val req = Request.Builder()
            .url(wsUrl)
            .header("Sec-WebSocket-Protocol", "hermes-gateway-v1, hermes-gateway-ticket.$ticket")
            .build()
        socket = http.newWebSocket(req, listener)
        ready.await()
        session.await()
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
            return json.parseToJsonElement(body).jsonObject["ticket"]?.jsonPrimitive?.content
                ?: throw IOException("响应里没有 ticket")
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return

            // RPC 回执：session.create 拿运行时 id
            val result = obj["result"]?.jsonObject
            if (result != null) {
                val sid = result["session_id"]?.jsonPrimitive?.content
                if (sid != null && !session.isCompleted) session.complete(sid)
                return
            }

            if (obj["method"]?.jsonPrimitive?.content != "event") return
            val params = obj["params"]?.jsonObject ?: return
            val type = params["type"]?.jsonPrimitive?.content ?: return
            val payload = params["payload"]?.jsonObject

            when (type) {
                "gateway.ready" -> {
                    send(request("client.capabilities", buildJsonObject {
                        put("client", buildJsonObject {
                            put("name", "rikkahub")
                            put("version", "provider-1")
                            put("kind", "mobile")
                        })
                        put("server_requests", false)
                    }))
                    send(request("session.create", buildJsonObject { put("source", "gui") }))
                    ready.complete(Unit)
                }

                "message.delta" -> {
                    val t = payload?.get("text")?.jsonPrimitive?.content ?: ""
                    if (t.isNotEmpty()) channel.trySend(Event.Delta(t))
                }

                "message.complete", "turn.end" -> {
                    channel.trySend(Event.Done)
                    channel.close()
                }

                "error", "turn.error" -> {
                    val m = payload?.get("message")?.jsonPrimitive?.content ?: "网关报错"
                    channel.trySend(Event.Failed(m))
                    channel.close()
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (!ready.isCompleted) ready.completeExceptionally(t)
            if (!session.isCompleted) session.completeExceptionally(t)
            channel.trySend(Event.Failed(t.message ?: "连接断开"))
            channel.close()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            channel.close()
            if (!ready.isCompleted) ready.completeExceptionally(IOException("连接被关闭（$code）"))
        }
    }

    private fun request(method: String, params: JsonObject): String =
        buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", nextId++)
            put("method", method)
            put("params", params)
        }.toString()

    private fun send(payload: String) {
        socket?.send(payload)
    }

    suspend fun submit(text: String) {
        val sid = session.await()
        send(request("prompt.submit", buildJsonObject {
            put("session_id", sid)
            put("text", text)
            put("submission_id", UUID.randomUUID().toString())
        }))
    }

    fun close() {
        runCatching { socket?.close(1000, "bye") }
        socket = null
        channel.close()
    }
}