package me.rerere.ai.provider.providers.hermes

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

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

    private fun testStore(nowMillis: () -> Long = { System.currentTimeMillis() }): Pair<HermesCredentialStore, InMemoryStorage> {
        val keyGen = KeyGenerator.getInstance("AES").apply { init(256) }
        val key = keyGen.generateKey()
        val storage = InMemoryStorage()
        val store = HermesCredentialStore(storage, AesGcmSecretKeyCipher({ key }), nowMillis)
        return store to storage
    }

    private fun fakeClient(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain -> handler(chain.request()) }
            .build()

    private fun jsonResponse(request: Request, code: Int, body: String, headers: List<Pair<String, String>> = emptyList()): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(body.toResponseBody("application/json".toMediaType()))
            .apply { headers.forEach { (k, v) -> addHeader(k, v) } }
            .build()

    private fun fakeJwt(payloadJson: String): String {
        val header = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"alg":"RS256","typ":"JWT"}""".toByteArray())
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(payloadJson.toByteArray())
        val sig = Base64.getUrlEncoder().withoutPadding().encodeToString("fakesig".toByteArray())
        return "$header.$payload.$sig"
    }

    private fun fakeBasicToken(payloadJson: String): String {
        val raw = payloadJson.toByteArray() + ByteArray(32) { 0x5A }
        return Base64.getUrlEncoder().encodeToString(raw)
    }

    @Test
    fun `credential store encrypts tokens with AES-GCM and drops tampered entries safely`() {
        val (store, storage) = testStore()
        val cred = HermesAuthCredential(
            accessToken = "super-secret-access-token-12345",
            refreshToken = "super-secret-refresh-token-67890",
            expiresAtSeconds = 1_900_000_000L,
            authMethod = HermesAuthMethod.PASSWORD,
            providerName = "basic",
            userId = "long",
        )
        store.save("prov-1", cred)

        val storedCiphertext = storage.map.values.single()
        assertFalse(storedCiphertext.contains("super-secret-access-token"))
        assertFalse(storedCiphertext.contains("super-secret-refresh-token"))
        assertEquals(cred, store.load("prov-1"))

        // Tamper with ciphertext -> load must return null and remove corrupt record
        val key = storage.map.keys.single()
        val bytes = Base64.getDecoder().decode(storedCiphertext)
        bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 0xFF).toByte()
        storage.map[key] = Base64.getEncoder().encodeToString(bytes)

        assertNull(store.load("prov-1"))
        assertTrue(storage.map.isEmpty())
    }

    @Test
    fun `loginWithPassword completes RFC 8252 native broker flow and verifies PKCE`() = runBlocking {
        var stashedChallenge = ""
        var stashedState = ""
        var stashedRedirect = ""
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/hermes/auth/native/authorize" -> {
                    stashedChallenge = req.url.queryParameter("code_challenge").orEmpty()
                    stashedState = req.url.queryParameter("state").orEmpty()
                    stashedRedirect = req.url.queryParameter("redirect_uri").orEmpty()
                    assertEquals("S256", req.url.queryParameter("code_challenge_method"))
                    assertEquals("basic", req.url.queryParameter("provider"))
                    jsonResponse(
                        req,
                        302,
                        "",
                        headers = listOf(
                            "Location" to "/hermes/login",
                            "Set-Cookie" to "__Secure-hermes_session_pkce=broker-cookie-123; HttpOnly; Path=/hermes",
                        ),
                    )
                }

                "/hermes/auth/password-login" -> {
                    assertEquals("__Secure-hermes_session_pkce=broker-cookie-123", req.header("Cookie"))
                    jsonResponse(
                        req,
                        200,
                        """{"ok":true,"next":"$stashedRedirect?code=gw-code-42&state=$stashedState"}""",
                    )
                }

                "/hermes/auth/native/token" -> {
                    val buf = okio.Buffer()
                    req.body!!.writeTo(buf)
                    val body = Json.parseToJsonElement(buf.readUtf8()) as JsonObject
                    assertEquals("gw-code-42", body.string("code"))
                    val verifier = body.string("code_verifier")!!
                    val expectedChallenge = Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
                    assertEquals(stashedChallenge, expectedChallenge)
                    jsonResponse(
                        req,
                        200,
                        """{"access_token":"native-at-1","refresh_token":"native-rt-1","token_type":"Bearer","expires_at":1800000000,"provider":"basic","user_id":"long"}""",
                    )
                }

                else -> error("Unexpected path: ${req.url}")
            }
        }

        val cred = HermesAuthClient.loginWithPassword(
            baseUrl = "https://ai.ants.ink/hermes",
            username = "long",
            password = "secret",
            client = client,
        )
        assertEquals("native-at-1", cred.accessToken)
        assertEquals("native-rt-1", cred.refreshToken)
        assertEquals(1_800_000_000L, cred.expiresAtSeconds)
        assertEquals("long", cred.userId)
        assertEquals(HermesAuthMethod.PASSWORD, cred.authMethod)
    }

    @Test
    fun `loginWithPassword falls back to direct cookie extraction when native authorize redirects cross-host`() = runBlocking {
        val basicAt = fakeBasicToken("""{"sub":"long","kind":"access","exp":1800012345}""")
        val basicRt = fakeBasicToken("""{"sub":"long","kind":"refresh","exp":1802600000}""")
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/auth/native/authorize" -> jsonResponse(
                    req,
                    302,
                    "",
                    headers = listOf("Location" to "https://ai.ants.ink/hermes/auth/native/authorize?public_host_hop=1"),
                )

                "/auth/password-login" -> jsonResponse(
                    req,
                    200,
                    """{"ok":true,"next":"/"}""",
                    headers = listOf(
                        "Set-Cookie" to "hermes_session_at=$basicAt; HttpOnly; Path=/",
                        "Set-Cookie" to "hermes_session_rt=$basicRt; HttpOnly; Path=/",
                        "Set-Cookie" to "hermes_session_provider=basic; HttpOnly; Path=/",
                    ),
                )

                else -> error("Unexpected path: ${req.url}")
            }
        }

        val cred = HermesAuthClient.loginWithPassword(
            baseUrl = "http://127.0.0.1:9119",
            username = "long",
            password = "secret",
            client = client,
        )
        assertEquals(basicAt, cred.accessToken)
        assertEquals(basicRt, cred.refreshToken)
        assertEquals(1_800_012_345L, cred.expiresAtSeconds)
        assertEquals("long", cred.userId)
        assertEquals("basic", cred.providerName)
    }

    @Test
    fun `loginWithPassword retries native authorize with public_host_hop when gateway redirects to public_url`() = runBlocking {
        var stashedState = ""
        var stashedRedirect = ""
        var authorizeAttempts = 0
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/auth/native/authorize" -> {
                    authorizeAttempts++
                    if (req.url.queryParameter("public_host_hop") != "1") {
                        jsonResponse(
                            req,
                            302,
                            "",
                            headers = listOf("Location" to "https://ai.ants.ink/hermes/auth/native/authorize?public_host_hop=1"),
                        )
                    } else {
                        stashedState = req.url.queryParameter("state").orEmpty()
                        stashedRedirect = req.url.queryParameter("redirect_uri").orEmpty()
                        jsonResponse(
                            req,
                            302,
                            "",
                            headers = listOf(
                                "Location" to "/login",
                                "Set-Cookie" to "hermes_session_pkce=hop-broker-cookie; HttpOnly; Path=/",
                            ),
                        )
                    }
                }

                "/auth/password-login" -> {
                    assertEquals("hermes_session_pkce=hop-broker-cookie", req.header("Cookie"))
                    jsonResponse(
                        req,
                        200,
                        """{"ok":true,"next":"$stashedRedirect?code=hop-code-9&state=$stashedState"}""",
                    )
                }

                "/auth/native/token" -> jsonResponse(
                    req,
                    200,
                    """{"access_token":"hop-at","refresh_token":"hop-rt","token_type":"Bearer","expires_at":1800055555,"provider":"basic","user_id":"long"}""",
                )

                else -> error("Unexpected path: ${req.url}")
            }
        }

        val cred = HermesAuthClient.loginWithPassword(
            baseUrl = "http://127.0.0.1:39328",
            username = "long",
            password = "secret",
            client = client,
        )
        assertEquals(2, authorizeAttempts)
        assertEquals("hop-at", cred.accessToken)
        assertEquals("hop-rt", cred.refreshToken)
        assertEquals(1_800_055_555L, cred.expiresAtSeconds)
        assertEquals("long", cred.userId)
    }

    @Test
    fun `Keycloak PKCE callback extracts id_token for Hermes self-hosted OIDC and stores encrypted credential`() = runBlocking {
        val (store, _) = testStore()
        val authUrl = HermesAuthClient.startKeycloakLogin(
            providerId = "prov-oidc",
            baseUrl = "https://ai.ants.ink/hermes",
            issuer = "https://login.ants.ink/realms/longstation",
            clientId = "longstation-hermes-client",
            store = store,
        )
        val authParams = HermesAuthClient.parseQueryParams(authUrl)
        assertEquals("hermesclient://callback", authParams["redirect_uri"])
        assertEquals("openid offline_access", authParams["scope"])
        assertEquals("S256", authParams["code_challenge_method"])

        val idToken = fakeJwt("""{"sub":"user-42","preferred_username":"long","aud":"longstation-hermes-client","exp":1800099999}""")
        val client = fakeClient { req ->
            when {
                req.url.encodedPath.endsWith("/.well-known/openid-configuration") -> jsonResponse(
                    req,
                    200,
                    """{"token_endpoint":"https://login.ants.ink/realms/longstation/protocol/openid-connect/token"}""",
                )

                req.url.encodedPath.endsWith("/protocol/openid-connect/token") -> jsonResponse(
                    req,
                    200,
                    """{"access_token":"opaque-kc-at","id_token":"$idToken","refresh_token":"kc-offline-rt","expires_in":300}""",
                )

                else -> error("Unexpected URL: ${req.url}")
            }
        }

        val (pid, cred) = HermesAuthClient.completeKeycloakCallback(
            callbackUri = "hermesclient://callback?code=kc-code-1&state=${authParams["state"]}",
            store = store,
            client = client,
        )
        assertEquals("prov-oidc", pid)
        assertEquals(idToken, cred.accessToken)
        assertEquals("kc-offline-rt", cred.refreshToken)
        assertEquals(1_800_099_999L, cred.expiresAtSeconds)
        assertEquals("long", cred.userId)
        assertEquals(HermesAuthMethod.OIDC_KEYCLOAK, cred.authMethod)
        assertEquals(cred, store.load("prov-oidc"))
        assertNull(store.loadPendingOidc())
    }

    @Test
    fun `socketRequest auto-refreshes token once on HTTP 401 and succeeds with rotated token`() = runBlocking {
        val (store, _) = testStore()
        val provider = ProviderSetting.Hermes(baseUrl = "https://ai.ants.ink/hermes", apiKey = "")
        store.save(
            provider.id.toString(),
            HermesAuthCredential(
                accessToken = "stale-at",
                refreshToken = "valid-rt",
                expiresAtSeconds = 2_000_000_000L,
                authMethod = HermesAuthMethod.PASSWORD,
                providerName = "basic",
                userId = "long",
            ),
        )

        val ticketCalls = AtomicInteger(0)
        val refreshCalls = AtomicInteger(0)
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/hermes/api/auth/ws-ticket" -> {
                    val attempt = ticketCalls.incrementAndGet()
                    when (req.header("Authorization")) {
                        "Bearer stale-at" -> jsonResponse(req, 401, """{"error":"session_expired"}""")
                        "Bearer fresh-at" -> jsonResponse(req, 200, """{"ticket":"ticket-ok-$attempt"}""")
                        else -> jsonResponse(req, 401, """{"error":"unexpected"}""")
                    }
                }

                "/hermes/auth/native/refresh" -> {
                    refreshCalls.incrementAndGet()
                    jsonResponse(
                        req,
                        200,
                        """{"access_token":"fresh-at","refresh_token":"rotated-rt","expires_at":2100000000,"provider":"basic","user_id":"long"}""",
                    )
                }

                else -> error("Unexpected path: ${req.url}")
            }
        }

        val wsReq = socketRequest(
            base = "https://ai.ants.ink/hermes",
            token = "",
            calls = client,
            timeoutMs = 5_000L,
            tokenResolver = { rejected ->
                HermesAuthClient.resolveAccessToken(
                    store = store,
                    provider = provider,
                    client = client,
                    rejectedToken = rejected,
                    nowSeconds = { 1_900_000_000L },
                )
            },
        )

        assertEquals(2, ticketCalls.get())
        assertEquals(1, refreshCalls.get())
        assertEquals("hermes-gateway-v1, hermes-gateway-ticket.ticket-ok-2", wsReq.header("Sec-WebSocket-Protocol"))
        val updated = store.load(provider.id.toString())
        assertNotNull(updated)
        assertEquals("fresh-at", updated?.accessToken)
        assertEquals("rotated-rt", updated?.refreshToken)
    }

    @Test
    fun `default Hermes provider baseUrl points to public ai ants ink endpoint`() {
        assertEquals("https://ai.ants.ink/hermes", ProviderSetting.Hermes().baseUrl)
    }

    @Test
    fun `createNativeLoginRequest builds PKCE loopback URL and exchanges code via native token endpoint`() = runBlocking {
        val loginReq = HermesAuthClient.createNativeLoginRequest(
            baseUrl = "https://ai.ants.ink/hermes/",
            redirectUri = "http://127.0.0.1:45678/callback",
            state = "fixed-state-1",
        )
        assertTrue(loginReq.authorizeUrl.startsWith("https://ai.ants.ink/hermes/auth/native/authorize?"))
        val params = HermesAuthClient.parseQueryParams(loginReq.authorizeUrl)
        assertEquals("S256", params["code_challenge_method"])
        assertEquals("http://127.0.0.1:45678/callback", params["redirect_uri"])
        assertEquals("fixed-state-1", params["state"])
        assertNull(params["provider"])
        val expectedChallenge = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(loginReq.codeVerifier.toByteArray(Charsets.US_ASCII)))
        assertEquals(expectedChallenge, params["code_challenge"])

        val client = fakeClient { req ->
            assertEquals("/hermes/auth/native/token", req.url.encodedPath)
            val buf = okio.Buffer()
            req.body!!.writeTo(buf)
            val body = Json.parseToJsonElement(buf.readUtf8()) as JsonObject
            assertEquals("broker-code-99", body.string("code"))
            assertEquals(loginReq.codeVerifier, body.string("code_verifier"))
            jsonResponse(
                req,
                200,
                """{"access_token":"broker-at-1","refresh_token":"broker-rt-1","expires_at":1900001234,"provider":"self-hosted","user_id":"long"}""",
            )
        }

        val cred = HermesAuthClient.exchangeNativeBrokerCode(
            baseUrl = "https://ai.ants.ink/hermes",
            code = "broker-code-99",
            codeVerifier = loginReq.codeVerifier,
            client = client,
        )
        assertEquals(HermesAuthMethod.NATIVE_BROKER, cred.authMethod)
        assertEquals("broker-at-1", cred.accessToken)
        assertEquals("broker-rt-1", cred.refreshToken)
        assertEquals(1_900_001_234L, cred.expiresAtSeconds)
        assertEquals("self-hosted", cred.providerName)
        assertEquals("long", cred.userId)
    }

    @Test
    fun `discover and socketRequest convert network failures and invalid URLs into IOException without crashing`() = runBlocking {
        val timeoutClient = fakeClient { throw java.net.SocketTimeoutException("connect timed out") }
        val discoverErr = runCatching {
            HermesAuthClient.discover("https://ai.ants.ink/hermes", timeoutClient)
        }.exceptionOrNull()
        assertTrue(discoverErr is java.io.IOException)
        assertTrue(discoverErr?.message.orEmpty().contains("超时"))

        val invalidUrlErr = runCatching {
            HermesAuthClient.discover("not-a-valid-url", timeoutClient)
        }.exceptionOrNull()
        assertTrue(invalidUrlErr is java.io.IOException)

        val socketInvalidUrlErr = runCatching {
            socketRequest(
                base = "not a url",
                token = "",
                calls = timeoutClient,
                timeoutMs = 1_000L,
            )
        }.exceptionOrNull()
        assertTrue(socketInvalidUrlErr is java.io.IOException)
    }
}
