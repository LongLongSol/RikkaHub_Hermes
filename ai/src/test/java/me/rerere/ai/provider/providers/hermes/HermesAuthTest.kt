package me.rerere.ai.provider.providers.hermes

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator
import kotlin.concurrent.thread

class HermesAuthTest {

    private class InMemoryStorage : HermesKeyValueStorage {
        val map = ConcurrentHashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    private fun testStore(): Triple<HermesCredentialStore, InMemoryStorage, AesGcmSecretKeyCipher> {
        val keyGen = KeyGenerator.getInstance("AES").apply { init(256) }
        val key = keyGen.generateKey()
        val storage = InMemoryStorage()
        val cipher = AesGcmSecretKeyCipher({ key })
        val store = HermesCredentialStore(storage, cipher)
        return Triple(store, storage, cipher)
    }

    private fun fakeClient(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain -> handler(chain.request()) }
            .build()

    private fun jsonResponse(
        request: Request,
        code: Int,
        body: String,
        headers: List<Pair<String, String>> = emptyList(),
    ): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(body.toResponseBody("application/json".toMediaType()))
            .apply { headers.forEach { (k, v) -> addHeader(k, v) } }
            .build()

    private fun fakeBasicToken(payloadJson: String): String {
        val raw = payloadJson.toByteArray() + ByteArray(32) { 0x5A }
        return Base64.getUrlEncoder().encodeToString(raw)
    }

    @Test
    fun `credential store encrypts password with AES-GCM, masks secrets in toString, and drops corrupt or legacy entries`() {
        val (store, storage, cipher) = testStore()
        val cred = HermesAuthCredential(
            username = "long",
            password = "super-secret-password-12345",
        )
        store.save("prov-1", cred, baseUrl = "https://hermes.ants.ink", sessionToken = "mem-only-token")

        val storedCiphertext = storage.map.values.single()
        assertFalse(storedCiphertext.contains("super-secret-password"))
        assertFalse(storedCiphertext.contains("mem-only-token"))
        assertFalse(cred.toString().contains("super-secret-password"))
        assertEquals(cred, store.load("prov-1"))
        assertEquals(
            "mem-only-token",
            store.getCachedSessionToken("prov-1", "https://hermes.ants.ink", "long"),
        )

        // Tamper with ciphertext -> load must return null and remove corrupt record
        val key = storage.map.keys.single()
        val bytes = Base64.getDecoder().decode(storedCiphertext)
        bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 0xFF).toByte()
        storage.map[key] = Base64.getEncoder().encodeToString(bytes)
        assertNull(store.load("prov-1"))
        assertTrue(storage.map.isEmpty())

        // Legacy Keycloak/refresh-token encrypted entry (missing username/password) -> cleanly discarded
        val legacyJson = """{"accessToken":"old-at","refreshToken":"old-rt","authMethod":"NATIVE_BROKER","userId":"long"}"""
        val legacyEncoded = Base64.getEncoder().encodeToString(cipher.encrypt(legacyJson.toByteArray(Charsets.UTF_8)))
        storage.putString("cred:prov-legacy", legacyEncoded)
        assertNull(store.load("prov-legacy"))
        assertNull(storage.getString("cred:prov-legacy"))
    }

    @Test
    fun `loginWithPassword accepts JSON token fields and sends basic provider payload`() = runBlocking {
        val client = fakeClient { req ->
            assertEquals("/auth/password-login", req.url.encodedPath)
            assertEquals("POST", req.method)
            val buf = okio.Buffer()
            req.body!!.writeTo(buf)
            val body = Json.parseToJsonElement(buf.readUtf8()) as JsonObject
            assertEquals("basic", body.string("provider"))
            assertEquals("long", body.string("username"))
            assertEquals("my-secret", body.string("password"))
            jsonResponse(req, 200, """{"access_token":"session-json-123456","user_id":"long"}""")
        }

        val result = HermesAuthClient.loginWithPassword(
            baseUrl = "https://hermes.ants.ink/",
            username = " long ",
            password = "my-secret",
            client = client,
        )
        assertEquals("session-json-123456", result.sessionToken)
        assertEquals("long", result.username)
        assertFalse(result.toString().contains("session-json-123456"))

        // Also supports session_token / token JSON fields
        val altClient = fakeClient { req ->
            jsonResponse(req, 200, """{"session_token":"alt-session-tok"}""")
        }
        val altResult = HermesAuthClient.loginWithPassword(
            baseUrl = "https://hermes.ants.ink",
            username = "alice",
            password = "pw",
            client = altClient,
        )
        assertEquals("alt-session-tok", altResult.sessionToken)
        assertEquals("alice", altResult.username)
    }

    @Test
    fun `loginWithPassword extracts session token from Set-Cookie hermes_session_at`() = runBlocking {
        val basicAt = fakeBasicToken("""{"sub":"long","kind":"access","exp":1800012345}""")
        val client = fakeClient { req ->
            assertEquals("/auth/password-login", req.url.encodedPath)
            jsonResponse(
                req,
                200,
                """{"ok":true,"next":"/"}""",
                headers = listOf(
                    "Set-Cookie" to "__Secure-hermes_session_at=$basicAt; HttpOnly; Path=/",
                    "Set-Cookie" to "__Secure-hermes_session_provider=basic; HttpOnly; Path=/",
                ),
            )
        }

        val result = HermesAuthClient.loginWithPassword(
            baseUrl = "http://127.0.0.1:9119",
            username = "long",
            password = "secret",
            client = client,
        )
        assertEquals(basicAt, result.sessionToken)
        assertEquals("long", result.username)
    }

    @Test
    fun `loginWithPassword maps HTTP 401 and 403 to HermesAuthException and network errors to IOException`() = runBlocking {
        val unauthorizedClient = fakeClient { req ->
            jsonResponse(req, 401, """{"detail":"Invalid credentials"}""")
        }
        val err401 = runCatching {
            HermesAuthClient.loginWithPassword("https://hermes.ants.ink", "long", "wrong", unauthorizedClient)
        }.exceptionOrNull()
        assertTrue(err401 is HermesAuthException)
        assertTrue(err401?.message.orEmpty().contains("用户名或密码错误"))

        val forbiddenClient = fakeClient { req ->
            jsonResponse(req, 403, """{"detail":"password login disabled"}""")
        }
        val err403 = runCatching {
            HermesAuthClient.loginWithPassword("https://hermes.ants.ink", "long", "pw", forbiddenClient)
        }.exceptionOrNull()
        assertTrue(err403 is HermesAuthException)

        val timeoutClient = fakeClient { throw java.net.SocketTimeoutException("connect timed out") }
        val timeoutErr = runCatching {
            HermesAuthClient.loginWithPassword("https://hermes.ants.ink", "long", "pw", timeoutClient)
        }.exceptionOrNull()
        assertTrue(timeoutErr is IOException)
        assertTrue(timeoutErr?.message.orEmpty().contains("超时"))

        val invalidUrlErr = runCatching {
            HermesAuthClient.loginWithPassword("not-a-url", "long", "pw", timeoutClient)
        }.exceptionOrNull()
        assertTrue(invalidUrlErr is IOException)
    }

    @Test
    fun `cold start auto-login uses encrypted saved credentials without persisting session token`() = runBlocking {
        val (storeBeforeRestart, backingStorage, cipher) = testStore()
        val provider = ProviderSetting.Hermes(baseUrl = "https://hermes.ants.ink", apiKey = "")
        storeBeforeRestart.save(
            providerId = provider.id.toString(),
            credential = HermesAuthCredential(username = "long", password = "my-password"),
            baseUrl = provider.baseUrl,
            sessionToken = "old-in-memory-token",
        )

        // Simulate cold process restart: new store reading same encrypted storage has empty in-memory token cache
        val storeAfterRestart = HermesCredentialStore(backingStorage, cipher)
        val recovered = storeAfterRestart.load(provider.id.toString())
        assertNotNull(recovered)
        assertEquals("long", recovered?.username)
        assertEquals("my-password", recovered?.password)
        assertNull(storeAfterRestart.getCachedSessionToken(provider.id.toString(), provider.baseUrl, "long"))

        val loginCalls = AtomicInteger(0)
        val ticketCalls = AtomicInteger(0)
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/auth/password-login" -> {
                    loginCalls.incrementAndGet()
                    val buf = okio.Buffer()
                    req.body!!.writeTo(buf)
                    val body = Json.parseToJsonElement(buf.readUtf8()) as JsonObject
                    assertEquals("long", body.string("username"))
                    assertEquals("my-password", body.string("password"))
                    jsonResponse(req, 200, """{"access_token":"fresh-after-restart"}""")
                }

                "/api/auth/ws-ticket" -> {
                    ticketCalls.incrementAndGet()
                    assertEquals("Bearer fresh-after-restart", req.header("Authorization"))
                    jsonResponse(req, 200, """{"ticket":"ticket-cold-start"}""")
                }

                else -> error("Unexpected path: ${req.url}")
            }
        }

        val versionBefore = HermesCredentialStore.version.value
        val wsReq1 = socketRequest(
            base = provider.baseUrl,
            token = "",
            calls = client,
            timeoutMs = 5_000L,
            tokenResolver = { rejected ->
                HermesAuthClient.resolveSessionToken(storeAfterRestart, provider, client, rejected)
            },
        )
        assertEquals(1, loginCalls.get())
        assertEquals(1, ticketCalls.get())
        assertEquals("hermes-gateway-v1, hermes-gateway-ticket.ticket-cold-start", wsReq1.header("Sec-WebSocket-Protocol"))
        // Silent auto-login must NOT bump UI version or re-trigger session teardown
        assertEquals(versionBefore, HermesCredentialStore.version.value)

        // Second connection reuses the in-memory session token without logging in again
        val wsReq2 = socketRequest(
            base = provider.baseUrl,
            token = "",
            calls = client,
            timeoutMs = 5_000L,
            tokenResolver = { rejected ->
                HermesAuthClient.resolveSessionToken(storeAfterRestart, provider, client, rejected)
            },
        )
        assertEquals(1, loginCalls.get())
        assertEquals(2, ticketCalls.get())
        assertEquals("hermes-gateway-v1, hermes-gateway-ticket.ticket-cold-start", wsReq2.header("Sec-WebSocket-Protocol"))
    }

    @Test
    fun `socketRequest silently re-logins once with stored credentials when session token is dropped with 401`() = runBlocking {
        val (store, _, _) = testStore()
        val provider = ProviderSetting.Hermes(baseUrl = "https://hermes.ants.ink", apiKey = "")
        store.save(
            providerId = provider.id.toString(),
            credential = HermesAuthCredential(username = "long", password = "my-password"),
            baseUrl = provider.baseUrl,
            sessionToken = "stale-session-token",
        )

        val ticketCalls = AtomicInteger(0)
        val loginCalls = AtomicInteger(0)
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/api/auth/ws-ticket" -> {
                    val attempt = ticketCalls.incrementAndGet()
                    when (req.header("Authorization")) {
                        "Bearer stale-session-token" -> jsonResponse(req, 401, """{"error":"session_expired"}""")
                        "Bearer relogged-session-token" -> jsonResponse(req, 200, """{"ticket":"ticket-ok-$attempt"}""")
                        else -> jsonResponse(req, 401, """{"error":"unexpected"}""")
                    }
                }

                "/auth/password-login" -> {
                    loginCalls.incrementAndGet()
                    jsonResponse(req, 200, """{"access_token":"relogged-session-token","user_id":"long"}""")
                }

                else -> error("Unexpected path: ${req.url}")
            }
        }

        val wsReq = socketRequest(
            base = provider.baseUrl,
            token = "",
            calls = client,
            timeoutMs = 5_000L,
            tokenResolver = { rejected ->
                HermesAuthClient.resolveSessionToken(store, provider, client, rejected)
            },
        )

        assertEquals(2, ticketCalls.get())
        assertEquals(1, loginCalls.get())
        assertEquals("hermes-gateway-v1, hermes-gateway-ticket.ticket-ok-2", wsReq.header("Sec-WebSocket-Protocol"))
        assertEquals(
            "relogged-session-token",
            store.getCachedSessionToken(provider.id.toString(), provider.baseUrl, "long"),
        )
    }

    @Test
    fun `changing baseUrl does not reuse cached session token from old server`() = runBlocking {
        val (store, _, _) = testStore()
        val providerA = ProviderSetting.Hermes(baseUrl = "https://server-a.example/hermes", apiKey = "")
        store.save(
            providerId = providerA.id.toString(),
            credential = HermesAuthCredential(username = "long", password = "pw"),
            baseUrl = providerA.baseUrl,
            sessionToken = "token-from-server-a",
        )

        val providerB = providerA.copy(baseUrl = "https://server-b.example/hermes")
        val client = fakeClient { req ->
            assertEquals("server-b.example", req.url.host)
            assertEquals("/hermes/auth/password-login", req.url.encodedPath)
            jsonResponse(req, 200, """{"access_token":"token-from-server-b"}""")
        }

        val token = HermesAuthClient.resolveSessionToken(store, providerB, client)
        assertEquals("token-from-server-b", token)
    }

    @Test
    fun `watcher stops immediately on HermesAuthException instead of retrying wrong password`() = runBlocking {
        val (store, _, _) = testStore()
        val provider = ProviderSetting.Hermes(baseUrl = "https://hermes.ants.ink", apiKey = "")
        store.save(
            providerId = provider.id.toString(),
            credential = HermesAuthCredential(username = "long", password = "outdated-password"),
            baseUrl = provider.baseUrl,
            sessionToken = "expired-tok",
        )

        val loginAttempts = AtomicInteger(0)
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/api/auth/ws-ticket" -> jsonResponse(req, 401, """{"error":"unauthorized"}""")
                "/auth/password-login" -> {
                    loginAttempts.incrementAndGet()
                    jsonResponse(req, 401, """{"detail":"bad password"}""")
                }
                else -> error("Unexpected path: ${req.url}")
            }
        }

        val gateway = HermesGateway(
            baseUrl = provider.baseUrl,
            token = "",
            conversationId = UUID.randomUUID().toString(),
            initialStoredId = null,
            ticketCallFactory = client,
            webSocketFactory = WebSocket.Factory { _, _ -> error("Should not open WS") },
            retryBaseDelayMs = 10L,
            tokenResolver = { rejected ->
                HermesAuthClient.resolveSessionToken(store, provider, client, rejected)
            },
            saveSessionId = {},
        )
        try {
            val err = runCatching { gateway.watchConnection() }.exceptionOrNull()
            assertTrue("Expected HermesAuthException, got $err", err is HermesAuthException)
            assertEquals(1, loginAttempts.get())
            assertEquals(HermesConnectionState.DISCONNECTED, gateway.connectionState.value)
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `verifyWsConnection mints ws-ticket and completes gateway ready handshake end to end`() = runBlocking {
        val observedTicketAuth = AtomicReference<String?>()
        val observedWsProtocol = AtomicReference<String?>()
        val server = ServerSocket(0)
        val serverThread = thread(isDaemon = true) {
            repeat(2) {
                val clientSocket = runCatching { server.accept() }.getOrNull() ?: return@repeat
                clientSocket.use { sock ->
                    val input = BufferedInputStream(sock.getInputStream())
                    val requestText = readHttpHeaders(input)
                    val lines = requestText.split("\r\n")
                    val requestLine = lines.firstOrNull().orEmpty()
                    val headers = lines.drop(1)
                        .mapNotNull { line ->
                            val idx = line.indexOf(':')
                            if (idx <= 0) null else line.substring(0, idx).trim().lowercase() to line.substring(idx + 1).trim()
                        }
                        .toMap()
                    val out = sock.getOutputStream()
                    when {
                        requestLine.startsWith("POST /api/auth/ws-ticket ") -> {
                            observedTicketAuth.set(headers["authorization"])
                            val body = """{"ticket":"tkt-e2e-1"}""".toByteArray(Charsets.UTF_8)
                            out.write(
                                (
                                    "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: application/json\r\n" +
                                        "Content-Length: ${body.size}\r\n" +
                                        "Connection: close\r\n\r\n"
                                    ).toByteArray(Charsets.US_ASCII),
                            )
                            out.write(body)
                            out.flush()
                        }

                        requestLine.startsWith("GET /api/ws ") -> {
                            observedWsProtocol.set(headers["sec-websocket-protocol"])
                            val wsKey = headers["sec-websocket-key"].orEmpty()
                            val accept = Base64.getEncoder().encodeToString(
                                MessageDigest.getInstance("SHA-1")
                                    .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII)),
                            )
                            out.write(
                                (
                                    "HTTP/1.1 101 Switching Protocols\r\n" +
                                        "Upgrade: websocket\r\n" +
                                        "Connection: Upgrade\r\n" +
                                        "Sec-WebSocket-Accept: $accept\r\n" +
                                        "Sec-WebSocket-Protocol: hermes-gateway-v1\r\n\r\n"
                                    ).toByteArray(Charsets.US_ASCII),
                            )
                            val readyPayload = """{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":{}}}"""
                                .toByteArray(Charsets.UTF_8)
                            out.write(encodeUnmaskedTextFrame(readyPayload))
                            out.flush()
                            // Drain client capabilities / close frame briefly until peer closes
                            runCatching {
                                sock.soTimeout = 1_500
                                val buf = ByteArray(1024)
                                while (input.read(buf) > 0) {
                                    // drain
                                }
                            }
                        }
                    }
                }
            }
        }
        try {
            HermesAuthClient.verifyWsConnection(
                baseUrl = "http://127.0.0.1:${server.localPort}",
                sessionToken = "sess-tok-ws-ok",
                client = OkHttpClient(),
            )
            assertEquals("Bearer sess-tok-ws-ok", observedTicketAuth.get())
            assertEquals("hermes-gateway-v1, hermes-gateway-ticket.tkt-e2e-1", observedWsProtocol.get())
        } finally {
            runCatching { server.close() }
            serverThread.join(2_000L)
        }
    }

    @Test
    fun `default Hermes provider baseUrl points to public ai ants ink endpoint`() {
        assertEquals("https://hermes.ants.ink", ProviderSetting.Hermes().baseUrl)
    }

    @Test
    fun `HermesWireTrace redacts sensitive keys and bearer strings`() {
        val captured = mutableListOf<JsonObject>()
        val prev = HermesWireTrace.sink
        HermesWireTrace.sink = { captured.add(it) }
        try {
            HermesWireTrace.record {
                put("kind", "http")
                put("url", "https://hermes.ants.ink/auth/password-login")
                put("password", "super-secret-value")
                put("session_token", "tok-1234567890")
                put("note", "Header was Bearer abc.def.ghi ok")
            }
        } finally {
            HermesWireTrace.sink = prev
        }
        assertEquals(1, captured.size)
        val raw = captured.single().toString()
        assertFalse(raw.contains("super-secret-value"))
        assertFalse(raw.contains("tok-1234567890"))
        assertFalse(raw.contains("abc.def.ghi"))
        assertTrue(raw.contains("[REDACTED]"))
        assertTrue(raw.contains("Bearer [REDACTED]"))
    }

    private fun readHttpHeaders(input: BufferedInputStream): String {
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
        return out.toString(Charsets.US_ASCII.name())
    }

    private fun encodeUnmaskedTextFrame(payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x81) // FIN + text opcode
        when {
            payload.size <= 125 -> out.write(payload.size)
            payload.size <= 65535 -> {
                out.write(126)
                out.write((payload.size shr 8) and 0xFF)
                out.write(payload.size and 0xFF)
            }
            else -> error("Payload too large for test helper")
        }
        out.write(payload)
        return out.toByteArray()
    }
}
