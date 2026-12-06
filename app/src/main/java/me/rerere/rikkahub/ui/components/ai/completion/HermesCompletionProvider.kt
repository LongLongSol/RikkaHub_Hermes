package me.rerere.rikkahub.ui.components.ai.completion

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextRange
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ComputerTerminal01
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.Zap
import me.rerere.rikkahub.ui.hooks.ChatInputState
import java.io.IOException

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

internal class HermesCompletionProvider(
    private val rpc: suspend (String, JsonObject) -> JsonObject,
    private val referenceHints: suspend () -> JsonObject,
    private val skillsLabel: String,
) {
    private data class Catalog(
        val items: List<HermesCompletionItem>,
        val canonicalNames: Map<String, String>,
    )

    private var catalog: Catalog? = null

    fun clearCatalog() {
        catalog = null
    }

    fun initialReferences(token: HermesCompletionToken): HermesCompletionList? =
        if (token.prefix == "@") token.withItems(builtInReferences.values.toList()) else null

    suspend fun complete(token: HermesCompletionToken): HermesCompletionList {
        if (token.isSlash) return completeSlash(token)
        return token.withItems(if (token.prefix == "@") completeReferenceHints() else completeReference(token.prefix))
    }

    private suspend fun completeSlash(token: HermesCompletionToken): HermesCompletionList {
        val available = catalog ?: readCatalog().also { catalog = it }
        if (token.prefix == "/" || available.items.isEmpty()) return token.withItems(available.items)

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

    private suspend fun readCatalog(): Catalog {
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
        return Catalog((groups + ungrouped).distinctBy { it.title.lowercase() }, canonical)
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
        return (builtInReferences + rows).values.toList()
    }

    private suspend fun completeReference(word: String): List<HermesCompletionItem> {
        val kind = word.substringBefore(':').takeIf { ':' in word }
        if (kind == "@git" || kind == "@url") return emptyList()
        val hints = if (kind == null) builtInReferences.values.filter {
            it.insertText.startsWith(word, ignoreCase = true) && !it.insertText.equals(word, ignoreCase = true)
        } else emptyList()
        val rows = rpc("complete.path", buildJsonObject { put("word", word) }).objects("items")
        val completions = rows.mapNotNull { row ->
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
        }
        return (hints + completions).distinctBy { it.insertText }
    }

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
