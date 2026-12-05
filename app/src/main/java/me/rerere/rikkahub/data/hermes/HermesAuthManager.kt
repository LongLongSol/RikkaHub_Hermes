package me.rerere.rikkahub.data.hermes

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import me.rerere.ai.provider.providers.hermes.HermesAuthDiscovery
import me.rerere.ai.provider.providers.hermes.HermesAuthMethod
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.oauth.CustomTabsOAuthAuthorizationLauncher
import me.rerere.rikkahub.data.datastore.SettingsStore
import okhttp3.OkHttpClient
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

sealed interface HermesLoginUiState {
    data object Idle : HermesLoginUiState
    data class Working(val message: String) : HermesLoginUiState
    data class WaitingBrowser(val message: String = "请在浏览器中完成 Keycloak 登录…") : HermesLoginUiState
    data class Success(val message: String) : HermesLoginUiState
    data class Error(val message: String) : HermesLoginUiState
}

/**
 * 协调 `ProviderSetting.Hermes` 的密码登录、Keycloak OIDC PKCE 回调（`hermesclient://callback`）、
 * 手动粘贴长期令牌的本地加密存储，以及网关认证方式探测。
 */
object HermesAuthManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _uiState = MutableStateFlow<Map<String, HermesLoginUiState>>(emptyMap())
    val uiState: StateFlow<Map<String, HermesLoginUiState>> = _uiState.asStateFlow()

    private val _discovery = MutableStateFlow<Map<String, HermesAuthDiscovery>>(emptyMap())
    val discovery: StateFlow<Map<String, HermesAuthDiscovery>> = _discovery.asStateFlow()

    private val expiryFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

    fun clearMessage(providerId: String) {
        setState(providerId, HermesLoginUiState.Idle)
    }

    fun probeGateway(providerId: String, baseUrl: String, client: OkHttpClient) {
        val cleanUrl = baseUrl.trim()
        if (cleanUrl.isBlank()) {
            setState(providerId, HermesLoginUiState.Error("请先填写 Hermes 服务器地址"))
            return
        }
        setState(providerId, HermesLoginUiState.Working("正在检测网关认证方式…"))
        scope.launch {
            runCatching { HermesAuthClient.discover(cleanUrl, client) }
                .onSuccess { info ->
                    _discovery.update { it + (providerId to info) }
                    val summary = if (!info.authRequired) {
                        "网关未开启鉴权"
                    } else if (info.providers.isEmpty()) {
                        "网关需要认证（未公布登录方式，可粘贴令牌）"
                    } else {
                        "支持认证：" + info.providers.joinToString(" · ") { it.displayName }
                    }
                    setState(providerId, HermesLoginUiState.Success(summary))
                }
                .onFailure { e ->
                    setState(providerId, HermesLoginUiState.Error(e.message ?: "无法连接 Hermes 网关"))
                }
        }
    }

    fun loginWithPassword(
        context: Context,
        provider: ProviderSetting.Hermes,
        username: String,
        password: String,
        client: OkHttpClient,
        settingsStore: SettingsStore? = null,
        onSyncedProvider: ((ProviderSetting.Hermes) -> Unit)? = null,
    ) {
        val providerId = provider.id.toString()
        val baseUrl = provider.baseUrl.trim()
        val user = username.trim()
        if (baseUrl.isBlank()) {
            setState(providerId, HermesLoginUiState.Error("请先填写 Hermes 服务器地址"))
            return
        }
        if (user.isBlank() || password.isEmpty()) {
            setState(providerId, HermesLoginUiState.Error("请输入用户名和密码"))
            return
        }
        setState(providerId, HermesLoginUiState.Working("正在使用账号密码登录…"))
        val appContext = context.applicationContext
        scope.launch {
            runCatching {
                val discoveredProvider = _discovery.value[providerId]?.passwordProviderName ?: "basic"
                val credential = HermesAuthClient.loginWithPassword(
                    baseUrl = baseUrl,
                    username = user,
                    password = password,
                    client = client,
                    providerName = discoveredProvider,
                )
                val verification = HermesAuthClient.verifyToken(baseUrl, credential.accessToken, client)
                val finalCred = credential.copy(
                    userId = credential.userId.ifBlank { verification.userId.orEmpty() }.ifBlank { user },
                    providerName = credential.providerName.ifBlank { verification.provider.orEmpty() },
                )
                HermesCredentialStore.forContext(appContext).save(providerId, finalCred)
                val updated = provider.copy(baseUrl = baseUrl, username = user, apiKey = "")
                persistProviderFields(settingsStore, updated)
                updated to finalCred
            }.onSuccess { (updated, cred) ->
                withContext(Dispatchers.Main) { onSyncedProvider?.invoke(updated) }
                val renewHint = if (cred.canAutoRefresh) "，已启用 30 天自动续期" else ""
                setState(providerId, HermesLoginUiState.Success("已登录（${cred.userId.ifBlank { user }}）$renewHint"))
            }.onFailure { e ->
                setState(providerId, HermesLoginUiState.Error(e.message ?: "账号密码登录失败"))
            }
        }
    }

    fun startKeycloakLogin(
        context: Context,
        provider: ProviderSetting.Hermes,
        scopeStr: String = HermesAuthClient.DEFAULT_OIDC_SCOPE,
        settingsStore: SettingsStore? = null,
    ) {
        val providerId = provider.id.toString()
        val appContext = context.applicationContext
        val cleanProvider = provider.copy(
            baseUrl = provider.baseUrl.trim(),
            issuer = provider.issuer.trim(),
            clientId = provider.clientId.trim(),
        )
        runCatching {
            val store = HermesCredentialStore.forContext(appContext)
            val url = HermesAuthClient.startKeycloakLogin(
                providerId = providerId,
                baseUrl = cleanProvider.baseUrl,
                issuer = cleanProvider.issuer,
                clientId = cleanProvider.clientId,
                store = store,
                scope = scopeStr,
            )
            scope.launch { persistProviderFields(settingsStore, cleanProvider) }
            try {
                CustomTabsOAuthAuthorizationLauncher.launch(context, url)
            } catch (_: Exception) {
                val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            }
        }.onSuccess {
            setState(providerId, HermesLoginUiState.WaitingBrowser())
        }.onFailure { e ->
            setState(providerId, HermesLoginUiState.Error(e.message ?: "无法拉起 Keycloak 登录"))
        }
    }

    /**
     * Activity 收到 `hermesclient://callback` 时调用；返回 true 表示由新版 Provider 认证流程接管。
     */
    fun handleCallback(
        context: Context,
        uri: String,
        client: OkHttpClient,
        settingsStore: SettingsStore? = null,
    ): Boolean {
        val appContext = context.applicationContext
        val store = HermesCredentialStore.forContext(appContext)
        val pending = store.loadPendingOidc() ?: return false
        val providerId = pending.providerId
        setState(providerId, HermesLoginUiState.Working("正在完成 Keycloak 登录并验证网关…"))
        scope.launch {
            runCatching {
                val (pid, credential) = HermesAuthClient.completeKeycloakCallback(uri, store, client)
                val verification = runCatching {
                    HermesAuthClient.verifyToken(pending.baseUrl, credential.accessToken, client)
                }.getOrNull()
                if (verification != null && credential.userId.isBlank() && !verification.userId.isNullOrBlank()) {
                    store.save(pid, credential.copy(userId = verification.userId.orEmpty()))
                }
                clearPlaintextApiKey(settingsStore, pid)
                Triple(pid, credential, verification != null)
            }.onSuccess { (pid, cred, verified) ->
                val userLabel = cred.userId.ifBlank { "Keycloak" }
                val statusSuffix = if (verified) {
                    if (cred.canAutoRefresh) "，已验证且支持自动续期" else "，已验证可用"
                } else {
                    "，令牌已加密保存"
                }
                setState(pid, HermesLoginUiState.Success("Keycloak 登录成功（$userLabel）$statusSuffix"))
            }.onFailure { e ->
                setState(providerId, HermesLoginUiState.Error(e.message ?: "Keycloak 登录失败"))
            }
        }
        return true
    }

    fun saveManualToken(
        context: Context,
        provider: ProviderSetting.Hermes,
        rawToken: String,
        verifyFirst: Boolean,
        client: OkHttpClient,
        settingsStore: SettingsStore? = null,
        onSyncedProvider: ((ProviderSetting.Hermes) -> Unit)? = null,
    ) {
        val providerId = provider.id.toString()
        val token = rawToken.trim()
        val baseUrl = provider.baseUrl.trim()
        if (token.isBlank()) {
            setState(providerId, HermesLoginUiState.Error("请先粘贴访问令牌"))
            return
        }
        setState(providerId, HermesLoginUiState.Working(if (verifyFirst) "正在验证并加密保存令牌…" else "正在加密保存令牌…"))
        val appContext = context.applicationContext
        scope.launch {
            runCatching {
                val verification = if (verifyFirst && baseUrl.isNotBlank()) {
                    HermesAuthClient.verifyToken(baseUrl, token, client)
                } else {
                    null
                }
                val jwt = HermesAuthClient.parseJwtClaims(token)
                val basic = HermesAuthClient.parseBasicTokenClaims(token)
                val cred = HermesAuthCredential(
                    accessToken = token,
                    authMethod = HermesAuthMethod.MANUAL_TOKEN,
                    providerName = verification?.provider.orEmpty(),
                    userId = verification?.userId ?: jwt?.displayUser ?: basic?.sub.orEmpty(),
                    expiresAtSeconds = jwt?.exp ?: basic?.exp ?: 0L,
                )
                HermesCredentialStore.forContext(appContext).save(providerId, cred)
                val updated = provider.copy(baseUrl = baseUrl, apiKey = "")
                persistProviderFields(settingsStore, updated)
                updated to (verification != null)
            }.onSuccess { (updated, verified) ->
                withContext(Dispatchers.Main) { onSyncedProvider?.invoke(updated) }
                setState(
                    providerId,
                    HermesLoginUiState.Success(
                        if (verified) "令牌验证通过，已加密保存" else "令牌已本地加密保存",
                    ),
                )
            }.onFailure { e ->
                setState(providerId, HermesLoginUiState.Error(e.message ?: "令牌保存或验证失败"))
            }
        }
    }

    fun verifyCurrentCredential(
        context: Context,
        provider: ProviderSetting.Hermes,
        client: OkHttpClient,
    ) {
        val providerId = provider.id.toString()
        val baseUrl = provider.baseUrl.trim()
        if (baseUrl.isBlank()) {
            setState(providerId, HermesLoginUiState.Error("请先填写 Hermes 服务器地址"))
            return
        }
        setState(providerId, HermesLoginUiState.Working("正在验证当前凭据…"))
        val appContext = context.applicationContext
        scope.launch {
            runCatching {
                val store = HermesCredentialStore.forContext(appContext)
                val token = HermesAuthClient.resolveAccessToken(store, provider, client, rejectedToken = null)
                    ?: throw IllegalStateException("尚未登录或未配置令牌")
                try {
                    HermesAuthClient.verifyToken(baseUrl, token, client)
                } catch (firstErr: Exception) {
                    val refreshed = HermesAuthClient.resolveAccessToken(store, provider, client, rejectedToken = token)
                    if (!refreshed.isNullOrBlank() && refreshed != token) {
                        HermesAuthClient.verifyToken(baseUrl, refreshed, client)
                    } else {
                        throw firstErr
                    }
                }
            }.onSuccess { v ->
                val who = listOfNotNull(v.userId, v.provider).joinToString(" · ").ifBlank { "有效" }
                setState(providerId, HermesLoginUiState.Success("验证通过，可正常签发 WS 票据（$who）"))
            }.onFailure { e ->
                setState(providerId, HermesLoginUiState.Error(e.message ?: "凭据验证失败"))
            }
        }
    }

    fun logout(
        context: Context,
        provider: ProviderSetting.Hermes,
        settingsStore: SettingsStore? = null,
        onSyncedProvider: ((ProviderSetting.Hermes) -> Unit)? = null,
    ) {
        val providerId = provider.id.toString()
        HermesCredentialStore.forContext(context.applicationContext).clear(providerId)
        val updated = provider.copy(apiKey = "")
        scope.launch { persistProviderFields(settingsStore, updated) }
        onSyncedProvider?.invoke(updated)
        setState(providerId, HermesLoginUiState.Success("已清除本地凭据"))
    }

    fun describeCredential(credential: HermesAuthCredential?, legacyApiKey: String): Pair<String, String> {
        if (credential == null) {
            return if (legacyApiKey.isNotBlank()) {
                "已填写明文令牌" to "建议点击下方按钮转存至本地加密库"
            } else {
                "未登录" to "请选择账号密码、Keycloak 或长期令牌完成认证"
            }
        }
        val methodLabel = when (credential.authMethod) {
            HermesAuthMethod.PASSWORD -> "账号密码"
            HermesAuthMethod.OIDC_KEYCLOAK -> "Keycloak OIDC"
            HermesAuthMethod.MANUAL_TOKEN -> "长期令牌"
        }
        val title = buildString {
            append("已登录 · ")
            append(methodLabel)
            if (credential.userId.isNotBlank()) {
                append("（")
                append(credential.userId)
                append("）")
            }
        }
        val detailParts = buildList {
            add("本地 Keystore 加密存储")
            if (credential.canAutoRefresh) {
                add("支持自动续期")
            }
            if (credential.expiresAtSeconds > 0L) {
                val formatted = runCatching {
                    Instant.ofEpochSecond(credential.expiresAtSeconds)
                        .atZone(ZoneId.systemDefault())
                        .format(expiryFormatter)
                }.getOrNull()
                if (formatted != null) {
                    add(if (credential.canAutoRefresh) "当前票据至 $formatted" else "有效期至 $formatted")
                }
            }
        }
        return title to detailParts.joinToString(" · ")
    }

    private suspend fun persistProviderFields(settingsStore: SettingsStore?, updated: ProviderSetting.Hermes) {
        if (settingsStore == null) return
        settingsStore.update { old ->
            old.copy(
                providers = old.providers.map { p ->
                    if (p.id == updated.id && p is ProviderSetting.Hermes) {
                        p.copy(
                            baseUrl = updated.baseUrl,
                            issuer = updated.issuer,
                            clientId = updated.clientId,
                            username = updated.username,
                            apiKey = updated.apiKey,
                        )
                    } else {
                        p
                    }
                },
            )
        }
    }

    private suspend fun clearPlaintextApiKey(settingsStore: SettingsStore?, providerId: String) {
        if (settingsStore == null) return
        settingsStore.update { old ->
            old.copy(
                providers = old.providers.map { p ->
                    if (p.id.toString() == providerId && p is ProviderSetting.Hermes && p.apiKey.isNotBlank()) {
                        p.copy(apiKey = "")
                    } else {
                        p
                    }
                },
            )
        }
    }

    private fun setState(providerId: String, state: HermesLoginUiState) {
        _uiState.update { it + (providerId to state) }
    }
}
