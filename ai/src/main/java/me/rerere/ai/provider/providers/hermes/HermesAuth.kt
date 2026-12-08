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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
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
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLException

/**
 * 本地加密保存的 Hermes 账号密码凭据（不持久化令牌，会话令牌仅放内存并在失效时用账密静默重登）。
 */
@Serializable
data class HermesAuthCredential(
    val username: String,
    val password: String,
) {
    val isValid: Boolean
        get() = username.isNotBlank() && password.isNotEmpty()

    override fun toString(): String =
        "HermesAuthCredential(username=$username, password=${if (password.isEmpty()) "<empty>" else "***"})"
}

data class HermesPasswordLoginResult(
    val sessionToken: String,
    val username: String,
) {
    override fun toString(): String =
        "HermesPasswordLoginResult(username=$username, sessionToken=${sessionToken.masked()})"

    private fun String.masked(): String = when {
        isEmpty() -> "<empty>"
        length <= 8 -> "***"
        else -> "${take(4)}***${takeLast(4)}"
    }
}

/** 服务端拒绝用户名或密码（HTTP 401/403）时抛出，提示用户检查账号密码，避免重连循环死刷登录接口。 */
class HermesAuthException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** 服务端返回非 401/403 的业务或 HTTP 错误（如 404/429/5xx 或响应缺少会话令牌）时抛出。 */
class HermesServerException(
    val statusCode: Int? = null,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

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

private data class CachedSessionToken(
    val baseUrl: String,
    val username: String,
    val token: String,
)

/**
 * 本地加密凭据仓库（Android Keystore AES-256-GCM + MODE_PRIVATE SharedPreferences）：
 * - 磁盘仅加密保存用户名和密码，供下次启动自动登录与会话失效后静默重登；
 * - 会话令牌仅缓存在内存中，不持久化落盘。
 */
class HermesCredentialStore internal constructor(
    private val storage: HermesKeyValueStorage,
    private val cipher: HermesSecretCipher,
) {
    private val lock = Any()
    private val sessionTokens = ConcurrentHashMap<String, CachedSessionToken>()

    fun load(providerId: String): HermesAuthCredential? = synchronized(lock) {
        val raw = storage.getString(credentialKey(providerId)) ?: return null
        decryptJson<HermesAuthCredential>(raw).onFailure {
            runCatching { Log.w(TAG, "Failed to decrypt Hermes credential for $providerId, clearing incompatible entry") }
            storage.remove(credentialKey(providerId))
        }.getOrNull()?.takeIf { it.isValid }
    }

    fun save(
        providerId: String,
        credential: HermesAuthCredential,
        baseUrl: String = "",
        sessionToken: String = "",
    ) {
        synchronized(lock) {
            storage.putString(credentialKey(providerId), encryptJson(credential))
            val normalizedBase = baseUrl.trim().trimEnd('/')
            val cleanToken = sessionToken.trim()
            if (normalizedBase.isNotBlank() && cleanToken.isNotBlank()) {
                sessionTokens[providerId] = CachedSessionToken(normalizedBase, credential.username, cleanToken)
            } else {
                sessionTokens.remove(providerId)
            }
        }
        _version.update { it + 1L }
    }

    fun clear(providerId: String) {
        synchronized(lock) {
            storage.remove(credentialKey(providerId))
            sessionTokens.remove(providerId)
        }
        _version.update { it + 1L }
    }

    internal fun getCachedSessionToken(providerId: String, baseUrl: String, username: String): String? {
        val cached = sessionTokens[providerId] ?: return null
        val normalizedBase = baseUrl.trim().trimEnd('/')
        return if (cached.baseUrl == normalizedBase && cached.username == username) cached.token else null
    }

    internal fun putCachedSessionToken(providerId: String, baseUrl: String, username: String, token: String) {
        val normalizedBase = baseUrl.trim().trimEnd('/')
        val cleanToken = token.trim()
        if (normalizedBase.isNotBlank() && cleanToken.isNotBlank()) {
            sessionTokens[providerId] = CachedSessionToken(normalizedBase, username, cleanToken)
        }
    }

    internal fun invalidateCachedSessionToken(providerId: String, token: String) {
        sessionTokens.compute(providerId) { _, existing ->
            if (existing != null && existing.token == token) null else existing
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

        private val json = Json { ignoreUnknownKeys = true }
        private val _version = MutableStateFlow(0L)
        val version: StateFlow<Long> = _version.asStateFlow()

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
 * Hermes 账号密码认证客户端：
 * - 通过 `POST /auth/password-login` 用用户名和密码换取会话令牌；
 * - 用会话令牌换取 WebSocket 票据（`POST /api/auth/ws-ticket`）并连接 `/api/ws`；
 * - 进程重启或会话令牌失效时，使用本地加密保存的账号密码静默重新登录一次，不涉及 OIDC / PKCE / refresh token。
 */
object HermesAuthClient {
    private const val AUTH_CONNECT_TIMEOUT_MS = 8_000L
    private const val AUTH_READ_TIMEOUT_MS = 12_000L
    private const val AUTH_CALL_TIMEOUT_MS = 15_000L

    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val loginLocks = ConcurrentHashMap<String, Mutex>()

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

    /**
     * 使用账号密码登录 Hermes 服务端，换取会话令牌。
     * 同时兼容 JSON 响应（`access_token` / `session_token` / `token`）与 Dashboard Cookie 响应（`Set-Cookie: hermes_session_at=...`）。
     */
    suspend fun loginWithPassword(
        baseUrl: String,
        username: String,
        password: String,
        client: OkHttpClient,
    ): HermesPasswordLoginResult = withContext(Dispatchers.IO) {
        val base = requireValidBaseUrl(baseUrl)
        val user = username.trim()
        require(user.isNotBlank()) { "请输入用户名" }
        require(password.isNotEmpty()) { "请输入密码" }

        val http = authHttpClient(client).newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        val body = buildJsonObject {
            put("provider", "basic")
            put("username", user)
            put("password", password)
        }.toString().toRequestBody(jsonMediaType)

        try {
            http.newCall(
                Request.Builder()
                    .url("$base/auth/password-login")
                    .post(body)
                    .build(),
            ).execute().use { res ->
                val text = res.body.string()
                HermesWireTrace.record {
                    put("kind", "http")
                    put("dir", "s->c")
                    put("method", "POST")
                    put("url", "$base/auth/password-login")
                    put("status", res.code)
                    put("ok", res.isSuccessful)
                    put("username", user)
                }
                if (!res.isSuccessful) {
                    throw mapPasswordLoginFailure(res.code, text)
                }
                val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                val sessionToken = obj?.string("access_token")
                    ?: obj?.string("session_token")
                    ?: obj?.string("token")
                    ?: extractCookieValue(res.headers("Set-Cookie"), "hermes_session_at")
                    ?: throw HermesServerException(res.code, "登录成功，但服务端未返回会话令牌")
                val resolvedUser = obj?.string("username")
                    ?: obj?.string("user_id")
                    ?: parseBasicTokenSub(sessionToken)
                    ?: user
                HermesPasswordLoginResult(
                    sessionToken = sessionToken,
                    username = resolvedUser,
                )
            }
        } catch (e: IOException) {
            throw wrapNetworkError("登录 Hermes 服务器失败", e)
        }
    }

    /**
     * 验证会话令牌可换取 WS 票据并成功完成 `/api/ws` 握手（收到 `gateway.ready`），随后优雅关闭探测连接。
     */
    suspend fun verifyWsConnection(
        baseUrl: String,
        sessionToken: String,
        client: OkHttpClient,
    ): Unit = withContext(Dispatchers.IO) {
        val base = requireValidBaseUrl(baseUrl)
        val cleanToken = sessionToken.trim()
        require(cleanToken.isNotBlank()) { "会话令牌不能为空" }

        val http = authHttpClient(client)
        val connectMs = client.connectTimeoutMillis.takeIf { it > 0 }?.toLong()?.coerceAtMost(AUTH_CONNECT_TIMEOUT_MS)
            ?: AUTH_CONNECT_TIMEOUT_MS
        val readMs = client.readTimeoutMillis.takeIf { it > 0 }?.toLong()?.coerceAtMost(AUTH_READ_TIMEOUT_MS)
            ?: AUTH_READ_TIMEOUT_MS
        val wsBaseClient = client.newBuilder()
            .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
            .readTimeout(readMs, TimeUnit.MILLISECONDS)
            .writeTimeout(readMs, TimeUnit.MILLISECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()

        val socket = HermesSessionSocket(
            base = base,
            token = cleanToken,
            calls = http,
            ticketTimeoutMs = AUTH_CALL_TIMEOUT_MS,
            connectTimeoutMs = AUTH_CALL_TIMEOUT_MS,
            attachmentSocket = HermesAttachmentSocket(wsBaseClient),
        )
        try {
            socket.connect()
            Unit
        } catch (e: IOException) {
            throw wrapNetworkError("连接 Hermes WebSocket 失败", e)
        } finally {
            socket.close()
        }
    }

    /**
     * 获取当前可用的会话令牌：
     * - 内存中已有对应服务器地址与账号的会话令牌时直接复用；
     * - 首次启动（无内存令牌）或令牌被服务端拒绝（传入 [rejectedToken]）时，按 provider 单飞使用本地加密账密静默重登一次。
     */
    suspend fun resolveSessionToken(
        store: HermesCredentialStore,
        provider: ProviderSetting.Hermes,
        client: OkHttpClient,
        rejectedToken: String? = null,
    ): String? {
        val providerId = provider.id.toString()
        val cred = store.load(providerId)
        if (cred == null) {
            return if (rejectedToken == null) provider.apiKey.trim().takeIf { it.isNotBlank() } else null
        }
        val base = requireValidBaseUrl(provider.baseUrl)
        val cached = store.getCachedSessionToken(providerId, base, cred.username)
        if (cached != null && (rejectedToken == null || cached != rejectedToken)) {
            return cached
        }

        val lock = loginLocks.computeIfAbsent(providerId) { Mutex() }
        return lock.withLock {
            val latest = store.load(providerId) ?: return@withLock null
            val currentCached = store.getCachedSessionToken(providerId, base, latest.username)
            if (currentCached != null && (rejectedToken == null || currentCached != rejectedToken)) {
                return@withLock currentCached
            }
            if (rejectedToken != null) {
                store.invalidateCachedSessionToken(providerId, rejectedToken)
            }
            val login = loginWithPassword(
                baseUrl = base,
                username = latest.username,
                password = latest.password,
                client = client,
            )
            store.putCachedSessionToken(providerId, base, latest.username, login.sessionToken)
            login.sessionToken
        }
    }

    internal fun extractCookieValue(setCookieHeaders: List<String>, bareName: String): String? {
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
                return value
            }
        }
        return null
    }

    private fun parseBasicTokenSub(token: String): String? = runCatching {
        val padded = token + "=".repeat((4 - token.length % 4) % 4)
        val blob = Base64.getUrlDecoder().decode(padded)
        if (blob.size <= 32) return null
        val jsonPart = blob.copyOfRange(0, blob.size - 32).toString(Charsets.UTF_8)
        (json.parseToJsonElement(jsonPart) as? JsonObject)?.string("sub")
    }.getOrNull()

    private fun mapPasswordLoginFailure(code: Int, body: String): IOException {
        val detail = extractErrorDetail(body)
        return when (code) {
            401 -> HermesAuthException("用户名或密码错误（HTTP 401）")
            403 -> HermesAuthException(detail ?: "服务端拒绝账号密码登录（HTTP 403）")
            404 -> HermesServerException(code, "该服务器未启用账号密码登录（HTTP 404）")
            429 -> HermesServerException(code, "登录尝试过于频繁，请稍后再试（HTTP 429）")
            503 -> HermesServerException(code, "认证服务暂时不可达（HTTP 503）")
            else -> HermesServerException(code, detail?.let { "登录失败（HTTP $code）：$it" } ?: "登录失败：HTTP $code")
        }
    }

    private fun requireValidBaseUrl(raw: String): String {
        val normalized = raw.trim().trimEnd('/')
        if (!isValidServerUrl(normalized)) {
            throw IOException("无效的 Hermes 服务器地址，请输入 http:// 或 https:// 地址")
        }
        return normalized
    }

    private fun extractErrorDetail(body: String): String? = runCatching {
        val obj = json.parseToJsonElement(body) as? JsonObject ?: return null
        obj.string("detail") ?: obj.string("error_description") ?: obj.string("message") ?: obj.string("error")
    }.getOrNull()

    private fun wrapNetworkError(prefix: String, e: IOException): IOException = when (e) {
        is HermesAuthException -> e
        is HermesServerException -> e
        is SocketTimeoutException -> IOException("$prefix：连接超时，请检查服务器地址和网络", e)
        is UnknownHostException -> IOException("$prefix：无法解析服务器域名，请检查地址和网络", e)
        is ConnectException -> IOException("$prefix：服务器不可达或拒绝连接，请检查地址和网络", e)
        is SSLException -> IOException("$prefix：HTTPS 证书校验失败，请检查地址和证书配置", e)
        else -> e
    }
}
