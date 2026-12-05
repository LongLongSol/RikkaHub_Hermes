package me.rerere.rikkahub.data.hermes

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/** 认证方式：网关自带的密码，或 Keycloak 换来的 Bearer。 */
sealed interface HermesAuth {
    data class Password(val username: String, val password: String) : HermesAuth
    data class Bearer(val token: String) : HermesAuth
}

/**
 * 一条到 Hermes 网关的连接。
 *
 *   1. POST /auth/password-login      → 会话 cookie（仅密码模式）
 *   2. POST /api/auth/ws-ticket       → 30 秒一次性票据（cookie 或 Bearer）
 *   3. GET  /api/ws                   → 子协议里带票据升级，等 gateway.ready
 *   4. client.capabilities            → 声明不接反向请求
 *   5. session.create                 → 运行时 session_id
 *   6. prompt.submit                  → 发文本，收 message.delta
 */
class HermesConnection(
    baseUrl: String,
    private val auth: HermesAuth,
    client: OkHttpClient = defaultHttpClient,
) {
    private val base = baseUrl.trimEnd('/')
    private val http = client
    private val wsClient = client.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(
            client.pingIntervalMillis.takeIf { it > 0 }?.toLong() ?: DEFAULT_PING_INTERVAL_MS,
            TimeUnit.MILLISECONDS,
        )
        .build()

    private var cookie: String? = null
    private var socket: WebSocket? = null
    private var nextId = 1L

    @Volatile
    var sessionId: String? = null
        private set

    var onEvent: ((HermesEvent) -> Unit)? = null
    var onClosed: ((String) -> Unit)? = null

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun login() {
        val pwd = auth as? HermesAuth.Password ?: return
        withContext(Dispatchers.IO) {
            val body = JSONObject()
                .put("provider", "basic")
                .put("username", pwd.username)
                .put("password", pwd.password)
                .toString()
                .toRequestBody(jsonType)

            http.newCall(
                Request.Builder().url("$base/auth/password-login").post(body).build(),
            ).execute().use { res ->
                if (!res.isSuccessful) throw IllegalStateException("登录失败：HTTP ${res.code}")
                val parts = res.headers.values("Set-Cookie")
                    .mapNotNull { it.substringBefore(';').takeIf { kv -> kv.startsWith("hermes_session") } }
                if (parts.isEmpty()) throw IllegalStateException("登录成功但没有拿到会话 cookie")
                cookie = parts.joinToString("; ")
            }
        }
    }

    private fun withAuth(builder: Request.Builder): Request.Builder = when (auth) {
        is HermesAuth.Password -> builder.header("Cookie", cookie ?: throw IllegalStateException("尚未登录"))
        is HermesAuth.Bearer -> builder.header("Authorization", "Bearer ${auth.token}")
    }

    private suspend fun ticket(): String = withContext(Dispatchers.IO) {
        val req = withAuth(
            Request.Builder()
                .url("$base/api/auth/ws-ticket")
                .post("".toRequestBody(jsonType)),
        ).build()

        http.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw IllegalStateException("取票失败：HTTP ${res.code}")
            JSONObject(text).optString("ticket").ifEmpty { throw IllegalStateException("响应里没有 ticket") }
        }
    }

    suspend fun connect() {
        val t = ticket()
        val wsUrl = base.replaceFirst("http", "ws") + "/api/ws"
        val req = Request.Builder()
            .url(wsUrl)
            .header("Sec-WebSocket-Protocol", "hermes-gateway-v1, hermes-gateway-ticket.$t")
            .build()

        socket = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val event = HermesProtocol.parse(text)
                when (event) {
                    is HermesEvent.Ready -> {
                        send(
                            HermesProtocol.request(
                                nextId++,
                                "client.capabilities",
                                JSONObject()
                                    .put(
                                        "client",
                                        JSONObject()
                                            .put("name", "rikkahub")
                                            .put("version", "hermes-link-1")
                                            .put("kind", "mobile"),
                                    )
                                    .put("server_requests", false),
                            ),
                        )
                        send(HermesProtocol.request(nextId++, "session.create", JSONObject().put("source", "gui")))
                    }

                    is HermesEvent.SessionReady -> sessionId = event.sessionId
                    else -> Unit
                }
                onEvent?.invoke(event)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onClosed?.invoke(t.message ?: "连接断开")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onClosed?.invoke("连接关闭（$code）$reason")
            }
        })
    }

    private fun send(payload: String) {
        socket?.send(payload)
    }

    fun submit(text: String): Boolean {
        val sid = sessionId ?: return false
        val params = JSONObject()
            .put("session_id", sid)
            .put("text", text)
            .put("submission_id", UUID.randomUUID().toString())
        send(HermesProtocol.request(nextId++, "prompt.submit", params))
        return true
    }

    fun close() {
        runCatching { socket?.close(1000, "bye") }
        socket = null
        sessionId = null
    }

    companion object {
        private const val DEFAULT_PING_INTERVAL_MS = 25_000L
        private val defaultHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}