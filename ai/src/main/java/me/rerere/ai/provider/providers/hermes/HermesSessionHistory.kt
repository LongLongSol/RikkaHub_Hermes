package me.rerere.ai.provider.providers.hermes

import android.util.Log
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.HERMES_DISPLAY_KIND_HIDDEN
import me.rerere.ai.ui.HERMES_DISPLAY_KIND_MODEL_SWITCH
import me.rerere.ai.ui.HERMES_KNOWN_USER_DISPLAY_KINDS
import me.rerere.ai.ui.HERMES_SYSTEM_HINT_DISPLAY_KINDS
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

private const val TAG = "HermesSessionHistory"

/** Project the gateway's display history into the same parts used by the live stream. */
internal fun decodeHermesHistory(
    snapshot: JsonObject,
    sessionKey: String? = null,
    localAttachment: (String) -> UIMessagePart? = { null },
): List<UIMessage> {
    val running = (snapshot["running"] as? JsonPrimitive)?.booleanOrNull == true ||
        snapshot.string("status") in setOf("running", "active", "streaming", "in_progress")
    val rows = ((snapshot["display_messages"] as? JsonArray) ?: (snapshot["messages"] as? JsonArray))
        .orEmpty()
        .filterIsInstance<JsonObject>()
    return decodeHermesHistoryRows(
        rows = rows,
        running = running,
        inflight = snapshot["inflight"] as? JsonObject,
        partialText = snapshot.string("partial_text"),
        localAttachment = localAttachment,
        sessionKey = sessionKey,
    )
}

/**
 * 将 Hermes 原始消息行（来自 REST `/api/sessions/{id}/messages` 或 WS `session.resume`）
 * 投影为官方 [UIMessage] 列表，复用实时流相同的 part 类型与元数据。
 *
 * 当传入 [sessionKey] 时，会基于服务端行 `id` / `message_uid` 派生稳定可复现的 [UIMessage.id]，
 * 保证懒加载向上翻页 prepend 历史时，已有列表项的 Compose key 保持稳定不抖动。
 */
fun decodeHermesHistoryRows(
    rows: List<JsonObject>,
    running: Boolean = false,
    inflight: JsonObject? = null,
    partialText: String? = null,
    localAttachment: (String) -> UIMessagePart? = { null },
    sessionKey: String? = null,
): List<UIMessage> {
    val messages = mutableListOf<UIMessage>()
    val usedIds = HashSet<Uuid>()
    var lastAssistantRawText: String? = null

    fun nextStableId(role: String, anchor: String?): Uuid {
        if (sessionKey.isNullOrBlank() || anchor.isNullOrBlank()) return Uuid.random()
        var candidate = stableHermesUuid("hermes-msg:$sessionKey:$role:$anchor")
        var collision = 1
        while (!usedIds.add(candidate)) {
            candidate = stableHermesUuid("hermes-msg:$sessionKey:$role:$anchor#$collision")
            collision++
        }
        return candidate
    }

    fun appendAssistant(
        parts: List<UIMessagePart>,
        time: Instant,
        anchor: String?,
        rowId: Long?,
        displayKind: String? = null,
    ) {
        if (parts.isEmpty()) return
        val date = time.toLocalDateTime(TimeZone.currentSystemDefault())
        val last = messages.lastOrNull()
        if (last?.role == MessageRole.ASSISTANT) {
            val merged = last.parts.toMutableList()
            for (part in parts) {
                val index = if (part is UIMessagePart.ServerTool) {
                    merged.indexOfFirst { it is UIMessagePart.ServerTool && it.toolCallId == part.toolCallId }
                } else {
                    -1
                }
                if (index < 0) {
                    merged.add(part)
                } else {
                    val existing = merged[index] as UIMessagePart.ServerTool
                    val result = part as UIMessagePart.ServerTool
                    merged[index] = existing.copy(
                        input = result.input ?: existing.input,
                        output = result.output ?: existing.output,
                        status = result.status,
                        metadata = HermesToolMeta.mergeMetadata(existing.metadata, result.metadata),
                    )
                }
            }
            val mergedRowId = when {
                rowId == null -> last.serverRowId
                last.serverRowId == null -> rowId
                else -> maxOf(last.serverRowId, rowId)
            }
            messages[messages.lastIndex] = last.copy(
                parts = merged,
                finishedAt = date,
                serverRowId = mergedRowId,
                displayKind = displayKind ?: last.displayKind,
            )
        } else {
            messages.add(
                UIMessage(
                    id = nextStableId("assistant", anchor),
                    role = MessageRole.ASSISTANT,
                    parts = parts,
                    createdAt = date,
                    finishedAt = date,
                    serverRowId = rowId,
                    displayKind = displayKind,
                ),
            )
        }
    }

    for ((rowIndex, row) in rows.withIndex()) {
        val displayKind = row.extractDisplayKind()
        if (displayKind == HERMES_DISPLAY_KIND_HIDDEN) continue
        val time = (row["timestamp"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it > 0 }
            ?.let { Instant.fromEpochMilliseconds((it * 1000).toLong()) } ?: Clock.System.now()
        val rowId = row.extractServerRowId()
        val rowAnchor = (row["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: (row["row_id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: row.string("message_uid")
            ?: row.string("tool_call_id")
            ?: "${(row["timestamp"] as? JsonPrimitive)?.contentOrNull.orEmpty()}:$rowIndex"
        val displayContent = row["display_content"]?.historyText()?.takeIf { it.isNotEmpty() }
        val text = displayContent ?: row.string("text") ?: row["content"].historyText()
        when (row.string("role")) {
            "user" -> {
                val parts = if (displayKind != null && displayKind in HERMES_SYSTEM_HINT_DISPLAY_KINDS) {
                    systemHintHistoryParts(
                        displayKind = displayKind,
                        row = row,
                        fallbackText = text,
                    )
                } else {
                    if (displayKind != null && displayKind !in HERMES_KNOWN_USER_DISPLAY_KINDS) {
                        logUnknownDisplayKind(displayKind, rowId, source = "history")
                    }
                    userHistoryParts(row, text, displayContent, localAttachment)
                }
                if (parts.isNotEmpty()) {
                    lastAssistantRawText = null
                    messages.add(
                        UIMessage(
                            id = nextStableId("user", rowAnchor),
                            role = MessageRole.USER,
                            parts = parts,
                            createdAt = time.toLocalDateTime(TimeZone.currentSystemDefault()),
                            serverRowId = rowId,
                            displayKind = displayKind,
                        ),
                    )
                }
            }

            "assistant" -> {
                lastAssistantRawText = text.takeIf { it.isNotEmpty() }
                appendAssistant(
                    buildList {
                        val rawReasoning = row["reasoning"].historyText()
                            .ifEmpty { row["reasoning_content"].historyText() }
                            .ifEmpty { row["reasoning_details"].reasoningDetailsText() }
                        val split = splitLeakedThinkingText(text)
                        val reasoning = mergeReasoningSegments(rawReasoning, split.reasoning)
                        if (reasoning.isNotEmpty()) add(UIMessagePart.Reasoning(reasoning, time, time))
                        if (split.text.isNotEmpty()) add(UIMessagePart.Text(split.text))
                        val toolCalls = row["tool_calls"].asJsonArrayOrParsed()
                        for (call in toolCalls.filterIsInstance<JsonObject>()) {
                            val function = (call["function"] as? JsonObject) ?: call
                            val id = call.string("id") ?: continue
                            val name = function.string("name") ?: continue
                            val args = function["arguments"].historyValue()
                            add(
                                UIMessagePart.ServerTool(
                                    toolCallId = id,
                                    toolName = name,
                                    input = args,
                                    status = if (running) ServerToolStatus.IN_PROGRESS else ServerToolStatus.COMPLETED,
                                    metadata = HermesToolMeta.buildToolMetadata(
                                        toolName = name,
                                        input = args,
                                        labels = row["labels"].nonNullOrNull(),
                                    ),
                                ),
                            )
                        }
                    },
                    time,
                    rowAnchor,
                    rowId,
                    displayKind,
                )
            }

            "tool" -> {
                val toolName = row.string("name") ?: row.string("tool_name") ?: "tool"
                val input = row["args"].historyValue() ?: row["context"].historyValue()
                val output = row["result"].historyValue() ?: row["content"].historyValue()
                val metaObj = (row["tool_result_metadata"].historyValue() as? JsonObject)
                    ?: (row["display_metadata"].historyValue() as? JsonObject)
                val nestedMeta = metaObj?.get("tool_result_metadata")?.historyValue() as? JsonObject
                val outputObj = output as? JsonObject
                val failed = (row["is_error"] as? JsonPrimitive)?.booleanOrNull == true ||
                    (metaObj?.get("is_error") as? JsonPrimitive)?.booleanOrNull == true ||
                    (nestedMeta?.get("is_error") as? JsonPrimitive)?.booleanOrNull == true ||
                    row.string("status") in setOf("error", "failed") ||
                    outputObj?.get("error")?.let { it != JsonNull && it != JsonPrimitive(false) } == true ||
                    (outputObj?.get("exit_code") as? JsonPrimitive)?.longOrNull?.let { it != 0L } == true ||
                    (outputObj?.get("success") as? JsonPrimitive)?.booleanOrNull == false
                val durationSeconds = (row["duration_s"] as? JsonPrimitive)?.doubleOrNull
                    ?: (metaObj?.get("duration_s") as? JsonPrimitive)?.doubleOrNull
                    ?: (nestedMeta?.get("duration_s") as? JsonPrimitive)?.doubleOrNull
                val inlineDiff = row.string("inline_diff")
                    ?: metaObj?.string("inline_diff")
                    ?: nestedMeta?.string("inline_diff")
                val summary = row.string("summary")
                    ?: metaObj?.string("summary")
                    ?: nestedMeta?.string("summary")
                val context = row.string("context")
                    ?: metaObj?.string("context")
                val labels = row["labels"].nonNullOrNull()
                    ?: metaObj?.get("labels").nonNullOrNull()
                appendAssistant(
                    listOf(
                        UIMessagePart.ServerTool(
                            toolCallId = row.string("tool_call_id") ?: row.string("id") ?: Uuid.random().toString(),
                            toolName = toolName,
                            input = input,
                            output = output,
                            status = if (failed) ServerToolStatus.FAILED else ServerToolStatus.COMPLETED,
                            metadata = HermesToolMeta.buildToolMetadata(
                                toolName = toolName,
                                input = input,
                                context = context,
                                summary = summary,
                                durationSeconds = durationSeconds,
                                inlineDiff = inlineDiff,
                                labels = labels,
                            ),
                        ),
                    ),
                    time,
                    rowAnchor,
                    rowId,
                )
            }
        }
    }
    if (running) {
        val inflightDisplayKind = inflight?.extractDisplayKind()
        val inflightHidden = inflightDisplayKind == HERMES_DISPLAY_KIND_HIDDEN
        val user = inflight?.string("user").takeUnless { inflightHidden }
        val inflightDisplayText = inflight?.extractDisplayMetadata().extractDisplayText()
            ?: inflight?.string("display_text")?.trim()?.takeIf { it.isNotEmpty() }
        val inflightUserRowId = (inflight?.get("user_row_id") as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L }
        val lastUser = messages.lastOrNull { it.role == MessageRole.USER }
        if (!inflightHidden && (user != null || inflightDisplayText != null)) {
            val parts = if (inflightDisplayKind != null && inflightDisplayKind in HERMES_SYSTEM_HINT_DISPLAY_KINDS) {
                systemHintHistoryParts(
                    displayKind = inflightDisplayKind,
                    row = inflight,
                    fallbackText = user.orEmpty(),
                )
            } else {
                if (inflightDisplayKind != null && inflightDisplayKind !in HERMES_KNOWN_USER_DISPLAY_KINDS) {
                    logUnknownDisplayKind(inflightDisplayKind, inflightUserRowId, source = "inflight")
                }
                userHistoryParts(null, user.orEmpty(), null, localAttachment)
            }
            val inflightText = parts.filterIsInstance<UIMessagePart.Text>()
            val matchesLastUser = lastUser != null && (
                (inflightUserRowId != null && lastUser.serverRowId == inflightUserRowId) ||
                    (lastUser.parts == parts && lastUser.displayKind == inflightDisplayKind) ||
                    (inflightText.isNotEmpty() &&
                        lastUser.parts.filterIsInstance<UIMessagePart.Text>() == inflightText &&
                        lastUser.displayKind == inflightDisplayKind)
                )
            if (!matchesLastUser && parts.isNotEmpty()) {
                messages.add(
                    UIMessage(
                        role = MessageRole.USER,
                        parts = parts,
                        serverRowId = inflightUserRowId,
                        displayKind = inflightDisplayKind,
                    ),
                )
            }
        }
        val partial = inflight?.string("assistant") ?: partialText
        val last = messages.lastOrNull()
        val now = Clock.System.now()
        val partialParts = partial?.let { rawPartial ->
            buildList {
                val split = splitLeakedThinkingText(rawPartial)
                if (split.reasoning.isNotEmpty()) add(UIMessagePart.Reasoning(split.reasoning, now, now))
                if (split.text.isNotEmpty()) add(UIMessagePart.Text(split.text))
            }
        }.orEmpty()
        if (last?.role == MessageRole.ASSISTANT && (user != null || messages.lastIndex > messages.indexOfLast { it.role == MessageRole.USER })) {
            val parts = if (partial == null || last.toText() == partial || lastAssistantRawText == partial) {
                last.parts
            } else {
                val nonTextParts = last.parts.filterNot { it is UIMessagePart.Text }
                val firstPartialReasoning = (partialParts.firstOrNull() as? UIMessagePart.Reasoning)?.reasoning
                val trailingReasoning = (nonTextParts.lastOrNull() as? UIMessagePart.Reasoning)?.reasoning
                val dedupedPartialParts = if (firstPartialReasoning != null && firstPartialReasoning == trailingReasoning) {
                    partialParts.drop(1)
                } else {
                    partialParts
                }
                nonTextParts + dedupedPartialParts
            }
            messages[messages.lastIndex] = last.copy(parts = parts, finishedAt = null)
        } else {
            messages.add(UIMessage(role = MessageRole.ASSISTANT, parts = partialParts))
        }
    }
    return messages
}

private fun JsonObject.extractServerRowId(): Long? =
    ((get("row_id") as? JsonPrimitive)?.longOrNull
        ?: (get("_row_id") as? JsonPrimitive)?.longOrNull
        ?: (get("id") as? JsonPrimitive)?.longOrNull)
        ?.takeIf { it > 0L }

private fun JsonObject.extractDisplayKind(): String? =
    string("display_kind")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

private fun JsonObject.extractDisplayMetadata(): JsonObject? =
    get("display_metadata").historyValue() as? JsonObject

private fun JsonObject?.extractDisplayText(): String? =
    this?.string("display_text")?.trim()?.takeIf { it.isNotEmpty() }

private fun logUnknownDisplayKind(displayKind: String, rowId: Long?, source: String) {
    runCatching {
        Log.d(
            TAG,
            "Unknown Hermes user display_kind='$displayKind' (source=$source, rowId=$rowId); falling back to normal user message",
        )
    }
}

private fun systemHintHistoryParts(
    displayKind: String?,
    row: JsonObject?,
    fallbackText: String,
): List<UIMessagePart> {
    val meta = row?.extractDisplayMetadata()
    val displayText = meta.extractDisplayText()
        ?: row?.string("display_text")?.trim()?.takeIf { it.isNotEmpty() }
    val resolved = displayText
        ?: fallbackText.trim().takeIf { it.isNotEmpty() }
        ?: if (displayKind == HERMES_DISPLAY_KIND_MODEL_SWITCH) {
            meta?.string("model")?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    return listOfNotNull(resolved?.let { UIMessagePart.Text(it) })
}

private fun stableHermesUuid(seed: String): Uuid =
    Uuid.parse(UUID.nameUUIDFromBytes(seed.toByteArray(Charsets.UTF_8)).toString())

// Same leading vision notes and trailing native image hints as Hermes ui-tui/src/lib/imageNotes.ts.
private val visionNote = Regex("""^\[The user (?:sent|attached) an image[\s\S]*?image_url: ([^\n]+?)(?: ~)?\](?:\n\n|$)""")
private val nativeHint = Regex("""\[Image attached(?: at)?: ([^\n]+)]""")
private val nativeHints = Regex("""\n\n((?:\[Image attached(?: at)?: [^\n]+]\n?)+)$""")

private fun userHistoryParts(
    row: JsonObject?,
    text: String,
    displayContent: String?,
    localAttachment: (String) -> UIMessagePart?,
): List<UIMessagePart> {
    val inlineImages = (row?.get("content") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        .filter { it.string("type") in setOf("image_url", "input_image", "image") }
        .mapNotNull { part ->
            val url = (part["image_url"] as? JsonObject)?.string("url")
                ?: part.string("image_url") ?: part.string("url")
            url?.takeIf { it.startsWith("data:image/") && it.substringAfter(";base64,", "").isNotBlank() }
        }
    var displayText = if (displayContent == null && row?.string("text") == null && row?.get("content") is JsonArray) {
        (row["content"] as JsonArray).filterIsInstance<JsonObject>()
            .filter { it.string("type") in setOf(null, "text", "input_text") }
            .joinToString("") { it.historyText() }
    } else {
        text
    }
    val body = mutableListOf<String>()
    val attachments = mutableListOf<UIMessagePart>()
    val imageRefs = mutableListOf<String>()
    while (true) {
        val note = visionNote.find(displayText) ?: break
        imageRefs.add(note.groupValues[1].trim())
        displayText = displayText.drop(note.value.length)
    }
    if (imageRefs.isEmpty()) {
        nativeHints.find(displayText)?.let { hints ->
            imageRefs.addAll(nativeHint.findAll(hints.groupValues[1]).map { it.groupValues[1].trim() })
            displayText = displayText.substring(0, hints.range.first)
        }
    }
    var imageIndex = 0
    fun appendImage(value: String) {
        val local = localAttachment(value) as? UIMessagePart.Image
        val inline = inlineImages.getOrNull(imageIndex++)?.let { UIMessagePart.Image(it) }
        val image = local ?: inline
        if (image != null) attachments.add(image)
        else body.add("图片附件：${value.substringAfterLast('/').ifBlank { value }}")
    }
    imageRefs.forEach(::appendImage)
    for (line in displayText.lines()) {
        val directive = line.substringBefore(':')
        val value = line.substringAfter(':', "").referenceValue()
        if (directive !in setOf("@image", "@file") || value.isBlank()) {
            body.add(line)
            continue
        }
        if (directive == "@image") {
            appendImage(value)
        } else {
            val name = value.substringAfterLast('/').ifBlank { value }
            val mime = if (name.endsWith(".pdf", true)) "application/pdf" else "application/octet-stream"
            attachments.add(localAttachment(value) as? UIMessagePart.Document ?: UIMessagePart.Document("", name, mime))
        }
    }
    if (imageIndex == 0) {
        attachments.addAll(inlineImages.map { UIMessagePart.Image(it) })
    }
    return listOfNotNull(body.joinToString("\n").trim().takeIf(String::isNotEmpty)?.let { UIMessagePart.Text(it) }) + attachments
}

private fun JsonElement?.historyText(): String = when (this) {
    is JsonPrimitive -> contentOrNull.orEmpty()
    is JsonArray -> joinToString("") { it.historyText() }
    is JsonObject -> string("text") ?: string("content") ?: string("summary").orEmpty()
    else -> ""
}

private fun JsonElement?.historyValue(): JsonElement? = when {
    this == null || this == JsonNull -> null
    this is JsonPrimitive && isString -> runCatching { Json.parseToJsonElement(content) }.getOrNull()
        ?.takeIf { it is JsonObject || it is JsonArray } ?: this
    else -> this
}

private fun JsonElement?.asJsonArrayOrParsed(): List<JsonElement> = when (this) {
    is JsonArray -> this
    is JsonPrimitive -> if (isString) {
        runCatching { Json.parseToJsonElement(content) as? JsonArray }.getOrNull().orEmpty()
    } else {
        emptyList()
    }
    else -> emptyList()
}

private fun JsonElement?.reasoningDetailsText(): String = when (this) {
    null, JsonNull -> ""
    is JsonPrimitive -> if (isString) {
        val trimmed = content.trim()
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            runCatching { Json.parseToJsonElement(trimmed) }.getOrNull()?.historyText().orEmpty()
        } else {
            content
        }
    } else {
        contentOrNull.orEmpty()
    }
    else -> historyText()
}
