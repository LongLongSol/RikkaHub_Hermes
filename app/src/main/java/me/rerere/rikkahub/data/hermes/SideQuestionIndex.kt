package me.rerere.rikkahub.data.hermes

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

/**
 * 一条侧问：服务端上的独立分支会话，在本机登记它属于哪个主对话、序号是多少。
 *
 * 侧问会话本身是服务端普通会话（`session.mutate operation=branch` 产生），因此拥有完整的多轮历史；
 * 这里只保存「归属 + 序号 + 标题」这些服务端没有的地方性信息，用来：
 * 1. 让右屏「侧问」分区列出当前主对话下的所有侧问（标题 + 序号 + 时间）；
 * 2. 让左屏「所有对话」把它们过滤掉（[SideQuestionIndex.conversationIds]）；
 * 3. 提供搜索用的文本（标题 + 已知内容摘要）。
 */
@Serializable
data class HermesSideQuestion(
    /** 侧问自己的服务端会话 ID。 */
    val serverSessionId: String,
    /** 对应的本机 [me.rerere.rikkahub.data.model.Conversation.id] 字符串。 */
    val conversationId: String,
    /** 所属主对话的本机 Conversation.id 字符串。 */
    val parentConversationId: String,
    /** 该主对话下的序号：1 显示为 `#1`。 */
    val ordinal: Int,
    /** 当前标题（可重命名，默认 `侧问 #N`）。 */
    val title: String,
    val createdAtMillis: Long,
    /** 最近一次同步到的内容摘要（服务端 preview），用于搜索内容。 */
    val contentSnippet: String = "",
) {
    val label: String get() = "#$ordinal"

    /** 搜索匹配：标题、序号、内容摘要任一命中。 */
    fun matches(query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return title.contains(q, ignoreCase = true) ||
            label.contains(q, ignoreCase = true) ||
            contentSnippet.contains(q, ignoreCase = true)
    }
}

interface SideQuestionStorage {
    fun getAll(): Map<String, String>
    fun put(key: String, value: String)
    fun remove(key: String)
}

private class SharedPrefsSideQuestionStorage(
    private val prefs: SharedPreferences,
) : SideQuestionStorage {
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
 * 左屏「所有对话」的可见性规则（纯函数，便于单测）。
 *
 * 侧问在服务端就是普通会话，左屏的分页流会把它一起捞出来；只有从 [SideQuestionIndex] 里
 * 摘掉（= 提升为主问）之后才允许进左屏。
 */
internal object SideQuestionListFilter {
    fun excludedConversationIds(entries: Collection<HermesSideQuestion>): Set<String> =
        entries.mapTo(HashSet()) { it.conversationId }

    fun isVisibleInConversationList(conversationId: String, excluded: Set<String>): Boolean =
        conversationId.isNotEmpty() && conversationId !in excluded
}

/**
 * 侧问索引：本机权威的「哪个会话是哪个主对话的侧问」。
 *
 * 为什么需要它：侧问在服务端就是一个普通会话，左屏会话列表（Room 分页）会把它当成普通对话一起显示。
 * 有了这份索引，左屏能按 [conversationIds] 过滤，右屏能列出归属关系，且重命名不会破坏归属
 * （序号与归属都在本地，标题只是展示）。
 */
class SideQuestionIndex internal constructor(
    private val storage: SideQuestionStorage,
) {
    constructor(context: Context) : this(
        SharedPrefsSideQuestionStorage(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        ),
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val byServerSessionId = ConcurrentHashMap<String, HermesSideQuestion>()

    private val _all = MutableStateFlow<List<HermesSideQuestion>>(emptyList())

    /** 全部侧问（按创建时间正序），供右屏与搜索使用。 */
    val all: StateFlow<List<HermesSideQuestion>> = _all.asStateFlow()

    init {
        for ((key, raw) in storage.getAll()) {
            if (!key.startsWith(KEY_PREFIX)) continue
            val entry = runCatching { json.decodeFromString<HermesSideQuestion>(raw) }.getOrNull() ?: continue
            byServerSessionId[entry.serverSessionId] = entry
        }
        publish()
    }

    /** 左屏要排除的会话 ID 集合。 */
    fun conversationIds(): Set<String> = SideQuestionListFilter.excludedConversationIds(byServerSessionId.values)

    /** 该会话是不是某个主对话的侧问（用于禁止侧问套侧问、隐藏「新建侧问」入口）。 */
    fun isSideQuestion(conversationId: String): Boolean =
        byServerSessionId.values.any { it.conversationId == conversationId }

    fun of(parentConversationId: String): List<HermesSideQuestion> =
        byServerSessionId.values
            .filter { it.parentConversationId == parentConversationId }
            .sortedBy { it.ordinal }

    fun byServerId(serverSessionId: String): HermesSideQuestion? =
        byServerSessionId[serverSessionId]

    fun byConversationId(conversationId: String): HermesSideQuestion? =
        byServerSessionId.values.firstOrNull { it.conversationId == conversationId }

    /** 该主对话下下一个序号：现有最大序号 + 1（删掉中间某条也不会撞号）。 */
    fun nextOrdinal(parentConversationId: String): Int =
        (of(parentConversationId).maxOfOrNull { it.ordinal } ?: 0) + 1

    fun defaultTitle(parentConversationId: String): String = "侧问 #${nextOrdinal(parentConversationId)}"

    fun add(entry: HermesSideQuestion): HermesSideQuestion = synchronized(lock) {
        byServerSessionId[entry.serverSessionId] = entry
        persist(entry)
        publish()
        entry
    }

    fun rename(serverSessionId: String, title: String): HermesSideQuestion? = synchronized(lock) {
        val existing = byServerSessionId[serverSessionId] ?: return@synchronized null
        val clean = title.trim()
        if (clean.isEmpty()) return@synchronized existing
        val updated = existing.copy(title = clean)
        byServerSessionId[serverSessionId] = updated
        persist(updated)
        publish()
        updated
    }

    /** 同步到的内容摘要（服务端 preview），用于「按内容搜索」。 */
    fun updateSnippet(serverSessionId: String, snippet: String): HermesSideQuestion? = synchronized(lock) {
        val existing = byServerSessionId[serverSessionId] ?: return@synchronized null
        val clean = snippet.trim()
        if (clean == existing.contentSnippet) return@synchronized existing
        val updated = existing.copy(contentSnippet = clean)
        byServerSessionId[serverSessionId] = updated
        persist(updated)
        publish()
        updated
    }

    /**
     * 当 `HermesSessionRegistry` 中的 `serverSessionId` 更新后，把陈旧的侧问索引条目修正到新 ID。
     * 若新 ID 已被另一条不同 `conversationId` 的侧问占用，拒绝覆盖并返回 null。
     */
    fun rebindServerSessionId(
        conversationId: String,
        newServerSessionId: String,
    ): HermesSideQuestion? = synchronized(lock) {
        val cleanNewId = newServerSessionId.trim()
        if (cleanNewId.isEmpty()) return@synchronized null
        val existing = byServerSessionId.values.firstOrNull { it.conversationId == conversationId }
            ?: return@synchronized null
        if (existing.serverSessionId == cleanNewId) return@synchronized existing
        val conflict = byServerSessionId[cleanNewId]
        if (conflict != null && conflict.conversationId != conversationId) {
            return@synchronized null
        }
        byServerSessionId.remove(existing.serverSessionId)
        storage.remove("$KEY_PREFIX${existing.serverSessionId}")
        val updated = existing.copy(serverSessionId = cleanNewId)
        byServerSessionId[cleanNewId] = updated
        persist(updated)
        publish()
        updated
    }

    fun remove(serverSessionId: String) = synchronized(lock) {
        byServerSessionId.remove(serverSessionId)
        storage.remove("$KEY_PREFIX$serverSessionId")
        publish()
    }

    fun removeByConversationId(conversationId: String): Boolean = synchronized(lock) {
        val matchedKeys = byServerSessionId.values
            .filter { it.conversationId == conversationId }
            .map { it.serverSessionId }
        if (matchedKeys.isEmpty()) return@synchronized false
        for (serverId in matchedKeys) {
            byServerSessionId.remove(serverId)
            storage.remove("$KEY_PREFIX$serverId")
        }
        publish()
        true
    }

    private fun publish() {
        _all.value = byServerSessionId.values.sortedBy { it.createdAtMillis }
    }

    private fun persist(entry: HermesSideQuestion) {
        storage.put("$KEY_PREFIX${entry.serverSessionId}", json.encodeToString(entry))
    }

    companion object {
        private const val PREFS_NAME = "hermes_side_questions_v1"
        private const val KEY_PREFIX = "side:"
    }
}
