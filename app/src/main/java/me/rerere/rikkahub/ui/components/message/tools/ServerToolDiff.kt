package me.rerere.rikkahub.ui.components.message.tools

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.provider.providers.hermes.HermesToolMeta
import me.rerere.ai.ui.DiffMetadata
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.metadataAs
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.utils.generateUnifiedDiff
import me.rerere.ui.richtext.DiffStats
import me.rerere.ui.richtext.parseDiffStats

/** 侧栏「变更」分区最多保留的最近文件变更条数 */
const val RECENT_CONVERSATION_DIFF_LIMIT = 10

/** 服务端工具解析后的行级 Diff 视图模型 */
data class ServerToolDiff(
    val unifiedDiff: String,
    val stats: DiffStats,
    val path: String?,
)

/** 侧栏「变更」列表中的单条文件修改记录 */
data class ConversationDiffEntry(
    val id: String,
    val path: String,
    val displayName: String,
    val directory: String?,
    val toolName: String,
    val unifiedDiff: String,
    val stats: DiffStats,
    val timestamp: LocalDateTime,
)

/**
 * 从当前会话中收集所有文件编辑类工具调用的变更记录，供右滑侧栏「变更」分区展示：
 * - 覆盖 Hermes 服务端编辑工具（`patch` / 覆盖式 `write_file`）以及本地 `workspace_edit_file`；
 * - 首次创建文件的 `write_file`、失败调用、无变更调用及非编辑工具会自动过滤；
 * - 按时间倒序（最新修改在前），最多保留 [limit] 条（默认 10 条）。
 */
fun extractRecentConversationDiffs(
    conversation: Conversation,
    limit: Int = RECENT_CONVERSATION_DIFF_LIMIT,
): List<ConversationDiffEntry> {
    if (limit <= 0) return emptyList()
    val collected = mutableListOf<ConversationDiffEntry>()
    for (node in conversation.messageNodes) {
        val message = node.messages.getOrNull(node.selectIndex) ?: continue
        val timestamp = message.finishedAt ?: message.createdAt
        message.parts.forEachIndexed { partIndex, part ->
            when (part) {
                is UIMessagePart.ServerTool -> {
                    val toolName = part.toolName.trim().lowercase()
                    if (toolName !in PATCH_TOOL_NAMES && toolName !in WRITE_TOOL_NAMES) return@forEachIndexed
                    val resolved = resolveServerToolDiff(part) ?: return@forEachIndexed
                    val path = resolved.path?.takeIf { it.isNotBlank() }
                        ?: extractPathFromUnifiedDiff(resolved.unifiedDiff)
                        ?: part.toolName
                    collected.add(
                        buildConversationDiffEntry(
                            id = "${message.id}:${part.toolCallId.ifBlank { partIndex.toString() }}",
                            path = path,
                            toolName = part.toolName,
                            unifiedDiff = resolved.unifiedDiff,
                            stats = resolved.stats,
                            timestamp = timestamp,
                        ),
                    )
                }

                is UIMessagePart.Tool -> {
                    if (part.toolName != "workspace_edit_file") return@forEachIndexed
                    val diff = resolveWorkspaceToolDiff(part) ?: return@forEachIndexed
                    val inputObj = parseJsonObjectOrNull(part.inputAsJson())
                    val path = inputObj?.stringField("path")?.takeIf { it.isNotBlank() }
                        ?: extractPathFromUnifiedDiff(diff)
                        ?: part.toolName
                    val stats = parseDiffStats(diff)
                    if (stats.additions == 0 && stats.deletions == 0) return@forEachIndexed
                    collected.add(
                        buildConversationDiffEntry(
                            id = "${message.id}:${part.toolCallId.ifBlank { partIndex.toString() }}",
                            path = path,
                            toolName = part.toolName,
                            unifiedDiff = diff,
                            stats = stats,
                            timestamp = timestamp,
                        ),
                    )
                }

                else -> Unit
            }
        }
    }
    return collected.asReversed().take(limit)
}

/** 格式化侧栏「变更」条目的时间文本：当天显示 `HH:mm`，跨天显示 `MM-dd HH:mm`。 */
fun formatDiffEntryTime(timestamp: LocalDateTime, today: LocalDate): String {
    val hour = timestamp.hour.toString().padStart(2, '0')
    val minute = timestamp.minute.toString().padStart(2, '0')
    return if (timestamp.date == today) {
        "$hour:$minute"
    } else {
        val month = timestamp.monthNumber.toString().padStart(2, '0')
        val day = timestamp.dayOfMonth.toString().padStart(2, '0')
        "$month-$day $hour:$minute"
    }
}

private fun buildConversationDiffEntry(
    id: String,
    path: String,
    toolName: String,
    unifiedDiff: String,
    stats: DiffStats,
    timestamp: LocalDateTime,
): ConversationDiffEntry {
    val normalizedPath = path.trim()
    val displayName = normalizedPath.substringAfterLast('/').ifBlank { normalizedPath }
    val directory = normalizedPath.substringBeforeLast('/', "").takeIf { it.isNotBlank() && it != normalizedPath }
    return ConversationDiffEntry(
        id = id,
        path = normalizedPath,
        displayName = displayName,
        directory = directory,
        toolName = toolName,
        unifiedDiff = unifiedDiff,
        stats = stats,
        timestamp = timestamp,
    )
}

private fun resolveWorkspaceToolDiff(tool: UIMessagePart.Tool): String? {
    val raw = if (tool.isExecuted) {
        tool.output.firstOrNull()?.metadataAs<DiffMetadata>()?.diff
    } else {
        val inputObj = parseJsonObjectOrNull(tool.inputAsJson())
        val path = inputObj?.stringField("path") ?: return null
        val oldText = inputObj.stringField("old_text") ?: return null
        val newText = inputObj.stringField("new_text") ?: return null
        generateUnifiedDiff(oldText, newText, path)
    } ?: return null
    return normalizeUnifiedDiff(raw)
}

private fun extractPathFromUnifiedDiff(diff: String): String? {
    for (line in diff.lineSequence()) {
        if (line.startsWith("+++ ")) {
            val raw = line.removePrefix("+++ ").trim()
            if (raw == "/dev/null") continue
            return raw.removePrefix("b/").ifBlank { raw }
        }
    }
    return null
}

private val PATCH_TOOL_NAMES = setOf("patch", "edit_file", "workspace_edit_file", "apply_patch")
private val WRITE_TOOL_NAMES = setOf("write_file", "workspace_write_file")

private val ANSI_ESCAPE_REGEX = Regex(
    """\u001B(?:\[[0-?]*[ -/]*[@-~]|\][^\u0007\u001B]*(?:\u0007|\u001B\\))""",
)
private val REVIEW_HEADER_REGEX = Regex("""^\s*┊.*$""")
private val ARROW_FILE_HEADER_REGEX = Regex("""^(.+?)\s+→\s+(.+?)$""")
private val UNIFIED_HUNK_REGEX = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@""")

/**
 * 判定服务端工具是否应展示红减绿增的 Diff 预览，并提取/生成标准 unified diff。
 *
 * 判定策略：
 * - `patch` / `edit_file`：优先使用工具输出中的 `diff`（含真实行号与上下文），其次使用原始 unified diff 输出、
 *   `metadata.inline_diff`（清理 ANSI 色彩码与 CLI 装饰头），最后回退到用 [generateUnifiedDiff] 基于入参
 *   `path` + `old_string`/`new_string`（或 `old_text`/`new_text`）或 V4A `patch` 直接生成。
 * - `write_file`：仅覆盖写入显示 diff，首次创建文件不显示 diff。根据显式标记（`created`/`overwritten`）、
 *   `old_content` 或 unified diff 的 hunk 头（`@@ -0,0 +... @@` 且无删除/上下文行视为首次写入）区分。
 * - 其他工具：若网关显式附带了有效的 `metadata.inline_diff`，清理后展示。
 */
fun resolveServerToolDiff(tool: UIMessagePart.ServerTool): ServerToolDiff? {
    if (tool.status == ServerToolStatus.FAILED) return null

    val toolName = tool.toolName.trim().lowercase()
    val inputObj = parseJsonObjectOrNull(tool.input)
    val outputObj = parseJsonObjectOrNull(tool.output)
    val path = extractToolPath(inputObj, outputObj)
    val rawMetadataDiff = (tool.metadata?.get(HermesToolMeta.KEY_INLINE_DIFF) as? JsonPrimitive)?.contentOrNull

    val normalizedDiff = when (toolName) {
        in PATCH_TOOL_NAMES -> resolvePatchDiff(
            inputObj = inputObj,
            output = tool.output,
            outputObj = outputObj,
            rawMetadataDiff = rawMetadataDiff,
            path = path,
        )

        in WRITE_TOOL_NAMES -> resolveWriteFileDiff(
            inputObj = inputObj,
            outputObj = outputObj,
            rawMetadataDiff = rawMetadataDiff,
            path = path,
        )

        else -> rawMetadataDiff?.let(::normalizeUnifiedDiff)
    } ?: return null

    val stats = parseDiffStats(normalizedDiff)
    if (stats.additions == 0 && stats.deletions == 0) return null
    return ServerToolDiff(
        unifiedDiff = normalizedDiff,
        stats = stats,
        path = path,
    )
}

private fun resolvePatchDiff(
    inputObj: JsonObject?,
    output: JsonElement?,
    outputObj: JsonObject?,
    rawMetadataDiff: String?,
    path: String?,
): String? {
    if (outputObj?.booleanField("no_change") == true) return null

    outputObj?.stringField("diff")?.let(::normalizeUnifiedDiff)?.let { return it }

    val rawOutputString = (output as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    if (rawOutputString != null && looksLikeUnifiedDiff(rawOutputString)) {
        normalizeUnifiedDiff(rawOutputString)?.let { return it }
    }

    rawMetadataDiff?.let(::normalizeUnifiedDiff)?.let { return it }

    val oldText = inputObj?.stringField("old_string") ?: inputObj?.stringField("old_text")
    val newText = inputObj?.stringField("new_string") ?: inputObj?.stringField("new_text")
    if (oldText != null && newText != null) {
        generateUnifiedDiff(oldText, newText, path ?: "file")
            ?.let(::normalizeUnifiedDiff)
            ?.let { return it }
    }

    val v4aPatch = inputObj?.stringField("patch")
    if (!v4aPatch.isNullOrBlank()) {
        convertV4aPatchToUnifiedDiff(v4aPatch)
            ?.let(::normalizeUnifiedDiff)
            ?.let { return it }
    }

    return null
}

private fun resolveWriteFileDiff(
    inputObj: JsonObject?,
    outputObj: JsonObject?,
    rawMetadataDiff: String?,
    path: String?,
): String? {
    val explicitCreated = outputObj?.booleanField("created") == true ||
        outputObj?.booleanField("is_new_file") == true ||
        outputObj?.booleanField("overwritten") == false
    if (explicitCreated) return null

    val explicitOverwritten = outputObj?.booleanField("overwritten") == true ||
        outputObj?.booleanField("created") == false ||
        outputObj?.booleanField("is_new_file") == false

    val candidate = outputObj?.stringField("diff")?.let(::normalizeUnifiedDiff)
        ?: rawMetadataDiff?.let(::normalizeUnifiedDiff)
        ?: run {
            val oldContent = inputObj?.stringField("old_content")
                ?: inputObj?.stringField("previous_content")
                ?: inputObj?.stringField("before_content")
                ?: outputObj?.stringField("old_content")
                ?: outputObj?.stringField("previous_content")
            val newContent = inputObj?.stringField("content") ?: inputObj?.stringField("text")
            if (!oldContent.isNullOrEmpty() && newContent != null) {
                generateUnifiedDiff(oldContent, newContent, path ?: "file")?.let(::normalizeUnifiedDiff)
            } else {
                null
            }
        }
        ?: return null

    if (!explicitOverwritten && isNewFileOnlyDiff(candidate)) return null
    return candidate
}

/**
 * 清理 unified diff 中的终端 ANSI 色彩转义序列与 Hermes CLI 装饰行（如 `┊ review diff`、`a/x → b/x`），
 * 还原为可被 [me.rerere.ui.richtext.DiffView] 逐行着色的标准 unified diff。
 */
internal fun normalizeUnifiedDiff(raw: String): String? {
    val cleaned = ANSI_ESCAPE_REGEX.replace(raw.replace("\r\n", "\n").replace("\r", "\n"), "")
    val rawLines = cleaned.split('\n')

    var start = 0
    while (start < rawLines.size && (rawLines[start].isBlank() || REVIEW_HEADER_REGEX.matches(rawLines[start]))) {
        start++
    }
    var end = rawLines.lastIndex
    while (end >= start && rawLines[end].isEmpty()) {
        end--
    }
    if (start > end) return null

    val trimmedLines = rawLines.subList(start, end + 1)
    val normalized = ArrayList<String>(trimmedLines.size + 2)
    for (index in trimmedLines.indices) {
        val line = trimmedLines[index]
        val isDiffContentLine = line.startsWith("+") || line.startsWith("-") ||
            line.startsWith(" ") || line.startsWith("@@")
        if (!isDiffContentLine) {
            val arrowMatch = ARROW_FILE_HEADER_REGEX.matchEntire(line.trim())
            val nextLine = trimmedLines.getOrNull(index + 1)
            val followedByDiff = nextLine != null && (
                nextLine.startsWith("@@") || nextLine.startsWith("+") ||
                    nextLine.startsWith("-") || nextLine.startsWith(" ")
                )
            if (arrowMatch != null && followedByDiff) {
                normalized.add("--- ${arrowMatch.groupValues[1].trim()}")
                normalized.add("+++ ${arrowMatch.groupValues[2].trim()}")
                continue
            }
        }
        normalized.add(line)
    }

    val result = normalized.joinToString("\n")
    val stats = parseDiffStats(result)
    return result.takeIf { stats.additions > 0 || stats.deletions > 0 }
}

/**
 * 判断一段已标准化的 unified diff 是否仅表示新建文件（旧文件为空/不存在，仅有新增行）。
 */
internal fun isNewFileOnlyDiff(normalizedDiff: String): Boolean {
    val lines = normalizedDiff.lines()
    if (lines.any { it.trim() == "--- /dev/null" }) return true

    var hasHunkHeader = false
    var allHunksEmptyOld = true
    var hasDeletion = false
    var hasContextLine = false

    for (line in lines) {
        if (line.startsWith("--- ") || line.startsWith("+++ ")) continue
        val hunk = UNIFIED_HUNK_REGEX.find(line)
        if (hunk != null) {
            hasHunkHeader = true
            val oldStart = hunk.groupValues[1].toIntOrNull() ?: 0
            val oldCount = hunk.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull()
                ?: if (oldStart == 0) 0 else 1
            if (oldCount > 0) {
                allHunksEmptyOld = false
            }
            continue
        }
        when {
            line.startsWith("-") && !line.startsWith("---") -> hasDeletion = true
            line.startsWith(" ") -> hasContextLine = true
        }
    }

    if (hasDeletion || hasContextLine) return false
    if (hasHunkHeader) return allHunksEmptyOld
    return true
}

internal fun looksLikeUnifiedDiff(raw: String): Boolean {
    val stripped = ANSI_ESCAPE_REGEX.replace(raw.replace("\r\n", "\n"), "")
    val lines = stripped.lines()
    val hasStructure = lines.any {
        UNIFIED_HUNK_REGEX.containsMatchIn(it) || it.startsWith("--- ") || it.startsWith("+++ ")
    }
    if (!hasStructure) return false
    val stats = parseDiffStats(stripped)
    return stats.additions > 0 || stats.deletions > 0
}

private fun convertV4aPatchToUnifiedDiff(v4a: String): String? {
    val out = mutableListOf<String>()
    var hasChange = false
    for (rawLine in v4a.replace("\r\n", "\n").lines()) {
        when {
            rawLine.startsWith("*** Begin Patch") || rawLine.startsWith("*** End Patch") -> Unit
            rawLine.startsWith("*** Update File:") -> {
                val file = rawLine.removePrefix("*** Update File:").trim()
                out.add("--- a/$file")
                out.add("+++ b/$file")
            }

            rawLine.startsWith("*** Add File:") -> {
                val file = rawLine.removePrefix("*** Add File:").trim()
                out.add("--- /dev/null")
                out.add("+++ b/$file")
            }

            rawLine.startsWith("*** Delete File:") -> {
                val file = rawLine.removePrefix("*** Delete File:").trim()
                out.add("--- a/$file")
                out.add("+++ /dev/null")
            }

            rawLine.startsWith("@@") -> out.add(rawLine)
            rawLine.startsWith("+") || rawLine.startsWith("-") -> {
                hasChange = true
                out.add(rawLine)
            }

            rawLine.startsWith(" ") -> out.add(rawLine)
        }
    }
    return out.joinToString("\n").takeIf { hasChange }
}

private fun parseJsonObjectOrNull(element: JsonElement?): JsonObject? = when (element) {
    is JsonObject -> element
    is JsonPrimitive -> if (element.isString) {
        val trimmed = element.content.trim()
        if (trimmed.startsWith("{")) {
            runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
        } else {
            null
        }
    } else {
        null
    }

    else -> null
}

private fun extractToolPath(inputObj: JsonObject?, outputObj: JsonObject?): String? =
    inputObj?.stringField("path")
        ?: inputObj?.stringField("file_path")
        ?: outputObj?.stringField("resolved_path")
        ?: (outputObj?.get("files_modified") as? JsonArray)
            ?.firstOrNull()
            ?.let { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }

private fun JsonObject.stringField(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonObject.booleanField(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull
