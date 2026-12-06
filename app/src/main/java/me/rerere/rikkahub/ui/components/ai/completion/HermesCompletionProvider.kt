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

private inline fun String.indexOfLastBefore(end: Int, predicate: (Char) -> Boolean): Int =
    (end - 1 downTo 0).firstOrNull { predicate(this[it]) } ?: -1

internal data class HermesCompletionItem(
    val title: String,
    val insertText: String,
    val icon: ImageVector,
    val detail: String? = null,
    val group: String? = null,
    val skill: Boolean = false,
    val workspacePath: String? = null,
)

internal data class HermesCompletionList(
    val replacement: TextRange,
    val items: List<HermesCompletionItem>,
)

internal class HermesCompletionProvider(
    private val rpc: suspend (String, JsonObject) -> JsonObject,
    private val workspace: WorkspaceCompletionProvider?,
    private val skillsLabel: String,
) {
    private var catalog: List<HermesCompletionItem>? = null

    fun clearCatalog() {
        catalog = null
    }

    suspend fun complete(context: ChatCompletionContext, token: HermesCompletionToken): HermesCompletionList {
        if (token.isSlash) return completeSlash(token)
        val items = if (workspace != null) {
            workspace.complete(context)?.items.orEmpty().mapNotNull { item ->
                val path = item.detail ?: return@mapNotNull null
                HermesCompletionItem(path, "", HugeIcons.File02, workspacePath = path)
            }
        } else {
            completePath(token)
        }
        return HermesCompletionList(TextRange(token.start, token.end), items)
    }

    private suspend fun completeSlash(token: HermesCompletionToken): HermesCompletionList {
        val available = catalog ?: readCatalog().also { catalog = it }
        val byName = available.associateBy { it.title.lowercase() }
        val wholeToken = TextRange(token.start, token.end)
        if (token.prefix == "/" || available.isEmpty()) return HermesCompletionList(wholeToken, available)
        val catalogMatches = available.filter { it.title.startsWith(token.prefix, ignoreCase = true) }

        val result = try {
            rpc("complete.slash", buildJsonObject { put("text", token.prefix) })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return HermesCompletionList(
                wholeToken,
                catalogMatches,
            )
        }
        // Hermes returns Python character offsets. Kotlin field offsets count UTF-16 code units.
        val count = token.prefix.codePointCount(0, token.prefix.length)
        val offset = (result["replace_from"] as? JsonPrimitive)?.intOrNull ?: 1
        val offsetInField = token.prefix.offsetByCodePoints(0, offset.coerceIn(0, count))
        val items = result.objects("items").mapNotNull { row ->
            val text = row.string("text")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            byName[text.lowercase()]?.copy(insertText = text) ?: run {
                val skill = row.string("kind") == "skill"
                HermesCompletionItem(
                    title = row.string("display")?.takeIf(String::isNotBlank) ?: text,
                    insertText = text,
                    detail = row.string("meta"),
                    icon = if (skill) HugeIcons.Zap else HugeIcons.ComputerTerminal01,
                    group = if (skill) skillsLabel else null,
                    skill = skill,
                )
            }
        } + catalogMatches.filter { it.group == "User commands" || it.group == "Plugin commands" }
        // Command candidates include their leading slash even when replace_from is 1.
        val start = if (items.any { it.insertText.startsWith('/') }) token.start else token.start + offsetInField
        val grouped = items.distinctBy { it.insertText.lowercase() }.groupBy { it.group }.values.flatten()
        return HermesCompletionList(TextRange(start, token.end), grouped)
    }

    private suspend fun readCatalog(): List<HermesCompletionItem> {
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
        return (groups + ungrouped).distinctBy { it.title.lowercase() }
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

    private suspend fun completePath(token: HermesCompletionToken): List<HermesCompletionItem> {
        val word = if (token.prefix == "@") "@./" else token.prefix
        return rpc("complete.path", buildJsonObject { put("word", word) }).objects("items").mapNotNull { row ->
            val text = row.string("text") ?: return@mapNotNull null
            val folder = text.startsWith("@folder:")
            if (!folder && !text.startsWith("@file:")) return@mapNotNull null
            val path = text.substringAfter(':')
            if (path.isBlank() || path.startsWith('/') || path.split('/').any { it == ".." }) {
                return@mapNotNull null
            }
            val insertText = if (folder) {
                if (path.any(Char::isWhitespace)) return@mapNotNull null
                "@${path.trimEnd('/')}/"
            } else {
                "@file:${formatReference(path) ?: return@mapNotNull null} "
            }
            HermesCompletionItem(
                title = path,
                insertText = insertText,
                detail = row.string("meta"),
                icon = if (folder) HugeIcons.Folder01 else HugeIcons.File02,
            )
        }.distinctBy { it.insertText }
    }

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

private fun formatReference(path: String): String? {
    // Match Hermes' quoted path syntax, including names that would be parsed as a range or punctuation.
    val quotes = "`\"'"
    val needsQuotes = path.any { it.isWhitespace() || it in "()[]{}<>" || it in quotes } ||
        path.last() in ",.;!?" || Regex(":\\d+(-\\d+)?$").containsMatchIn(path)
    if (!needsQuotes) return path
    val quote = quotes.firstOrNull { it !in path } ?: return null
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
