package me.rerere.rikkahub.data.hermes

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import me.rerere.ai.provider.providers.hermes.HermesAuthException
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.rikkahub.data.datastore.SettingsStore
import okhttp3.OkHttpClient
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException

private const val TAG = "HermesAuthManager"

sealed interface HermesLoginUiState {
    data object Idle : HermesLoginUiState
    data class Working(val message: String) : HermesLoginUiState
    data class Success(val message: String) : HermesLoginUiState
    data class Error(val message: String) : HermesLoginUiState
}

data class HermesConnectionDisplay(
    val connected: Boolean,
    val statusLabel: String,
    val accountLabel: String?,
    val detail: String,
)

/**
 * 协调 `ProviderSetting.Hermes` 的账号密码登录与连接验证：
 * - 用用户名和密码请求 `/auth/password-login` 换取会话令牌；
 * - 使用会话令牌取 WS 票据并完成 `/api/ws` 连通验证；
 * - 账号密码经 Android Keystore AES-256-GCM 本地加密保存，会话令牌仅缓存于内存，下次启动或令牌失效时静默自动登录。
 */
object HermesAuthManager {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.w(TAG, "Unhandled Hermes auth coroutine error", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private val activeJobs = ConcurrentHashMap<String, Job>()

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
     * 使用账号密码连接 Hermes 服务器：登录换会话令牌 -> 验证 WS 连通 -> 本地加密保存账密。
     */
    fun connect(
        context: Context,
        provider: ProviderSetting.Hermes,
        username: String,
        password: String,
        client: OkHttpClient,
        settingsStore: SettingsStore? = null,
        onSyncedProvider: ((ProviderSetting.Hermes) -> Unit)? = null,
    ) {
        val providerId = provider.id.toString()
        val baseUrl = provider.baseUrl.trim().trimEnd('/')
        val cleanUser = username.trim()
        if (baseUrl.isBlank()) {
            setState(providerId, HermesLoginUiState.Error("请先填写 Hermes 服务器地址"))
            return
        }
        if (!HermesAuthClient.isValidServerUrl(baseUrl)) {
            setState(providerId, HermesLoginUiState.Error("服务器地址格式无效，请以 http:// 或 https:// 开头"))
            return
        }
        if (cleanUser.isBlank()) {
            setState(providerId, HermesLoginUiState.Error("请输入用户名"))
            return
        }
        if (password.isEmpty()) {
            setState(providerId, HermesLoginUiState.Error("请输入密码"))
            return
        }

        activeJobs.remove(providerId)?.cancel()
        val appContext = context.applicationContext
        val job = scope.launch {
            try {
                setState(providerId, HermesLoginUiState.Working("正在登录 Hermes 服务器…"))
                val cleanedProvider = provider.copy(baseUrl = baseUrl)
                persistProviderFields(settingsStore, cleanedProvider)
                notifySynced(onSyncedProvider, cleanedProvider)

                val login = HermesAuthClient.loginWithPassword(
                    baseUrl = baseUrl,
                    username = cleanUser,
                    password = password,
                    client = client,
                )

                setState(providerId, HermesLoginUiState.Working("正在连接 WebSocket…"))
                HermesAuthClient.verifyWsConnection(
                    baseUrl = baseUrl,
                    sessionToken = login.sessionToken,
                    client = client,
                )

                val credential = HermesAuthCredential(
                    username = cleanUser,
                    password = password,
                )
                HermesCredentialStore.forContext(appContext).save(
                    providerId = providerId,
                    credential = credential,
                    baseUrl = baseUrl,
                    sessionToken = login.sessionToken,
                )

                val synced = cleanedProvider.copy(apiKey = "")
                persistProviderFields(settingsStore, synced)
                notifySynced(onSyncedProvider, synced)

                setState(providerId, HermesLoginUiState.Success("已连接（$cleanUser）"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Hermes password connect failed", e)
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
                    statusLabel = "已连接",
                    accountLabel = null,
                    detail = "正在使用旧版访问令牌，建议改用账号密码重新连接",
                )
            }
            return HermesConnectionDisplay(
                connected = false,
                statusLabel = "未连接",
                accountLabel = null,
                detail = "填写服务器地址、用户名和密码后点击「连接」",
            )
        }
        val account = credential.username.trim().takeIf { it.isNotBlank() }
        val detail = if (account != null) {
            "当前账号：$account（密码已加密保存，下次自动登录）"
        } else {
            "账号凭据已本地加密保存"
        }
        return HermesConnectionDisplay(
            connected = true,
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
        is HermesAuthException -> error.message?.takeIf { it.isNotBlank() } ?: "用户名或密码错误，请检查后重试"
        is SocketTimeoutException -> "连接服务器超时，请检查服务器地址和网络后重试"
        is UnknownHostException -> "无法解析服务器域名，请检查服务器地址和网络后重试"
        is ConnectException -> "无法连接到 Hermes 服务器，请检查服务器地址、网络或代理后重试"
        is SSLException -> "HTTPS 证书校验失败，请检查服务器地址与证书配置"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "连接失败，请检查网络后重试"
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
