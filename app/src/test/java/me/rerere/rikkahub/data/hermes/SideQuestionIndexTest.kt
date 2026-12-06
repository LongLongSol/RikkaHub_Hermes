package me.rerere.rikkahub.data.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class MemorySideQuestionStorage : SideQuestionStorage {
    val map = mutableMapOf<String, String>()
    override fun getAll(): Map<String, String> = map.toMap()
    override fun put(key: String, value: String) {
        map[key] = value
    }

    override fun remove(key: String) {
        map.remove(key)
    }
}

class SideQuestionIndexTest {
    private fun index() = SideQuestionIndex(MemorySideQuestionStorage())

    private fun entry(
        serverId: String,
        conversationId: String,
        parent: String = "parent-1",
        ordinal: Int,
        title: String = "侧问 #$ordinal",
        snippet: String = "",
    ) = HermesSideQuestion(
        serverSessionId = serverId,
        conversationId = conversationId,
        parentConversationId = parent,
        ordinal = ordinal,
        title = title,
        createdAtMillis = 1_000L * ordinal,
        contentSnippet = snippet,
    )

    @Test
    fun `序号按主对话递增，删除中间的不会撞号`() {
        val index = index()
        assertEquals(1, index.nextOrdinal("parent-1"))
        assertEquals("侧问 #1", index.defaultTitle("parent-1"))

        index.add(entry("s1", "c1", ordinal = 1))
        index.add(entry("s2", "c2", ordinal = 2))
        assertEquals("侧问 #3", index.defaultTitle("parent-1"))

        // 删掉 #1 之后，新开的那条仍应是 #3，不复用旧号
        index.remove("s1")
        assertEquals(3, index.nextOrdinal("parent-1"))
        assertEquals(listOf(2), index.of("parent-1").map { it.ordinal })
    }

    @Test
    fun `不同主对话的序号互不影响`() {
        val index = index()
        index.add(entry("s1", "c1", parent = "parent-1", ordinal = 1))
        index.add(entry("s2", "c2", parent = "parent-2", ordinal = 1))
        assertEquals(2, index.nextOrdinal("parent-1"))
        assertEquals(2, index.nextOrdinal("parent-2"))
        assertEquals(1, index.of("parent-1").size)
        assertEquals(1, index.of("parent-2").size)
    }

    @Test
    fun `侧问会话 ID 被左屏过滤集合收录`() {
        val index = index()
        index.add(entry("s1", "c1", ordinal = 1))
        index.add(entry("s2", "c2", ordinal = 2))
        assertEquals(setOf("c1", "c2"), index.conversationIds())
        assertTrue("c1" in index.conversationIds())
    }

    @Test
    fun `重命名保留归属与序号`() {
        val index = index()
        index.add(entry("s1", "c1", ordinal = 1))
        val renamed = index.rename("s1", "  关于构建脚本  ")
        assertEquals("关于构建脚本", renamed?.title)
        assertEquals(1, renamed?.ordinal)
        assertEquals("parent-1", renamed?.parentConversationId)
        // 空白标题被忽略，不会把标题清空
        assertEquals("关于构建脚本", index.rename("s1", "   ")?.title)
        // 不存在的条目返回 null
        assertNull(index.rename("missing", "x"))
    }

    @Test
    fun `搜索命中标题序号与内容摘要`() {
        val index = index()
        index.add(entry("s1", "c1", ordinal = 1, title = "构建脚本", snippet = "gradle 配置里 daemon 参数"))
        val item = index.of("parent-1").single()

        assertTrue(item.matches("构建"))
        assertTrue(item.matches("#1"))
        assertTrue(item.matches("daemon"))
        assertFalse(item.matches("完全无关"))
        // 空查询视为全部命中
        assertTrue(item.matches("  "))
    }

    @Test
    fun `内容摘要同步后可被搜索且不改变其他字段`() {
        val index = index()
        index.add(entry("s1", "c1", ordinal = 1, title = "构建脚本"))
        val updated = index.updateSnippet("s1", "侧问里聊了 kotlin 协程")
        assertEquals("侧问里聊了 kotlin 协程", updated?.contentSnippet)
        assertEquals(1, updated?.ordinal)
        assertTrue(index.of("parent-1").single().matches("协程"))
        // 未知会话是空操作
        assertNull(index.updateSnippet("nope", "x"))
    }

    @Test
    fun `左屏列表过滤 侧问不进所有对话 提升后才进`() {
        val index = index()
        index.add(entry("s1", "c1", ordinal = 1))
        index.add(entry("s2", "c2", ordinal = 2))

        val excluded = SideQuestionListFilter.excludedConversationIds(index.all.value)
        assertEquals(setOf("c1", "c2"), excluded)
        // 侧问会话被滤掉；普通主对话照常显示
        assertFalse(SideQuestionListFilter.isVisibleInConversationList("c1", excluded))
        assertFalse(SideQuestionListFilter.isVisibleInConversationList("c2", excluded))
        assertTrue(SideQuestionListFilter.isVisibleInConversationList("parent-1", excluded))

        // 提升为主问 = 从索引摘掉 → 下一次发射的过滤集合里没它了，左屏立刻可见
        index.remove("s2")
        val afterPromote = SideQuestionListFilter.excludedConversationIds(index.all.value)
        assertEquals(setOf("c1"), afterPromote)
        assertTrue(SideQuestionListFilter.isVisibleInConversationList("c2", afterPromote))
        assertFalse(SideQuestionListFilter.isVisibleInConversationList("c1", afterPromote))
    }

    @Test
    fun `侧问会话本身不再有侧问列表 也认得出自己是侧问`() {
        val index = index()
        index.add(entry("s1", "c1", ordinal = 1))
        // 归属隔离：主对话 parent-1 有 1 条，另一个主对话 parent-2 为空
        assertEquals(1, index.of("parent-1").size)
        assertTrue(index.of("parent-2").isEmpty())
        // 套娃禁止：c1 自己就是侧问，另一个普通会话不是
        assertTrue(index.isSideQuestion("c1"))
        assertFalse(index.isSideQuestion("parent-1"))
        assertFalse(index.isSideQuestion("c-unknown"))
        // 侧问作为「主对话」时没有任何下挂侧问
        assertTrue(index.of("c1").isEmpty())
    }

    @Test
    fun `序号按主对话隔离 搜索只在本主对话内命中`() {
        val index = index()
        index.add(entry("s1", "c1", parent = "parent-1", ordinal = 1, title = "构建脚本"))
        index.add(entry("s2", "c2", parent = "parent-2", ordinal = 1, title = "构建脚本"))
        // A/B 两个主对话各看各的列表
        assertEquals(listOf("s1"), index.of("parent-1").map { it.serverSessionId })
        assertEquals(listOf("s2"), index.of("parent-2").map { it.serverSessionId })
        assertEquals("侧问 #2", index.defaultTitle("parent-1"))
    }
}
