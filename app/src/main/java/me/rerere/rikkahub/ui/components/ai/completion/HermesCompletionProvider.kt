package me.rerere.rikkahub.ui.components.ai.completion

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextRange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ComputerTerminal01
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.Zap
import me.rerere.rikkahub.ui.hooks.ChatInputState
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal const val HERMES_PATH_CACHE_TTL_MS = 45_000L
internal const val HERMES_HINTS_CACHE_TTL_MS = 60_000L
private const val MAX_PATH_CACHE_ENTRIES = 256
private const val PATH_TRUNCATION_THRESHOLD = 40

internal data class HermesCompletionToken(
    val prefix: String,
    val start: Int,
    val end: Int,
) {
    val isSlash get() = prefix.startsWith('/')
}

internal fun ChatCompletionContext.hermesToken(): HermesCompletionToken? {
    if (hasSelection || cursor !in 1..text.length) return null
    val wordStart = text.indexOfLastBefore(cursor) { it.isWhitespace() } + 1
    if (wordStart == cursor) return null
    val mention = (wordStart until cursor).firstOrNull { index ->
        text[index] == '@' && (index == wordStart || text[index - 1] in "([{<\"'")
    }
    val start = when {
        text[wordStart] == '/' -> wordStart
        mention != null -> mention
        else -> return null
    }
    val end = (cursor until text.length).firstOrNull { text[it].isWhitespace() } ?: text.length
    return HermesCompletionToken(text.substring(start, cursor), start, end)
}

internal fun ChatInputState.hermesCompletionToken(): HermesCompletionToken? =
    ChatCompletionContext(textContent.text.toString(), textContent.selection).hermesToken()

private inline fun String.indexOfLastBefore(end: Int, predicate: (Char) -> Boolean): Int =
    (end - 1 downTo 0).firstOrNull { predicate(this[it]) } ?: -1

internal data class HermesCompletionItem(
    val title: String,
    val insertText: String,
    val icon: ImageVector,
    val detail: String? = null,
    val group: String? = null,
    val skill: Boolean = false,
    val continuesReference: Boolean = false,
    val showDetail: Boolean = false,
)

internal data class HermesCompletionList(
    val replacement: TextRange,
    val items: List<HermesCompletionItem>,
)

internal data class CachedCompletionLookup(
    val list: HermesCompletionList?,
    val needsRemote: Boolean,
    val debounce: Boolean,
)

/**
 * 进程级 `/` 与 `@` 补全缓存：
 * - 命令目录（`commands.catalog`）：按 `providerId|baseUrl|profileKey|skillsLabel` 常驻进程内存，
 *   不随关闭面板清除，仅在连接重连（[invalidateForTarget]）或凭据版本变化时失效；
 * - `@` 顶层提示：按 `providerId|baseUrl|profileKey` 缓存 60 秒；
 * - `@` 路径目录列表：按 `providerId|baseUrl|profileKey|sessionScope|kind|parentDir` 缓存 45 秒。
 */
internal object HermesCompletionCache {
    internal data class Catalog(
        val items: List<HermesCompletionItem>,
        val canonicalNames: Map<String, String>,
    )

    internal data class TimedLookup<T>(
        val value: T,
        val fresh: Boolean,
        val maybeTruncated: Boolean = false,
    )

    private data class CachedCatalog(
        val catalog: Catalog,
        val credentialVersion: Long,
    )

    private data class CachedHints(
        val items: List<HermesCompletionItem>,
        val fetchedAtMs: Long,
        val credentialVersion: Long,
    )

    private data class CachedPaths(
        val items: List<HermesCompletionItem>,
        val fetchedAtMs: Long,
        val credentialVersion: Long,
        val maybeTruncated: Boolean,
    )

    private val catalogs = ConcurrentHashMap<String, CachedCatalog>()
    private val referenceHints = ConcurrentHashMap<String, CachedHints>()
    private val pathListings = ConcurrentHashMap<String, CachedPaths>()

    fun getCatalog(key: String): Catalog? {
        val entry = catalogs[key] ?: return null
        return if (entry.credentialVersion == HermesCredentialStore.version.value) {
            entry.catalog
        } else {
            catalogs.remove(key, entry)
            null
        }
    }

    fun putCatalog(key: String, catalog: Catalog) {
        catalogs[key] = CachedCatalog(
            catalog = catalog,
            credentialVersion = HermesCredentialStore.version.value,
        )
    }

    fun lookupHints(
        targetKey: String,
        nowMs: Long = System.currentTimeMillis(),
    ): TimedLookup<List<HermesCompletionItem>>? {
        val entry = referenceHints[targetKey] ?: return null
        if (entry.credentialVersion != HermesCredentialStore.version.value) {
            referenceHints.remove(targetKey, entry)
            return null
        }
        val fresh = (nowMs - entry.fetchedAtMs) in 0 until HERMES_HINTS_CACHE_TTL_MS
        return TimedLookup(value = entry.items, fresh = fresh)
    }

    fun putHints(
        targetKey: String,
        items: List<HermesCompletionItem>,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        referenceHints[targetKey] = CachedHints(
            items = items,
            fetchedAtMs = nowMs,
            credentialVersion = HermesCredentialStore.version.value,
        )
    }

    fun lookupPaths(
        pathKey: String,
        nowMs: Long = System.currentTimeMillis(),
    ): TimedLookup<List<HermesCompletionItem>>? {
        val entry = pathListings[pathKey] ?: return null
        if (entry.credentialVersion != HermesCredentialStore.version.value) {
            pathListings.remove(pathKey, entry)
            return null
        }
        val fresh = (nowMs - entry.fetchedAtMs) in 0 until HERMES_PATH_CACHE_TTL_MS
        return TimedLookup(
            value = entry.items,
            fresh = fresh,
            maybeTruncated = entry.maybeTruncated,
        )
    }

    fun putPaths(
        pathKey: String,
        items: List<HermesCompletionItem>,
        maybeTruncated: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (pathListings.size >= MAX_PATH_CACHE_ENTRIES && !pathListings.containsKey(pathKey)) {
            pruneOldestPaths()
        }
        pathListings[pathKey] = CachedPaths(
            items = items,
            fetchedAtMs = nowMs,
            credentialVersion = HermesCredentialStore.version.value,
            maybeTruncated = maybeTruncated,
        )
    }

    fun invalidateForTarget(targetKey: String) {
        val prefix = "$targetKey|"
        catalogs.keys.removeAll { it.startsWith(prefix) || it == targetKey }
        referenceHints.remove(targetKey)
        pathListings.keys.removeAll { it.startsWith(prefix) }
    }

    fun clearAll() {
        catalogs.clear()
        referenceHints.clear()
        pathListings.clear()
    }

    private fun pruneOldestPaths() {
        val toRemove = pathListings.entries
            .sortedBy { it.value.fetchedAtMs }
            .take((pathListings.size - MAX_PATH_CACHE_ENTRIES + 32).coerceAtLeast(1))
            .map { it.key }
        toRemove.forEach { pathListings.remove(it) }
    }
}

internal class HermesCompletionProvider(
    private val rpc: suspend (String, JsonObject) -> JsonObject,
    private val referenceHints: suspend () -> JsonObject,
    private val skillsLabel: String,
    private val cacheKey: String = "default",
    private val sessionScopeKey: () -> String = { "draft" },
) {
    private val catalogMutex = Mutex()
    private val catalogKey: String get() = "$cacheKey|$skillsLabel"

    fun invalidateTargetCache() {
        HermesCompletionCache.invalidateForTarget(cacheKey)
    }

    suspend fun prewarmCatalogIfNeeded() {
        if (HermesCompletionCache.getCatalog(catalogKey) != null) return
        try {
            getOrLoadCatalog()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 静默预热失败不影响输入，待用户触发 `/` 时再尝试
        }
    }

    fun initialReferences(token: HermesCompletionToken): HermesCompletionList? =
        cachedResult(token).list

    /**
     * 同步查询本地缓存并执行本地过滤：
     * - 面板打开瞬间立即可得结果，无需等待任何网络往返；
     * - 仅在冷缺失、缓存过期、需要服务端参数补全或目录可能截断时标记 `needsRemote = true`。
     */
    fun cachedResult(token: HermesCompletionToken): CachedCompletionLookup {
        if (token.isSlash) return cachedSlash(token)
        return cachedReference(token)
    }

    private fun cachedSlash(token: HermesCompletionToken): CachedCompletionLookup {
        val available = HermesCompletionCache.getCatalog(catalogKey)
            ?: return CachedCompletionLookup(list = null, needsRemote = true, debounce = false)
        if (token.prefix == "/") {
            return CachedCompletionLookup(
                list = token.withItems(available.items),
                needsRemote = false,
                debounce = false,
            )
        }
        if (!requiresSlashArgumentCompletion(token.prefix)) {
            return CachedCompletionLookup(
                list = token.withItems(filterCatalogLocally(available, token.prefix)),
                needsRemote = false,
                debounce = false,
            )
        }
        val commandHead = token.prefix.substringBefore(' ').substringBefore(':')
        val localMatches = filterCatalogLocally(available, commandHead)
        return CachedCompletionLookup(
            list = localMatches.takeIf { it.isNotEmpty() }?.let { token.withItems(it) },
            needsRemote = true,
            debounce = true,
        )
    }

    private fun cachedReference(token: HermesCompletionToken): CachedCompletionLookup {
        val word = token.prefix
        if (word == "@") {
            val cached = HermesCompletionCache.lookupHints(cacheKey)
            if (cached != null) {
                return CachedCompletionLookup(
                    list = token.withItems(cached.value),
                    needsRemote = !cached.fresh,
                    debounce = false,
                )
            }
            return CachedCompletionLookup(
                list = token.withItems(builtInReferences.values.toList()),
                needsRemote = true,
                debounce = false,
            )
        }

        val kind = word.substringBefore(':').takeIf { ':' in word }
        if (kind == "@git" || kind == "@url") {
            return CachedCompletionLookup(
                list = token.withItems(emptyList()),
                needsRemote = false,
                debounce = false,
            )
        }

        if (kind == "@file" || kind == "@folder") {
            val rawPath = word.substringAfter(':', "")
            val (parentDir, filterTerm) = splitReferencePath(rawPath)
            val cached = HermesCompletionCache.lookupPaths(pathCacheKey(kind, parentDir))
            if (cached != null) {
                val localMatches = filterPathItemsLocally(cached.value, kind, parentDir, filterTerm)
                val satisfiedLocally = cached.fresh && (
                    filterTerm.isEmpty() || (localMatches.isNotEmpty() && !cached.maybeTruncated)
                )
                return CachedCompletionLookup(
                    list = token.withItems(localMatches),
                    needsRemote = !satisfiedLocally,
                    debounce = true,
                )
            }
            return CachedCompletionLookup(
                list = null,
                needsRemote = true,
                debounce = true,
            )
        }

        val builtInHints = builtInReferences.values.filter {
            it.insertText.startsWith(word, ignoreCase = true) && !it.insertText.equals(word, ignoreCase = true)
        }
        val bareCached = HermesCompletionCache.lookupPaths(pathCacheKey("bare", word.lowercase()))
        if (bareCached != null) {
            val combined = (builtInHints + bareCached.value).distinctBy { it.insertText }
            return CachedCompletionLookup(
                list = token.withItems(combined),
                needsRemote = !bareCached.fresh,
                debounce = true,
            )
        }
        val query = word.removePrefix("@")
        val rootLocal = collectCachedRootMatches(query)
        val immediate = (builtInHints + rootLocal).distinctBy { it.insertText }
        return CachedCompletionLookup(
            list = immediate.takeIf { it.isNotEmpty() }?.let { token.withItems(it) },
            needsRemote = true,
            debounce = true,
        )
    }

    suspend fun complete(token: HermesCompletionToken): HermesCompletionList {
        if (token.isSlash) return completeSlash(token)
        return token.withItems(if (token.prefix == "@") completeReferenceHints() else completeReference(token.prefix))
    }

    private suspend fun getOrLoadCatalog(): HermesCompletionCache.Catalog {
        HermesCompletionCache.getCatalog(catalogKey)?.let { return it }
        return catalogMutex.withLock {
            HermesCompletionCache.getCatalog(catalogKey)?.let { return@withLock it }
            readCatalog().also { HermesCompletionCache.putCatalog(catalogKey, it) }
        }
    }

    private suspend fun completeSlash(token: HermesCompletionToken): HermesCompletionList {
        val available = getOrLoadCatalog()
        if (token.prefix == "/" || available.items.isEmpty()) return token.withItems(available.items)
        if (!requiresSlashArgumentCompletion(token.prefix)) {
            return token.withItems(filterCatalogLocally(available, token.prefix))
        }

        val byName = available.items.associateBy { it.title.lowercase() }
        val result = rpc("complete.slash", buildJsonObject { put("text", token.prefix) })
        // Hermes returns Python character offsets. Kotlin field offsets count UTF-16 code units.
        val count = token.prefix.codePointCount(0, token.prefix.length)
        val offset = (result["replace_from"] as? JsonPrimitive)?.intOrNull ?: 1
        val retainedPrefix = token.prefix.substring(0, token.prefix.offsetByCodePoints(0, offset.coerceIn(0, count)))
        val items = result.objects("items").mapNotNull { row ->
            val text = row.string("text")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            // Registry rows usually replace after the slash. Some gateway additions include it.
            val insertion = (if (text.startsWith('/')) text else retainedPrefix + text).trimEnd()
            val key = insertion.lowercase()
            val entry = byName[available.canonicalNames[key]?.lowercase() ?: key]
            val skill = entry?.skill ?: (row.string("kind") == "skill")
            HermesCompletionItem(
                title = row.string("display")?.takeIf(String::isNotBlank) ?: insertion,
                insertText = insertion,
                detail = row.string("meta")?.takeIf(String::isNotBlank) ?: entry?.detail,
                icon = if (skill) HugeIcons.Zap else HugeIcons.ComputerTerminal01,
                group = entry?.group ?: skillsLabel.takeIf { skill },
                skill = skill,
            )
        }
        // Category headings label the rows without changing the gateway's ranking.
        return token.withItems(items.distinctBy { it.insertText.lowercase() })
    }

    private suspend fun readCatalog(): HermesCompletionCache.Catalog {
        val result = rpc("commands.catalog", JsonObject(emptyMap()))
        val skills = (result["skills"] as? JsonObject).orEmpty().keys
        val groups = result.objects("categories").flatMap { category ->
            val group = category.string("name") ?: return@flatMap emptyList()
            category.pairs().map { (name, description) -> catalogItem(name, description, group, skill = false) }
        }
        val groupedNames = groups.mapTo(hashSetOf()) { it.title.lowercase() }
        val ungrouped = result.pairs().mapNotNull { (name, description) ->
            if (name.lowercase() in groupedNames) return@mapNotNull null
            val skill = name in skills
            catalogItem(name, description, if (skill) skillsLabel else null, skill)
        }
        val canonical = (result["canon"] as? JsonObject).orEmpty().mapNotNull { (alias, value) ->
            (value as? JsonPrimitive)?.contentOrNull?.let { alias to it }
        }.toMap()
        return HermesCompletionCache.Catalog((groups + ungrouped).distinctBy { it.title.lowercase() }, canonical)
    }

    private fun catalogItem(
        name: String,
        description: String,
        group: String?,
        skill: Boolean,
    ) = HermesCompletionItem(
        title = name,
        insertText = name,
        detail = description,
        group = group,
        icon = if (skill) HugeIcons.Zap else HugeIcons.ComputerTerminal01,
        skill = skill,
    )

    private suspend fun completeReferenceHints(): List<HermesCompletionItem> {
        val rows = referenceHints().objects("items").mapNotNull { row ->
            val text = row.string("text") ?: return@mapNotNull null
            val hint = builtInReferences[text] ?: text.takeIf(referencePrefix::matches)?.let(::referenceHint)
            hint?.copy(detail = row.string("meta"), showDetail = true)
        }.associateBy { it.insertText }
        val merged = (builtInReferences + rows).values.toList()
        HermesCompletionCache.putHints(cacheKey, merged)
        return merged
    }

    private suspend fun completeReference(word: String): List<HermesCompletionItem> {
        val kind = word.substringBefore(':').takeIf { ':' in word }
        if (kind == "@git" || kind == "@url") return emptyList()

        if (kind == "@file" || kind == "@folder") {
            val rawPath = word.substringAfter(':', "")
            val (parentDir, filterTerm) = splitReferencePath(rawPath)
            val dirKey = pathCacheKey(kind, parentDir)
            val cached = HermesCompletionCache.lookupPaths(dirKey)
            val dirItems = if (cached != null && cached.fresh) {
                cached.value
            } else {
                val parentWord = "$kind:$parentDir"
                val fetched = parseReferenceItems(
                    rows = rpc("complete.path", buildJsonObject { put("word", parentWord) }).objects("items"),
                    kind = kind,
                )
                HermesCompletionCache.putPaths(
                    pathKey = dirKey,
                    items = fetched,
                    maybeTruncated = fetched.size >= PATH_TRUNCATION_THRESHOLD,
                )
                fetched
            }
            val localMatches = filterPathItemsLocally(dirItems, kind, parentDir, filterTerm)
            if (filterTerm.isEmpty() || (localMatches.isNotEmpty() && dirItems.size < PATH_TRUNCATION_THRESHOLD)) {
                return localMatches
            }
            val exactItems = parseReferenceItems(
                rows = rpc("complete.path", buildJsonObject { put("word", word) }).objects("items"),
                kind = kind,
            )
            return (localMatches + exactItems).distinctBy { it.insertText }
        }

        val hints = if (kind == null) builtInReferences.values.filter {
            it.insertText.startsWith(word, ignoreCase = true) && !it.insertText.equals(word, ignoreCase = true)
        } else emptyList()
        val completions = parseReferenceItems(
            rows = rpc("complete.path", buildJsonObject { put("word", word) }).objects("items"),
            kind = kind,
        )
        if (kind == null) {
            HermesCompletionCache.putPaths(
                pathKey = pathCacheKey("bare", word.lowercase()),
                items = completions,
                maybeTruncated = false,
            )
        }
        return (hints + completions).distinctBy { it.insertText }
    }

    private fun parseReferenceItems(
        rows: List<JsonObject>,
        kind: String?,
    ): List<HermesCompletionItem> = rows.mapNotNull { row ->
        val text = row.string("text") ?: return@mapNotNull null
        val prefix = text.substringBefore(':')
        if (!referencePrefix.matches("$prefix:") || (kind != null && prefix != kind)) return@mapNotNull null
        val path = text.substringAfter(':', "")
        if (path.isEmpty()) return@mapNotNull null
        val icon = when (prefix) {
            "@file" -> HugeIcons.File02
            "@folder" -> HugeIcons.Folder01
            else -> {
                if (kind == null) return@mapNotNull null
                HugeIcons.Zap
            }
        }
        val insertion = when (prefix) {
            "@file" -> "$prefix:${formatReference(path)}"
            "@folder" -> "$prefix:${formatReference(path.trimEnd('/'))}"
            else -> text
        }
        HermesCompletionItem(
            title = row.string("display")?.takeIf(String::isNotBlank) ?: insertion,
            insertText = insertion,
            detail = row.string("meta"),
            icon = icon,
            showDetail = true,
        )
    }.distinctBy { it.insertText }

    private fun collectCachedRootMatches(query: String): List<HermesCompletionItem> {
        if (query.isEmpty()) return emptyList()
        val fileRoot = HermesCompletionCache.lookupPaths(pathCacheKey("@file", ""))?.value.orEmpty()
        val folderRoot = HermesCompletionCache.lookupPaths(pathCacheKey("@folder", ""))?.value.orEmpty()
        return (
            filterPathItemsLocally(fileRoot, "@file", "", query) +
                filterPathItemsLocally(folderRoot, "@folder", "", query)
            ).distinctBy { it.insertText }
    }

    private fun pathCacheKey(kind: String, parentDir: String): String =
        "$cacheKey|${sessionScopeKey()}|$kind|$parentDir"

    private fun HermesCompletionToken.withItems(items: List<HermesCompletionItem>) =
        HermesCompletionList(TextRange(start, end), items)

    suspend fun dispatchSkill(name: String, argument: String): Pair<String?, String> {
        val result = rpc("command.dispatch", buildJsonObject {
            put("name", name.removePrefix("/"))
            put("arg", argument)
        })
        val display = result.string("display")?.takeIf(String::isNotBlank)
        val message = result.string("message")?.takeIf(String::isNotBlank)
        return when (result.string("type")) {
            "skill" -> display to (message ?: throw IOException("Hermes 未返回技能内容"))
            "send" -> {
                // Skill bundles use send with a projected invocation.
                if (display == null || message == null) throw IOException("Hermes 未返回技能内容")
                display to message
            }
            "exec", "plugin" -> throw IOException(result.string("output") ?: "Hermes 返回了命令输出")
            "alias", "prefill" -> throw IOException("Hermes 返回了其它命令类型，请确认技能名称")
            else -> throw IOException("Hermes 返回了未知命令类型")
        }
    }
}

private fun requiresSlashArgumentCompletion(prefix: String): Boolean =
    prefix.indexOf(' ') >= 0 || prefix.indexOf(':') >= 0

private fun filterCatalogLocally(
    catalog: HermesCompletionCache.Catalog,
    prefix: String,
): List<HermesCompletionItem> {
    val cleanPrefix = prefix.trim()
    val query = cleanPrefix.removePrefix("/")
    if (query.isEmpty()) return catalog.items

    val exactAliasTargets = HashSet<String>()
    val prefixAliasTargets = HashSet<String>()
    for ((alias, canonical) in catalog.canonicalNames) {
        if (alias.equals(cleanPrefix, ignoreCase = true)) {
            exactAliasTargets.add(canonical.lowercase())
        } else if (alias.startsWith(cleanPrefix, ignoreCase = true)) {
            prefixAliasTargets.add(canonical.lowercase())
        }
    }

    val tier0 = ArrayList<HermesCompletionItem>()
    val tier1 = ArrayList<HermesCompletionItem>()
    val tier2 = ArrayList<HermesCompletionItem>()
    val tier3 = ArrayList<HermesCompletionItem>()
    for (item in catalog.items) {
        val titleLower = item.title.lowercase()
        val bareName = item.title.removePrefix("/")
        when {
            item.title.equals(cleanPrefix, ignoreCase = true) || titleLower in exactAliasTargets -> tier0.add(item)
            item.title.startsWith(cleanPrefix, ignoreCase = true) || titleLower in prefixAliasTargets -> tier1.add(item)
            bareName.contains(query, ignoreCase = true) -> tier2.add(item)
            item.detail?.contains(query, ignoreCase = true) == true -> tier3.add(item)
        }
    }
    return buildList(tier0.size + tier1.size + tier2.size + tier3.size) {
        addAll(tier0)
        addAll(tier1)
        addAll(tier2)
        addAll(tier3)
    }
}

private fun splitReferencePath(rawPath: String): Pair<String, String> {
    val unquoted = rawPath.trimStart('`', '"', '\'')
    val lastSlash = unquoted.lastIndexOf('/')
    return if (lastSlash >= 0) {
        unquoted.substring(0, lastSlash + 1) to unquoted.substring(lastSlash + 1)
    } else {
        "" to unquoted
    }
}

private fun filterPathItemsLocally(
    items: List<HermesCompletionItem>,
    kind: String,
    parentDir: String,
    filterTerm: String,
): List<HermesCompletionItem> {
    if (filterTerm.isEmpty()) return items
    val fullFilter = parentDir + filterTerm
    val prefixMatches = ArrayList<HermesCompletionItem>()
    val substringMatches = ArrayList<HermesCompletionItem>()
    for (item in items) {
        val rawPath = item.insertText
            .removePrefix("$kind:")
            .trim('`', '"', '\'')
        val leafName = rawPath.trimEnd('/').substringAfterLast('/')
        when {
            leafName.startsWith(filterTerm, ignoreCase = true) ||
                rawPath.startsWith(fullFilter, ignoreCase = true) ||
                item.title.startsWith(filterTerm, ignoreCase = true) -> prefixMatches.add(item)

            leafName.contains(filterTerm, ignoreCase = true) ||
                rawPath.contains(filterTerm, ignoreCase = true) ||
                item.title.contains(filterTerm, ignoreCase = true) -> substringMatches.add(item)
        }
    }
    return buildList(prefixMatches.size + substringMatches.size) {
        addAll(prefixMatches)
        addAll(substringMatches)
    }
}

private val referencePrefix = Regex("@[A-Za-z][A-Za-z0-9_-]*:")

private val builtInReferences = listOf("@diff", "@staged", "@file:", "@folder:", "@git:", "@url:")
    .associateWith(::referenceHint)

private fun referenceHint(text: String) = HermesCompletionItem(
    title = text,
    insertText = text,
    icon = when (text) {
        "@file:" -> HugeIcons.File02
        "@folder:" -> HugeIcons.Folder01
        else -> HugeIcons.Zap
    },
    continuesReference = text.endsWith(':'),
)

private fun formatReference(path: String): String {
    // Same quoting rules as agent.context_references.format_reference_value.
    val quotes = "`\"'"
    if (path.none { it.isWhitespace() || it in "()[]{}<>" || it in quotes }) return path
    val quote = quotes.firstOrNull { it !in path } ?: return path
    return "$quote$path$quote"
}

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

private fun JsonObject.objects(key: String): List<JsonObject> =
    (get(key) as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

private fun JsonObject.pairs(): List<Pair<String, String>> =
    (get("pairs") as? JsonArray)?.mapNotNull { element ->
        val pair = element as? JsonArray ?: return@mapNotNull null
        val name = (pair.getOrNull(0) as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.startsWith('/') && it.length > 1 } ?: return@mapNotNull null
        name to (pair.getOrNull(1) as? JsonPrimitive)?.contentOrNull.orEmpty()
    }.orEmpty()
