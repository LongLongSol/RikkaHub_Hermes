package me.rerere.rikkahub.data.hermes

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAuthClient
import me.rerere.ai.provider.providers.hermes.HermesAuthException
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.ai.provider.providers.hermes.HermesProfileSummary
import me.rerere.ai.provider.providers.hermes.HermesRpcException
import me.rerere.ai.provider.providers.hermes.HermesServerException
import me.rerere.ai.provider.providers.hermes.HermesSessions
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANT_ID
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.model.Assistant
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.uuid.Uuid

enum class HermesProfileDataSource {
    REST_API_PROFILES,
    WS_PROFILES_LIST,
}

data class HermesChatbotProfile(
    val profileName: String,
    val chatbotName: String,
    val displayName: String = "",
    val botTitle: String = "",
    val description: String = "",
    val isDefault: Boolean = false,
    val model: String = "",
    val provider: String = "",
    val source: HermesProfileDataSource = HermesProfileDataSource.REST_API_PROFILES,
) {
    val profileKey: String get() = hermesProfileKey(profileName)

    fun toProfileSummary(): HermesProfileSummary = HermesProfileSummary(
        name = profileName,
        displayName = chatbotName,
        description = description,
        isDefault = isDefault,
        model = model,
        provider = provider,
    )
}

sealed interface HermesProfileFetchResult {
    data class Success(
        val provider: ProviderSetting.Hermes,
        val profiles: List<HermesChatbotProfile>,
        val source: HermesProfileDataSource,
    ) : HermesProfileFetchResult

    data object NotConnected : HermesProfileFetchResult

    data class Error(
        val message: String,
        val isAuthError: Boolean = false,
    ) : HermesProfileFetchResult
}

/**
 * 从 Hermes 网关读取真实的 Profile 与 Chat Bot 列表：
 * - 首选 REST `GET /api/profiles`（服务端 `hermes_cli/web_routers/profiles.py:760`，返回 `name` / `bot_title` /
 *   `ui_meta["hermes-bots"]["title"]` / `display_name` / `is_default` / `model` / `provider`）；
 * - 若服务端未挂载该 REST 路由（HTTP 404/405/501），回退到 WS JSON-RPC `profiles.list(include_sessions=false)`
 *   （服务端 `tui_gateway/methods_profiles.py:271`，经 `HermesSessions.profiles()` 调用）；
 * - 绝不伪造本地假数据，未连接或失败时返回明确的空态/错误态。
 */
object HermesProfileDirectory {
    private const val TAG = "HermesProfileDirectory"
    private const val CONNECT_TIMEOUT_MS = 8_000L
    private const val READ_TIMEOUT_MS = 12_000L
    private const val CALL_TIMEOUT_MS = 15_000L

    private val json = Json { ignoreUnknownKeys = true }

    private class RestUnauthorizedException(val statusCode: Int) : IOException("HTTP $statusCode")
    private class RestRouteUnsupportedException(val statusCode: Int) : IOException("HTTP $statusCode")

    fun resolveConnectedProvider(
        context: Context,
        settings: Settings,
    ): ProviderSetting.Hermes? {
        val appContext = context.applicationContext
        val primary = findPrimaryHermesProvider(settings, appContext) ?: return null
        if (!primary.enabled || !HermesAuthClient.isValidServerUrl(primary.baseUrl)) return null
        val store = HermesCredentialStore.forContext(appContext)
        val hasCred = store.load(primary.id.toString()) != null || primary.apiKey.isNotBlank()
        return if (hasCred) primary else null
    }

    suspend fun fetchProfiles(
        context: Context,
        settings: Settings,
        client: OkHttpClient,
    ): HermesProfileFetchResult {
        val appContext = context.applicationContext
        val provider = resolveConnectedProvider(appContext, settings)
            ?: return HermesProfileFetchResult.NotConnected

        return try {
            val restProfiles = try {
                fetchViaRest(appContext, provider, client)
            } catch (_: RestRouteUnsupportedException) {
                null
            }
            if (restProfiles != null) {
                HermesProfileFetchResult.Success(
                    provider = provider,
                    profiles = sortProfiles(restProfiles),
                    source = HermesProfileDataSource.REST_API_PROFILES,
                )
            } else {
                val wsProfiles = fetchViaWs(appContext, provider, client)
                HermesProfileFetchResult.Success(
                    provider = provider,
                    profiles = sortProfiles(wsProfiles),
                    source = HermesProfileDataSource.WS_PROFILES_LIST,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val isAuth = isAuthFailure(e)
            HermesProfileFetchResult.Error(
                message = formatError(e),
                isAuthError = isAuth,
            )
        }
    }

    /** 计算当前生效助手对应的 Hermes profile key（非该网关或未绑定时返回 null）。 */
    fun activeProfileKey(
        settings: Settings,
        provider: ProviderSetting.Hermes,
    ): String? {
        val current = settings.getCurrentAssistant()
        val resolved = settings.resolveHermesTarget(current)
        if (resolved != null && resolved.provider.id == provider.id) {
            return resolved.profileKey
        }
        if (current.hermesProviderId == provider.id) {
            return hermesProfileKey(current.hermesProfileName)
        }
        return null
    }

    /**
     * 将选中的真实 Hermes Profile 映射为原生 `Assistant` 并切换 `Settings.assistantId`，
     * 返回 `(更新后的 Settings, 目标 Assistant.id)`。
     */
    fun switchToProfile(
        settings: Settings,
        provider: ProviderSetting.Hermes,
        target: HermesChatbotProfile,
        allProfiles: List<HermesChatbotProfile>,
    ): Pair<Settings, Uuid>? {
        val ensuredSettings = ensureHermesModel(settings, provider.id)
        val latestProvider = ensuredSettings.providers
            .filterIsInstance<ProviderSetting.Hermes>()
            .firstOrNull { it.id == provider.id } ?: return null
        if (latestProvider.models.isEmpty()) return null

        val profilesToMerge = if (allProfiles.any { it.profileKey == target.profileKey }) {
            allProfiles
        } else {
            allProfiles + target
        }
        val merged = mergeHermesProfileAssistants(
            settings = ensuredSettings,
            provider = latestProvider,
            profiles = profilesToMerge.map { profile ->
                val localCustomName = findAssistantForProfile(
                    settings = ensuredSettings,
                    providerId = latestProvider.id,
                    profile = profile,
                )?.name?.takeIf { it.isNotBlank() }
                val summary = profile.toProfileSummary()
                if (localCustomName != null) summary.copy(displayName = localCustomName) else summary
            },
        )

        val targetKey = target.profileKey
        val matchedAssistant = merged.assistants.firstOrNull { assistant ->
            assistant.hermesProviderId == latestProvider.id &&
                hermesProfileKey(assistant.hermesProfileName) == targetKey &&
                (targetKey != HERMES_DEFAULT_PROFILE_KEY || assistant.id == DEFAULT_ASSISTANT_ID)
        } ?: merged.assistants.firstOrNull { assistant ->
            assistant.hermesProviderId == latestProvider.id &&
                hermesProfileKey(assistant.hermesProfileName) == targetKey
        } ?: return null

        val updated = if (merged.assistantId == matchedAssistant.id) {
            merged
        } else {
            merged.copy(assistantId = matchedAssistant.id)
        }
        return updated to matchedAssistant.id
    }

    /** 查找指定 Hermes Profile 对应的本地映射助手（未找到时返回 null）。 */
    fun findAssistantForProfile(
        settings: Settings,
        providerId: Uuid,
        profile: HermesChatbotProfile,
    ): Assistant? {
        val targetKey = profile.profileKey
        return settings.assistants.firstOrNull { assistant ->
            assistant.hermesProviderId == providerId &&
                hermesProfileKey(assistant.hermesProfileName) == targetKey &&
                (targetKey != HERMES_DEFAULT_PROFILE_KEY || assistant.id == DEFAULT_ASSISTANT_ID)
        } ?: settings.assistants.firstOrNull { assistant ->
            assistant.hermesProviderId == providerId &&
                hermesProfileKey(assistant.hermesProfileName) == targetKey
        }
    }

    /**
     * 切换当前生效的 Hermes Profile：落盘更新 `Settings.assistantId`（必要时补齐映射助手），
     * 并触发该助手对应的 Hermes 会话同步。供设置页助手下拉等入口统一复用。
     */
    suspend fun switchAndSyncProfile(
        settingsStore: SettingsStore,
        hermesSessionHub: HermesSessionHub,
        provider: ProviderSetting.Hermes,
        target: HermesChatbotProfile,
        allProfiles: List<HermesChatbotProfile>,
    ): Uuid? {
        var targetAssistantId: Uuid? = null
        settingsStore.update { old ->
            val switched = switchToProfile(
                settings = old,
                provider = provider,
                target = target,
                allProfiles = allProfiles,
            )
            if (switched != null) {
                targetAssistantId = switched.second
                switched.first
            } else {
                old
            }
        }
        val assistantId = targetAssistantId ?: return null
        try {
            hermesSessionHub.syncSessionsForAssistant(assistantId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to sync Hermes sessions after profile switch to ${target.profileName}", e)
        }
        return assistantId
    }

    private fun ensureHermesModel(settings: Settings, providerId: Uuid): Settings {
        val existing = settings.providers
            .filterIsInstance<ProviderSetting.Hermes>()
            .firstOrNull { it.id == providerId } ?: return settings
        if (existing.models.isNotEmpty()) return settings
        val defaultModel = Model(modelId = "hermes", displayName = "Hermes")
        return settings.copy(
            providers = settings.providers.map { p ->
                if (p.id == providerId && p is ProviderSetting.Hermes && p.models.isEmpty()) {
                    p.copy(models = listOf(defaultModel))
                } else {
                    p
                }
            },
        )
    }

    private suspend fun fetchViaRest(
        context: Context,
        provider: ProviderSetting.Hermes,
        client: OkHttpClient,
    ): List<HermesChatbotProfile> = withContext(Dispatchers.IO) {
        val base = provider.baseUrl.trim().trimEnd('/')
        val baseUrl = base.toHttpUrlOrNull() ?: throw IOException("无效的 Hermes 服务器地址")
        val url = baseUrl.newBuilder()
            .addPathSegments("api/profiles")
            .build()
            .toString()

        val http = restHttpClient(client)
        val store = HermesCredentialStore.forContext(context)
        val firstToken = HermesAuthClient.resolveSessionToken(store, provider, client, null)
            ?.takeIf { it.isNotBlank() }
            ?: provider.apiKey

        val payload = try {
            executeGetJson(http, url, firstToken)
        } catch (unauth: RestUnauthorizedException) {
            val refreshed = HermesAuthClient.resolveSessionToken(store, provider, client, firstToken)
                ?.takeIf { it.isNotBlank() && it != firstToken }
                ?: throw HermesAuthException("Hermes 认证已失效，请重新登录（HTTP ${unauth.statusCode}）")
            try {
                executeGetJson(http, url, refreshed)
            } catch (retryError: RestUnauthorizedException) {
                throw HermesAuthException("Hermes 认证已失效，请重新登录（HTTP ${retryError.statusCode}）")
            }
        }

        parseRestProfiles(payload)
    }

    private suspend fun fetchViaWs(
        context: Context,
        provider: ProviderSetting.Hermes,
        client: OkHttpClient,
    ): List<HermesChatbotProfile> = withContext(Dispatchers.IO) {
        HermesSessions(context, provider, client).use { sessions ->
            sessions.profiles().map { summary ->
                val isDefault = summary.isDefault || summary.name.equals(HERMES_DEFAULT_PROFILE_KEY, ignoreCase = true)
                HermesChatbotProfile(
                    profileName = summary.name,
                    chatbotName = resolveChatbotName(
                        profileName = summary.name,
                        botTitle = "",
                        displayName = summary.displayName,
                        isDefault = isDefault,
                    ),
                    displayName = summary.displayName,
                    botTitle = "",
                    description = summary.description,
                    isDefault = isDefault,
                    model = summary.model,
                    provider = summary.provider,
                    source = HermesProfileDataSource.WS_PROFILES_LIST,
                )
            }
        }
    }

    private fun parseRestProfiles(payload: JsonObject): List<HermesChatbotProfile> {
        val arr = payload["profiles"] as? JsonArray
            ?: throw IOException("Hermes /api/profiles 响应缺少 profiles 数组")
        return arr.filterIsInstance<JsonObject>().mapNotNull { row ->
            val name = row.nonBlankString("name") ?: return@mapNotNull null
            val isDefault = (row["is_default"] as? JsonPrimitive)?.booleanOrNull == true ||
                name.equals(HERMES_DEFAULT_PROFILE_KEY, ignoreCase = true)
            val uiMeta = row["ui_meta"] as? JsonObject
            val botsMeta = uiMeta?.get("hermes-bots") as? JsonObject
            val botTitle = row.nonBlankString("bot_title")
                ?: botsMeta?.nonBlankString("title")
                ?: ""
            val displayName = row.nonBlankString("display_name") ?: ""
            HermesChatbotProfile(
                profileName = name,
                chatbotName = resolveChatbotName(
                    profileName = name,
                    botTitle = botTitle,
                    displayName = displayName,
                    isDefault = isDefault,
                ),
                displayName = displayName,
                botTitle = botTitle,
                description = row.nonBlankString("description") ?: "",
                isDefault = isDefault,
                model = row.nonBlankString("model") ?: "",
                provider = row.nonBlankString("provider") ?: "",
                source = HermesProfileDataSource.REST_API_PROFILES,
            )
        }
    }

    /**
     * 按 Hermes Desktop `apps/desktop/src/plugins/hermes-bots/labels.ts` 同款优先级解析 Chat Bot 标题：
     * `bot_title` (`ui_meta["hermes-bots"]["title"]`) → `display_name` → 默认 profile 显示 `"Hermes"` → `profileName`。
     */
    internal fun resolveChatbotName(
        profileName: String,
        botTitle: String,
        displayName: String,
        isDefault: Boolean,
    ): String {
        botTitle.trim().takeIf { it.isNotEmpty() }?.let { return it }
        displayName.trim().takeIf { it.isNotEmpty() }?.let { return it }
        if (isDefault || profileName.equals(HERMES_DEFAULT_PROFILE_KEY, ignoreCase = true)) {
            return "Hermes"
        }
        return profileName
    }

    private fun sortProfiles(list: List<HermesChatbotProfile>): List<HermesChatbotProfile> {
        val seen = LinkedHashSet<String>()
        val deduped = list.filter { seen.add(it.profileKey) }
        return deduped.sortedByDescending { it.isDefault }
    }

    private fun restHttpClient(base: OkHttpClient): OkHttpClient {
        val connectMs = base.connectTimeoutMillis.takeIf { it > 0 }?.toLong()?.coerceAtMost(CONNECT_TIMEOUT_MS)
            ?: CONNECT_TIMEOUT_MS
        val readMs = base.readTimeoutMillis.takeIf { it > 0 }?.toLong()?.coerceAtMost(READ_TIMEOUT_MS)
            ?: READ_TIMEOUT_MS
        val callMs = base.callTimeoutMillis.takeIf { it > 0 }?.toLong()?.coerceAtMost(CALL_TIMEOUT_MS)
            ?: CALL_TIMEOUT_MS
        return base.newBuilder()
            .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
            .readTimeout(readMs, TimeUnit.MILLISECONDS)
            .writeTimeout(readMs, TimeUnit.MILLISECONDS)
            .callTimeout(callMs, TimeUnit.MILLISECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun executeGetJson(http: OkHttpClient, url: String, token: String): JsonObject {
        val request = Request.Builder()
            .url(url)
            .get()
            .apply {
                if (token.isNotBlank()) header("Authorization", "Bearer $token")
            }
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body.string()
            return when (response.code) {
                in 200..299 -> {
                    runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                        ?: throw IOException("Hermes 返回了无效的 JSON 响应")
                }
                401 -> throw RestUnauthorizedException(401)
                403 -> throw HermesAuthException("没有权限读取 Hermes Profile 列表（HTTP 403）")
                404, 405, 501 -> throw RestRouteUnsupportedException(response.code)
                else -> {
                    val detail = runCatching {
                        val err = json.parseToJsonElement(text) as? JsonObject
                        err?.nonBlankString("detail") ?: err?.nonBlankString("message")
                    }.getOrNull()
                    throw HermesServerException(
                        statusCode = response.code,
                        message = detail?.let { "读取 Hermes Profile 列表失败（HTTP ${response.code}）：$it" }
                            ?: "读取 Hermes Profile 列表失败：HTTP ${response.code}",
                    )
                }
            }
        }
    }

    private fun JsonObject.nonBlankString(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun isAuthFailure(error: Throwable): Boolean {
        val chain = generateSequence(error) { it.cause }.toList()
        if (chain.any { it is HermesAuthException }) return true
        val msg = chain.mapNotNull { it.message }.joinToString(" ")
        return msg.contains("HTTP 401") || msg.contains("HTTP 403")
    }

    private fun formatError(error: Throwable): String {
        val chain = generateSequence(error) { it.cause }.toList()
        return when {
            chain.any { it is HermesAuthException } ->
                error.message?.takeIf { it.isNotBlank() } ?: "Hermes 认证已失效，请前往网络设置重新登录"
            chain.any { it is SocketTimeoutException } ->
                "连接 Hermes 网关超时，请检查服务器地址和网络"
            chain.any { it is UnknownHostException } ->
                "无法解析 Hermes 服务器域名，请检查服务器地址和网络"
            chain.any { it is ConnectException } ->
                "无法连接到 Hermes 网关，请检查服务器地址、网络或代理设置"
            chain.any { it is SSLException } ->
                "HTTPS 证书校验失败，请检查服务器地址和证书配置"
            chain.any { it is HermesRpcException } ->
                error.message?.takeIf { it.isNotBlank() } ?: "Hermes 网关拒绝了 profiles.list 请求"
            else ->
                error.message?.takeIf { it.isNotBlank() } ?: "获取 Hermes Profile 列表失败，请稍后重试"
        }
    }
}
