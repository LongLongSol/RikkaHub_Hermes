package me.rerere.ai.provider.providers.hermes

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Debug-only wire trace hook for recording redacted Hermes HTTP & WebSocket JSON-RPC events.
 * Always null (zero overhead) in release builds; wired by `HermesAuthDebugProvider` in debug builds.
 */
object HermesWireTrace {
    @Volatile
    var sink: ((JsonObject) -> Unit)? = null

    private val sensitiveKeyPattern = Regex(
        "(?i)(password|passwd|secret|token|ticket|authorization|cookie|api_?key|credential)",
    )
    private val bearerPattern = Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+")
    private const val MAX_STRING_LEN = 4096

    fun record(builder: JsonObjectBuilder.() -> Unit) {
        val active = sink ?: return
        runCatching {
            val raw = buildJsonObject {
                put("ts", System.currentTimeMillis())
                builder()
            }
            active(sanitizeObject(raw))
        }
    }

    internal fun sanitizeObject(obj: JsonObject): JsonObject = buildJsonObject {
        for ((key, value) in obj) {
            if (sensitiveKeyPattern.containsMatchIn(key)) {
                put(key, "[REDACTED]")
            } else {
                put(key, sanitizeElement(value))
            }
        }
    }

    private fun sanitizeElement(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> sanitizeObject(element)
        is JsonArray -> buildJsonArray {
            element.forEach { add(sanitizeElement(it)) }
        }
        is JsonPrimitive -> {
            if (!element.isString) {
                element
            } else {
                val scrubbed = bearerPattern.replace(element.content, "Bearer [REDACTED]")
                if (scrubbed.length > MAX_STRING_LEN) {
                    JsonPrimitive(scrubbed.take(MAX_STRING_LEN) + "…[truncated:${scrubbed.length}]")
                } else if (scrubbed !== element.content) {
                    JsonPrimitive(scrubbed)
                } else {
                    element
                }
            }
        }
    }
}
