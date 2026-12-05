package me.rerere.ai.provider.providers.hermes

import android.content.Context
import android.net.Uri
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessagePart
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.File
import java.io.IOException

data class HermesSessionSummary(
    val id: String,
    val title: String,
    val preview: String,
    val startedAt: Double,
    val messageCount: Int,
)

data class HermesOpenedSession(
    val id: String,
    val title: String,
)

/** Server session directory and chat gateways sharing one authenticated connection. */
class HermesSessions(
    context: Context,
    private val provider: ProviderSetting.Hermes,
    private val client: OkHttpClient = HermesGateway.httpClient,
) : Closeable {
    private val storage = HermesProvider.preferences(context)
    private val connKey = HermesProvider.connectionKey(provider)
    private val keyPrefix = "$connKey:server:"
    private val tokenResolver = HermesProvider.tokenResolver(context, provider, client)
    private val socket = HermesSessionSocket(
        base = provider.baseUrl.trimEnd('/'),
        token = provider.apiKey,
        client = client,
        tokenResolver = tokenResolver,
    )

    suspend fun profiles(): List<HermesProfileSummary> {
        val wire = socket.connect()
        return try {
            val result = wire.rpc("profiles.list", buildJsonObject {
                put("include_sessions", false)
            })
            parseHermesProfiles(result)
        } catch (e: HermesRpcException) {
            if (e.code == -32601L) emptyList() else throw e
        }
    }

    suspend fun list(profile: String? = null): List<HermesSessionSummary> {
        val wire = socket.connect()
        val rows = wire.rpc("session.list", buildJsonObject {
            if (wire.sessionAuthority) {
                put("scope", "stored")
                put("picker", true)
            }
            profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
        })["sessions"] as? JsonArray
            ?: throw IOException("Hermes 响应缺少会话列表")
        return rows.filterIsInstance<JsonObject>().mapNotNull { row ->
            HermesSessionSummary(
                id = row.string("id") ?: return@mapNotNull null,
                title = row.string("title").orEmpty(),
                preview = (row.string("last_reply") ?: row.string("preview")).orEmpty(),
                startedAt = (row["started_at"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                messageCount = (row["message_count"] as? JsonPrimitive)?.intOrNull ?: 0,
            )
        }
    }

    suspend fun create(requestId: String, profile: String? = null): HermesSessionSummary {
        val wire = socket.connect()
        suspend fun createWithKey(key: String) = wire.rpc("session.create", buildJsonObject {
            put("source", "gui")
            put(key, requestId)
            profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
        })
        val primaryKey = if (wire.sessionAuthority) "request_id" else "idempotency_key"
        val fallbackKey = if (primaryKey == "request_id") "idempotency_key" else "request_id"
        val result = try {
            createWithKey(primaryKey)
        } catch (e: HermesRpcException) {
            if (e.code != 4000L || primaryKey !in e.message.orEmpty()) throw e
            createWithKey(fallbackKey)
        }
        val id = result.string("stored_session_id") ?: result.string("session_key") ?: result.string("session_id")
            ?: throw IOException("Hermes 响应缺少新会话 ID")
        return HermesSessionSummary(id, result.string("title").orEmpty(), "", 0.0, 0)
    }

    suspend fun rename(id: String, title: String, profile: String? = null): String {
        val wire = socket.connect()
        val runtimeId = wire.attachedRuntime(id) ?: wire.rpc("session.resume", buildJsonObject {
            put("session_id", id)
            put("omit_messages", true)
            put("defer_history", true)
            profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
        }).string("session_id") ?: throw IOException("Hermes 响应缺少运行时会话 ID")
        wire.rpc("session.activate", buildJsonObject {
            put("session_id", runtimeId)
            put("omit_messages", true)
        })
        return wire.rpc("session.title", buildJsonObject {
            put("session_id", runtimeId)
            put("title", title)
        }).string("title") ?: throw IOException("Hermes 响应缺少新标题")
    }

    suspend fun delete(id: String, profile: String? = null) {
        val result = socket.connect().rpc("session.delete", buildJsonObject {
            put("session_id", id)
            profile?.takeIf { it.isNotBlank() }?.let { put("profile", it) }
        })
        val deleted = result["deleted"] as? JsonPrimitive
        if (deleted != JsonPrimitive(id) && deleted != JsonPrimitive(true)) {
            throw IOException("Hermes 未确认删除会话")
        }
        val key = sessionStorageKey(id, profile)
        val edit = storage.edit().remove(key).remove("$key:seq").remove("$key:epoch").remove("$key:rt")
        storage.all.keys.filter { it.startsWith("$key:attachment:") || it.startsWith("$key:uncertain:") }
            .forEach(edit::remove)
        edit.apply()
        if (lastOpenedSession(profile)?.id == id) {
            clearOpenedSession(profile)
        }
    }

    fun gateway(id: String, profile: String? = null): HermesGateway {
        val key = sessionStorageKey(id, profile)
        return HermesGateway(
            baseUrl = provider.baseUrl,
            token = provider.apiKey,
            conversationId = requestScope(id),
            initialStoredId = storage.getString(key, null) ?: id,
            ticketCallFactory = HermesGateway.ticketClient(client),
            webSocketFactory = socket.webSocketFactory,
            ticketTimeoutMs = HermesGateway.effectiveTicketTimeoutMs(client),
            connectTimeoutMs = HermesGateway.effectiveConnectTimeoutMs(client),
            initialReplayState = HermesProvider.loadReplayState(storage, key),
            saveReplayState = { HermesProvider.persistReplayState(storage, key, it) },
            sharedSocket = socket,
            isAttachmentQueueUncertain = { runtime -> storage.getBoolean("$key:uncertain:$runtime", false) },
            markAttachmentQueueUncertain = { runtime -> storage.edit().putBoolean("$key:uncertain:$runtime", true).commit() },
            localAttachment = { ref ->
                val encoded = storage.getString("$key:attachment:$ref", null)
                    ?: storage.getString("$key:attachment:image:${ref.substringAfterLast('/')}", null)
                encoded?.let { json ->
                    runCatching { Json.decodeFromString<UIMessagePart>(json) }.getOrNull()
                        ?.takeIf { part ->
                            val url = when (part) {
                                is UIMessagePart.Image -> part.url
                                is UIMessagePart.Document -> part.url
                                else -> ""
                            }
                            Uri.parse(url).path?.let { File(it).isFile } == true
                        }
                }
            },
            tokenResolver = tokenResolver,
            connectionKeyOverride = connKey,
            profile = profile?.takeIf { it.isNotBlank() },
        ) { stored ->
            if (!storage.edit().putString(key, stored).commit()) throw IOException("无法保存 Hermes 会话 ID")
        }
    }

    fun rememberAttachment(id: String, ref: String, part: UIMessagePart, profile: String? = null) {
        val key = "${sessionStorageKey(id, profile)}:attachment:"
        val encoded = Json.encodeToString<UIMessagePart>(part)
        val edit = storage.edit().putString(key + ref, encoded)
        // Native-media admission moves the staged file to a digest directory and keeps its basename.
        if (part is UIMessagePart.Image) edit.putString("${key}image:${ref.substringAfterLast('/')}", encoded)
        edit.apply()
    }

    fun savedSelectedProfile(): String? =
        storage.getString("$connKey:selected_profile", null)?.takeIf { it.isNotBlank() }

    fun rememberSelectedProfile(profileName: String?) {
        val editor = storage.edit()
        val clean = profileName?.trim()?.takeIf { it.isNotBlank() }
        if (clean == null) editor.remove("$connKey:selected_profile")
        else editor.putString("$connKey:selected_profile", clean)
        editor.apply()
    }

    fun lastOpenedSession(profile: String? = null): HermesOpenedSession? {
        val scope = openedSessionScope(profile)
        val id = storage.getString("$scope:id", null)?.takeIf { it.isNotBlank() } ?: return null
        val title = storage.getString("$scope:title", "").orEmpty()
        return HermesOpenedSession(id = id, title = title)
    }

    fun rememberOpenedSession(id: String, title: String, profile: String? = null) {
        val scope = openedSessionScope(profile)
        storage.edit()
            .putString("$scope:id", id)
            .putString("$scope:title", title)
            .apply()
    }

    fun clearOpenedSession(profile: String? = null) {
        val scope = openedSessionScope(profile)
        storage.edit()
            .remove("$scope:id")
            .remove("$scope:title")
            .apply()
    }

    fun requestScope(id: String) = "server:$id"

    private fun sessionStorageKey(id: String, profile: String?): String =
        if (profile.isNullOrBlank()) keyPrefix + id else "$keyPrefix$profile:$id"

    private fun openedSessionScope(profile: String?): String =
        if (profile.isNullOrBlank()) "$connKey:active_session" else "$connKey:active_session:$profile"

    override fun close() = socket.close()
}
