package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.hermes.HermesSideQuestion

internal const val MaxSideQuestionTabs = 8

internal enum class RightBrowserPresentation {
    CLOSED,
    PANEL,
    FULLSCREEN,
}

internal enum class RightBrowserDestination(
    val title: String,
    val subtitle: String,
    val keywords: List<String>,
) {
    START(
        title = "起始页",
        subtitle = "新标签页",
        keywords = listOf("start", "home", "新标签", "起始"),
    ),
    BROWSER(
        title = "浏览器",
        subtitle = "网页浏览",
        keywords = listOf("browser", "浏览器", "网页"),
    ),
    CHANGES(
        title = "变更",
        subtitle = "文件 Diff 记录",
        keywords = listOf("changes", "diff", "变更", "改动", "修改", "patch"),
    ),
    FILES(
        title = "文件交付",
        subtitle = "交付文件清单",
        keywords = listOf("files", "deliverables", "文件", "交付"),
    ),
    BTW(
        title = "侧问",
        subtitle = "支线临时提问",
        keywords = listOf("btw", "side", "侧问", "提问"),
    ),
    SIDE_QUESTION(
        title = "侧问",
        subtitle = "侧问会话",
        keywords = emptyList(),
    ),
    ;

    companion object {
        // 兼容旧测试引用；枚举项已替换为 BROWSER
        val HISTORY: RightBrowserDestination get() = BROWSER
    }
}

internal val RightBrowserStartEntries: List<RightBrowserDestination> = listOf(
    RightBrowserDestination.BROWSER,
    RightBrowserDestination.CHANGES,
    RightBrowserDestination.FILES,
    RightBrowserDestination.BTW,
)

internal fun filterStartPageEntries(query: String): List<RightBrowserDestination> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return RightBrowserStartEntries
    return RightBrowserStartEntries.filter { entry ->
        entry.title.contains(trimmed, ignoreCase = true) ||
            entry.subtitle.contains(trimmed, ignoreCase = true) ||
            entry.keywords.any { it.contains(trimmed, ignoreCase = true) }
    }
}

internal data class RightBrowserTab(
    val id: String,
    val destination: RightBrowserDestination,
    val sideQuestion: HermesSideQuestion? = null,
)

internal fun RightBrowserTab.resolveSideQuestion(
    sideQuestionsByServerId: Map<String, HermesSideQuestion>,
    sideQuestionsByConversationId: Map<String, HermesSideQuestion> = emptyMap(),
): HermesSideQuestion? {
    val snapshot = sideQuestion ?: return null
    return sideQuestionsByServerId[snapshot.serverSessionId]
        ?: sideQuestionsByConversationId[snapshot.conversationId]
        ?: snapshot
}

internal fun RightBrowserTab.resolveTabLabel(
    sideQuestionsByServerId: Map<String, HermesSideQuestion>,
    destinationLabel: String = destination.title,
    sideQuestionsByConversationId: Map<String, HermesSideQuestion> = emptyMap(),
): String {
    val latest = resolveSideQuestion(
        sideQuestionsByServerId = sideQuestionsByServerId,
        sideQuestionsByConversationId = sideQuestionsByConversationId,
    ) ?: return destinationLabel
    return latest.title.trim().ifEmpty { latest.label }
}

internal data class RightBrowserBackResult(
    val state: RightBrowserState,
    val shouldExitRightScreen: Boolean,
)

internal data class RightBrowserState(
    val tabs: List<RightBrowserTab> = listOf(
        RightBrowserTab(id = "tab-1", destination = RightBrowserDestination.START),
    ),
    val activeTabId: String = "tab-1",
    val nextTabNumber: Int = 2,
    val tabHistory: List<String> = emptyList(),
    val deletingSideQuestionId: String? = null,
) {
    val activeTab: RightBrowserTab
        get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.first()

    val canOpenSideQuestionTab: Boolean
        get() = tabs.count { it.destination == RightBrowserDestination.SIDE_QUESTION } < MaxSideQuestionTabs

    fun openSideQuestion(entry: HermesSideQuestion): RightBrowserState? {
        val existing = tabs.firstOrNull { tab ->
            val sq = tab.sideQuestion ?: return@firstOrNull false
            (sq.serverSessionId.isNotEmpty() && sq.serverSessionId == entry.serverSessionId) ||
                sq.conversationId == entry.conversationId
        }
        if (existing != null) return selectTab(existing.id)
        if (!canOpenSideQuestionTab) return null
        return appendTab(RightBrowserDestination.SIDE_QUESTION, entry)
    }

    fun closeSideQuestionTab(conversationId: String): RightBrowserState {
        val tab = tabs.firstOrNull { tab ->
            val sq = tab.sideQuestion ?: return@firstOrNull false
            sq.conversationId == conversationId || sq.serverSessionId == conversationId
        } ?: return this
        return closeTab(tab.id)
    }

    fun openNewTab(destination: RightBrowserDestination = RightBrowserDestination.START): RightBrowserState =
        appendTab(destination)

    private fun appendTab(
        destination: RightBrowserDestination,
        sideQuestion: HermesSideQuestion? = null,
    ): RightBrowserState {
        val newTab = RightBrowserTab(
            id = "tab-$nextTabNumber",
            destination = destination,
            sideQuestion = sideQuestion,
        )
        return copy(
            tabs = tabs + newTab,
            activeTabId = newTab.id,
            nextTabNumber = nextTabNumber + 1,
            tabHistory = (tabHistory + activeTab.id).takeLast(20),
        )
    }

    fun selectTab(tabId: String): RightBrowserState {
        if (tabId == activeTabId || tabs.none { it.id == tabId }) return this
        return copy(
            activeTabId = tabId,
            tabHistory = (tabHistory + activeTab.id).takeLast(20),
        )
    }

    fun closeTab(tabId: String): RightBrowserState {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0) return this
        val remaining = tabs.filterNot { it.id == tabId }
        val prunedHistory = tabHistory.filter { id -> remaining.any { it.id == id } }
        if (remaining.isEmpty()) {
            val fresh = RightBrowserTab(
                id = "tab-$nextTabNumber",
                destination = RightBrowserDestination.START,
            )
            return copy(
                tabs = listOf(fresh),
                activeTabId = fresh.id,
                nextTabNumber = nextTabNumber + 1,
                tabHistory = emptyList(),
            )
        }
        val nextActiveId = if (tabId == activeTabId) {
            prunedHistory.lastOrNull()
                ?: remaining[(index - 1).coerceAtLeast(0)].id
        } else {
            activeTabId
        }
        return copy(
            tabs = remaining,
            activeTabId = nextActiveId,
            tabHistory = prunedHistory.dropLastWhile { it == nextActiveId },
        )
    }

    fun closeActiveOrExit(): RightBrowserBackResult {
        if (tabs.size <= 1 && activeTab.destination == RightBrowserDestination.START) {
            return RightBrowserBackResult(state = this, shouldExitRightScreen = true)
        }
        return RightBrowserBackResult(
            state = closeTab(activeTab.id),
            shouldExitRightScreen = false,
        )
    }

    fun navigateBack(): RightBrowserBackResult {
        if (activeTab.destination == RightBrowserDestination.START) {
            return RightBrowserBackResult(state = this, shouldExitRightScreen = true)
        }
        val previousId = tabHistory.lastOrNull { id ->
            id != activeTab.id && tabs.any { it.id == id }
        }
        if (previousId != null) {
            return RightBrowserBackResult(
                state = copy(
                    activeTabId = previousId,
                    tabHistory = tabHistory.dropLast(1),
                ),
                shouldExitRightScreen = false,
            )
        }
        val existingStart = tabs.firstOrNull { it.destination == RightBrowserDestination.START }
        if (existingStart != null) {
            return RightBrowserBackResult(
                state = copy(activeTabId = existingStart.id),
                shouldExitRightScreen = false,
            )
        }
        return RightBrowserBackResult(
            state = openNewTab(RightBrowserDestination.START),
            shouldExitRightScreen = false,
        )
    }
}
