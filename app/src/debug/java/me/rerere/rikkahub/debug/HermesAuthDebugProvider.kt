package me.rerere.rikkahub.debug

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAuthClient
import me.rerere.ai.provider.providers.hermes.HermesAuthCredential
import me.rerere.ai.provider.providers.hermes.HermesAuthMethod
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.hermes.HermesAuthManager
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koin.core.context.GlobalContext
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Debug-only ContentProvider that allows `adb shell` (UID 2000 / root / self) to:
 * - list configured Hermes providers (redacted, no secrets),
 * - probe gateway reachability from inside the emulator over `adb reverse`,
 * - stream a Hermes credential payload over `adb shell content write` stdin (zero argv, zero disk)
 *   into [HermesCredentialStore] (Android Keystore AES-256-GCM) and sync [SettingsStore],
 * - read back sanitized import status via `adb shell content read`.
 *
 * Registered only in `app/src/debug/AndroidManifest.xml`; never packaged in release builds.
 */
class HermesAuthDebugProvider : ContentProvider() {

    @Serializable
    private data class ImportPayload(
        val providerId: String = "",
        val accessToken: String = "",
        val refreshToken: String = "",
        val expiresAtSeconds: Long = 0L,
        val authMethod: String = HermesAuthMethod.PASSWORD.name,
        val providerName: String = "basic",
        val userId: String = "",
        val username: String = "",
        val verify: Boolean = true,
        val verifyBaseUrl: String = "",
        val updateBaseUrl: Boolean = false,
    )

    @Serializable
    private data class ImportStatus(
        val ok: Boolean,
        val providerId: String = "",
        val providerDisplayName: String = "",
        val authMethod: String = "",
        val userId: String = "",
        val canAutoRefresh: Boolean = false,
        val expiresAtSeconds: Long = 0L,
        val verified: Boolean = false,
        val statusTitle: String = "",
        val statusSubtitle: String = "",
        val error: String = "",
    )

    @Serializable
    private data class ProviderSummary(
        val id: String,
        val name: String,
        val enabled: Boolean,
        val baseUrl: String,
        val username: String,
        val loggedIn: Boolean,
        val authMethod: String,
        val canAutoRefresh: Boolean,
        val requiresReauth: Boolean = false,
        val issuedAtSeconds: Long = 0L,
        val expiresAtSeconds: Long = 0L,
        val expiresInSeconds: Long = 0L,
        val tokenFingerprint: String = "",
        val statusTitle: String,
        val statusSubtitle: String,
    )

    @Serializable
    private data class ProvidersResponse(
        val ok: Boolean,
        val providers: List<ProviderSummary> = emptyList(),
        val error: String = "",
    )

    @Serializable
    private data class ProbeResponse(
        val ok: Boolean,
        val providerId: String = "",
        val baseUrl: String = "",
        val healthCode: Int = 0,
        val authRequired: Boolean = true,
        val supportsPassword: Boolean = false,
        val supportsNativePkce: Boolean = false,
        val passwordProviderName: String = "",
        val version: String = "",
        val error: String = "",
    )

    private class InFlightImport {
        val latch = CountDownLatch(1)
        @Volatile
        var status: ImportStatus = ImportStatus(ok = false, error = "导入尚未完成")
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val executor = Executors.newCachedThreadPool()
    private val lastImport = AtomicReference<InFlightImport?>(null)

    /** Dedicated HTTP client with zero logging interceptors so tokens never touch logcat. */
    private val noLogClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        enforceShellOrSelf()
        val appContext = requireAppContext()
        val path = uri.path.orEmpty().trim('/')
        return when {
            path == "credential" && mode.contains('w') -> openCredentialWritePipe(appContext)
            path == "status" && !mode.contains('w') -> {
                val wait = uri.getQueryParameter("wait") == "1"
                val status = readImportStatus(wait)
                pipeJson(json.encodeToString(status))
            }
            path == "providers" && !mode.contains('w') -> {
                val response = buildProvidersResponse(appContext)
                pipeJson(json.encodeToString(response))
            }
            path == "probe" && !mode.contains('w') -> {
                val providerId = uri.getQueryParameter("providerId").orEmpty()
                val overrideUrl = uri.getQueryParameter("baseUrl").orEmpty()
                val response = runProbe(appContext, providerId, overrideUrl)
                pipeJson(json.encodeToString(response))
            }
            else -> throw FileNotFoundException("Unsupported debug auth path or mode: /$path ($mode)")
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        enforceShellOrSelf()
        val appContext = requireAppContext()
        return when (method) {
            "clear" -> {
                val result = clearCredential(appContext, arg.orEmpty())
                Bundle().apply {
                    putBoolean("ok", result.first)
                    putString("message", result.second)
                }
            }
            "expire_access_token" -> {
                val result = expireAccessTokenForTest(appContext, arg.orEmpty())
                Bundle().apply {
                    putBoolean("ok", result.first)
                    putString("message", result.second)
                }
            }
            else -> throw UnsupportedOperationException("Unsupported debug auth method: $method")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        enforceShellOrSelf()
        return null
    }

    override fun getType(uri: Uri): String {
        enforceShellOrSelf()
        return "application/json"
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        enforceShellOrSelf()
        throw UnsupportedOperationException("Use content write on /credential")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        enforceShellOrSelf()
        throw UnsupportedOperationException("Use content call --method clear")
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        enforceShellOrSelf()
        throw UnsupportedOperationException("Use content write on /credential")
    }

    private fun openCredentialWritePipe(appContext: Context): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readFd = pipe[0]
        val writeFd = pipe[1]
        val flight = InFlightImport()
        lastImport.set(flight)

        executor.execute {
            var rawBytes: ByteArray? = null
            val secretsToScrub = mutableListOf<String>()
            try {
                rawBytes = readBoundedBytes(readFd, MAX_PAYLOAD_BYTES)
                val payload = json.decodeFromString<ImportPayload>(rawBytes.toString(Charsets.UTF_8))
                if (payload.accessToken.isNotBlank()) secretsToScrub.add(payload.accessToken)
                if (payload.refreshToken.isNotBlank()) secretsToScrub.add(payload.refreshToken)
                flight.status = importCredential(appContext, payload)
            } catch (e: Throwable) {
                flight.status = ImportStatus(
                    ok = false,
                    error = sanitizeError(e.message ?: e::class.java.simpleName, secretsToScrub),
                )
            } finally {
                rawBytes?.fill(0)
                runCatching { readFd.close() }
                flight.latch.countDown()
            }
        }
        return writeFd
    }

    private fun readImportStatus(wait: Boolean): ImportStatus {
        val flight = lastImport.get() ?: return ImportStatus(ok = false, error = "尚未执行凭据导入")
        if (wait) {
            val done = flight.latch.await(IMPORT_WAIT_SECONDS, TimeUnit.SECONDS)
            if (!done) {
                return ImportStatus(ok = false, error = "等待 App 写入加密凭据超时（${IMPORT_WAIT_SECONDS}s）")
            }
        }
        return flight.status
    }

    private fun importCredential(appContext: Context, payload: ImportPayload): ImportStatus {
        val accessToken = payload.accessToken.trim()
        val refreshToken = payload.refreshToken.trim()
        if (accessToken.isBlank()) {
            return ImportStatus(ok = false, error = "导入载荷缺少 accessToken")
        }
        val method = runCatching { HermesAuthMethod.valueOf(payload.authMethod.trim()) }.getOrNull()
            ?: return ImportStatus(ok = false, error = "不支持的认证方式：${payload.authMethod}")
        if (method == HermesAuthMethod.PASSWORD && refreshToken.isBlank()) {
            return ImportStatus(ok = false, error = "密码登录凭据缺少 refreshToken")
        }

        val settingsStore = settingsStore()
        val settings = runBlocking { settingsStore.awaitLoaded() }
        val target = resolveHermesProvider(settings.providers, payload.providerId)
            ?: return ImportStatus(
                ok = false,
                error = if (payload.providerId.isBlank()) {
                    "App 中尚未配置任何 Hermes 提供商"
                } else {
                    "App 中找不到指定的 Hermes 提供商（${payload.providerId}）"
                },
            )
        val resolvedId = target.id.toString()

        var verified = false
        var verifiedUserId: String? = null
        var verifiedProvider: String? = null
        val verifyUrl = payload.verifyBaseUrl.trim().ifBlank { target.baseUrl.trim() }
        if (payload.verify) {
            if (verifyUrl.isBlank()) {
                return ImportStatus(ok = false, error = "未配置 Hermes 服务器地址，无法验证凭据")
            }
            val verification = runBlocking {
                HermesAuthClient.verifyToken(verifyUrl, accessToken, noLogClient)
            }
            if (!verification.ticketMinted) {
                return ImportStatus(ok = false, error = "网关未签发有效的 WebSocket 票据")
            }
            verified = true
            verifiedUserId = verification.userId
            verifiedProvider = verification.provider
        }

        val basicClaims = HermesAuthClient.parseBasicTokenClaims(accessToken)
        val jwtClaims = HermesAuthClient.parseJwtClaims(accessToken)
        val resolvedUserId = payload.userId.trim()
            .ifBlank { verifiedUserId.orEmpty().trim() }
            .ifBlank { payload.username.trim() }
            .ifBlank { basicClaims?.sub.orEmpty() }
            .ifBlank { jwtClaims?.displayUser.orEmpty() }
        val resolvedProviderName = payload.providerName.trim()
            .ifBlank { verifiedProvider.orEmpty().trim() }
            .ifBlank { "basic" }
        val resolvedExpiresAt = payload.expiresAtSeconds
            .takeIf { it > 0L }
            ?: basicClaims?.exp
            ?: jwtClaims?.exp
            ?: 0L

        val now = System.currentTimeMillis() / 1000L
        val resolvedIssuedAt = basicClaims?.iat ?: jwtClaims?.iat ?: now
        val resolvedExpiresIn = if (resolvedExpiresAt > resolvedIssuedAt) resolvedExpiresAt - resolvedIssuedAt else 0L

        val credential = HermesAuthCredential(
            accessToken = accessToken,
            refreshToken = refreshToken,
            issuedAtSeconds = resolvedIssuedAt,
            expiresAtSeconds = resolvedExpiresAt,
            expiresInSeconds = resolvedExpiresIn,
            authMethod = method,
            providerName = resolvedProviderName,
            userId = resolvedUserId,
        )

        val store = HermesCredentialStore.forContext(appContext)
        store.save(resolvedId, credential)

        // Confirm Android Keystore AES-GCM round-trip decryption succeeds immediately.
        val loaded = store.load(resolvedId)
            ?: return ImportStatus(ok = false, error = "凭据写入后 Keystore 解密回读失败")
        if (loaded.accessToken != credential.accessToken || loaded.refreshToken != credential.refreshToken) {
            return ImportStatus(ok = false, error = "凭据写入后回读校验不一致")
        }

        val newBaseUrl = if (payload.updateBaseUrl && verifyUrl.isNotBlank()) verifyUrl else target.baseUrl
        runBlocking {
            settingsStore.update { old ->
                old.copy(
                    providers = old.providers.map { p ->
                        if (p.id == target.id && p is ProviderSetting.Hermes) {
                            p.copy(
                                baseUrl = newBaseUrl,
                                apiKey = "",
                            )
                        } else {
                            p
                        }
                    },
                )
            }
        }
        HermesAuthManager.clearMessage(resolvedId)

        val (title, subtitle) = HermesAuthManager.describeCredential(loaded, "")
        return ImportStatus(
            ok = true,
            providerId = resolvedId,
            providerDisplayName = target.name,
            authMethod = loaded.authMethod.name,
            userId = loaded.userId,
            canAutoRefresh = loaded.canAutoRefresh,
            expiresAtSeconds = loaded.expiresAtSeconds,
            verified = verified,
            statusTitle = title,
            statusSubtitle = subtitle,
        )
    }

    private fun buildProvidersResponse(appContext: Context): ProvidersResponse = runCatching {
        val settings = runBlocking { settingsStore().awaitLoaded() }
        val store = HermesCredentialStore.forContext(appContext)
        val rows = settings.providers.filterIsInstance<ProviderSetting.Hermes>().map { p ->
            val pid = p.id.toString()
            val cred = store.load(pid)
            val (title, subtitle) = HermesAuthManager.describeCredential(cred, p.apiKey)
            ProviderSummary(
                id = pid,
                name = p.name,
                enabled = p.enabled,
                baseUrl = p.baseUrl,
                username = cred?.userId.orEmpty(),
                loggedIn = cred != null && !cred.requiresReauth,
                authMethod = cred?.authMethod?.name.orEmpty(),
                canAutoRefresh = cred?.canAutoRefresh == true,
                requiresReauth = cred?.requiresReauth == true,
                issuedAtSeconds = cred?.issuedAtSeconds ?: 0L,
                expiresAtSeconds = cred?.expiresAtSeconds ?: 0L,
                expiresInSeconds = cred?.expiresInSeconds ?: 0L,
                tokenFingerprint = cred?.accessToken?.takeIf { it.isNotBlank() }?.let(::sha256Short).orEmpty(),
                statusTitle = title,
                statusSubtitle = subtitle,
            )
        }
        ProvidersResponse(ok = true, providers = rows)
    }.getOrElse { e ->
        ProvidersResponse(ok = false, error = sanitizeError(e.message ?: "读取提供商配置失败", emptyList()))
    }

    private fun runProbe(appContext: Context, providerId: String, overrideUrl: String): ProbeResponse = runCatching {
        val settings = runBlocking { settingsStore().awaitLoaded() }
        val target = resolveHermesProvider(settings.providers, providerId)
        val rawUrl = overrideUrl.trim().ifBlank { target?.baseUrl?.trim().orEmpty() }.trimEnd('/')
        if (rawUrl.isBlank()) {
            return ProbeResponse(ok = false, error = "未找到可用的 Hermes 服务器地址")
        }
        val healthCode = noLogClient.newCall(
            Request.Builder().url("$rawUrl/api/health").get().build(),
        ).execute().use { it.code }
        if (healthCode !in 200..299) {
            return ProbeResponse(
                ok = false,
                providerId = target?.id?.toString().orEmpty(),
                baseUrl = rawUrl,
                healthCode = healthCode,
                error = "模拟器访问 $rawUrl/api/health 返回 HTTP $healthCode",
            )
        }
        val discovery = runBlocking { HermesAuthClient.discover(rawUrl, noLogClient) }
        ProbeResponse(
            ok = true,
            providerId = target?.id?.toString().orEmpty(),
            baseUrl = rawUrl,
            healthCode = healthCode,
            authRequired = discovery.authRequired,
            supportsPassword = discovery.supportsPassword,
            supportsNativePkce = discovery.supportsNativePkce,
            passwordProviderName = discovery.passwordProviderName,
            version = discovery.version.orEmpty(),
        )
    }.getOrElse { e ->
        ProbeResponse(
            ok = false,
            error = sanitizeError(e.message ?: "模拟器经 adb reverse 探测网关失败", emptyList()),
        )
    }

    private fun clearCredential(appContext: Context, providerId: String): Pair<Boolean, String> = runCatching {
        val settingsStore = settingsStore()
        val settings = runBlocking { settingsStore.awaitLoaded() }
        val target = resolveHermesProvider(settings.providers, providerId)
            ?: return false to "未找到 Hermes 提供商"
        val resolvedId = target.id.toString()
        HermesCredentialStore.forContext(appContext).clear(resolvedId)
        runBlocking {
            settingsStore.update { old ->
                old.copy(
                    providers = old.providers.map { p ->
                        if (p.id == target.id && p is ProviderSetting.Hermes) p.copy(apiKey = "") else p
                    },
                )
            }
        }
        HermesAuthManager.clearMessage(resolvedId)
        true to "已清除本地加密凭据（$resolvedId）"
    }.getOrElse { e ->
        false to sanitizeError(e.message ?: "清除凭据失败", emptyList())
    }

    /** Debug-only helper: expire ONLY the stored access token while keeping the real refresh token intact. */
    private fun expireAccessTokenForTest(appContext: Context, providerId: String): Pair<Boolean, String> = runCatching {
        val settings = runBlocking { settingsStore().awaitLoaded() }
        val target = resolveHermesProvider(settings.providers, providerId)
            ?: return false to "未找到 Hermes 提供商"
        val resolvedId = target.id.toString()
        val store = HermesCredentialStore.forContext(appContext)
        val current = store.load(resolvedId)
            ?: return false to "当前提供商未保存加密凭据"
        if (!current.canAutoRefresh) {
            return false to "当前凭据没有可用的 refreshToken，无法测试自动续期"
        }
        val now = System.currentTimeMillis() / 1000L
        val expired = current.copy(
            accessToken = "expired-debug-access-token-$now",
            issuedAtSeconds = now - 3600L,
            expiresAtSeconds = now - 60L,
            expiresInSeconds = 3540L,
            requiresReauth = false,
            reauthReason = "",
        )
        store.save(resolvedId, expired, silent = true)
        val fp = sha256Short(expired.accessToken)
        true to "已将 accessToken 设为过期（expiresAt=${expired.expiresAtSeconds}, fp=$fp），refreshToken 保持不变"
    }.getOrElse { e ->
        false to sanitizeError(e.message ?: "设置过期令牌失败", emptyList())
    }

    private fun sha256Short(value: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.take(4).joinToString("") { "%02x".format(it) }
    }

    private fun resolveHermesProvider(providers: List<ProviderSetting>, requestedId: String): ProviderSetting.Hermes? {
        val hermesList = providers.filterIsInstance<ProviderSetting.Hermes>()
        if (requestedId.isNotBlank()) {
            return hermesList.firstOrNull { it.id.toString() == requestedId.trim() }
        }
        return hermesList.firstOrNull { it.enabled } ?: hermesList.firstOrNull()
    }

    private fun pipeJson(text: String): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readFd = pipe[0]
        val writeFd = pipe[1]
        executor.execute {
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(writeFd).use { out ->
                    out.write(text.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        }
        return readFd
    }

    private fun readBoundedBytes(fd: ParcelFileDescriptor, limitBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > limitBytes) {
                        throw IOException("导入载荷超过大小限制")
                    }
                    out.write(buf, 0, n)
                }
            }
        } finally {
            buf.fill(0)
        }
        return out.toByteArray()
    }

    private fun sanitizeError(message: String, secrets: List<String>): String {
        var clean = message.replace('\n', ' ').replace('\r', ' ').trim()
        for (secret in secrets) {
            if (secret.length >= 4 && clean.contains(secret)) {
                clean = clean.replace(secret, "[REDACTED]")
            }
        }
        // Also scrub Bearer / token patterns defensively.
        clean = BEARER_REGEX.replace(clean, "Bearer [REDACTED]")
        return clean.take(240).ifBlank { "未知错误" }
    }

    private fun settingsStore(): SettingsStore = GlobalContext.get().get()

    private fun requireAppContext(): Context =
        context?.applicationContext ?: throw IllegalStateException("ContentProvider context unavailable")

    private fun enforceShellOrSelf() {
        val uid = Binder.getCallingUid()
        if (uid != Process.SHELL_UID && uid != Process.ROOT_UID && uid != Process.myUid()) {
            throw SecurityException("HermesAuthDebugProvider is restricted to adb shell / root / self")
        }
    }

    companion object {
        private const val MAX_PAYLOAD_BYTES = 64 * 1024
        private const val IMPORT_WAIT_SECONDS = 35L
        private val BEARER_REGEX = Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+")
    }
}
