package me.rerere.rikkahub.data.hermes

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAuthClient
import me.rerere.ai.provider.providers.hermes.HermesAuthCredential
import me.rerere.ai.provider.providers.hermes.HermesAuthExpiredException
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.oauth.CustomTabsOAuthAuthorizationLauncher
import me.rerere.oauth.OAuthLoopbackCallbackServer
import me.rerere.rikkahub.data.datastore.SettingsStore
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import kotlin.time.Duration.Companion.minutes

private const val TAG = "HermesAuthManager"

sealed interface HermesLoginUiState {
    data object Idle : HermesLoginUiState
    data class Working(val message: String) : HermesLoginUiState
    data class WaitingBrowser(val message: String = "请在浏览器中完成登录，完成后返回应用…") : HermesLoginUiState
    data class Success(val message: String) : HermesLoginUiState
    data class Error(val message: String) : HermesLoginUiState
}

data class HermesConnectionDisplay(
    val connected: Boolean,
    val needsReauth: Boolean = false,
    val statusLabel: String,
    val accountLabel: String?,
    val detail: String,
)

/**
 * 协调 `ProviderSetting.Hermes` 的统一连接/登录流程：
 * - 只需填写服务器地址，点击「连接 / 登录」后先检查网关可达性与认证方式；
 * - 通过本地回环回调（RFC 8252 `http://127.0.0.1:<port>/callback`）打开服务端 `/auth/native/authorize` 登录页，
 *   回调换取 token 后存入 Android Keystore AES-256-GCM 加密库并验证连通性；
 * - 所有网络与系统异常一律收敛为可重试错误态，绝不崩溃进程。
 */
object HermesAuthManager {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.w(TAG, "Unhandled Hermes auth coroutine error", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private val callbackServer = OAuthLoopbackCallbackServer(
        port = 0,
        callbackPath = "/callback",
        redirectHost = "127.0.0.1",
    )
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val authorizationTimeout = 5.minutes

    private val _uiState = MutableStateFlow<Map<String, HermesLoginUiState>>(emptyMap())
    val uiState: StateFlow<Map<String, HermesLoginUiState>> = _uiState.asStateFlow()

    fun clearMessage(providerId: String) {
        setState(providerId, HermesLoginUiState.Idle)
    }

    fun cancelLogin(providerId: String) {
        activeJobs.remove(providerId)?.cancel()
        setState(providerId, HermesLoginUiState.Idle)
    }

    /**
     * 统一入口：检查服务器地址 → 打开服务端登录页（PKCE + loopback 回调）→ 换取并加密保存 token → 验证连通。
     */
    fun startConnectLogin(
        context: Context,
        provider: ProviderSetting.Hermes,
        client: OkHttpClient,
        settingsStore: SettingsStore? = null,
        onSyncedProvider: ((ProviderSetting.Hermes) -> Unit)? = null,
    ) {
        val providerId = provider.id.toString()
        val baseUrl = provider.baseUrl.trim().trimEnd('/')
        if (baseUrl.isBlank()) {
            setState(providerId, HermesLoginUiState.Error("请先填写 Hermes 服务器地址"))
            return
        }
        if (!HermesAuthClient.isValidServerUrl(baseUrl)) {
            setState(providerId, HermesLoginUiState.Error("服务器地址格式无效，请以 http:// 或 https:// 开头"))
            return
        }

        activeJobs.remove(providerId)?.cancel()
        val appContext = context.applicationContext
        val job = scope.launch {
            try {
                setState(providerId, HermesLoginUiState.Working("正在连接服务器…"))
                val cleanedProvider = provider.copy(baseUrl = baseUrl)
                persistProviderFields(settingsStore, cleanedProvider)
                notifySynced(onSyncedProvider, cleanedProvider)

                val discovery = HermesAuthClient.discover(baseUrl, client)
                if (!discovery.authRequired) {
                    setState(providerId, HermesLoginUiState.Success("服务器已连通（免登录模式）"))
                    return@launch
                }
                if (!discovery.supportsNativePkce) {
                    setState(
                        providerId,
                        HermesLoginUiState.Error("该 Hermes 服务器未启用浏览器原生登录（native_pkce），请升级或检查服务端配置"),
                    )
                    return@launch
                }

                // 为回环回调分配临时端口；前台服务不可用时平滑降级为普通回环监听，避免崩进程
                val state = HermesAuthClient.generateState()
                val session = try {
                    callbackServer.openSession(appContext, state)
                } catch (_: Exception) {
                    callbackServer.openSession(state)
                }

                try {
                    val loginReq = HermesAuthClient.createNativeLoginRequest(
                        baseUrl = baseUrl,
                        redirectUri = session.redirectUri,
                        state = state,
                    )

                    withContext(Dispatchers.Main) {
                        launchBrowser(context, appContext, loginReq.authorizeUrl)
                    }
                    setState(providerId, HermesLoginUiState.WaitingBrowser())

                    val callback = session.awaitCallback(authorizationTimeout)
                        ?: throw IOException("登录等待超时，请重试")
                    if (!callback.error.isNullOrBlank()) {
                        val detail = listOfNotNull(callback.error, callback.errorDescription)
                            .filter { it.isNotBlank() }
                            .joinToString("：")
                        throw IOException("登录未完成：$detail")
                    }
                    val code = callback.code?.takeIf { it.isNotBlank() }
                        ?: throw IOException("登录回调缺少授权码，请重试")

                    setState(providerId, HermesLoginUiState.Working("正在保存凭据并验证连通…"))
                    val rawCredential = HermesAuthClient.exchangeNativeBrokerCode(
                        baseUrl = baseUrl,
                        code = code,
                        codeVerifier = loginReq.codeVerifier,
                        client = client,
                    )
                    val verification = HermesAuthClient.verifyToken(baseUrl, rawCredential.accessToken, client)
                    val finalCredential = rawCredential.copy(
                        userId = rawCredential.userId.ifBlank { verification.userId.orEmpty() },
                        providerName = rawCredential.providerName.ifBlank { verification.provider.orEmpty() },
                    )
                    HermesCredentialStore.forContext(appContext).save(providerId, finalCredential)
                    val synced = cleanedProvider.copy(apiKey = "")
                    persistProviderFields(settingsStore, synced)
                    notifySynced(onSyncedProvider, synced)

                    val accountSuffix = finalCredential.userId.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                    setState(providerId, HermesLoginUiState.Success("已连接并验证通过$accountSuffix"))
                } finally {
                    withContext(NonCancellable) {
                        runCatching { session.close() }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Hermes connect/login failed", e)
                setState(providerId, HermesLoginUiState.Error(formatFriendlyError(e)))
            }
        }
        activeJobs[providerId] = job
        job.invokeOnCompletion { activeJobs.remove(providerId, job) }
    }

    fun verifyCurrentCredential(
        context: Context,
        provider: ProviderSetting.Hermes,
        client: OkHttpClient,
    ) {
        val providerId = provider.id.toString()
        val baseUrl = provider.baseUrl.trim().trimEnd('/')
        if (baseUrl.isBlank()) {
            setState(providerId, HermesLoginUiState.Error("请先填写 Hermes 服务器地址"))
            return
        }
        if (!HermesAuthClient.isValidServerUrl(baseUrl)) {
            setState(providerId, HermesLoginUiState.Error("服务器地址格式无效，请以 http:// 或 https:// 开头"))
            return
        }

        activeJobs.remove(providerId)?.cancel()
        val appContext = context.applicationContext
        val job = scope.launch {
            try {
                setState(providerId, HermesLoginUiState.Working("正在验证服务器连通性…"))
                val store = HermesCredentialStore.forContext(appContext)
                val token = HermesAuthClient.resolveAccessToken(store, provider, client, rejectedToken = null)
                    ?: throw HermesAuthExpiredException("尚未登录，请点击「连接 / 登录」")
                val verification = try {
                    HermesAuthClient.verifyToken(baseUrl, token, client)
                } catch (firstErr: Exception) {
                    val refreshed = HermesAuthClient.resolveAccessToken(store, provider, client, rejectedToken = token)
                    if (!refreshed.isNullOrBlank() && refreshed != token) {
                        HermesAuthClient.verifyToken(baseUrl, refreshed, client)
                    } else {
                        throw firstErr
                    }
                }
                val who = verification.userId?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                setState(providerId, HermesLoginUiState.Success("连接正常$who"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Hermes verify failed", e)
                setState(providerId, HermesLoginUiState.Error(formatFriendlyError(e)))
            }
        }
        activeJobs[providerId] = job
        job.invokeOnCompletion { activeJobs.remove(providerId, job) }
    }

    fun logout(
        context: Context,
        provider: ProviderSetting.Hermes,
        settingsStore: SettingsStore? = null,
        onSyncedProvider: ((ProviderSetting.Hermes) -> Unit)? = null,
    ) {
        val providerId = provider.id.toString()
        activeJobs.remove(providerId)?.cancel()
        HermesCredentialStore.forContext(context.applicationContext).clear(providerId)
        val updated = provider.copy(apiKey = "")
        scope.launch {
            runCatching { persistProviderFields(settingsStore, updated) }
            notifySynced(onSyncedProvider, updated)
        }
        setState(providerId, HermesLoginUiState.Idle)
    }

    fun describeConnection(credential: HermesAuthCredential?, legacyApiKey: String): HermesConnectionDisplay {
        if (credential == null) {
            if (legacyApiKey.isNotBlank()) {
                return HermesConnectionDisplay(
                    connected = true,
                    needsReauth = false,
                    statusLabel = "已连接",
                    accountLabel = null,
                    detail = "正在使用已保存的访问令牌，建议重新登录以启用加密自动续期",
                )
            }
            return HermesConnectionDisplay(
                connected = false,
                needsReauth = false,
                statusLabel = "未连接",
                accountLabel = null,
                detail = "填写服务器地址后点击「连接 / 登录」",
            )
        }
        val account = credential.userId.trim().takeIf { it.isNotBlank() }
        if (credential.requiresReauth) {
            val reason = credential.reauthReason.trim().ifBlank { HermesAuthClient.DEFAULT_REAUTH_MESSAGE }
            val detail = if (account != null) "账号 $account：$reason" else reason
            return HermesConnectionDisplay(
                connected = false,
                needsReauth = true,
                statusLabel = "未连接（需重新登录）",
                accountLabel = account,
                detail = detail,
            )
        }
        val detail = if (account != null) {
            "当前账号：$account"
        } else {
            "已通过本地 Keystore 加密保存"
        }
        return HermesConnectionDisplay(
            connected = true,
            needsReauth = false,
            statusLabel = "已连接",
            accountLabel = account,
            detail = detail,
        )
    }

    fun describeCredential(credential: HermesAuthCredential?, legacyApiKey: String): Pair<String, String> {
        val display = describeConnection(credential, legacyApiKey)
        return display.statusLabel to display.detail
    }

    internal fun formatFriendlyError(error: Throwable): String = when (error) {
        is HermesAuthExpiredException -> error.message?.takeIf { it.isNotBlank() } ?: "登录已失效，请重新点击「连接 / 登录」"
        is SocketTimeoutException -> "连接服务器超时，请检查服务器地址和网络后重试"
        is UnknownHostException -> "无法解析服务器域名，请检查服务器地址和网络后重试"
        is ConnectException -> "无法连接到 Hermes 服务器，请检查服务器地址、网络或代理后重试"
        is SSLException -> "HTTPS 证书校验失败，请检查服务器地址与证书配置"
        is ActivityNotFoundException -> "未找到可用的浏览器应用，无法打开登录页面"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "连接失败，请检查网络后重试"
    }

    private fun launchBrowser(context: Context, appContext: Context, url: String) {
        try {
            CustomTabsOAuthAuthorizationLauncher.launch(context, url)
        } catch (_: Exception) {
            val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(fallback)
            } catch (_: Exception) {
                appContext.startActivity(fallback)
            }
        }
    }

    private suspend fun notifySynced(
        callback: ((ProviderSetting.Hermes) -> Unit)?,
        updated: ProviderSetting.Hermes,
    ) {
        if (callback == null) return
        runCatching {
            withContext(Dispatchers.Main) { callback(updated) }
        }
    }

    private suspend fun persistProviderFields(settingsStore: SettingsStore?, updated: ProviderSetting.Hermes) {
        if (settingsStore == null) return
        runCatching {
            settingsStore.update { old ->
                old.copy(
                    providers = old.providers.map { p ->
                        if (p.id == updated.id && p is ProviderSetting.Hermes) {
                            p.copy(
                                baseUrl = updated.baseUrl,
                                apiKey = updated.apiKey,
                            )
                        } else {
                            p
                        }
                    },
                )
            }
        }
    }

    private fun setState(providerId: String, state: HermesLoginUiState) {
        _uiState.update { it + (providerId to state) }
    }
}
