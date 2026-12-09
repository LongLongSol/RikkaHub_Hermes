package me.rerere.rikkahub.data.hermes.auth

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class HermesPkceAuthTest {

    private data class RecordedHttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private data class MockHttpResponse(
        val code: Int,
        val body: String,
        val contentType: String = "application/json",
    )

    /**
     * 轻量级 loopback Mock HTTP Server（不引入额外 Gradle 测试依赖，使用真实 OkHttpClient 发包校验线协议）。
     */
    private class LoopbackMockServer : Closeable {
        private val serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val closed = AtomicBoolean(false)
        private val responses = LinkedBlockingQueue<MockHttpResponse>()
        private val recorded = LinkedBlockingQueue<RecordedHttpRequest>()
        private val workerThread: Thread

        val baseUrl: String = "http://127.0.0.1:${serverSocket.localPort}"

        init {
            workerThread = thread(isDaemon = true, name = "hermes-pkce-mock-server") {
                while (!closed.get()) {
                    val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
                    socket.use { client ->
                        client.soTimeout = 5_000
                        val input = BufferedInputStream(client.getInputStream())
                        val headerText = readUntilHeaderEnd(input).toString(Charsets.ISO_8859_1)
                        if (headerText.isEmpty()) return@use
                        val lines = headerText.split("\r\n").filter { it.isNotEmpty() }
                        val requestParts = lines.first().split(' ')
                        val method = requestParts.getOrElse(0) { "" }
                        val path = requestParts.getOrElse(1) { "" }
                        val headers = LinkedHashMap<String, String>()
                        for (line in lines.drop(1)) {
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                headers[line.substring(0, idx).trim().lowercase()] =
                                    line.substring(idx + 1).trim()
                            }
                        }
                        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                        val bodyBytes = readExactBytes(input, contentLength)
                        recorded.put(
                            RecordedHttpRequest(
                                method = method,
                                path = path,
                                headers = headers,
                                body = bodyBytes.toString(Charsets.UTF_8),
                            ),
                        )

                        val next = responses.poll(5, TimeUnit.SECONDS)
                            ?: MockHttpResponse(500, """{"detail":"no enqueued response"}""")
                        val respBytes = next.body.toByteArray(Charsets.UTF_8)
                        val statusText = when (next.code) {
                            200 -> "OK"
                            422 -> "Unprocessable Entity"
                            else -> "Status ${next.code}"
                        }
                        val head = buildString {
                            append("HTTP/1.1 ").append(next.code).append(' ').append(statusText).append("\r\n")
                            append("Content-Type: ").append(next.contentType).append("\r\n")
                            append("Content-Length: ").append(respBytes.size).append("\r\n")
                            append("Connection: close\r\n\r\n")
                        }.toByteArray(Charsets.US_ASCII)
                        val out = client.getOutputStream()
                        out.write(head)
                        out.write(respBytes)
                        out.flush()
                    }
                }
            }
        }

        fun enqueue(code: Int, body: String, contentType: String = "application/json") {
            responses.put(MockHttpResponse(code, body, contentType))
        }

        fun takeRequest(): RecordedHttpRequest =
            requireNotNull(recorded.poll(5, TimeUnit.SECONDS)) { "Timed out waiting for HTTP request" }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                runCatching { serverSocket.close() }
                runCatching { workerThread.join(2_000L) }
            }
        }

        private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray {
            val out = ByteArrayOutputStream()
            var state = 0
            while (true) {
                val b = input.read()
                if (b < 0) break
                out.write(b)
                state = when {
                    state == 0 && b == '\r'.code -> 1
                    state == 1 && b == '\n'.code -> 2
                    state == 2 && b == '\r'.code -> 3
                    state == 3 && b == '\n'.code -> break
                    b == '\r'.code -> 1
                    else -> 0
                }
            }
            return out.toByteArray()
        }

        private fun readExactBytes(input: BufferedInputStream, count: Int): ByteArray {
            if (count <= 0) return ByteArray(0)
            val buf = ByteArray(count)
            var offset = 0
            while (offset < count) {
                val read = input.read(buf, offset, count - offset)
                if (read < 0) break
                offset += read
            }
            return if (offset == count) buf else buf.copyOf(offset)
        }
    }

    @Test
    fun `exchangeAuthorizationCode sends JSON body to native token endpoint and parses bearer payload`() = runBlocking {
        LoopbackMockServer().use { server ->
            server.enqueue(
                code = 200,
                body = """{"access_token":"at-demo-123","refresh_token":"rt-demo-456","token_type":"Bearer",""" +
                    """"expires_at":1800000000,"provider":"keycloak","user_id":"alice"}""",
            )

            val result = HermesPkceAuth.exchangeAuthorizationCode(
                baseUrl = server.baseUrl,
                code = "code-abc",
                codeVerifier = "verifier-xyz",
                httpClient = OkHttpClient(),
            )

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/auth/native/token", request.path)
            assertTrue(
                "Expected application/json Content-Type, got ${request.headers["content-type"]}",
                request.headers["content-type"].orEmpty().lowercase().startsWith("application/json"),
            )
            assertEquals("application/json", request.headers["accept"])

            val payload = Json.parseToJsonElement(request.body).jsonObject
            assertEquals(setOf("code", "code_verifier"), payload.keys)
            assertEquals("code-abc", payload["code"]?.jsonPrimitive?.content)
            assertEquals("verifier-xyz", payload["code_verifier"]?.jsonPrimitive?.content)

            assertTrue("Expected Success, got $result", result is HermesPkceAuthResult.Success)
            val token = (result as HermesPkceAuthResult.Success).token
            assertEquals("at-demo-123", token.accessToken)
            assertEquals("rt-demo-456", token.refreshToken)
            assertEquals("Bearer", token.tokenType)
            assertEquals(1_800_000_000_000L, token.expiresAtEpochMs)
            assertEquals("keycloak", token.provider)
            assertEquals("alice", token.userId)
            assertEquals("alice", token.username)
        }
    }

    @Test
    fun `requestTokenRefresh sends JSON body to native refresh endpoint with provider`() = runBlocking {
        LoopbackMockServer().use { server ->
            server.enqueue(
                code = 200,
                body = """{"access_token":"at-new-789","refresh_token":"rt-new-012","token_type":"Bearer",""" +
                    """"expires_at":1800003600,"provider":"keycloak","user_id":"alice"}""",
            )

            val result = HermesPkceAuth.requestTokenRefresh(
                baseUrl = server.baseUrl,
                refreshToken = "rt-old-456",
                provider = "keycloak",
                fallbackUsername = "alice",
                fallbackUserId = "alice",
                httpClient = OkHttpClient(),
            )

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/auth/native/refresh", request.path)
            assertTrue(
                "Expected application/json Content-Type, got ${request.headers["content-type"]}",
                request.headers["content-type"].orEmpty().lowercase().startsWith("application/json"),
            )

            val payload = Json.parseToJsonElement(request.body).jsonObject
            assertEquals(setOf("refresh_token", "provider"), payload.keys)
            assertEquals("rt-old-456", payload["refresh_token"]?.jsonPrimitive?.content)
            assertEquals("keycloak", payload["provider"]?.jsonPrimitive?.content)

            assertTrue("Expected Success, got $result", result is HermesPkceAuthResult.Success)
            val token = (result as HermesPkceAuthResult.Success).token
            assertEquals("at-new-789", token.accessToken)
            assertEquals("rt-new-012", token.refreshToken)
            assertEquals("Bearer", token.tokenType)
            assertEquals(1_800_003_600_000L, token.expiresAtEpochMs)
            assertEquals("keycloak", token.provider)
            assertEquals("alice", token.userId)
        }
    }

    @Test
    fun `requestTokenRefresh allows empty provider string`() = runBlocking {
        LoopbackMockServer().use { server ->
            server.enqueue(
                code = 200,
                body = """{"access_token":"at-only","token_type":"Bearer","expires_at":1800007200}""",
            )

            val result = HermesPkceAuth.requestTokenRefresh(
                baseUrl = server.baseUrl,
                refreshToken = "rt-keep",
                httpClient = OkHttpClient(),
            )

            val request = server.takeRequest()
            assertEquals("/auth/native/refresh", request.path)
            val payload = Json.parseToJsonElement(request.body).jsonObject
            assertEquals(setOf("refresh_token", "provider"), payload.keys)
            assertEquals("rt-keep", payload["refresh_token"]?.jsonPrimitive?.content)
            assertEquals("", payload["provider"]?.jsonPrimitive?.content)

            assertTrue(result is HermesPkceAuthResult.Success)
            val token = (result as HermesPkceAuthResult.Success).token
            assertEquals("rt-keep", token.refreshToken)
            assertEquals(1_800_007_200_000L, token.expiresAtEpochMs)
        }
    }

    @Test
    fun `http 422 maps to readable message with first 180 chars of response body as detail`() = runBlocking {
        val long422Body = """{"detail":[{"type":"missing","loc":["body","code"],"msg":"Field required","input":null},""" +
            """{"type":"missing","loc":["body","code_verifier"],"msg":"Field required","input":null,"padding":"${"x".repeat(80)}"}]}"""
        assertTrue(long422Body.length > 180)

        LoopbackMockServer().use { server ->
            server.enqueue(code = 422, body = long422Body)
            server.enqueue(code = 422, body = long422Body)

            val exchangeResult = HermesPkceAuth.exchangeAuthorizationCode(
                baseUrl = server.baseUrl,
                code = "bad",
                codeVerifier = "bad",
                httpClient = OkHttpClient(),
            )
            assertTrue(exchangeResult is HermesPkceAuthResult.Failure)
            val exchangeFailure = exchangeResult as HermesPkceAuthResult.Failure
            assertEquals(HermesPkceErrorReason.TOKEN_EXCHANGE_FAILED, exchangeFailure.reason)
            assertEquals("请求格式与服务端不符（HTTP 422）", exchangeFailure.message)
            assertNotNull(exchangeFailure.detail)
            assertEquals(long422Body.take(180), exchangeFailure.detail)
            assertEquals(180, exchangeFailure.detail?.length)

            val refreshResult = HermesPkceAuth.requestTokenRefresh(
                baseUrl = server.baseUrl,
                refreshToken = "bad",
                provider = "",
                httpClient = OkHttpClient(),
            )
            assertTrue(refreshResult is HermesPkceAuthResult.Failure)
            val refreshFailure = refreshResult as HermesPkceAuthResult.Failure
            assertEquals(HermesPkceErrorReason.REFRESH_FAILED, refreshFailure.reason)
            assertEquals("请求格式与服务端不符（HTTP 422）", refreshFailure.message)
            assertEquals(long422Body.take(180), refreshFailure.detail)
        }
    }
}
