package me.rerere.rikkahub.data.hermes.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

class HermesLoopbackListenerTest {

    @Test
    fun `five idle connections do not block real callback and payload arrives within 2 seconds`() = runBlocking {
        var reportedPort: Int? = null
        val listener = HermesLoopbackListener.bindRandomPort(
            onPortBound = { reportedPort = it },
        )
        assertEquals(listener.port, reportedPort)
        assertTrue("Expected valid bound port, got ${listener.port}", listener.port > 0)

        val idleSockets = mutableListOf<Socket>()
        try {
            val callbackJob = async(Dispatchers.Default) {
                listener.awaitSingleCallback(timeoutMs = 5_000L)
            }

            val startNs = System.nanoTime()
            repeat(5) {
                val idle = Socket()
                idle.connect(InetSocketAddress("127.0.0.1", listener.port), 1_000)
                idleSockets.add(idle)
            }

            val (statusLine, body) = sendRawHttpRequest(
                port = listener.port,
                rawRequest = "GET /callback?code=code-ok-123&state=state-ok-456 HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${listener.port}\r\n" +
                    "Connection: close\r\n\r\n",
            )
            val payload = callbackJob.await()
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            assertEquals("HTTP/1.1 200 OK", statusLine)
            assertTrue("Expected success HTML body, got: $body", body.contains("授权已完成"))
            assertNotNull("Expected non-null payload", payload)
            assertEquals("code-ok-123", payload?.code)
            assertEquals("state-ok-456", payload?.state)
            assertNull(payload?.error)
            assertTrue(
                "Expected callback payload within 2000ms despite 5 idle sockets, took ${elapsedMs}ms",
                elapsedMs < 2_000L,
            )

            assertPortClosed(listener.port)
        } finally {
            idleSockets.forEach { runCatching { it.close() } }
            listener.close()
        }
    }

    @Test
    fun `non-callback paths and non-GET methods do not swallow subsequent callback`() = runBlocking {
        val listener = HermesLoopbackListener.bindRandomPort()
        try {
            val callbackJob = async(Dispatchers.Default) {
                listener.awaitSingleCallback(timeoutMs = 5_000L)
            }

            val ignoredPaths = listOf(
                "/favicon.ico",
                "/",
                "/robots.txt",
                "/apple-touch-icon.png",
                "/manifest.json",
                "/ping",
                "/health",
                "/callback/extra",
                "/other?code=fake&state=fake",
                "/static/app.js",
            )
            for (path in ignoredPaths) {
                val (status, _) = sendRawHttpRequest(
                    port = listener.port,
                    rawRequest = "GET $path HTTP/1.1\r\nHost: 127.0.0.1:${listener.port}\r\n\r\n",
                )
                assertEquals("Expected 204 for $path", "HTTP/1.1 204 No Content", status)
            }

            val (postStatus, _) = sendRawHttpRequest(
                port = listener.port,
                rawRequest = "POST /callback?code=bad&state=bad HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${listener.port}\r\n\r\n",
            )
            assertEquals("HTTP/1.1 400 Bad Request", postStatus)

            val (callbackStatus, _) = sendRawHttpRequest(
                port = listener.port,
                rawRequest = "GET /callback?code=real-code&state=real-state HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${listener.port}\r\n\r\n",
            )
            val payload = callbackJob.await()

            assertEquals("HTTP/1.1 200 OK", callbackStatus)
            assertNotNull("Expected callback payload after 10+ non-callback requests", payload)
            assertEquals("real-code", payload?.code)
            assertEquals("real-state", payload?.state)
            assertNull(payload?.error)
            assertTrue(
                "Expected at least 12 accepted connections, got ${listener.acceptedConnectionCount}",
                listener.acceptedConnectionCount >= 12,
            )
        } finally {
            listener.close()
        }
    }

    @Test
    fun `idle connection receives 204 promptly on read timeout without breaking subsequent callback`() = runBlocking {
        val listener = HermesLoopbackListener.bindRandomPort()
        try {
            val callbackJob = async(Dispatchers.Default) {
                listener.awaitSingleCallback(timeoutMs = 5_000L)
            }

            val startNs = System.nanoTime()
            val idleStatus = Socket().use { idle ->
                idle.connect(InetSocketAddress("127.0.0.1", listener.port), 1_000)
                idle.soTimeout = 1_500
                BufferedReader(InputStreamReader(idle.getInputStream(), Charsets.UTF_8)).readLine().orEmpty()
            }
            val idleElapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            assertEquals("HTTP/1.1 204 No Content", idleStatus)
            assertTrue(
                "Expected idle connection to get 204 promptly (<1500ms), took ${idleElapsedMs}ms",
                idleElapsedMs < 1_500L,
            )

            val (callbackStatus, _) = sendRawHttpRequest(
                port = listener.port,
                rawRequest = "GET /callback?code=after-idle&state=s-idle HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${listener.port}\r\n\r\n",
            )
            val payload = callbackJob.await()

            assertEquals("HTTP/1.1 200 OK", callbackStatus)
            assertEquals("after-idle", payload?.code)
            assertEquals("s-idle", payload?.state)
        } finally {
            listener.close()
        }
    }

    private fun sendRawHttpRequest(
        port: Int,
        rawRequest: String,
        readTimeoutMs: Int = 2_000,
    ): Pair<String, String> {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 1_000)
            socket.soTimeout = readTimeoutMs
            val out = socket.getOutputStream()
            out.write(rawRequest.toByteArray(Charsets.US_ASCII))
            out.flush()

            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val statusLine = reader.readLine().orEmpty()
            val bodyBuilder = StringBuilder()
            var inBody = false
            while (true) {
                val line = reader.readLine() ?: break
                if (!inBody) {
                    if (line.isEmpty()) {
                        inBody = true
                    }
                } else {
                    if (bodyBuilder.isNotEmpty()) bodyBuilder.append('\n')
                    bodyBuilder.append(line)
                }
            }
            return statusLine to bodyBuilder.toString()
        }
    }

    private fun assertPortClosed(port: Int) {
        try {
            Socket().use { probe ->
                probe.connect(InetSocketAddress("127.0.0.1", port), 500)
            }
            fail("Expected loopback port $port to be closed after callback")
        } catch (_: IOException) {
            // 监听口关闭后再次连接应立即拒绝
        }
    }
}
