package me.rerere.rikkahub.data.hermes

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAuthClient
import me.rerere.ai.provider.providers.hermes.HermesAuthCredential
import me.rerere.ai.provider.providers.hermes.HermesAuthException
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.ai.provider.providers.hermes.HermesRpcException
import me.rerere.ai.provider.providers.hermes.HermesServerException
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.hermes.auth.HermesOnboardingProgress
import me.rerere.rikkahub.data.hermes.auth.HermesPkceAuth
import me.rerere.rikkahub.data.hermes.auth.HermesPkceToken
import me.rerere.rikkahub.data.hermes.auth.HermesPkceTokenStore
import okhttp3.OkHttpClient
import org.koin.core.context.GlobalContext
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.UnknownServiceException
import javax.net.ssl.SSLException
import kotlin.uuid.Uuid

private const val TAG = "HermesGatewayOnboarding"
internal const val INITIAL_SYNC_TIMEOUT_MS = 12_000L

/**
 * 旧版账密连接输入（已由 RFC 8252 浏览器 PKCE 授权替代，仅保留兼容签名）。
 */
@Deprecated("已切换至 RFC 8252 浏览器 PKCE 授权，请改用 HermesPkceAuth 与 completeHermesPkceOnboarding")
data class HermesGatewayInput(
    val serverUrl: String,
    val username: String,
    val password: String,
)

/**
 * Hermes 网关连通性验证与落地保存的结果。
 */
sealed interface HermesConnectResult {
    data class Success(val username: String) : HermesConnectResult
    data class Failure(val reason: Reason, val detail: String?) : HermesConnectResult

    enum class Reason {
        INVALID_URL,
        UNREACHABLE,
        BAD_CREDENTIALS,
        SERVER_ERROR,
        UNKNOWN,
    }
}

/**
 * 首次安装引导新链路（RFC 8252 浏览器 PKCE 授权）：
 * 校验地址与访问令牌 → 验证网关 WS 握手 → 拉取模型目录 → 写入网关配置与加密 PKCE 令牌（不保存密码）
 * → 触发一次 profile 与会话同步 → 标记 `onboardingCompleted = true`。
 */
suspend fun completeHermesPkceOnboarding(
    token: HermesPkceToken,
    onProgress: (HermesOnboardingProgress) -> Unit = {},
): HermesConnectResult {
    val koin = GlobalContext.get()
    return completeHermesPkceOnboarding(
        token = token,
        context = koin.get(),
        settingsStore = koin.get(),
        httpClient = koin.get(),
        sessionHub = runCatching { koin.get<HermesSessionHub>() }.getOrNull(),
        onProgress = onProgress,
    )
}

internal suspend fun completeHermesPkceOnboarding(
    token: HermesPkceToken,
    context: Context,
    settingsStore: SettingsStore,
    httpClient: OkHttpClient,
    sessionHub: HermesSessionHub? = null,
    onProgress: (HermesOnboardingProgress) -> Unit = {},
): HermesConnectResult {
    val normalizedUrl = token.baseUrl.trim().trimEnd('/')
    if (normalizedUrl.isBlank() || !HermesAuthClient.isValidServerUrl(normalizedUrl)) {
        return HermesConnectResult.Failure(HermesConnectResult.Reason.INVALID_URL, null)
    }

    val cleanAccessToken = token.accessToken.trim()
    if (cleanAccessToken.isBlank()) {
        return HermesConnectResult.Failure(HermesConnectResult.Reason.BAD_CREDENTIALS, null)
    }

    val appContext = context.applicationContext
    return try {
        onProgress(HermesOnboardingProgress.HANDSHAKING)
        HermesAuthClient.verifyWsConnection(
            baseUrl = normalizedUrl,
            sessionToken = cleanAccessToken,
            client = httpClient,
        )

        onProgress(HermesOnboardingProgress.SYNCING_MODELS)
        val probeProvider = ProviderSetting.Hermes(
            id = Uuid.random(),
            baseUrl = normalizedUrl,
            apiKey = cleanAccessToken,
        )
        HermesGateway.fetchModelOptions(
            context = appContext,
            provider = probeProvider,
            client = httpClient,
            refresh = true,
        )

        var resolvedProviderId: Uuid? = null
        settingsStore.update { old ->
            val existing = findPrimaryHermesProvider(old, appContext)
            val targetProvider: ProviderSetting.Hermes
            val updatedProviders: List<ProviderSetting>
            if (existing != null) {
                val models = existing.models.ifEmpty {
                    listOf(Model(modelId = "hermes", displayName = "Hermes"))
                }
                targetProvider = existing.copy(
                    enabled = true,
                    baseUrl = normalizedUrl,
                    apiKey = cleanAccessToken,
                    models = models,
                )
                updatedProviders = old.providers.map { provider ->
                    if (provider.id == existing.id && provider is ProviderSetting.Hermes) {
                        targetProvider
                    } else {
                        provider
                    }
                }
            } else {
                val created = ProviderSetting.Hermes(
                    id = Uuid.random(),
                    enabled = true,
                    name = "Hermes",
                    baseUrl = normalizedUrl,
                    apiKey = cleanAccessToken,
                    models = listOf(Model(modelId = "hermes", displayName = "Hermes")),
                )
                targetProvider = created
                updatedProviders = listOf(created) + old.providers
            }
            resolvedProviderId = targetProvider.id

            // 首次安装时默认助手与全局 chatModelId 尚未指向任何有效模型，必须立即绑定至 Hermes，
            // 否则后续 syncProfilesAndSessions 无法匹配当前助手，进入主界面后左屏为空。
            val primaryModel = targetProvider.models.first()
            val shouldBindGlobalModel = old.findModelById(old.chatModelId) == null
            val currentAssistant = old.assistants.find { it.id == old.assistantId }
                ?: old.assistants.firstOrNull()
            val currentResolvedModel = currentAssistant?.let {
                old.findModelById(it.chatModelId ?: old.chatModelId)
            }
            val shouldBindCurrentAssistant = currentAssistant != null && (
                currentResolvedModel == null ||
                    currentAssistant.hermesProviderId == targetProvider.id ||
                    currentResolvedModel.findProvider(old.providers)?.id == targetProvider.id
                )

            val updatedAssistants = if (shouldBindCurrentAssistant) {
                old.assistants.map { assistant ->
                    if (assistant.id == currentAssistant.id) {
                        val validModelId = assistant.chatModelId?.takeIf { id ->
                            targetProvider.models.any { it.id == id }
                        } ?: primaryModel.id
                        assistant.copy(
                            chatModelId = validModelId,
                            hermesProviderId = targetProvider.id,
                            hermesProfileName = assistant.hermesProfileName
                                ?.takeIf { it.isNotBlank() }
                                ?: HERMES_DEFAULT_PROFILE_KEY,
                        )
                    } else {
                        assistant
                    }
                }
            } else {
                old.assistants
            }

            old.copy(
                providers = updatedProviders,
                assistants = updatedAssistants,
                chatModelId = if (shouldBindGlobalModel) primaryModel.id else old.chatModelId,
                onboardingCompleted = true,
            )
        }

        val targetProviderId = requireNotNull(resolvedProviderId) { "Failed to resolve Hermes provider ID" }
        val normalizedToken = token.copy(
            baseUrl = normalizedUrl,
            accessToken = cleanAccessToken,
        )
        // 写入单一真相源（HermesPkceTokenStore），引导页与网络设置页通过 StateFlow 立即感知
        HermesPkceTokenStore.forContext(appContext).save(
            providerId = targetProviderId.toString(),
            token = normalizedToken,
        )
        // 新流程不保存账号密码，同时清理残留的旧账密条目并重置旧连接池
        HermesCredentialStore.forContext(appContext).clear(targetProviderId.toString())

        // 等待首次 profile + 会话列表同步完成（上限 INITIAL_SYNC_TIMEOUT_MS），避免进主界面左屏空白
        onProgress(HermesOnboardingProgress.SYNCING_SESSIONS)
        if (sessionHub != null) {
            val completedInTime = runCatching {
                withTimeoutOrNull(INITIAL_SYNC_TIMEOUT_MS) {
                    sessionHub.syncProfilesAndSessions()
                    true
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                Log.w(TAG, "Initial Hermes session sync failed after onboarding", e)
            }.getOrNull()
            if (completedInTime == null) {
                Log.w(TAG, "Initial Hermes session sync timed out after ${INITIAL_SYNC_TIMEOUT_MS}ms")
            }
        }

        onProgress(HermesOnboardingProgress.READY)
        HermesConnectResult.Success(username = normalizedToken.username?.trim().orEmpty())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.w(TAG, "Hermes PKCE gateway connect failed", e)
        classifyHermesConnectError(e)
    }
}

/**
 * 旧版账密接入入口（已废弃；引导页与网络设置页均已切换至 [completeHermesPkceOnboarding]）。
 */
@Suppress("DEPRECATION")
@Deprecated("已切换至 RFC 8252 浏览器 PKCE 授权，请改用 completeHermesPkceOnboarding")
suspend fun completeHermesOnboarding(input: HermesGatewayInput): HermesConnectResult {
    val koin = GlobalContext.get()
    return completeHermesOnboarding(
        input = input,
        context = koin.get(),
        settingsStore = koin.get(),
        httpClient = koin.get(),
    )
}

@Suppress("DEPRECATION")
internal suspend fun completeHermesOnboarding(
    input: HermesGatewayInput,
    context: Context,
    settingsStore: SettingsStore,
    httpClient: OkHttpClient,
): HermesConnectResult {
    val normalizedUrl = input.serverUrl.trim().trimEnd('/')
    if (normalizedUrl.isBlank() || !HermesAuthClient.isValidServerUrl(normalizedUrl)) {
        return HermesConnectResult.Failure(HermesConnectResult.Reason.INVALID_URL, null)
    }

    val cleanUsername = input.username.trim()
    val password = input.password
    if (cleanUsername.isBlank() || password.isEmpty()) {
        return HermesConnectResult.Failure(HermesConnectResult.Reason.BAD_CREDENTIALS, null)
    }

    val appContext = context.applicationContext
    return try {
        val login = HermesAuthClient.loginWithPassword(
            baseUrl = normalizedUrl,
            username = cleanUsername,
            password = password,
            client = httpClient,
        )

        // 使用独立临时 ID 探测模型列表，避免在落盘前误读旧提供商 ID 对应的历史加密凭据。
        val probeProvider = ProviderSetting.Hermes(
            id = Uuid.random(),
            baseUrl = normalizedUrl,
            apiKey = login.sessionToken,
        )
        HermesGateway.fetchModelOptions(
            context = appContext,
            provider = probeProvider,
            client = httpClient,
            refresh = true,
        )

        var resolvedProviderId: Uuid? = null
        settingsStore.update { old ->
            val existing = findPrimaryHermesProvider(old, appContext)
            if (existing != null) {
                resolvedProviderId = existing.id
                val models = existing.models.ifEmpty {
                    listOf(Model(modelId = "hermes", displayName = "Hermes"))
                }
                old.copy(
                    providers = old.providers.map { provider ->
                        if (provider.id == existing.id && provider is ProviderSetting.Hermes) {
                            provider.copy(
                                enabled = true,
                                baseUrl = normalizedUrl,
                                apiKey = "",
                                models = models,
                            )
                        } else {
                            provider
                        }
                    },
                    onboardingCompleted = true,
                )
            } else {
                val createdId = Uuid.random()
                resolvedProviderId = createdId
                val created = ProviderSetting.Hermes(
                    id = createdId,
                    enabled = true,
                    name = "Hermes",
                    baseUrl = normalizedUrl,
                    apiKey = "",
                    models = listOf(Model(modelId = "hermes", displayName = "Hermes")),
                )
                old.copy(
                    providers = listOf(created) + old.providers,
                    onboardingCompleted = true,
                )
            }
        }

        val targetProviderId = requireNotNull(resolvedProviderId) { "Failed to resolve Hermes provider ID" }
        HermesCredentialStore.forContext(appContext).save(
            providerId = targetProviderId.toString(),
            credential = HermesAuthCredential(
                username = cleanUsername,
                password = password,
            ),
            baseUrl = normalizedUrl,
            sessionToken = login.sessionToken,
        )

        HermesConnectResult.Success(username = login.username.trim().ifBlank { cleanUsername })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.w(TAG, "Hermes gateway connect failed", e)
        classifyHermesConnectError(e)
    }
}

/**
 * 查找用于网关读写的主 `ProviderSetting.Hermes` 条目（优先当前助手绑定项、其次已保存凭据项、再次启用项）。
 */
fun findPrimaryHermesProvider(
    settings: Settings,
    context: Context? = null,
): ProviderSetting.Hermes? {
    val hermesProviders = settings.providers.filterIsInstance<ProviderSetting.Hermes>()
    if (hermesProviders.isEmpty()) return null
    val currentAssistant = settings.assistants.find { it.id == settings.assistantId }
        ?: settings.assistants.firstOrNull()
    currentAssistant?.hermesProviderId?.let { boundId ->
        hermesProviders.firstOrNull { it.id == boundId }?.let { return it }
    }
    val store = context?.let { HermesCredentialStore.forContext(it.applicationContext) }
    val pkceStore = context?.let { HermesPkceTokenStore.forContext(it.applicationContext) }
    if (pkceStore != null) {
        val activeId = pkceStore.sessionState.value.activeProviderId
        if (activeId != null) {
            hermesProviders.firstOrNull { it.enabled && it.id.toString() == activeId }?.let { return it }
            hermesProviders.firstOrNull { it.id.toString() == activeId }?.let { return it }
        }
        hermesProviders.firstOrNull { it.enabled && pkceStore.hasToken(it.id.toString()) }?.let { return it }
        hermesProviders.firstOrNull { pkceStore.hasToken(it.id.toString()) }?.let { return it }
    }
    if (store != null) {
        hermesProviders.firstOrNull { it.enabled && store.load(it.id.toString()) != null }?.let { return it }
        hermesProviders.firstOrNull { store.load(it.id.toString()) != null }?.let { return it }
    }
    hermesProviders.firstOrNull { it.enabled && it.apiKey.isNotBlank() }?.let { return it }
    hermesProviders.firstOrNull { it.enabled }?.let { return it }
    return hermesProviders.first()
}

/**
 * 判断当前是否存在可用的 Hermes 网关配置（用于识别从旧版升级上来的老用户）。
 */
fun hasUsableHermesGateway(settings: Settings, context: Context): Boolean {
    val appContext = context.applicationContext
    val store = HermesCredentialStore.forContext(appContext)
    val pkceStore = HermesPkceTokenStore.forContext(appContext)
    return settings.providers
        .filterIsInstance<ProviderSetting.Hermes>()
        .any { provider ->
            provider.enabled &&
                HermesAuthClient.isValidServerUrl(provider.baseUrl) &&
                (
                    pkceStore.hasToken(provider.id.toString()) ||
                        store.load(provider.id.toString()) != null ||
                        provider.apiKey.isNotBlank()
                    )
        }
}

/**
 * 判断是否已完成引导：显式标记为 true，或老用户升级后本地已有可用 Hermes 网关配置。
 */
fun isHermesOnboardingCompleted(settings: Settings, context: Context): Boolean =
    settings.onboardingCompleted || hasUsableHermesGateway(settings, context)

/**
 * 只读 Compose 查询：是否应当展示首次安装引导。
 * - 设置尚未从磁盘加载完成（`settings.init == true`）时返回 `false`，避免冷启动闪烁；
 * - 已完成引导或老用户升级已有可用网关配置时返回 `false`；
 * - 其余（新装且未配置）返回 `true`。
 */
@Composable
fun shouldShowOnboarding(settings: Settings): Boolean {
    if (settings.init || settings.onboardingCompleted) return false
    val context = LocalContext.current.applicationContext
    val credVersion by HermesCredentialStore.version.collectAsStateWithLifecycle()
    val authSnapshot by remember(context) { HermesPkceAuth.authState(context) }.collectAsStateWithLifecycle()
    return remember(settings.providers, credVersion, authSnapshot.version) {
        !hasUsableHermesGateway(settings, context)
    }
}

/** 将连接失败原因映射为中英文 string 资源。 */
@StringRes
fun HermesConnectResult.Reason.toMessageRes(): Int = when (this) {
    HermesConnectResult.Reason.INVALID_URL -> R.string.hermes_gateway_error_invalid_url
    HermesConnectResult.Reason.UNREACHABLE -> R.string.hermes_gateway_error_unreachable
    HermesConnectResult.Reason.BAD_CREDENTIALS -> R.string.hermes_gateway_error_bad_credentials
    HermesConnectResult.Reason.SERVER_ERROR -> R.string.hermes_gateway_error_server_error
    HermesConnectResult.Reason.UNKNOWN -> R.string.hermes_gateway_error_unknown
}

/** 构造本地化错误文案（供非 Compose 上下文使用）。 */
fun HermesConnectResult.Failure.formatMessage(context: Context): String {
    val base = context.getString(reason.toMessageRes())
    val extra = detail?.trim()?.takeIf { it.isNotEmpty() && it != base }
    return if (extra != null) {
        context.getString(R.string.hermes_gateway_error_with_detail, base, extra)
    } else {
        base
    }
}

/** 构造本地化错误文案（供 Compose 欢迎页与设置页复用）。 */
@Composable
fun HermesConnectResult.Failure.localizedMessage(): String {
    val base = stringResource(reason.toMessageRes())
    val extra = detail?.trim()?.takeIf { it.isNotEmpty() && it != base }
    return if (extra != null) {
        stringResource(R.string.hermes_gateway_error_with_detail, base, extra)
    } else {
        base
    }
}

internal fun classifyHermesConnectError(error: Throwable): HermesConnectResult.Failure {
    val chain = generateSequence(error) { it.cause }.toList()
    val detail = error.message?.trim()?.takeIf { it.isNotEmpty() }

    if (chain.any { it is HermesAuthException }) {
        return HermesConnectResult.Failure(HermesConnectResult.Reason.BAD_CREDENTIALS, detail)
    }

    val combinedMessage = chain.mapNotNull { it.message }.joinToString(" | ")
    if (combinedMessage.contains("HTTP 401") || combinedMessage.contains("HTTP 403")) {
        return HermesConnectResult.Failure(HermesConnectResult.Reason.BAD_CREDENTIALS, detail)
    }

    if (chain.any {
            it is UnknownHostException ||
                it is ConnectException ||
                it is SocketTimeoutException ||
                it is NoRouteToHostException ||
                it is SocketException ||
                it is SSLException ||
                it is UnknownServiceException ||
                it is InterruptedIOException ||
                it is EOFException
        }
    ) {
        return HermesConnectResult.Failure(HermesConnectResult.Reason.UNREACHABLE, detail)
    }

    if (chain.any {
            it is HermesServerException ||
                it is HermesRpcException ||
                it is SerializationException ||
                it is ProtocolException
        }
    ) {
        return HermesConnectResult.Failure(HermesConnectResult.Reason.SERVER_ERROR, detail)
    }

    val lower = combinedMessage.lowercase()
    if (combinedMessage.contains("超时") ||
        lower.contains("timeout") ||
        combinedMessage.contains("不可达") ||
        combinedMessage.contains("无法解析") ||
        combinedMessage.contains("代理认证失败")
    ) {
        return HermesConnectResult.Failure(HermesConnectResult.Reason.UNREACHABLE, detail)
    }

    if (combinedMessage.contains("HTTP ") ||
        combinedMessage.contains("响应") ||
        combinedMessage.contains("服务端") ||
        lower.contains("ticket") ||
        lower.contains("result")
    ) {
        return HermesConnectResult.Failure(HermesConnectResult.Reason.SERVER_ERROR, detail)
    }

    return HermesConnectResult.Failure(HermesConnectResult.Reason.UNKNOWN, detail)
}
