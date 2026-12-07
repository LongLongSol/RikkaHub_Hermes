package me.rerere.rikkahub.ui.components.ai

import android.content.Context
import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.ai.provider.providers.hermes.HermesModelOptionProvider
import me.rerere.ai.provider.providers.hermes.HermesModelOptionsResult
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.hermes.HermesTarget
import me.rerere.rikkahub.utils.JsonInstant
import okhttp3.OkHttpClient
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "ModelFavoritesStore"

internal const val HERMES_FAVORITES_CONFIG_KEY = "models.favorites"
internal const val HERMES_MODEL_CACHE_TTL_MS = 5 * 60_000L

internal fun hermesFavoritesProfileKey(target: HermesTarget): String =
    "${target.provider.id}|${target.profileKey}"

internal fun hermesModelOptionsCacheKey(target: HermesTarget): String =
    "${target.provider.id}|${target.provider.baseUrl.trimEnd('/')}|${target.provider.apiKey.hashCode()}|${target.profileKey}"

internal fun hermesReasoningEffortCacheKey(target: HermesTarget, scopeKey: String): String =
    "${hermesModelOptionsCacheKey(target)}|$scopeKey"

internal fun hermesModelFavoriteKey(providerSlug: String, modelId: String): String =
    "${providerSlug.trim()}/${modelId.trim()}"

internal fun matchesHermesFavoriteEntry(
    entry: String,
    provider: HermesModelOptionProvider,
    modelId: String,
): Boolean {
    val clean = entry.trim()
    if (clean.isEmpty()) return false
    val slash = clean.indexOf('/')
    return if (slash > 0) {
        val entryProvider = clean.substring(0, slash)
        val entryModel = clean.substring(slash + 1)
        provider.matchesProvider(entryProvider) && entryModel == modelId
    } else {
        clean == modelId
    }
}

internal fun isHermesModelFavorited(
    favorites: List<String>,
    provider: HermesModelOptionProvider,
    modelId: String,
): Boolean = favorites.any { matchesHermesFavoriteEntry(it, provider, modelId) }

internal fun toggleHermesModelFavorite(
    favorites: List<String>,
    provider: HermesModelOptionProvider,
    modelId: String,
): List<String> {
    val canonical = hermesModelFavoriteKey(provider.slug, modelId)
    val alreadyFavorited = isHermesModelFavorited(favorites, provider, modelId)
    return if (alreadyFavorited) {
        favorites.filterNot { matchesHermesFavoriteEntry(it, provider, modelId) }
    } else {
        (favorites + canonical).distinct()
    }
}

private sealed interface GatewayFavoritesReadResult {
    data class Found(val favorites: List<String>) : GatewayFavoritesReadResult
    data object Missing : GatewayFavoritesReadResult
    data object Unreachable : GatewayFavoritesReadResult
}

internal object HermesModelFavoritesStore {
    internal data class CacheLookup<T>(
        val value: T,
        val fresh: Boolean,
    )

    private data class CachedEntry<T>(
        val value: T,
        val fetchedAtMs: Long,
        val credentialVersion: Long,
    )

    private val syncedProfiles: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private val optionsCache = ConcurrentHashMap<String, CachedEntry<HermesModelOptionsResult>>()
    private val reasoningEffortCache = ConcurrentHashMap<String, CachedEntry<String>>()

    fun lookupCachedOptions(
        key: String,
        nowMs: Long = System.currentTimeMillis(),
    ): CacheLookup<HermesModelOptionsResult>? {
        val entry = optionsCache[key] ?: return null
        val fresh = entry.credentialVersion == HermesCredentialStore.version.value &&
            (nowMs - entry.fetchedAtMs) in 0 until HERMES_MODEL_CACHE_TTL_MS
        return CacheLookup(value = entry.value, fresh = fresh)
    }

    fun getCachedOptions(loadKey: String): HermesModelOptionsResult? = optionsCache[loadKey]?.value

    fun putCachedOptions(
        loadKey: String,
        options: HermesModelOptionsResult,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        optionsCache[loadKey] = CachedEntry(
            value = options,
            fetchedAtMs = nowMs,
            credentialVersion = HermesCredentialStore.version.value,
        )
    }

    fun updateCachedSelectedModel(
        loadKey: String,
        provider: String,
        model: String,
    ) {
        val existing = optionsCache[loadKey] ?: return
        optionsCache[loadKey] = existing.copy(
            value = existing.value.copy(
                provider = provider,
                model = model,
            ),
        )
    }

    fun lookupCachedReasoningEffort(
        key: String,
        nowMs: Long = System.currentTimeMillis(),
    ): CacheLookup<String>? {
        val entry = reasoningEffortCache[key] ?: return null
        val fresh = entry.credentialVersion == HermesCredentialStore.version.value &&
            (nowMs - entry.fetchedAtMs) in 0 until HERMES_MODEL_CACHE_TTL_MS
        return CacheLookup(value = entry.value, fresh = fresh)
    }

    fun getCachedReasoningEffort(loadKey: String): String? = reasoningEffortCache[loadKey]?.value

    fun putCachedReasoningEffort(
        loadKey: String,
        effort: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        reasoningEffortCache[loadKey] = CachedEntry(
            value = effort,
            fetchedAtMs = nowMs,
            credentialVersion = HermesCredentialStore.version.value,
        )
    }

    fun invalidateModelCache() {
        optionsCache.clear()
        reasoningEffortCache.clear()
    }

    /**
     * 后台同步 Hermes 收藏列表（不阻塞 UI，不弹错误）：
     * - 若上次写回网关失败（dirty），先补传本地缓存；
     * - 否则每个进程内对同一 profile 只从网关 `config.get(models.favorites)` 拉取一次并落盘；
     * - 键不存在时按空处理；网关不可达时静默保留本地缓存。
     */
    suspend fun syncIfNeeded(
        context: Context,
        target: HermesTarget,
        client: OkHttpClient,
        settingsStore: SettingsStore,
    ) {
        val cacheKey = hermesFavoritesProfileKey(target)
        val settings = settingsStore.awaitLoaded()

        if (cacheKey in settings.hermesFavoriteModelsDirty) {
            val localFavorites = settings.hermesFavoriteModels[cacheKey].orEmpty()
            val pushed = writeFavoritesToGateway(context, target, client, localFavorites)
            if (pushed) {
                settingsStore.clearHermesFavoriteModelsDirtyIfMatches(cacheKey, localFavorites)
                syncedProfiles.add(cacheKey)
            }
            return
        }

        if (cacheKey in syncedProfiles) return

        when (val result = readFavoritesFromGateway(context, target, client)) {
            is GatewayFavoritesReadResult.Found -> {
                val latest = settingsStore.settingsFlow.value
                if (cacheKey !in latest.hermesFavoriteModelsDirty) {
                    settingsStore.updateHermesFavoriteModels(
                        profileCacheKey = cacheKey,
                        favorites = result.favorites,
                        markDirty = false,
                    )
                }
                syncedProfiles.add(cacheKey)
            }

            GatewayFavoritesReadResult.Missing -> {
                syncedProfiles.add(cacheKey)
            }

            GatewayFavoritesReadResult.Unreachable -> Unit
        }
    }

    /** 将本地已更新的收藏列表异步写回网关；失败时保留 dirty 标记待下次启动补传。 */
    suspend fun pushToGateway(
        context: Context,
        target: HermesTarget,
        client: OkHttpClient,
        settingsStore: SettingsStore,
        favorites: List<String>,
    ) {
        val cacheKey = hermesFavoritesProfileKey(target)
        val pushed = writeFavoritesToGateway(context, target, client, favorites)
        if (pushed) {
            settingsStore.clearHermesFavoriteModelsDirtyIfMatches(cacheKey, favorites)
            syncedProfiles.add(cacheKey)
        }
    }

    private suspend fun readFavoritesFromGateway(
        context: Context,
        target: HermesTarget,
        client: OkHttpClient,
    ): GatewayFavoritesReadResult = withContext(Dispatchers.IO) {
        val (closeable, rpc) = HermesGateway.openComposerRpc(
            context = context,
            provider = target.provider,
            client = client,
            profile = target.profileName,
            draftId = "",
            storedSessionId = { null },
            onSessionCreated = {},
        )
        try {
            val response = rpc(
                "config.get",
                buildJsonObject {
                    put("key", HERMES_FAVORITES_CONFIG_KEY)
                },
            )
            val parsed = parseFavoritesValue(response["value"])
            if (parsed == null) {
                GatewayFavoritesReadResult.Missing
            } else {
                GatewayFavoritesReadResult.Found(parsed)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Failed to read $HERMES_FAVORITES_CONFIG_KEY from gateway, using cache", e)
            GatewayFavoritesReadResult.Unreachable
        } finally {
            runCatching { closeable.close() }
        }
    }

    private suspend fun writeFavoritesToGateway(
        context: Context,
        target: HermesTarget,
        client: OkHttpClient,
        favorites: List<String>,
    ): Boolean = withContext(Dispatchers.IO) {
        val normalized = favorites.mapNotNull { it.trim().takeIf { item -> item.isNotEmpty() } }.distinct()
        val (closeable, rpc) = HermesGateway.openComposerRpc(
            context = context,
            provider = target.provider,
            client = client,
            profile = target.profileName,
            draftId = "",
            storedSessionId = { null },
            onSessionCreated = {},
        )
        try {
            rpc(
                "config.set",
                buildJsonObject {
                    put("key", HERMES_FAVORITES_CONFIG_KEY)
                    put("value", JsonArray(normalized.map { JsonPrimitive(it) }))
                    put("scope", "global")
                },
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Failed to write $HERMES_FAVORITES_CONFIG_KEY to gateway, kept dirty in local cache", e)
            false
        } finally {
            runCatching { closeable.close() }
        }
    }

    private fun parseFavoritesValue(element: JsonElement?): List<String>? {
        if (element == null || element is JsonNull) return null
        return when (element) {
            is JsonArray -> element.mapNotNull { item ->
                (item as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            }.distinct()

            is JsonPrimitive -> {
                val raw = element.contentOrNull?.trim().orEmpty()
                if (raw.isEmpty()) {
                    null
                } else if (raw.startsWith("[")) {
                    runCatching { JsonInstant.decodeFromString<List<String>>(raw) }
                        .getOrNull()
                        ?.mapNotNull { it.trim().takeIf { item -> item.isNotEmpty() } }
                        ?.distinct()
                } else {
                    raw.split(",").mapNotNull { it.trim().takeIf { item -> item.isNotEmpty() } }.distinct()
                }
            }

            else -> null
        }
    }
}

internal val StarFilledIcon: ImageVector
    get() {
        if (_starFilledIcon != null) return _starFilledIcon!!
        _starFilledIcon = ImageVector.Builder(
            name = "StarFilled",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                // 单色矢量图标剪影：需保持不透明纯黑填充，由调用方 Icon(tint = ...) 着主题色
                fill = SolidColor(Color.Black),
                fillAlpha = 1.0f,
                stroke = null,
                strokeAlpha = 1.0f,
                strokeLineWidth = 1.0f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Miter,
                strokeLineMiter = 1.0f,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(12.0f, 17.27f)
                lineTo(18.18f, 21.0f)
                lineTo(16.54f, 13.97f)
                lineTo(22.0f, 9.24f)
                lineTo(14.81f, 8.63f)
                lineTo(12.0f, 2.0f)
                lineTo(9.19f, 8.63f)
                lineTo(2.0f, 9.24f)
                lineTo(7.46f, 13.97f)
                lineTo(5.82f, 21.0f)
                close()
            }
        }.build()
        return _starFilledIcon!!
    }

private var _starFilledIcon: ImageVector? = null

internal val StarOutlineIcon: ImageVector
    get() {
        if (_starOutlineIcon != null) return _starOutlineIcon!!
        _starOutlineIcon = ImageVector.Builder(
            name = "StarOutline",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                // 单色矢量图标剪影：需保持不透明纯黑填充，由调用方 Icon(tint = ...) 着主题色
                fill = SolidColor(Color.Black),
                fillAlpha = 1.0f,
                stroke = null,
                strokeAlpha = 1.0f,
                strokeLineWidth = 1.0f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Miter,
                strokeLineMiter = 1.0f,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(22.0f, 9.24f)
                lineTo(14.81f, 8.62f)
                lineTo(12.0f, 2.0f)
                lineTo(9.19f, 8.63f)
                lineTo(2.0f, 9.24f)
                lineTo(7.46f, 13.97f)
                lineTo(5.82f, 21.0f)
                lineTo(12.0f, 17.27f)
                lineTo(18.18f, 21.0f)
                lineTo(16.55f, 13.97f)
                lineTo(22.0f, 9.24f)
                close()
                moveTo(12.0f, 15.4f)
                lineTo(8.24f, 17.67f)
                lineTo(9.24f, 13.39f)
                lineTo(5.92f, 10.51f)
                lineTo(10.3f, 10.13f)
                lineTo(12.0f, 6.1f)
                lineTo(13.71f, 10.14f)
                lineTo(18.09f, 10.52f)
                lineTo(14.77f, 13.4f)
                lineTo(15.77f, 17.68f)
                lineTo(12.0f, 15.4f)
                close()
            }
        }.build()
        return _starOutlineIcon!!
    }

private var _starOutlineIcon: ImageVector? = null
