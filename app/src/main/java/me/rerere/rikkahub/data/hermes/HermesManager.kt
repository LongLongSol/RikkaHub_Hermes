package me.rerere.rikkahub.data.hermes

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient

/**
 * RikkaHub ↔ Hermes 的连接状态。进程内单例，页面与回调共享。
 * v1 只做一条运行时会话：连上、发文本、流式收回答。
 */
object HermesManager {

    enum class Status { Idle, Connecting, Ready, Streaming, Error }

    data class Msg(val fromUser: Boolean, val text: String, val streaming: Boolean = false)

    data class Config(
        val baseUrl: String = "http://10.10.0.12:9119",
        val issuer: String = "https://login.ants.ink/realms/longstation",
        val clientId: String = HermesOidc.CLIENT_ID,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _config = MutableStateFlow(Config())
    val config: StateFlow<Config> = _config.asStateFlow()

    private val _status = MutableStateFlow(Status.Idle)
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _messages = MutableStateFlow<List<Msg>>(emptyList())
    val messages: StateFlow<List<Msg>> = _messages.asStateFlow()

    private var conn: HermesConnection? = null
    private var pending: PendingOidc? = null

    private data class PendingOidc(val baseUrl: String, val issuer: String, val challenge: HermesOidc.Challenge)

    fun updateConfig(block: (Config) -> Config) {
        _config.update(block)
    }

    /** 生成授权 URL，同时记下这次的 PKCE 与目标地址。 */
    fun authorizeUrl(): String {
        val cfg = _config.value
        val ch = HermesOidc.newChallenge()
        pending = PendingOidc(cfg.baseUrl, cfg.issuer, ch)
        return HermesOidc.authorizeUrl(cfg.issuer, cfg.clientId, ch)
    }

    /** Activity 收到 hermesclient://callback 时调用。 */
    fun handleCallback(uri: String, client: OkHttpClient) {
        val p = pending ?: run {
            _error.value = "没有进行中的登录（可能进程被回收，重试一次）"
            _status.value = Status.Error
            return
        }
        val code = HermesOidc.parseCode(uri, p.challenge.state)
        if (code == null) {
            _error.value = "回调校验失败：state 不匹配或没有 code"
            _status.value = Status.Error
            return
        }
        pending = null
        _status.value = Status.Connecting
        _error.value = null
        scope.launch {
            runCatching { HermesOidc.exchange(p.issuer, _config.value.clientId, code, p.challenge.verifier, client) }
                .onSuccess { token -> attach(HermesConnection(p.baseUrl, HermesAuth.Bearer(token), client)) }
                .onFailure {
                    _status.value = Status.Error
                    _error.value = it.message ?: "OIDC 登录失败"
                }
        }
    }

    fun connectWithPassword(username: String, password: String, client: OkHttpClient) {
        if (conn != null) return
        val cfg = _config.value
        _status.value = Status.Connecting
        _error.value = null
        scope.launch {
            runCatching {
                val c = HermesConnection(cfg.baseUrl, HermesAuth.Password(username, password), client)
                c.login()
                c
            }.onSuccess { attach(it) }
                .onFailure {
                    _status.value = Status.Error
                    _error.value = it.message ?: "连接失败"
                }
        }
    }

    private suspend fun attach(c: HermesConnection) {
        c.onEvent = { ev -> onEvent(ev) }
        c.onClosed = { msg ->
            conn = null
            if (_status.value != Status.Idle) _status.value = Status.Error
            _error.value = msg
        }
        c.connect()
        conn = c
        _status.value = Status.Ready
    }

    fun send(text: String) {
        val c = conn ?: return
        if (text.isBlank()) return
        if (!c.submit(text)) {
            _error.value = "会话还没准备好"
            return
        }
        _messages.update { it + Msg(fromUser = true, text = text) + Msg(fromUser = false, text = "", streaming = true) }
        _status.value = Status.Streaming
        _error.value = null
    }

    fun disconnect() {
        conn?.close()
        conn = null
        _status.value = Status.Idle
    }

    private fun onEvent(event: HermesEvent) {
        when (event) {
            is HermesEvent.Delta -> _messages.update { list ->
                val idx = list.indexOfLast { !it.fromUser && it.streaming }
                if (idx < 0) list else list.toMutableList().also { it[idx] = it[idx].copy(text = it[idx].text + event.text) }
            }

            is HermesEvent.Completed -> {
                _messages.update { list ->
                    val idx = list.indexOfLast { !it.fromUser && it.streaming }
                    if (idx < 0) list
                    else list.toMutableList().also {
                        val cur = it[idx]
                        val finalText = event.text?.takeIf { cur.text.isEmpty() } ?: cur.text
                        it[idx] = cur.copy(text = finalText, streaming = false)
                    }
                }
                _status.value = Status.Ready
            }

            is HermesEvent.Failed -> {
                _messages.update { list ->
                    list.toMutableList().also { l ->
                        val idx = l.indexOfLast { !it.fromUser && it.streaming }
                        if (idx >= 0) l[idx] = l[idx].copy(streaming = false)
                    }
                }
                _error.value = event.message
                _status.value = Status.Error
            }

            else -> Unit
        }
    }
}