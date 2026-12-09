package me.rerere.rikkahub.data.hermes

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    private val modelStatesByConversationId = ConcurrentHashMap<String, HermesSessionModelState>()
    private val _modelStates = MutableStateFlow<Map<String, HermesSessionModelState>>(emptyMap())
    private val _sessionBoundFlow = MutableSharedFlow<HermesSessionBinding>(extraBufferCapacity = 16)
    val sessionBoundFlow: SharedFlow<HermesSessionBinding> = _sessionBoundFlow.asSharedFlow()

    init {
        loadFromStorage()
    }

    private fun loadFromStorage() {
        for ((key, raw) in storage.getAll()) {
            when {
                key.startsWith(KEY_PREFIX) -> {
                    val binding = runCatching { json.decodeFromString<HermesSessionBinding>(raw) }.getOrNull()
                        ?: continue
                    byConversationId[binding.conversationId] = binding
                    byRemoteKey[remoteKey(binding.providerId, binding.profileKey, binding.serverSessionId)] = binding
                }
                key.startsWith(MODEL_KEY_PREFIX) -> {
                    val convKey = key.removePrefix(MODEL_KEY_PREFIX)
                    if (convKey.isBlank()) continue
                    val state = runCatching { json.decodeFromString<HermesSessionModelState>(raw) }.getOrNull()
                        ?: continue
                    modelStatesByConversationId[convKey] = state
                }
            }
        }
        _modelStates.value = modelStatesByConversationId.toMap()
    }

    fun getModelState(conversationId: Uuid): HermesSessionModelState? =
        modelStatesByConversationId[conversationId.toString()]

    fun observeModelState(conversationId: Uuid): Flow<HermesSessionModelState?> {
        val convKey = conversationId.toString()
        return _modelStates.map { it[convKey] }.distinctUntilChanged()
    }

    /** 草稿期（尚无服务端 sessionId）在本地暂存会话级模型，待会话创建后补发 config.set。 */
    fun stashDraftModel(
        conversationId: Uuid,
        provider: String?,
        model: String,
    ): HermesSessionModelState = synchronized(lock) {
        val convKey = conversationId.toString()
        val prev = modelStatesByConversationId[convKey] ?: HermesSessionModelState()
        val updated = prev.copy(
            provider = provider?.trim()?.takeIf { it.isNotEmpty() } ?: prev.provider,
            model = model.trim(),
            pendingModelSync = true,
            serverModelOverride = null,
            serverProviderOverride = null,
        )
        saveModelStateLocked(convKey, updated)
        updated
    }

    /** 草稿期（尚无服务端 sessionId）在本地暂存会话级推理档位，待会话创建后补发 config.set。 */
    fun stashDraftReasoningEffort(
        conversationId: Uuid,
        effort: String,
    ): HermesSessionModelState = synchronized(lock) {
        val convKey = conversationId.toString()
        val prev = modelStatesByConversationId[convKey] ?: HermesSessionModelState()
        val updated = prev.copy(
            reasoningEffort = effort.trim().lowercase(),
            pendingReasoningSync = true,
        )
        saveModelStateLocked(convKey, updated)
        updated
    }

    /** 会话级 config.set(key="model") 成功后落盘该会话的模型与服务端覆盖值。 */
    fun recordSessionModelSwitch(
        conversationId: Uuid,
        provider: String?,
        model: String,
    ): HermesSessionModelState = synchronized(lock) {
        val convKey = conversationId.toString()
        val prev = modelStatesByConversationId[convKey] ?: HermesSessionModelState()
        val cleanModel = model.trim()
        val cleanProvider = provider?.trim()?.takeIf { it.isNotEmpty() } ?: prev.provider
        val updated = prev.copy(
            provider = cleanProvider,
            model = cleanModel,
            pendingModelSync = false,
            serverModelOverride = cleanModel,
            serverProviderOverride = cleanProvider,
        )
        saveModelStateLocked(convKey, updated)
        updated
    }

    /** 会话级 config.set(key="reasoning") 成功后落盘该会话的推理档位。 */
    fun recordSessionReasoningEffort(
        conversationId: Uuid,
        effort: String,
    ): HermesSessionModelState = synchronized(lock) {
        val convKey = conversationId.toString()
        val prev = modelStatesByConversationId[convKey] ?: HermesSessionModelState()
        val updated = prev.copy(
            reasoningEffort = effort.trim().lowercase(),
            pendingReasoningSync = false,
        )
        saveModelStateLocked(convKey, updated)
        updated
    }

    /** 服务端 session.resume / session.info 推送了更新的真实模型时同步本地会话记录（不覆盖未补发的草稿选择）。 */
    fun syncServerObservedModel(
        conversationId: Uuid,
        model: String?,
        provider: String?,
    ) = synchronized(lock) {
        val cleanModel = model?.trim()?.takeIf { it.isNotEmpty() } ?: return@synchronized
        val cleanProvider = provider?.trim()?.takeIf { it.isNotEmpty() }
        val convKey = conversationId.toString()
        val prev = modelStatesByConversationId[convKey] ?: HermesSessionModelState()
        if (prev.pendingModelSync) return@synchronized
        val updated = prev.copy(
            model = cleanModel,
            provider = cleanProvider ?: prev.provider,
            serverModelOverride = if (prev.serverModelOverride == cleanModel) prev.serverModelOverride else null,
            serverProviderOverride = if (prev.serverModelOverride == cleanModel) {
                cleanProvider ?: prev.serverProviderOverride
            } else {
                null
            },
        )
        if (updated != prev) {
            saveModelStateLocked(convKey, updated)
        }
    }

    /** 草稿补发 config.set(key="model") 失败时回滚未生效的本地暂存模型。 */
    fun rollbackPendingModel(conversationId: Uuid) = synchronized(lock) {
        val convKey = conversationId.toString()
        val prev = modelStatesByConversationId[convKey] ?: return@synchronized
        if (!prev.pendingModelSync) return@synchronized
        val updated = prev.copy(
            model = prev.serverModelOverride,
            provider = prev.serverProviderOverride,
            pendingModelSync = false,
        )
        if (updated.model == null && updated.reasoningEffort == null && updated.serverModelOverride == null) {
            removeModelStateLocked(convKey)
        } else {
            saveModelStateLocked(convKey, updated)
        }
    }

    /** 草稿补发 config.set(key="reasoning") 失败时回滚未生效的本地暂存推理档位。 */
    fun rollbackPendingReasoning(conversationId: Uuid) = synchronized(lock) {
        val convKey = conversationId.toString()
        val prev = modelStatesByConversationId[convKey] ?: return@synchronized
        if (!prev.pendingReasoningSync) return@synchronized
        val updated = prev.copy(
            reasoningEffort = null,
            pendingReasoningSync = false,
        )
        if (updated.model == null && updated.reasoningEffort == null && updated.serverModelOverride == null) {
            removeModelStateLocked(convKey)
        } else {
            saveModelStateLocked(convKey, updated)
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
        _sessionBoundFlow.tryEmit(binding)
        binding
    }

    fun removeByConversationId(conversationId: Uuid): HermesSessionBinding? = synchronized(lock) {
        val convKey = conversationId.toString()
        removeModelStateLocked(convKey)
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

    private fun saveModelStateLocked(convKey: String, state: HermesSessionModelState) {
        modelStatesByConversationId[convKey] = state
        storage.put("$MODEL_KEY_PREFIX$convKey", json.encodeToString(state))
        _modelStates.value = modelStatesByConversationId.toMap()
    }

    private fun removeModelStateLocked(convKey: String) {
        if (modelStatesByConversationId.remove(convKey) != null) {
            storage.remove("$MODEL_KEY_PREFIX$convKey")
            _modelStates.value = modelStatesByConversationId.toMap()
        }
    }

    private fun remoteKey(providerId: String, profileKey: String, serverSessionId: String): String =
        "$providerId|$profileKey|$serverSessionId"

    companion object {
        private const val PREFS_NAME = "hermes_native_registry_v1"
        private const val KEY_PREFIX = "bind:"
        private const val MODEL_KEY_PREFIX = "model:"
    }
}
