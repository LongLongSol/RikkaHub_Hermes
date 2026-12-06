package me.rerere.rikkahub.ui.pages.search

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.db.fts.MessageSearchResult
import me.rerere.rikkahub.data.db.fts.MessageSearchSort
import me.rerere.rikkahub.data.hermes.HermesSessionHub
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.hooks.readStringPreference
import me.rerere.rikkahub.ui.hooks.writeStringPreference
import kotlin.uuid.Uuid

private const val SORT_ORDER_PREF_KEY = "search_page_sort_order"
private const val SEARCH_DEBOUNCE_MS = 300L

enum class MessageSearchScope {
    CURRENT_ASSISTANT,
    ALL_ASSISTANTS,
}

private data class SearchRequest(
    val query: String,
    val sort: MessageSearchSort,
    val scope: MessageSearchScope,
    val assistantId: Uuid?,
    val debounce: Boolean,
)

class SearchVM(
    private val context: Application,
    private val conversationRepo: ConversationRepository,
    private val settingsStore: SettingsStore,
    private val hermesHub: HermesSessionHub,
    private val chatService: ChatService,
) : ViewModel() {
    private val searchRequests = Channel<SearchRequest>(Channel.CONFLATED)
    private var currentAssistantId: Uuid? = null

    var searchQuery by mutableStateOf("")
        private set
    var searchScope by mutableStateOf(MessageSearchScope.CURRENT_ASSISTANT)
        private set
    var sortOrder by mutableStateOf(
        runCatching {
            MessageSearchSort.valueOf(
                context.readStringPreference(SORT_ORDER_PREF_KEY, MessageSearchSort.RELEVANCE.name)!!
            )
        }.getOrDefault(MessageSearchSort.RELEVANCE)
    )
        private set
    var results by mutableStateOf<List<MessageSearchResult>>(emptyList())
        private set
    var isLoading by mutableStateOf(false)
        private set
    var isRebuilding by mutableStateOf(false)
        private set
    var rebuildProgress by mutableStateOf(0 to 0)
        private set
    private var backfillJob: Job? = null
    var backfillProgress by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    var backfillFailures by mutableStateOf<Int?>(null)
        private set
    var isOpeningResult by mutableStateOf(false)
        private set
    var openFailed by mutableStateOf(false)
        private set
    var searchFailed by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            searchRequests.receiveAsFlow().collectLatest { request -> performSearch(request) }
        }
        viewModelScope.launch {
            settingsStore.settingsFlow
                .map { it.getCurrentAssistant().id }
                .distinctUntilChanged()
                .collect { assistantId ->
                    currentAssistantId = assistantId
                    if (searchScope == MessageSearchScope.CURRENT_ASSISTANT) {
                        search()
                    }
                }
        }
    }

    fun onQueryChange(query: String) {
        val changed = query.trim() != searchQuery.trim()
        searchQuery = query
        if (changed) requestSearch(debounce = true)
    }

    fun onScopeChange(scope: MessageSearchScope) {
        if (searchScope == scope) return
        searchScope = scope
        search()
    }

    fun onSortChange(sort: MessageSearchSort) {
        if (sortOrder == sort) return
        sortOrder = sort
        context.writeStringPreference(SORT_ORDER_PREF_KEY, sort.name)
        search()
    }

    fun search() {
        requestSearch()
    }

    private fun requestSearch(debounce: Boolean = false) {
        val assistantId = when (searchScope) {
            MessageSearchScope.CURRENT_ASSISTANT -> currentAssistantId
            MessageSearchScope.ALL_ASSISTANTS -> null
        }
        searchRequests.trySend(
            SearchRequest(
                query = searchQuery.trim(),
                sort = sortOrder,
                scope = searchScope,
                assistantId = assistantId,
                debounce = debounce,
            )
        )
    }

    fun rebuildIndex() {
        if (isRebuilding || backfillProgress != null) return
        viewModelScope.launch {
            isRebuilding = true
            rebuildProgress = 0 to 0
            try {
                conversationRepo.rebuildAllIndexes { current, total ->
                    rebuildProgress = current to total
                }
            } finally {
                isRebuilding = false
                search()
            }
        }
    }

    fun backfillHermesIndex() {
        if (isRebuilding || backfillJob?.isActive == true) return
        val assistantId = if (searchScope == MessageSearchScope.CURRENT_ASSISTANT) {
            currentAssistantId ?: return
        } else {
            null
        }
        backfillProgress = 0 to 0
        backfillFailures = null
        backfillJob = viewModelScope.launch {
            try {
                backfillFailures = hermesHub.backfillSearchIndex(assistantId) { current, total ->
                    backfillProgress = current to total
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SearchVM", "Hermes backfill failed", e)
                backfillFailures = 1
            } finally {
                backfillProgress = null
                search()
            }
        }
    }

    fun cancelBackfill() {
        backfillJob?.cancel()
    }

    fun openResult(result: MessageSearchResult, onOpen: (Uuid, Uuid) -> Unit) {
        if (isOpeningResult) return
        openFailed = false
        val conversationId = Uuid.parse(result.conversationId)
        val nodeId = Uuid.parse(result.nodeId)
        if (!hermesHub.isHermesBound(conversationId)) {
            onOpen(conversationId, nodeId)
            return
        }
        isOpeningResult = true
        viewModelScope.launch {
            try {
                val prepared = hermesHub.prepareSearchJump(conversationId, Uuid.parse(result.messageId)) {
                    chatService.getConversation(conversationId)?.currentMessages.orEmpty()
                }
                if (prepared) {
                    onOpen(conversationId, nodeId)
                } else {
                    openFailed = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SearchVM", "Could not open Hermes search result", e)
                openFailed = true
            } finally {
                isOpeningResult = false
            }
        }
    }

    private suspend fun performSearch(request: SearchRequest) {
        results = emptyList()
        searchFailed = false
        openFailed = false
        if (request.query.isBlank() ||
            (request.scope == MessageSearchScope.CURRENT_ASSISTANT && request.assistantId == null)
        ) {
            return
        }
        isLoading = true
        try {
            if (request.debounce) delay(SEARCH_DEBOUNCE_MS)
            results = conversationRepo.searchMessages(request.query, request.sort, request.assistantId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SearchVM", "Local message search failed", e)
            searchFailed = true
        } finally {
            isLoading = false
        }
    }
}
