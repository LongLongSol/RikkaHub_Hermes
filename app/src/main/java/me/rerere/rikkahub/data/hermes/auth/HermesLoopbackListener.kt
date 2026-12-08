package me.rerere.rikkahub.data.hermes.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicBoolean

internal data class LoopbackCallbackPayload(
    val code: String?,
    val state: String?,
    val error: String?,
    val errorDescription: String?,
)

/**
 * RFC 8252 §7.3 单次 loopback HTTP 回调监听：
 * - 严格绑定 `127.0.0.1` + 随机可用端口，绝不注册自定义 scheme；
 * - 收到一次 `/callback` 请求并写回提示页后立即关闭监听口；
 * - 协程取消、超时或进程退出时都会立即释放端口。
 */
internal class HermesLoopbackListener private constructor(
    private val serverSocket: ServerSocket,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val shutdownHook = Thread { close() }

    val port: Int = serverSocket.localPort
    val redirectUri: String = "http://$LOOPBACK_HOST:$port$CALLBACK_PATH"

    init {
        runCatching { Runtime.getRuntime().addShutdownHook(shutdownHook) }
    }

    suspend fun awaitSingleCallback(timeoutMs: Long): LoopbackCallbackPayload? =
        withContext(Dispatchers.IO) {
            val completionHandle = currentCoroutineContext().job.invokeOnCompletion { close() }
            try {
                val deadlineMs = System.currentTimeMillis() + timeoutMs
                var nonCallbackProbes = 0

                while (!closed.get()) {
                    val remainingMs = deadlineMs - System.currentTimeMillis()
                    if (remainingMs <= 0L) {
                        return@withContext null
                    }
                    serverSocket.soTimeout = remainingMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    val client = try {
                        serverSocket.accept()
                    } catch (_: SocketTimeoutException) {
                        return@withContext null
                    } catch (e: SocketException) {
                        if (closed.get()) {
                            return@withContext null
                        }
                        throw e
                    }

                    val parsed = handleConnection(client)
                    if (parsed != null) {
                        return@withContext parsed
                    }
                    nonCallbackProbes++
                    if (nonCallbackProbes >= MAX_IGNORED_PROBES) {
                        return@withContext null
                    }
                }
                null
            } catch (e: CancellationException) {
                throw e
            } finally {
                completionHandle.dispose()
                close()
            }
        }

    private fun handleConnection(client: Socket): LoopbackCallbackPayload? {
        client.use { socket ->
            socket.soTimeout = CLIENT_READ_TIMEOUT_MS
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine()?.trim().orEmpty()
            if (requestLine.isEmpty()) {
                return null
            }
            // 读完剩余请求头（设上限避免畸形连接阻塞）
            var headerLines = 0
            while (headerLines < MAX_HEADER_LINES) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                headerLines++
            }

            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0).orEmpty()
            val target = parts.getOrNull(1).orEmpty()
            val path = target.substringBefore('?')

            if (path != CALLBACK_PATH) {
                writeHttpResponse(
                    socket = socket,
                    statusLine = "204 No Content",
                    body = "",
                    contentType = null,
                )
                return null
            }

            if (method != "GET") {
                writeHttpResponse(
                    socket = socket,
                    statusLine = "405 Method Not Allowed",
                    body = buildCallbackHtml(
                        succeeded = false,
                        title = "请求方式无效",
                        detail = "请返回 RikkaHub 重新发起浏览器授权。",
                    ),
                    contentType = "text/html; charset=utf-8",
                )
                return LoopbackCallbackPayload(
                    code = null,
                    state = null,
                    error = "invalid_method",
                    errorDescription = "回调请求方法不支持：$method",
                )
            }

            val query = target.substringAfter('?', "")
            val params = parseQueryParams(query)
            val code = params["code"]?.takeIf { it.isNotBlank() }
            val state = params["state"]?.takeIf { it.isNotBlank() }
            val error = params["error"]?.takeIf { it.isNotBlank() }
            val errorDescription = params["error_description"]?.takeIf { it.isNotBlank() }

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
                socket = socket,
                statusLine = "200 OK",
                body = html,
                contentType = "text/html; charset=utf-8",
            )

            return LoopbackCallbackPayload(
                code = code,
                state = state,
                error = error,
                errorDescription = errorDescription,
            )
        }
    }

    private fun writeHttpResponse(
        socket: Socket,
        statusLine: String,
        body: String,
        contentType: String?,
    ) {
        runCatching {
            val bodyBytes = body.toByteArray(Charsets.UTF_8)
            val headers = buildString {
                append("HTTP/1.1 ").append(statusLine).append("\r\n")
                if (contentType != null) {
                    append("Content-Type: ").append(contentType).append("\r\n")
                }
                append("Content-Length: ").append(bodyBytes.size).append("\r\n")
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
            runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
        }
    }

    companion object {
        private const val LOOPBACK_HOST = "127.0.0.1"
        private const val CALLBACK_PATH = "/callback"
        private const val BACKLOG = 4
        private const val CLIENT_READ_TIMEOUT_MS = 3_000
        private const val MAX_HEADER_LINES = 64
        private const val MAX_IGNORED_PROBES = 8

        fun bindRandomPort(): HermesLoopbackListener {
            val socket = ServerSocket(0, BACKLOG, InetAddress.getByName(LOOPBACK_HOST))
            return HermesLoopbackListener(socket)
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
