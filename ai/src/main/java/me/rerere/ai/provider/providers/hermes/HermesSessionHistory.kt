package me.rerere.ai.provider.providers.hermes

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
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Project the gateway's display history into the same parts used by the live stream. */
internal fun decodeHermesHistory(snapshot: JsonObject): List<UIMessage> {
    val messages = mutableListOf<UIMessage>()
    val running = (snapshot["running"] as? JsonPrimitive)?.booleanOrNull == true ||
        snapshot.string("status") in setOf("running", "active", "streaming", "in_progress")

    fun appendAssistant(parts: List<UIMessagePart>, time: Instant) {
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
                    )
                }
            }
            messages[messages.lastIndex] = last.copy(parts = merged, finishedAt = date)
        } else {
            messages.add(UIMessage(role = MessageRole.ASSISTANT, parts = parts, createdAt = date, finishedAt = date))
        }
    }

    val rows = (snapshot["display_messages"] as? JsonArray) ?: (snapshot["messages"] as? JsonArray)
    for (row in rows.orEmpty().filterIsInstance<JsonObject>()) {
        val time = (row["timestamp"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it > 0 }
            ?.let { Instant.fromEpochMilliseconds((it * 1000).toLong()) } ?: Clock.System.now()
        val text = row.string("text") ?: row["content"].historyText()
        when (row.string("role")) {
            "user" -> if (text.isNotEmpty()) {
                messages.add(UIMessage(
                    role = MessageRole.USER,
                    parts = listOf(UIMessagePart.Text(text)),
                    createdAt = time.toLocalDateTime(TimeZone.currentSystemDefault()),
                ))
            }

            "assistant" -> appendAssistant(buildList {
                val reasoning = row["reasoning"].historyText()
                    .ifEmpty { row["reasoning_content"].historyText() }
                    .ifEmpty { row["reasoning_details"].historyText() }
                if (reasoning.isNotEmpty()) add(UIMessagePart.Reasoning(reasoning, time, time))
                if (text.isNotEmpty()) add(UIMessagePart.Text(text))
                for (call in (row["tool_calls"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                    val function = (call["function"] as? JsonObject) ?: call
                    val id = call.string("id") ?: continue
                    val name = function.string("name") ?: continue
                    add(UIMessagePart.ServerTool(
                        toolCallId = id,
                        toolName = name,
                        input = function["arguments"].historyValue(),
                        status = if (running) ServerToolStatus.IN_PROGRESS else ServerToolStatus.COMPLETED,
                    ))
                }
            }, time)

            "tool" -> {
                val input = row["args"].historyValue() ?: row["context"].historyValue()
                val output = row["result"].historyValue() ?: row["content"].historyValue()
                val failed = (row["is_error"] as? JsonPrimitive)?.booleanOrNull == true ||
                    row.string("status") in setOf("error", "failed") ||
                    (output as? JsonObject)?.get("error")?.let { it != JsonNull && it != JsonPrimitive(false) } == true
                appendAssistant(listOf(UIMessagePart.ServerTool(
                    toolCallId = row.string("tool_call_id") ?: row.string("id") ?: Uuid.random().toString(),
                    toolName = row.string("name") ?: row.string("tool_name") ?: "tool",
                    input = input,
                    output = output,
                    status = if (failed) ServerToolStatus.FAILED else ServerToolStatus.COMPLETED,
                )), time)
            }
        }
    }
    if (running) {
        val inflight = snapshot["inflight"] as? JsonObject
        val user = inflight?.string("user")
        val lastUser = messages.lastOrNull { it.role == MessageRole.USER }
        if (user != null && lastUser?.toText()?.trim() != user.trim()) {
            messages.add(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text(user))))
        }
        val partial = inflight?.string("assistant") ?: snapshot.string("partial_text")
        val last = messages.lastOrNull()
        val partialParts = listOfNotNull(partial?.let { UIMessagePart.Text(it) })
        if (last?.role == MessageRole.ASSISTANT && (user != null || messages.lastIndex > messages.indexOfLast { it.role == MessageRole.USER })) {
            val parts = if (partial == null || last.toText() == partial) last.parts
            else last.parts.filterNot { it is UIMessagePart.Text } + partialParts
            messages[messages.lastIndex] = last.copy(parts = parts, finishedAt = null)
        } else {
            messages.add(UIMessage(role = MessageRole.ASSISTANT, parts = partialParts))
        }
    }
    return messages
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
