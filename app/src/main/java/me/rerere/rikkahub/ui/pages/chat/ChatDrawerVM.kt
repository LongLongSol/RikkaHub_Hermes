package me.rerere.rikkahub.ui.pages.chat

import android.app.Application
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.filter
import androidx.paging.insertSeparators
import androidx.paging.map
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.ai.provider.providers.hermes.HermesRestUnsupportedException
import me.rerere.ai.provider.providers.hermes.HermesRpcException
import me.rerere.ai.provider.providers.hermes.HermesSessionSummary
import me.rerere.ai.provider.providers.hermes.HermesSessions
import me.rerere.ai.provider.providers.hermes.parseHermesSessionSummary
import me.rerere.common.http.await
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.ai.RequestLoggingInterceptor
import me.rerere.rikkahub.data.datastore.ConversationSortOrder
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.hermes.HermesSessionHub
import me.rerere.rikkahub.data.hermes.SideQuestionListFilter
import me.rerere.rikkahub.data.hermes.hermesConversationId
import me.rerere.rikkahub.data.hermes.toNativeConversationStub
import me.rerere.rikkahub.data.hermes.resolveHermesTarget
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Folder
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.utils.toLocalString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.logging.HttpLoggingInterceptor
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

private const val BOT_CHAT_TITLE = "Bot Chat"
private const val BOT_CHAT_SOURCE = "bot-chat"
private const val BOT_CHAT_IDS = "conversation_ids"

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
    private val botChatPrefs = context.getSharedPreferences("hermes_bot_chat", Context.MODE_PRIVATE)
    private val botChatIds = MutableStateFlow(botChatPrefs.getStringSet(BOT_CHAT_IDS, emptySet()).orEmpty().toSet())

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

    // 侧问会话 ID 集合：随索引实时变化（新建/提升/删除都立即生效），左屏据此过滤。
    private val sideQuestionConversationIds: Flow<Set<String>> =
        hermesSessionHub.sideQuestions.all
            .map { entries -> SideQuestionListFilter.excludedConversationIds(entries) }
            .distinctUntilChanged()

    private data class ConversationListQuery(
        val assistantId: Uuid,
        val folderId: Uuid?,
        val sortOrder: ConversationSortOrder,
        val sideQuestionIds: Set<String>,
        val botIds: Set<String>,
    )

    val conversations: Flow<PagingData<ConversationListItem>> =
        combine(
            assistantIdFlow,
            _selectedFolderId,
            sortOrderFlow,
            sideQuestionConversationIds,
            botChatIds,
        ) { assistantId, folderId, sortOrder, sideQuestionIds, botIds ->
            ConversationListQuery(assistantId, folderId, sortOrder, sideQuestionIds, botIds)
        }
            .flatMapLatest { (assistantId, folderId, sortOrder, sideQuestionIds, botIds) ->
                val paging = if (folderId == null) {
                    conversationRepo.getUnfiledConversationsOfAssistantPaging(assistantId, sortOrder)
                } else {
                    conversationRepo.getConversationsOfFolderPaging(folderId, sortOrder)
                }
                paging.map { pagingData ->
                    pagingData
                        // 侧问是主对话的分支，只在右屏「侧问」分区里出现，不污染左屏会话列表。
                        .filter { conversation ->
                            SideQuestionListFilter.isVisibleInConversationList(
                                conversation.id.toString(),
                                sideQuestionIds,
                            ) && conversation.id.toString() !in botIds &&
                                !(conversation.title == BOT_CHAT_TITLE && hermesSessionHub.isHermesBound(conversation.id))
                        }
                        .map { ConversationListItem.Item(it) }
                        .insertSeparators<ConversationListItem.Item, ConversationListItem> { before, after ->
                            when {
                                after == null -> null
                                after.conversation.isPinned -> {
                                    if (before == null) ConversationListItem.PinnedHeader else null
                                }

                                else -> {
                                    // 日期分组跟随排序依据：按创建时间排序时以创建日期分组
                                    val afterDate = after.conversation.sortDate(sortOrder)
                                    val sameGroup = before != null &&
                                        !before.conversation.isPinned &&
                                        before.conversation.sortDate(sortOrder) == afterDate
                                    if (sameGroup) {
                                        null
                                    } else {
                                        ConversationListItem.DateHeader(
                                            date = afterDate,
                                            label = getDateLabel(afterDate),
                                            sortOrder = sortOrder,
                                        )
                                    }
                                }
                            }
                        }
                }
            }
            .cachedIn(viewModelScope)

    val hermesSyncing: StateFlow<Boolean> = hermesSessionHub.syncing
    val hermesSyncError: StateFlow<String?> = hermesSessionHub.syncError

    val isCurrentAssistantHermes: StateFlow<Boolean> = settingsStore.settingsFlow
        .map { settings -> settings.resolveHermesTarget(settings.getCurrentAssistant()) != null }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val scrollIndex: Int get() = savedStateHandle["scrollIndex"] ?: 0
    val scrollOffset: Int get() = savedStateHandle["scrollOffset"] ?: 0

    init {
        viewModelScope.launch {
            hermesSessionHub.syncProfilesAndSessions()
        }
        // 助手切换时同步目标项目（默认回落未归类；若有显式目标项目覆盖如 testproject 则自动落到该项目）并拉取 Hermes 会话
        viewModelScope.launch {
            assistantIdFlow.collect { assistantId ->
                _selectedFolderId.value = hermesSessionHub.resolveTargetProjectFolder(assistantId)?.id
                hermesSessionHub.syncSessionsForAssistant(assistantId)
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

    fun refreshHermes(includeProfiles: Boolean = false) {
        viewModelScope.launch {
            if (includeProfiles) {
                hermesSessionHub.syncProfilesAndSessions()
            } else {
                val assistantId = assistantIdFlow.first()
                hermesSessionHub.syncSessionsForAssistant(assistantId)
            }
        }
    }

    internal suspend fun openHermesBotChat(assistantId: Uuid?): Uuid = botChatMutex.withLock {
        val settings = settingsStore.awaitLoaded()
        val assistant = assistantId?.let { settings.getAssistantById(it) }
            ?: throw IOException("Missing Hermes Bot Chat assistant")
        val target = settings.resolveHermesTarget(assistant)
            ?: throw IOException("Missing Hermes Bot Chat provider")
        if (!hermesSessionHub.hasCredentials(target.provider)) throw IOException("Missing Hermes credentials")

        val botChat = BotChatRpc(context, target.provider, httpClient).use { rpc ->
            rpc.find(target.profileName) ?: rpc.create(target.profileName)
        }
        val registry = hermesSessionHub.registry
        val conversationId = registry.findConversationId(target.provider.id, target.profileKey, botChat.id)
            ?: hermesConversationId(target.provider.id, target.profileKey, botChat.id)

        // Check the exact stored session before the chat route can replace the current conversation.
        HermesSessions(context, target.provider, httpClient).use { sessions ->
            val restHistory = try {
                val page = sessions.fetchMessagesPage(botChat.id, profile = target.profileName, limit = 1)
                if (page.notFound) throw IOException("Hermes Bot Chat disappeared before opening")
                true
            } catch (_: HermesRestUnsupportedException) {
                false
            }
            val gateway = sessions.gateway(
                id = botChat.id,
                profile = target.profileName,
                requestScopeOverride = conversationId.toString(),
                deferInitialHistory = restHistory,
            )
            try {
                gateway.ensureConnected()
                if (gateway.currentStoredSessionId != botChat.id) {
                    throw IOException("Hermes resumed a different stored session")
                }
            } finally {
                gateway.close()
            }
        }

        // Exact-title lookups also return hidden sessions. Don't mark a new binding as synced from the ordinary list.
        registry.bind(conversationId, target.provider.id, target.profileKey, botChat.id)
        val ids = botChatIds.value + conversationId.toString()
        botChatPrefs.edit().putStringSet(BOT_CHAT_IDS, ids).apply()
        botChatIds.value = ids
        conversationRepo.upsertRemoteSummary(
            botChat.copy(title = BOT_CHAT_TITLE).toNativeConversationStub(
                conversationId = conversationId,
                assistantId = assistant.id,
                modelId = target.model.id,
            ),
        )
        conversationId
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

    private fun Conversation.sortDate(sortOrder: ConversationSortOrder): LocalDate {
        val instant = when (sortOrder) {
            ConversationSortOrder.UPDATE_TIME -> updateAt
            ConversationSortOrder.CREATE_TIME -> createAt
        }
        return instant.atZone(ZoneId.systemDefault()).toLocalDate()
    }

    private fun getDateLabel(date: LocalDate): String {
        val today = LocalDate.now()
        val yesterday = today.minusDays(1)
        return when (date) {
            today -> context.getString(R.string.chat_page_today)
            yesterday -> context.getString(R.string.chat_page_yesterday)
            else -> date.toLocalString(date.year != today.year)
        }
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
        val fields = buildJsonObject {
            put("title", BOT_CHAT_TITLE)
            put("source", BOT_CHAT_SOURCE)
        }
        val result = try {
            call("session.create", buildJsonObject {
                fields.forEach { (key, value) -> put(key, value) }
                profile?.let { put("profile", it) }
            })
        } catch (e: HermesRpcException) {
            // The authority's RPC only accepts client surfaces as sources. Its peer API
            // takes the same title/source and performs the persistent LOCAL creation.
            val invalidFields = e.data?.get("fields") as? JsonArray
            val rejectedSource = e.data?.text("field") == "source" || invalidFields == JsonArray(listOf(JsonPrimitive("source")))
            if (profile != null || e.reason != "invalid_params" || !rejectedSource) throw e
            val result = post("/api/sessions", fields)
            val row = result["session"] as? JsonObject ?: throw IOException("Missing created Bot Chat")
            val created = parseHermesSessionSummary(row) ?: throw IOException("Missing created Bot Chat ID")
            if (created.title != BOT_CHAT_TITLE || !created.id.startsWith("local-")) {
                throw IOException("The Hermes peer API did not create a LOCAL Bot Chat")
            }
            return created
        }
        // The legacy RPC may return a runtime draft without storing a session.
        val createdId = result.text("stored_session_id") ?: result.text("session_key")
            ?: result.text("session_id") ?: throw IOException("Missing created Bot Chat ID")
        return find(profile, createdId) ?: throw IOException("Hermes did not persist Bot Chat")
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
                fail(IOException("Hermes WebSocket closed: $code"))
                webSocket.close(1000, null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail(t)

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
                ?: throw IOException("Hermes credentials were refused")
            response = send()
        }
        return response.use {
            withContext(Dispatchers.IO) {
                if (!it.isSuccessful) throw IOException("Hermes $path returned HTTP ${it.code}")
                Json.parseToJsonElement(it.body.string()) as? JsonObject ?: throw IOException("Invalid Hermes response")
            }
        }
    }

    override fun close() {
        if (::socket.isInitialized) socket.close(1000, null)
    }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
