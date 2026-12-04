package me.rerere.ai.provider.providers.hermes

import android.content.Context
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import java.io.Closeable
import java.io.IOException

data class HermesSessionSummary(
    val id: String,
    val title: String,
    val preview: String,
    val startedAt: Double,
    val messageCount: Int,
)

/** Server session directory and chat gateways sharing one authenticated connection. */
class HermesSessions(context: Context, private val provider: ProviderSetting.Hermes) : Closeable {
    private val storage = HermesProvider.preferences(context)
    private val keyPrefix = "${HermesProvider.sessionKey(provider.baseUrl, provider.apiKey)}:server:"
    private val socket = HermesSessionSocket(provider.baseUrl.trimEnd('/'), provider.apiKey)

    suspend fun list(): List<HermesSessionSummary> {
        val wire = socket.connect()
        val rows = wire.rpc("session.list", buildJsonObject {
            if (wire.sessionAuthority) {
                put("scope", "stored")
                put("picker", true)
            }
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

    suspend fun create(requestId: String): HermesSessionSummary {
        val wire = socket.connect()
        suspend fun createWithKey(key: String) = wire.rpc("session.create", buildJsonObject {
            put("source", "gui")
            put(key, requestId)
        })
        val result = try {
            createWithKey("request_id")
        } catch (e: HermesRpcException) {
            // Standalone gateways with strict validation call this field idempotency_key.
            if (wire.sessionAuthority || e.code != 4000L || "request_id" !in e.message.orEmpty()) throw e
            createWithKey("idempotency_key")
        }
        val id = result.string("stored_session_id") ?: result.string("session_key") ?: result.string("session_id")
            ?: throw IOException("Hermes 响应缺少新会话 ID")
        return HermesSessionSummary(id, result.string("title").orEmpty(), "", 0.0, 0)
    }

    suspend fun rename(id: String, title: String): String {
        val wire = socket.connect()
        val runtimeId = wire.attachedRuntime(id) ?: wire.rpc("session.resume", buildJsonObject {
            put("session_id", id)
            put("omit_messages", true)
            put("defer_history", true)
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

    suspend fun delete(id: String) {
        val result = socket.connect().rpc("session.delete", buildJsonObject { put("session_id", id) })
        val deleted = result["deleted"] as? JsonPrimitive
        if (deleted != JsonPrimitive(id) && deleted != JsonPrimitive(true)) {
            throw IOException("Hermes 未确认删除会话")
        }
        val key = keyPrefix + id
        storage.edit().remove(key).remove("$key:seq").remove("$key:epoch").remove("$key:rt").apply()
    }

    fun gateway(id: String): HermesGateway {
        val key = keyPrefix + id
        return HermesGateway(
            baseUrl = provider.baseUrl,
            token = provider.apiKey,
            conversationId = requestScope(id),
            initialStoredId = storage.getString(key, null) ?: id,
            initialReplayState = HermesProvider.loadReplayState(storage, key),
            saveReplayState = { HermesProvider.persistReplayState(storage, key, it) },
            sharedSocket = socket,
        ) { stored ->
            if (!storage.edit().putString(key, stored).commit()) throw IOException("无法保存 Hermes 会话 ID")
        }
    }

    fun requestScope(id: String) = "server:$id"

    override fun close() = socket.close()
}
