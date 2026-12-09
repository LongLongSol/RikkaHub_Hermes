package me.rerere.rikkahub.data.hermes.auth

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAuthClient
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.hermes.HERMES_DEFAULT_PROFILE_KEY
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.koin.core.context.GlobalContext
import java.io.Closeable
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException

private const val TAG = "HermesPkceAuth"

/**
 * RFC 8252 原生应用浏览器授权（OAuth 2.0 + PKCE S256 + loopback `127.0.0.1` 随机端口回调）。
 *
 * 对外提供三项核心能力：
 * 1. **拿到可用 token**：
 *    - 引导阶段：[authorizeInBrowser] 打开浏览器完成 PKCE 授权并换取 token；
 *    - 运行阶段：[getValidAccessToken] 读取本地加密 token，过期时自动用 `refresh_token` 刷新。
 * 2. **刷新**：[refresh] 使用已存 `refresh_token` 向 `/auth/native/refresh` 续期并写回本地加密存储。
 * 3. **登出**：[logout] 清除本地加密 token 及关联的运行时访问令牌。
 */
object HermesPkceAuth {
    private const val AUTHORIZE_PATH = "auth/native/authorize"
    private const val TOKEN_PATH = "auth/native/token"
    private const val REFRESH_PATH = "auth/native/refresh"
    private const val CODE_VERIFIER_BYTES = 64
    private const val STATE_BYTES = 32
    private const val DEFAULT_CALLBACK_TIMEOUT_MS = 120_000L
    const val WEBVIEW_LOOPBACK_TIMEOUT_MS = 600_000L
    private const val HTTP_CONNECT_TIMEOUT_MS = 10_000L
    private const val HTTP_READ_TIMEOUT_MS = 15_000L
    private const val HTTP_CALL_TIMEOUT_MS = 20_000L
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val secureRandom = SecureRandom()
    private val json = Json { ignoreUnknownKeys = true }
    private val refreshLocks = ConcurrentHashMap<String, Mutex>()
    private val expiryFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.getDefault())

    // ---- 单一真相源响应式查询（供引导页、网络设置页、会话同步统一读取） ----

    private val _activeLoopbackPort = MutableStateFlow<Int?>(null)

    /** 当前正在监听的本机 loopback 回调端口（无活跃授权时为 `null`，供引导页/诊断小字展示）。 */
    val activeLoopbackPort: StateFlow<Int?> = _activeLoopbackPort.asStateFlow()

    private val _activeLoopbackConnectionCount = MutableStateFlow(0)

    /** 当前活跃回环监听器已收到的连接计数（供内嵌页标题栏与等待态诊断小字展示）。 */
    val activeLoopbackConnectionCount: StateFlow<Int> = _activeLoopbackConnectionCount.asStateFlow()

    /** 可注入的端口变化钩子（绑定端口时回调端口号，释放关闭时回调 `null`）。 */
    @Volatile
    var onLoopbackPortChanged: ((Int?) -> Unit)? = null

    private fun notifyLoopbackPortChanged(port: Int?) {
        _activeLoopbackPort.value = port
        if (port == null) {
            _activeLoopbackConnectionCount.value = 0
        }
        runCatching { onLoopbackPortChanged?.invoke(port) }
    }

    /** 订阅 Hermes PKCE 登录态单一真相源（Compose 中用 `collectAsStateWithLifecycle()` 订阅）。 */
    fun authState(context: Context): StateFlow<HermesAuthSessionSnapshot> =
        HermesPkceTokenStore.forContext(context).sessionState

    /**
     * 基于单一真相源快照、当前设置与主 Hermes 提供商，统一计算登录态、展示身份与令牌到期时间。
     * - 身份优先级：令牌中的 `username`/`sub` → 当前绑定助手的非默认 `hermesProfileName` → `null`（UI 仅显示「已连接」+ 地址）。
     */
    fun resolveAuthStatus(
        snapshot: HermesAuthSessionSnapshot,
        settings: Settings,
        provider: ProviderSetting.Hermes?,
        nowMs: Long = System.currentTimeMillis(),
    ): HermesResolvedAuthStatus {
        val providerIdStr = provider?.id?.toString()
        val token = snapshot.tokenFor(providerIdStr)
        val resolvedProviderId = providerIdStr ?: snapshot.activeProviderId
        val boundProfileName = resolveBoundProfileName(settings, provider)

        if (token != null && token.isUsable) {
            val identity = token.username?.trim()?.takeIf { it.isNotEmpty() }
                ?: token.userId?.trim()?.takeIf { it.isNotEmpty() }
                ?: boundProfileName
            val url = token.baseUrl.ifBlank { provider?.baseUrl.orEmpty() }.trim()
            return HermesResolvedAuthStatus(
                isLoggedIn = true,
                isLegacyFallback = false,
                providerId = resolvedProviderId,
                baseUrl = url,
                displayIdentity = identity,
                expiresAtEpochMs = token.expiresAtEpochMs,
                isExpired = token.isExpired(nowMs = nowMs),
                hasRefreshToken = !token.refreshToken.isNullOrBlank(),
            )
        }

        // 兼容老版本升级后遗留的 apiKey 令牌（仅作只读兜底展示，引导与网络页重登均走 PKCE）
        val legacyToken = provider?.takeIf { it.enabled && it.baseUrl.isNotBlank() && it.apiKey.isNotBlank() }
        if (legacyToken != null) {
            return HermesResolvedAuthStatus(
                isLoggedIn = true,
                isLegacyFallback = true,
                providerId = legacyToken.id.toString(),
                baseUrl = legacyToken.baseUrl.trim(),
                displayIdentity = boundProfileName,
                expiresAtEpochMs = null,
                isExpired = false,
                hasRefreshToken = false,
            )
        }

        return HermesResolvedAuthStatus(
            isLoggedIn = false,
            isLegacyFallback = false,
            providerId = resolvedProviderId,
            baseUrl = provider?.baseUrl?.trim().orEmpty(),
            displayIdentity = null,
            expiresAtEpochMs = null,
            isExpired = false,
            hasRefreshToken = false,
        )
    }

    /** 将 `expiresAtEpochMs` 格式化为本地时区可读时间（`yyyy-MM-dd HH:mm`）。 */
    fun formatTokenExpiry(expiresAtEpochMs: Long?): String? {
        val ms = expiresAtEpochMs ?: return null
        return runCatching {
            Instant.ofEpochMilli(ms)
                .atZone(ZoneId.systemDefault())
                .format(expiryFormatter)
        }.getOrNull()
    }

    private fun resolveBoundProfileName(
        settings: Settings,
        provider: ProviderSetting.Hermes?,
    ): String? {
        val targetId = provider?.id ?: return null
        val current = settings.assistants.find { it.id == settings.assistantId }
            ?: settings.assistants.firstOrNull()
        val candidate = current?.takeIf { it.hermesProviderId == targetId }
            ?: settings.assistants.firstOrNull { it.hermesProviderId == targetId }
        val profile = candidate?.hermesProfileName?.trim().orEmpty()
        return profile.takeIf {
            it.isNotEmpty() && !it.equals(HERMES_DEFAULT_PROFILE_KEY, ignoreCase = true)
        }
    }

    // ---- RFC 7636 / RFC 8252 协议原语 ----

    /** 第 1 步（PKCE）：生成 43–128 字符长度的随机 `code_verifier`（64 字节 -> 86 字符）。 */
    fun generateCodeVerifier(): String {
        val bytes = ByteArray(CODE_VERIFIER_BYTES)
        secureRandom.nextBytes(bytes)
        return base64UrlNoPad(bytes)
    }

    /** 第 1 步（PKCE）：按 `S256` 计算 `code_challenge = base64url(SHA256(verifier))`。 */
    fun deriveCodeChallenge(codeVerifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        return base64UrlNoPad(digest)
    }

    /** 第 1 步（CSRF 防护）：生成随机 `state`。 */
    fun generateState(): String {
        val bytes = ByteArray(STATE_BYTES)
        secureRandom.nextBytes(bytes)
        return base64UrlNoPad(bytes)
    }

    /** 第 3 步：拼接 `{gateway}/auth/native/authorize` 授权地址。 */
    fun buildAuthorizeUrl(
        baseUrl: String,
        codeChallenge: String,
        state: String,
        redirectUri: String,
    ): String? {
        val normalized = baseUrl.trim().trimEnd('/')
        val baseHttpUrl = normalized.toHttpUrlOrNull() ?: return null
        return baseHttpUrl.newBuilder()
            .addPathSegments(AUTHORIZE_PATH)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("code_challenge", codeChallenge)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("state", state)
            .addQueryParameter("redirect_uri", redirectUri)
            .build()
            .toString()
    }

    /**
     * 第 3 步：拉起浏览器打开授权页。
     * 优先使用 `CustomTabsIntent`，不可用时降级为系统默认浏览器 `Intent.ACTION_VIEW`。
     */
    fun launchAuthorizationBrowser(context: Context, authorizeUrl: String): Result<Unit> = runCatching {
        val uri = authorizeUrl.toUri()
        val customTabsLaunched = runCatching {
            val customTabsIntent = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .build()
            if (context !is Activity) {
                customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            customTabsIntent.launchUrl(context, uri)
        }.isSuccess

        if (!customTabsLaunched) {
            val fallbackIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(fallbackIntent)
        }
    }

    // ---- 对外能力 1：拿到可用 token（浏览器授权 + 运行时读取/自动刷新） ----

    /**
     * 启动一次 PKCE 授权会话（应用内 WebView 通道与外部浏览器通道共用）：
     * 校验网关地址 → 生成 PKCE/state → 绑定本机 `127.0.0.1` 随机端口监听器 → 构造 `authorizeUrl`。
     * 调用方必须在使用完毕或取消时调用 [HermesPkceAuthSession.close] 释放端口。
     */
    suspend fun startAuthorizationSession(baseUrl: String): HermesPkceSessionStartResult {
        val normalizedUrl = baseUrl.trim().trimEnd('/')
        if (normalizedUrl.isBlank() || !HermesAuthClient.isValidServerUrl(normalizedUrl)) {
            return HermesPkceSessionStartResult.Failure(
                HermesPkceAuthResult.Failure(
                    reason = HermesPkceErrorReason.INVALID_URL,
                    message = "服务器地址格式不合法，请以 http:// 或 https:// 开头",
                ),
            )
        }

        val codeVerifier = generateCodeVerifier()
        val codeChallenge = deriveCodeChallenge(codeVerifier)
        val expectedState = generateState()
        val boundPortRef = AtomicInteger(0)

        val listener = try {
            withContext(Dispatchers.IO) {
                HermesLoopbackListener.bindRandomPort(
                    onPortBound = { port -> boundPortRef.set(port) },
                    onConnectionAccepted = { count ->
                        val port = boundPortRef.get()
                        if (port > 0 && _activeLoopbackPort.value == port) {
                            _activeLoopbackConnectionCount.value = count
                        }
                    },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to bind loopback callback port", e)
            return HermesPkceSessionStartResult.Failure(
                HermesPkceAuthResult.Failure(
                    reason = HermesPkceErrorReason.NETWORK_ERROR,
                    message = "无法启动本地回调监听端口",
                    detail = e.message,
                ),
            )
        }

        val authorizeUrl = buildAuthorizeUrl(
            baseUrl = normalizedUrl,
            codeChallenge = codeChallenge,
            state = expectedState,
            redirectUri = listener.redirectUri,
        )
        if (authorizeUrl == null) {
            listener.close()
            return HermesPkceSessionStartResult.Failure(
                HermesPkceAuthResult.Failure(
                    reason = HermesPkceErrorReason.INVALID_URL,
                    message = "无法构造授权地址，请检查网关 URL",
                ),
            )
        }

        _activeLoopbackConnectionCount.value = 0
        notifyLoopbackPortChanged(listener.port)

        val session = HermesPkceAuthSession(
            baseUrl = normalizedUrl,
            authorizeUrl = authorizeUrl,
            redirectUri = listener.redirectUri,
            loopbackPort = listener.port,
            expectedState = expectedState,
            codeVerifier = codeVerifier,
            listener = listener,
            onClosed = { port ->
                if (_activeLoopbackPort.compareAndSet(port, null)) {
                    _activeLoopbackConnectionCount.value = 0
                    runCatching { onLoopbackPortChanged?.invoke(null) }
                }
            },
        )
        return HermesPkceSessionStartResult.Ready(session)
    }

    /**
     * 应用内 WebView 拦截与外部浏览器回环回调共用的唯一换码入口：
     * 先校验 error → 严格校验 state → 校验 code 非空 → 调用 [exchangeAuthorizationCode] 换取令牌。
     */
    suspend fun completeAuthorizationCallback(
        baseUrl: String,
        code: String?,
        state: String?,
        codeVerifier: String,
        expectedState: String,
        error: String? = null,
        errorDescription: String? = null,
        httpClient: OkHttpClient = GlobalContext.get().get(),
    ): HermesPkceAuthResult {
        val normalizedUrl = baseUrl.trim().trimEnd('/')
        if (normalizedUrl.isBlank() || !HermesAuthClient.isValidServerUrl(normalizedUrl)) {
            return HermesPkceAuthResult.Failure(
                reason = HermesPkceErrorReason.INVALID_URL,
                message = "服务器地址格式不合法，请以 http:// 或 https:// 开头",
            )
        }

        // 先校验 error，再严格校验 state，再校验 code
        if (!error.isNullOrBlank()) {
            val detail = listOfNotNull(error, errorDescription).joinToString(": ")
            return HermesPkceAuthResult.Failure(
                reason = HermesPkceErrorReason.CALLBACK_ERROR,
                message = formatCallbackErrorMessage(error, errorDescription),
                detail = detail.takeIf { it.isNotBlank() },
            )
        }

        if (state != expectedState) {
            return HermesPkceAuthResult.Failure(
                reason = HermesPkceErrorReason.STATE_MISMATCH,
                message = "授权状态校验失败（state 不匹配），请重试",
            )
        }

        val cleanCode = code?.takeIf { it.isNotBlank() }
        if (cleanCode == null) {
            return HermesPkceAuthResult.Failure(
                reason = HermesPkceErrorReason.CALLBACK_ERROR,
                message = "浏览器回调未携带授权码，请重试",
            )
        }

        // POST /auth/native/token 换取 access_token / refresh_token / expires_at
        return exchangeAuthorizationCode(
            baseUrl = normalizedUrl,
            code = cleanCode,
            codeVerifier = codeVerifier,
            httpClient = httpClient,
        )
    }

    /**
     * 执行完整 RFC 8252 浏览器 PKCE 授权：
     * 复用 [startAuthorizationSession] 起 `127.0.0.1` 随机端口单次监听 → 拉起浏览器 → 等回调 →
     * 调用 [completeAuthorizationCallback] 校验 `state` 并换取 token。
     *
     * 无论成功、失败、超时、无 provider 404 或用户直接返回，都会立即关闭监听端口，绝不滞留。
     */
    suspend fun authorizeInBrowser(
        context: Context,
        baseUrl: String,
        httpClient: OkHttpClient = GlobalContext.get().get(),
        timeoutMs: Long = DEFAULT_CALLBACK_TIMEOUT_MS,
        onBrowserLaunched: () -> Unit = {},
    ): HermesPkceAuthResult {
        val session = when (val started = startAuthorizationSession(baseUrl)) {
            is HermesPkceSessionStartResult.Ready -> started.session
            is HermesPkceSessionStartResult.Failure -> return started.failure
        }

        return session.use { activeSession ->
            val launchResult = withContext(Dispatchers.Main.immediate) {
                launchAuthorizationBrowser(context, activeSession.authorizeUrl)
            }
            if (launchResult.isFailure) {
                Log.w(TAG, "Failed to launch browser for PKCE auth", launchResult.exceptionOrNull())
                return@use HermesPkceAuthResult.Failure(
                    reason = HermesPkceErrorReason.BROWSER_UNAVAILABLE,
                    message = "无法打开系统浏览器，请确认设备已安装浏览器应用",
                    detail = launchResult.exceptionOrNull()?.message,
                )
            }
            onBrowserLaunched()

            val payload = try {
                activeSession.awaitLoopbackCallback(timeoutMs = timeoutMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Loopback callback listener failed", e)
                return@use HermesPkceAuthResult.Failure(
                    reason = HermesPkceErrorReason.NETWORK_ERROR,
                    message = "等待浏览器授权回调失败",
                    detail = e.message,
                )
            }

            if (payload == null) {
                return@use HermesPkceAuthResult.Failure(
                    reason = HermesPkceErrorReason.TIMEOUT,
                    message = "浏览器授权超时，请重新获取登录凭据",
                )
            }

            activeSession.completeCallback(
                code = payload.code,
                state = payload.state,
                error = payload.error,
                errorDescription = payload.errorDescription,
                httpClient = httpClient,
            )
        }
    }

    /**
     * 运行时获取可用 token：
     * - 本地加密存储中有未过期 `access_token` 时直接返回；
     * - 若已临近或超过 `expires_at` 且存在 `refresh_token`，按 provider 单飞自动刷新后返回。
     */
    suspend fun getValidAccessToken(
        context: Context,
        providerId: String,
        httpClient: OkHttpClient = GlobalContext.get().get(),
        settingsStore: SettingsStore? = resolveSettingsStoreOrNull(),
        forceRefresh: Boolean = false,
    ): HermesPkceAuthResult {
        val store = HermesPkceTokenStore.forContext(context)
        val stored = store.load(providerId)
            ?: return HermesPkceAuthResult.Failure(
                reason = HermesPkceErrorReason.REFRESH_FAILED,
                message = "本地未找到已保存的登录凭据，请重新授权",
            )

        if (!forceRefresh && !stored.isExpired()) {
            return HermesPkceAuthResult.Success(stored)
        }

        if (stored.refreshToken.isNullOrBlank()) {
            return if (!forceRefresh) {
                // 服务端未下发 refresh_token 时仍交回现有 access_token，待服务端裁决是否有效
                HermesPkceAuthResult.Success(stored)
            } else {
                HermesPkceAuthResult.Failure(
                    reason = HermesPkceErrorReason.REFRESH_FAILED,
                    message = "登录凭据已失效且无法自动续期，请重新获取凭据",
                )
            }
        }

        return refresh(
            context = context,
            providerId = providerId,
            httpClient = httpClient,
            settingsStore = settingsStore,
        )
    }

    // ---- 对外能力 2：刷新 ----

    /**
     * 使用本地加密保存的 `refresh_token` 刷新令牌，并将新令牌写回加密存储及 `ProviderSetting.Hermes`。
     */
    suspend fun refresh(
        context: Context,
        providerId: String,
        httpClient: OkHttpClient = GlobalContext.get().get(),
        settingsStore: SettingsStore? = resolveSettingsStoreOrNull(),
    ): HermesPkceAuthResult {
        val lock = refreshLocks.computeIfAbsent(providerId) { Mutex() }
        return lock.withLock {
            val store = HermesPkceTokenStore.forContext(context)
            val current = store.load(providerId)
                ?: return@withLock HermesPkceAuthResult.Failure(
                    reason = HermesPkceErrorReason.REFRESH_FAILED,
                    message = "本地无待刷新的登录凭据",
                )
            val refreshToken = current.refreshToken?.takeIf { it.isNotBlank() }
                ?: return@withLock HermesPkceAuthResult.Failure(
                    reason = HermesPkceErrorReason.REFRESH_FAILED,
                    message = "当前凭据不支持自动刷新，请重新授权",
                )

            val refreshed = requestTokenRefresh(
                baseUrl = current.baseUrl,
                refreshToken = refreshToken,
                provider = current.provider.orEmpty(),
                fallbackUsername = current.username,
                fallbackUserId = current.userId,
                httpClient = httpClient,
            )
            if (refreshed is HermesPkceAuthResult.Success) {
                store.save(providerId, refreshed.token)
                syncProviderAccessToken(settingsStore, providerId, refreshed.token.accessToken)
            }
            refreshed
        }
    }

    // ---- 对外能力 3：登出 ----

    /**
     * 清除指定 Hermes 提供商的本地加密 PKCE 令牌（及残留的旧账密记录与运行时令牌）。
     */
    suspend fun logout(
        context: Context,
        providerId: String,
        settingsStore: SettingsStore? = resolveSettingsStoreOrNull(),
    ) {
        val appContext = context.applicationContext
        HermesPkceTokenStore.forContext(appContext).clear(providerId)
        HermesCredentialStore.forContext(appContext).clear(providerId)
        syncProviderAccessToken(settingsStore, providerId, "")
    }

    // ---- Token Endpoint 调用（换码 & 刷新） ----

    /** 第 6 步：`POST {gateway}/auth/native/token` 用授权码和 `code_verifier` 换取令牌。 */
    internal suspend fun exchangeAuthorizationCode(
        baseUrl: String,
        code: String,
        codeVerifier: String,
        httpClient: OkHttpClient,
    ): HermesPkceAuthResult {
        val jsonBody = buildJsonObject {
            put("code", code)
            put("code_verifier", codeVerifier)
        }.toString()

        return postTokenEndpoint(
            baseUrl = baseUrl,
            endpointPath = TOKEN_PATH,
            jsonBody = jsonBody,
            contentType = JSON_MEDIA_TYPE,
            fallbackRefreshToken = null,
            fallbackUsername = null,
            fallbackProvider = null,
            fallbackUserId = null,
            failureReason = HermesPkceErrorReason.TOKEN_EXCHANGE_FAILED,
            httpClient = httpClient,
        )
    }

    /** 续期：`POST {gateway}/auth/native/refresh` 用 `refresh_token` 与已存 `provider` 刷新令牌。 */
    internal suspend fun requestTokenRefresh(
        baseUrl: String,
        refreshToken: String,
        provider: String = "",
        fallbackUsername: String? = null,
        fallbackUserId: String? = null,
        httpClient: OkHttpClient,
    ): HermesPkceAuthResult {
        val normalizedProvider = provider.trim()
        val jsonBody = buildJsonObject {
            put("refresh_token", refreshToken)
            put("provider", normalizedProvider)
        }.toString()

        return postTokenEndpoint(
            baseUrl = baseUrl,
            endpointPath = REFRESH_PATH,
            jsonBody = jsonBody,
            contentType = JSON_MEDIA_TYPE,
            fallbackRefreshToken = refreshToken,
            fallbackUsername = fallbackUsername,
            fallbackProvider = normalizedProvider.takeIf { it.isNotEmpty() },
            fallbackUserId = fallbackUserId,
            failureReason = HermesPkceErrorReason.REFRESH_FAILED,
            httpClient = httpClient,
        )
    }

    private suspend fun postTokenEndpoint(
        baseUrl: String,
        endpointPath: String,
        jsonBody: String,
        contentType: MediaType = JSON_MEDIA_TYPE,
        fallbackRefreshToken: String?,
        fallbackUsername: String?,
        fallbackProvider: String?,
        fallbackUserId: String?,
        failureReason: HermesPkceErrorReason,
        httpClient: OkHttpClient,
    ): HermesPkceAuthResult = withContext(Dispatchers.IO) {
        val normalized = baseUrl.trim().trimEnd('/')
        val tokenUrl = normalized.toHttpUrlOrNull()
            ?.newBuilder()
            ?.addPathSegments(endpointPath)
            ?.build()
            ?: return@withContext HermesPkceAuthResult.Failure(
                reason = HermesPkceErrorReason.INVALID_URL,
                message = "服务器地址格式不合法",
            )

        val client = buildAuthHttpClient(httpClient)
        val request = Request.Builder()
            .url(tokenUrl)
            .post(jsonBody.toRequestBody(contentType))
            .header("Accept", "application/json")
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body.string()
                if (!response.isSuccessful) {
                    val detail = if (response.code == 422) {
                        rawBody.take(180).takeIf { it.isNotBlank() }
                    } else {
                        extractErrorDetail(rawBody)
                    }
                    val readable = when (response.code) {
                        400 -> "授权码无效或已过期，请重新获取登录凭据"
                        401, 403 -> "服务端拒绝该授权凭据（HTTP ${response.code}），请重新授权"
                        404 -> "该网关未启用浏览器原生授权（HTTP 404）"
                        422 -> "请求格式与服务端不符（HTTP 422）"
                        429 -> "授权请求过于频繁，请稍后重试（HTTP 429）"
                        in 500..599 -> "服务端返回异常（HTTP ${response.code}），请稍后重试"
                        else -> "换取登录凭据失败（HTTP ${response.code}）"
                    }
                    return@withContext HermesPkceAuthResult.Failure(
                        reason = failureReason,
                        message = readable,
                        detail = detail,
                    )
                }

                val token = parseTokenResponse(
                    baseUrl = normalized,
                    body = rawBody,
                    fallbackRefreshToken = fallbackRefreshToken,
                    fallbackUsername = fallbackUsername,
                    fallbackProvider = fallbackProvider,
                    fallbackUserId = fallbackUserId,
                ) ?: return@withContext HermesPkceAuthResult.Failure(
                    reason = failureReason,
                    message = "服务端未返回有效的访问令牌",
                    detail = rawBody.take(180).takeIf { it.isNotBlank() },
                )

                HermesPkceAuthResult.Success(token)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Token endpoint request failed for $tokenUrl", e)
            HermesPkceAuthResult.Failure(
                reason = HermesPkceErrorReason.NETWORK_ERROR,
                message = mapNetworkErrorMessage(e),
                detail = e.message,
            )
        } catch (e: Throwable) {
            Log.w(TAG, "Unexpected token endpoint failure", e)
            HermesPkceAuthResult.Failure(
                reason = failureReason,
                message = "换取登录凭据时发生异常",
                detail = e.message,
            )
        }
    }

    internal fun parseTokenResponse(
        baseUrl: String,
        body: String,
        fallbackRefreshToken: String? = null,
        fallbackUsername: String? = null,
        fallbackProvider: String? = null,
        fallbackUserId: String? = null,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): HermesPkceToken? {
        val obj = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        val accessToken = obj.stringField("access_token")
            ?: obj.stringField("session_token")
            ?: obj.stringField("token")
            ?: return null

        val refreshToken = obj.stringField("refresh_token") ?: fallbackRefreshToken
        val expiresAtEpochMs = parseExpiresAtMs(obj, nowEpochMs)
        val provider = obj.stringField("provider") ?: fallbackProvider
        val userId = obj.stringField("user_id") ?: fallbackUserId
        val username = obj.stringField("username")
            ?: userId
            ?: obj.stringField("sub")
            ?: parseJwtOrTokenSubject(accessToken)
            ?: fallbackUsername
        val tokenType = obj.stringField("token_type") ?: "Bearer"

        return HermesPkceToken(
            baseUrl = baseUrl,
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAtEpochMs = expiresAtEpochMs,
            username = username,
            tokenType = tokenType,
            provider = provider,
            userId = userId,
        )
    }

    private fun parseExpiresAtMs(obj: JsonObject, nowEpochMs: Long): Long? {
        val rawExpiresAt = obj["expires_at"] as? JsonPrimitive
        if (rawExpiresAt != null) {
            rawExpiresAt.longOrNull?.takeIf { it > 0L }?.let { num ->
                return if (num > 10_000_000_000L) num else num * 1_000L
            }
            rawExpiresAt.doubleOrNull?.takeIf { it > 0.0 }?.let { num ->
                return if (num > 10_000_000_000.0) num.toLong() else (num * 1_000.0).toLong()
            }
            rawExpiresAt.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { iso ->
                runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()?.let { return it }
            }
        }
        val expiresIn = (obj["expires_in"] as? JsonPrimitive)?.longOrNull
        if (expiresIn != null && expiresIn > 0L) {
            return nowEpochMs + expiresIn * 1_000L
        }
        return null
    }

    private fun parseJwtOrTokenSubject(token: String): String? {
        // 标准 JWT (header.payload.sig)
        val parts = token.split('.')
        if (parts.size == 3) {
            runCatching {
                val payload = decodeBase64Url(parts[1]).toString(Charsets.UTF_8)
                val obj = json.parseToJsonElement(payload) as? JsonObject
                obj?.stringField("username") ?: obj?.stringField("sub")
            }.getOrNull()?.let { return it }
        }
        // Hermes HMAC 签名令牌（json + 32 字节摘要）
        return runCatching {
            val blob = decodeBase64Url(token)
            if (blob.size <= 32) return null
            val jsonPart = blob.copyOfRange(0, blob.size - 32).toString(Charsets.UTF_8)
            val obj = json.parseToJsonElement(jsonPart) as? JsonObject
            obj?.stringField("username") ?: obj?.stringField("sub")
        }.getOrNull()
    }

    private fun resolveSettingsStoreOrNull(): SettingsStore? =
        runCatching { GlobalContext.get().get<SettingsStore>() }.getOrNull()

    private suspend fun syncProviderAccessToken(
        settingsStore: SettingsStore?,
        providerId: String,
        accessToken: String,
    ) {
        if (settingsStore == null) return
        runCatching {
            settingsStore.update { old ->
                old.copy(
                    providers = old.providers.map { provider ->
                        if (provider is ProviderSetting.Hermes && provider.id.toString() == providerId) {
                            provider.copy(apiKey = accessToken)
                        } else {
                            provider
                        }
                    },
                )
            }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            Log.w(TAG, "Failed to sync access token to SettingsStore", e)
        }
    }

    private fun buildAuthHttpClient(base: OkHttpClient): OkHttpClient {
        val connectMs = base.connectTimeoutMillis.takeIf { it > 0 }?.toLong()?.coerceAtMost(HTTP_CONNECT_TIMEOUT_MS)
            ?: HTTP_CONNECT_TIMEOUT_MS
        val readMs = base.readTimeoutMillis.takeIf { it > 0 }?.toLong()?.coerceAtMost(HTTP_READ_TIMEOUT_MS)
            ?: HTTP_READ_TIMEOUT_MS
        val callMs = base.callTimeoutMillis.takeIf { it > 0 }?.toLong()?.coerceAtMost(HTTP_CALL_TIMEOUT_MS)
            ?: HTTP_CALL_TIMEOUT_MS
        return base.newBuilder()
            .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
            .readTimeout(readMs, TimeUnit.MILLISECONDS)
            .writeTimeout(readMs, TimeUnit.MILLISECONDS)
            .callTimeout(callMs, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun extractErrorDetail(body: String): String? = runCatching {
        val obj = json.parseToJsonElement(body) as? JsonObject ?: return null
        obj.stringField("error_description")
            ?: obj.stringField("detail")
            ?: obj.stringField("message")
            ?: obj.stringField("error")
    }.getOrNull()

    private fun formatCallbackErrorMessage(error: String, description: String?): String = when (error.lowercase()) {
        "access_denied" -> "已取消浏览器授权，请重新获取登录凭据"
        "unknown_provider", "provider_not_found" -> "服务端未配置交互式登录提供方"
        else -> description?.takeIf { it.isNotBlank() } ?: "浏览器授权返回错误：$error"
    }

    private fun mapNetworkErrorMessage(error: IOException): String = when (error) {
        is SocketTimeoutException -> "连接网关超时，请检查服务器地址与网络状态"
        is UnknownHostException -> "无法解析服务器域名，请检查地址是否正确"
        is ConnectException, is NoRouteToHostException -> "无法连接到 Hermes 服务器，请确认服务已启动"
        is SSLException -> "HTTPS 证书校验失败，请检查服务端证书配置"
        else -> "网络请求失败，请检查网络连接后重试"
    }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun base64UrlNoPad(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun decodeBase64Url(raw: String): ByteArray {
        val padded = raw + "=".repeat((4 - raw.length % 4) % 4)
        return Base64.getUrlDecoder().decode(padded)
    }
}

/**
 * 一次 PKCE 授权会话（应用内 WebView 与外部浏览器共用同一套 PKCE 参数、回环监听器与换码逻辑）。
 */
class HermesPkceAuthSession internal constructor(
    val baseUrl: String,
    val authorizeUrl: String,
    val redirectUri: String,
    val loopbackPort: Int,
    val expectedState: String,
    val codeVerifier: String,
    private val listener: HermesLoopbackListener,
    private val onClosed: (Int) -> Unit,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val callbackClaimed = AtomicBoolean(false)

    /** 本机回环地址（如 `127.0.0.1:41234`），供等待态小字与内嵌页标题栏展示。 */
    val loopbackAddress: String = "${HermesLoopbackListener.LOOPBACK_HOST}:$loopbackPort"

    /** 回环监听器已收到的连接计数 StateFlow，供内嵌页标题栏右侧实时展示。 */
    val acceptedConnectionCount: StateFlow<Int> = listener.acceptedConnectionCountFlow

    /** 原子抢占回调完成权，避免 WebView 拦截与回环监听重复触发换码。 */
    fun claimCallback(): Boolean = callbackClaimed.compareAndSet(false, true)

    internal suspend fun awaitLoopbackCallback(timeoutMs: Long): LoopbackCallbackPayload? =
        listener.awaitSingleCallback(timeoutMs = timeoutMs)

    /** 统一调用 [HermesPkceAuth.completeAuthorizationCallback] 完成 state 校验与授权码兑换。 */
    suspend fun completeCallback(
        code: String?,
        state: String?,
        error: String? = null,
        errorDescription: String? = null,
        httpClient: OkHttpClient = GlobalContext.get().get(),
    ): HermesPkceAuthResult = HermesPkceAuth.completeAuthorizationCallback(
        baseUrl = baseUrl,
        code = code,
        state = state,
        codeVerifier = codeVerifier,
        expectedState = expectedState,
        error = error,
        errorDescription = errorDescription,
        httpClient = httpClient,
    )

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            listener.close()
            onClosed(loopbackPort)
        }
    }
}

sealed interface HermesPkceSessionStartResult {
    data class Ready(val session: HermesPkceAuthSession) : HermesPkceSessionStartResult
    data class Failure(val failure: HermesPkceAuthResult.Failure) : HermesPkceSessionStartResult
}
