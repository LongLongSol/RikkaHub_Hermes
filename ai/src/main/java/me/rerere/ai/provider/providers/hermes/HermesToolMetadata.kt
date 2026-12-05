package me.rerere.ai.provider.providers.hermes

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessagePart
import java.util.Locale
import kotlin.math.roundToInt

enum class HermesConnectionState {
    IDLE,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    DISCONNECTED,
}

enum class HermesToolKind(val wireValue: String) {
    GENERAL("general"),
    SKILL("skill"),
    MEMORY("memory"),
    SUBAGENT("subagent"),
    TERMINAL("terminal"),
    FILE("file"),
    SEARCH("search"),
    APPROVAL("approval"),
    ;

    companion object {
        fun fromWire(raw: String?): HermesToolKind? = entries.firstOrNull { it.wireValue == raw?.lowercase() }
    }
}

data class HermesSubagentTailEntry(
    val tool: String,
    val preview: String,
    val isError: Boolean,
)

data class HermesSubagentInfo(
    val goal: String,
    val status: String?,
    val model: String?,
    val toolCount: Int?,
    val durationSeconds: Double?,
    val currentTool: String?,
    val currentPreview: String?,
    val summary: String?,
    val filesRead: List<String>,
    val filesWritten: List<String>,
    val outputTail: List<HermesSubagentTailEntry>,
    val childSessionId: String?,
)

data class HermesCapabilityItem(
    val id: String,
    val kind: HermesToolKind,
    val title: String,
    val subtitle: String?,
    val status: ServerToolStatus,
    val tool: UIMessagePart.ServerTool,
)

object HermesToolMeta {
    const val KEY_KIND = "hermes_kind"
    const val KEY_ARG_SUMMARY = "arg_summary"
    const val KEY_SUMMARY = "summary"
    const val KEY_CONTEXT = "context"
    const val KEY_LABEL = "label"
    const val KEY_DURATION_S = "duration_s"
    const val KEY_PROGRESS_TEXT = "progress_text"
    const val KEY_INLINE_DIFF = "inline_diff"

    // Subagent metadata keys
    const val KEY_SUBAGENT_GOAL = "subagent_goal"
    const val KEY_SUBAGENT_STATUS = "subagent_status"
    const val KEY_SUBAGENT_MODEL = "subagent_model"
    const val KEY_SUBAGENT_TOOL_COUNT = "subagent_tool_count"
    const val KEY_SUBAGENT_CURRENT_TOOL = "subagent_current_tool"
    const val KEY_SUBAGENT_CURRENT_PREVIEW = "subagent_current_preview"
    const val KEY_SUBAGENT_FILES_READ = "subagent_files_read"
    const val KEY_SUBAGENT_FILES_WRITTEN = "subagent_files_written"
    const val KEY_SUBAGENT_OUTPUT_TAIL = "subagent_output_tail"
    const val KEY_SUBAGENT_CHILD_SESSION = "subagent_child_session_id"

    fun classifyToolKind(toolName: String, metadata: JsonObject? = null): HermesToolKind {
        HermesToolKind.fromWire(metadata?.string(KEY_KIND))?.let { return it }
        val normalized = toolName.trim().lowercase()
        return when {
            normalized == "审批" || normalized == "澄清" || normalized == "提问" -> HermesToolKind.APPROVAL
            normalized == "delegate_task" || normalized == "subagent" || normalized == "子 agent" ||
                normalized.startsWith("subagent") -> HermesToolKind.SUBAGENT
            normalized == "skill_view" || normalized == "skills_list" || normalized == "skill_manage" ||
                normalized == "skills_hub" || normalized == "load_skill" ||
                normalized.startsWith("skill_") || normalized.startsWith("skills_") -> HermesToolKind.SKILL
            normalized == "memory" || normalized == "session_search" || normalized == "recall" ||
                normalized.contains("memory") -> HermesToolKind.MEMORY
            normalized == "terminal" || normalized == "execute_code" || normalized == "bash" ||
                normalized == "run_command" || normalized == "process" -> HermesToolKind.TERMINAL
            normalized == "read_file" || normalized == "write_file" || normalized == "patch" ||
                normalized == "edit_file" || normalized == "search_files" -> HermesToolKind.FILE
            normalized == "web_search" || normalized == "web_extract" ||
                normalized.startsWith("browser_") -> HermesToolKind.SEARCH
            else -> HermesToolKind.GENERAL
        }
    }

    fun isSubagent(tool: UIMessagePart.ServerTool): Boolean =
        classifyToolKind(tool.toolName, tool.metadata) == HermesToolKind.SUBAGENT

    fun extractFirstLabelText(labels: JsonElement?): String? {
        val arr = labels as? JsonArray ?: return null
        val first = arr.firstOrNull() as? JsonObject ?: return null
        return first.string("text") ?: listOfNotNull(first.string("app"), first.string("action"))
            .joinToString(" · ")
            .takeIf { it.isNotBlank() }
    }

    fun extractArgSummary(toolName: String, input: JsonElement?): String? {
        val obj = input as? JsonObject ?: return (input as? JsonPrimitive)?.contentOrNull?.compactPreview()
        val kind = classifyToolKind(toolName)
        return when (kind) {
            HermesToolKind.SKILL -> {
                val name = obj.string("name") ?: obj.string("skill") ?: obj.string("skill_name")
                val action = obj.string("action")
                val query = obj.string("query") ?: obj.string("category")
                listOfNotNull(action, name ?: query).joinToString(" ").compactPreview()
            }
            HermesToolKind.MEMORY -> {
                val action = obj.string("action")
                val target = obj.string("target")
                val query = obj.string("query") ?: obj.string("content") ?: obj.string("old_text")
                listOfNotNull(action, target, query?.compactPreview(40)).joinToString(" · ").compactPreview()
            }
            HermesToolKind.SUBAGENT -> {
                val directGoal = obj.string("goal") ?: obj.string("task") ?: obj.string("prompt")
                if (directGoal != null) {
                    directGoal.compactPreview()
                } else {
                    val tasks = (obj["tasks"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    val firstGoal = tasks.firstOrNull()?.string("goal")
                    when {
                        tasks.size > 1 && firstGoal != null -> "${tasks.size} 项任务 · ${firstGoal.compactPreview(48)}"
                        firstGoal != null -> firstGoal.compactPreview()
                        else -> null
                    }
                }
            }
            HermesToolKind.TERMINAL -> (obj.string("command") ?: obj.string("code") ?: obj.string("action"))?.compactPreview()
            HermesToolKind.FILE -> (obj.string("path") ?: obj.string("file_path") ?: obj.string("pattern") ?: obj.string("query"))?.compactPreview()
            HermesToolKind.SEARCH -> (obj.string("query") ?: obj.string("url") ?: (obj["urls"] as? JsonArray)?.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull })?.compactPreview()
            else -> {
                val preferredKeys = listOf("query", "path", "file_path", "command", "url", "name", "action", "goal", "title")
                preferredKeys.firstNotNullOfOrNull { obj.string(it) }?.compactPreview()
                    ?: obj.values.firstNotNullOfOrNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.takeIf { s -> s.isNotBlank() } }
                        ?.compactPreview()
            }
        }
    }

    fun formatDuration(seconds: Double?): String? {
        if (seconds == null || !seconds.isFinite() || seconds < 0.0) return null
        return when {
            seconds < 10.0 -> String.format(Locale.US, "%.1fs", seconds)
            seconds < 60.0 -> "${seconds.roundToInt()}s"
            else -> {
                val total = seconds.roundToInt()
                val mins = total / 60
                val secs = total % 60
                if (secs == 0) "${mins}m" else "${mins}m ${secs}s"
            }
        }
    }

    fun formatDuration(metadata: JsonObject?): String? =
        formatDuration((metadata?.get(KEY_DURATION_S) as? JsonPrimitive)?.doubleOrNull)

    fun extractHeadline(tool: UIMessagePart.ServerTool): Pair<String, String?> {
        val meta = tool.metadata
        val kind = classifyToolKind(tool.toolName, meta)
        val displayName = when {
            meta?.string(KEY_LABEL) != null -> meta.string(KEY_LABEL)!!
            kind == HermesToolKind.SKILL -> when (tool.toolName.lowercase()) {
                "skill_view" -> "读取技能"
                "skills_list" -> "技能列表"
                "skill_manage" -> "管理技能"
                else -> "技能 · ${tool.toolName}"
            }
            kind == HermesToolKind.MEMORY -> when (tool.toolName.lowercase()) {
                "memory" -> "记忆"
                "session_search" -> "检索历史记忆"
                else -> "记忆 · ${tool.toolName}"
            }
            kind == HermesToolKind.SUBAGENT -> "子 Agent"
            else -> tool.toolName.ifBlank { "工具" }
        }
        val detail = meta?.string(KEY_SUMMARY)
            ?: meta?.string(KEY_CONTEXT)
            ?: meta?.string(KEY_ARG_SUMMARY)
            ?: extractArgSummary(tool.toolName, tool.input)
        return displayName to detail?.takeIf { it.isNotBlank() && it != displayName }
    }

    fun extractSubagentInfo(tool: UIMessagePart.ServerTool): HermesSubagentInfo {
        val meta = tool.metadata
        val inputObj = tool.input as? JsonObject
        val outputObj = tool.output as? JsonObject
        val goal = meta?.string(KEY_SUBAGENT_GOAL)
            ?: inputObj?.string("goal")
            ?: extractArgSummary(tool.toolName, tool.input)
            ?: meta?.string(KEY_CONTEXT)
            ?: "后台子任务"
        val status = meta?.string(KEY_SUBAGENT_STATUS)
            ?: when (tool.status) {
                ServerToolStatus.IN_PROGRESS -> "running"
                ServerToolStatus.FAILED -> "failed"
                ServerToolStatus.COMPLETED -> "completed"
            }
        val model = meta?.string(KEY_SUBAGENT_MODEL) ?: inputObj?.string("model")
        val toolCount = (meta?.get(KEY_SUBAGENT_TOOL_COUNT) as? JsonPrimitive)?.intOrNull
        val durationSeconds = (meta?.get(KEY_DURATION_S) as? JsonPrimitive)?.doubleOrNull
        val currentTool = meta?.string(KEY_SUBAGENT_CURRENT_TOOL)
        val currentPreview = meta?.string(KEY_SUBAGENT_CURRENT_PREVIEW)
        val summary = meta?.string(KEY_SUMMARY)
            ?: outputObj?.string("summary")
            ?: (tool.output as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val filesRead = (meta?.get(KEY_SUBAGENT_FILES_READ) as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
        val filesWritten = (meta?.get(KEY_SUBAGENT_FILES_WRITTEN) as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
        val outputTail = (meta?.get(KEY_SUBAGENT_OUTPUT_TAIL) as? JsonArray).orEmpty()
            .filterIsInstance<JsonObject>()
            .mapNotNull { row ->
                val t = row.string("tool") ?: return@mapNotNull null
                HermesSubagentTailEntry(
                    tool = t,
                    preview = row.string("preview").orEmpty(),
                    isError = (row["is_error"] as? JsonPrimitive)?.booleanOrNull == true,
                )
            }
        return HermesSubagentInfo(
            goal = goal,
            status = status,
            model = model,
            toolCount = toolCount,
            durationSeconds = durationSeconds,
            currentTool = currentTool,
            currentPreview = currentPreview,
            summary = summary,
            filesRead = filesRead,
            filesWritten = filesWritten,
            outputTail = outputTail,
            childSessionId = meta?.string(KEY_SUBAGENT_CHILD_SESSION),
        )
    }

    fun extractTurnCapabilities(parts: List<UIMessagePart>): List<HermesCapabilityItem> {
        val seen = linkedMapOf<String, HermesCapabilityItem>()
        for (part in parts) {
            if (part !is UIMessagePart.ServerTool) continue
            val kind = classifyToolKind(part.toolName, part.metadata)
            if (kind != HermesToolKind.SKILL && kind != HermesToolKind.MEMORY) continue
            val (headline, detail) = extractHeadline(part)
            val key = part.toolCallId.ifBlank { "${part.toolName}:${detail.orEmpty()}" }
            seen[key] = HermesCapabilityItem(
                id = key,
                kind = kind,
                title = detail?.takeIf { it.isNotBlank() } ?: headline,
                subtitle = if (detail.isNullOrBlank()) null else headline,
                status = part.status,
                tool = part,
            )
        }
        return seen.values.toList()
    }

    internal fun buildToolMetadata(
        toolName: String,
        input: JsonElement? = null,
        context: String? = null,
        summary: String? = null,
        durationSeconds: Double? = null,
        inlineDiff: String? = null,
        labels: JsonElement? = null,
        progressText: String? = null,
        clearProgress: Boolean = false,
    ): JsonObject? {
        val kind = classifyToolKind(toolName)
        val argSummary = extractArgSummary(toolName, input)
        val labelText = extractFirstLabelText(labels)
        return buildJsonObject {
            if (kind != HermesToolKind.GENERAL) put(KEY_KIND, kind.wireValue)
            context?.takeIf { it.isNotBlank() }?.let { put(KEY_CONTEXT, it) }
            summary?.takeIf { it.isNotBlank() }?.let { put(KEY_SUMMARY, it) }
            argSummary?.takeIf { it.isNotBlank() }?.let { put(KEY_ARG_SUMMARY, it) }
            labelText?.takeIf { it.isNotBlank() }?.let { put(KEY_LABEL, it) }
            durationSeconds?.takeIf { it.isFinite() && it >= 0.0 }?.let { put(KEY_DURATION_S, it) }
            inlineDiff?.takeIf { it.isNotBlank() }?.let { put(KEY_INLINE_DIFF, it) }
            when {
                clearProgress -> put(KEY_PROGRESS_TEXT, "")
                !progressText.isNullOrBlank() -> put(KEY_PROGRESS_TEXT, progressText)
            }
        }.takeIf { it.isNotEmpty() }
    }

    internal fun mergeMetadata(existing: JsonObject?, incoming: JsonObject?): JsonObject? {
        if (existing == null) return incoming
        if (incoming == null) return existing
        return JsonObject(existing + incoming)
    }

    private fun String.compactPreview(maxLen: Int = 72): String? {
        val singleLine = lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return null
        return if (singleLine.length <= maxLen) singleLine else singleLine.take(maxLen - 1) + "…"
    }
}

internal fun JsonElement?.nonNullOrNull(): JsonElement? = takeUnless { it == null || it == JsonNull }
