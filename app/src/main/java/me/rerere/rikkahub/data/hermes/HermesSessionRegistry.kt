package me.rerere.rikkahub.data.hermes

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid

@Serializable
data class HermesSessionBinding(
    val conversationId: String,
    val providerId: String,
    val profileKey: String,
    val serverSessionId: String,
    val syncedFromServer: Boolean = false,
    val syncedWorkspace: String? = null,
)

interface HermesRegistryStorage {
    fun getAll(): Map<String, String>
    fun put(key: String, value: String)
    fun remove(key: String)
}

private class SharedPrefsRegistryStorage(
    private val prefs: SharedPreferences,
) : HermesRegistryStorage {
    override fun getAll(): Map<String, String> =
        prefs.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

    override fun put(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

/**
 * 持久化维护 RikkaHub 原生 [Conversation.id] 与 Hermes 服务端 `serverSessionId` 的双向映射：
 * - 从服务端同步来的会话使用确定性 ID 并在本地登记 `syncedFromServer = true`；
 * - 用户在官方聊天页点「新对话」后首次发送时，服务端创建会话后立即绑定到本地已有的 `conversationId`，
 *   避免抽屉同步时出现重复条目；
 * - 同步剪枝只清理本仓库登记过的远端映射，绝不误删本地其他提供商（OpenAI/Claude 等）的会话。
 */
class HermesSessionRegistry internal constructor(
    private val storage: HermesRegistryStorage,
) {
    constructor(context: Context) : this(
        SharedPrefsRegistryStorage(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        ),
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val byConversationId = ConcurrentHashMap<String, HermesSessionBinding>()
    private val byRemoteKey = ConcurrentHashMap<String, HermesSessionBinding>()

    init {
        loadFromStorage()
    }

    private fun loadFromStorage() {
        for ((key, raw) in storage.getAll()) {
            if (!key.startsWith(KEY_PREFIX)) continue
            val binding = runCatching { json.decodeFromString<HermesSessionBinding>(raw) }.getOrNull()
                ?: continue
            byConversationId[binding.conversationId] = binding
            byRemoteKey[remoteKey(binding.providerId, binding.profileKey, binding.serverSessionId)] = binding
        }
    }

    fun getByConversationId(conversationId: Uuid): HermesSessionBinding? =
        byConversationId[conversationId.toString()]

    fun getByRemoteKey(providerId: Uuid, profileKey: String, serverSessionId: String): HermesSessionBinding? =
        byRemoteKey[remoteKey(providerId.toString(), hermesProfileKey(profileKey), serverSessionId)]

    fun findConversationId(providerId: Uuid, profileKey: String, serverSessionId: String): Uuid? {
        val binding = getByRemoteKey(providerId, profileKey, serverSessionId) ?: return null
        return runCatching { Uuid.parse(binding.conversationId) }.getOrNull()
    }

    /** 查找已有绑定或派生确定性 ID，并登记双向绑定与最近一次服务端同步到的 workspace。 */
    fun resolveOrRegisterSynced(
        providerId: Uuid,
        profileKey: String,
        serverSessionId: String,
        syncedWorkspace: String? = null,
    ): Uuid = synchronized(lock) {
        val normProfile = hermesProfileKey(profileKey)
        val normWorkspace = syncedWorkspace?.trim()?.takeIf { it.isNotEmpty() }
        val rKey = remoteKey(providerId.toString(), normProfile, serverSessionId)
        val existing = byRemoteKey[rKey]
        if (existing != null) {
            if (!existing.syncedFromServer || existing.syncedWorkspace != normWorkspace) {
                val updated = existing.copy(
                    syncedFromServer = true,
                    syncedWorkspace = normWorkspace,
                )
                saveLocked(updated)
            }
            return@synchronized Uuid.parse(existing.conversationId)
        }
        val convId = hermesConversationId(providerId, normProfile, serverSessionId)
        val binding = HermesSessionBinding(
            conversationId = convId.toString(),
            providerId = providerId.toString(),
            profileKey = normProfile,
            serverSessionId = serverSessionId,
            syncedFromServer = true,
            syncedWorkspace = normWorkspace,
        )
        saveLocked(binding)
        convId
    }

    fun bind(
        conversationId: Uuid,
        providerId: Uuid,
        profileKey: String,
        serverSessionId: String,
        syncedFromServer: Boolean = false,
    ): HermesSessionBinding = synchronized(lock) {
        val convKey = conversationId.toString()
        val normProfile = hermesProfileKey(profileKey)
        val previous = byConversationId[convKey]
        if (previous != null) {
            val prevRemote = remoteKey(previous.providerId, previous.profileKey, previous.serverSessionId)
            if (byRemoteKey[prevRemote]?.conversationId == convKey) {
                byRemoteKey.remove(prevRemote)
            }
        }
        val binding = HermesSessionBinding(
            conversationId = convKey,
            providerId = providerId.toString(),
            profileKey = normProfile,
            serverSessionId = serverSessionId,
            syncedFromServer = syncedFromServer || (previous?.syncedFromServer == true),
            syncedWorkspace = previous?.syncedWorkspace,
        )
        saveLocked(binding)
        binding
    }

    fun removeByConversationId(conversationId: Uuid): HermesSessionBinding? = synchronized(lock) {
        val convKey = conversationId.toString()
        val existing = byConversationId.remove(convKey) ?: return@synchronized null
        val rKey = remoteKey(existing.providerId, existing.profileKey, existing.serverSessionId)
        if (byRemoteKey[rKey]?.conversationId == convKey) {
            byRemoteKey.remove(rKey)
        }
        storage.remove("$KEY_PREFIX$convKey")
        existing
    }

    fun listSyncedBindings(providerId: Uuid, profileKey: String): List<HermesSessionBinding> {
        val pid = providerId.toString()
        val normProfile = hermesProfileKey(profileKey)
        return byConversationId.values.filter {
            it.syncedFromServer && it.providerId == pid && it.profileKey == normProfile
        }
    }

    private fun saveLocked(binding: HermesSessionBinding) {
        byConversationId[binding.conversationId] = binding
        byRemoteKey[remoteKey(binding.providerId, binding.profileKey, binding.serverSessionId)] = binding
        storage.put("$KEY_PREFIX${binding.conversationId}", json.encodeToString(binding))
    }

    private fun remoteKey(providerId: String, profileKey: String, serverSessionId: String): String =
        "$providerId|$profileKey|$serverSessionId"

    companion object {
        private const val PREFS_NAME = "hermes_native_registry_v1"
        private const val KEY_PREFIX = "bind:"
    }
}
