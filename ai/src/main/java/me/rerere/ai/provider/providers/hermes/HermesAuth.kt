package me.rerere.ai.provider.providers.hermes

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
enum class HermesAuthMethod {
    NATIVE_BROKER,
    PASSWORD,
    OIDC_KEYCLOAK,
    MANUAL_TOKEN,
}

@Serializable
data class HermesAuthCredential(
    val accessToken: String,
    val refreshToken: String = "",
    val issuedAtSeconds: Long = 0L,
    val expiresAtSeconds: Long = 0L,
    val expiresInSeconds: Long = 0L,
    val authMethod: HermesAuthMethod,
    val providerName: String = "",
    val userId: String = "",
    val issuer: String = "",
    val clientId: String = "",
    val scope: String = "",
    val requiresReauth: Boolean = false,
    val reauthReason: String = "",
) {
    val canAutoRefresh: Boolean
        get() = refreshToken.isNotBlank() && authMethod != HermesAuthMethod.MANUAL_TOKEN && !requiresReauth

    val isConnected: Boolean
        get() = accessToken.isNotBlank() && !requiresReauth

    fun effectiveLifetimeSeconds(): Long = when {
        expiresInSeconds > 0L -> expiresInSeconds
        expiresAtSeconds > 0L && issuedAtSeconds > 0L && expiresAtSeconds > issuedAtSeconds ->
            expiresAtSeconds - issuedAtSeconds
        else -> 0L
    }

    /**
     * 计算主动刷新提前量：已知签发时间/有效期时在剩余 20% 有效期前主动续期；
     * 兼容旧凭据（仅存 expiresAtSeconds）时回落到 60 秒提前量。
     */
    fun refreshLeadSeconds(
        remainingRatio: Double = DEFAULT_PROACTIVE_REFRESH_RATIO,
        fallbackLeewaySeconds: Long = FALLBACK_REFRESH_LEEWAY_SECONDS,
    ): Long {
        val lifetime = effectiveLifetimeSeconds()
        if (lifetime <= 0L) return fallbackLeewaySeconds
        return kotlin.math.ceil(lifetime * remainingRatio)
            .toLong()
            .coerceIn(1L, lifetime)
    }

    fun needsRefresh(
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
        remainingRatio: Double = DEFAULT_PROACTIVE_REFRESH_RATIO,
    ): Boolean {
        if (!canAutoRefresh || expiresAtSeconds <= 0L) return false
        return nowSeconds >= expiresAtSeconds - refreshLeadSeconds(remainingRatio)
    }

    override fun toString(): String =
        "HermesAuthCredential(accessToken=${accessToken.masked()}, refreshToken=${refreshToken.masked()}, " +
            "issuedAtSeconds=$issuedAtSeconds, expiresAtSeconds=$expiresAtSeconds, expiresInSeconds=$expiresInSeconds, " +
            "authMethod=$authMethod, providerName=$providerName, userId=$userId, requiresReauth=$requiresReauth)"

    private fun String.masked(): String = when {
        isEmpty() -> "<empty>"
        length <= 8 -> "***"
        else -> "${take(4)}***${takeLast(4)}"
    }

    companion object {
        const val DEFAULT_PROACTIVE_REFRESH_RATIO = 0.20
        const val FALLBACK_REFRESH_LEEWAY_SECONDS = 60L
    }
}

@Serializable
data class HermesPendingOidc(
    val providerId: String,
    val baseUrl: String,
    val issuer: String,
    val clientId: String,
    val verifier: String,
    val state: String,
    val scope: String,
    val createdAtMillis: Long = System.currentTimeMillis(),
)

data class HermesNativeLoginRequest(
    val authorizeUrl: String,
    val codeVerifier: String,
    val state: String,
    val redirectUri: String,
)

data class HermesAuthProviderInfo(
    val name: String,
    val displayName: String,
    val supportsPassword: Boolean,
)

data class HermesAuthDiscovery(
    val authRequired: Boolean,
    val authFlows: List<String>,
    val providers: List<HermesAuthProviderInfo>,
    val version: String? = null,
    val profiles: List<String> = emptyList(),
) {
    val supportsNativePkce: Boolean get() = "native_pkce" in authFlows
    val supportsPassword: Boolean get() = providers.any { it.supportsPassword }
    val supportsOidc: Boolean get() = providers.any { !it.supportsPassword }
    val passwordProviderName: String get() = providers.firstOrNull { it.supportsPassword }?.name ?: "basic"
}

data class HermesTokenVerification(
    val userId: String?,
    val provider: String?,
    val ticketMinted: Boolean,
)

class HermesAuthExpiredException(message: String, cause: Throwable? = null) : IOException(message, cause)

interface HermesSecretCipher {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray): ByteArray
}

interface HermesKeyValueStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

internal class AesGcmSecretKeyCipher(
    private val keyProvider: () -> SecretKey,
    private val random: SecureRandom = SecureRandom(),
) : HermesSecretCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = keyProvider()
        // Android Keystore enforces caller-unspecified IV for GCM encryption; use generated IV when available.
        val isAndroidKeyStore = key.encoded == null
        if (isAndroidKeyStore) {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        } else {
            val iv = ByteArray(IV_LENGTH_BYTES).also(random::nextBytes)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        }
        val iv = cipher.iv
        require(iv.size in 1..255) { "Unexpected GCM IV size: ${iv.size}" }
        val encrypted = cipher.doFinal(plaintext)
        return ByteArray(2 + iv.size + encrypted.size).apply {
            this[0] = FORMAT_VERSION
            this[1] = iv.size.toByte()
            iv.copyInto(this, destinationOffset = 2)
            encrypted.copyInto(this, destinationOffset = 2 + iv.size)
        }
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        require(ciphertext.size > 2 && ciphertext[0] == FORMAT_VERSION) { "Invalid encrypted payload header" }
        val ivLen = ciphertext[1].toInt() and 0xFF
        require(ivLen in 8..32 && ciphertext.size > 2 + ivLen + 16) { "Invalid encrypted payload length" }
        val iv = ciphertext.copyOfRange(2, 2 + ivLen)
        val encrypted = ciphertext.copyOfRange(2 + ivLen, ciphertext.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(encrypted)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_VERSION: Byte = 1
        private const val IV_LENGTH_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}

private class SharedPreferencesStorage(private val prefs: SharedPreferences) : HermesKeyValueStorage {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).commit()
    }
}

/**
 * 本地加密凭据仓库（Android Keystore AES-256-GCM + MODE_PRIVATE SharedPreferences）。
 */
class HermesCredentialStore internal constructor(
    private val storage: HermesKeyValueStorage,
    private val cipher: HermesSecretCipher,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()

    fun load(providerId: String): HermesAuthCredential? = synchronized(lock) {
        val raw = storage.getString(credentialKey(providerId)) ?: return null
        decryptJson<HermesAuthCredential>(raw).onFailure {
            runCatching { Log.w(TAG, "Failed to decrypt Hermes credential for $providerId, clearing corrupt entry") }
            storage.remove(credentialKey(providerId))
        }.getOrNull()
    }

    /**
     * 加密保存凭据。
     *
     * @param silent 为 true 表示同一账号的后台静默续期：仍会同步加密落盘并递增 [refreshVersion]，
     *               但只要登录态与账号归属未变化就不递增 [version]，避免触发聊天页重建连接。
     */
    fun save(providerId: String, credential: HermesAuthCredential, silent: Boolean = false) {
        val shouldBumpSessionVersion = synchronized(lock) {
            val previous = if (silent) {
                storage.getString(credentialKey(providerId))?.let { decryptJson<HermesAuthCredential>(it).getOrNull() }
            } else {
                null
            }
            storage.putString(credentialKey(providerId), encryptJson(credential))
            !silent ||
                previous == null ||
                previous.requiresReauth != credential.requiresReauth ||
                previous.userId != credential.userId
        }
        _refreshVersion.update { it + 1L }
        if (shouldBumpSessionVersion) {
            _version.update { it + 1L }
        }
    }

    fun clear(providerId: String) {
        synchronized(lock) {
            storage.remove(credentialKey(providerId))
        }
        _refreshVersion.update { it + 1L }
        _version.update { it + 1L }
    }

    fun savePendingOidc(pending: HermesPendingOidc) {
        synchronized(lock) {
            storage.putString(KEY_PENDING_OIDC, encryptJson(pending))
        }
    }

    fun loadPendingOidc(): HermesPendingOidc? = synchronized(lock) {
        val raw = storage.getString(KEY_PENDING_OIDC) ?: return null
        val pending = decryptJson<HermesPendingOidc>(raw).getOrNull()
        if (pending == null || nowMillis() - pending.createdAtMillis > PENDING_OIDC_TTL_MS) {
            storage.remove(KEY_PENDING_OIDC)
            return null
        }
        pending
    }

    fun clearPendingOidc() {
        synchronized(lock) {
            storage.remove(KEY_PENDING_OIDC)
        }
    }

    private inline fun <reified T> encryptJson(value: T): String {
        val plain = json.encodeToString(value).toByteArray(Charsets.UTF_8)
        return Base64.getEncoder().encodeToString(cipher.encrypt(plain))
    }

    private inline fun <reified T> decryptJson(encoded: String): Result<T> = runCatching {
        val bytes = Base64.getDecoder().decode(encoded)
        val plain = cipher.decrypt(bytes).toString(Charsets.UTF_8)
        json.decodeFromString<T>(plain)
    }

    companion object {
        private const val TAG = "HermesCredentialStore"
        private const val PREFS_NAME = "hermes_auth_secure_v1"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "rikkahub_hermes_auth_aes_v1"
        private const val KEY_PENDING_OIDC = "pending_oidc"
        private const val PENDING_OIDC_TTL_MS = 15 * 60_000L

        private val json = Json { ignoreUnknownKeys = true }
        private val _version = MutableStateFlow(0L)
        val version: StateFlow<Long> = _version.asStateFlow()
        private val _refreshVersion = MutableStateFlow(0L)
        val refreshVersion: StateFlow<Long> = _refreshVersion.asStateFlow()

        @Volatile
        private var instance: HermesCredentialStore? = null

        private fun credentialKey(providerId: String) = "cred:$providerId"

        fun forContext(context: Context): HermesCredentialStore =
            instance ?: synchronized(this) {
                instance ?: HermesCredentialStore(
                    storage = SharedPreferencesStorage(
                        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                    ),
                    cipher = AesGcmSecretKeyCipher(::getOrCreateAndroidKeyStoreKey),
                ).also { instance = it }
            }

        private fun getOrCreateAndroidKeyStoreKey(): SecretKey {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            generator.init(spec)
            return generator.generateKey()
        }
    }
}

/**
 * Hermes 网关认证客户端：
 * - 支持网关内置 `basic` 账号密码登录（优先 RFC 8252 native broker，跨主机或旧网关自动回落直连 `/auth/password-login`），支持 `/auth/native/refresh` 30 天自动续期；
 * - 支持 Keycloak public client + PKCE（`hermesclient://callback`），提取 Hermes `SelfHostedOIDCProvider` 校验所需的 `id_token` 并通过 Keycloak token 端点自动续期；
 * - 支持粘贴长期 Token（如 `HERMES_DASHBOARD_SESSION_TOKEN` 或外部换取的 Bearer Token）并加密存储。
 */
object HermesAuthClient {
    const val OIDC_REDIRECT_URI = "hermesclient://callback"
    const val DEFAULT_OIDC_SCOPE = "openid offline_access"
    const val FALLBACK_OIDC_SCOPE = "openid"
    const val DEFAULT_REAUTH_MESSAGE = "登录凭据已失效（如服务端撤销或密码已修改），请重新点击「连接 / 登录」完成网页登录"

    private const val LOOPBACK_NATIVE_REDIRECT = "http://127.0.0.1:1/callback"
    private const val AUTH_CONNECT_TIMEOUT_MS = 8_000L
    private const val AUTH_READ_TIMEOUT_MS = 12_000L
    private const val AUTH_CALL_TIMEOUT_MS = 15_000L
    private val PERMANENT_REFRESH_ERROR_CODES = setOf(
        "invalid_grant",
        "session_expired",
        "invalid_token",
        "unauthorized_client",
        "access_denied",
    )
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val formMediaType = "application/x-www-form-urlencoded".toMediaType()
    private val random = SecureRandom()
    private val refreshLocks = ConcurrentHashMap<String, Mutex>()

    internal fun authHttpClient(base: OkHttpClient): OkHttpClient {
        val connectMs = base.connectTimeoutMillis.takeIf { it > 0 }?.toLong()?.coerceAtMost(AUTH_CONNECT_TIMEOUT_MS)
            ?: AUTH_CONNECT_TIMEOUT_MS
        val readMs = base.readTimeoutMillis.takeIf { it > 0 }?.toLong()?.coerceAtMost(AUTH_READ_TIMEOUT_MS)
            ?: AUTH_READ_TIMEOUT_MS
        val callMs = base.callTimeoutMillis.takeIf { it > 0 }?.toLong()?.coerceAtMost(AUTH_CALL_TIMEOUT_MS)
            ?: AUTH_CALL_TIMEOUT_MS
        return base.newBuilder()
            .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
            .readTimeout(readMs, TimeUnit.MILLISECONDS)
            .writeTimeout(readMs, TimeUnit.MILLISECONDS)
            .callTimeout(callMs, TimeUnit.MILLISECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()
    }

    fun isValidServerUrl(raw: String): Boolean {
        val url = raw.trim().toHttpUrlOrNull() ?: return false
        return (url.scheme == "http" || url.scheme == "https") && url.host.isNotBlank()
    }

    fun generateState(): String = randomBase64Url(24)

    fun createNativeLoginRequest(
        baseUrl: String,
        redirectUri: String,
        providerName: String? = null,
        state: String? = null,
    ): HermesNativeLoginRequest {
        val base = requireValidBaseUrl(baseUrl)
        val cleanRedirect = redirectUri.trim()
        require(cleanRedirect.startsWith("http://127.0.0.1:") || cleanRedirect.startsWith("http://[::1]:")) {
            "回调地址必须使用本地回环 IP（127.0.0.1 或 ::1）"
        }
        val verifier = randomBase64Url(32)
        val challenge = sha256Base64Url(verifier)
        val resolvedState = state?.trim()?.takeIf { it.isNotBlank() } ?: randomBase64Url(24)
        val authorizeUrl = buildNativeAuthorizeUrl(
            baseUrl = base,
            codeChallenge = challenge,
            state = resolvedState,
            redirectUri = cleanRedirect,
            providerName = providerName,
        )
        return HermesNativeLoginRequest(
            authorizeUrl = authorizeUrl,
            codeVerifier = verifier,
            state = resolvedState,
            redirectUri = cleanRedirect,
        )
    }

    internal fun buildNativeAuthorizeUrl(
        baseUrl: String,
        codeChallenge: String,
        state: String,
        redirectUri: String,
        providerName: String? = null,
    ): String {
        val base = requireValidBaseUrl(baseUrl)
        val params = buildList {
            if (!providerName.isNullOrBlank()) {
                add("provider" to providerName.trim())
            }
            add("code_challenge" to codeChallenge)
            add("code_challenge_method" to "S256")
            add("redirect_uri" to redirectUri)
            add("state" to state)
        }
        return "$base/auth/native/authorize?" +
            params.joinToString("&") { (k, v) -> "$k=${urlEncode(v)}" }
    }

    suspend fun exchangeNativeBrokerCode(
        baseUrl: String,
        code: String,
        codeVerifier: String,
        client: OkHttpClient,
        nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    ): HermesAuthCredential = withContext(Dispatchers.IO) {
        val base = requireValidBaseUrl(baseUrl)
        val cleanCode = code.trim()
        val cleanVerifier = codeVerifier.trim()
        if (cleanCode.isBlank()) throw IOException("登录回调缺少授权码")
        if (cleanVerifier.isBlank()) throw IOException("登录状态已失效，请重新登录")

        val http = authHttpClient(client)
        val tokenBody = buildJsonObject {
            put("code", cleanCode)
            put("code_verifier", cleanVerifier)
        }.toString().toRequestBody(jsonMediaType)

        try {
            http.newCall(
                Request.Builder()
                    .url("$base/auth/native/token")
                    .post(tokenBody)
                    .build(),
            ).execute().use { res ->
                val text = res.body.string()
                if (!res.isSuccessful) {
                    val detail = extractErrorDetail(text)
                    throw IOException(detail?.let { "交换访问令牌失败（HTTP ${res.code}）：$it" } ?: "交换访问令牌失败：HTTP ${res.code}")
                }
                val obj = json.parseToJsonElement(text) as? JsonObject
                    ?: throw IOException("网关令牌响应格式无效")
                val accessToken = obj.string("access_token") ?: throw IOException("网关响应缺少 access_token")
                val refreshToken = obj.string("refresh_token").orEmpty()
                val jwt = parseJwtClaims(accessToken)
                val basic = parseBasicTokenClaims(accessToken)
                val timing = resolveTokenTiming(nowSeconds(), obj, jwt, basic)
                HermesAuthCredential(
                    accessToken = accessToken,
                    refreshToken = refreshToken,
                    issuedAtSeconds = timing.issuedAtSeconds,
                    expiresAtSeconds = timing.expiresAtSeconds,
                    expiresInSeconds = timing.expiresInSeconds,
                    authMethod = HermesAuthMethod.NATIVE_BROKER,
                    providerName = obj.string("provider").orEmpty(),
                    userId = obj.string("user_id")
                        ?: jwt?.displayUser
                        ?: basic?.sub
                        ?: "",
                )
            }
        } catch (e: IOException) {
            throw wrapNetworkError("连接 Hermes 服务器失败", e)
        }
    }

    suspend fun discover(baseUrl: String, client: OkHttpClient): HermesAuthDiscovery = withContext(Dispatchers.IO) {
        val base = requireValidBaseUrl(baseUrl)
        val http = authHttpClient(client)
        var authRequired = true
        var authFlows = emptyList<String>()
        var statusProviders = emptyList<String>()
        var version: String? = null
        var profiles = emptyList<String>()
        var statusSucceeded = false
        var firstError: Throwable? = null

        runCatching {
            val req = Request.Builder().url("$base/api/status").get().build()
            http.newCall(req).execute().use { res ->
                if (res.isSuccessful) {
                    val obj = json.parseToJsonElement(res.body.string()) as? JsonObject
                    if (obj != null) {
                        statusSucceeded = true
                        authRequired = (obj["auth_required"] as? JsonPrimitive)?.booleanOrNull ?: true
                        authFlows = (obj["auth_flows"] as? JsonArray).orEmpty()
                            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        statusProviders = (obj["auth_providers"] as? JsonArray).orEmpty()
                            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        version = obj.string("version")
                        profiles = (obj["profiles"] as? JsonArray).orEmpty()
                            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    }
                } else {
                    firstError = IOException("服务器返回 HTTP ${res.code}")
                }
            }
        }.onFailure { err ->
            firstError = err
        }

        val providers = mutableListOf<HermesAuthProviderInfo>()
        var providersSucceeded = false
        runCatching {
            val req = Request.Builder().url("$base/api/auth/providers").get().build()
            http.newCall(req).execute().use { res ->
                if (res.isSuccessful) {
                    providersSucceeded = true
                    val obj = json.parseToJsonElement(res.body.string()) as? JsonObject
                    val arr = obj?.get("providers") as? JsonArray
                    arr.orEmpty().filterIsInstance<JsonObject>().forEach { row ->
                        val name = row.string("name") ?: return@forEach
                        providers.add(
                            HermesAuthProviderInfo(
                                name = name,
                                displayName = row.string("display_name") ?: name,
                                supportsPassword = (row["supports_password"] as? JsonPrimitive)?.booleanOrNull == true,
                            ),
                        )
                    }
                } else if (firstError == null) {
                    firstError = IOException("服务器返回 HTTP ${res.code}")
                }
            }
        }.onFailure { err ->
            if (firstError == null) firstError = err
        }
        if (!statusSucceeded && !providersSucceeded) {
            val cause = firstError
            if (cause is IOException) {
                throw wrapNetworkError("无法连接 Hermes 服务器", cause)
            }
            throw IOException(cause?.message ?: "无法连接 Hermes 服务器", cause)
        }
        if (providers.isEmpty() && statusProviders.isNotEmpty()) {
            statusProviders.forEach { name ->
                providers.add(
                    HermesAuthProviderInfo(
                        name = name,
                        displayName = name,
                        supportsPassword = name == "basic",
                    ),
                )
            }
        }
        HermesAuthDiscovery(
            authRequired = authRequired,
            authFlows = authFlows,
            providers = providers,
            version = version,
            profiles = profiles,
        )
    }

    suspend fun loginWithPassword(
        baseUrl: String,
        username: String,
        password: String,
        client: OkHttpClient,
        providerName: String = "basic",
    ): HermesAuthCredential = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(baseUrl)
        val user = username.trim()
        require(user.isNotBlank()) { "请输入用户名" }
        require(password.isNotEmpty()) { "请输入密码" }

        val noRedirectClient = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        // 优先走 RFC 8252 native broker 流程（直接换 JSON Bearer + Refresh Token，兼容 Webapp 与独立 Dashboard）
        val nativeAttempt = tryNativeBrokerPasswordLogin(base, user, password, providerName, noRedirectClient)
        if (nativeAttempt != null) return@withContext nativeAttempt

        // 网关未开启 native_pkce 或跨主机跳转时，回落到直接 POST /auth/password-login 并提取会话令牌
        directPasswordLogin(base, user, password, providerName, noRedirectClient)
    }

    private fun tryNativeBrokerPasswordLogin(
        base: String,
        username: String,
        password: String,
        providerName: String,
        noRedirectClient: OkHttpClient,
    ): HermesAuthCredential? {
        val verifier = randomBase64Url(32)
        val challenge = sha256Base64Url(verifier)
        val state = randomBase64Url(24)
        val authorizeBaseParams = listOf(
            "provider" to providerName,
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
            "redirect_uri" to LOOPBACK_NATIVE_REDIRECT,
            "state" to state,
        )
        val authorizeUrl = "$base/auth/native/authorize?" +
            authorizeBaseParams.joinToString("&") { (k, v) -> "$k=${urlEncode(v)}" }

        val pkceCookie = try {
            requestNativeAuthorizeCookie(base, authorizeUrl, noRedirectClient)
        } catch (_: Exception) {
            return null
        } ?: return null

        val loginBody = buildJsonObject {
            put("provider", providerName)
            put("username", username)
            put("password", password)
        }.toString().toRequestBody(jsonMediaType)

        val nextUrl = noRedirectClient.newCall(
            Request.Builder()
                .url("$base/auth/password-login")
                .header("Cookie", pkceCookie)
                .post(loginBody)
                .build(),
        ).execute().use { res ->
            val text = res.body.string()
            if (!res.isSuccessful) {
                throw mapPasswordLoginFailure(res.code, text)
            }
            val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            obj?.string("next")
        } ?: return null

        val params = parseQueryParams(nextUrl)
        val code = params["code"]?.takeIf { it.isNotBlank() } ?: return null
        val returnedState = params["state"].orEmpty()
        if (returnedState != state) {
            throw IOException("登录状态校验失败，请重试")
        }

        val tokenBody = buildJsonObject {
            put("code", code)
            put("code_verifier", verifier)
        }.toString().toRequestBody(jsonMediaType)

        noRedirectClient.newCall(
            Request.Builder()
                .url("$base/auth/native/token")
                .post(tokenBody)
                .build(),
        ).execute().use { res ->
            val text = res.body.string()
            if (!res.isSuccessful) {
                throw IOException("交换访问令牌失败：HTTP ${res.code}")
            }
            val obj = json.parseToJsonElement(text) as? JsonObject
                ?: throw IOException("网关令牌响应格式无效")
            val accessToken = obj.string("access_token") ?: throw IOException("网关响应缺少 access_token")
            val refreshToken = obj.string("refresh_token").orEmpty()
            val basic = parseBasicTokenClaims(accessToken)
            val timing = resolveTokenTiming(System.currentTimeMillis() / 1000L, obj, null, basic)
            return HermesAuthCredential(
                accessToken = accessToken,
                refreshToken = refreshToken,
                issuedAtSeconds = timing.issuedAtSeconds,
                expiresAtSeconds = timing.expiresAtSeconds,
                expiresInSeconds = timing.expiresInSeconds,
                authMethod = HermesAuthMethod.PASSWORD,
                providerName = obj.string("provider") ?: providerName,
                userId = obj.string("user_id") ?: username,
            )
        }
    }

    private fun requestNativeAuthorizeCookie(
        base: String,
        authorizeUrl: String,
        noRedirectClient: OkHttpClient,
        allowPublicHostHopRetry: Boolean = true,
    ): String? {
        noRedirectClient.newCall(Request.Builder().url(authorizeUrl).get().build()).execute().use { res ->
            if (res.code !in 300..399) return null
            val location = res.header("Location").orEmpty()
            if (isSameOriginOrRelative(base, location)) {
                return extractCookieHeader(res.headers("Set-Cookie"), "hermes_session_pkce")
            }
            // 通过本地端口转发 / adb reverse 访问带 public_url 的网关时，首跳会 302 到 public_url 并附加 public_host_hop=1；
            // 带上该标记重试同源地址即可继续 RFC 8252 native broker 流程，拿到可 30 天续期的原生令牌。
            if (allowPublicHostHopRetry && parseQueryParams(location)["public_host_hop"] == "1") {
                val sep = if ('?' in authorizeUrl) '&' else '?'
                return requestNativeAuthorizeCookie(
                    base = base,
                    authorizeUrl = "$authorizeUrl${sep}public_host_hop=1",
                    noRedirectClient = noRedirectClient,
                    allowPublicHostHopRetry = false,
                )
            }
            return null
        }
    }

    private fun directPasswordLogin(
        base: String,
        username: String,
        password: String,
        providerName: String,
        noRedirectClient: OkHttpClient,
    ): HermesAuthCredential {
        val body = buildJsonObject {
            put("provider", providerName)
            put("username", username)
            put("password", password)
        }.toString().toRequestBody(jsonMediaType)

        noRedirectClient.newCall(
            Request.Builder()
                .url("$base/auth/password-login")
                .post(body)
                .build(),
        ).execute().use { res ->
            val text = res.body.string()
            if (!res.isSuccessful) {
                throw mapPasswordLoginFailure(res.code, text)
            }
            val cookies = res.headers("Set-Cookie")
            val accessToken = extractCookieValue(cookies, "hermes_session_at")
                ?: throw IOException("密码登录成功，但未收到会话令牌")
            val refreshToken = extractCookieValue(cookies, "hermes_session_rt").orEmpty()
            val provider = extractCookieValue(cookies, "hermes_session_provider") ?: providerName
            val claims = parseBasicTokenClaims(accessToken)
            val timing = resolveTokenTiming(System.currentTimeMillis() / 1000L, null, null, claims)
            return HermesAuthCredential(
                accessToken = accessToken,
                refreshToken = refreshToken,
                issuedAtSeconds = timing.issuedAtSeconds,
                expiresAtSeconds = timing.expiresAtSeconds,
                expiresInSeconds = timing.expiresInSeconds,
                authMethod = HermesAuthMethod.PASSWORD,
                providerName = provider,
                userId = claims?.sub ?: username,
            )
        }
    }

    fun startKeycloakLogin(
        providerId: String,
        baseUrl: String,
        issuer: String,
        clientId: String,
        store: HermesCredentialStore,
        scope: String = DEFAULT_OIDC_SCOPE,
    ): String {
        val cleanIssuer = issuer.trim().trimEnd('/')
        val cleanClientId = clientId.trim()
        require(cleanIssuer.isNotBlank()) { "请先填写 Keycloak Issuer 地址" }
        require(cleanClientId.isNotBlank()) { "请先填写 Client ID" }
        val verifier = randomBase64Url(32)
        val challenge = sha256Base64Url(verifier)
        val state = randomBase64Url(24)
        val cleanScope = scope.trim().ifBlank { DEFAULT_OIDC_SCOPE }
        store.savePendingOidc(
            HermesPendingOidc(
                providerId = providerId,
                baseUrl = normalizeBaseUrl(baseUrl),
                issuer = cleanIssuer,
                clientId = cleanClientId,
                verifier = verifier,
                state = state,
                scope = cleanScope,
            ),
        )
        return buildKeycloakAuthorizeUrl(cleanIssuer, cleanClientId, challenge, state, cleanScope)
    }

    internal fun buildKeycloakAuthorizeUrl(
        issuer: String,
        clientId: String,
        codeChallenge: String,
        state: String,
        scope: String = DEFAULT_OIDC_SCOPE,
    ): String {
        val base = issuer.trim().trimEnd('/') + "/protocol/openid-connect/auth"
        val query = listOf(
            "client_id" to clientId.trim(),
            "response_type" to "code",
            "redirect_uri" to OIDC_REDIRECT_URI,
            "scope" to scope.trim().ifBlank { DEFAULT_OIDC_SCOPE },
            "state" to state,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
        ).joinToString("&") { (k, v) -> "$k=${urlEncode(v)}" }
        return "$base?$query"
    }

    suspend fun completeKeycloakCallback(
        callbackUri: String,
        store: HermesCredentialStore,
        client: OkHttpClient,
    ): Pair<String, HermesAuthCredential> = withContext(Dispatchers.IO) {
        val pending = store.loadPendingOidc()
            ?: throw IOException("没有进行中的 Keycloak 登录，请重新发起登录")
        val params = parseQueryParams(callbackUri)
        val error = params["error"]
        if (!error.isNullOrBlank()) {
            store.clearPendingOidc()
            val desc = params["error_description"]?.takeIf { it.isNotBlank() }
            val detail = if (desc != null) "$error ($desc)" else error
            throw IOException("Keycloak 授权失败：$detail")
        }
        val state = params["state"]
        val code = params["code"]
        if (state.isNullOrBlank() || state != pending.state) {
            throw IOException("Keycloak 回调校验失败：state 不匹配")
        }
        if (code.isNullOrBlank()) {
            store.clearPendingOidc()
            throw IOException("Keycloak 回调缺少授权码 code")
        }
        store.clearPendingOidc()

        val tokenEndpoint = resolveOidcTokenEndpoint(pending.issuer, client)
        val body = listOf(
            "grant_type" to "authorization_code",
            "client_id" to pending.clientId,
            "code" to code,
            "redirect_uri" to OIDC_REDIRECT_URI,
            "code_verifier" to pending.verifier,
        ).joinToString("&") { (k, v) -> "$k=${urlEncode(v)}" }

        client.newCall(
            Request.Builder()
                .url(tokenEndpoint)
                .post(body.toRequestBody(formMediaType))
                .build(),
        ).execute().use { res ->
            val text = res.body.string()
            if (!res.isSuccessful) {
                throw IOException("Keycloak 换取令牌失败：HTTP ${res.code}")
            }
            val obj = json.parseToJsonElement(text) as? JsonObject
                ?: throw IOException("Keycloak 令牌响应格式无效")
            // Hermes SelfHostedOIDCProvider.verify_session() 校验的是 ID Token（aud == client_id）
            val bearerToken = obj.string("id_token")
                ?: obj.string("access_token")
                ?: throw IOException("Keycloak 响应缺少 id_token")
            val refreshToken = obj.string("refresh_token").orEmpty()
            val jwt = parseJwtClaims(bearerToken)
            val timing = resolveTokenTiming(System.currentTimeMillis() / 1000L, obj, jwt, null)
            val credential = HermesAuthCredential(
                accessToken = bearerToken,
                refreshToken = refreshToken,
                issuedAtSeconds = timing.issuedAtSeconds,
                expiresAtSeconds = timing.expiresAtSeconds,
                expiresInSeconds = timing.expiresInSeconds,
                authMethod = HermesAuthMethod.OIDC_KEYCLOAK,
                providerName = "self-hosted",
                userId = jwt?.displayUser.orEmpty(),
                issuer = pending.issuer,
                clientId = pending.clientId,
                scope = pending.scope,
            )
            store.save(pending.providerId, credential)
            pending.providerId to credential
        }
    }

    suspend fun refreshCredential(
        baseUrl: String,
        credential: HermesAuthCredential,
        client: OkHttpClient,
        nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    ): HermesAuthCredential = withContext(Dispatchers.IO) {
        if (!credential.canAutoRefresh) {
            throw HermesAuthExpiredException(DEFAULT_REAUTH_MESSAGE)
        }
        when (credential.authMethod) {
            HermesAuthMethod.NATIVE_BROKER,
            HermesAuthMethod.PASSWORD,
            -> refreshViaGateway(requireValidBaseUrl(baseUrl), credential, authHttpClient(client), nowSeconds)
            HermesAuthMethod.OIDC_KEYCLOAK -> refreshViaKeycloak(credential, authHttpClient(client), nowSeconds)
            HermesAuthMethod.MANUAL_TOKEN -> throw HermesAuthExpiredException(DEFAULT_REAUTH_MESSAGE)
        }
    }

    private fun refreshViaGateway(
        base: String,
        credential: HermesAuthCredential,
        client: OkHttpClient,
        nowSeconds: () -> Long,
    ): HermesAuthCredential {
        val body = buildJsonObject {
            put("refresh_token", credential.refreshToken)
            if (credential.providerName.isNotBlank()) put("provider", credential.providerName)
        }.toString().toRequestBody(jsonMediaType)

        try {
            client.newCall(
                Request.Builder()
                    .url("$base/auth/native/refresh")
                    .post(body)
                    .build(),
            ).execute().use { res ->
                val text = res.body.string()
                if (!res.isSuccessful) {
                    if (isPermanentRefreshFailure(res.code, text)) {
                        throw HermesAuthExpiredException(DEFAULT_REAUTH_MESSAGE)
                    }
                    throw IOException("刷新登录凭据暂时失败（HTTP ${res.code}）")
                }
                val obj = json.parseToJsonElement(text) as? JsonObject
                    ?: throw IOException("刷新响应格式无效")
                val newAccess = obj.string("access_token") ?: throw IOException("刷新响应缺少 access_token")
                val newRefresh = obj.string("refresh_token")?.takeIf { it.isNotBlank() } ?: credential.refreshToken
                val jwt = parseJwtClaims(newAccess)
                val basic = parseBasicTokenClaims(newAccess)
                val timing = resolveTokenTiming(nowSeconds(), obj, jwt, basic)
                return credential.copy(
                    accessToken = newAccess,
                    refreshToken = newRefresh,
                    issuedAtSeconds = timing.issuedAtSeconds,
                    expiresAtSeconds = timing.expiresAtSeconds,
                    expiresInSeconds = timing.expiresInSeconds,
                    providerName = obj.string("provider") ?: credential.providerName,
                    userId = obj.string("user_id") ?: jwt?.displayUser ?: basic?.sub ?: credential.userId,
                    requiresReauth = false,
                    reauthReason = "",
                )
            }
        } catch (e: IOException) {
            throw wrapNetworkError("刷新登录凭据失败", e)
        }
    }

    private fun refreshViaKeycloak(
        credential: HermesAuthCredential,
        client: OkHttpClient,
        nowSeconds: () -> Long,
    ): HermesAuthCredential {
        val issuer = credential.issuer.trim().trimEnd('/')
        val clientId = credential.clientId.trim()
        if (issuer.isBlank() || clientId.isBlank()) {
            throw HermesAuthExpiredException(DEFAULT_REAUTH_MESSAGE)
        }
        val tokenEndpoint = resolveOidcTokenEndpoint(issuer, client)
        val fields = mutableListOf(
            "grant_type" to "refresh_token",
            "client_id" to clientId,
            "refresh_token" to credential.refreshToken,
        )
        if (credential.scope.isNotBlank()) {
            fields.add("scope" to credential.scope)
        }
        val body = fields.joinToString("&") { (k, v) -> "$k=${urlEncode(v)}" }

        try {
            client.newCall(
                Request.Builder()
                    .url(tokenEndpoint)
                    .post(body.toRequestBody(formMediaType))
                    .build(),
            ).execute().use { res ->
                val text = res.body.string()
                if (!res.isSuccessful) {
                    if (isPermanentRefreshFailure(res.code, text)) {
                        throw HermesAuthExpiredException(DEFAULT_REAUTH_MESSAGE)
                    }
                    throw IOException("刷新登录凭据暂时失败（HTTP ${res.code}）")
                }
                val obj = json.parseToJsonElement(text) as? JsonObject
                    ?: throw IOException("Keycloak 刷新响应格式无效")
                val newAccess = obj.string("id_token")
                    ?: obj.string("access_token")
                    ?: throw IOException("Keycloak 刷新响应缺少 id_token")
                val newRefresh = obj.string("refresh_token")?.takeIf { it.isNotBlank() } ?: credential.refreshToken
                val jwt = parseJwtClaims(newAccess)
                val timing = resolveTokenTiming(nowSeconds(), obj, jwt, null)
                return credential.copy(
                    accessToken = newAccess,
                    refreshToken = newRefresh,
                    issuedAtSeconds = timing.issuedAtSeconds,
                    expiresAtSeconds = timing.expiresAtSeconds,
                    expiresInSeconds = timing.expiresInSeconds,
                    userId = jwt?.displayUser ?: credential.userId,
                    requiresReauth = false,
                    reauthReason = "",
                )
            }
        } catch (e: IOException) {
            throw wrapNetworkError("刷新登录凭据失败", e)
        }
    }

    suspend fun verifyToken(
        baseUrl: String,
        token: String,
        client: OkHttpClient,
    ): HermesTokenVerification = withContext(Dispatchers.IO) {
        val base = requireValidBaseUrl(baseUrl)
        val clean = token.trim()
        require(clean.isNotBlank()) { "令牌不能为空" }
        val http = authHttpClient(client)

        var userId: String? = null
        var provider: String? = null
        runCatching {
            val meReq = Request.Builder()
                .url("$base/api/auth/me")
                .header("Authorization", "Bearer $clean")
                .get()
                .build()
            http.newCall(meReq).execute().use { res ->
                if (res.isSuccessful) {
                    val obj = json.parseToJsonElement(res.body.string()) as? JsonObject
                    userId = obj?.string("display_name") ?: obj?.string("user_id")
                    provider = obj?.string("provider")
                }
            }
        }

        val ticketReq = Request.Builder()
            .url("$base/api/auth/ws-ticket")
            .header("Authorization", "Bearer $clean")
            .post("".toRequestBody(jsonMediaType))
            .build()
        try {
            http.newCall(ticketReq).execute().use { res ->
                if (!res.isSuccessful) {
                    throw IOException("验证失败：HTTP ${res.code}")
                }
                val obj = json.parseToJsonElement(res.body.string()) as? JsonObject
                val ticket = obj?.string("ticket") ?: throw IOException("网关响应缺少 ticket")
                HermesTokenVerification(
                    userId = userId,
                    provider = provider,
                    ticketMinted = ticket.isNotBlank(),
                )
            }
        } catch (e: IOException) {
            throw wrapNetworkError("验证 Hermes 连接失败", e)
        }
    }

    /**
     * 解析当前可用 Access Token：
     * - 剩余有效期 <= 20%（或已过期）时主动按 provider 单飞刷新并静默落盘，用户无感；
     * - 收到服务端 401（传入 [rejectedToken]）时兜底刷新一次；
     * - 仅当 refresh token 真正失效（如 `invalid_grant` / `session_expired`）时标记 `requiresReauth = true`
     *   并抛出 [HermesAuthExpiredException]，由界面给出明确的重新登录引导；
     * - 临时网络抖动/5xx 不清除登录态，不弹出「登录已过期」。
     */
    suspend fun resolveAccessToken(
        store: HermesCredentialStore,
        provider: ProviderSetting.Hermes,
        client: OkHttpClient,
        rejectedToken: String? = null,
        nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    ): String? {
        val providerId = provider.id.toString()
        val cached = store.load(providerId)
        if (cached == null) {
            return if (rejectedToken == null) provider.apiKey.trim().takeIf { it.isNotBlank() } else null
        }
        if (cached.requiresReauth) {
            throw HermesAuthExpiredException(cached.reauthReason.ifBlank { DEFAULT_REAUTH_MESSAGE })
        }
        val now = nowSeconds()
        val forceRefresh = rejectedToken != null && cached.accessToken == rejectedToken
        if (!forceRefresh && !cached.needsRefresh(now)) {
            return cached.accessToken
        }
        if (!cached.canAutoRefresh) {
            if (forceRefresh) {
                store.save(
                    providerId,
                    cached.copy(requiresReauth = true, reauthReason = DEFAULT_REAUTH_MESSAGE),
                    silent = false,
                )
                throw HermesAuthExpiredException(DEFAULT_REAUTH_MESSAGE)
            }
            return cached.accessToken
        }

        val lock = refreshLocks.computeIfAbsent(providerId) { Mutex() }
        return lock.withLock {
            val latest = store.load(providerId) ?: return@withLock null
            if (latest.requiresReauth) {
                throw HermesAuthExpiredException(latest.reauthReason.ifBlank { DEFAULT_REAUTH_MESSAGE })
            }
            val currentNow = nowSeconds()
            val stillNeedsRefresh = (rejectedToken != null && latest.accessToken == rejectedToken) ||
                latest.needsRefresh(currentNow)
            if (!stillNeedsRefresh) return@withLock latest.accessToken
            if (!latest.canAutoRefresh) {
                if (rejectedToken != null) {
                    store.save(
                        providerId,
                        latest.copy(requiresReauth = true, reauthReason = DEFAULT_REAUTH_MESSAGE),
                        silent = false,
                    )
                    throw HermesAuthExpiredException(DEFAULT_REAUTH_MESSAGE)
                }
                return@withLock latest.accessToken
            }
            val refreshed = try {
                refreshCredential(provider.baseUrl, latest, client, nowSeconds)
            } catch (e: HermesAuthExpiredException) {
                val reason = e.message?.takeIf { it.isNotBlank() } ?: DEFAULT_REAUTH_MESSAGE
                store.save(
                    providerId,
                    latest.copy(
                        refreshToken = "",
                        requiresReauth = true,
                        reauthReason = reason,
                    ),
                    silent = false,
                )
                throw e
            } catch (e: IOException) {
                val alreadyExpired = latest.expiresAtSeconds > 0L && currentNow >= latest.expiresAtSeconds
                if (rejectedToken != null || alreadyExpired) {
                    throw e
                }
                // 临期预刷新遇临时网络波动且旧 access token 尚未过期，继续使用旧 token 不打扰用户
                return@withLock latest.accessToken.takeIf { it.isNotBlank() }
            }
            store.save(providerId, refreshed, silent = true)
            refreshed.accessToken
        }
    }

    fun hasStoredCredential(context: Context, provider: ProviderSetting.Hermes): Boolean {
        val cred = HermesCredentialStore.forContext(context).load(provider.id.toString())
        return (cred != null && cred.isConnected) || provider.apiKey.isNotBlank()
    }

    internal fun extractCookieValue(setCookieHeaders: List<String>, bareName: String): String? =
        extractCookiePair(setCookieHeaders, bareName)?.second

    internal fun extractCookieHeader(setCookieHeaders: List<String>, bareName: String): String? =
        extractCookiePair(setCookieHeaders, bareName)?.let { (k, v) -> "$k=$v" }

    private fun extractCookiePair(setCookieHeaders: List<String>, bareName: String): Pair<String, String>? {
        val prefixes = listOf("__Host-", "__Secure-", "")
        for (raw in setCookieHeaders) {
            val kv = raw.substringBefore(';').trim()
            val eq = kv.indexOf('=')
            if (eq <= 0) continue
            val name = kv.substring(0, eq).trim()
            val value = kv.substring(eq + 1).trim().trim('"')
            if (value.isEmpty()) continue
            val stripped = prefixes.firstNotNullOfOrNull { prefix ->
                if (prefix.isEmpty() || name.startsWith(prefix)) name.removePrefix(prefix) else null
            } ?: name
            if (stripped == bareName || stripped.startsWith("${bareName}_")) {
                return name to value
            }
        }
        return null
    }

    data class BasicTokenClaims(val sub: String?, val exp: Long?, val iat: Long? = null)

    fun parseBasicTokenClaims(token: String): BasicTokenClaims? = runCatching {
        val padded = token + "=".repeat((4 - token.length % 4) % 4)
        val blob = Base64.getUrlDecoder().decode(padded)
        if (blob.size <= 32) return null
        val jsonPart = blob.copyOfRange(0, blob.size - 32).toString(Charsets.UTF_8)
        val obj = json.parseToJsonElement(jsonPart) as? JsonObject ?: return null
        BasicTokenClaims(
            sub = obj.string("sub"),
            exp = (obj["exp"] as? JsonPrimitive)?.longOrNull,
            iat = (obj["iat"] as? JsonPrimitive)?.longOrNull,
        )
    }.getOrNull()

    data class JwtClaims(val exp: Long?, val displayUser: String?, val iat: Long? = null)

    fun parseJwtClaims(jwt: String): JwtClaims? = runCatching {
        val parts = jwt.split('.')
        if (parts.size < 2) return null
        val payloadPart = parts[1]
        val padded = payloadPart + "=".repeat((4 - payloadPart.length % 4) % 4)
        val text = Base64.getUrlDecoder().decode(padded).toString(Charsets.UTF_8)
        val obj = json.parseToJsonElement(text) as? JsonObject ?: return null
        val user = obj.string("preferred_username")
            ?: obj.string("email")
            ?: obj.string("name")
            ?: obj.string("sub")
        JwtClaims(
            exp = (obj["exp"] as? JsonPrimitive)?.longOrNull,
            displayUser = user,
            iat = (obj["iat"] as? JsonPrimitive)?.longOrNull,
        )
    }.getOrNull()

    private data class TokenTiming(
        val issuedAtSeconds: Long,
        val expiresAtSeconds: Long,
        val expiresInSeconds: Long,
    )

    private fun resolveTokenTiming(
        nowSeconds: Long,
        obj: JsonObject?,
        jwt: JwtClaims?,
        basic: BasicTokenClaims?,
    ): TokenTiming {
        val expiresInFromBody = (obj?.get("expires_in") as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L } ?: 0L
        val expiresAtFromBody = (obj?.get("expires_at") as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L }
        val issuedAtFromBody = (obj?.get("issued_at") as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L }

        val expiresAt = expiresAtFromBody
            ?: jwt?.exp?.takeIf { it > 0L }
            ?: basic?.exp?.takeIf { it > 0L }
            ?: expiresInFromBody.takeIf { it > 0L }?.let { nowSeconds + it }
            ?: 0L
        val issuedAt = issuedAtFromBody
            ?: jwt?.iat?.takeIf { it > 0L }
            ?: basic?.iat?.takeIf { it > 0L }
            ?: if (expiresAt > 0L && expiresInFromBody > 0L && expiresAt > expiresInFromBody) {
                expiresAt - expiresInFromBody
            } else {
                nowSeconds
            }
        val expiresIn = when {
            expiresInFromBody > 0L -> expiresInFromBody
            expiresAt > issuedAt -> expiresAt - issuedAt
            else -> 0L
        }
        return TokenTiming(
            issuedAtSeconds = issuedAt,
            expiresAtSeconds = expiresAt,
            expiresInSeconds = expiresIn,
        )
    }

    private fun isPermanentRefreshFailure(httpCode: Int, body: String): Boolean {
        val errorCode = runCatching {
            (json.parseToJsonElement(body) as? JsonObject)?.string("error")?.lowercase()
        }.getOrNull().orEmpty()
        if (errorCode in PERMANENT_REFRESH_ERROR_CODES) return true
        val detail = extractErrorDetail(body)?.lowercase().orEmpty()
        if (
            "invalid_grant" in detail ||
            "session_expired" in detail ||
            "revoked" in detail ||
            "refresh token expired" in detail
        ) {
            return true
        }
        return httpCode == 400 || httpCode == 401 || httpCode == 403
    }

    private fun resolveOidcTokenEndpoint(issuer: String, client: OkHttpClient): String {
        val clean = issuer.trim().trimEnd('/')
        val discovered = runCatching {
            val req = Request.Builder().url("$clean/.well-known/openid-configuration").get().build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val obj = json.parseToJsonElement(res.body.string()) as? JsonObject
                obj?.string("token_endpoint")
            }
        }.getOrNull()
        return discovered?.takeIf { it.isNotBlank() } ?: "$clean/protocol/openid-connect/token"
    }

    private fun mapPasswordLoginFailure(code: Int, body: String): IOException {
        val detail = runCatching {
            (json.parseToJsonElement(body) as? JsonObject)?.string("detail")
        }.getOrNull()
        return when (code) {
            401 -> IOException("用户名或密码错误（HTTP 401）")
            403 -> IOException(detail ?: "当前网关禁止浏览器密码登录（HTTP 403）")
            404 -> IOException("该网关未启用账号密码登录（HTTP 404）")
            429 -> IOException("登录尝试过于频繁，请稍后再试（HTTP 429）")
            503 -> IOException("认证服务暂时不可达（HTTP 503）")
            else -> IOException(detail?.let { "登录失败（HTTP $code）：$it" } ?: "登录失败：HTTP $code")
        }
    }

    private fun isSameOriginOrRelative(baseUrl: String, location: String): Boolean {
        if (location.isBlank()) return false
        if (location.startsWith("/")) return !location.startsWith("//")
        return runCatching {
            val baseUri = URI(baseUrl)
            val locUri = URI(location)
            baseUri.scheme.equals(locUri.scheme, ignoreCase = true) &&
                baseUri.host.equals(locUri.host, ignoreCase = true) &&
                effectivePort(baseUri) == effectivePort(locUri)
        }.getOrDefault(false)
    }

    private fun effectivePort(uri: URI): Int = when {
        uri.port > 0 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        uri.scheme.equals("http", ignoreCase = true) -> 80
        else -> -1
    }

    internal fun parseQueryParams(url: String): Map<String, String> {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else urlDecode(pair.substring(0, idx)) to urlDecode(pair.substring(idx + 1))
        }.toMap()
    }

    private fun requireValidBaseUrl(raw: String): String {
        val normalized = normalizeBaseUrl(raw)
        if (!isValidServerUrl(normalized)) {
            throw IOException("无效的 Hermes 服务器地址，请输入 http:// 或 https:// 地址")
        }
        return normalized
    }

    private fun extractErrorDetail(body: String): String? = runCatching {
        val obj = json.parseToJsonElement(body) as? JsonObject ?: return null
        obj.string("detail") ?: obj.string("error_description") ?: obj.string("error")
    }.getOrNull()

    private fun wrapNetworkError(prefix: String, e: IOException): IOException = when (e) {
        is HermesAuthExpiredException -> e
        is SocketTimeoutException -> IOException("$prefix：连接超时，请检查服务器地址和网络", e)
        is UnknownHostException -> IOException("$prefix：无法解析服务器域名，请检查地址和网络", e)
        is ConnectException -> IOException("$prefix：服务器不可达或拒绝连接，请检查地址和网络", e)
        is SSLException -> IOException("$prefix：HTTPS 证书校验失败，请检查地址和证书配置", e)
        else -> e
    }

    private fun normalizeBaseUrl(raw: String): String = raw.trim().trimEnd('/')
    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
    private fun urlDecode(value: String): String = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    private fun randomBase64Url(size: Int): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(size).also(random::nextBytes))
    private fun sha256Base64Url(input: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.US_ASCII)),
        )
}
