package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.hermes.HermesSideQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RightBrowserStateTest {

    @Test
    fun `side questions open independently and closing one leaves the other selected`() {
        val initial = RightBrowserState().openNewTab(RightBrowserDestination.BTW)
        val first = sideQuestion(1)
        val second = sideQuestion(2)
        val firstOpened = checkNotNull(initial.openSideQuestion(first))
        val firstTab = firstOpened.activeTab
        val bothOpened = checkNotNull(firstOpened.openSideQuestion(second))
        val secondTab = bothOpened.activeTab

        assertEquals(RightBrowserDestination.SIDE_QUESTION, firstTab.destination)
        assertEquals(first, firstTab.sideQuestion)
        assertEquals(second, secondTab.sideQuestion)
        assertEquals(initial.tabs + firstTab + secondTab, bothOpened.tabs)
        assertEquals(firstTab, checkNotNull(bothOpened.openSideQuestion(first)).activeTab)

        val afterClose = bothOpened.closeTab(firstTab.id)
        assertEquals(initial.tabs + secondTab, afterClose.tabs)
        assertEquals(secondTab, afterClose.activeTab)
    }

    @Test
    fun `side question limit preserves tabs and still allows selecting existing questions`() {
        val full = (1..MaxSideQuestionTabs).fold(RightBrowserState()) { state, ordinal ->
            checkNotNull(state.openSideQuestion(sideQuestion(ordinal)))
        }
        val firstTab = full.tabs[1]
        assertFalse(full.canOpenSideQuestionTab)
        assertNull(full.openSideQuestion(sideQuestion(MaxSideQuestionTabs + 1)))
        assertEquals(RightBrowserDestination.FILES, full.openNewTab(RightBrowserDestination.FILES).activeTab.destination)
        val selected = checkNotNull(full.openSideQuestion(sideQuestion(1)))
        assertEquals(full.tabs, selected.tabs)
        assertEquals(firstTab, selected.activeTab)
        assertTrue(full.closeTab(firstTab.id).canOpenSideQuestionTab)
    }

    @Test
    fun `initial state has single start page tab`() {
        val state = RightBrowserState()
        assertEquals(1, state.tabs.size)
        assertEquals(RightBrowserDestination.START, state.activeTab.destination)
    }

    @Test
    fun `opening section from start page creates and activates new tab`() {
        val initial = RightBrowserState()
        val opened = initial.openNewTab(RightBrowserDestination.CHANGES)

        assertEquals(2, opened.tabs.size)
        assertEquals(RightBrowserDestination.START, opened.tabs[0].destination)
        assertEquals(RightBrowserDestination.CHANGES, opened.tabs[1].destination)
        assertEquals(RightBrowserDestination.CHANGES, opened.activeTab.destination)
    }

    @Test
    fun `closing active tab returns to previous tab`() {
        val opened = RightBrowserState()
            .openNewTab(RightBrowserDestination.CHANGES)
            .openNewTab(RightBrowserDestination.FILES)

        val afterClose = opened.closeTab(opened.activeTab.id)
        assertEquals(2, afterClose.tabs.size)
        assertEquals(RightBrowserDestination.CHANGES, afterClose.activeTab.destination)
    }

    @Test
    fun `closing non-active tab preserves active tab`() {
        val opened = RightBrowserState()
            .openNewTab(RightBrowserDestination.CHANGES)
        val startTabId = opened.tabs.first().id

        val afterClose = opened.closeTab(startTabId)
        assertEquals(1, afterClose.tabs.size)
        assertEquals(RightBrowserDestination.CHANGES, afterClose.activeTab.destination)
    }

    @Test
    fun `closing last tab resets to fresh start page tab`() {
        val initial = RightBrowserState()
        val afterClose = initial.closeTab(initial.activeTab.id)

        assertEquals(1, afterClose.tabs.size)
        assertEquals(RightBrowserDestination.START, afterClose.activeTab.destination)
        assertTrue(afterClose.activeTab.id != initial.activeTab.id)
    }

    @Test
    fun `navigate back returns to previous tab then exits from start page`() {
        val opened = RightBrowserState()
            .openNewTab(RightBrowserDestination.CHANGES)

        val firstBack = opened.navigateBack()
        assertFalse(firstBack.shouldExitRightScreen)
        assertEquals(RightBrowserDestination.START, firstBack.state.activeTab.destination)

        val secondBack = firstBack.state.navigateBack()
        assertTrue(secondBack.shouldExitRightScreen)
    }

    @Test
    fun `closeActiveOrExit closes section tab and exits when only start tab remains`() {
        val opened = RightBrowserState()
            .openNewTab(RightBrowserDestination.BTW)

        val firstClose = opened.closeActiveOrExit()
        assertFalse(firstClose.shouldExitRightScreen)
        assertEquals(1, firstClose.state.tabs.size)
        assertEquals(RightBrowserDestination.START, firstClose.state.activeTab.destination)

        val secondClose = firstClose.state.closeActiveOrExit()
        assertTrue(secondClose.shouldExitRightScreen)
    }

    @Test
    fun `selectTab switches active tab and supports navigating back`() {
        val state = RightBrowserState()
            .openNewTab(RightBrowserDestination.CHANGES)
            .openNewTab(RightBrowserDestination.HISTORY)
        val changesId = state.tabs[1].id

        val switched = state.selectTab(changesId)
        assertEquals(RightBrowserDestination.CHANGES, switched.activeTab.destination)

        val back = switched.navigateBack()
        assertFalse(back.shouldExitRightScreen)
        assertEquals(RightBrowserDestination.HISTORY, back.state.activeTab.destination)
    }

    @Test
    fun `filterStartPageEntries lists all four sections by default and filters by keyword`() {
        assertEquals(
            listOf(
                RightBrowserDestination.HISTORY,
                RightBrowserDestination.CHANGES,
                RightBrowserDestination.FILES,
                RightBrowserDestination.BTW,
            ),
            filterStartPageEntries(""),
        )
        assertEquals(listOf(RightBrowserDestination.CHANGES), filterStartPageEntries("diff"))
        assertEquals(listOf(RightBrowserDestination.CHANGES), filterStartPageEntries("变更"))
        assertEquals(listOf(RightBrowserDestination.BTW), filterStartPageEntries("btw"))
        assertEquals(listOf(RightBrowserDestination.FILES), filterStartPageEntries("交付"))
        assertTrue(filterStartPageEntries("不存在的分区").isEmpty())
    }

    private fun sideQuestion(ordinal: Int) = HermesSideQuestion(
        serverSessionId = "hermes-$ordinal",
        conversationId = "child-$ordinal",
        parentConversationId = "parent",
        ordinal = ordinal,
        title = "侧问 #$ordinal",
        createdAtMillis = ordinal.toLong(),
    )
}
