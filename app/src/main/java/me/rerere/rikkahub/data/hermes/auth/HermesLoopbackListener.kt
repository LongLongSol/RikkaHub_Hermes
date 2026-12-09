package me.rerere.rikkahub.data.hermes.auth

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.Closeable
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal data class LoopbackCallbackPayload(
    val code: String?,
    val state: String?,
    val error: String?,
    val errorDescription: String?,
)

/**
 * RFC 8252 §7.3 单次 loopback HTTP 回调监听：
 * - 严格绑定 `127.0.0.1` + 随机可用端口，backlog 设为 16，绝不注册自定义 scheme；
 * - accept 循环与连接处理解耦：主循环仅负责 `accept()` 并立即交由固定小线程池并发处理，
 *   防止浏览器预连接（speculative preconnect）阻塞主循环或打满 backlog；
 * - 单条连接的请求行/头读取总超时压缩到 300ms，空闲连接、空行或非 `/callback` 路径立即回 `204 No Content` 并关连接；
 * - 仅认一次 `GET /callback`，写回 `200 OK` 提示页后立即关闭监听口并释放端口；其余连接一律 `204` 或 `400`，不影响主回调；
 * - 协程取消、超时或进程退出时都会立即释放监听端口与活跃连接。
 */
internal class HermesLoopbackListener private constructor(
    private val serverSocket: ServerSocket,
    private val onConnectionAccepted: ((Int) -> Unit)? = null,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val callbackClaimed = AtomicBoolean(false)
    private val acceptedConnections = AtomicInteger(0)
    private val _acceptedConnectionCount = MutableStateFlow(0)
    private val workerThreadIndex = AtomicInteger(0)
    private val activeClientSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val acceptThread = AtomicReference<Thread?>(null)
    private val callbackDeferred = CompletableDeferred<LoopbackCallbackPayload>()
    private val shutdownHook = Thread { close() }

    val port: Int = serverSocket.localPort
    val redirectUri: String = "http://$LOOPBACK_HOST:$port$CALLBACK_PATH"
    val acceptedConnectionCount: Int
        get() = acceptedConnections.get()
    val acceptedConnectionCountFlow: StateFlow<Int> = _acceptedConnectionCount.asStateFlow()

    private val workerPool = ThreadPoolExecutor(
        WORKER_POOL_SIZE,
        WORKER_POOL_SIZE,
        WORKER_KEEP_ALIVE_SECONDS,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
        ThreadFactory { runnable ->
            Thread(
                runnable,
                "hermes-loopback-worker-$port-${workerThreadIndex.incrementAndGet()}",
            ).apply {
                isDaemon = true
            }
        },
    ).apply {
        allowCoreThreadTimeOut(true)
    }

    init {
        runCatching { Runtime.getRuntime().addShutdownHook(shutdownHook) }
        logDebug("bound host=$LOOPBACK_HOST port=$port backlog=$BACKLOG")
    }

    suspend fun awaitSingleCallback(timeoutMs: Long): LoopbackCallbackPayload? =
        withContext(Dispatchers.IO) {
            if (timeoutMs <= 0L || closed.get() || !started.compareAndSet(false, true)) {
                close()
                return@withContext null
            }

            val completionHandle = currentCoroutineContext().job.invokeOnCompletion { close() }
            try {
                val loopThread = Thread(
                    { runAcceptLoop() },
                    "hermes-loopback-accept-$port",
                ).apply {
                    isDaemon = true
                }
                acceptThread.set(loopThread)
                loopThread.start()

                val payload = withTimeoutOrNull(timeoutMs) {
                    callbackDeferred.await()
                }
                if (payload == null && !closed.get()) {
                    logDebug(
                        "await timeout after ${timeoutMs}ms on port=$port " +
                            "totalConnections=${acceptedConnections.get()}",
                    )
                }
                payload
            } catch (e: CancellationException) {
                throw e
            } finally {
                completionHandle.dispose()
                close()
            }
        }

    private fun runAcceptLoop() {
        var consecutiveErrors = 0
        var lastFatalError: IOException? = null

        while (!closed.get() && !callbackClaimed.get()) {
            val client = try {
                serverSocket.accept()
            } catch (_: SocketTimeoutException) {
                continue
            } catch (e: SocketException) {
                if (closed.get() || callbackClaimed.get() || serverSocket.isClosed) {
                    break
                }
                consecutiveErrors++
                lastFatalError = e
                logDebug(
                    "accept SocketException (#$consecutiveErrors/$MAX_CONSECUTIVE_ACCEPT_ERRORS) " +
                        "port=$port: ${e.message}",
                )
                if (consecutiveErrors >= MAX_CONSECUTIVE_ACCEPT_ERRORS) {
                    break
                }
                if (!sleepBrieflyOnAcceptError()) break
                continue
            } catch (e: IOException) {
                if (closed.get() || callbackClaimed.get() || serverSocket.isClosed) {
                    break
                }
                consecutiveErrors++
                lastFatalError = e
                logDebug(
                    "accept IOException (#$consecutiveErrors/$MAX_CONSECUTIVE_ACCEPT_ERRORS) " +
                        "port=$port: ${e.message}",
                )
                if (consecutiveErrors >= MAX_CONSECUTIVE_ACCEPT_ERRORS) {
                    break
                }
                if (!sleepBrieflyOnAcceptError()) break
                continue
            }

            consecutiveErrors = 0
            val connId = acceptedConnections.incrementAndGet()
            _acceptedConnectionCount.value = connId
            runCatching { onConnectionAccepted?.invoke(connId) }
            try {
                workerPool.execute { handleConnection(connId, client) }
            } catch (_: RejectedExecutionException) {
                logDebug("conn #$connId path=<none> action=pool_shutdown -> close (total=$connId)")
                runCatching { client.close() }
                break
            }
        }

        if (!closed.get() && !callbackClaimed.get() && lastFatalError != null &&
            consecutiveErrors >= MAX_CONSECUTIVE_ACCEPT_ERRORS
        ) {
            callbackDeferred.completeExceptionally(lastFatalError)
        }
    }

    private fun sleepBrieflyOnAcceptError(): Boolean = try {
        Thread.sleep(ACCEPT_ERROR_BACKOFF_MS)
        true
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    private fun handleConnection(connId: Int, client: Socket) {
        var winningPayload: LoopbackCallbackPayload? = null
        var parsedPath = "<none>"
        activeClientSockets.add(client)
        try {
            if (closed.get()) {
                logDebug(
                    "conn #$connId path=$parsedPath action=listener_closed -> close " +
                        "(total=${acceptedConnections.get()})",
                )
                return
            }
            client.soTimeout = CLIENT_READ_TIMEOUT_MS
            runCatching { client.tcpNoDelay = true }

            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
            val readDeadlineNs = System.nanoTime() + CLIENT_READ_TIMEOUT_MS * 1_000_000L

            val rawRequestLine = try {
                reader.readLine()
            } catch (_: SocketTimeoutException) {
                writeHttpResponse(
                    socket = client,
                    statusLine = "204 No Content",
                    body = "",
                    contentType = null,
                )
                logDebug(
                    "conn #$connId path=<none> action=idle_timeout -> 204 " +
                        "(total=${acceptedConnections.get()})",
                )
                return
            }

            val requestLine = rawRequestLine?.trim().orEmpty()
            if (requestLine.isEmpty()) {
                writeHttpResponse(
                    socket = client,
                    statusLine = "204 No Content",
                    body = "",
                    contentType = null,
                )
                logDebug(
                    "conn #$connId path=<empty> action=empty_request -> 204 " +
                        "(total=${acceptedConnections.get()})",
                )
                return
            }

            val parts = requestLine.split(' ').filter { it.isNotEmpty() }
            val method = parts.getOrNull(0).orEmpty()
            val target = parts.getOrNull(1).orEmpty()
            if (method.isEmpty() || target.isEmpty()) {
                writeHttpResponse(
                    socket = client,
                    statusLine = "400 Bad Request",
                    body = "",
                    contentType = null,
                )
                logDebug(
                    "conn #$connId path=<malformed> action=bad_request_line -> 400 " +
                        "(total=${acceptedConnections.get()})",
                )
                return
            }

            val (path, query) = extractPathAndQuery(target)
            parsedPath = path

            val headersCompleted = readRemainingHeaders(
                reader = reader,
                socket = client,
                deadlineNs = readDeadlineNs,
            )
            if (!headersCompleted) {
                writeHttpResponse(
                    socket = client,
                    statusLine = "204 No Content",
                    body = "",
                    contentType = null,
                )
                logDebug(
                    "conn #$connId method=$method path=$path action=header_timeout -> 204 " +
                        "(total=${acceptedConnections.get()})",
                )
                return
            }

            if (path != CALLBACK_PATH) {
                writeHttpResponse(
                    socket = client,
                    statusLine = "204 No Content",
                    body = "",
                    contentType = null,
                )
                logDebug(
                    "conn #$connId method=$method path=$path action=ignored_path -> 204 " +
                        "(total=${acceptedConnections.get()})",
                )
                return
            }

            if (method != "GET") {
                writeHttpResponse(
                    socket = client,
                    statusLine = "400 Bad Request",
                    body = "",
                    contentType = null,
                )
                logDebug(
                    "conn #$connId method=$method path=$path action=unsupported_method -> 400 " +
                        "(total=${acceptedConnections.get()})",
                )
                return
            }

            if (!callbackClaimed.compareAndSet(false, true)) {
                writeHttpResponse(
                    socket = client,
                    statusLine = "204 No Content",
                    body = "",
                    contentType = null,
                )
                logDebug(
                    "conn #$connId method=$method path=$path action=duplicate_callback -> 204 " +
                        "(total=${acceptedConnections.get()})",
                )
                return
            }

            val params = parseQueryParams(query)
            val code = params["code"]?.takeIf { it.isNotBlank() }
            val state = params["state"]?.takeIf { it.isNotBlank() }
            val error = params["error"]?.takeIf { it.isNotBlank() }
            val errorDescription = params["error_description"]?.takeIf { it.isNotBlank() }

            winningPayload = LoopbackCallbackPayload(
                code = code,
                state = state,
                error = error,
                errorDescription = errorDescription,
            )

            val ok = code != null && error == null
            val html = if (ok) {
                buildCallbackHtml(
                    succeeded = true,
                    title = "授权已完成",
                    detail = "登录凭据已回传，请关闭此页面并返回 RikkaHub。",
                )
            } else {
                buildCallbackHtml(
                    succeeded = false,
                    title = "授权未完成",
                    detail = errorDescription ?: error ?: "未收到有效授权码，请返回 RikkaHub 重试。",
                )
            }

            writeHttpResponse(
                socket = client,
                statusLine = "200 OK",
                body = html,
                contentType = "text/html; charset=utf-8",
            )
            logDebug(
                "conn #$connId method=$method path=$path " +
                    "action=callback_accepted(hasCode=${code != null}, hasState=${state != null}, " +
                    "error=${error ?: "none"}) -> 200 (total=${acceptedConnections.get()})",
            )
        } catch (e: IOException) {
            logDebug(
                "conn #$connId path=$parsedPath action=io_error(${e.javaClass.simpleName}: ${e.message}) " +
                    "-> close (total=${acceptedConnections.get()})",
            )
        } finally {
            activeClientSockets.remove(client)
            runCatching { client.close() }
        }

        if (winningPayload != null) {
            // 先释放监听口再唤醒等待方，此时 200 提示页已冲刷并关闭客户端连接
            runCatching { serverSocket.close() }
            callbackDeferred.complete(winningPayload)
        }
    }

    private fun readRemainingHeaders(
        reader: BufferedReader,
        socket: Socket,
        deadlineNs: Long,
    ): Boolean {
        var headerLines = 0
        while (headerLines < MAX_HEADER_LINES) {
            val remainingNs = deadlineNs - System.nanoTime()
            if (remainingNs <= 0L) {
                return false
            }
            val remainingMs = ((remainingNs + 999_999L) / 1_000_000L)
                .coerceIn(1L, CLIENT_READ_TIMEOUT_MS.toLong())
                .toInt()
            socket.soTimeout = remainingMs
            val line = try {
                reader.readLine()
            } catch (_: SocketTimeoutException) {
                return false
            }
            if (line == null || line.isEmpty()) {
                return true
            }
            headerLines++
        }
        return true
    }

    private fun writeHttpResponse(
        socket: Socket,
        statusLine: String,
        body: String,
        contentType: String?,
    ) {
        runCatching {
            val bodyBytes = body.toByteArray(Charsets.UTF_8)
            val includeContentLength = !statusLine.startsWith("204")
            val headers = buildString {
                append("HTTP/1.1 ").append(statusLine).append("\r\n")
                if (contentType != null) {
                    append("Content-Type: ").append(contentType).append("\r\n")
                }
                if (includeContentLength) {
                    append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                }
                append("Cache-Control: no-store\r\n")
                append("Pragma: no-cache\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
            val output = socket.getOutputStream()
            output.write(headers.toByteArray(Charsets.US_ASCII))
            if (bodyBytes.isNotEmpty()) {
                output.write(bodyBytes)
            }
            output.flush()
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { serverSocket.close() }
            acceptThread.getAndSet(null)?.interrupt()
            activeClientSockets.forEach { socket ->
                runCatching { socket.close() }
            }
            activeClientSockets.clear()
            runCatching { workerPool.shutdownNow() }
            runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
            logDebug(
                "closed port=$port totalConnections=${acceptedConnections.get()} " +
                    "callbackReceived=${callbackClaimed.get()}",
            )
        }
    }

    companion object {
        private const val LOG_TAG = "HermesLoopback"
        const val LOOPBACK_HOST = "127.0.0.1"
        const val CALLBACK_PATH = "/callback"
        private const val BACKLOG = 16
        private const val CLIENT_READ_TIMEOUT_MS = 300
        private const val WORKER_POOL_SIZE = 16
        private const val WORKER_KEEP_ALIVE_SECONDS = 10L
        private const val MAX_HEADER_LINES = 64
        private const val MAX_CONSECUTIVE_ACCEPT_ERRORS = 16
        private const val ACCEPT_ERROR_BACKOFF_MS = 20L

        fun bindRandomPort(
            onPortBound: ((Int) -> Unit)? = null,
            onConnectionAccepted: ((Int) -> Unit)? = null,
        ): HermesLoopbackListener {
            val socket = ServerSocket(0, BACKLOG, InetAddress.getByName(LOOPBACK_HOST))
            return HermesLoopbackListener(
                serverSocket = socket,
                onConnectionAccepted = onConnectionAccepted,
            ).also { listener ->
                runCatching { onPortBound?.invoke(listener.port) }
            }
        }

        private fun logDebug(message: String) {
            runCatching { Log.d(LOG_TAG, message) }
        }

        private fun extractPathAndQuery(target: String): Pair<String, String> {
            val withoutFragment = target.substringBefore('#')
            val normalizedTarget = if (
                withoutFragment.startsWith("http://", ignoreCase = true) ||
                withoutFragment.startsWith("https://", ignoreCase = true)
            ) {
                val afterScheme = withoutFragment.substringAfter("://")
                val slashIndex = afterScheme.indexOf('/')
                if (slashIndex >= 0) afterScheme.substring(slashIndex) else "/"
            } else {
                withoutFragment
            }
            val path = normalizedTarget.substringBefore('?')
            val query = normalizedTarget.substringAfter('?', "")
            return path to query
        }

        internal fun parseQueryParams(query: String): Map<String, String> {
            if (query.isBlank()) return emptyMap()
            val result = LinkedHashMap<String, String>()
            for (pair in query.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
                val rawValue = if (eq >= 0) pair.substring(eq + 1) else ""
                val key = decodeUtf8(rawKey)
                val value = decodeUtf8(rawValue)
                if (key.isNotEmpty() && key !in result) {
                    result[key] = value
                }
            }
            return result
        }

        private fun decodeUtf8(raw: String): String =
            runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)

        private fun escapeHtml(text: String): String = text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")

        private fun buildCallbackHtml(
            succeeded: Boolean,
            title: String,
            detail: String,
        ): String {
            val accent = if (succeeded) "#C89B3C" else "#C94A4A"
            val mark = if (succeeded) "&#10003;" else "!"
            return """
                <!doctype html>
                <html lang="zh-CN">
                <head>
                  <meta charset="utf-8" />
                  <meta name="viewport" content="width=device-width, initial-scale=1" />
                  <title>${escapeHtml(title)} - Hermes</title>
                  <style>
                    :root { color-scheme: light dark; }
                    body {
                      margin: 0;
                      min-height: 100vh;
                      display: grid;
                      place-items: center;
                      padding: 24px;
                      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                      background: #101114;
                      color: #ECEEF2;
                    }
                    @media (prefers-color-scheme: light) {
                      body { background: #F6F7F9; color: #16181D; }
                      .card { background: #FFFFFF; border-color: #DCDFE6; }
                      .sub { color: #5B6270; }
                    }
                    .card {
                      width: min(100%, 420px);
                      padding: 28px 24px;
                      border: 1px solid #2A2E38;
                      border-radius: 12px;
                      background: #171A20;
                      box-sizing: border-box;
                    }
                    .code {
                      font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
                      font-size: 12px;
                      letter-spacing: 0.14em;
                      color: $accent;
                      margin: 0 0 18px;
                    }
                    .row {
                      display: flex;
                      align-items: center;
                      gap: 14px;
                    }
                    .badge {
                      width: 38px;
                      height: 38px;
                      flex: 0 0 38px;
                      border: 1.5px solid $accent;
                      border-radius: 8px;
                      display: grid;
                      place-items: center;
                      color: $accent;
                      font-size: 18px;
                      font-weight: 700;
                    }
                    h1 {
                      margin: 0;
                      font-size: 20px;
                      font-weight: 600;
                    }
                    .sub {
                      margin: 16px 0 0;
                      font-size: 14px;
                      line-height: 1.6;
                      color: #A2A8B4;
                    }
                  </style>
                </head>
                <body>
                  <main class="card" role="status" aria-live="polite">
                    <p class="code">HERMES // GATEWAY</p>
                    <div class="row">
                      <div class="badge" aria-hidden="true">$mark</div>
                      <h1>${escapeHtml(title)}</h1>
                    </div>
                    <p class="sub">${escapeHtml(detail)}</p>
                  </main>
                </body>
                </html>
            """.trimIndent()
        }
    }
}
