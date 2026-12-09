package me.rerere.rikkahub.ui.pages.chat

import android.app.Application
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.filter
import androidx.paging.map
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAuthClient
import me.rerere.ai.provider.providers.hermes.HermesAuthException
import me.rerere.ai.provider.providers.hermes.HermesConnectionState
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.ai.provider.providers.hermes.HermesRestUnsupportedException
import me.rerere.ai.provider.providers.hermes.HermesRpcException
import me.rerere.ai.provider.providers.hermes.HermesServerException
import me.rerere.ai.provider.providers.hermes.HermesSessionSummary
import me.rerere.ai.provider.providers.hermes.HermesSessions
import me.rerere.ai.provider.providers.hermes.parseHermesSessionSummary
import me.rerere.common.http.await
import me.rerere.rikkahub.R
import me.rerere.rikkahub.conversationIntent
import me.rerere.rikkahub.data.ai.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.ai.RequestLoggingInterceptor
import me.rerere.rikkahub.data.datastore.ConversationSortOrder
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.db.fts.MessageSearchSort
import me.rerere.rikkahub.data.hermes.HERMES_DEFAULT_PROFILE_KEY
import me.rerere.rikkahub.data.hermes.HERMES_PROJECTS_CACHE_TTL_MS
import me.rerere.rikkahub.data.hermes.HermesProjectChange
import me.rerere.rikkahub.data.hermes.HermesProjectGroup
import me.rerere.rikkahub.data.hermes.HermesProjectSession
import me.rerere.rikkahub.data.hermes.HermesProjectsRpc
import me.rerere.rikkahub.data.hermes.HermesProjectsStore
import me.rerere.rikkahub.data.hermes.HermesSessionHub
import me.rerere.rikkahub.data.hermes.HermesTarget
import me.rerere.rikkahub.data.hermes.SideQuestionListFilter
import me.rerere.rikkahub.data.hermes.hermesConversationId
import me.rerere.rikkahub.data.hermes.hermesProfileKey
import me.rerere.rikkahub.data.hermes.resolveHermesTarget
import me.rerere.rikkahub.data.hermes.toNativeConversationStub
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Folder
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.ui.LoadingCoordinator
import me.rerere.rikkahub.ui.hooks.readStringPreference
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.logging.HttpLoggingInterceptor
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.uuid.Uuid

private const val TAG = "ChatDrawerVM"
private const val BOT_CHAT_LOG_TAG = "HermesBotChat"
private const val BOT_CHAT_ERROR_SUMMARY_MAX_LENGTH = 200
private val WINDOWS_ABSOLUTE_PATH = Regex("""^(?:[A-Za-z]:[\\/]|\\\\)""")
private const val BOT_CHAT_TITLE = "Bot Chat"
private const val BOT_CHAT_SOURCE = "bot-chat"
private const val BOT_CHAT_IDS = "conversation_ids"
private const val LAST_CONVERSATION_ID_PREF = "lastConversationId"
private const val BOT_CHAT_ATTACH_WATCH_TIMEOUT_MS = 15_000L
private const val BOT_CHAT_VIEW_CHECK_GRACE_MS = 80L
private const val INLINE_SEARCH_DEBOUNCE_MS = 200L
private const val PINNED_SESSIONS_PREFS = "hermes_pinned_sessions"
private const val LEGACY_PINNED_SESSIONS_KEY = "session_ids"
private const val HERMES_SESSION_LIST_CACHE_TTL_MS = 60_000L
private const val HERMES_SESSION_FLAGS_CACHE_TTL_MS = 60_000L
private const val HERMES_ARCHIVED_CACHE_TTL_MS = 60_000L
private const val BOT_CHAT_VERIFY_TTL_MS = 5 * 60_000L

data class HermesSessionFlagsUiState(
    val providerId: Uuid? = null,
    val profileKey: String = HERMES_DEFAULT_PROFILE_KEY,
    val pinnedIds: Set<String> = emptySet(),
    val unreadIds: Set<String> = emptySet(),
    val archivedIds: Set<String> = emptySet(),
    val summariesById: Map<String, HermesSessionSummary> = emptyMap(),
    val syncedFromServer: Boolean = false,
)

data class HermesArchivedSessionsUiState(
    val sessions: List<HermesSessionSummary> = emptyList(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val unsupported: Boolean = false,
    val errorMessage: String? = null,
)

data class HermesProjectsUiState(
    val projects: List<HermesProjectGroup> = emptyList(),
    val activeProjectId: String? = null,
    val archivedProjects: List<HermesProjectGroup> = emptyList(),
    val scopedSessionIds: Set<String> = emptySet(),
    val providerId: Uuid? = null,
    val profileKey: String = HERMES_DEFAULT_PROFILE_KEY,
    val loading: Boolean = false,
    val isStale: Boolean = false,
    val unsupported: Boolean = false,
    val hasLoaded: Boolean = false,
    val errorMessage: String? = null,
)

data class HermesProjectSessionsUiState(
    val sessions: List<HermesProjectSession>,
    val loading: Boolean = false,
    val errorMessage: String? = null,
)

class ChatDrawerVM(
    private val context: Application,
    private val settingsStore: SettingsStore,
    private val conversationRepo: ConversationRepository,
    private val folderRepo: FolderRepository,
    private val chatService: ChatService,
    private val memoryConsolidationScheduler: MemoryConsolidationScheduler,
    private val hermesSessionHub: HermesSessionHub,
    private val savedStateHandle: SavedStateHandle,
    private val httpClient: OkHttpClient,
) : ViewModel() {

    private val assistantIdFlow = settingsStore.settingsFlow
        .map { it.assistantId }
        .distinctUntilChanged()

    private val botChatMutex = Mutex()
    private val botChatIdsLock = Any()
    private val botChatPrefs = context.getSharedPreferences("hermes_bot_chat", Context.MODE_PRIVATE)
    private val botChatIds = MutableStateFlow(botChatPrefs.getStringSet(BOT_CHAT_IDS, emptySet()).orEmpty().toSet())
    private val knownLocalBotChatStubs = ConcurrentHashMap.newKeySet<Uuid>()
    private val botChatVerifyLock = Any()
    private var botChatVerifyJob: Job? = null
    private val botChatVerifySeq = AtomicLong(0L)

    private data class CachedBotChatCandidate(
        val serverSessionId: String,
        val conversationId: Uuid,
        val fromSettingsCache: Boolean,
    )

    private sealed interface CachedBotChatCheck {
        data object Valid : CachedBotChatCheck
        data class Invalid(val reason: String) : CachedBotChatCheck
        data class TransientError(val error: Throwable) : CachedBotChatCheck
    }

    private sealed interface AttachOutcome {
        data object Connected : AttachOutcome
        data class Error(val error: Throwable) : AttachOutcome
    }

    private val sortOrderFlow = settingsStore.settingsFlow
        .map { it.displaySetting.conversationSortOrder }
        .distinctUntilChanged()

    // 当前选中的文件夹筛选，null 表示「未归类」视图
    private val _selectedFolderId = MutableStateFlow<Uuid?>(null)
    val selectedFolderId: StateFlow<Uuid?> = _selectedFolderId.asStateFlow()

    // 当前助手的文件夹列表（Room Flow，增删改自动刷新）
    val folders: StateFlow<List<Folder>> = assistantIdFlow
        .flatMapLatest { folderRepo.getFoldersOfAssistant(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // 当前助手的记忆库是否正在后台整理；没开记忆的助手即使共用的全局记忆库在整理也不显示
    val memoryDreaming: StateFlow<Boolean> = settingsStore.settingsFlow
        .map { settings -> settings.getCurrentAssistant().takeIf { it.enableMemory }?.memoryId }
        .distinctUntilChanged()
        .flatMapLatest { memoryId ->
            if (memoryId == null) flowOf(false) else memoryConsolidationScheduler.statusOf(memoryId).map { it.running }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    // 侧问会话 ID 集合（同时按 serverSessionId 与本机 conversationId 过滤）：
    // 随服务端 session.list 推导与本地操作实时变化，跨设备一致。
    private val sideQuestionExclusions: Flow<Pair<Set<String>, Set<String>>> =
        hermesSessionHub.sideQuestions.all
            .map { entries ->
                SideQuestionListFilter.excludedConversationIds(entries) to
                    SideQuestionListFilter.excludedServerSessionIds(entries)
            }
            .distinctUntilChanged()

    private val hermesProjectsStore = HermesProjectsStore(context, settingsStore, httpClient)
    private val projectSyncMutex = Mutex()
    private val _pendingProjectChange = MutableStateFlow<HermesProjectChange?>(null)
    val pendingProjectChange = _pendingProjectChange.asStateFlow()
    private val _hermesProjectsState = MutableStateFlow(HermesProjectsUiState())
    val hermesProjectsState: StateFlow<HermesProjectsUiState> = _hermesProjectsState.asStateFlow()

    private val _projectSessions = MutableStateFlow<Map<String, HermesProjectSessionsUiState>>(emptyMap())
    val projectSessions = _projectSessions.asStateFlow()
    private val projectSessionsLoadJobs = mutableMapOf<String, Job>()
    private val _projectExpansion = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val projectExpansion = _projectExpansion.asStateFlow()

    // 离线置顶兜底缓存（复用原 SharedPreferences 文件）；联网同步成功后始终由服务端置顶集合覆盖。
    private val pinnedCachePrefs = context.getSharedPreferences(PINNED_SESSIONS_PREFS, Context.MODE_PRIVATE)
    private val flagSyncMutex = Mutex()
    private val flagMutationMutex = Mutex()
    private val _hermesFlagsState = MutableStateFlow(HermesSessionFlagsUiState())
    private val _hermesArchivedState = MutableStateFlow(HermesArchivedSessionsUiState())
    val hermesArchivedState: StateFlow<HermesArchivedSessionsUiState> = _hermesArchivedState.asStateFlow()
    private var archivedSessionsLoadJob: Job? = null

    // 进程内缓存时间戳：打开抽屉/切换助手优先使用本地缓存，TTL 内不重复请求，过期时后台静默刷新
    private val sessionListSyncedAt = ConcurrentHashMap<String, Long>()
    private val sessionFlagsSyncedAt = ConcurrentHashMap<String, Long>()
    private val archivedSessionsSyncedAt = ConcurrentHashMap<String, Long>()
    private val botChatVerifiedAt = ConcurrentHashMap<String, Long>()
    private val _hasCachedSessions = MutableStateFlow(false)

    private val pinnedRefresh = MutableStateFlow(0)
    val hermesPinnedIds: StateFlow<Set<String>> = _hermesFlagsState
        .map { it.pinnedIds - it.archivedIds }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    val hermesUnreadIds: StateFlow<Set<String>> = _hermesFlagsState
        .map { it.unreadIds }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    val hermesArchivedIds: StateFlow<Set<String>> = _hermesFlagsState
        .map { it.archivedIds }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val hermesPinnedSessions = combine(
        assistantIdFlow, _hermesFlagsState, pinnedRefresh, HermesCredentialStore.version,
    ) { assistantId, flagsState, _, _ -> assistantId to flagsState }
        .mapLatest { (assistantId, flagsState) ->
            val settings = settingsStore.awaitLoaded()
            val assistant = settings.getAssistantById(assistantId)
            val target = assistant?.let { settings.resolveHermesTarget(it) }
            val activePinnedIds = flagsState.pinnedIds - flagsState.archivedIds
            if (activePinnedIds.isEmpty() || target == null) {
                return@mapLatest assistantId to emptyList()
            }
            if (flagsState.providerId != null &&
                (flagsState.providerId != target.provider.id || flagsState.profileKey != target.profileKey)
            ) {
                return@mapLatest assistantId to emptyList()
            }
            val projectSessionById = buildMap<String, HermesProjectSession> {
                _hermesProjectsState.value.projects.forEach { project ->
                    project.previewSessions.forEach { put(it.id, it) }
                }
                _projectSessions.value.values.forEach { uiState ->
                    uiState.sessions.forEach { put(it.id, it) }
                }
            }
            val resolved = LinkedHashMap<String, HermesProjectSession>(activePinnedIds.size)
            val missingIds = ArrayList<String>()
            for (id in activePinnedIds) {
                val fromFlags = flagsState.summariesById[id]?.takeUnless { it.archived }
                if (fromFlags != null) {
                    resolved[id] = fromFlags.toProjectSession(pinnedOverride = true)
                    continue
                }
                val fromProject = projectSessionById[id]
                if (fromProject != null) {
                    resolved[id] = fromProject.copy(pinned = true)
                    continue
                }
                missingIds.add(id)
            }
            if (missingIds.isNotEmpty() && hermesSessionHub.hasCredentials(target.provider)) {
                val fetched = runCatching {
                    HermesProjectsRpc(context, target.provider, httpClient).use { rpc ->
                        missingIds.mapNotNull { id ->
                            try {
                                rpc.findStoredSession(id, target.profileName)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w(TAG, "Could not resolve pinned Hermes session", e)
                                null
                            }
                        }
                    }
                }.getOrDefault(emptyList())
                for (session in fetched) {
                    resolved[session.id] = session.copy(pinned = true)
                }
            }
            // 离线兜底：若仍未从服务端拿到条目，尝试用本地 Room 占位行补齐展示
            for (id in missingIds) {
                if (id in resolved) continue
                val convId = hermesSessionHub.registry.findConversationId(target.provider.id, target.profileKey, id)
                    ?: hermesConversationId(target.provider.id, target.profileKey, id)
                val local = runCatching { conversationRepo.getConversationById(convId) }.getOrNull() ?: continue
                resolved[id] = HermesProjectSession(
                    id = id,
                    title = local.title,
                    startedAt = local.createAt.toEpochMilli() / 1000.0,
                    lastActive = local.updateAt.toEpochMilli() / 1000.0,
                    pinned = true,
                )
            }
            assistantId to resolved.values.sortedByDescending { maxOf(it.lastActive, it.startedAt) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val nativePinnedConversations = combine(
        assistantIdFlow, _selectedFolderId, conversationRepo.getPinnedConversations(),
    ) { assistantId, folderId, pinned ->
        pinned.filter { it.assistantId == assistantId && it.folderId == folderId }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _inlineSearchState = MutableStateFlow(InlineSearchState())
    val inlineSearchState: StateFlow<InlineSearchState> = _inlineSearchState.asStateFlow()
    private var inlineSearchJob: Job? = null
    private var inlineSearchOpenJob: Job? = null

    val isCurrentAssistantHermes: StateFlow<Boolean> = settingsStore.settingsFlow
        .map { settings -> settings.resolveHermesTarget(settings.getCurrentAssistant()) != null }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val useHermesServerProjects: Flow<Boolean> = combine(
        isCurrentAssistantHermes,
        _hermesProjectsState.map { it.unsupported }.distinctUntilChanged(),
    ) { isHermes, unsupported ->
        isHermes && !unsupported
    }.distinctUntilChanged()

    private data class HermesScopedSessionFilter(
        val providerId: Uuid? = null,
        val profileKey: String = HERMES_DEFAULT_PROFILE_KEY,
        val serverSessionIds: Set<String> = emptySet(),
        val deterministicConversationIds: Set<String> = emptySet(),
    )

    // 属于 Hermes 真实项目的会话 ID 集合（仅由非 __no_project__ 的项目成员计算，不排除兜底桶会话）。
    private val hermesScopedSessionFilter: Flow<HermesScopedSessionFilter> = _hermesProjectsState
        .map { state ->
            val providerId = state.providerId
            val scopedIds = state.scopedSessionIds
            if (providerId == null || scopedIds.isEmpty()) {
                HermesScopedSessionFilter()
            } else {
                HermesScopedSessionFilter(
                    providerId = providerId,
                    profileKey = state.profileKey,
                    serverSessionIds = scopedIds,
                    deterministicConversationIds = scopedIds.mapTo(HashSet(scopedIds.size)) { sid ->
                        hermesConversationId(providerId, state.profileKey, sid).toString()
                    },
                )
            }
        }
        .distinctUntilChanged()

    private data class DrawerFilterState(
        val sideQuestionIds: Set<String>,
        val sideQuestionServerIds: Set<String>,
        val botIds: Set<String>,
        val hermesScoped: HermesScopedSessionFilter,
        val useServerProjects: Boolean,
        val pinnedIds: Set<String>,
        val archivedIds: Set<String>,
    )

    private val drawerFilterState: Flow<DrawerFilterState> = combine(
        sideQuestionExclusions,
        botChatIds,
        hermesScopedSessionFilter,
        useHermesServerProjects,
        _hermesFlagsState,
    ) { (sideQuestionIds, sideQuestionServerIds), botIds, hermesScoped, useServerProjects, flagsState ->
        DrawerFilterState(
            sideQuestionIds = sideQuestionIds,
            sideQuestionServerIds = sideQuestionServerIds,
            botIds = botIds,
            hermesScoped = hermesScoped,
            useServerProjects = useServerProjects,
            pinnedIds = flagsState.pinnedIds - flagsState.archivedIds,
            archivedIds = flagsState.archivedIds,
        )
    }

    private data class ConversationListQuery(
        val assistantId: Uuid,
        val folderId: Uuid?,
        val sortOrder: ConversationSortOrder,
        val filter: DrawerFilterState,
    )

    val conversations: Flow<PagingData<Conversation>> =
        combine(
            assistantIdFlow,
            _selectedFolderId,
            sortOrderFlow,
            drawerFilterState,
        ) { assistantId, folderId, sortOrder, filter ->
            ConversationListQuery(assistantId, folderId, sortOrder, filter)
        }
            .flatMapLatest { (assistantId, folderId, sortOrder, filter) ->
                // Hermes 网关项目模式以服务端分组为准，不再用本地 Room 文件夹补位或按本地 folder_id 隐藏会话
                val paging = when {
                    filter.useServerProjects -> conversationRepo.getConversationsOfAssistant(assistantId)
                        .map { rows -> PagingData.from(rows.sortedByDescending { it.updateAt }) }
                    folderId == null -> conversationRepo.getUnfiledConversationsOfAssistantPaging(assistantId, sortOrder)
                    else -> conversationRepo.getConversationsOfFolderPaging(folderId, sortOrder)
                }
                paging.map { pagingData ->
                    pagingData
                        // 侧问只在右屏显示；属于 Hermes 真实项目的会话按真实项目成员集排除出近期列表（兜底桶保留）。
                        .filter { conversation ->
                            val binding = hermesSessionHub.registry.getByConversationId(conversation.id)
                            val isArchived = binding != null && binding.serverSessionId in filter.archivedIds
                            val isPinned = if (filter.useServerProjects || binding != null) {
                                binding != null && binding.serverSessionId in filter.pinnedIds
                            } else {
                                conversation.isPinned
                            }
                            val isScopedToProject = (filter.useServerProjects || folderId == null) &&
                                isScopedHermesConversation(
                                    conversationId = conversation.id,
                                    scoped = filter.hermesScoped,
                                )
                            val isSideQuestionByServerId =
                                binding != null && binding.serverSessionId in filter.sideQuestionServerIds
                            !isArchived && !isPinned && !isScopedToProject && !isSideQuestionByServerId &&
                                SideQuestionListFilter.isVisibleInConversationList(
                                    conversation.id.toString(),
                                    filter.sideQuestionIds,
                                ) && conversation.id.toString() !in filter.botIds &&
                                !(conversation.title == BOT_CHAT_TITLE && hermesSessionHub.isHermesBound(conversation.id))
                        }
                }
            }
            .cachedIn(viewModelScope)

    // 抽屉内不再绘制重复的局部同步转圈，统一由 LoadingCoordinator 在冷加载/强刷时展示单一遮罩
    val hermesSyncing: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()

    // 已有本地缓存时，后台静默刷新失败不打断列表展示；仅冷启动无缓存失败时暴露错误与重试入口
    val hermesSyncError: StateFlow<String?> = combine(
        hermesSessionHub.syncError,
        _hasCachedSessions,
    ) { error, hasCache ->
        if (hasCache) null else error
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val scrollIndex: Int get() = savedStateHandle["scrollIndex"] ?: 0
    val scrollOffset: Int get() = savedStateHandle["scrollOffset"] ?: 0

    init {
        viewModelScope.launch {
            val assistantId = assistantIdFlow.first()
            val settings = settingsStore.awaitLoaded()
            val assistant = settings.getAssistantById(assistantId)
            val target = assistant?.let { settings.resolveHermesTarget(it) }
            if (target != null && hermesSessionHub.hasCredentials(target.provider)) {
                syncHermesSessionsWithCache(assistantId, includeProfiles = true, force = false)
            } else {
                hermesSessionHub.syncProfilesAndSessions()
            }
        }
        // 助手切换时同步目标项目（Hermes 助手以服务端项目为准，不回填本地 Room 文件夹）并按缓存策略拉取 Hermes 会话
        viewModelScope.launch {
            assistantIdFlow.collect { assistantId ->
                val settings = settingsStore.awaitLoaded()
                val isHermes = settings.getAssistantById(assistantId)?.let { settings.resolveHermesTarget(it) } != null
                _selectedFolderId.value = if (isHermes) {
                    null
                } else {
                    hermesSessionHub.resolveTargetProjectFolder(assistantId)?.id
                }
                syncHermesSessionsWithCache(assistantId, includeProfiles = false, force = false)
            }
        }
        // 启动及切换助手时拉取 Hermes 项目分组（受 60 秒缓存窗口保护，先展示缓存再按需刷新）及会话级标记
        viewModelScope.launch {
            assistantIdFlow.collectLatest { assistantId ->
                launch { syncHermesSessionFlags(assistantId, force = false) }
                syncHermesProjectsForAssistant(assistantId, force = false)
            }
        }
        // 凭据更新（登录/切换账号）后清空内存缓存并重新同步
        viewModelScope.launch {
            var initialized = false
            HermesCredentialStore.version.collect {
                if (!initialized) {
                    initialized = true
                    return@collect
                }
                hermesProjectsStore.invalidateMemoryCache()
                sessionListSyncedAt.clear()
                sessionFlagsSyncedAt.clear()
                archivedSessionsSyncedAt.clear()
                botChatVerifiedAt.clear()
                val assistantId = assistantIdFlow.first()
                launch { syncHermesSessionFlags(assistantId, force = true) }
                syncHermesProjectsForAssistant(assistantId, force = true)
            }
        }
        // 响应外部显式切换项目请求（如 Debug 入口或启动参数指定 testproject）
        viewModelScope.launch {
            hermesSessionHub.projectSelectionRequests.collect { selection ->
                val currentAssistantId = assistantIdFlow.first()
                if (selection.assistantId == null || selection.assistantId == currentAssistantId) {
                    _selectedFolderId.value = selection.folderId
                }
            }
        }
    }

    private fun isWithinTtl(timestampMs: Long?, ttlMs: Long): Boolean {
        if (timestampMs == null || timestampMs <= 0L) return false
        val age = System.currentTimeMillis() - timestampMs
        return age in 0 until ttlMs
    }

    private suspend fun hasLocalConversationsCache(assistantId: Uuid): Boolean = runCatching {
        conversationRepo.getRecentConversations(assistantId, limit = 1).isNotEmpty()
    }.getOrDefault(false)

    private suspend fun syncHermesSessionsWithCache(
        assistantId: Uuid,
        includeProfiles: Boolean,
        force: Boolean,
        showOverlayOverride: Boolean? = null,
    ) {
        val settings = settingsStore.awaitLoaded()
        val assistant = settings.getAssistantById(assistantId) ?: return
        val target = settings.resolveHermesTarget(assistant)
        if (target == null) {
            if (includeProfiles) {
                hermesSessionHub.syncProfilesAndSessions(assistantId)
            }
            return
        }
        if (!hermesSessionHub.hasCredentials(target.provider)) return

        val cacheKey = "$assistantId|${target.provider.id}|${target.profileKey}"
        val hasLocalCache = hasLocalConversationsCache(assistantId) || sessionListSyncedAt.containsKey(cacheKey)
        _hasCachedSessions.value = hasLocalCache
        if (!force && !includeProfiles && isWithinTtl(sessionListSyncedAt[cacheKey], HERMES_SESSION_LIST_CACHE_TTL_MS)) {
            return
        }

        val showOverlay = showOverlayOverride ?: (!hasLocalCache || force)
        if (showOverlay) {
            LoadingCoordinator.show(
                source = "drawer_sessions_sync",
                message = context.getString(R.string.chat_page_conversations_loading),
            )
        }
        try {
            if (includeProfiles) {
                hermesSessionHub.syncProfilesAndSessions(assistantId)
            } else {
                hermesSessionHub.syncSessionsForAssistant(assistantId)
            }
            if (hermesSessionHub.syncError.value == null) {
                sessionListSyncedAt[cacheKey] = System.currentTimeMillis()
                _hasCachedSessions.value = true
            }
        } finally {
            if (showOverlay) {
                LoadingCoordinator.hide("drawer_sessions_sync")
            }
        }
    }

    fun refreshHermes(includeProfiles: Boolean = false) {
        viewModelScope.launch {
            val assistantId = assistantIdFlow.first()
            launch {
                syncHermesSessionFlags(assistantId, force = includeProfiles)
            }
            launch {
                syncHermesProjectsForAssistant(assistantId, force = includeProfiles)
            }
            if (_hermesArchivedState.value.loaded && !_hermesArchivedState.value.unsupported) {
                loadArchivedHermesSessions(force = includeProfiles)
            }
            syncHermesSessionsWithCache(
                assistantId = assistantId,
                includeProfiles = includeProfiles,
                force = includeProfiles,
            )
        }
    }

    /**
     * 左屏下拉刷新对话列表：复用现有 Hermes 同步路径（profile 目录、会话标志、项目树、归档列表、会话列表），
     * 强制刷新但不弹全屏加载遮罩；失败时仅记录日志并保留原列表，让指示器静默收起。
     */
    suspend fun refreshConversations() {
        try {
            val assistantId = assistantIdFlow.first()
            pinnedRefresh.update { it + 1 }
            coroutineScope {
                launch {
                    runCatching { syncHermesSessionFlags(assistantId, force = true) }
                        .onFailure { e ->
                            if (e is CancellationException) throw e
                            Log.w(TAG, "Pull-to-refresh session flags failed", e)
                        }
                }
                launch {
                    runCatching { syncHermesProjectsForAssistant(assistantId, force = true) }
                        .onFailure { e ->
                            if (e is CancellationException) throw e
                            Log.w(TAG, "Pull-to-refresh projects failed", e)
                        }
                }
                if (_hermesArchivedState.value.loaded && !_hermesArchivedState.value.unsupported) {
                    runCatching { loadArchivedHermesSessions(force = true) }
                        .onFailure { e ->
                            if (e is CancellationException) throw e
                            Log.w(TAG, "Pull-to-refresh archived sessions failed", e)
                        }
                }
                runCatching {
                    syncHermesSessionsWithCache(
                        assistantId = assistantId,
                        includeProfiles = true,
                        force = true,
                        showOverlayOverride = false,
                    )
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Pull-to-refresh sessions failed", e)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Pull-to-refresh conversations failed", e)
        }
    }

    fun refreshHermesProjects(force: Boolean = true) {
        pinnedRefresh.update { it + 1 }
        viewModelScope.launch {
            val assistantId = assistantIdFlow.first()
            syncHermesProjectsForAssistant(assistantId, force = force)
        }
    }

    fun changeHermesProject(
        change: HermesProjectChange,
        expectedProviderId: Uuid?,
        expectedProfileKey: String,
        onFinished: (errorMessage: String?) -> Unit,
    ) {
        if (!_pendingProjectChange.compareAndSet(null, change)) return
        viewModelScope.launch {
            val error = try {
                projectSyncMutex.withLock {
                    val settings = settingsStore.awaitLoaded()
                    val assistant = settings.getCurrentAssistant()
                    val target = settings.resolveHermesTarget(assistant)
                    if (target == null || target.provider.id != expectedProviderId ||
                        target.profileKey != expectedProfileKey || !hermesSessionHub.hasCredentials(target.provider)
                    ) {
                        return@withLock context.getString(R.string.chat_page_hermes_project_create_unavailable)
                    }
                    val result = hermesProjectsStore.changeProject(target.provider, target.profileName, change)
                    val tree = result.tree ?: return@withLock result.errorMessage
                    val currentSettings = settingsStore.awaitLoaded()
                    val currentTarget = currentSettings.resolveHermesTarget(currentSettings.getCurrentAssistant())
                    if (currentTarget == null ||
                        hermesProjectsStore.cacheKeyFor(currentTarget.provider, currentTarget.profileName) !=
                        hermesProjectsStore.cacheKeyFor(target.provider, target.profileName)
                    ) {
                        return@withLock null
                    }

                    _hermesProjectsState.value = HermesProjectsUiState(
                        projects = tree.projects,
                        archivedProjects = tree.archivedProjects,
                        activeProjectId = tree.activeId,
                        scopedSessionIds = tree.scopedSessionIds,
                        providerId = target.provider.id,
                        profileKey = target.profileKey,
                        hasLoaded = true,
                    )
                    retainProjectSessions(tree.projects)
                    if (change.affectsGrouping) refreshHermesProjects()
                    null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not change Hermes project", e)
                context.getString(R.string.chat_page_hermes_project_operation_failed)
            } finally {
                _pendingProjectChange.value = null
            }
            onFinished(error)
        }
    }

    fun setHermesProjectExpanded(projectId: String, expanded: Boolean) {
        _projectExpansion.update { it + (projectId to expanded) }
    }

    fun loadHermesProjectSessions(projectId: String, force: Boolean = false) {
        loadHermesProjectSessionsInternal(projectId = projectId, force = force, silentRefresh = false)
    }

    private fun loadHermesProjectSessionsInternal(
        projectId: String,
        force: Boolean,
        silentRefresh: Boolean,
    ) {
        if (projectSessionsLoadJobs[projectId]?.isActive == true && !force) return
        if (!force && projectId in _projectSessions.value) return
        val state = _hermesProjectsState.value
        val project = state.projects.firstOrNull { it.id == projectId } ?: return
        projectSessionsLoadJobs[projectId]?.cancel()
        val previous = _projectSessions.value[projectId]
        val initialSessions = previous?.sessions ?: project.previewSessions
        val hasInitialData = initialSessions.isNotEmpty()
        // 已有缓存或预览时先立即渲染且不展示重复转圈；无数据时由 LoadingCoordinator 统一展示遮罩
        _projectSessions.update {
            it + (projectId to HermesProjectSessionsUiState(
                sessions = initialSessions,
                loading = false,
            ))
        }
        projectSessionsLoadJobs[projectId] = viewModelScope.launch {
            val target = currentProjectTarget() ?: run {
                _projectSessions.update {
                    it + (projectId to HermesProjectSessionsUiState(
                        sessions = initialSessions,
                        loading = false,
                        errorMessage = if (hasInitialData) {
                            null
                        } else {
                            context.getString(R.string.chat_page_hermes_project_sessions_retry)
                        },
                    ))
                }
                return@launch
            }
            val memoryCached = hermesProjectsStore.getCachedProjectSessions(
                provider = target.provider,
                projectId = projectId,
                profileName = target.profileName,
            )
            val fallbackSessions = memoryCached ?: initialSessions
            val hasAnyCache = fallbackSessions.isNotEmpty()
            if (memoryCached != null && memoryCached != initialSessions) {
                _projectSessions.update {
                    it + (projectId to HermesProjectSessionsUiState(
                        sessions = memoryCached,
                        loading = false,
                    ))
                }
            }
            val showOverlay = (!hasAnyCache || force) && !silentRefresh
            if (showOverlay) {
                LoadingCoordinator.show(
                    source = "drawer_project_sessions:$projectId",
                    message = context.getString(R.string.loading_projects),
                )
            }
            try {
                val result = hermesProjectsStore.loadProjectSessions(
                    provider = target.provider,
                    projectId = projectId,
                    profileName = target.profileName,
                    fallbackPreview = fallbackSessions,
                    force = force,
                )
                val resolvedSessions = if (result.sessions.isNotEmpty()) result.sessions else fallbackSessions
                _projectSessions.update {
                    it + (projectId to HermesProjectSessionsUiState(
                        sessions = resolvedSessions,
                        loading = false,
                        // 刷新失败时若已有旧数据则静默保留，不打断展示
                        errorMessage = if (resolvedSessions.isNotEmpty()) null else result.errorMessage,
                    ))
                }
            } finally {
                if (showOverlay) {
                    LoadingCoordinator.hide("drawer_project_sessions:$projectId")
                }
            }
        }
    }

    private fun retainProjectSessions(projects: List<HermesProjectGroup>) {
        val ids = projects.mapTo(HashSet()) { it.id }
        val removed = projectSessionsLoadJobs.keys - ids
        removed.forEach { projectSessionsLoadJobs.remove(it)?.cancel() }
        _projectSessions.update { rows -> rows.filterKeys { it in ids } }
        _projectExpansion.update { rows -> rows.filterKeys { it in ids } }
    }

    private fun offlinePinCacheKey(providerId: Uuid, profileKey: String): String =
        "$LEGACY_PINNED_SESSIONS_KEY:$providerId:$profileKey"

    private fun readOfflinePinCache(providerId: Uuid, profileKey: String): Set<String> {
        val scopedKey = offlinePinCacheKey(providerId, profileKey)
        if (pinnedCachePrefs.contains(scopedKey)) {
            return pinnedCachePrefs.getStringSet(scopedKey, emptySet()).orEmpty().toSet()
        }
        return pinnedCachePrefs.getStringSet(LEGACY_PINNED_SESSIONS_KEY, emptySet()).orEmpty().toSet()
    }

    private fun writeOfflinePinCache(providerId: Uuid, profileKey: String, ids: Set<String>) {
        pinnedCachePrefs.edit()
            .putStringSet(offlinePinCacheKey(providerId, profileKey), ids)
            .remove(LEGACY_PINNED_SESSIONS_KEY)
            .apply()
    }

    private suspend fun syncHermesSessionFlags(assistantId: Uuid, force: Boolean = false) {
        flagSyncMutex.withLock {
            val settings = settingsStore.awaitLoaded()
            if (settings.getCurrentAssistant().id != assistantId) return
            val assistant = settings.getAssistantById(assistantId)
            val target = assistant?.let { settings.resolveHermesTarget(it) }
            if (target == null) {
                _hermesFlagsState.value = HermesSessionFlagsUiState()
                archivedSessionsLoadJob?.cancel()
                _hermesArchivedState.value = HermesArchivedSessionsUiState()
                return
            }

            val previous = _hermesFlagsState.value
            val targetChanged = previous.providerId != target.provider.id || previous.profileKey != target.profileKey
            val flagsCacheKey = "${target.provider.id}|${target.profileKey}"
            if (!force && !targetChanged && previous.syncedFromServer &&
                isWithinTtl(sessionFlagsSyncedAt[flagsCacheKey], HERMES_SESSION_FLAGS_CACHE_TTL_MS)
            ) {
                return
            }
            if (targetChanged) {
                archivedSessionsLoadJob?.cancel()
                _hermesArchivedState.value = HermesArchivedSessionsUiState()
                val cachedPins = readOfflinePinCache(target.provider.id, target.profileKey)
                _hermesFlagsState.value = HermesSessionFlagsUiState(
                    providerId = target.provider.id,
                    profileKey = target.profileKey,
                    pinnedIds = cachedPins,
                    syncedFromServer = false,
                )
            } else if (!previous.syncedFromServer && previous.pinnedIds.isEmpty()) {
                val cachedPins = readOfflinePinCache(target.provider.id, target.profileKey)
                if (cachedPins.isNotEmpty()) {
                    _hermesFlagsState.value = previous.copy(pinnedIds = cachedPins)
                }
            }

            if (!hermesSessionHub.hasCredentials(target.provider)) return

            val serverSummaries = try {
                HermesSessions(context, target.provider, httpClient).use { sessions ->
                    sessions.listRest(profile = target.profileName)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 离线或服务端不支持 REST 列表时保留本地置顶缓存作为兜底，不清空已有兜底状态
                Log.w(TAG, "Could not sync Hermes session flags via REST; keeping offline fallback", e)
                return
            }

            if (settingsStore.awaitLoaded().getCurrentAssistant().id != assistantId) return
            val serverPinnedIds = serverSummaries.filter { it.pinned }.mapTo(HashSet()) { it.id }
            val serverUnreadIds = serverSummaries.filter { it.unread }.mapTo(HashSet()) { it.id }
            // 联网成功以服务端为准整份覆盖置顶状态与离线缓存，避免两边各存一套
            writeOfflinePinCache(target.provider.id, target.profileKey, serverPinnedIds)
            sessionFlagsSyncedAt[flagsCacheKey] = System.currentTimeMillis()
            _hermesFlagsState.value = HermesSessionFlagsUiState(
                providerId = target.provider.id,
                profileKey = target.profileKey,
                pinnedIds = serverPinnedIds,
                unreadIds = serverUnreadIds,
                archivedIds = emptySet(),
                summariesById = serverSummaries.associateBy { it.id },
                syncedFromServer = true,
            )
        }
    }

    fun loadArchivedHermesSessions(force: Boolean = false) {
        val current = _hermesArchivedState.value
        if (archivedSessionsLoadJob?.isActive == true && !force) return
        archivedSessionsLoadJob?.cancel()
        archivedSessionsLoadJob = viewModelScope.launch {
            val settings = settingsStore.awaitLoaded()
            val assistant = settings.getCurrentAssistant()
            val target = settings.resolveHermesTarget(assistant)
            if (target == null || !hermesSessionHub.hasCredentials(target.provider)) {
                if (!current.loaded) {
                    _hermesArchivedState.value = HermesArchivedSessionsUiState(
                        loaded = false,
                        errorMessage = context.getString(R.string.chat_page_drawer_flag_sync_unavailable),
                    )
                }
                return@launch
            }
            val cacheKey = "${target.provider.id}|${target.profileKey}"
            if (!force && current.loaded && isWithinTtl(archivedSessionsSyncedAt[cacheKey], HERMES_ARCHIVED_CACHE_TTL_MS)) {
                return@launch
            }
            val showOverlay = !current.loaded || force
            if (showOverlay) {
                LoadingCoordinator.show(
                    source = "drawer_archived_sessions",
                    message = context.getString(R.string.loading_archived_chats),
                )
            }
            try {
                val archived = HermesSessions(context, target.provider, httpClient).use { sessions ->
                    sessions.listArchived(profile = target.profileName)
                }
                if (settingsStore.awaitLoaded().getCurrentAssistant().id != assistant.id) return@launch
                archivedSessionsSyncedAt[cacheKey] = System.currentTimeMillis()
                _hermesArchivedState.value = HermesArchivedSessionsUiState(
                    sessions = archived,
                    loading = false,
                    loaded = true,
                    unsupported = false,
                    errorMessage = null,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: HermesRestUnsupportedException) {
                archivedSessionsSyncedAt[cacheKey] = System.currentTimeMillis()
                _hermesArchivedState.value = HermesArchivedSessionsUiState(
                    sessions = emptyList(),
                    loading = false,
                    loaded = true,
                    unsupported = true,
                    errorMessage = null,
                )
            } catch (e: Exception) {
                Log.w(TAG, "Could not load archived Hermes sessions", e)
                // 已有缓存时后台刷新失败静默保留旧数据、不弹错误也不清空
                _hermesArchivedState.value = _hermesArchivedState.value.copy(
                    loading = false,
                    errorMessage = if (current.loaded) null else formatFlagSyncError(e),
                )
            } finally {
                if (showOverlay) {
                    LoadingCoordinator.hide("drawer_archived_sessions")
                }
            }
        }
    }

    fun updateHermesSessionFlags(
        sessionId: String,
        pinned: Boolean? = null,
        archived: Boolean? = null,
        unread: Boolean? = null,
        fallbackSummary: HermesSessionSummary? = null,
        onError: (String) -> Unit,
    ) {
        if (pinned == null && archived == null && unread == null) return
        viewModelScope.launch {
            flagMutationMutex.withLock {
                val settings = settingsStore.awaitLoaded()
                val assistant = settings.getCurrentAssistant()
                val target = settings.resolveHermesTarget(assistant)
                if (target == null || !hermesSessionHub.hasCredentials(target.provider)) {
                    onError(context.getString(R.string.chat_page_drawer_flag_sync_unavailable))
                    return@withLock
                }

                val previousFlags = _hermesFlagsState.value
                val previousArchived = _hermesArchivedState.value
                val previousProjectSessions = _projectSessions.value
                val existingInArchived = previousArchived.sessions.firstOrNull { it.id == sessionId }
                val wasArchived = sessionId in previousFlags.archivedIds || existingInArchived != null
                val wasPinned = existingInArchived?.pinned ?: (sessionId in previousFlags.pinnedIds)
                val wasUnread = existingInArchived?.unread ?: (sessionId in previousFlags.unreadIds)
                val baseSummary = previousFlags.summariesById[sessionId]
                    ?: existingInArchived
                    ?: fallbackSummary
                    ?: HermesSessionSummary(
                        id = sessionId,
                        title = "",
                        preview = "",
                        startedAt = 0.0,
                        messageCount = 0,
                        pinned = wasPinned,
                        archived = wasArchived,
                        unread = wasUnread,
                    )

                // 1. 乐观更新单条 UI 状态
                val optimisticPinned = pinned ?: wasPinned
                val optimisticArchived = archived ?: wasArchived
                val optimisticUnread = unread ?: wasUnread
                val optimisticSummary = baseSummary.copy(
                    pinned = optimisticPinned,
                    archived = optimisticArchived,
                    unread = optimisticUnread,
                )
                applySingleSessionFlagsToState(
                    sessionId = sessionId,
                    summary = optimisticSummary,
                    pinned = optimisticPinned,
                    archived = optimisticArchived,
                    unread = optimisticUnread,
                    providerId = target.provider.id,
                    profileKey = target.profileKey,
                )

                // 2. PATCH 同步到服务端；成功后仅用返回对象刷新该条，不重拉全表
                try {
                    val result = HermesSessions(context, target.provider, httpClient).use { sessions ->
                        sessions.setSessionFlags(
                            sessionId = sessionId,
                            pinned = pinned,
                            archived = archived,
                            unread = unread,
                            profile = target.profileName,
                        )
                    }
                    val confirmedPinned = result.session?.pinned ?: result.pinned ?: optimisticPinned
                    val confirmedArchived = result.session?.archived ?: result.archived ?: optimisticArchived
                    val confirmedUnread = result.session?.unread ?: result.unread ?: optimisticUnread
                    val confirmedSummary = (result.session ?: baseSummary).copy(
                        pinned = confirmedPinned,
                        archived = confirmedArchived,
                        unread = confirmedUnread,
                    )
                    applySingleSessionFlagsToState(
                        sessionId = sessionId,
                        summary = confirmedSummary,
                        pinned = confirmedPinned,
                        archived = confirmedArchived,
                        unread = confirmedUnread,
                        providerId = target.provider.id,
                        profileKey = target.profileKey,
                    )
                    writeOfflinePinCache(
                        providerId = target.provider.id,
                        profileKey = target.profileKey,
                        ids = _hermesFlagsState.value.pinnedIds - _hermesFlagsState.value.archivedIds,
                    )
                    syncLocalStubAfterFlagChange(
                        summary = confirmedSummary,
                        archived = confirmedArchived,
                        shouldUpsertActiveStub = archived == false || result.session != null,
                        target = target,
                        assistantId = assistant.id,
                    )
                } catch (e: CancellationException) {
                    // 取消时回滚乐观 UI，防止停留在未提交状态
                    _hermesFlagsState.value = previousFlags
                    _hermesArchivedState.value = previousArchived
                    _projectSessions.value = previousProjectSessions
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not update Hermes session flags for $sessionId", e)
                    _hermesFlagsState.value = previousFlags
                    _hermesArchivedState.value = previousArchived
                    _projectSessions.value = previousProjectSessions
                    onError(formatFlagSyncError(e))
                }
            }
        }
    }

    private fun applySingleSessionFlagsToState(
        sessionId: String,
        summary: HermesSessionSummary,
        pinned: Boolean,
        archived: Boolean,
        unread: Boolean,
        providerId: Uuid,
        profileKey: String,
    ) {
        _hermesFlagsState.update { state ->
            val nextPinned = if (pinned) state.pinnedIds + sessionId else state.pinnedIds - sessionId
            val nextUnread = if (unread) state.unreadIds + sessionId else state.unreadIds - sessionId
            val nextArchived = if (archived) state.archivedIds + sessionId else state.archivedIds - sessionId
            val nextSummaries = if (archived) {
                state.summariesById - sessionId
            } else {
                state.summariesById + (sessionId to summary)
            }
            state.copy(
                providerId = state.providerId ?: providerId,
                profileKey = if (state.providerId != null) state.profileKey else profileKey,
                pinnedIds = nextPinned,
                unreadIds = nextUnread,
                archivedIds = nextArchived,
                summariesById = nextSummaries,
            )
        }
        _hermesArchivedState.update { state ->
            if (!state.loaded || state.unsupported) return@update state
            val without = state.sessions.filterNot { it.id == sessionId }
            val nextSessions = if (archived) listOf(summary) + without else without
            state.copy(sessions = nextSessions)
        }
        _projectSessions.update { map ->
            if (map.isEmpty()) return@update map
            var changed = false
            val updated = map.mapValues { (_, uiState) ->
                val idx = uiState.sessions.indexOfFirst { it.id == sessionId }
                if (idx < 0) {
                    uiState
                } else {
                    changed = true
                    val nextList = if (archived) {
                        uiState.sessions.filterNot { it.id == sessionId }
                    } else {
                        uiState.sessions.toMutableList().apply {
                            this[idx] = this[idx].copy(
                                title = summary.title.ifBlank { this[idx].title },
                                pinned = pinned,
                            )
                        }
                    }
                    uiState.copy(sessions = nextList)
                }
            }
            if (changed) updated else map
        }
    }

    private suspend fun syncLocalStubAfterFlagChange(
        summary: HermesSessionSummary,
        archived: Boolean,
        shouldUpsertActiveStub: Boolean,
        target: HermesTarget,
        assistantId: Uuid,
    ) {
        val convId = hermesSessionHub.registry.findConversationId(
            providerId = target.provider.id,
            profileKey = target.profileKey,
            serverSessionId = summary.id,
        ) ?: hermesConversationId(target.provider.id, target.profileKey, summary.id)
        if (archived) {
            val generating = runCatching {
                chatService.getGenerationJobStateFlow(convId).first()?.isActive == true
            }.getOrDefault(false)
            if (!generating) {
                runCatching { conversationRepo.deleteMetadataOnly(convId) }
                    .onFailure { err ->
                        if (err is CancellationException) throw err
                        Log.w(TAG, "Failed to remove archived local metadata stub $convId", err)
                    }
            }
        } else if (shouldUpsertActiveStub && (summary.title.isNotBlank() || summary.startedAt > 0.0)) {
            val registeredId = hermesSessionHub.registry.resolveOrRegisterSynced(
                providerId = target.provider.id,
                profileKey = target.profileKey,
                serverSessionId = summary.id,
            )
            runCatching {
                conversationRepo.upsertRemoteSummary(
                    summary.toNativeConversationStub(
                        conversationId = registeredId,
                        assistantId = assistantId,
                        modelId = target.model.id,
                    ),
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
                Log.w(TAG, "Failed to update local metadata stub $registeredId", err)
            }
        }
    }

    private fun formatFlagSyncError(error: Throwable): String = when {
        error is HermesAuthException -> error.message ?: context.getString(R.string.chat_page_drawer_flag_sync_failed)
        !error.message.isNullOrBlank() -> context.getString(R.string.chat_page_drawer_flag_sync_failed_detail, error.message)
        else -> context.getString(R.string.chat_page_drawer_flag_sync_failed)
    }

    fun removeHermesSessionFromLocalFlags(sessionId: String) {
        _hermesFlagsState.update { state ->
            state.copy(
                pinnedIds = state.pinnedIds - sessionId,
                unreadIds = state.unreadIds - sessionId,
                archivedIds = state.archivedIds - sessionId,
                summariesById = state.summariesById - sessionId,
            )
        }
        val latest = _hermesFlagsState.value
        latest.providerId?.let { pid ->
            writeOfflinePinCache(pid, latest.profileKey, latest.pinnedIds - latest.archivedIds)
        }
        _hermesArchivedState.update { state ->
            if (state.sessions.none { it.id == sessionId }) state
            else state.copy(sessions = state.sessions.filterNot { it.id == sessionId })
        }
    }

    fun resolveHermesSessionConversationId(serverSessionId: String, target: HermesTarget): Uuid =
        hermesSessionHub.registry.findConversationId(target.provider.id, target.profileKey, serverSessionId)
            ?: hermesConversationId(target.provider.id, target.profileKey, serverSessionId)

    suspend fun openHermesSessionSummary(summary: HermesSessionSummary): Uuid? {
        val settings = settingsStore.awaitLoaded()
        val assistant = settings.getCurrentAssistant()
        val target = settings.resolveHermesTarget(assistant) ?: return null
        if (!hermesSessionHub.hasCredentials(target.provider)) return null
        return openHermesProjectSession(summary, target, assistant.id)
    }

    fun hermesSessionId(conversationId: Uuid): String? {
        val binding = hermesSessionHub.registry.getByConversationId(conversationId) ?: return null
        val flagsState = _hermesFlagsState.value
        val providerId = flagsState.providerId ?: _hermesProjectsState.value.providerId ?: return null
        val profileKey = if (flagsState.providerId != null) flagsState.profileKey else _hermesProjectsState.value.profileKey
        return binding.serverSessionId.takeIf {
            binding.providerId == providerId.toString() && binding.profileKey == profileKey
        }
    }

    private fun HermesSessionSummary.toProjectSession(pinnedOverride: Boolean = pinned): HermesProjectSession =
        HermesProjectSession(
            id = id,
            title = title,
            preview = preview,
            startedAt = startedAt,
            lastActive = lastActive,
            messageCount = messageCount,
            source = source,
            pinned = pinnedOverride,
        )

    private suspend fun currentProjectTarget(): HermesTarget? {
        val settings = settingsStore.awaitLoaded()
        val target = settings.resolveHermesTarget(settings.getCurrentAssistant()) ?: return null
        val state = _hermesProjectsState.value
        return target.takeIf {
            state.providerId == it.provider.id && state.profileKey == it.profileKey &&
                hermesSessionHub.hasCredentials(it.provider)
        }
    }

    private suspend fun projectDirectory(target: HermesTarget, project: HermesProjectGroup): String? =
        when {
            project.folders != null -> project.sessionDirectory()
            project.isAuto -> project.id.takeIf { it.startsWith("/") || WINDOWS_ABSOLUTE_PATH.containsMatchIn(it) }
            else -> HermesProjectsRpc(context, target.provider, httpClient).use {
                it.getProject(project.id, target.profileName).sessionDirectory()
            }
        }

    suspend fun createHermesProjectSession(project: HermesProjectGroup): Uuid? {
        val assistantId = assistantIdFlow.first()
        val target = currentProjectTarget() ?: throw IOException("Hermes project is unavailable")
        val cwd = projectDirectory(target, project)
        if (cwd == null) {
            setHermesProjectExpanded(project.id, true)
            return null
        }
        val summary = HermesProjectsRpc(context, target.provider, httpClient).use {
            it.createSession(cwd, target.profileName)
        }
        val conversationId = openHermesProjectSession(summary, target, assistantId)
        if (assistantIdFlow.first() == assistantId && currentProjectTarget() == target) {
            setHermesProjectExpanded(project.id, true)
            refreshHermesProjects()
        }
        return conversationId
    }

    fun moveHermesSessionToProject(
        sessionId: String,
        project: HermesProjectGroup,
        expectedProviderId: Uuid?,
        expectedProfileKey: String,
        onError: (String) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val moved = projectSyncMutex.withLock {
                    val target = currentProjectTarget()
                        ?.takeIf { it.provider.id == expectedProviderId && it.profileKey == expectedProfileKey }
                        ?: throw IOException("Hermes project is unavailable")
                    val currentProject = _hermesProjectsState.value.projects.firstOrNull { it.id == project.id }
                    val cwd = currentProject?.let { projectDirectory(target, it) }
                    if (cwd.isNullOrBlank()) {
                        onError(context.getString(R.string.chat_page_hermes_project_move_invalid_directory))
                        return@withLock false
                    }
                    HermesGateway.moveSessionToWorkspace(
                        context, target.provider, httpClient, target.profileName, sessionId, cwd,
                    )
                    true
                }
                if (moved) refreshHermesProjects()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not move Hermes session to project", e)
                val message = when ((e as? HermesRpcException)?.reason) {
                    "session_busy" -> R.string.chat_page_hermes_project_move_busy
                    "invalid_params" -> R.string.chat_page_hermes_project_move_invalid_directory
                    else -> R.string.chat_page_hermes_project_move_failed
                }
                onError(context.getString(message))
            }
        }
    }

    /** 根据服务端会话 ID 解析本地 Conversation ID，用于高亮当前打开的会话。 */
    fun resolveHermesProjectSessionConversationId(serverSessionId: String): Uuid? {
        val state = _hermesProjectsState.value
        val providerId = state.providerId ?: return null
        return hermesSessionHub.registry.findConversationId(providerId, state.profileKey, serverSessionId)
            ?: hermesConversationId(providerId, state.profileKey, serverSessionId)
    }

    /** 打开项目分组中的某条 Hermes 会话：按精确 serverSessionId 确保本地绑定与占位行就绪。 */
    suspend fun openHermesProjectSession(session: HermesProjectSession): Uuid? {
        val target = currentProjectTarget() ?: return null
        return openHermesProjectSession(session.toSessionSummary(), target, assistantIdFlow.first())
    }

    private suspend fun openHermesProjectSession(
        session: HermesSessionSummary,
        target: HermesTarget,
        assistantId: Uuid,
    ): Uuid {
        val conversationId = hermesSessionHub.registry.resolveOrRegisterSynced(
            providerId = target.provider.id,
            profileKey = target.profileKey,
            serverSessionId = session.id,
        )
        if (!conversationRepo.existsConversationById(conversationId)) {
            conversationRepo.upsertRemoteSummary(
                session.toNativeConversationStub(
                    conversationId = conversationId,
                    assistantId = assistantId,
                    modelId = target.model.id,
                ),
            )
        }
        return conversationId
    }

    private suspend fun syncHermesProjectsForAssistant(assistantId: Uuid, force: Boolean) {
        projectSyncMutex.withLock {
            syncHermesProjects(assistantId, force)
        }
    }

    private suspend fun syncHermesProjects(assistantId: Uuid, force: Boolean) {
        val settings = settingsStore.awaitLoaded()
        if (settings.getCurrentAssistant().id != assistantId) return
        val assistant = settings.getAssistantById(assistantId)
        val target = assistant?.let { settings.resolveHermesTarget(it) }
        if (target == null || !hermesSessionHub.hasCredentials(target.provider)) {
            _hermesProjectsState.value = HermesProjectsUiState()
            retainProjectSessions(emptyList())
            return
        }

        val previous = _hermesProjectsState.value
        val targetChanged = previous.providerId != target.provider.id || previous.profileKey != target.profileKey
        if (targetChanged) {
            retainProjectSessions(emptyList())
        }
        if (_selectedFolderId.value != null) {
            _selectedFolderId.value = null
        }

        // 先读取本地缓存（内存/DataStore），保证网关不可达或慢响应时也能先渲染，且不触发遮罩或重复转圈
        val cached = hermesProjectsStore.loadCachedTree(target.provider, target.profileName)
        if (cached != null) {
            val ageMs = System.currentTimeMillis() - cached.fetchedAtEpochMillis
            val cacheExpired = cached.fetchedAtEpochMillis <= 0L || ageMs !in 0 until HERMES_PROJECTS_CACHE_TTL_MS
            _hermesProjectsState.value = HermesProjectsUiState(
                projects = cached.projects,
                archivedProjects = cached.archivedProjects,
                activeProjectId = cached.activeId,
                scopedSessionIds = cached.scopedSessionIds,
                providerId = target.provider.id,
                profileKey = target.profileKey,
                loading = false,
                isStale = cacheExpired && !targetChanged && previous.isStale,
                unsupported = false,
                hasLoaded = true,
                errorMessage = null,
            )
        } else {
            _hermesProjectsState.value = HermesProjectsUiState(
                providerId = target.provider.id,
                profileKey = target.profileKey,
                loading = false,
                isStale = false,
                unsupported = false,
                hasLoaded = false,
                errorMessage = null,
            )
        }

        val showOverlay = cached == null || force
        if (showOverlay) {
            LoadingCoordinator.show(
                source = "drawer_projects_sync",
                message = context.getString(R.string.loading_projects),
            )
        }
        val result = try {
            hermesProjectsStore.fetchOrRefreshTree(
                provider = target.provider,
                profileName = target.profileName,
                force = force,
            )
        } finally {
            if (showOverlay) {
                LoadingCoordinator.hide("drawer_projects_sync")
            }
        }
        if (settingsStore.awaitLoaded().getCurrentAssistant().id != assistantId) return
        if (result.unsupported) {
            _hermesProjectsState.value = HermesProjectsUiState(
                providerId = target.provider.id,
                profileKey = target.profileKey,
                loading = false,
                isStale = false,
                unsupported = true,
                hasLoaded = true,
                errorMessage = null,
            )
            retainProjectSessions(emptyList())
            return
        }
        val tree = result.tree
        if (tree != null) {
            // 服务端数据或降级缓存整份覆盖客户端状态；刷新失败且有旧缓存时保留旧数据、不打断展示
            val silentFallback = result.isStale && cached != null
            _hermesProjectsState.value = HermesProjectsUiState(
                projects = tree.projects,
                archivedProjects = tree.archivedProjects,
                activeProjectId = tree.activeId,
                scopedSessionIds = tree.scopedSessionIds,
                providerId = target.provider.id,
                profileKey = target.profileKey,
                loading = false,
                isStale = if (silentFallback) false else result.isStale,
                unsupported = false,
                hasLoaded = true,
                errorMessage = if (silentFallback) null else result.errorMessage,
            )
            retainProjectSessions(tree.projects)
            if (!result.fromCache) {
                val loadedIds = projectSessionsLoadJobs.keys.toList()
                loadedIds.forEach { projectId ->
                    if (_projectExpansion.value[projectId] ?: (projectId == tree.activeId)) {
                        loadHermesProjectSessionsInternal(projectId, force = true, silentRefresh = true)
                    } else {
                        projectSessionsLoadJobs.remove(projectId)?.cancel()
                        _projectSessions.update { it - projectId }
                    }
                }
            }
        } else {
            _hermesProjectsState.value = HermesProjectsUiState(
                providerId = target.provider.id,
                profileKey = target.profileKey,
                loading = false,
                isStale = false,
                unsupported = false,
                hasLoaded = true,
                errorMessage = result.errorMessage,
            )
        }
    }

    private fun isScopedHermesConversation(
        conversationId: Uuid,
        scoped: HermesScopedSessionFilter,
    ): Boolean {
        if (scoped.serverSessionIds.isEmpty()) return false
        if (conversationId.toString() in scoped.deterministicConversationIds) return true
        val binding = hermesSessionHub.registry.getByConversationId(conversationId) ?: return false
        val expectedProviderId = scoped.providerId?.toString()
        if (expectedProviderId != null && binding.providerId != expectedProviderId) return false
        if (binding.profileKey != scoped.profileKey) return false
        return binding.serverSessionId in scoped.serverSessionIds
    }

    internal suspend fun openHermesBotChat(assistantId: Uuid?): Uuid {
        val settings = settingsStore.settingsFlow.value.takeUnless { it.init }
            ?: settingsStore.awaitLoaded()
        val assistant = assistantId?.let { settings.getAssistantById(it) }
            ?: throw IOException("Missing Hermes Bot Chat assistant").also { err ->
                logBotChatStep(
                    step = "open",
                    elapsedMs = 0L,
                    result = "error",
                    fields = "assistantId=$assistantId",
                    error = err,
                )
            }
        val target = settings.resolveHermesTarget(assistant)
            ?: throw IOException("Missing Hermes Bot Chat provider").also { err ->
                logBotChatStep(
                    step = "open",
                    elapsedMs = 0L,
                    result = "error",
                    fields = "assistantId=${assistant.id} assistantName=${assistant.name}",
                    error = err,
                )
            }
        if (!hermesSessionHub.hasCredentials(target.provider)) {
            val err = IOException("Missing Hermes credentials")
            logBotChatStep(
                step = "open",
                elapsedMs = 0L,
                result = "error",
                fields = "profile=${target.profileKey} providerId=${target.provider.id}",
                error = err,
            )
            throw err
        }

        val cacheKey = botChatProfileCacheKey(target.provider.id, target.profileName)
        val localCandidate = findLocalBotChatCandidate(
            settings = settings,
            assistantId = assistant.id,
            target = target,
            cacheKey = cacheKey,
        )
        if (localCandidate != null) {
            logBotChatStep(
                step = "open",
                elapsedMs = 0L,
                result = "cache_hit",
                fields = "profile=${target.profileKey} sessionId=${localCandidate.serverSessionId} fromSettings=${localCandidate.fromSettingsCache}",
            )
            return openCachedBotChatOptimistically(
                assistantId = assistant.id,
                target = target,
                cacheKey = cacheKey,
                candidate = localCandidate,
            )
        }

        return botChatMutex.withLock {
            val latestSettings = settingsStore.settingsFlow.value.takeUnless { it.init }
                ?: settingsStore.awaitLoaded()
            val latestAssistant = assistantId?.let { latestSettings.getAssistantById(it) }
                ?: throw IOException("Missing Hermes Bot Chat assistant")
            val latestTarget = latestSettings.resolveHermesTarget(latestAssistant)
                ?: throw IOException("Missing Hermes Bot Chat provider")
            if (!hermesSessionHub.hasCredentials(latestTarget.provider)) {
                throw IOException("Missing Hermes credentials")
            }
            val latestCacheKey = botChatProfileCacheKey(latestTarget.provider.id, latestTarget.profileName)
            val rechecked = findLocalBotChatCandidate(
                settings = latestSettings,
                assistantId = latestAssistant.id,
                target = latestTarget,
                cacheKey = latestCacheKey,
            )
            if (rechecked != null) {
                logBotChatStep(
                    step = "open",
                    elapsedMs = 0L,
                    result = "cache_hit",
                    fields = "profile=${latestTarget.profileKey} sessionId=${rechecked.serverSessionId} fromSettings=${rechecked.fromSettingsCache}",
                )
                return@withLock openCachedBotChatOptimistically(
                    assistantId = latestAssistant.id,
                    target = latestTarget,
                    cacheKey = latestCacheKey,
                    candidate = rechecked,
                )
            }
            LoadingCoordinator.show(
                source = "bot_chat_open",
                message = context.getString(R.string.chat_page_drawer_hermes_loading),
            )
            try {
                resolveAndPersistRemoteBotChat(
                    assistantId = latestAssistant.id,
                    target = latestTarget,
                    cacheKey = latestCacheKey,
                )
            } finally {
                LoadingCoordinator.hide("bot_chat_open")
            }
        }
    }

    private suspend fun openCachedBotChatOptimistically(
        assistantId: Uuid,
        target: HermesTarget,
        cacheKey: String,
        candidate: CachedBotChatCandidate,
    ): Uuid {
        ensureLocalBotChatReady(
            conversationId = candidate.conversationId,
            serverSessionId = candidate.serverSessionId,
            assistantId = assistantId,
            target = target,
        )
        val previousLastConversationId = context.readStringPreference(LAST_CONVERSATION_ID_PREF)
        launchBotChatVerification(
            assistantId = assistantId,
            cacheKey = cacheKey,
            candidate = candidate,
            previousLastConversationId = previousLastConversationId,
        )
        return candidate.conversationId
    }

    private suspend fun findLocalBotChatCandidate(
        settings: Settings,
        assistantId: Uuid,
        target: HermesTarget,
        cacheKey: String,
    ): CachedBotChatCandidate? {
        val registry = hermesSessionHub.registry
        val providerIdText = target.provider.id.toString()

        // 1. 首选持久化在 Settings DataStore 的 profile 级缓存
        val cachedServerId = settings.hermesBotChatSessions
            ?.get(cacheKey)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (cachedServerId != null) {
            val conversationId = registry.findConversationId(target.provider.id, target.profileKey, cachedServerId)
                ?: hermesConversationId(target.provider.id, target.profileKey, cachedServerId)
            return CachedBotChatCandidate(
                serverSessionId = cachedServerId,
                conversationId = conversationId,
                fromSettingsCache = true,
            )
        }

        // 2. 兼容老版本已有 Bot Chat 绑定（botChatIds + HermesSessionRegistry），升级后不丢绑定
        val legacyCandidates = botChatIds.value.mapNotNull { rawId ->
            val convId = runCatching { Uuid.parse(rawId) }.getOrNull() ?: return@mapNotNull null
            val binding = registry.getByConversationId(convId) ?: return@mapNotNull null
            if (binding.providerId == providerIdText &&
                binding.profileKey == target.profileKey &&
                binding.serverSessionId.isNotBlank()
            ) {
                CachedBotChatCandidate(
                    serverSessionId = binding.serverSessionId,
                    conversationId = convId,
                    fromSettingsCache = false,
                )
            } else {
                null
            }
        }
        if (legacyCandidates.size == 1) {
            return legacyCandidates.first()
        }
        if (legacyCandidates.size > 1) {
            val bestLegacy = legacyCandidates
                .map { candidate ->
                    val updatedAt = conversationRepo.getConversationById(candidate.conversationId)
                        ?.updateAt
                        ?.toEpochMilli() ?: Long.MIN_VALUE
                    candidate to updatedAt
                }
                .maxByOrNull { it.second }
                ?.first
            if (bestLegacy != null) return bestLegacy
        }

        // 3. 首次无缓存时复用抽屉已同步落库的会话列表，避免在已有列表的情况下重复拉取 session.list
        val syncedConversations = conversationRepo
            .searchConversationsOfAssistant(assistantId, BOT_CHAT_TITLE)
            .first()
        for (conversation in syncedConversations) {
            if (conversation.title != BOT_CHAT_TITLE) continue
            val binding = registry.getByConversationId(conversation.id) ?: continue
            if (binding.providerId == providerIdText &&
                binding.profileKey == target.profileKey &&
                binding.serverSessionId.isNotBlank()
            ) {
                knownLocalBotChatStubs.add(conversation.id)
                return CachedBotChatCandidate(
                    serverSessionId = binding.serverSessionId,
                    conversationId = conversation.id,
                    fromSettingsCache = false,
                )
            }
        }
        return null
    }

    private suspend fun ensureLocalBotChatReady(
        conversationId: Uuid,
        serverSessionId: String,
        assistantId: Uuid,
        target: HermesTarget,
    ) {
        val registry = hermesSessionHub.registry
        val existingBinding = registry.getByConversationId(conversationId)
        val providerIdText = target.provider.id.toString()
        if (existingBinding == null ||
            existingBinding.providerId != providerIdText ||
            existingBinding.profileKey != target.profileKey ||
            existingBinding.serverSessionId != serverSessionId
        ) {
            registry.bind(conversationId, target.provider.id, target.profileKey, serverSessionId)
        }
        rememberBotChatConversationId(conversationId)
        if (conversationId !in knownLocalBotChatStubs) {
            if (!conversationRepo.existsConversationById(conversationId)) {
                conversationRepo.upsertRemoteSummary(
                    HermesSessionSummary(
                        id = serverSessionId,
                        title = BOT_CHAT_TITLE,
                        preview = "",
                        startedAt = 0.0,
                        messageCount = 0,
                        source = BOT_CHAT_SOURCE,
                    ).toNativeConversationStub(
                        conversationId = conversationId,
                        assistantId = assistantId,
                        modelId = target.model.id,
                    ),
                )
            }
            knownLocalBotChatStubs.add(conversationId)
        }
    }

    private fun launchBotChatVerification(
        assistantId: Uuid,
        cacheKey: String,
        candidate: CachedBotChatCandidate,
        previousLastConversationId: String?,
    ) {
        val generation = botChatVerifySeq.incrementAndGet()
        synchronized(botChatVerifyLock) {
            botChatVerifyJob?.cancel()
            botChatVerifyJob = viewModelScope.launch(Dispatchers.IO) {
                try {
                    verifyCachedBotChatInBackground(
                        generation = generation,
                        assistantId = assistantId,
                        expectedCacheKey = cacheKey,
                        candidate = candidate,
                        previousLastConversationId = previousLastConversationId,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "Background Hermes Bot Chat verification failed unexpectedly", e)
                }
            }
        }
    }

    private suspend fun verifyCachedBotChatInBackground(
        generation: Long,
        assistantId: Uuid,
        expectedCacheKey: String,
        candidate: CachedBotChatCandidate,
        previousLastConversationId: String?,
    ) {
        val latestSettings = settingsStore.awaitLoaded()
        val latestAssistant = latestSettings.getAssistantById(assistantId) ?: return
        val latestTarget = latestSettings.resolveHermesTarget(latestAssistant) ?: return
        if (!hermesSessionHub.hasCredentials(latestTarget.provider)) return

        val latestCacheKey = botChatProfileCacheKey(latestTarget.provider.id, latestTarget.profileName)
        if (latestCacheKey != expectedCacheKey) {
            // profile 变更：不删旧 profile 缓存，直接为新 profile 走远端查找/创建并切换
            recoverBotChatInBackground(
                generation = generation,
                assistantId = assistantId,
                staleCacheKey = null,
                staleConversationId = candidate.conversationId,
                staleServerSessionId = candidate.serverSessionId,
                previousLastConversationId = previousLastConversationId,
                reason = "profile_changed",
            )
            return
        }

        val check = if (candidate.fromSettingsCache &&
            isWithinTtl(botChatVerifiedAt[expectedCacheKey], BOT_CHAT_VERIFY_TTL_MS)
        ) {
            CachedBotChatCheck.Valid
        } else {
            checkCachedServerSession(latestTarget, candidate.serverSessionId)
        }
        when (check) {
            is CachedBotChatCheck.Invalid -> {
                botChatVerifiedAt.remove(expectedCacheKey)
                recoverBotChatInBackground(
                    generation = generation,
                    assistantId = assistantId,
                    staleCacheKey = expectedCacheKey,
                    staleConversationId = candidate.conversationId,
                    staleServerSessionId = candidate.serverSessionId,
                    previousLastConversationId = previousLastConversationId,
                    reason = check.reason,
                )
            }

            CachedBotChatCheck.Valid -> {
                botChatVerifiedAt[expectedCacheKey] = System.currentTimeMillis()
                if (!candidate.fromSettingsCache) {
                    settingsStore.updateHermesBotChatSession(expectedCacheKey, candidate.serverSessionId)
                }
                // 缓存仅用于提前渲染，仍继续监听本次挂载连接结果，防止 REST 200 但 WS session.resume 报失效
                if (isStillViewingConversation(candidate.conversationId, previousLastConversationId, generation)) {
                    val attachError = awaitAttachOutcome(candidate.conversationId)
                    if (attachError != null && isSessionInvalidatedError(attachError)) {
                        recoverBotChatInBackground(
                            generation = generation,
                            assistantId = assistantId,
                            staleCacheKey = expectedCacheKey,
                            staleConversationId = candidate.conversationId,
                            staleServerSessionId = candidate.serverSessionId,
                            previousLastConversationId = previousLastConversationId,
                            reason = "attach_invalidated:${attachError.message}",
                        )
                    }
                }
            }

            is CachedBotChatCheck.TransientError -> {
                Log.w(TAG, "Transient error verifying cached Bot Chat ${candidate.serverSessionId}", check.error)
                if (isStillViewingConversation(candidate.conversationId, previousLastConversationId, generation)) {
                    val attachError = awaitAttachOutcome(candidate.conversationId)
                    if (attachError != null && isSessionInvalidatedError(attachError)) {
                        recoverBotChatInBackground(
                            generation = generation,
                            assistantId = assistantId,
                            staleCacheKey = expectedCacheKey,
                            staleConversationId = candidate.conversationId,
                            staleServerSessionId = candidate.serverSessionId,
                            previousLastConversationId = previousLastConversationId,
                            reason = "attach_invalidated_after_transient:${attachError.message}",
                        )
                    }
                }
            }
        }
    }

    private suspend fun checkCachedServerSession(
        target: HermesTarget,
        serverSessionId: String,
    ): CachedBotChatCheck {
        return try {
            HermesSessions(context, target.provider, httpClient).use { sessions ->
                try {
                    val page = sessions.fetchMessagesPage(
                        id = serverSessionId,
                        profile = target.profileName,
                        limit = 1,
                    )
                    if (page.notFound) {
                        CachedBotChatCheck.Invalid("rest_not_found")
                    } else {
                        CachedBotChatCheck.Valid
                    }
                } catch (_: HermesRestUnsupportedException) {
                    val found = BotChatRpc(context, target.provider, httpClient).use { rpc ->
                        rpc.find(target.profileName)
                    }
                    if (found?.id == serverSessionId) {
                        CachedBotChatCheck.Valid
                    } else {
                        CachedBotChatCheck.Invalid("rpc_missing_or_mismatch")
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (isSessionInvalidatedError(e)) {
                CachedBotChatCheck.Invalid("verify_error:${e.message}")
            } else {
                CachedBotChatCheck.TransientError(e)
            }
        }
    }

    private suspend fun awaitAttachOutcome(conversationId: Uuid): Throwable? {
        val connectionFlow = hermesSessionHub.observeConnectionState(conversationId)
        val errorFlow = hermesSessionHub.observeError(conversationId)
        val outcome = withTimeoutOrNull(BOT_CHAT_ATTACH_WATCH_TIMEOUT_MS) {
            combine(connectionFlow, errorFlow) { state, error -> state to error }
                .mapNotNull { (state, error) ->
                    when {
                        error != null -> AttachOutcome.Error(error)
                        state == HermesConnectionState.CONNECTED -> AttachOutcome.Connected
                        else -> null
                    }
                }
                .first()
        }
        return when (outcome) {
            is AttachOutcome.Error -> outcome.error
            AttachOutcome.Connected, null -> null
        }
    }

    private suspend fun recoverBotChatInBackground(
        generation: Long,
        assistantId: Uuid,
        staleCacheKey: String?,
        staleConversationId: Uuid,
        staleServerSessionId: String,
        previousLastConversationId: String?,
        reason: String,
    ) {
        Log.i(TAG, "Cached Hermes Bot Chat invalidated ($reason), falling back to remote lookup")
        if (staleCacheKey != null) {
            settingsStore.clearHermesBotChatSessionIfMatches(staleCacheKey, staleServerSessionId)
            knownLocalBotChatStubs.remove(staleConversationId)
        }

        val resolvedConversationId = try {
            botChatMutex.withLock {
                val latestSettings = settingsStore.awaitLoaded()
                val latestAssistant = latestSettings.getAssistantById(assistantId)
                    ?: throw IOException("Missing Hermes Bot Chat assistant")
                val latestTarget = latestSettings.resolveHermesTarget(latestAssistant)
                    ?: throw IOException("Missing Hermes Bot Chat provider")
                if (!hermesSessionHub.hasCredentials(latestTarget.provider)) {
                    throw IOException("Missing Hermes credentials")
                }
                val latestCacheKey = botChatProfileCacheKey(latestTarget.provider.id, latestTarget.profileName)
                resolveAndPersistRemoteBotChat(
                    assistantId = latestAssistant.id,
                    target = latestTarget,
                    cacheKey = latestCacheKey,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val summary = formatBotChatErrorSummary(e)
            Log.w(TAG, "Fallback Hermes Bot Chat lookup failed: $summary", e)
            logBotChatStep(
                step = "recover",
                elapsedMs = 0L,
                result = "error",
                fields = "staleSessionId=$staleServerSessionId reason=$reason",
                error = e,
            )
            if (isStillViewingConversation(staleConversationId, previousLastConversationId, generation)) {
                chatService.addError(
                    error = IOException(summary, e),
                    conversationId = staleConversationId,
                    title = context.getString(R.string.chat_page_drawer_hermes_failed),
                )
            }
            return
        }

        if (staleCacheKey != null && resolvedConversationId != staleConversationId) {
            cleanupStaleBotChatLocalState(
                staleConversationId = staleConversationId,
                staleServerSessionId = staleServerSessionId,
            )
        }

        if (resolvedConversationId == staleConversationId) {
            hermesSessionHub.clearError(staleConversationId)
            hermesSessionHub.retryConnect(staleConversationId)
        } else if (isStillViewingConversation(staleConversationId, previousLastConversationId, generation)) {
            withContext(Dispatchers.Main) {
                runCatching {
                    context.startActivity(
                        conversationIntent(context, resolvedConversationId.toString())
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }.onFailure { err ->
                    Log.w(TAG, "Failed to switch UI to fallback Bot Chat $resolvedConversationId", err)
                    chatService.addError(
                        error = err,
                        conversationId = staleConversationId,
                        title = context.getString(R.string.chat_page_drawer_hermes_failed),
                    )
                }
            }
        }
    }

    private suspend fun cleanupStaleBotChatLocalState(
        staleConversationId: Uuid,
        staleServerSessionId: String,
    ) {
        val generating = runCatching {
            chatService.getGenerationJobStateFlow(staleConversationId).first()?.isActive == true
        }.getOrDefault(false)
        if (generating) return

        val binding = hermesSessionHub.registry.getByConversationId(staleConversationId)
        if (binding?.serverSessionId == staleServerSessionId) {
            hermesSessionHub.registry.removeByConversationId(staleConversationId)
        }
        forgetBotChatConversationId(staleConversationId)
        knownLocalBotChatStubs.remove(staleConversationId)
        runCatching {
            conversationRepo.deleteMetadataOnly(staleConversationId)
        }.onFailure { err ->
            if (err is CancellationException) throw err
            Log.w(TAG, "Failed to delete stale Bot Chat stub $staleConversationId", err)
        }
    }

    private suspend fun isStillViewingConversation(
        conversationId: Uuid,
        previousLastConversationId: String?,
        generation: Long,
    ): Boolean {
        if (botChatVerifySeq.get() != generation) return false
        val targetId = conversationId.toString()
        val current = context.readStringPreference(LAST_CONVERSATION_ID_PREF)
        if (current == targetId) return true
        // 缓存校验可能先于 ChatVM.init 写入 lastConversationId 完成，给一帧短窗口避免误判已离开
        if (current == previousLastConversationId) {
            delay(BOT_CHAT_VIEW_CHECK_GRACE_MS)
            if (botChatVerifySeq.get() != generation) return false
            return context.readStringPreference(LAST_CONVERSATION_ID_PREF) == targetId
        }
        return false
    }

    private suspend fun resolveAndPersistRemoteBotChat(
        assistantId: Uuid,
        target: HermesTarget,
        cacheKey: String,
    ): Uuid {
        val botChat = BotChatRpc(context, target.provider, httpClient).use { rpc ->
            val findStart = System.nanoTime()
            val found = try {
                rpc.find(target.profileName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logBotChatStep(
                    step = "find",
                    elapsedMs = elapsedMillisSince(findStart),
                    result = "error",
                    fields = "profile=${target.profileKey}",
                    error = e,
                )
                throw e
            }
            logBotChatStep(
                step = "find",
                elapsedMs = elapsedMillisSince(findStart),
                result = if (found != null) "hit" else "miss",
                fields = buildString {
                    append("profile=").append(target.profileKey)
                    if (found != null) append(" sessionId=").append(found.id)
                },
            )
            if (found != null) {
                logBotChatStep(
                    step = "create",
                    elapsedMs = 0L,
                    result = "skipped",
                    fields = "profile=${target.profileKey} sessionId=${found.id}",
                )
                found
            } else {
                val createStart = System.nanoTime()
                val created = try {
                    rpc.create(target.profileName)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logBotChatStep(
                        step = "create",
                        elapsedMs = elapsedMillisSince(createStart),
                        result = "error",
                        fields = "profile=${target.profileKey}",
                        error = e,
                    )
                    throw e
                }
                logBotChatStep(
                    step = "create",
                    elapsedMs = elapsedMillisSince(createStart),
                    result = "ok",
                    fields = "profile=${target.profileKey} sessionId=${created.id}",
                )
                created
            }
        }
        val registry = hermesSessionHub.registry
        val conversationId = registry.findConversationId(target.provider.id, target.profileKey, botChat.id)
            ?: hermesConversationId(target.provider.id, target.profileKey, botChat.id)

        verifyStoredBotChatSession(target, conversationId, botChat.id)

        val bindStart = System.nanoTime()
        try {
            // Exact-title lookups also return hidden sessions. Don't mark a new binding as synced from the ordinary list.
            registry.bind(conversationId, target.provider.id, target.profileKey, botChat.id)
            rememberBotChatConversationId(conversationId)
            conversationRepo.upsertRemoteSummary(
                botChat.copy(title = BOT_CHAT_TITLE).toNativeConversationStub(
                    conversationId = conversationId,
                    assistantId = assistantId,
                    modelId = target.model.id,
                ),
            )
            knownLocalBotChatStubs.add(conversationId)
            settingsStore.updateHermesBotChatSession(cacheKey, botChat.id)
            logBotChatStep(
                step = "bind",
                elapsedMs = elapsedMillisSince(bindStart),
                result = "ok",
                fields = "profile=${target.profileKey} sessionId=${botChat.id} conversationId=$conversationId",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logBotChatStep(
                step = "bind",
                elapsedMs = elapsedMillisSince(bindStart),
                result = "error",
                fields = "profile=${target.profileKey} sessionId=${botChat.id} conversationId=$conversationId",
                error = e,
            )
            throw e
        }
        return conversationId
    }

    private suspend fun verifyStoredBotChatSession(
        target: HermesTarget,
        conversationId: Uuid,
        serverSessionId: String,
    ) {
        // Check the exact stored session before the chat route can replace the current conversation.
        // Run REST check and WS resume check concurrently to reduce cold-start verification latency.
        HermesSessions(context, target.provider, httpClient).use { sessions ->
            coroutineScope {
                val restCheck = async {
                    val restStart = System.nanoTime()
                    var loggedFailure = false
                    try {
                        val page = sessions.fetchMessagesPage(serverSessionId, profile = target.profileName, limit = 1)
                        if (page.notFound) {
                            val err = IOException("Hermes Bot Chat disappeared before opening")
                            loggedFailure = true
                            logBotChatStep(
                                step = "restCheck",
                                elapsedMs = elapsedMillisSince(restStart),
                                result = "not_found",
                                fields = "profile=${target.profileKey} sessionId=$serverSessionId",
                                error = err,
                            )
                            throw err
                        }
                        logBotChatStep(
                            step = "restCheck",
                            elapsedMs = elapsedMillisSince(restStart),
                            result = "ok",
                            fields = "profile=${target.profileKey} sessionId=$serverSessionId returned=${page.returned}",
                        )
                    } catch (e: HermesRestUnsupportedException) {
                        // Legacy gateways without REST /messages still verify via WS session.resume below.
                        logBotChatStep(
                            step = "restCheck",
                            elapsedMs = elapsedMillisSince(restStart),
                            result = "unsupported_skipped",
                            fields = "profile=${target.profileKey} sessionId=$serverSessionId detail=${formatBotChatErrorSummary(e)}",
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (!loggedFailure) {
                            logBotChatStep(
                                step = "restCheck",
                                elapsedMs = elapsedMillisSince(restStart),
                                result = "error",
                                fields = "profile=${target.profileKey} sessionId=$serverSessionId",
                                error = e,
                            )
                        }
                        throw e
                    }
                }
                val gatewayCheck = async {
                    val resumeStart = System.nanoTime()
                    var loggedFailure = false
                    val gateway = sessions.gateway(
                        id = serverSessionId,
                        profile = target.profileName,
                        requestScopeOverride = conversationId.toString(),
                        deferInitialHistory = true,
                    )
                    try {
                        gateway.ensureConnected()
                        val resumedId = gateway.currentStoredSessionId
                        if (resumedId != serverSessionId) {
                            val err = IOException(
                                "Hermes resumed a different stored session (expected=$serverSessionId, actual=$resumedId)",
                            )
                            loggedFailure = true
                            logBotChatStep(
                                step = "resume",
                                elapsedMs = elapsedMillisSince(resumeStart),
                                result = "mismatch",
                                fields = "profile=${target.profileKey} sessionId=$serverSessionId actual=$resumedId",
                                error = err,
                            )
                            throw err
                        }
                        logBotChatStep(
                            step = "resume",
                            elapsedMs = elapsedMillisSince(resumeStart),
                            result = "ok",
                            fields = "profile=${target.profileKey} sessionId=$serverSessionId",
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (!loggedFailure) {
                            logBotChatStep(
                                step = "resume",
                                elapsedMs = elapsedMillisSince(resumeStart),
                                result = "error",
                                fields = "profile=${target.profileKey} sessionId=$serverSessionId",
                                error = e,
                            )
                        }
                        throw e
                    } finally {
                        gateway.close()
                    }
                }
                restCheck.await()
                gatewayCheck.await()
            }
        }
    }

    private fun rememberBotChatConversationId(conversationId: Uuid) {
        val idText = conversationId.toString()
        synchronized(botChatIdsLock) {
            val current = botChatIds.value
            if (idText in current) return
            val updated = current + idText
            botChatPrefs.edit().putStringSet(BOT_CHAT_IDS, updated).apply()
            botChatIds.value = updated
        }
    }

    private fun forgetBotChatConversationId(conversationId: Uuid) {
        val idText = conversationId.toString()
        synchronized(botChatIdsLock) {
            val current = botChatIds.value
            if (idText !in current) return
            val updated = current - idText
            botChatPrefs.edit().putStringSet(BOT_CHAT_IDS, updated).apply()
            botChatIds.value = updated
        }
    }

    private fun botChatProfileCacheKey(providerId: Uuid, profileName: String?): String =
        "$providerId|${hermesProfileKey(profileName)}"

    private fun isSessionInvalidatedError(error: Throwable): Boolean {
        val invalidCodes = setOf<Long>(404L, 4404L, 410L, 4410L, -32004L, 4007L)
        var current: Throwable? = error
        while (current != null) {
            if (current is HermesRpcException) {
                val code = current.code
                if (code != null && code in invalidCodes) return true
                if (current.reason == "not_found" || current.reason == "session_not_found") return true
            }
            val text = current.message?.lowercase().orEmpty()
            if ("session_not_found" in text ||
                "session not found" in text ||
                "no such session" in text ||
                "unknown session" in text ||
                "invalid session" in text ||
                "missing session" in text ||
                "会话不存在" in text ||
                "会话已失效" in text ||
                "resumed a different stored session" in text ||
                "disappeared before opening" in text ||
                ("session" in text && (
                    "not found" in text ||
                        "does not exist" in text ||
                        "expired" in text ||
                        "deleted" in text ||
                        "gone" in text
                    ))
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    fun dismissHermesSyncError() {
        hermesSessionHub.clearSyncError()
    }

    fun saveScrollPosition(index: Int, offset: Int) {
        savedStateHandle["scrollIndex"] = index
        savedStateHandle["scrollOffset"] = offset
    }

    fun selectFolder(folderId: Uuid?) {
        // 用户在抽屉主动切换项目后解除调试期默认项目覆盖，避免后续手选被旧覆盖拉回
        hermesSessionHub.clearTargetProjectOverride()
        _selectedFolderId.value = folderId
    }

    fun createFolder(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            val assistantId = assistantIdFlow.first()
            val folder = folderRepo.getOrCreateFolder(assistantId, trimmed)
            hermesSessionHub.clearTargetProjectOverride()
            _selectedFolderId.value = folder.id
        }
    }

    fun renameFolder(folderId: Uuid, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            folderRepo.renameFolder(folderId, trimmed)
        }
    }

    /**
     * 删除文件夹。若文件夹内有正在生成回复的会话，拒绝删除并返回 false（UI 层据此提示用户）。
     */
    fun deleteFolder(folderId: Uuid): Boolean {
        if (chatService.hasGeneratingConversationInFolder(folderId)) {
            return false
        }
        viewModelScope.launch {
            // 经 ChatService 删除：会同步清空活跃 session 内存态的 folderId，避免整对象保存写回已删文件夹
            chatService.deleteFolder(folderId)
            if (_selectedFolderId.value == folderId) {
                hermesSessionHub.clearTargetProjectOverride()
                _selectedFolderId.value = null
            }
        }
        return true
    }

    fun moveConversationToFolder(conversationId: Uuid, folderId: Uuid?) {
        viewModelScope.launch {
            // 经 ChatService 移动：活跃会话会先同步内存态，避免后续整对象保存覆盖 folder_id
            chatService.moveConversationToFolder(conversationId, folderId)
        }
    }

    fun expandInlineSearch() {
        val current = _inlineSearchState.value
        if (!current.expanded) {
            _inlineSearchState.value = current.copy(expanded = true)
        }
    }

    fun collapseInlineSearch() {
        inlineSearchJob?.cancel()
        inlineSearchJob = null
        _inlineSearchState.value = InlineSearchState()
    }

    fun onInlineSearchQueryChange(query: String) {
        val current = _inlineSearchState.value
        val trimmed = query.trim()
        val previousTrimmed = current.query.trim()
        if (trimmed.isEmpty()) {
            inlineSearchJob?.cancel()
            inlineSearchJob = null
            _inlineSearchState.value = current.copy(
                query = query,
                results = emptyList(),
                loading = false,
                failed = false,
            )
            return
        }
        if (trimmed == previousTrimmed && query == current.query) return
        val queryChanged = trimmed != previousTrimmed
        _inlineSearchState.value = current.copy(
            query = query,
            results = if (queryChanged) emptyList() else current.results,
            loading = queryChanged || current.loading,
            failed = false,
        )
        if (!queryChanged) return
        inlineSearchJob?.cancel()
        inlineSearchJob = viewModelScope.launch {
            delay(INLINE_SEARCH_DEBOUNCE_MS)
            executeInlineSearch(trimmed)
        }
    }

    fun searchInlineImmediately() {
        val trimmed = _inlineSearchState.value.query.trim()
        if (trimmed.isEmpty()) return
        inlineSearchJob?.cancel()
        _inlineSearchState.value = _inlineSearchState.value.copy(
            loading = true,
            failed = false,
        )
        inlineSearchJob = viewModelScope.launch {
            executeInlineSearch(trimmed)
        }
    }

    fun openInlineSearchResult(
        item: InlineSearchResultItem,
        onOpen: (conversationId: Uuid, nodeId: Uuid?) -> Unit,
    ) {
        val conversationId = item.conversationId
        val nodeId = item.nodeId
        val messageId = item.messageId
        if (nodeId == null || messageId == null || !hermesSessionHub.isHermesBound(conversationId)) {
            onOpen(conversationId, nodeId)
            return
        }
        inlineSearchOpenJob?.cancel()
        inlineSearchOpenJob = viewModelScope.launch {
            val prepared = try {
                hermesSessionHub.prepareSearchJump(conversationId, messageId) {
                    chatService.getConversation(conversationId)?.currentMessages.orEmpty()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not prepare Hermes inline search jump", e)
                false
            }
            onOpen(conversationId, if (prepared) nodeId else null)
        }
    }

    private suspend fun executeInlineSearch(trimmed: String) {
        try {
            val settings = settingsStore.settingsFlow.value.takeUnless { it.init }
                ?: settingsStore.awaitLoaded()
            val assistantId = settings.getCurrentAssistant().id

            // 复用原搜索页的 FTS 检索仓储方法（SearchVM.performSearch -> ConversationRepository.searchMessages）
            val messageMatches = conversationRepo.searchMessages(
                keyword = trimmed,
                sort = MessageSearchSort.RELEVANCE,
                assistantId = assistantId,
            )
            // 补充复用现有标题检索方法，覆盖仅有会话标题命中但消息尚未建索引的会话
            val titleMatches = try {
                withContext(Dispatchers.IO) {
                    conversationRepo.searchConversationsOfAssistantPage(
                        assistantId = assistantId,
                        titleKeyword = trimmed,
                        offset = 0,
                        limit = INLINE_SEARCH_MAX_RESULTS,
                    ).items
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Inline title search failed", e)
                emptyList()
            }

            val seenConversationIds = HashSet<String>(messageMatches.size + titleMatches.size)
            val merged = buildList(INLINE_SEARCH_MAX_RESULTS) {
                for (match in messageMatches) {
                    if (size >= INLINE_SEARCH_MAX_RESULTS) break
                    val conversationId = runCatching { Uuid.parse(match.conversationId) }.getOrNull() ?: continue
                    val nodeId = runCatching { Uuid.parse(match.nodeId) }.getOrNull()
                    val messageId = runCatching { Uuid.parse(match.messageId) }.getOrNull()
                    seenConversationIds.add(match.conversationId)
                    add(
                        InlineSearchResultItem(
                            key = "${match.conversationId}:${match.messageId}",
                            conversationId = conversationId,
                            nodeId = nodeId,
                            messageId = messageId,
                            title = match.title,
                            snippet = match.snippet,
                        ),
                    )
                }
                for (conversation in titleMatches) {
                    if (size >= INLINE_SEARCH_MAX_RESULTS) break
                    val idText = conversation.id.toString()
                    if (!seenConversationIds.add(idText)) continue
                    add(
                        InlineSearchResultItem(
                            key = "title:$idText",
                            conversationId = conversation.id,
                            nodeId = null,
                            messageId = null,
                            title = conversation.title,
                            snippet = "",
                        ),
                    )
                }
            }

            val latest = _inlineSearchState.value
            if (latest.expanded && latest.query.trim() == trimmed) {
                _inlineSearchState.value = latest.copy(
                    results = merged,
                    loading = false,
                    failed = false,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Inline search failed", e)
            val latest = _inlineSearchState.value
            if (latest.expanded && latest.query.trim() == trimmed) {
                _inlineSearchState.value = latest.copy(
                    results = emptyList(),
                    loading = false,
                    failed = true,
                )
            }
        }
    }

}

private fun elapsedMillisSince(startNanos: Long): Long =
    ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)

private fun logBotChatStep(
    step: String,
    elapsedMs: Long,
    result: String,
    fields: String = "",
    error: Throwable? = null,
) {
    val suffix = if (fields.isNotEmpty()) " $fields" else ""
    val msg = "step=$step elapsedMs=$elapsedMs result=$result$suffix"
    if (error != null) {
        Log.w(BOT_CHAT_LOG_TAG, "$msg error=${formatBotChatErrorSummary(error)}", error)
    } else {
        Log.i(BOT_CHAT_LOG_TAG, msg)
    }
}

internal fun formatBotChatErrorSummary(
    error: Throwable,
    maxLength: Int = BOT_CHAT_ERROR_SUMMARY_MAX_LENGTH,
): String {
    val simpleName = error::class.java.simpleName.ifBlank { "Error" }
    val rawMessage = error.message
        ?.replace(Regex("\\s+"), " ")
        ?.trim()
        .orEmpty()
    val detail = when (error) {
        is HermesRpcException -> buildString {
            error.code?.let { append("[code=").append(it).append("] ") }
            val baseMsg = rawMessage.ifEmpty { error.reason.orEmpty() }
            append(baseMsg)
            val reason = error.reason?.trim().orEmpty()
            if (reason.isNotEmpty() && !baseMsg.contains(reason, ignoreCase = true)) {
                if (isNotEmpty() && !endsWith(" ")) append(" ")
                append("(reason=").append(reason).append(")")
            }
            val field = (error.data?.get("field") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
            val fields = (error.data?.get("fields") as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
                ?.takeIf { it.isNotEmpty() }
                ?.joinToString(",")
            val extraDetail = (error.data?.get("detail") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
            val extras = buildList {
                if (!field.isNullOrEmpty()) add("field=$field")
                if (!fields.isNullOrEmpty()) add("fields=$fields")
                if (!extraDetail.isNullOrEmpty() && !baseMsg.contains(extraDetail, ignoreCase = true)) {
                    add("detail=$extraDetail")
                }
            }
            if (extras.isNotEmpty()) {
                if (isNotEmpty() && !endsWith(" ")) append(" ")
                append("(").append(extras.joinToString(", ")).append(")")
            }
        }.trim()

        is HermesServerException -> buildString {
            val status = error.statusCode
            if (status != null && !rawMessage.contains("HTTP $status", ignoreCase = true)) {
                append("[HTTP ").append(status).append("] ")
            }
            append(rawMessage.ifEmpty { status?.let { "HTTP $it" }.orEmpty() })
        }.trim()

        else -> rawMessage.ifEmpty {
            error.cause?.let { cause ->
                val causeName = cause::class.java.simpleName.ifBlank { "Error" }
                val causeMsg = cause.message?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                if (causeMsg.isNotEmpty()) "$causeName: $causeMsg" else causeName
            }.orEmpty()
        }
    }
    val full = if (detail.isNotEmpty()) "$simpleName: $detail" else simpleName
    return if (maxLength > 1 && full.length > maxLength) {
        full.take(maxLength - 1) + "…"
    } else {
        full.take(maxLength.coerceAtLeast(0))
    }
}

// The SDK's public list and create helpers are for the ordinary session directory.
private class BotChatRpc(
    context: Application,
    private val provider: ProviderSetting.Hermes,
    private val client: OkHttpClient,
) : AutoCloseable {
    private val credentials = HermesCredentialStore.forContext(context)
    private val baseUrl = provider.baseUrl.trimEnd('/')
    private lateinit var token: String
    private lateinit var socket: WebSocket
    private val ready = CompletableDeferred<Unit>()
    private var nextId = 0L
    @Volatile private var pending: Pair<Long, CompletableDeferred<JsonObject>>? = null

    suspend fun find(profile: String?, createdId: String? = null): HermesSessionSummary? {
        val result = call("session.list", buildJsonObject {
            put("title", BOT_CHAT_TITLE)
            put("include_hidden", true)
            profile?.let { put("profile", it) }
        })
        val rows = result["sessions"] as? JsonArray ?: throw IOException("Missing Hermes session list")
        return rows.mapNotNull { entry ->
            val row = entry as? JsonObject ?: throw IOException("Invalid Hermes session row")
            val title = row.text("title")
            val source = row.text("source")
            val rootTitle = row.text("root_title")
            if (title != BOT_CHAT_TITLE && rootTitle != BOT_CHAT_TITLE && source != BOT_CHAT_SOURCE) {
                return@mapNotNull null
            }
            val parsed = parseHermesSessionSummary(row) ?: throw IOException("Missing Hermes Bot Chat ID")
            val resolvedId = row.text("resolved_id")?.takeIf(String::isNotBlank) ?: parsed.id
            if (resolvedId.isBlank()) throw IOException("Missing Hermes Bot Chat ID")
            if (createdId != null && createdId != parsed.id && createdId != resolvedId) return@mapNotNull null
            parsed.copy(
                id = resolvedId,
                title = if (rootTitle == BOT_CHAT_TITLE) BOT_CHAT_TITLE else parsed.title,
            )
        }.maxWithOrNull(
            compareBy<HermesSessionSummary> { it.source == BOT_CHAT_SOURCE && it.title == BOT_CHAT_TITLE }
                .thenBy { it.effectiveUpdatedAt },
        )
    }

    suspend fun create(profile: String?): HermesSessionSummary {
        // Canonical session.create only admits client surfaces (gui/cli/tui/acp/tool/oneshot)
        // and persists hidden Bot Chat directly when given title + hidden + follow_profile_config.
        val result = call("session.create", buildJsonObject {
            put("title", BOT_CHAT_TITLE)
            put("source", "gui")
            put("hidden", true)
            put("follow_profile_config", true)
            profile?.let { put("profile", it) }
        })
        val createdId = result.text("stored_session_id") ?: result.text("session_key")
            ?: result.text("session_id") ?: throw IOException("Missing created Bot Chat ID")
        find(profile, createdId)?.let { return it }
        // Legacy sidecars keep session.create lazy until session.title materializes the stored row.
        val runtimeId = result.text("session_id")?.takeIf { it.isNotBlank() }
        if (runtimeId != null) {
            try {
                call("session.title", buildJsonObject {
                    put("session_id", runtimeId)
                    put("title", BOT_CHAT_TITLE)
                    profile?.let { put("profile", it) }
                })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Legacy-only fallback; ignore if server does not expose session.title.
            }
            find(profile, createdId)?.let { return it }
        }
        throw IOException("Hermes did not persist Bot Chat (createdId=$createdId)")
    }

    private suspend fun call(method: String, params: JsonObject): JsonObject {
        if (!::socket.isInitialized) connect()
        val id = ++nextId
        val reply = CompletableDeferred<JsonObject>()
        pending = id to reply
        try {
            val sent = socket.send(buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }.toString())
            if (!sent) throw IOException("Could not send Hermes RPC: $method")
            val frame = withTimeoutOrNull(30_000) { reply.await() }
                ?: throw IOException("Hermes RPC timed out: $method")
            val error = frame["error"] as? JsonObject
            if (error != null) {
                throw HermesRpcException(
                    (error["code"] as? JsonPrimitive)?.longOrNull,
                    error.text("message") ?: "Hermes RPC failed",
                    error["data"] as? JsonObject,
                )
            }
            return frame["result"] as? JsonObject ?: throw IOException("Missing Hermes RPC result")
        } finally {
            pending = null
        }
    }

    private suspend fun connect() {
        token = HermesAuthClient.resolveSessionToken(credentials, provider, client).orEmpty()
        val ticket = post("/api/auth/ws-ticket", buildJsonObject {}).text("ticket")
            ?: throw IOException("Missing Hermes WebSocket ticket")
        val request = Request.Builder()
            .url("$baseUrl/api/ws")
            .header("Sec-WebSocket-Protocol", "hermes-gateway-v1, hermes-gateway-ticket.$ticket")
            .build()
        val socketClient = client.newBuilder().apply {
            // The WebSocket subprotocol carries the short-lived auth ticket.
            interceptors().removeAll { it is HttpLoggingInterceptor }
            networkInterceptors().removeAll { it is RequestLoggingInterceptor }
        }.build()
        socket = socketClient.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val frame = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
                if (frame.text("method") == "event" &&
                    (frame["params"] as? JsonObject)?.text("type") == "gateway.ready"
                ) {
                    ready.complete(Unit)
                }
                val id = (frame["id"] as? JsonPrimitive)?.longOrNull
                pending?.takeIf { it.first == id }?.second?.complete(frame)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                val reasonSuffix = reason.trim().takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
                fail(IOException("Hermes WebSocket closed: code=$code$reasonSuffix"))
                webSocket.close(1000, null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val failure = if (response != null) {
                    val detail = t.message?.trim()?.takeIf { it.isNotEmpty() } ?: t::class.java.simpleName
                    HermesServerException(
                        statusCode = response.code,
                        message = "Hermes WebSocket handshake failed (HTTP ${response.code}): $detail",
                        cause = t,
                    )
                } else {
                    t
                }
                fail(failure)
            }

            private fun fail(error: Throwable) {
                ready.completeExceptionally(error)
                pending?.second?.completeExceptionally(error)
            }
        })
        withTimeoutOrNull(30_000) { ready.await() } ?: throw IOException("Hermes WebSocket timed out")
    }

    private suspend fun post(path: String, body: JsonObject): JsonObject {
        suspend fun send(): Response {
            val request = Request.Builder()
                .url(baseUrl + path)
                .header("Authorization", "Bearer $token")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val call = client.newCall(request)
            call.timeout().timeout(30, TimeUnit.SECONDS)
            return call.await()
        }
        var response = send()
        if (response.code == 401) {
            response.close()
            token = HermesAuthClient.resolveSessionToken(credentials, provider, client, token)
                ?: throw HermesServerException(401, "Hermes $path returned HTTP 401: credentials were refused")
            response = send()
        }
        return response.use {
            withContext(Dispatchers.IO) {
                val rawBody = it.body.string()
                if (!it.isSuccessful) {
                    val detail = runCatching {
                        val err = Json.parseToJsonElement(rawBody) as? JsonObject
                        err?.text("detail") ?: err?.text("message") ?: err?.text("error")
                    }.getOrNull()?.trim()?.takeIf { msg -> msg.isNotEmpty() }
                    val message = if (detail != null) {
                        "Hermes $path returned HTTP ${it.code}: $detail"
                    } else {
                        "Hermes $path returned HTTP ${it.code}"
                    }
                    throw HermesServerException(it.code, message)
                }
                Json.parseToJsonElement(rawBody) as? JsonObject ?: throw IOException("Invalid Hermes response")
            }
        }
    }

    override fun close() {
        if (::socket.isInitialized) socket.close(1000, null)
    }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
