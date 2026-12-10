package me.rerere.rikkahub.data.hermes

import android.app.Application
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import me.rerere.ai.agent.AgentEvent
import me.rerere.ai.agent.AgentFinishReason
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAttachmentQueueException
import me.rerere.ai.provider.providers.hermes.HermesAuthException
import me.rerere.ai.provider.providers.hermes.HermesBranchResult
import me.rerere.ai.provider.providers.hermes.HermesConnectionState
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.ai.provider.providers.hermes.HermesProcess
import me.rerere.ai.provider.providers.hermes.HermesProcessStatus
import me.rerere.ai.provider.providers.hermes.HermesPromptSubmitResult
import me.rerere.ai.provider.providers.hermes.HermesPromptTruncation
import me.rerere.ai.provider.providers.hermes.HermesProvider
import me.rerere.ai.provider.providers.hermes.HermesRestUnsupportedException
import me.rerere.ai.provider.providers.hermes.HermesRpcException
import me.rerere.ai.provider.providers.hermes.HermesSessionMetrics
import me.rerere.ai.provider.providers.hermes.HermesSessions
import me.rerere.ai.provider.providers.hermes.HermesTodoState
import me.rerere.ai.provider.providers.hermes.HermesTranscriptSnapshot
import me.rerere.ai.provider.providers.hermes.decodeHermesHistoryRows
import me.rerere.ai.provider.providers.hermes.normalizeHermesWorkspaceName
import me.rerere.ai.ui.HERMES_DISPLAY_KIND_HIDDEN
import me.rerere.ai.ui.HERMES_SYSTEM_HINT_DISPLAY_KINDS
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.fts.HermesSearchCache
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Folder
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import okhttp3.OkHttpClient
import org.koin.core.context.GlobalContext
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.uuid.Uuid

private const val TAG = "HermesSessionHub"
const val HERMES_HISTORY_PAGE_SIZE = 30
private const val HERMES_SESSION_LIST_LIMIT = 100
private const val HANDLE_IDLE_EVICT_MS = 15_000L
private const val PROCESS_ACTIVE_POLL_MS = 3_000L
private const val PROCESS_IDLE_POLL_MS = 15_000L
private const val PROCESS_REFRESH_MIN_GAP_MS = 1_000L
private const val PROJECT_PREFS_NAME = "hermes_project_prefs_v1"
private const val KEY_TARGET_PROJECT_OVERRIDE = "target_project_override"
private const val SEARCH_BACKFILL_PAGE_SIZE = 100
private const val HERMES_ATTACHMENT_WRITE_TIMEOUT_MS = 300_000L
private const val SIDE_QUESTION_REFRESH_COOLDOWN_MS = 3_000L

data class HermesProjectSelection(
    val assistantId: Uuid?,
    val folderId: Uuid?,
)

data class HermesPrependedEvent(
    val token: Long,
    val addedNodeCount: Int,
)

data class HermesHistoryState(
    val initialLoading: Boolean = false,
    val isLoadingOlder: Boolean = false,
    val hasMoreOlder: Boolean = false,
    val loadedRawCount: Int = 0,
    val totalMessageCount: Int? = null,
    val prependedEvent: HermesPrependedEvent? = null,
)

enum class HermesBtwStatus {
    PENDING,
    COMPLETED,
    FAILED,
}

data class HermesBtwEntry(
    val id: String,
    val question: String,
    val answer: String = "",
    val taskId: String? = null,
    val status: HermesBtwStatus = HermesBtwStatus.PENDING,
    val errorMessage: String? = null,
    val createdAtMillis: Long = System.currentTimeMillis(),
)

interface HermesConversationCallbacks {
    suspend fun applyHermesHistory(
        conversationId: Uuid,
        messages: List<UIMessage>,
        modelId: Uuid,
        tailAnchorId: Uuid?,
        onlyIfEmpty: Boolean = false,
    )

    fun attachResumedHermesTurn(
        conversationId: Uuid,
        resumed: HermesGateway.ResumedTurn,
    )

    fun syncHermesConversationSummary(conversation: Conversation, syncFolder: Boolean = false)

    fun isConversationGenerating(conversationId: Uuid): Boolean
}

/**
 * 统一的 Hermes 原生同步与运行时协调中心：
 * - 将 Hermes 服务端 `profiles.list` 映射同步到 RikkaHub 原生 `Settings.assistants`；
 * - 将服务端非定时任务会话同步到 RikkaHub 原生 `ConversationRepository`（仅元数据行，无消息体重复落盘）；
 * - 为当前打开的 Hermes 会话管理 REST 分页懒加载（首批 30 条，上滑继续拉取更早批次）与轻量延迟 WS 长连接，
 *   提供连接状态、用量条、todo 卡片、审批/澄清面板作用域以及文本/图片/文件全链路流式发送。
 */
class HermesSessionHub(
    private val context: Application,
    private val appScope: AppScope,
    private val settingsStore: SettingsStore,
    private val conversationRepo: ConversationRepository,
    private val folderRepo: FolderRepository,
    private val okHttpClient: OkHttpClient,
    val registry: HermesSessionRegistry,
    val sideQuestions: SideQuestionIndex,
) {
    private data class SessionsPoolEntry(
        val signature: String,
        val sessions: HermesSessions,
    )

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.w(TAG, "Unhandled HermesSessionHub error", throwable)
    }
    private val hubScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private val sessionsPool = ConcurrentHashMap<Uuid, SessionsPoolEntry>()
    private val poolLock = Any()
    private val dedupeMutex = Mutex()
    private val profileSyncMutex = Mutex()
    private val sessionSyncMutex = Mutex()
    private val prependedTokenSeq = AtomicLong(1L)
    private val lastSideQuestionRefreshAt = AtomicLong(0L)

    @Volatile
    private var callbacks: HermesConversationCallbacks? = null

    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    private val _syncError = MutableStateFlow<String?>(null)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()

    private val projectPrefs = context.getSharedPreferences(PROJECT_PREFS_NAME, Context.MODE_PRIVATE)
    private val _targetProjectOverride = MutableStateFlow(
        normalizeHermesWorkspaceName(projectPrefs.getString(KEY_TARGET_PROJECT_OVERRIDE, null)),
    )
    /** 调试/测试期显式指定的默认目标项目名（如 `testproject`）；null 表示遵循默认项目或抽屉手选。 */
    val targetProjectOverride: StateFlow<String?> = _targetProjectOverride.asStateFlow()

    private val _projectSelectionRequests = MutableSharedFlow<HermesProjectSelection>(extraBufferCapacity = 8)
    val projectSelectionRequests: SharedFlow<HermesProjectSelection> = _projectSelectionRequests.asSharedFlow()

    private val _modelSwitchNotices = MutableSharedFlow<HermesModelSwitchNotice>(extraBufferCapacity = 8)
    val modelSwitchNotices: SharedFlow<HermesModelSwitchNotice> = _modelSwitchNotices.asSharedFlow()

    private val handles = ConcurrentHashMap<Uuid, LiveHandle>()
    private val searchDatabase by lazy { GlobalContext.get().get<AppDatabase>() }
    private val searchCache by lazy { HermesSearchCache(searchDatabase) }
    // 仅针对 Hermes 会话/附件通道放宽写超时（支持 10-20MB Base64 帧），不改动全局 OkHttpClient 与普通文本请求超时。
    private val hermesUploadAwareClient: OkHttpClient by lazy {
        val writeTimeoutMs = if (okHttpClient.writeTimeoutMillis == 0) {
            0L
        } else {
            maxOf(okHttpClient.writeTimeoutMillis.toLong(), HERMES_ATTACHMENT_WRITE_TIMEOUT_MS)
        }
        okHttpClient.newBuilder()
            .writeTimeout(writeTimeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(0L, TimeUnit.MILLISECONDS)
            .build()
    }

    init {
        // 启动时执行一次存量 Hermes 重复助手收敛（保留有会话绑定的条目并迁移会话引用）。
        hubScope.launch {
            runCatching { migrateDuplicateHermesAssistantsIfNeeded() }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Startup Hermes assistant dedupe failed", e)
                }
        }
        // 凭据更新（登录 / 登出）后自动清理旧连接池并触发同步。
        hubScope.launch {
            var initialized = false
            HermesCredentialStore.version.collect {
                if (!initialized) {
                    initialized = true
                    return@collect
                }
                resetConnections()
                runCatching { syncProfilesAndSessions() }
            }
        }
        // 草稿会话在任意入口（首次发送、Composer 命令或外部绑定）获得 serverSessionId 后立即补发待同步的 config.set。
        hubScope.launch {
            registry.sessionBoundFlow.collect { binding ->
                val convId = runCatching { Uuid.parse(binding.conversationId) }.getOrNull() ?: return@collect
                val state = registry.getModelState(convId) ?: return@collect
                if (!state.pendingModelSync && !state.pendingReasoningSync) return@collect
                val settings = settingsStore.awaitLoaded()
                val target = resolveTargetForBinding(settings, binding, fallback = null) ?: return@collect
                if (!hasCredentials(target.provider)) return@collect
                launch {
                    getOrCreateHandle(convId).flushPendingSessionConfigIfNeeded(target, binding.serverSessionId)
                }
            }
        }
    }

    fun registerCallbacks(delegate: HermesConversationCallbacks) {
        callbacks = delegate
    }

    fun clearSyncError() {
        _syncError.value = null
    }

    /** 同步设置新建会话默认落入的项目名（null / 空串 / default 表示清除覆盖，回落默认项目）。 */
    fun setTargetProjectOverrideSync(projectName: String?): String? {
        val normalized = normalizeHermesWorkspaceName(projectName)
        _targetProjectOverride.value = normalized
        val editor = projectPrefs.edit()
        if (normalized == null) {
            editor.remove(KEY_TARGET_PROJECT_OVERRIDE)
        } else {
            editor.putString(KEY_TARGET_PROJECT_OVERRIDE, normalized)
        }
        editor.apply()
        return normalized
    }

    fun clearTargetProjectOverride() {
        setTargetProjectOverrideSync(null)
    }

    /** 若当前存在显式指定的目标项目覆盖，为指定助手查找或自动创建该项目对应的文件夹。 */
    suspend fun resolveTargetProjectFolder(assistantId: Uuid): Folder? {
        val overrideName = _targetProjectOverride.value ?: return null
        return folderRepo.getOrCreateFolder(
            assistantId = assistantId,
            name = overrideName,
            preferredId = hermesWorkspaceFolderId(assistantId, overrideName),
        )
    }

    /**
     * 切换（并在不存在时自动创建）指定项目，通知抽屉选中该项目；
     * [pinForNewSessions] 为 true 时同时记录为新建会话的默认落点（传 null/空串/"default" 则清回默认项目）。
     */
    suspend fun selectOrCreateProject(
        projectName: String?,
        assistantId: Uuid? = null,
        pinForNewSessions: Boolean = true,
    ): Folder? {
        val normalized = normalizeHermesWorkspaceName(projectName)
        if (pinForNewSessions) {
            setTargetProjectOverrideSync(normalized)
        }
        val targetAssistantId = assistantId ?: settingsStore.awaitLoaded().getCurrentAssistant().id
        val folder = normalized?.let { name ->
            folderRepo.getOrCreateFolder(
                assistantId = targetAssistantId,
                name = name,
                preferredId = hermesWorkspaceFolderId(targetAssistantId, name),
            )
        }
        _projectSelectionRequests.tryEmit(
            HermesProjectSelection(
                assistantId = targetAssistantId,
                folderId = folder?.id,
            ),
        )
        return folder
    }

    fun isHermesBound(conversationId: Uuid): Boolean =
        registry.getByConversationId(conversationId) != null

    fun hasCredentials(provider: ProviderSetting.Hermes): Boolean {
        if (!provider.enabled || provider.baseUrl.isBlank()) return false
        val store = HermesCredentialStore.forContext(context)
        return store.load(provider.id.toString()) != null || provider.apiKey.isNotBlank()
    }

    private fun sessionsFor(provider: ProviderSetting.Hermes): HermesSessions {
        val credVersion = HermesCredentialStore.version.value
        val signature = "${provider.baseUrl.trimEnd('/')}|${provider.apiKey}|$credVersion"
        synchronized(poolLock) {
            val existing = sessionsPool[provider.id]
            if (existing != null && existing.signature == signature) {
                return existing.sessions
            }
            existing?.sessions?.let { old -> runCatching { old.close() } }
            val created = HermesSessions(context, provider, hermesUploadAwareClient)
            sessionsPool[provider.id] = SessionsPoolEntry(signature, created)
            return created
        }
    }

    private fun resetConnections() {
        // 就地重置句柄内的底层连接而不移除 LiveHandle，确保已打开 ChatVM 持有的 StateFlow 订阅持续有效。
        handles.values.forEach { it.resetForCredentialChange() }
        synchronized(poolLock) {
            sessionsPool.values.forEach { runCatching { it.sessions.close() } }
            sessionsPool.clear()
        }
        lastSideQuestionRefreshAt.set(0L)
        sideQuestions.resetSyncStateForCredentialChange()
    }

    // ---- 1. Profile -> 原生 Assistant 同步 + 会话列表 -> 原生 ConversationEntity 同步 ----

    suspend fun syncProfilesAndSessions(assistantId: Uuid? = null) {
        val settings = settingsStore.awaitLoaded()
        val hermesProviders = settings.providers
            .filterIsInstance<ProviderSetting.Hermes>()
            .filter(::hasCredentials)
        if (hermesProviders.isEmpty()) {
            _syncError.value = null
            return
        }

        _syncing.value = true
        try {
            var lastError: Throwable? = null
            for (provider in hermesProviders) {
                runCatching { ensureHermesModelAndSyncProfiles(provider) }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        Log.w(TAG, "syncProfiles failed for ${provider.id}", e)
                        lastError = e
                    }
            }
            val latestSettings = settingsStore.awaitLoaded()
            val targetAssistant = assistantId?.let { latestSettings.getAssistantById(it) }
                ?: latestSettings.getCurrentAssistant()
            if (latestSettings.resolveHermesTarget(targetAssistant) != null) {
                runCatching { syncSessionsForAssistantInternal(targetAssistant.id) }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        Log.w(TAG, "syncSessionsForAssistant failed for ${targetAssistant.id}", e)
                        lastError = e
                    }
            }
            _syncError.value = lastError?.let { formatSyncError(it) }
        } finally {
            _syncing.value = false
        }
    }

    suspend fun syncSessionsForAssistant(assistantId: Uuid) {
        val settings = settingsStore.awaitLoaded()
        val assistant = settings.getAssistantById(assistantId) ?: return
        val target = settings.resolveHermesTarget(assistant) ?: return
        if (!hasCredentials(target.provider)) return

        _syncing.value = true
        try {
            syncSessionsForAssistantInternal(assistantId)
            _syncError.value = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "syncSessionsForAssistant failed for $assistantId", e)
            _syncError.value = formatSyncError(e)
        } finally {
            _syncing.value = false
        }
    }

    /**
     * 存量 Hermes 重复助手去重迁移（幂等，带诊断日志）：
     * 以 `(providerId, profileKey)` 为唯一键，保留会话数最多的助手，将其他重复条目的会话与文件夹引用转过去。
     * 用户自建本地助手不受影响。
     */
    suspend fun migrateDuplicateHermesAssistantsIfNeeded(): Int = dedupeMutex.withLock {
        val currentSettings = settingsStore.awaitLoaded()
        val counts = runCatching { conversationRepo.countConversationsByAssistant() }
            .onFailure { Log.w(TAG, "Failed to count conversations before Hermes assistant dedupe", it) }
            .getOrDefault(emptyMap())
        val plan = dedupeHermesProfileAssistants(currentSettings, counts)
        if (!plan.hasChanges) return@withLock 0

        for ((sourceId, targetId) in plan.mergedIdMap) {
            val movedConversations = runCatching {
                conversationRepo.reassignAssistant(sourceId, targetId)
            }.onFailure { e ->
                Log.w(TAG, "Failed to reassign conversations from $sourceId to $targetId", e)
            }.getOrDefault(0)
            val movedFolders = runCatching {
                folderRepo.reassignAssistant(sourceId, targetId)
            }.onFailure { e ->
                Log.w(TAG, "Failed to reassign folders from $sourceId to $targetId", e)
            }.getOrDefault(0)
            Log.i(
                TAG,
                "Hermes assistant dedupe: merged $sourceId -> $targetId " +
                    "(sourceConvs=${counts[sourceId] ?: 0}, targetConvs=${counts[targetId] ?: 0}, " +
                    "reassignedConvs=$movedConversations, reassignedFolders=$movedFolders)",
            )
        }

        var finalActiveId: Uuid? = null
        settingsStore.update { old ->
            val applied = dedupeHermesProfileAssistants(old, counts).settings
            finalActiveId = applied.assistantId
            applied
        }
        Log.i(
            TAG,
            "Hermes assistant dedupe finished: removed ${plan.mergedIdMap.size} duplicate assistant(s), " +
                "activeAssistantId=$finalActiveId",
        )
        plan.mergedIdMap.size
    }

    /** 将已拉取的 Hermes profile（含 REST `bot_title`）就地同步到原生助手并确保无重复。 */
    suspend fun syncFetchedProfiles(
        provider: ProviderSetting.Hermes,
        profiles: List<HermesChatbotProfile>,
    ) {
        if (profiles.isEmpty()) return
        profileSyncMutex.withLock {
            migrateDuplicateHermesAssistantsIfNeeded()
            val countsResult = runCatching { conversationRepo.countConversationsByAssistant() }
            val counts = countsResult.getOrDefault(emptyMap())
            val summaries = profiles.map { it.toProfileSummary() }
            settingsStore.update { old ->
                val latestProvider = old.providers
                    .filterIsInstance<ProviderSetting.Hermes>()
                    .firstOrNull { it.id == provider.id } ?: provider
                mergeHermesProfileAssistants(
                    settings = old,
                    provider = latestProvider,
                    profiles = summaries,
                    conversationCounts = counts,
                    pruneStaleWithoutConversations = countsResult.isSuccess,
                )
            }
        }
    }

    private suspend fun ensureHermesModelAndSyncProfiles(provider: ProviderSetting.Hermes) {
        profileSyncMutex.withLock {
            migrateDuplicateHermesAssistantsIfNeeded()
            // 若该 Hermes 提供商尚未添加默认模型，自动补齐一个 `Hermes` 模型以供原生助手绑定。
            val effectiveProvider = if (provider.models.isEmpty()) {
                val defaultModel = Model(modelId = "hermes", displayName = "Hermes")
                settingsStore.update { old ->
                    val updatedProviders = old.providers.map { p ->
                        if (p.id == provider.id && p is ProviderSetting.Hermes && p.models.isEmpty()) {
                            p.copy(models = listOf(defaultModel))
                        } else {
                            p
                        }
                    }
                    old.copy(providers = updatedProviders)
                }
                settingsStore.awaitLoaded().providers
                    .filterIsInstance<ProviderSetting.Hermes>()
                    .firstOrNull { it.id == provider.id } ?: provider
            } else {
                provider
            }

            // 优先通过 REST /api/profiles 读取真实 bot_title（如「珑」），不支持时自动回退到 WS profiles.list。
            val profiles = runCatching {
                HermesProfileDirectory.fetchProfilesForProvider(context, effectiveProvider, okHttpClient)
                    .map { it.toProfileSummary() }
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                Log.d(TAG, "REST profile fetch fallback to WS profiles.list: ${e.message}")
                sessionsFor(effectiveProvider).profiles()
            }
            val countsResult = runCatching { conversationRepo.countConversationsByAssistant() }
            val counts = countsResult.getOrDefault(emptyMap())
            settingsStore.update { old ->
                val latestProvider = old.providers
                    .filterIsInstance<ProviderSetting.Hermes>()
                    .firstOrNull { it.id == effectiveProvider.id } ?: effectiveProvider
                mergeHermesProfileAssistants(
                    settings = old,
                    provider = latestProvider,
                    profiles = profiles,
                    conversationCounts = counts,
                    pruneStaleWithoutConversations = countsResult.isSuccess,
                )
            }
        }
    }

    private suspend fun syncSessionsForAssistantInternal(assistantId: Uuid) {
        sessionSyncMutex.withLock {
            val settings = settingsStore.awaitLoaded()
            val assistant = settings.getAssistantById(assistantId) ?: return
            val target = settings.resolveHermesTarget(assistant) ?: return
            if (!hasCredentials(target.provider)) return

            val scopeKey = sideQuestionScopeKey(target.provider.id, target.profileKey)
            val sessions = sessionsFor(target.provider)
            val summaries = try {
                sessions.list(profile = target.profileName, limit = HERMES_SESSION_LIST_LIMIT)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                sideQuestions.markSyncFailed(scopeKey, formatSyncError(e))
                throw e
            }
            val seenServerIds = HashSet<String>(summaries.size)
            val serverNodes = ArrayList<ServerSessionNode>(summaries.size)

            val folderCache = HashMap<String, Uuid>()
            for (summary in summaries) {
                seenServerIds.add(summary.id)
                val workspaceName = normalizeHermesWorkspaceName(summary.workspace)
                val previousBinding = registry.getByRemoteKey(
                    providerId = target.provider.id,
                    profileKey = target.profileKey,
                    serverSessionId = summary.id,
                )
                val convId = registry.resolveOrRegisterSynced(
                    providerId = target.provider.id,
                    profileKey = target.profileKey,
                    serverSessionId = summary.id,
                    syncedWorkspace = workspaceName,
                )
                val startedAtMillis = summary.startedAt
                    .takeIf { it.isFinite() && it > 0.0 }
                    ?.let { (it * 1000.0).toLong() }
                    ?: 0L
                serverNodes.add(
                    ServerSessionNode(
                        serverSessionId = summary.id,
                        parentSessionId = summary.parentSessionId,
                        conversationId = convId.toString(),
                        title = summary.title,
                        preview = summary.preview,
                        startedAtMillis = startedAtMillis,
                    ),
                )
                val folderId = workspaceName?.let { name ->
                    folderCache.getOrPut(name) {
                        folderRepo.getOrCreateFolder(
                            assistantId = assistant.id,
                            name = name,
                            preferredId = hermesWorkspaceFolderId(assistant.id, name),
                        ).id
                    }
                }
                // 服务端显式返回 workspace，或该会话此前由服务端 workspace 归类而现在移出 workspace 时同步更新 folder_id；
                // 从未带 workspace 的会话（如本地归入 testproject 的测试会话）保留其本地 folder_id 不被覆盖。
                val syncFolder = workspaceName != null || previousBinding?.syncedWorkspace != null
                val stub = summary.toNativeConversationStub(
                    conversationId = convId,
                    assistantId = assistant.id,
                    modelId = target.model.id,
                    folderId = folderId,
                )
                conversationRepo.upsertRemoteSummary(stub, syncFolder = syncFolder)
                callbacks?.syncHermesConversationSummary(stub, syncFolder = syncFolder)
            }

            val isCompleteList = summaries.size < HERMES_SESSION_LIST_LIMIT
            // 仅在返回数未触及单页上限时剪枝远端已删除的同步占位行，避免把超过 100 条的历史误当成已删除。
            if (isCompleteList) {
                val syncedBindings = registry.listSyncedBindings(target.provider.id, target.profileKey)
                for (binding in syncedBindings) {
                    if (binding.serverSessionId in seenServerIds) continue
                    val convId = runCatching { Uuid.parse(binding.conversationId) }.getOrNull() ?: continue
                    if (callbacks?.isConversationGenerating(convId) == true) continue
                    if (handles[convId]?.isReferenced == true) continue
                    registry.removeByConversationId(convId)
                    conversationRepo.deleteMetadataOnly(convId)
                }
            }

            // 以服务端 session.list 的 parent_session_id 为准推导侧问列表与序号，并合并/迁移本地缓存。
            sideQuestions.reconcileFromServer(
                scopeKey = scopeKey,
                nodes = serverNodes,
                resolveExistingParentConversationId = { parentServerId ->
                    registry.findConversationId(target.provider.id, target.profileKey, parentServerId)?.toString()
                },
                isCompleteList = isCompleteList,
            )
            lastSideQuestionRefreshAt.set(System.currentTimeMillis())
        }
    }

    /**
     * 刷新当前助手的侧问列表（通过 `session.list` 重新推导）。
     * - [force] 为 false 且最近一次同步已成功且在冷却窗口内时跳过重复请求；
     * - 尚未同步（冷启动）或上次同步失败时始终发起拉取。
     */
    suspend fun refreshSideQuestionsForCurrentAssistant(force: Boolean = false) {
        val syncState = sideQuestions.syncState.value
        val now = System.currentTimeMillis()
        if (!force && syncState.isSynced && now - lastSideQuestionRefreshAt.get() in 0 until SIDE_QUESTION_REFRESH_COOLDOWN_MS) {
            return
        }
        val settings = settingsStore.awaitLoaded()
        val assistant = settings.getCurrentAssistant()
        val target = settings.resolveHermesTarget(assistant) ?: return
        if (!hasCredentials(target.provider)) return
        syncSessionsForAssistant(assistant.id)
    }

    private fun sideQuestionScopeKey(providerId: Uuid, profileKey: String): String =
        "$providerId|${hermesProfileKey(profileKey)}"

    // ---- 2. 单会话实时句柄（懒加载 + 连接状态 + 用量 + Todo + 流式发送） ----

    fun observeConnectionState(conversationId: Uuid): StateFlow<HermesConnectionState> =
        getOrCreateHandle(conversationId).connectionState

    fun observeSessionMetrics(conversationId: Uuid): StateFlow<HermesSessionMetrics?> =
        getOrCreateHandle(conversationId).sessionMetrics

    fun observeSessionModelState(conversationId: Uuid): Flow<HermesSessionModelState?> =
        registry.observeModelState(conversationId)

    fun recordSessionModelOverride(conversationId: Uuid, model: String, provider: String?) {
        handles[conversationId]?.recordSessionModelOverride(model, provider)
    }

    fun observeTodoState(conversationId: Uuid): StateFlow<HermesTodoState?> =
        getOrCreateHandle(conversationId).todoState

    fun observeProcesses(conversationId: Uuid): StateFlow<List<HermesProcess>> =
        getOrCreateHandle(conversationId).processes

    fun refreshProcesses(conversationId: Uuid) {
        handles[conversationId]?.refreshProcesses()
    }

    suspend fun killProcess(conversationId: Uuid, processId: String) {
        val handle = handles[conversationId]
            ?: throw IOException("Hermes 会话句柄不存在")
        handle.killProcess(processId)
    }

    fun observeHistoryState(conversationId: Uuid): StateFlow<HermesHistoryState> =
        getOrCreateHandle(conversationId).historyState

    fun observeBtwEntries(conversationId: Uuid): StateFlow<List<HermesBtwEntry>> =
        getOrCreateHandle(conversationId).btwEntries

    fun askBtw(conversationId: Uuid, target: HermesTarget, question: String) {
        if (!hasCredentials(target.provider)) return
        val handle = getOrCreateHandle(conversationId)
        handle.ensureTarget(target)
        handle.askBtw(target, question)
    }

    fun clearBtwEntries(conversationId: Uuid) {
        handles[conversationId]?.clearBtwEntries()
    }

    fun observeError(conversationId: Uuid): StateFlow<Throwable?> =
        getOrCreateHandle(conversationId).error

    fun clearError(conversationId: Uuid) {
        handles[conversationId]?.clearError()
    }

    fun attach(conversationId: Uuid, target: HermesTarget) {
        if (!hasCredentials(target.provider)) return
        val handle = getOrCreateHandle(conversationId)
        handle.acquire(target)
        if (sideQuestions.syncState.value.status == SideQuestionSyncStatus.INITIAL) {
            hubScope.launch {
                val assistantId = conversationRepo.getConversationById(conversationId)?.assistantId
                    ?: settingsStore.awaitLoaded().getCurrentAssistant().id
                runCatching { syncSessionsForAssistant(assistantId) }
            }
        }
    }

    fun detach(conversationId: Uuid) {
        handles[conversationId]?.release()
    }

    fun loadOlderMessages(conversationId: Uuid) {
        handles[conversationId]?.loadOlder()
    }

    suspend fun prepareSearchJump(
        conversationId: Uuid,
        messageId: Uuid,
        currentMessages: suspend () -> List<UIMessage>,
    ): Boolean {
        val history = searchCache.historyFrom(conversationId, messageId)
        if (history.none { it.id == messageId }) return false
        return withContext(Dispatchers.IO) {
            val handle = getOrCreateHandle(conversationId)
            try {
                handle.showSearchHistory(history, messageId, currentMessages)
            } finally {
                handle.scheduleIdleEviction()
            }
        }
    }

    /** Backfill only conversations already mapped to local rows in the selected search scope. */
    suspend fun backfillSearchIndex(
        assistantId: Uuid?,
        onProgress: (Int, Int) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        val settings = settingsStore.awaitLoaded()
        val dao = searchDatabase.conversationDao()
        val ids = if (assistantId == null) dao.getAllIds() else dao.getIdsOfAssistant(assistantId.toString())
        val bindings = ids.mapNotNull { id ->
            runCatching { Uuid.parse(id) }.getOrNull()?.let(registry::getByConversationId)
        }
        var failures = 0
        onProgress(0, bindings.size)
        for ((index, binding) in bindings.withIndex()) {
            ensureActive()
            try {
                val conversationId = Uuid.parse(binding.conversationId)
                val provider = settings.providers.filterIsInstance<ProviderSetting.Hermes>()
                    .firstOrNull { it.id.toString() == binding.providerId && it.enabled && hasCredentials(it) }
                    ?: throw IOException("Hermes 提供商未连接")
                val conversation = conversationRepo.getConversationById(conversationId)
                    ?: throw IOException("Hermes 会话已移除")
                val modelId = settings.resolveHermesTarget(conversation)?.model?.id
                val profile = normalizeHermesProfileParam(binding.profileKey)
                val sessions = sessionsFor(provider)
                val resolveAttachment = sessions.localAttachmentResolver(binding.serverSessionId, profile)
                var offset = 0
                var pending = emptyList<JsonObject>()
                while (true) {
                    ensureActive()
                    val page = try {
                        sessions.fetchMessagesPage(binding.serverSessionId, profile, SEARCH_BACKFILL_PAGE_SIZE, offset)
                    } catch (e: HermesRestUnsupportedException) {
                        // Reuse any WS snapshot the chat already has, without opening a new
                        // runtime session or replaying a turn for indexing.
                        val cached = handles[conversationId]?.fullHistoryForBackfill() ?: throw e
                        searchCache.save(conversationId, cached)
                        break
                    }
                    if (page.notFound || !page.orderHonored || page.offset != offset || page.returned != page.rows.size) {
                        throw IOException("Hermes 未返回可用的历史分页")
                    }
                    val rows = dedupeAndOrderHermesRows(page.rows + pending)
                    // Consecutive assistant rows become one UI message. Carry an incomplete
                    // leading turn into the next (older) page so the node anchor stays stable.
                    val boundary = if (!page.hasMore) {
                        0
                    } else {
                        rows.indexOfFirst { row ->
                            (row["role"] as? JsonPrimitive)?.contentOrNull == "user" &&
                                decodeHermesHistoryRows(listOf(row), localAttachment = resolveAttachment)
                                    .any { it.role == MessageRole.USER }
                        }.let { if (it >= 0) it else rows.size }
                    }
                    val decoded = decodeHermesHistoryRows(
                        rows = rows.drop(boundary),
                        localAttachment = resolveAttachment,
                        sessionKey = binding.serverSessionId,
                    )
                    searchCache.save(conversationId, if (modelId == null) decoded else decoded.withAssistantModel(modelId))
                    if (!page.hasMore) break
                    pending = rows.take(boundary)
                    offset += page.returned
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                Log.w(TAG, "Failed to backfill Hermes history for ${binding.conversationId}", e)
            }
            onProgress(index + 1, bindings.size)
        }
        failures
    }

    fun retryConnect(conversationId: Uuid) {
        handles[conversationId]?.retryConnect()
    }

    suspend fun interrupt(conversationId: Uuid) {
        handles[conversationId]?.interrupt()
    }

    suspend fun renameRemote(conversationId: Uuid, target: HermesTarget, title: String): String {
        val binding = registry.getByConversationId(conversationId)
        val serverSessionId = binding?.serverSessionId
            ?: sideQuestions.byConversationId(conversationId.toString())?.serverSessionId
            ?: return title
        val sessions = sessionsFor(target.provider)
        val renamed = sessions.rename(serverSessionId, title, profile = target.profileName)
        if (sideQuestions.byServerId(serverSessionId) != null) {
            sideQuestions.commitServerRename(serverSessionId, renamed)
        }
        return renamed
    }

    // ---- 侧问：快照式独立分支会话 ----

    /** 当前主对话下的侧问，按序号正序。 */
    fun sideQuestionsOf(conversationId: Uuid): List<HermesSideQuestion> =
        sideQuestions.of(conversationId.toString())

    /** 这条会话本身是不是某个主对话的侧问（侧问里不允许再开侧问）。 */
    fun sideQuestionFor(conversationId: Uuid): HermesSideQuestion? =
        sideQuestions.byConversationId(conversationId.toString())

    /**
     * 把侧问提升为普通主问：从侧问列表中摘除并在缓存持久化 `promoted = true`，
     * 会话本身（服务端分支 + 本机绑定）原样留着，后续 `session.list` 同步也不会把它再吸回侧问。
     */
    fun promoteSideQuestion(entry: HermesSideQuestion): Boolean =
        sideQuestions.markPromoted(entry.serverSessionId)

    /**
     * 新建侧问。
     *
     * 机制：服务端把主会话**此刻**整条活跃转录的行复制进一条新的独立会话（快照冻结），
     * 并将父会话的 `parent_session_id` 写入服务端 `sessions` 表（`session.mutate operation=branch`
     * 以父会话为 `session_id`；`session.branch_stored` 显式传 `parent_session_id`），
     * 之后父子各自追加消息、互不影响。创建完成后先乐观加入列表，并在后台同步服务端列表以对齐 `started_at` 与跨设备序号。
     */
    suspend fun createSideQuestion(
        conversationId: Uuid,
        target: HermesTarget,
    ): HermesSideQuestion {
        if (sideQuestions.isSideQuestion(conversationId.toString())) {
            throw IOException("侧问里不能再开侧问，先把它提升为主问")
        }
        val binding = registry.getByConversationId(conversationId)
        // 刚建好、刚发出第一条消息的会话可能还没进注册表（服务端 ID 在活跃网关上），
        // 所以父会话 ID 也要问一句 handle，否则会误报「还没有 Hermes 会话」。
        val parentServerId = handles[conversationId]?.currentServerSessionId()
            ?: binding?.serverSessionId
            ?: throw IOException("当前对话还没有 Hermes 会话，先发一条消息再开侧问")
        if (binding == null) {
            registry.bind(
                conversationId = conversationId,
                providerId = target.provider.id,
                profileKey = target.profileKey,
                serverSessionId = parentServerId,
                syncedFromServer = true,
            )
        }
        val parent = conversationRepo.getConversationById(conversationId)
            ?: throw IOException("找不到当前对话")
        val ordinal = sideQuestions.of(conversationId.toString()).size + 1
        val title = "侧问 #$ordinal"
        val childServerId = try {
            sessionsFor(target.provider).branch(parentServerId, title, profile = target.profileName)
        } catch (e: HermesRpcException) {
            throw IOException(branchRefusalMessage(e.reason, e.message), e)
        }
        val childConversationId = registry.resolveOrRegisterSynced(
            providerId = target.provider.id,
            profileKey = target.profileKey,
            serverSessionId = childServerId,
            syncedWorkspace = binding?.syncedWorkspace,
        )
        val now = java.time.Instant.now()
        val stub = parent.copy(
            id = childConversationId,
            title = title,
            messageNodes = emptyList(),
            createAt = now,
            updateAt = now,
            isPinned = false,
        )
        conversationRepo.upsertRemoteSummary(stub)
        val created = sideQuestions.addOptimistic(
            entry = HermesSideQuestion(
                serverSessionId = childServerId,
                conversationId = childConversationId.toString(),
                parentConversationId = conversationId.toString(),
                ordinal = ordinal,
                title = title,
                createdAtMillis = now.toEpochMilli(),
                parentServerSessionId = parentServerId,
            ),
            scopeKey = sideQuestionScopeKey(target.provider.id, target.profileKey),
        )
        hubScope.launch {
            runCatching { syncSessionsForAssistantInternal(parent.assistantId) }
        }
        return created
    }

    /**
     * 把服务端对 `session.mutate operation=branch` 的拒绝原因翻成人话。
     * 服务端的 `require_idle`（主对话正在跑）与权限/参数拒绝各有自己的 reason。
     */
    private fun branchRefusalMessage(reason: String?, message: String?): String = when (reason) {
        "session_busy", "busy", "turn_running" -> "主对话正在运行，等这一轮结束再开侧问"
        "runtime_coordination_required" -> "主对话还没有可分支的运行时策略，先发一条消息"
        "permission_denied" -> "服务端不允许这个账号创建分支会话"
        "not_found" -> "服务端找不到主对话，先在 App 里重新同步一次"
        "invalid_params" -> "服务端拒绝分支参数（栅栏值不匹配），重试一次"
        else -> listOfNotNull(reason?.takeIf { it.isNotBlank() }, message?.takeIf { it.isNotBlank() })
            .joinToString("：")
            .ifBlank { "新建侧问失败" }
            .let { "新建侧问失败：$it" }
    }

    /**
     * 重命名侧问：本地先乐观更新界面与缓存，同时将新标题写入服务端
     * （`session.mutate operation=rename`，不支持时回退 `session.resume` + `session.title`）；
     * 服务端确认后落定缓存与本地会话标题；服务端失败时回滚乐观更新并向上抛错，不静默吞掉。
     */
    suspend fun renameSideQuestion(
        entry: HermesSideQuestion,
        target: HermesTarget,
        title: String,
    ): HermesSideQuestion {
        val clean = title.trim()
        if (clean.isEmpty()) return entry
        val rollbackToken = sideQuestions.beginOptimisticRename(entry.serverSessionId, clean)
        val confirmedTitle = try {
            sessionsFor(target.provider)
                .renameStored(entry.serverSessionId, clean, profile = target.profileName)
                .trim()
                .ifEmpty { clean }
        } catch (e: CancellationException) {
            sideQuestions.rollbackOptimisticRename(rollbackToken)
            throw e
        } catch (e: HermesRpcException) {
            sideQuestions.rollbackOptimisticRename(rollbackToken)
            throw IOException(renameRefusalMessage(e.reason, e.message), e)
        } catch (e: Throwable) {
            sideQuestions.rollbackOptimisticRename(rollbackToken)
            throw e
        }
        val updated = sideQuestions.commitServerRename(entry.serverSessionId, confirmedTitle)
            ?: entry.copy(title = confirmedTitle)
        runCatching {
            Uuid.parse(updated.conversationId).let { conversationRepo.updateTitle(it, confirmedTitle) }
        }
        return updated
    }

    private fun renameRefusalMessage(reason: String?, message: String?): String = when (reason) {
        "not_found" -> "服务端找不到这条侧问会话，可能已经被删除"
        "session_busy", "busy", "turn_running" -> "侧问正在运行，等这一轮结束再改名"
        "permission_denied" -> "服务端不允许改这个会话的标题"
        else -> listOfNotNull(reason?.takeIf { it.isNotBlank() }, message?.takeIf { it.isNotBlank() })
            .joinToString("：")
            .ifBlank { "未知原因" }
            .let { "重命名失败：$it" }
    }

    /**
     * 删除远端 Hermes 会话：
     * - 未绑定远端会话 ID 且不在侧问列表中（本地尚未发送过）直接返回；
     * - 若本进程内存在活跃运行时句柄，先经共享通道关闭服务端运行时再删；
     * - 遇到 4023（活跃会话拒绝删除）时自动 `session.close` + 有界等待 + 重试一次；
     * - 服务端已不存在（4007 / not found）按幂等成功处理；
     * - 其他错误（含重试后仍 4023）保留人话错误向上抛出，绝不假删除。
     */
    suspend fun deleteRemote(conversationId: Uuid, target: HermesTarget) {
        val binding = registry.getByConversationId(conversationId)
        val serverSessionId = binding?.serverSessionId
            ?: sideQuestions.byConversationId(conversationId.toString())?.serverSessionId
        if (serverSessionId.isNullOrBlank()) {
            handles.remove(conversationId)?.dispose()
            return
        }
        val settings = settingsStore.awaitLoaded()
        val effectiveTarget = if (binding != null) {
            resolveTargetForBinding(settings, binding, fallback = target) ?: target
        } else {
            target
        }
        deleteRemoteByServerId(
            conversationId = conversationId,
            serverSessionId = serverSessionId,
            target = effectiveTarget,
        )
    }

    /**
     * 删除侧问的远端 Hermes 会话，并与普通对话删除共用同一套关闭运行时 + 4023 重试逻辑。
     *
     * 按 `serverSessionId` 优先定位当前侧问，经服务端 `session.delete` 删除后再清本地缓存，
     * 并在后台刷新一次服务端列表让剩余侧问的跨设备序号（`#1`、`#2`…）立即对齐。
     */
    suspend fun deleteSideQuestionRemote(
        entry: HermesSideQuestion,
        fallbackTarget: HermesTarget? = null,
    ) {
        val indexed = sideQuestions.byServerId(entry.serverSessionId)
            ?: sideQuestions.byConversationId(entry.conversationId)
        check(indexed != null) { "侧问列表中已不存在该条目" }
        val conversationId = Uuid.parse(indexed.conversationId)
        val settings = settingsStore.awaitLoaded()
        val binding = registry.getByConversationId(conversationId)

        val effectiveServerSessionId = when {
            binding == null || binding.serverSessionId.isBlank() -> indexed.serverSessionId
            binding.serverSessionId == indexed.serverSessionId -> binding.serverSessionId
            else -> {
                val parentId = runCatching { Uuid.parse(indexed.parentConversationId) }.getOrNull()
                val parentServerId = indexed.parentServerSessionId.takeIf { it.isNotBlank() }
                    ?: parentId?.let { pid ->
                        handles[pid]?.currentServerSessionId() ?: registry.getByConversationId(pid)?.serverSessionId
                    }
                val conflict = sideQuestions.byServerId(binding.serverSessionId)
                check(
                    binding.conversationId == indexed.conversationId &&
                        binding.conversationId != indexed.parentConversationId &&
                        (parentServerId == null || binding.serverSessionId != parentServerId) &&
                        (conflict == null || conflict.conversationId == indexed.conversationId),
                ) { "侧问会话映射冲突，已中止删除以防误删其他会话" }
                val rebound = sideQuestions.rebindServerSessionId(indexed.conversationId, binding.serverSessionId)
                check(rebound != null) { "侧问会话映射冲突，已中止删除以防误删其他会话" }
                rebound.serverSessionId
            }
        }
        check(effectiveServerSessionId.isNotBlank()) { "侧问缺少服务端会话 ID" }

        val conversation = conversationRepo.getConversationById(conversationId)
        val conversationTarget = conversation?.let { settings.resolveHermesTarget(it) }
        val parentConversation = runCatching { Uuid.parse(indexed.parentConversationId) }
            .getOrNull()
            ?.let { conversationRepo.getConversationById(it) }
        val parentTarget = parentConversation?.let { settings.resolveHermesTarget(it) }
        val resolvedFallback = conversationTarget ?: fallbackTarget ?: parentTarget
        val target = if (binding != null) {
            resolveTargetForBinding(settings, binding, fallback = resolvedFallback)
        } else {
            resolvedFallback
        }
        check(target != null) { "未找到可用的 Hermes 连接配置" }

        deleteRemoteByServerId(
            conversationId = conversationId,
            serverSessionId = effectiveServerSessionId,
            target = target,
        )
        val assistantId = parentConversation?.assistantId ?: conversation?.assistantId
        if (assistantId != null) {
            hubScope.launch {
                runCatching { syncSessionsForAssistantInternal(assistantId) }
            }
        }
    }

    private fun resolveTargetForBinding(
        settings: Settings,
        binding: HermesSessionBinding,
        fallback: HermesTarget?,
    ): HermesTarget? {
        val provider = settings.providers
            .filterIsInstance<ProviderSetting.Hermes>()
            .firstOrNull { it.id.toString() == binding.providerId && it.enabled && hasCredentials(it) }
        val model = provider?.models?.firstOrNull()
        if (provider != null && model != null) {
            return HermesTarget(
                provider = provider,
                model = model,
                profileName = normalizeHermesProfileParam(binding.profileKey),
            )
        }
        return fallback
    }

    private suspend fun deleteRemoteByServerId(
        conversationId: Uuid,
        serverSessionId: String,
        target: HermesTarget,
    ) {
        val localHandle = handles.remove(conversationId)
        val sessions = sessionsFor(target.provider)
        val localRuntimeId = try {
            if (localHandle != null) {
                sessions.attachedRuntimeId(serverSessionId)
            } else {
                null
            }
        } finally {
            localHandle?.dispose()
        }
        try {
            sessions.delete(
                id = serverSessionId,
                profile = target.profileName,
                closeRuntimeFirst = localHandle != null,
                knownRuntimeId = localRuntimeId,
            )
        } catch (e: HermesRpcException) {
            val msg = e.message?.lowercase().orEmpty()
            val notFound = e.code == 4007L || e.code == 404L || e.reason == "not_found" ||
                "not found" in msg || "找不到" in msg || "不存在" in msg
            if (!notFound) throw e
            sessions.clearLocalSessionMetadata(serverSessionId, target.profileName)
        }
        registry.removeByConversationId(conversationId)
        // 显式从侧问索引移除，不再依赖后续刷新兜底。
        sideQuestions.remove(serverSessionId)
        sideQuestions.removeByConversationId(conversationId.toString())
    }

    fun hasMoreOlderHistory(conversationId: Uuid): Boolean =
        handles[conversationId]?.historyState?.value?.hasMoreOlder == true

    suspend fun refreshHistoryForRowIds(conversationId: Uuid, target: HermesTarget): Boolean {
        val handle = getOrCreateHandle(conversationId)
        handle.ensureTarget(target)
        val serverSessionId = handle.currentServerSessionId()
            ?: registry.getByConversationId(conversationId)?.serverSessionId
            ?: return false
        return handle.refreshLatestRestTailNow(target, serverSessionId)
    }

    fun refreshLatestRestTailAfterTurn(conversationId: Uuid, target: HermesTarget) {
        val handle = getOrCreateHandle(conversationId)
        handle.ensureTarget(target)
        handle.refreshLatestRestTailAfterTurn(target)
    }

    /**
     * 以指定消息为分叉点在 Hermes 服务端创建独立分支会话，注册本地绑定并返回新会话元数据行。
     *
     * - 分叉点是最后一条消息（整会话分支）：若当前网关已连接优先走 `session.mutate(branch)` / `session.branch_whole`，
     *   否则走 `HermesGateway.branchStoredSession`（`session.mutate(branch)` / `session.branch_stored`）。
     * - 分叉点是中间消息：走活跃网关 `branchSession`（`session_authority` 带 `through_message_id`，
     *   旧 `tui_gateway` 带 `count` 走 `session.branch`）。
     */
    suspend fun branchAtMessage(
        conversationId: Uuid,
        target: HermesTarget,
        parentConversation: Conversation,
        messageId: Uuid,
        fallbackTitle: String?,
    ): Conversation {
        if (!hasCredentials(target.provider)) {
            throw IOException("Hermes 尚未登录或凭据已失效")
        }
        val forkNodeIndex = parentConversation.messageNodes.indexOfFirst { node ->
            node.messages.any { it.id == messageId }
        }
        if (forkNodeIndex < 0) {
            throw IOException("找不到要分支的消息")
        }
        val targetNode = parentConversation.messageNodes[forkNodeIndex]
        val targetMessage = targetNode.messages.firstOrNull { it.id == messageId } ?: targetNode.currentMessage
        // 断言：系统提示行（process_complete / async_delegation_complete / internal_notification /
        // model_switch / failed_turn 等）不是真实用户输入，绝不能作为分支分叉点。
        if (!targetMessage.isHermesBranchEligible) {
            throw IOException("系统提示行不能作为分支分叉点")
        }
        val parentBinding = registry.getByConversationId(conversationId)
        val handle = handles[conversationId]
        val parentServerId = handle?.currentServerSessionId()
            ?: parentBinding?.serverSessionId
            ?: throw IOException("当前对话还没有关联到 Hermes 服务端会话，请先发送一条消息")

        val isWholeHistory = forkNodeIndex == parentConversation.messageNodes.lastIndex
        var throughMessageId = targetMessage.serverRowId?.takeIf { it > 0L }
            ?: handle?.resolveCachedRowId(targetMessage.id)
        if (!isWholeHistory && throughMessageId == null) {
            refreshHistoryForRowIds(conversationId, target)
            throughMessageId = handles[conversationId]?.resolveCachedRowId(targetMessage.id)
        }
        val cleanTitle = fallbackTitle?.trim()?.takeIf { it.isNotEmpty() }

        val branchResult: HermesBranchResult = try {
            if (isWholeHistory) {
                if (handle?.isGatewayConnected() == true) {
                    handle.branchLiveSession(
                        target = target,
                        name = cleanTitle,
                        count = null,
                        whole = true,
                        throughMessageId = throughMessageId,
                    )
                } else {
                    HermesGateway.branchStoredSession(
                        context = context,
                        provider = target.provider,
                        client = hermesUploadAwareClient,
                        parentSessionId = parentServerId,
                        profile = target.profileName,
                        title = cleanTitle,
                        throughMessageId = throughMessageId,
                    )
                }
            } else {
                val activeHandle = getOrCreateHandle(conversationId).also { it.ensureTarget(target) }
                val visibleCount = activeHandle.computeVisibleBranchCount(
                    conversation = parentConversation,
                    forkNodeIndex = forkNodeIndex,
                    throughMessageId = throughMessageId,
                )
                activeHandle.branchLiveSession(
                    target = target,
                    name = cleanTitle,
                    count = visibleCount,
                    whole = false,
                    throughMessageId = throughMessageId,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: HermesRpcException) {
            throw IOException(formatBranchError(e), e)
        }

        val childConversationId = registry.resolveOrRegisterSynced(
            providerId = target.provider.id,
            profileKey = target.profileKey,
            serverSessionId = branchResult.storedSessionId,
            syncedWorkspace = parentBinding?.syncedWorkspace,
        )
        val now = java.time.Instant.now()
        val finalTitle = branchResult.title?.takeIf { it.isNotBlank() }
            ?: cleanTitle
            ?: parentConversation.title
        val stub = parentConversation.copy(
            id = childConversationId,
            title = finalTitle,
            messageNodes = emptyList(),
            createAt = now,
            updateAt = now,
            isPinned = false,
        )
        conversationRepo.upsertRemoteSummary(stub, syncFolder = true)
        hubScope.launch {
            runCatching { syncSessionsForAssistantInternal(parentConversation.assistantId) }
        }
        return stub
    }

    /**
     * 通过官方 `ChatService.runTurn` 发起一轮 Hermes 流式对话（完整支持文本、图片、PDF/文件附件与多 profile）。
     */
    fun streamTurn(
        conversationId: Uuid,
        target: HermesTarget,
        userMessage: UIMessage,
        onUserRowIdConfirmed: (suspend (Long) -> Unit)? = null,
    ): Flow<AgentEvent> = flow {
        val handle = getOrCreateHandle(conversationId)
        handle.ensureTarget(target)
        handle.clearError()

        val text = userMessage.parts
            .filterIsInstance<UIMessagePart.Text>()
            .joinToString("") { it.originalUserText ?: it.text }
        val attachmentParts = userMessage.parts.filter {
            it is UIMessagePart.Image || it is UIMessagePart.Document
        }
        var reply = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList(), modelId = target.model.id)
        if (text.isBlank() && attachmentParts.isEmpty()) {
            emit(AgentEvent.Finished(reply, AgentFinishReason.Completed))
            return@flow
        }

        val sessions = sessionsFor(target.provider)
        val gateway = handle.ensureGatewayForTurn(target)
        val handler = StreamChunkHandler(target.model)
        var confirmedUserRowId: Long? = userMessage.serverRowId

        handle.turnMutex.withLock {
            gateway.ensureConnected()
            currentCoroutineContext().ensureActive()
            handle.flushPendingSessionConfigIfNeeded(target, gateway.currentStoredSessionId)
            val liveTurn = try {
                if (attachmentParts.isEmpty()) {
                    gateway.submitLive(text)
                } else {
                    gateway.submitAttachmentsLive(text, attachmentParts.map { it.hermesAttachment() }) { ref, part ->
                        val sid = gateway.currentStoredSessionId ?: "local:$conversationId"
                        sessions.rememberAttachment(sid, ref, part, profile = target.profileName)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (attachmentParts.isEmpty() && e !is HermesAttachmentQueueException) throw e
                val hasImage = e is HermesAttachmentQueueException || attachmentParts.any { it is UIMessagePart.Image }
                // ChatService reports turn failures. The Hermes banner is also observed by ChatPage.
                throw IOException(e.hermesAttachmentMessage(hasImage = hasImage), e)
            }
            try {
                coroutineScope {
                    val reconnect = launch { gateway.watchConnection(retryLimit = 8) }
                    val receiptWatcher = launch {
                        val submitResult = liveTurn.awaitSubmitResult()
                        val rowId = submitResult?.userRowId
                        if (rowId != null) {
                            confirmedUserRowId = rowId
                            onUserRowIdConfirmed?.invoke(rowId)
                        }
                    }
                    try {
                        liveTurn.chunks.collect { chunk ->
                            reply = handler.handle(listOf(reply), chunk).single()
                            emit(AgentEvent.MessageUpdated(reply))
                        }
                    } finally {
                        receiptWatcher.cancelAndJoin()
                        reconnect.cancelAndJoin()
                    }
                }
                val persisted = liveTurn.awaitPersistedTurn()
                val persistedUserRowId = persisted?.userRowId
                if (persistedUserRowId != null && confirmedUserRowId != persistedUserRowId) {
                    confirmedUserRowId = persistedUserRowId
                    onUserRowIdConfirmed?.invoke(persistedUserRowId)
                }
                val persistedAssistantRowId = persisted?.finalAssistantRowId
                if (persistedAssistantRowId != null && reply.serverRowId != persistedAssistantRowId) {
                    reply = reply.copy(serverRowId = persistedAssistantRowId)
                    emit(AgentEvent.MessageUpdated(reply))
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable) { gateway.interrupt() }
                throw e
            } catch (e: Exception) {
                gateway.failTurn(e)
                handle.recordError(e)
                throw e
            }
        }

        emit(AgentEvent.Finished(reply, AgentFinishReason.Completed))
        handle.ensurePersistentWatchAfterTurn(target)
        if (confirmedUserRowId == null || reply.serverRowId == null) {
            handle.refreshLatestRestTailAfterTurn(target)
        }
        hubScope.launch {
            // 对话结束后刷新一次列表摘要，让服务端自动生成的标题实时同步到顶栏和抽屉。
            val assistantId = settingsStore.awaitLoaded().let { settings ->
                conversationRepo.getConversationById(conversationId)?.assistantId
                    ?: settings.getCurrentAssistant().id
            }
            runCatching { syncSessionsForAssistantInternal(assistantId) }
        }
    }

    /**
     * 服务端截断重发（重试）：向 `prompt.submit` 传入 `confirm_truncate = true` 与 `truncate_before_row_id`，
     * 服务端确认后再截断本地历史并按 `survivor_row_id_map` 重绑保留消息的 `serverRowId`。
     */
    fun streamTruncatedTurn(
        conversationId: Uuid,
        target: HermesTarget,
        userMessage: UIMessage,
        truncation: HermesPromptTruncation,
        onTruncationAccepted: suspend (HermesPromptSubmitResult) -> Unit,
        onUserRowIdConfirmed: (suspend (Long) -> Unit)? = null,
    ): Flow<AgentEvent> = flow {
        val handle = getOrCreateHandle(conversationId)
        handle.ensureTarget(target)
        handle.clearError()

        // 断言：服务端截断重试锚点必须是真实用户输入（isRealUserInput），禁止拿系统提示行截断历史。
        if (!userMessage.isRealUserInput) {
            val error = IOException("系统提示行不能作为重试锚点")
            handle.recordError(error)
            throw error
        }

        val rawText = userMessage.parts
            .filterIsInstance<UIMessagePart.Text>()
            .joinToString("") { it.originalUserText ?: it.text }
        val promptText = if (rawText.isBlank() && userMessage.parts.any { it is UIMessagePart.Image }) {
            "请查看附件图片。"
        } else {
            rawText
        }
        if (promptText.isBlank()) {
            val error = IOException("该消息没有可重试的文本内容")
            handle.recordError(error)
            throw error
        }

        var reply = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList(), modelId = target.model.id)
        val gateway = handle.ensureGatewayForTurn(target)
        val handler = StreamChunkHandler(target.model)
        var confirmedUserRowId: Long? = null

        handle.turnMutex.withLock {
            gateway.ensureConnected()
            currentCoroutineContext().ensureActive()
            handle.flushPendingSessionConfigIfNeeded(target, gateway.currentStoredSessionId)
            val truncatedTurn = try {
                gateway.submitWithTruncation(
                    text = promptText,
                    truncation = truncation,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: HermesRpcException) {
                val mapped = IOException(formatTruncationError(e), e)
                handle.recordError(mapped)
                throw mapped
            } catch (e: Exception) {
                handle.recordError(e)
                throw e
            }

            confirmedUserRowId = truncatedTurn.submitResult.userRowId
            handle.applyTruncationReceipt(
                anchorRowId = truncation.truncateBeforeRowId,
                submitResult = truncatedTurn.submitResult,
            )
            onTruncationAccepted(truncatedTurn.submitResult)

            try {
                coroutineScope {
                    val reconnect = launch { gateway.watchConnection(retryLimit = 8) }
                    try {
                        truncatedTurn.chunks.collect { chunk ->
                            reply = handler.handle(listOf(reply), chunk).single()
                            emit(AgentEvent.MessageUpdated(reply))
                        }
                    } finally {
                        reconnect.cancelAndJoin()
                    }
                }
                val persisted = truncatedTurn.awaitPersistedTurn()
                val persistedUserRowId = persisted?.userRowId
                if (persistedUserRowId != null && confirmedUserRowId != persistedUserRowId) {
                    confirmedUserRowId = persistedUserRowId
                    onUserRowIdConfirmed?.invoke(persistedUserRowId)
                }
                val persistedAssistantRowId = persisted?.finalAssistantRowId
                if (persistedAssistantRowId != null && reply.serverRowId != persistedAssistantRowId) {
                    reply = reply.copy(serverRowId = persistedAssistantRowId)
                    emit(AgentEvent.MessageUpdated(reply))
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable) { gateway.interrupt() }
                throw e
            } catch (e: Exception) {
                gateway.failTurn(e)
                handle.recordError(e)
                throw e
            }
        }

        emit(AgentEvent.Finished(reply, AgentFinishReason.Completed))
        handle.ensurePersistentWatchAfterTurn(target)
        if (confirmedUserRowId == null || reply.serverRowId == null) {
            handle.refreshLatestRestTailAfterTurn(target)
        }
        hubScope.launch {
            val assistantId = settingsStore.awaitLoaded().let { settings ->
                conversationRepo.getConversationById(conversationId)?.assistantId
                    ?: settings.getCurrentAssistant().id
            }
            runCatching { syncSessionsForAssistantInternal(assistantId) }
        }
    }

    private fun formatTruncationError(error: HermesRpcException): String = when {
        error.code == 4009L || error.reason in setOf("session_busy", "busy", "turn_running") ->
            "当前会话正在运行中，请等待本轮结束后再重试"
        error.code == 4018L ->
            "目标消息已失效或已被压缩，请刷新会话后再重试"
        error.code == 4028L ->
            "重试将清空整条会话历史，服务端拒绝了本次截断"
        error.code == 4029L ->
            "服务端要求显式确认截断，重试失败"
        error.code == 4030L ->
            "消息位置与服务端不一致，请刷新会话后再重试"
        error.code == 4033L ->
            "截断将删除后续多轮对话，请确认后再重试"
        error.code == 4090L ->
            "会话当前由其他客户端占用，请稍后再重试"
        error.code == 4004L ->
            error.message?.takeIf { it.isNotBlank() }?.let { "服务端拒绝重试参数：$it" }
                ?: "服务端拒绝重试参数"
        else ->
            error.message?.takeIf { it.isNotBlank() }?.let { "重试失败：$it" } ?: "重试失败"
    }

    private fun formatBranchError(error: HermesRpcException): String = when {
        error.code == 4008L ->
            "当前会话暂无可分支的消息"
        error.code == 4007L || error.reason == "not_found" ->
            "服务端找不到当前会话，请刷新后重试"
        error.code == 4009L || error.reason in setOf("session_busy", "busy", "turn_running") ->
            "当前会话正在运行，请等待本轮结束后再创建分支"
        error.code == 4023L ->
            "当前会话仍处于活跃状态，请稍后重试"
        error.reason == "invalid_params" ->
            "分支参数无效，目标消息可能已过期，请刷新会话后重试"
        error.reason == "permission_denied" ->
            "服务端不允许当前账号创建分支会话"
        error.reason == "runtime_coordination_required" ->
            "当前会话尚未就绪，请先发送一条消息后再创建分支"
        else ->
            listOfNotNull(error.reason?.takeIf { it.isNotBlank() }, error.message?.takeIf { it.isNotBlank() })
                .joinToString("：")
                .ifBlank { "创建分支失败" }
                .let { if (it.startsWith("创建分支失败")) it else "创建分支失败：$it" }
    }

    private fun getOrCreateHandle(conversationId: Uuid): LiveHandle =
        handles.computeIfAbsent(conversationId) { LiveHandle(conversationId) }

    private fun formatSyncError(error: Throwable): String = when (error) {
        is HermesAuthException -> error.message?.takeIf { it.isNotBlank() } ?: "Hermes 登录已失效，请在设置中重新连接"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "同步 Hermes 会话失败"
    }

    private inner class LiveHandle(val conversationId: Uuid) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
        private val refCount = AtomicInteger(0)
        private val attachLock = Any()
        private val historyMutex = Mutex()
        val turnMutex = Mutex()

        private var activeTarget: HermesTarget? = null
        private var activeGatewayKey: String? = null
        private var gateway: HermesGateway? = null
        private var gatewayForwardJobs: List<Job> = emptyList()
        private var processWatchJob: Job? = null
        private var processSessionId: String? = null
        private var watchJob: Job? = null
        private var initialFetchJob: Job? = null
        private var evictJob: Job? = null

        private var rawRows: List<JsonObject> = emptyList()
        private var nextRestOffset: Int = 0
        private var wsFallbackFullMessages: List<UIMessage>? = null
        private var wsFallbackVisibleCount: Int = 0
        private var lastDecodedMessages: List<UIMessage> = emptyList()
        private var searchHistory: List<UIMessage> = emptyList()
        private var retrySearchCache = false
        private var lastDecodedTailId: Uuid? = null
        private var initialHistoryLoaded = false
        private var disposed = false

        private val _connectionState = MutableStateFlow(HermesConnectionState.IDLE)
        val connectionState: StateFlow<HermesConnectionState> = _connectionState.asStateFlow()

        private val _sessionMetrics = MutableStateFlow<HermesSessionMetrics?>(null)
        val sessionMetrics: StateFlow<HermesSessionMetrics?> = _sessionMetrics.asStateFlow()

        private val _todoState = MutableStateFlow<HermesTodoState?>(null)
        val todoState: StateFlow<HermesTodoState?> = _todoState.asStateFlow()

        private val _processes = MutableStateFlow<List<HermesProcess>>(emptyList())
        val processes: StateFlow<List<HermesProcess>> = _processes.asStateFlow()

        private val _historyState = MutableStateFlow(HermesHistoryState())
        val historyState: StateFlow<HermesHistoryState> = _historyState.asStateFlow()

        private val _btwEntries = MutableStateFlow<List<HermesBtwEntry>>(emptyList())
        val btwEntries: StateFlow<List<HermesBtwEntry>> = _btwEntries.asStateFlow()
        private val btwSeq = AtomicLong(1L)

        private val _error = MutableStateFlow<Throwable?>(null)
        val error: StateFlow<Throwable?> = _error.asStateFlow()

        private val modelSyncMutex = Mutex()
        @Volatile
        private var lastGatewayObservedModel: String? = null

        val isReferenced: Boolean get() = refCount.get() > 0

        fun recordSessionModelOverride(model: String, provider: String?) {
            val cleanModel = model.trim().takeIf { it.isNotEmpty() } ?: return
            val cleanProvider = provider?.trim()?.takeIf { it.isNotEmpty() }
            _sessionMetrics.update { existing ->
                (existing ?: HermesSessionMetrics()).copy(
                    model = cleanModel,
                    provider = cleanProvider ?: existing?.provider,
                )
            }
        }

        /**
         * 若草稿期暂存了会话级模型/推理档位，在会话创建并拿到 `serverSessionId` 后立即补发一次 `config.set`；
         * 失败时回滚本地暂存并通过 [modelSwitchNotices] 弹出可见提示。
         */
        suspend fun flushPendingSessionConfigIfNeeded(target: HermesTarget, serverSessionId: String?) {
            val sid = serverSessionId?.trim()?.takeIf { it.isNotEmpty() }
                ?: registry.getByConversationId(conversationId)?.serverSessionId
                ?: return
            modelSyncMutex.withLock {
                val state = registry.getModelState(conversationId) ?: return
                if (state.pendingModelSync && !state.model.isNullOrBlank()) {
                    try {
                        val outcome = HermesSessionModelConfig.setSessionModel(
                            context = context,
                            target = target,
                            client = okHttpClient,
                            serverSessionId = sid,
                            upstreamProvider = state.provider.orEmpty(),
                            modelId = state.model,
                        )
                        if (outcome.confirmRequired) {
                            registry.rollbackPendingModel(conversationId)
                            val msg = outcome.confirmMessage?.takeIf { it.isNotBlank() }
                                ?: context.getString(R.string.hermes_model_switch_confirm_fallback)
                            _modelSwitchNotices.tryEmit(
                                HermesModelSwitchNotice(conversationId, msg, isError = true),
                            )
                        } else {
                            val resolvedModel = outcome.model ?: state.model
                            val resolvedProvider = outcome.provider ?: state.provider
                            registry.recordSessionModelSwitch(
                                conversationId = conversationId,
                                provider = resolvedProvider,
                                model = resolvedModel,
                            )
                            recordSessionModelOverride(resolvedModel, resolvedProvider)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to flush pending Hermes model for $conversationId", e)
                        registry.rollbackPendingModel(conversationId)
                        val msg = e.message?.takeIf { it.isNotBlank() }
                            ?: context.getString(R.string.hermes_model_switch_failed)
                        _modelSwitchNotices.tryEmit(
                            HermesModelSwitchNotice(conversationId, msg, isError = true),
                        )
                    }
                }
                val latestState = registry.getModelState(conversationId) ?: return
                if (latestState.pendingReasoningSync && !latestState.reasoningEffort.isNullOrBlank()) {
                    try {
                        val applied = HermesSessionModelConfig.setSessionReasoningEffort(
                            context = context,
                            target = target,
                            client = okHttpClient,
                            serverSessionId = sid,
                            effort = latestState.reasoningEffort,
                        )
                        registry.recordSessionReasoningEffort(conversationId, applied)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to flush pending Hermes reasoning for $conversationId", e)
                        registry.rollbackPendingReasoning(conversationId)
                        val msg = e.message?.takeIf { it.isNotBlank() }
                            ?: context.getString(R.string.hermes_reasoning_switch_failed)
                        _modelSwitchNotices.tryEmit(
                            HermesModelSwitchNotice(conversationId, msg, isError = true),
                        )
                    }
                }
            }
        }

        fun clearError() {
            _error.value = null
        }

        fun recordError(e: Throwable) {
            if (e !is CancellationException) _error.value = e
        }

        fun ensureTarget(target: HermesTarget) {
            synchronized(attachLock) {
                activeTarget = target
            }
        }

        fun acquire(target: HermesTarget) {
            evictJob?.cancel()
            evictJob = null
            synchronized(attachLock) {
                if (disposed) return
                refCount.incrementAndGet()
                activeTarget = target
            }
            val binding = registry.getByConversationId(conversationId)
            if (binding == null) {
                // 全新未发送会话：不提前向服务端建空会话，保持空闲等待首条消息。
                _historyState.value = HermesHistoryState(initialLoading = false, hasMoreOlder = false)
            } else {
                attachBoundSession(target, binding.serverSessionId, forceReloadHistory = !initialHistoryLoaded)
            }
            synchronized(attachLock) { startProcessWatchLocked() }
        }

        fun release() {
            synchronized(attachLock) {
                val remaining = (refCount.get() - 1).coerceAtLeast(0)
                refCount.set(remaining)
                if (remaining > 0) return
                stopProcessWatchLocked()
            }
            scheduleIdleEviction()
        }

        fun scheduleIdleEviction() {
            if (isReferenced) return
            evictJob?.cancel()
            evictJob = scope.launch {
                delay(HANDLE_IDLE_EVICT_MS)
                if (refCount.get() <= 0 && callbacks?.isConversationGenerating(conversationId) != true) {
                    if (handles.remove(conversationId, this@LiveHandle)) {
                        dispose()
                    }
                }
            }
        }

        fun retryConnect() {
            val target = synchronized(attachLock) { activeTarget } ?: return
            _error.value = null
            val binding = registry.getByConversationId(conversationId)
            if (binding != null) {
                attachBoundSession(target, binding.serverSessionId, forceReloadHistory = !initialHistoryLoaded, forceReconnect = true)
            } else {
                val gw = synchronized(attachLock) { gateway } ?: return
                startWatchLoop(gw, target, bindingServerId = gw.currentStoredSessionId)
            }
        }

        fun clearBtwEntries() {
            _btwEntries.value = emptyList()
        }

        fun refreshProcesses() {
            synchronized(attachLock) { gateway?.requestProcessRefresh() }
        }

        suspend fun killProcess(processId: String) {
            val gw = synchronized(attachLock) {
                if (disposed) throw IOException("Hermes 会话句柄不存在")
                gateway?.takeIf { it.connectionState.value == HermesConnectionState.CONNECTED }
            } ?: throw IOException("Hermes 会话未连接")
            gw.killProcess(processId)
        }

        fun askBtw(target: HermesTarget, question: String) {
            val clean = question.trim()
            if (clean.isEmpty()) return
            val entryId = "btw-${System.currentTimeMillis()}-${btwSeq.getAndIncrement()}"
            _btwEntries.update { list ->
                list + HermesBtwEntry(
                    id = entryId,
                    question = clean,
                    status = HermesBtwStatus.PENDING,
                )
            }
            scope.launch {
                try {
                    val gw = ensureGatewayForTurn(target)
                    val result = gw.askBtw(clean)
                    _btwEntries.update { list ->
                        list.map { item ->
                            if (item.id == entryId) {
                                item.copy(
                                    taskId = result.taskId,
                                    answer = result.answer.ifBlank { "（无回复内容）" },
                                    status = HermesBtwStatus.COMPLETED,
                                    errorMessage = null,
                                )
                            } else {
                                item
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "askBtw failed for $conversationId", e)
                    _btwEntries.update { list ->
                        list.map { item ->
                            if (item.id == entryId) {
                                item.copy(
                                    status = HermesBtwStatus.FAILED,
                                    errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "侧问请求失败",
                                )
                            } else {
                                item
                            }
                        }
                    }
                }
            }
        }

        suspend fun interrupt() {
            val gw = synchronized(attachLock) { gateway } ?: return
            runCatching { gw.interrupt() }
        }

        /**
         * 这条会话在服务端当前的存储 ID：优先注册表里的绑定，其次活跃网关自己记住的那个。
         * 刚用「新建对话」发出第一条消息的会话还没进注册表，但网关已经拿到存储 ID 了 ——
         * 侧问要拿它当分支父会话。
         */
        fun currentServerSessionId(): String? =
            registry.getByConversationId(conversationId)?.serverSessionId
                ?: synchronized(attachLock) { gateway?.currentStoredSessionId }

        fun isGatewayConnected(): Boolean =
            synchronized(attachLock) { gateway?.connectionState?.value == HermesConnectionState.CONNECTED }

        suspend fun branchLiveSession(
            target: HermesTarget,
            name: String?,
            count: Int?,
            whole: Boolean,
            throughMessageId: Long?,
        ): HermesBranchResult {
            val gw = ensureGatewayForTurn(target)
            return gw.branchSession(
                name = name,
                count = count,
                whole = whole,
                throughMessageId = throughMessageId,
            )
        }

        suspend fun resolveCachedRowId(messageId: Uuid): Long? = historyMutex.withLock {
            lastDecodedMessages.firstOrNull { it.id == messageId }?.serverRowId
                ?: wsFallbackFullMessages?.firstOrNull { it.id == messageId }?.serverRowId
                ?: searchHistory.firstOrNull { it.id == messageId }?.serverRowId
        }

        suspend fun computeVisibleBranchCount(
            conversation: Conversation,
            forkNodeIndex: Int,
            throughMessageId: Long?,
        ): Int? = historyMutex.withLock {
            if (_historyState.value.hasMoreOlder) return@withLock null
            if (rawRows.isNotEmpty() && throughMessageId != null) {
                val rawIdx = rawRows.indexOfLast { it.hermesRawRowId() == throughMessageId }
                if (rawIdx >= 0) {
                    val count = rawRows.subList(0, rawIdx + 1).count { it.isVisibleHermesBranchRow() }
                    if (count > 0) return@withLock count
                }
            }
            val visibleCount = conversation.currentMessages
                .take(forkNodeIndex + 1)
                .count { msg ->
                    msg.isHermesBranchEligible &&
                        msg.toText().isNotBlank()
                }
            visibleCount.takeIf { it > 0 }
        }

        suspend fun applyTruncationReceipt(
            anchorRowId: Long?,
            submitResult: HermesPromptSubmitResult,
        ) = historyMutex.withLock {
            val rowIdMap = submitResult.survivorRowIdMap
            val survivorUserRowIds = submitResult.survivorUserRowIds

            fun rebindRawRow(row: JsonObject): JsonObject? {
                val oldId = row.hermesRawRowId()
                if (anchorRowId != null && oldId != null && oldId >= anchorRowId) return null
                if (oldId != null && rowIdMap != null && oldId.toString() in rowIdMap) {
                    val newId = rowIdMap[oldId.toString()] ?: return null
                    if (newId == oldId) return row
                    return row.withReboundHermesRowId(newId)
                }
                return row
            }

            fun rebindMessageList(
                messages: List<UIMessage>,
                dropUnmappedNulls: Boolean,
            ): List<UIMessage> {
                val cutIdx = if (anchorRowId != null) {
                    messages.indexOfFirst { it.serverRowId == anchorRowId }
                } else {
                    -1
                }
                val surviving = when {
                    cutIdx >= 0 -> messages.take(cutIdx)
                    anchorRowId != null -> messages.filter { msg ->
                        val rid = msg.serverRowId
                        rid == null || rid < anchorRowId
                    }
                    else -> messages
                }
                if (rowIdMap != null) {
                    return surviving.mapNotNull { msg ->
                        val oldId = msg.serverRowId
                        if (oldId != null && oldId.toString() in rowIdMap) {
                            val newId = rowIdMap[oldId.toString()]
                            if (newId == null && dropUnmappedNulls) {
                                null
                            } else {
                                msg.copy(serverRowId = newId)
                            }
                        } else {
                            msg
                        }
                    }
                }
                if (survivorUserRowIds != null) {
                    var userIdx = 0
                    return surviving.mapNotNull { msg ->
                        if (msg.isRealUserInput) {
                            val rebound = survivorUserRowIds.getOrNull(userIdx++)
                            if (rebound == null && dropUnmappedNulls) {
                                null
                            } else {
                                msg.copy(serverRowId = rebound)
                            }
                        } else {
                            msg
                        }
                    }
                }
                return surviving
            }

            rawRows = rawRows.mapNotNull(::rebindRawRow)
            nextRestOffset = rawRows.size
            lastDecodedMessages = rebindMessageList(lastDecodedMessages, dropUnmappedNulls = false)
            lastDecodedTailId = lastDecodedMessages.lastOrNull()?.id
            wsFallbackFullMessages = wsFallbackFullMessages?.let { rebindMessageList(it, dropUnmappedNulls = false) }
            wsFallbackVisibleCount = wsFallbackFullMessages?.let { minOf(wsFallbackVisibleCount, it.size) } ?: 0
            searchHistory = rebindMessageList(searchHistory, dropUnmappedNulls = true)
            _historyState.update { it.copy(loadedRawCount = rawRows.size) }
        }

        fun refreshLatestRestTailAfterTurn(target: HermesTarget) {
            val serverId = currentServerSessionId() ?: return
            scope.launch { refreshLatestRestTail(target, serverId) }
        }

        suspend fun refreshLatestRestTailNow(target: HermesTarget, serverSessionId: String): Boolean =
            historyMutex.withLock {
                if (wsFallbackFullMessages != null) return@withLock false
                runCatching {
                    val sessions = sessionsFor(target.provider)
                    val page = sessions.fetchMessagesPage(
                        id = serverSessionId,
                        profile = target.profileName,
                        limit = HERMES_HISTORY_PAGE_SIZE,
                        offset = 0,
                    )
                    if (page.rows.isEmpty()) return@runCatching false
                    val merged = dedupeAndOrderHermesRows(rawRows + page.rows)
                    rawRows = merged
                    nextRestOffset = maxOf(nextRestOffset, page.returned)
                    val decoded = decodeHermesHistoryRows(
                        rows = merged,
                        localAttachment = sessions.localAttachmentResolver(serverSessionId, target.profileName),
                        sessionKey = serverSessionId,
                    ).withAssistantModel(target.model.id)
                    publishLoadedHistory(decoded, target.model.id)
                    initialHistoryLoaded = true
                    _historyState.update {
                        it.copy(
                            initialLoading = false,
                            loadedRawCount = merged.size,
                            hasMoreOlder = it.hasMoreOlder || page.hasMore,
                        )
                    }
                    true
                }.getOrElse { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "refreshLatestRestTailNow failed for $serverSessionId", e)
                    false
                }
            }

        fun ensureGatewayForTurn(target: HermesTarget): HermesGateway {
            val binding = registry.getByConversationId(conversationId)
            val key = gatewayKey(target, binding?.serverSessionId, deferHistory = binding != null)
            synchronized(attachLock) {
                val existing = gateway
                val reusableNewSession = existing != null &&
                    binding != null &&
                    existing.currentStoredSessionId == binding.serverSessionId &&
                    activeGatewayKey == gatewayKey(target, null, deferHistory = false)
                if (existing != null && (activeGatewayKey == key || reusableNewSession)) {
                    return existing
                }
                closeGatewayLocked()
                val sessions = sessionsFor(target.provider)
                val created = if (binding != null) {
                    sessions.gateway(
                        id = binding.serverSessionId,
                        profile = target.profileName,
                        requestScopeOverride = conversationId.toString(),
                        deferInitialHistory = true,
                    )
                } else {
                    sessions.gatewayForNewSession(
                        localKey = conversationId.toString(),
                        profile = target.profileName,
                        requestScope = conversationId.toString(),
                    ) { storedId ->
                        if (!storedId.isNullOrBlank()) {
                            registry.bind(
                                conversationId = conversationId,
                                providerId = target.provider.id,
                                profileKey = target.profileKey,
                                serverSessionId = storedId,
                                syncedFromServer = true,
                            )
                        }
                    }
                }
                bindGatewayLocked(created, key, target, binding?.serverSessionId)
                return created
            }
        }

        fun ensurePersistentWatchAfterTurn(target: HermesTarget) {
            val gw = synchronized(attachLock) { gateway } ?: return
            val serverId = gw.currentStoredSessionId ?: registry.getByConversationId(conversationId)?.serverSessionId
            if (watchJob?.isActive != true) {
                startWatchLoop(gw, target, serverId)
            }
        }

        private fun attachBoundSession(
            target: HermesTarget,
            serverSessionId: String,
            forceReloadHistory: Boolean,
            forceReconnect: Boolean = false,
        ) {
            val key = gatewayKey(target, serverSessionId, deferHistory = true)
            val gw = synchronized(attachLock) {
                if (!forceReconnect && gateway != null && activeGatewayKey == key) {
                    gateway!!
                } else {
                    closeGatewayLocked()
                    val sessions = sessionsFor(target.provider)
                    val created = sessions.gateway(
                        id = serverSessionId,
                        profile = target.profileName,
                        requestScopeOverride = conversationId.toString(),
                        deferInitialHistory = true,
                    )
                    bindGatewayLocked(created, key, target, serverSessionId)
                    created
                }
            }
            if (watchJob?.isActive != true || forceReconnect) {
                startWatchLoop(gw, target, serverSessionId)
            }
            val pendingState = registry.getModelState(conversationId)
            if (pendingState != null && (pendingState.pendingModelSync || pendingState.pendingReasoningSync)) {
                scope.launch {
                    flushPendingSessionConfigIfNeeded(target, serverSessionId)
                }
            }
            if (forceReloadHistory && initialFetchJob?.isActive != true) {
                initialFetchJob = scope.launch {
                    fetchInitialHistoryPage(target, serverSessionId)
                }
            } else if (initialHistoryLoaded) {
                scope.launch {
                    historyMutex.withLock {
                        callbacks?.applyHermesHistory(
                            conversationId = conversationId,
                            messages = mergeSearchHistory(lastDecodedMessages),
                            modelId = target.model.id,
                            tailAnchorId = null,
                            onlyIfEmpty = true,
                        )
                    }
                }
            }
        }

        suspend fun showSearchHistory(
            history: List<UIMessage>,
            messageId: Uuid,
            currentMessages: suspend () -> List<UIMessage>,
        ): Boolean = historyMutex.withLock {
            val delegate = callbacks ?: return@withLock false
            if (!conversationRepo.existsConversationById(conversationId)) return@withLock false
            val live = currentMessages()
            if (live.any { it.id == messageId }) {
                searchHistory = history
                return@withLock true
            }
            val generating = delegate.isConversationGenerating(conversationId)
            val anchor = if (generating) lastDecodedTailId else live.lastOrNull()?.id
            if (generating && (anchor == null || live.none { it.id == anchor })) return@withLock false
            val settings = settingsStore.awaitLoaded()
            val modelId = history.firstNotNullOfOrNull { it.modelId } ?: settings.chatModelId
            searchHistory = history
            delegate.applyHermesHistory(
                conversationId = conversationId,
                messages = mergeSearchHistory(if (generating) lastDecodedMessages else live),
                modelId = modelId,
                tailAnchorId = anchor,
            )
            true
        }

        suspend fun fullHistoryForBackfill(): List<UIMessage>? = historyMutex.withLock { wsFallbackFullMessages }

        private fun mergeSearchHistory(messages: List<UIMessage>): List<UIMessage> {
            if (searchHistory.isEmpty()) return messages
            val liveIds = messages.mapTo(HashSet()) { it.id }
            val cached = searchHistory.filterNot { it.id in liveIds }
            return buildList(messages.size + cached.size) {
                var index = 0
                for (message in messages) {
                    while (index < cached.size && cached[index].createdAt <= message.createdAt) {
                        add(cached[index++])
                    }
                    add(message)
                }
                addAll(cached.subList(index, cached.size))
            }
        }

        private suspend fun publishLoadedHistory(
            messages: List<UIMessage>,
            modelId: Uuid,
            tailAnchorId: Uuid? = null,
            prependingRestPage: Boolean = false,
        ): Int {
            val previous = lastDecodedMessages
            val previousVisibleCount = mergeSearchHistory(previous).size
            val previousById = previous.associateBy { it.id }
            val changed = if (retrySearchCache) messages else messages.filter { previousById[it.id] != it }
            // An assistant message split at the REST page boundary can acquire an older anchor
            // once the preceding raw rows arrive. Retire the partial message from this window.
            val superseded = previous.firstOrNull()?.takeIf { first ->
                prependingRestPage && first.role == MessageRole.ASSISTANT && messages.none { it.id == first.id }
            }?.let { setOf(it.id) }.orEmpty()
            if (superseded.isNotEmpty()) searchHistory = searchHistory.filterNot { it.id in superseded }
            val visible = mergeSearchHistory(messages)
            callbacks?.applyHermesHistory(
                conversationId = conversationId,
                messages = visible,
                modelId = modelId,
                tailAnchorId = tailAnchorId,
            )
            lastDecodedMessages = messages
            lastDecodedTailId = messages.lastOrNull()?.id
            try {
                if (changed.isNotEmpty() || superseded.isNotEmpty()) {
                    searchCache.save(conversationId, changed, superseded)
                }
                retrySearchCache = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to cache loaded Hermes history for $conversationId", e)
                retrySearchCache = true
            }
            return (visible.size - previousVisibleCount).coerceAtLeast(0)
        }

        private suspend fun fetchInitialHistoryPage(target: HermesTarget, serverSessionId: String) {
            historyMutex.withLock {
                if (initialHistoryLoaded) return
                _historyState.update { it.copy(initialLoading = true) }
                try {
                    val sessions = sessionsFor(target.provider)
                    val page = sessions.fetchMessagesPage(
                        id = serverSessionId,
                        profile = target.profileName,
                        limit = HERMES_HISTORY_PAGE_SIZE,
                        offset = 0,
                    )
                    val ordered = dedupeAndOrderHermesRows(page.rows)
                    rawRows = ordered
                    nextRestOffset = page.returned
                    wsFallbackFullMessages = null
                    val decoded = decodeHermesHistoryRows(
                        rows = ordered,
                        localAttachment = sessions.localAttachmentResolver(serverSessionId, target.profileName),
                        sessionKey = serverSessionId,
                    ).withAssistantModel(target.model.id)
                    publishLoadedHistory(decoded, target.model.id)
                    initialHistoryLoaded = true
                    _historyState.update {
                        it.copy(
                            initialLoading = false,
                            hasMoreOlder = page.hasMore,
                            loadedRawCount = ordered.size,
                        )
                    }
                    _error.value = null
                } catch (_: HermesRestUnsupportedException) {
                    // 旧版网关或无 REST 测试桩：回退到 WS 全量恢复并在客户端按 30 条切片懒加载。
                    Log.i(TAG, "REST /messages unsupported for $serverSessionId, falling back to WS resume")
                    switchToWsFullResumeFallback(target, serverSessionId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "Failed to load initial Hermes history page for $serverSessionId", e)
                    _historyState.update { it.copy(initialLoading = false) }
                    _error.value = e
                }
            }
        }

        private suspend fun refreshLatestRestTail(target: HermesTarget, serverSessionId: String) {
            // 若当前轮次正在收尾，等待 ChatService 落盘完成再拉 REST 尾页，避免与 AgentEvent.Finished 交错覆盖。
            var waitedMs = 0L
            while (callbacks?.isConversationGenerating(conversationId) == true && waitedMs < 4_000L) {
                delay(50L)
                waitedMs += 50L
            }
            historyMutex.withLock {
                if (wsFallbackFullMessages != null) return
                runCatching {
                    val sessions = sessionsFor(target.provider)
                    val page = sessions.fetchMessagesPage(
                        id = serverSessionId,
                        profile = target.profileName,
                        limit = HERMES_HISTORY_PAGE_SIZE,
                        offset = 0,
                    )
                    if (page.rows.isEmpty()) return@runCatching
                    val merged = dedupeAndOrderHermesRows(rawRows + page.rows)
                    rawRows = merged
                    nextRestOffset = maxOf(nextRestOffset, page.returned)
                    val decoded = decodeHermesHistoryRows(
                        rows = merged,
                        localAttachment = sessions.localAttachmentResolver(serverSessionId, target.profileName),
                        sessionKey = serverSessionId,
                    ).withAssistantModel(target.model.id)
                    publishLoadedHistory(decoded, target.model.id)
                    initialHistoryLoaded = true
                    _historyState.update {
                        it.copy(
                            initialLoading = false,
                            loadedRawCount = merged.size,
                            hasMoreOlder = it.hasMoreOlder || page.hasMore,
                        )
                    }
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "refreshLatestRestTail failed for $serverSessionId", e)
                }
            }
        }

        private fun switchToWsFullResumeFallback(target: HermesTarget, serverSessionId: String) {
            val key = gatewayKey(target, serverSessionId, deferHistory = false)
            val gw = synchronized(attachLock) {
                closeGatewayLocked()
                val sessions = sessionsFor(target.provider)
                val created = sessions.gateway(
                    id = serverSessionId,
                    profile = target.profileName,
                    requestScopeOverride = conversationId.toString(),
                    deferInitialHistory = false,
                )
                bindGatewayLocked(created, key, target, serverSessionId)
                created
            }
            startWatchLoop(gw, target, serverSessionId)
        }

        fun loadOlder() {
            val target = synchronized(attachLock) { activeTarget } ?: return
            val binding = registry.getByConversationId(conversationId) ?: return
            scope.launch {
                historyMutex.withLock {
                    val current = _historyState.value
                    if (current.isLoadingOlder || !current.hasMoreOlder) return@withLock
                    _historyState.update { it.copy(isLoadingOlder = true) }
                    try {
                        val fallback = wsFallbackFullMessages
                        if (fallback != null) {
                            val prevVisible = wsFallbackVisibleCount
                            val nextVisible = minOf(fallback.size, prevVisible + HERMES_HISTORY_PAGE_SIZE)
                            val slice = fallback.takeLast(nextVisible)
                            val prevTail = lastDecodedTailId
                            wsFallbackVisibleCount = nextVisible
                            val added = publishLoadedHistory(slice, target.model.id, tailAnchorId = prevTail)
                            _historyState.update {
                                it.copy(
                                    isLoadingOlder = false,
                                    hasMoreOlder = nextVisible < fallback.size,
                                    loadedRawCount = nextVisible,
                                    prependedEvent = if (added > 0) {
                                        HermesPrependedEvent(prependedTokenSeq.getAndIncrement(), added)
                                    } else {
                                        it.prependedEvent
                                    },
                                )
                            }
                            return@withLock
                        }

                        val sessions = sessionsFor(target.provider)
                        val page = sessions.fetchMessagesPage(
                            id = binding.serverSessionId,
                            profile = target.profileName,
                            limit = HERMES_HISTORY_PAGE_SIZE,
                            offset = nextRestOffset,
                        )
                        val mergedRows = dedupeAndOrderHermesRows(page.rows + rawRows)
                        val prevTail = lastDecodedTailId
                        rawRows = mergedRows
                        nextRestOffset += page.returned

                        val decoded = decodeHermesHistoryRows(
                            rows = mergedRows,
                            localAttachment = sessions.localAttachmentResolver(
                                binding.serverSessionId,
                                target.profileName,
                            ),
                            sessionKey = binding.serverSessionId,
                        ).withAssistantModel(target.model.id)
                        val added = publishLoadedHistory(
                            decoded,
                            target.model.id,
                            tailAnchorId = prevTail,
                            prependingRestPage = true,
                        )
                        _historyState.update {
                            it.copy(
                                isLoadingOlder = false,
                                hasMoreOlder = page.hasMore,
                                loadedRawCount = mergedRows.size,
                                prependedEvent = if (added > 0) {
                                    HermesPrependedEvent(prependedTokenSeq.getAndIncrement(), added)
                                } else {
                                    it.prependedEvent
                                },
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Log.w(TAG, "loadOlder failed for ${binding.serverSessionId}", e)
                        _historyState.update { it.copy(isLoadingOlder = false) }
                        _error.value = e
                    }
                }
            }
        }

        private fun handleTranscriptSnapshot(
            snapshot: HermesTranscriptSnapshot,
            target: HermesTarget,
            serverSessionId: String?,
        ) {
            if (snapshot.deferredHistory) {
                snapshot.totalMessageCount?.let { total ->
                    _historyState.update { it.copy(totalMessageCount = total) }
                }
                if (snapshot.requiresTailRefresh && serverSessionId != null) {
                    scope.launch { refreshLatestRestTail(target, serverSessionId) }
                }
                return
            }
            if (snapshot.uiMessages.isEmpty()) {
                _historyState.update { it.copy(initialLoading = false) }
                return
            }
            scope.launch {
                historyMutex.withLock {
                    val full = snapshot.uiMessages.withAssistantModel(target.model.id)
                    wsFallbackFullMessages = full
                    val visibleCount = if (wsFallbackVisibleCount > 0) {
                        minOf(full.size, wsFallbackVisibleCount)
                    } else {
                        minOf(full.size, HERMES_HISTORY_PAGE_SIZE)
                    }
                    wsFallbackVisibleCount = visibleCount
                    val slice = full.takeLast(visibleCount)
                    publishLoadedHistory(slice, target.model.id)
                    initialHistoryLoaded = true
                    _historyState.update {
                        it.copy(
                            initialLoading = false,
                            hasMoreOlder = visibleCount < full.size,
                            loadedRawCount = visibleCount,
                            totalMessageCount = full.size,
                        )
                    }
                }
            }
        }

        private fun bindGatewayLocked(
            gw: HermesGateway,
            key: String,
            target: HermesTarget,
            serverSessionId: String?,
        ) {
            gw.persistAttachmentQueueRecovery(context)
            gateway = gw
            activeGatewayKey = key
            gatewayForwardJobs = listOf(
                scope.launch { gw.connectionState.collect { _connectionState.value = it } },
                scope.launch {
                    gw.sessionMetrics.collect { incoming ->
                        val incomingModel = incoming?.model?.trim()?.takeIf { it.isNotEmpty() }
                        val prevObserved = lastGatewayObservedModel
                        if (incomingModel != null) {
                            lastGatewayObservedModel = incomingModel
                        }
                        val storedState = registry.getModelState(conversationId)
                        val activeOverride = storedState?.serverModelOverride?.trim()?.takeIf { it.isNotEmpty() }
                        if (incomingModel != null && storedState?.pendingModelSync != true) {
                            if (prevObserved == null || incomingModel != prevObserved) {
                                if (activeOverride == null || incomingModel != prevObserved) {
                                    registry.syncServerObservedModel(
                                        conversationId = conversationId,
                                        model = incomingModel,
                                        provider = incoming?.provider,
                                    )
                                }
                            }
                        }
                        val refreshed = registry.getModelState(conversationId)
                        val refreshedOverride = refreshed?.serverModelOverride?.trim()?.takeIf { it.isNotEmpty() }
                        val refreshedProvider = refreshed?.serverProviderOverride?.trim()?.takeIf { it.isNotEmpty() }
                        _sessionMetrics.value = if (
                            refreshedOverride != null &&
                            incoming != null &&
                            incomingModel == prevObserved &&
                            incomingModel != refreshedOverride
                        ) {
                            incoming.copy(
                                model = refreshedOverride,
                                provider = refreshedProvider ?: incoming.provider,
                            )
                        } else {
                            incoming
                        }
                    }
                },
                scope.launch { gw.todoState.collect { _todoState.value = it } },
                scope.launch {
                    gw.collectResumedTurns(
                        onTranscriptSnapshot = { snapshot ->
                            handleTranscriptSnapshot(snapshot, target, serverSessionId ?: gw.currentStoredSessionId)
                        },
                    ) { resumed ->
                        callbacks?.attachResumedHermesTurn(conversationId, resumed)
                    }
                },
            )
            startProcessWatchLocked()
        }

        private fun startProcessWatchLocked() {
            val gw = gateway ?: return
            if (!isReferenced || processWatchJob?.isActive == true) return
            processWatchJob = scope.launch {
                gw.connectionState.collectLatest { state ->
                    if (state == HermesConnectionState.CONNECTED) pollProcesses(gw)
                }
            }
        }

        private suspend fun pollProcesses(gw: HermesGateway) {
            val pollContext = currentCoroutineContext()
            while (pollContext.isActive) {
                val refreshVersion = gw.processRefreshVersion.value
                val sessionId = synchronized(attachLock) {
                    pollContext.ensureActive()
                    val currentId = gw.currentStoredSessionId
                    if (processSessionId != currentId) {
                        _processes.value = emptyList()
                        processSessionId = currentId
                    }
                    currentId
                }
                try {
                    val entries = gw.listProcesses()
                    synchronized(attachLock) {
                        pollContext.ensureActive()
                        if (gw.currentStoredSessionId == sessionId) _processes.value = entries
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e !is HermesRpcException || e.code != -32601L) {
                        Log.w(TAG, "Failed to list Hermes processes for $conversationId", e)
                    }
                    delay(PROCESS_IDLE_POLL_MS)
                    continue
                }

                val pollInterval = if (gw.isTurnActive || _processes.value.any { it.status == HermesProcessStatus.RUNNING }) {
                    PROCESS_ACTIVE_POLL_MS
                } else {
                    PROCESS_IDLE_POLL_MS
                }
                // Coalesce events during an RPC and its cooldown into one follow-up refresh.
                delay(PROCESS_REFRESH_MIN_GAP_MS)
                withTimeoutOrNull(pollInterval - PROCESS_REFRESH_MIN_GAP_MS) {
                    gw.processRefreshVersion.first { it != refreshVersion }
                }
            }
        }

        private fun stopProcessWatchLocked() {
            processWatchJob?.cancel()
            processWatchJob = null
            processSessionId = null
            _processes.value = emptyList()
        }

        private fun startWatchLoop(gw: HermesGateway, target: HermesTarget, bindingServerId: String?) {
            watchJob?.cancel()
            watchJob = scope.launch {
                try {
                    gw.watchConnection()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "watchConnection ended for $conversationId (server=$bindingServerId)", e)
                    _error.value = e
                }
            }
        }

        private fun closeGatewayLocked() {
            stopProcessWatchLocked()
            watchJob?.cancel()
            watchJob = null
            gatewayForwardJobs.forEach { it.cancel() }
            gatewayForwardJobs = emptyList()
            gateway?.let { runCatching { it.close() } }
            gateway = null
            activeGatewayKey = null
        }

        fun resetForCredentialChange() {
            synchronized(attachLock) {
                initialFetchJob?.cancel()
                initialFetchJob = null
                closeGatewayLocked()
            }
            _connectionState.value = HermesConnectionState.IDLE
            _sessionMetrics.value = null
            _todoState.value = null
            _error.value = null
            initialHistoryLoaded = false
            rawRows = emptyList()
            nextRestOffset = 0
            wsFallbackFullMessages = null
            wsFallbackVisibleCount = 0
            lastDecodedMessages = emptyList()
            searchHistory = emptyList()
            retrySearchCache = false
            lastDecodedTailId = null
        }

        fun dispose() {
            synchronized(attachLock) {
                disposed = true
                initialFetchJob?.cancel()
                evictJob?.cancel()
                closeGatewayLocked()
            }
            scope.cancel()
        }

        private fun gatewayKey(target: HermesTarget, serverSessionId: String?, deferHistory: Boolean): String =
            "${target.provider.id}|${target.provider.baseUrl.trimEnd('/')}|${target.profileKey}|${serverSessionId ?: "new"}|$deferHistory"
    }
}

/**
 * 将多批 Hermes 原始消息行按服务端行 `id`（无 `id` 时回退 `message_uid`）去重，
 * 并保持时间正序（SQLite 行 `id` 升序；无数字 `id` 时保持相对顺序）。
 */
internal fun dedupeAndOrderHermesRows(rows: List<JsonObject>): List<JsonObject> {
    if (rows.size <= 1) return rows
    val deduped = LinkedHashMap<String, JsonObject>(rows.size)
    rows.forEachIndexed { idx, row ->
        val numericId = row.hermesRawRowId()
        val uid = (row["message_uid"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val key = when {
            numericId != null -> "id:$numericId"
            uid != null -> "uid:$uid"
            else -> "pos:$idx:${row.hashCode()}"
        }
        deduped[key] = row
    }
    val values = deduped.values.toList()
    val allHaveNumericId = values.all { it.hermesRawRowId() != null }
    return if (allHaveNumericId) {
        values.sortedBy { it.hermesRawRowId() ?: Long.MAX_VALUE }
    } else {
        values
    }
}

private fun JsonObject.hermesRawRowId(): Long? =
    ((get("row_id") as? JsonPrimitive)?.longOrNull
        ?: (get("_row_id") as? JsonPrimitive)?.longOrNull
        ?: (get("id") as? JsonPrimitive)?.longOrNull)
        ?.takeIf { it > 0L }

private fun JsonObject.withReboundHermesRowId(newRowId: Long): JsonObject {
    val updated = LinkedHashMap<String, JsonElement>(size)
    for ((key, value) in this) {
        updated[key] = when (key) {
            "id", "row_id", "_row_id" -> JsonPrimitive(newRowId)
            else -> value
        }
    }
    return JsonObject(updated)
}

private fun JsonObject.isVisibleHermesBranchRow(): Boolean {
    val role = (get("role") as? JsonPrimitive)?.contentOrNull
    if (role != "user" && role != "assistant") return false
    val displayKind = (get("display_kind") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
    if (displayKind == HERMES_DISPLAY_KIND_HIDDEN) {
        return false
    }
    if (role == "user" && displayKind != null && displayKind in HERMES_SYSTEM_HINT_DISPLAY_KINDS) {
        return false
    }
    return hasNonBlankBranchText(get("display_content")) ||
        hasNonBlankBranchText(get("text")) ||
        hasNonBlankBranchText(get("content"))
}

private fun hasNonBlankBranchText(element: JsonElement?): Boolean = when (element) {
    is JsonPrimitive -> element.contentOrNull?.isNotBlank() == true
    is JsonArray -> element.any(::hasNonBlankBranchText)
    is JsonObject -> hasNonBlankBranchText(element["text"]) || hasNonBlankBranchText(element["content"])
    else -> false
}

private fun List<UIMessage>.withAssistantModel(modelId: Uuid): List<UIMessage> = map { msg ->
    if (msg.role == MessageRole.ASSISTANT && msg.modelId == null) {
        msg.copy(modelId = modelId)
    } else {
        msg
    }
}
