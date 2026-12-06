package me.rerere.rikkahub.ui.pages.chat

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.filter
import androidx.paging.insertSeparators
import androidx.paging.map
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
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.datastore.ConversationSortOrder
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.hermes.HermesSessionHub
import me.rerere.rikkahub.data.hermes.SideQuestionListFilter
import me.rerere.rikkahub.data.hermes.resolveHermesTarget
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Folder
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.utils.toLocalString
import java.time.LocalDate
import java.time.ZoneId
import kotlin.uuid.Uuid

class ChatDrawerVM(
    private val context: Application,
    private val settingsStore: SettingsStore,
    private val conversationRepo: ConversationRepository,
    private val folderRepo: FolderRepository,
    private val chatService: ChatService,
    private val memoryConsolidationScheduler: MemoryConsolidationScheduler,
    private val hermesSessionHub: HermesSessionHub,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val assistantIdFlow = settingsStore.settingsFlow
        .map { it.assistantId }
        .distinctUntilChanged()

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
    )

    val conversations: Flow<PagingData<ConversationListItem>> =
        combine(
            assistantIdFlow,
            _selectedFolderId,
            sortOrderFlow,
            sideQuestionConversationIds,
        ) { assistantId, folderId, sortOrder, sideQuestionIds ->
            ConversationListQuery(assistantId, folderId, sortOrder, sideQuestionIds)
        }
            .flatMapLatest { (assistantId, folderId, sortOrder, sideQuestionIds) ->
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
                            )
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

    internal suspend fun findLatestHermesBotChat(assistantId: Uuid): HermesBotChat {
        val settings = settingsStore.awaitLoaded()
        val assistant = settings.getAssistantById(assistantId) ?: return HermesBotChat.Unavailable
        val target = settings.resolveHermesTarget(assistant) ?: return HermesBotChat.Unavailable
        if (!hermesSessionHub.hasCredentials(target.provider)) return HermesBotChat.Unavailable

        hermesSessionHub.syncSessionsForAssistant(assistantId)
        if (hermesSessionHub.syncError.value != null) return HermesBotChat.Unavailable
        val sideQuestionIds = sideQuestionConversationIds.first()
        val latest = conversationRepo.getConversationsOfAssistant(assistantId).first()
            .asSequence()
            .filter { SideQuestionListFilter.isVisibleInConversationList(it.id.toString(), sideQuestionIds) }
            .filter { hermesSessionHub.isHermesBound(it.id) }
            .filter { conversation ->
                val conversationTarget = settings.resolveHermesTarget(conversation)
                conversationTarget != null && conversationTarget.provider.id == target.provider.id &&
                    conversationTarget.profileKey == target.profileKey
            }
            .maxByOrNull { it.updateAt } ?: return HermesBotChat.Empty

        return HermesBotChat.Found(latest.id)
    }

    internal suspend fun selectHermesBot(assistantId: Uuid): Boolean {
        val settings = settingsStore.awaitLoaded()
        val assistant = settings.getAssistantById(assistantId) ?: return false
        val target = settings.resolveHermesTarget(assistant) ?: return false
        if (!hermesSessionHub.hasCredentials(target.provider)) return false
        if (settings.assistantId != assistantId) settingsStore.selectAssistant(assistantId)
        return true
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

internal sealed interface HermesBotChat {
    data class Found(val id: Uuid) : HermesBotChat
    data object Empty : HermesBotChat
    data object Unavailable : HermesBotChat
}
