package me.rerere.ai.provider.providers.hermes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Authenticator
import okhttp3.CertificatePinner
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

class HermesAttachmentSocketTest {

    @Test
    fun `inherits proxy tls timeouts and interceptors from base OkHttpClient`() {
        val customSelector = object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> = listOf(Proxy.NO_PROXY)
            override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
        }
        val customProxyAuth = Authenticator { _: Route?, _: Response -> null }
        val customDns = Dns { listOf(InetAddress.getLoopbackAddress()) }
        val customVerifier = HostnameVerifier { _, _ -> true }
        val customPinner = CertificatePinner.Builder().build()
        val tls = loadTestTlsMaterial()
        val baseClient = OkHttpClient.Builder()
            .proxySelector(customSelector)
            .proxyAuthenticator(customProxyAuth)
            .dns(customDns)
            .sslSocketFactory(tls.clientContext.socketFactory, tls.trustManager)
            .hostnameVerifier(customVerifier)
            .certificatePinner(customPinner)
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(11, TimeUnit.SECONDS)
            .writeTimeout(13, TimeUnit.SECONDS)
            .callTimeout(19, TimeUnit.SECONDS)
            .pingInterval(17, TimeUnit.SECONDS)
            .addInterceptor { chain -> chain.proceed(chain.request()) }
            .build()

        HermesAttachmentSocket(baseClient).use { wsFactory ->
            val upgrade = wsFactory.upgradeClient
            assertSame(customSelector, upgrade.proxySelector)
            assertSame(customProxyAuth, upgrade.proxyAuthenticator)
            assertSame(customDns, upgrade.dns)
            assertSame(baseClient.sslSocketFactory, upgrade.sslSocketFactory)
            assertSame(customVerifier, upgrade.hostnameVerifier)
            assertSame(baseClient.certificatePinner, upgrade.certificatePinner)
            assertEquals(7_000, upgrade.connectTimeoutMillis)
            assertEquals(11_000, upgrade.readTimeoutMillis)
            assertEquals(13_000, upgrade.writeTimeoutMillis)
            assertEquals(19_000, upgrade.callTimeoutMillis)
            assertEquals(17_000L, wsFactory.pingIntervalMillis)
            assertEquals(baseClient.interceptors, upgrade.interceptors)
            assertEquals(listOf(Protocol.HTTP_1_1), upgrade.protocols)
            assertFalse(upgrade.followRedirects)
            assertFalse(upgrade.followSslRedirects)
            assertSame(baseClient.connectionPool, upgrade.connectionPool)
            assertSame(baseClient.dispatcher, upgrade.dispatcher)
        }

        val ticket = HermesGateway.ticketClient(baseClient)
        assertSame(customSelector, ticket.proxySelector)
        assertSame(customProxyAuth, ticket.proxyAuthenticator)
        assertSame(baseClient.sslSocketFactory, ticket.sslSocketFactory)
        assertSame(customVerifier, ticket.hostnameVerifier)
        assertEquals(7_000, ticket.connectTimeoutMillis)
        assertEquals(11_000, ticket.readTimeoutMillis)
        assertEquals(13_000, ticket.writeTimeoutMillis)
        assertEquals(19_000, ticket.callTimeoutMillis)
        assertEquals(0, ticket.pingIntervalMillis)
        assertEquals(baseClient.interceptors, ticket.interceptors)

        val gatewayWs = HermesGateway.webSocketClient(baseClient)
        assertSame(customSelector, gatewayWs.proxySelector)
        assertSame(customProxyAuth, gatewayWs.proxyAuthenticator)
        assertSame(baseClient.sslSocketFactory, gatewayWs.sslSocketFactory)
        assertSame(customVerifier, gatewayWs.hostnameVerifier)
        assertEquals(7_000, gatewayWs.connectTimeoutMillis)
        assertEquals(0, gatewayWs.readTimeoutMillis)
        assertEquals(13_000, gatewayWs.writeTimeoutMillis)
        assertEquals(17_000, gatewayWs.pingIntervalMillis)

        val defaultPingClient = OkHttpClient.Builder().build()
        HermesAttachmentSocket(defaultPingClient).use { wsFactory ->
            assertEquals(HermesAttachmentSocket.DEFAULT_PING_INTERVAL_MS, wsFactory.pingIntervalMillis)
        }
        assertEquals(25_000, HermesGateway.webSocketClient(defaultPingClient).pingIntervalMillis)

        val sessionSocket = HermesSessionSocket("http://hermes.invalid:9119", "tok", baseClient)
        try {
            val sessionTicket = sessionSocket.ticketCallFactory as OkHttpClient
            val sessionWs = sessionSocket.webSocketFactory as HermesAttachmentSocket
            assertSame(customSelector, sessionTicket.proxySelector)
            assertSame(customSelector, sessionWs.upgradeClient.proxySelector)
            assertSame(baseClient.sslSocketFactory, sessionWs.upgradeClient.sslSocketFactory)
        } finally {
            sessionSocket.close()
        }
    }

    @Test
    fun `session socket routes ticket and WebSocket through App HTTP proxy with auth and headers`() = runBlocking {
        val expectedAuth = Credentials.basic("proxy-user", "proxy-pass")
        val observedRequestLines = CopyOnWriteArrayList<String>()
        val observedUserAgents = CopyOnWriteArrayList<String>()
        val observedWsProtocols = CopyOnWriteArrayList<String>()
        val authChallenges = AtomicInteger(0)

        ServerSocket(0, 16, InetAddress.getLoopbackAddress()).use { proxyServer ->
            val serverThread = thread(isDaemon = true, name = "test-http-proxy") {
                try {
                    while (!proxyServer.isClosed) {
                        val socket = proxyServer.accept()
                        thread(isDaemon = true) {
                            socket.use { s ->
                                val input = DataInputStream(BufferedInputStream(s.getInputStream()))
                                val out = s.getOutputStream()
                                val req = readHttpRequest(input) ?: return@use
                                observedRequestLines.add(req.requestLine)

                                if (req.headers["proxy-authorization"] != expectedAuth) {
                                    authChallenges.incrementAndGet()
                                    val resp = "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                                        "Proxy-Authenticate: Basic realm=\"hermes-proxy\"\r\n" +
                                        "Content-Length: 0\r\n" +
                                        "Connection: close\r\n\r\n"
                                    out.write(resp.toByteArray(Charsets.US_ASCII))
                                    out.flush()
                                    return@use
                                }

                                req.headers["user-agent"]?.let(observedUserAgents::add)
                                when {
                                    req.requestLine.startsWith("POST http://hermes.invalid:9119/api/auth/ws-ticket ") -> {
                                        val body = """{"ticket":"proxy-ticket-1"}"""
                                        val resp = "HTTP/1.1 200 OK\r\n" +
                                            "Content-Type: application/json\r\n" +
                                            "Content-Length: ${body.toByteArray().size}\r\n" +
                                            "Connection: close\r\n\r\n$body"
                                        out.write(resp.toByteArray(Charsets.UTF_8))
                                        out.flush()
                                    }

                                    req.requestLine.startsWith("GET http://hermes.invalid:9119/api/ws ") -> {
                                        req.headers["sec-websocket-protocol"]?.let(observedWsProtocols::add)
                                        writeWebSocketHandshake(out, req.headers.getValue("sec-websocket-key"), "hermes-gateway-v1")
                                        writeServerTextFrame(
                                            out,
                                            """{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":{"session_authority":true}}}""",
                                        )
                                        while (true) {
                                            val frame = readClientFrame(input) ?: break
                                            if (frame.opcode == 0x8) {
                                                writeServerCloseFrame(out, 1000)
                                                break
                                            }
                                            if (frame.opcode == 0x1) {
                                                val obj = Json.parseToJsonElement(frame.text) as JsonObject
                                                val id = (obj["id"] as? JsonPrimitive)?.longOrNull ?: continue
                                                when (obj.string("method")) {
                                                    "client.capabilities" -> writeServerTextFrame(
                                                        out,
                                                        """{"jsonrpc":"2.0","id":$id,"result":{"ok":true}}""",
                                                    )
                                                    "session.list" -> writeServerTextFrame(
                                                        out,
                                                        """{"jsonrpc":"2.0","id":$id,"result":{"sessions":[{"id":"s1","title":"Proxied"}]}}""",
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (_: IOException) {
                    // Server closed at end of test.
                }
            }

            val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyServer.localPort))
            val baseClient = OkHttpClient.Builder()
                .proxySelector(object : ProxySelector() {
                    override fun select(uri: URI): List<Proxy> = listOf(proxy)
                    override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
                })
                .proxyAuthenticator { _, response ->
                    if (response.request.header("Proxy-Authorization") != null) null
                    else response.request.newBuilder().header("Proxy-Authorization", expectedAuth).build()
                }
                .addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder().header("User-Agent", "RikkaHub-Test/1.0").build())
                }
                .build()

            val sessionSocket = HermesSessionSocket("http://hermes.invalid:9119", "tok", baseClient)
            try {
                val wire = withTimeout(5_000L) { sessionSocket.connect() }
                val result = withTimeout(5_000L) { wire.rpc("session.list", buildJsonObject {}) }
                val sessions = result["sessions"] as JsonArray
                assertEquals("s1", (sessions.single() as JsonObject).string("id"))

                assertTrue("Expected at least one 407 proxy auth challenge", authChallenges.get() >= 1)
                assertTrue(
                    "Ticket request must go through proxy",
                    observedRequestLines.any { it.startsWith("POST http://hermes.invalid:9119/api/auth/ws-ticket ") },
                )
                assertTrue(
                    "WebSocket upgrade must go through proxy",
                    observedRequestLines.any { it.startsWith("GET http://hermes.invalid:9119/api/ws ") },
                )
                assertTrue(
                    "Sec-WebSocket-Protocol must carry ticket through proxy",
                    observedWsProtocols.any { "hermes-gateway-ticket.proxy-ticket-1" in it },
                )
                assertTrue(
                    "Interceptor User-Agent must be inherited on ticket and WS",
                    observedUserAgents.count { it == "RikkaHub-Test/1.0" } >= 2,
                )
            } finally {
                sessionSocket.close()
                proxyServer.close()
                serverThread.join(1_000L)
            }
        }
    }

    @Test
    fun `attachment socket inherits custom TLS trust manager for wss`() = runBlocking {
        val tls = loadTestTlsMaterial()
        val serverSocket = tls.serverContext.serverSocketFactory.createServerSocket(
            0,
            16,
            InetAddress.getLoopbackAddress(),
        )
        val serverThread = thread(isDaemon = true, name = "test-wss-server") {
            try {
                while (!serverSocket.isClosed) {
                    val socket = serverSocket.accept()
                    thread(isDaemon = true) {
                        runCatching {
                            socket.use { s ->
                                val input = DataInputStream(BufferedInputStream(s.getInputStream()))
                                val out = s.getOutputStream()
                                val req = readHttpRequest(input) ?: return@use
                                writeWebSocketHandshake(out, req.headers.getValue("sec-websocket-key"), null)
                                val frame = readClientFrame(input) ?: return@use
                                if (frame.opcode == 0x1) {
                                    writeServerTextFrame(out, "echo:${frame.text}")
                                }
                                readClientFrame(input)
                            }
                        }
                    }
                }
            } catch (_: IOException) {
                // Server closed at end of test.
            }
        }

        val url = "wss://127.0.0.1:${serverSocket.localPort}/api/ws"
        try {
            // 1. Default trust store must reject the self-signed server cert.
            val rejected = CompletableDeferred<Throwable>()
            HermesAttachmentSocket(OkHttpClient()).use { untrustedFactory ->
                val ws = untrustedFactory.newWebSocket(
                    Request.Builder().url(url).build(),
                    object : WebSocketListener() {
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            rejected.complete(t)
                        }
                    },
                )
                val err = withTimeout(5_000L) { rejected.await() }
                assertTrue("Expected SSLException, got $err", err is SSLException)
                ws.cancel()
            }

            // 2. Client configured with custom CA trust manager must succeed over wss://.
            val trustedClient = OkHttpClient.Builder()
                .sslSocketFactory(tls.clientContext.socketFactory, tls.trustManager)
                .hostnameVerifier { _, _ -> true }
                .build()
            val opened = CompletableDeferred<Unit>()
            val echoed = CompletableDeferred<String>()
            HermesAttachmentSocket(trustedClient).use { trustedFactory ->
                val ws = trustedFactory.newWebSocket(
                    Request.Builder().url(url).build(),
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            opened.complete(Unit)
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            echoed.complete(text)
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            opened.completeExceptionally(t)
                            echoed.completeExceptionally(t)
                        }
                    },
                )
                withTimeout(5_000L) { opened.await() }
                assertTrue(ws.send("hello-tls"))
                assertEquals("echo:hello-tls", withTimeout(5_000L) { echoed.await() })
                ws.cancel()
            }
        } finally {
            serverSocket.close()
            serverThread.join(1_000L)
        }
    }

    @Test
    fun `attachment socket enforces handshake read timeout and clears read timeout after upgrade`() = runBlocking {
        // Part A: Handshake read timeout from baseClient must trigger SocketTimeoutException.
        ServerSocket(0, 16, InetAddress.getLoopbackAddress()).use { stalledServer ->
            val heldSockets = CopyOnWriteArrayList<Socket>()
            val acceptThread = thread(isDaemon = true) {
                try {
                    while (!stalledServer.isClosed) {
                        heldSockets.add(stalledServer.accept())
                    }
                } catch (_: IOException) {
                }
            }
            val shortTimeoutClient = OkHttpClient.Builder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(250, TimeUnit.MILLISECONDS)
                .build()
            val failure = CompletableDeferred<Throwable>()
            HermesAttachmentSocket(shortTimeoutClient).use { factory ->
                val ws = factory.newWebSocket(
                    Request.Builder().url("ws://127.0.0.1:${stalledServer.localPort}/api/ws").build(),
                    object : WebSocketListener() {
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            failure.complete(t)
                        }
                    },
                )
                val err = withTimeout(3_000L) { failure.await() }
                assertTrue("Expected SocketTimeoutException, got $err", err is SocketTimeoutException)
                ws.cancel()
            }
            heldSockets.forEach { runCatching { it.close() } }
            stalledServer.close()
            acceptThread.join(1_000L)
        }

        // Part B: After 101 upgrade, idle reads longer than baseClient.readTimeout must NOT time out.
        ServerSocket(0, 16, InetAddress.getLoopbackAddress()).use { slowPushServer ->
            val serverThread = thread(isDaemon = true) {
                runCatching {
                    slowPushServer.accept().use { s ->
                        val input = DataInputStream(BufferedInputStream(s.getInputStream()))
                        val out = s.getOutputStream()
                        val req = readHttpRequest(input) ?: return@use
                        writeWebSocketHandshake(out, req.headers.getValue("sec-websocket-key"), null)
                        Thread.sleep(600L)
                        writeServerTextFrame(out, "after-idle")
                        Thread.sleep(200L)
                    }
                }
            }
            val shortReadClient = OkHttpClient.Builder()
                .readTimeout(200, TimeUnit.MILLISECONDS)
                .build()
            val received = CompletableDeferred<String>()
            HermesAttachmentSocket(shortReadClient).use { factory ->
                val ws = factory.newWebSocket(
                    Request.Builder().url("ws://127.0.0.1:${slowPushServer.localPort}/api/ws").build(),
                    object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            received.complete(text)
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            received.completeExceptionally(t)
                        }
                    },
                )
                assertEquals("after-idle", withTimeout(3_000L) { received.await() })
                ws.cancel()
            }
            slowPushServer.close()
            serverThread.join(1_000L)
        }
    }

    @Test
    fun `attachment socket sends heartbeat pings and fails on ping timeout`() = runBlocking {
        // Part A: Server answers pings -> connection stays healthy across multiple intervals.
        val pingsReceived = AtomicInteger(0)
        ServerSocket(0, 16, InetAddress.getLoopbackAddress()).use { server ->
            val serverThread = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { s ->
                        val input = DataInputStream(BufferedInputStream(s.getInputStream()))
                        val out = s.getOutputStream()
                        val req = readHttpRequest(input) ?: return@use
                        writeWebSocketHandshake(out, req.headers.getValue("sec-websocket-key"), null)
                        while (true) {
                            val frame = readClientFrame(input) ?: break
                            when (frame.opcode) {
                                0x9 -> {
                                    pingsReceived.incrementAndGet()
                                    writeServerControlFrame(out, 0xA, frame.payload)
                                }
                                0x1 -> writeServerTextFrame(out, "alive:${frame.text}")
                                0x8 -> {
                                    writeServerCloseFrame(out, 1000)
                                    break
                                }
                            }
                        }
                    }
                }
            }

            val heartbeatClient = OkHttpClient.Builder()
                .pingInterval(120, TimeUnit.MILLISECONDS)
                .build()
            val opened = CompletableDeferred<Unit>()
            val echoed = CompletableDeferred<String>()
            HermesAttachmentSocket(heartbeatClient, pingTimeoutMillis = 250L).use { factory ->
                val ws = factory.newWebSocket(
                    Request.Builder().url("ws://127.0.0.1:${server.localPort}/api/ws").build(),
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            opened.complete(Unit)
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            echoed.complete(text)
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            opened.completeExceptionally(t)
                            echoed.completeExceptionally(t)
                        }
                    },
                )
                withTimeout(3_000L) { opened.await() }
                delay(450L)
                assertTrue("Expected >= 2 heartbeat pings, got ${pingsReceived.get()}", pingsReceived.get() >= 2)
                assertTrue(ws.send("still-open"))
                assertEquals("alive:still-open", withTimeout(3_000L) { echoed.await() })
                ws.cancel()
            }
            server.close()
            serverThread.join(1_000L)
        }

        // Part B: Server ignores pings -> connection fails with SocketTimeoutException.
        ServerSocket(0, 16, InetAddress.getLoopbackAddress()).use { silentServer ->
            val serverThread = thread(isDaemon = true) {
                runCatching {
                    silentServer.accept().use { s ->
                        val input = DataInputStream(BufferedInputStream(s.getInputStream()))
                        val out = s.getOutputStream()
                        val req = readHttpRequest(input) ?: return@use
                        writeWebSocketHandshake(out, req.headers.getValue("sec-websocket-key"), null)
                        // Drain frames without replying PONG.
                        while (readClientFrame(input) != null) {
                            // intentionally ignore pings
                        }
                    }
                }
            }

            val heartbeatClient = OkHttpClient.Builder()
                .pingInterval(100, TimeUnit.MILLISECONDS)
                .build()
            val failure = CompletableDeferred<Throwable>()
            HermesAttachmentSocket(heartbeatClient, pingTimeoutMillis = 200L).use { factory ->
                val ws = factory.newWebSocket(
                    Request.Builder().url("ws://127.0.0.1:${silentServer.localPort}/api/ws").build(),
                    object : WebSocketListener() {
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            failure.complete(t)
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            failure.complete(IOException("closed $code $reason"))
                        }
                    },
                )
                val err = withTimeout(3_000L) { failure.await() }
                assertTrue(
                    "Expected IOException with Ping timeout, got $err",
                    err is IOException && err.message?.contains("Ping timeout", ignoreCase = true) == true,
                )
                ws.cancel()
            }
            silentServer.close()
            serverThread.join(1_000L)
        }
    }

    @Test
    fun `attachment socket supports frames larger than OkHttp 16 MiB send queue`() = runBlocking {
        val payloadBytes = 18 * 1024 * 1024 // 18 MiB > OkHttp RealWebSocket's 16 MiB MAX_QUEUE_SIZE
        val hugePayload = "A".repeat(payloadBytes)
        val expectedSha = MessageDigest.getInstance("SHA-256")
            .digest(hugePayload.toByteArray(Charsets.UTF_8))
            .toByteString()
            .hex()

        ServerSocket(0, 16, InetAddress.getLoopbackAddress()).use { server ->
            val serverThread = thread(isDaemon = true, name = "test-large-frame-server") {
                runCatching {
                    server.accept().use { s ->
                        val input = DataInputStream(BufferedInputStream(s.getInputStream(), 64 * 1024))
                        val out = s.getOutputStream()
                        val req = readHttpRequest(input) ?: return@use
                        writeWebSocketHandshake(out, req.headers.getValue("sec-websocket-key"), null)
                        val digest = MessageDigest.getInstance("SHA-256")
                        var total = 0L
                        while (true) {
                            val header = readClientFrameHeader(input) ?: break
                            if (header.opcode == 0x8) break
                            if (header.opcode == 0x9) {
                                val pingBody = readMaskedBytes(input, header.length, header.mask)
                                writeServerControlFrame(out, 0xA, pingBody)
                                continue
                            }
                            if (header.opcode == 0x1 || header.opcode == 0x0) {
                                total += streamUnmaskedToDigest(input, header.length, header.mask, digest)
                                if (header.fin) {
                                    val sha = digest.digest().toByteString().hex()
                                    writeServerTextFrame(out, "$total:$sha")
                                    break
                                }
                            }
                        }
                    }
                }
            }

            val opened = CompletableDeferred<Unit>()
            val ack = CompletableDeferred<String>()
            HermesAttachmentSocket(OkHttpClient()).use { factory ->
                val ws = factory.newWebSocket(
                    Request.Builder().url("ws://127.0.0.1:${server.localPort}/api/ws").build(),
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            opened.complete(Unit)
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            ack.complete(text)
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            opened.completeExceptionally(t)
                            ack.completeExceptionally(t)
                        }
                    },
                )
                withTimeout(5_000L) { opened.await() }
                assertTrue("send() must accept >16 MiB frame", ws.send(hugePayload))
                assertEquals("$payloadBytes:$expectedSha", withTimeout(15_000L) { ack.await() })
                ws.cancel()
            }
            server.close()
            serverThread.join(1_000L)
        }
    }

    @Test
    fun `reverse requests and reconnect resume work over OkHttp-backed shared socket`() = runBlocking {
        val wsConnections = AtomicInteger(0)
        val resumeCount = AtomicInteger(0)
        val reverseReplyReceived = CompletableDeferred<JsonObject>()
        val firstWsSocket = CompletableDeferred<Socket>()

        ServerSocket(0, 16, InetAddress.getLoopbackAddress()).use { server ->
            val serverThread = thread(isDaemon = true, name = "test-hermes-e2e") {
                try {
                    while (!server.isClosed) {
                        val socket = server.accept()
                        thread(isDaemon = true) {
                            runCatching {
                                socket.use { s ->
                                    val input = DataInputStream(BufferedInputStream(s.getInputStream()))
                                    val out = s.getOutputStream()
                                    val req = readHttpRequest(input) ?: return@use
                                    if (req.requestLine.startsWith("POST /api/auth/ws-ticket ")) {
                                        val body = """{"ticket":"t-${wsConnections.get() + 1}"}"""
                                        val resp = "HTTP/1.1 200 OK\r\n" +
                                            "Content-Type: application/json\r\n" +
                                            "Content-Length: ${body.toByteArray().size}\r\n" +
                                            "Connection: close\r\n\r\n$body"
                                        out.write(resp.toByteArray(Charsets.UTF_8))
                                        out.flush()
                                        return@use
                                    }

                                    val connNum = wsConnections.incrementAndGet()
                                    if (connNum == 1) firstWsSocket.complete(s)
                                    writeWebSocketHandshake(out, req.headers.getValue("sec-websocket-key"), "hermes-gateway-v1")
                                    writeServerTextFrame(
                                        out,
                                        """{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":{"session_authority":true,"replay_epoch":"ep-1"}}}""",
                                    )
                                    while (true) {
                                        val frame = readClientFrame(input) ?: break
                                        when (frame.opcode) {
                                            0x9 -> writeServerControlFrame(out, 0xA, frame.payload)
                                            0x8 -> {
                                                writeServerCloseFrame(out, 1000)
                                                break
                                            }
                                            0x1 -> {
                                                val obj = Json.parseToJsonElement(frame.text) as JsonObject
                                                val method = obj.string("method")
                                                if (method == null && obj["id"] == JsonPrimitive("rev-1")) {
                                                    reverseReplyReceived.complete(obj)
                                                    writeServerTextFrame(
                                                        out,
                                                        """{"jsonrpc":"2.0","method":"event","params":{"type":"request.cancel","session_id":"rt-1","payload":{"id":"rev-1","reason":"resolved"}}}""",
                                                    )
                                                    continue
                                                }
                                                val id = (obj["id"] as? JsonPrimitive)?.longOrNull ?: continue
                                                when (method) {
                                                    "client.capabilities" -> writeServerTextFrame(
                                                        out,
                                                        """{"jsonrpc":"2.0","id":$id,"result":{"ok":true}}""",
                                                    )
                                                    "session.resume" -> {
                                                        resumeCount.incrementAndGet()
                                                        writeServerTextFrame(
                                                            out,
                                                            """{"jsonrpc":"2.0","id":$id,"result":{"session_id":"rt-1","stored_session_id":"stored-1","running":false,"messages":[],"last_sequence":1,"replay_epoch":"ep-1"}}""",
                                                        )
                                                    }
                                                    "session.events.since" -> writeServerTextFrame(
                                                        out,
                                                        """{"jsonrpc":"2.0","id":$id,"result":{"events":[],"latest_seq":1,"truncated":false,"count":0,"epoch":"ep-1","open_requests":[]}}""",
                                                    )
                                                    "approval.pending" -> {
                                                        writeServerTextFrame(
                                                            out,
                                                            """{"jsonrpc":"2.0","id":$id,"result":{"approvals":[]}}""",
                                                        )
                                                        if (connNum == 1) {
                                                            writeServerTextFrame(
                                                                out,
                                                                """{"jsonrpc":"2.0","id":"rev-1","method":"approval","params":{"session_id":"rt-1","command":"ls -la"}}""",
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (_: IOException) {
                }
            }

            val base = "http://127.0.0.1:${server.localPort}"
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build()
            val sharedSocket = HermesSessionSocket(base, "tok", client)
            val conversationId = "e2e-${UUID.randomUUID()}"
            val gateway = HermesGateway(
                baseUrl = base,
                token = "tok",
                conversationId = conversationId,
                initialStoredId = "stored-1",
                ticketCallFactory = HermesGateway.ticketClient(client),
                webSocketFactory = sharedSocket.webSocketFactory,
                sharedSocket = sharedSocket,
                retryBaseDelayMs = 50L,
                saveSessionId = {},
            )
            try {
                gateway.ensureConnected()
                val ask = withTimeout(5_000L) {
                    while (HermesGateway.pending.value.values.none { it.conversationId == conversationId }) {
                        delay(10L)
                    }
                    HermesGateway.pending.value.values.single { it.conversationId == conversationId }
                }
                val answerDeferred = async {
                    ask.answer(buildJsonObject { put("choice", "once") })
                }
                val reply = withTimeout(5_000L) { reverseReplyReceived.await() }
                assertEquals("once", (reply["result"] as JsonObject).string("choice"))
                assertEquals(HermesAnswerResult.Confirmed, withTimeout(5_000L) { answerDeferred.await() })

                // Force drop the underlying TCP socket and verify reconnect + resume succeeds.
                withTimeout(5_000L) { firstWsSocket.await() }.close()
                withTimeout(5_000L) {
                    while (resumeCount.get() < 2) {
                        delay(20L)
                        runCatching { gateway.ensureConnected() }
                    }
                }
                assertTrue("Expected reconnect to open a second WebSocket", wsConnections.get() >= 2)
                assertTrue("Expected session.resume to run again after reconnect", resumeCount.get() >= 2)
            } finally {
                gateway.close()
                sharedSocket.close()
                server.close()
                serverThread.join(1_000L)
            }
        }
    }

    // ---- Minimal RFC 6455 / HTTP test server helpers ----

    private data class ParsedHttpRequest(
        val requestLine: String,
        val headers: Map<String, String>,
    )

    private fun readHttpRequest(input: DataInputStream): ParsedHttpRequest? {
        val headerBuf = ByteArrayOutputStream()
        var matched = 0
        while (true) {
            val b = input.read()
            if (b == -1) return null
            headerBuf.write(b)
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        val lines = headerBuf.toString(Charsets.ISO_8859_1.name()).split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val headers = linkedMapOf<String, String>()
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength > 0) {
            val body = ByteArray(contentLength)
            input.readFully(body)
        }
        return ParsedHttpRequest(lines.first(), headers)
    }

    private fun writeWebSocketHandshake(out: OutputStream, key: String, protocol: String?) {
        val accept = (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encodeUtf8().sha1().base64()
        val sb = StringBuilder()
            .append("HTTP/1.1 101 Switching Protocols\r\n")
            .append("Upgrade: websocket\r\n")
            .append("Connection: Upgrade\r\n")
            .append("Sec-WebSocket-Accept: ").append(accept).append("\r\n")
        if (protocol != null) {
            sb.append("Sec-WebSocket-Protocol: ").append(protocol).append("\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private data class WsFrame(val opcode: Int, val payload: ByteArray) {
        val text: String get() = payload.toString(Charsets.UTF_8)
    }

    private data class WsFrameHeader(val fin: Boolean, val opcode: Int, val length: Long, val mask: ByteArray)

    private fun readClientFrameHeader(input: DataInputStream): WsFrameHeader? {
        val b0 = input.read()
        if (b0 == -1) return null
        val b1 = input.read()
        if (b1 == -1) return null
        val fin = (b0 and 0x80) != 0
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var length = (b1 and 0x7F).toLong()
        if (length == 126L) {
            length = input.readUnsignedShort().toLong()
        } else if (length == 127L) {
            length = input.readLong()
        }
        val mask = ByteArray(4)
        if (masked) input.readFully(mask)
        return WsFrameHeader(fin, opcode, length, mask)
    }

    private fun readClientFrame(input: DataInputStream): WsFrame? {
        val header = readClientFrameHeader(input) ?: return null
        val payload = readMaskedBytes(input, header.length, header.mask)
        return WsFrame(header.opcode, payload)
    }

    private fun readMaskedBytes(input: DataInputStream, length: Long, mask: ByteArray): ByteArray {
        val bytes = ByteArray(length.toInt())
        input.readFully(bytes)
        for (i in bytes.indices) {
            bytes[i] = (bytes[i].toInt() xor mask[i % 4].toInt()).toByte()
        }
        return bytes
    }

    private fun streamUnmaskedToDigest(
        input: DataInputStream,
        length: Long,
        mask: ByteArray,
        digest: MessageDigest,
    ): Long {
        val buf = ByteArray(64 * 1024)
        var remaining = length
        var offset = 0L
        while (remaining > 0L) {
            val chunk = minOf(buf.size.toLong(), remaining).toInt()
            input.readFully(buf, 0, chunk)
            for (i in 0 until chunk) {
                val maskIdx = ((offset + i) and 3L).toInt()
                buf[i] = (buf[i].toInt() xor mask[maskIdx].toInt()).toByte()
            }
            digest.update(buf, 0, chunk)
            offset += chunk
            remaining -= chunk
        }
        return offset
    }

    private fun writeServerTextFrame(out: OutputStream, text: String) {
        writeServerFrame(out, 0x1, text.toByteArray(Charsets.UTF_8))
    }

    private fun writeServerControlFrame(out: OutputStream, opcode: Int, payload: ByteArray) {
        writeServerFrame(out, opcode, payload)
    }

    private fun writeServerCloseFrame(out: OutputStream, code: Int) {
        val payload = byteArrayOf(((code ushr 8) and 0xFF).toByte(), (code and 0xFF).toByte())
        writeServerFrame(out, 0x8, payload)
    }

    @Synchronized
    private fun writeServerFrame(out: OutputStream, opcode: Int, payload: ByteArray) {
        val header = ByteArrayOutputStream()
        header.write(0x80 or (opcode and 0x0F))
        when {
            payload.size <= 125 -> header.write(payload.size)
            payload.size <= 65535 -> {
                header.write(126)
                header.write((payload.size ushr 8) and 0xFF)
                header.write(payload.size and 0xFF)
            }
            else -> {
                header.write(127)
                val len = payload.size.toLong()
                for (shift in 56 downTo 0 step 8) {
                    header.write(((len ushr shift) and 0xFF).toInt())
                }
            }
        }
        out.write(header.toByteArray())
        out.write(payload)
        out.flush()
    }

    private data class TlsMaterial(
        val serverContext: SSLContext,
        val clientContext: SSLContext,
        val trustManager: X509TrustManager,
    )

    private fun loadTestTlsMaterial(): TlsMaterial {
        val password = "changeit".toCharArray()
        val keystore = KeyStore.getInstance("PKCS12").apply {
            load(ByteArrayInputStream(Base64.getDecoder().decode(TEST_LOCALHOST_PKCS12_BASE64)), password)
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keystore, password)
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(keystore)
        }
        val trustManager = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        val serverContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, null)
        }
        val clientContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), null)
        }
        return TlsMaterial(serverContext, clientContext, trustManager)
    }

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }

    companion object {
        // Test-only self-signed localhost/127.0.0.1 PKCS12 keystore (password: "changeit").
        private const val TEST_LOCALHOST_PKCS12_BASE64 =
            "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"
    }
}
