package me.rerere.ai.provider.providers.hermes

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt

data class HermesSessionMetrics(
    val model: String? = null,
    val provider: String? = null,
    val profileName: String? = null,
    val contextUsed: Int? = null,
    val contextMax: Int? = null,
    val contextPercent: Int? = null,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val reasoningTokens: Long? = null,
    val totalTokens: Long? = null,
    val apiCalls: Int? = null,
    val cacheHitPct: Int? = null,
    val costUsd: Double? = null,
    val avgTps: Double? = null,
    val cwd: String? = null,
    val branch: String? = null,
) {
    val effectiveContextPercent: Int?
        get() = contextPercent ?: run {
            val used = contextUsed ?: return@run null
            val max = contextMax?.takeIf { it > 0 } ?: return@run null
            ((used.toDouble() / max.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        }

    val hasAnyInfo: Boolean
        get() = !model.isNullOrBlank() ||
            contextUsed != null ||
            contextPercent != null ||
            totalTokens != null ||
            inputTokens != null ||
            outputTokens != null ||
            !cwd.isNullOrBlank()

    companion object {
        fun formatTokens(count: Long): String = when {
            count >= 1_000_000L -> String.format(Locale.US, "%.1fM", count / 1_000_000.0)
            count >= 1_000L -> String.format(Locale.US, "%.1fk", count / 1_000.0)
            else -> count.toString()
        }

        fun formatCost(costUsd: Double): String = when {
            costUsd < 0.0001 -> "$0.00"
            costUsd < 0.01 -> String.format(Locale.US, "$%.4f", costUsd)
            else -> String.format(Locale.US, "$%.3f", costUsd)
        }
    }
}

enum class HermesTodoStatus(val wireValue: String) {
    PENDING("pending"),
    IN_PROGRESS("in_progress"),
    COMPLETED("completed"),
    CANCELLED("cancelled"),
    ;

    companion object {
        fun fromWire(raw: String?): HermesTodoStatus =
            entries.firstOrNull { it.wireValue == raw?.trim()?.lowercase() } ?: PENDING
    }
}

data class HermesTodoItem(
    val id: String,
    val content: String,
    val status: HermesTodoStatus,
    val parent: String? = null,
)

data class HermesTodoState(
    val items: List<HermesTodoItem>,
    val revision: Int,
) {
    val completedCount: Int get() = items.count { it.status == HermesTodoStatus.COMPLETED }
    val activeItem: HermesTodoItem? get() = items.firstOrNull { it.status == HermesTodoStatus.IN_PROGRESS }
    val isEmpty: Boolean get() = items.isEmpty()
}

data class HermesProfileSummary(
    val name: String,
    val displayName: String = "",
    val description: String = "",
    val isDefault: Boolean = false,
    val model: String = "",
    val provider: String = "",
) {
    val label: String get() = displayName.ifBlank { name }
}

enum class HermesProcessStatus(val wireValue: String) {
    RUNNING("running"),
    EXITED("exited"),
}

/** A null status means unknown. rawStatus retains the server's spelling for display or diagnosis. */
@Suppress("PropertyName", "ktlint:standard:property-naming")
data class HermesProcess(
    val session_id: String,
    val command: String,
    val cwd: String?,
    val pid: Int?,
    val owner_task_id: String?,
    val started_at: String?,
    val uptime_seconds: Long?,
    val status: HermesProcessStatus?,
    val output_preview: String?,
    val output_tail: String?,
    val rawStatus: String?,
)

internal fun parseHermesProcesses(result: JsonObject): List<HermesProcess> {
    val processes = result["processes"] as? JsonArray
        ?: throw IOException("Hermes process.list 响应缺少 processes 数组")
    return processes.map { item ->
        val row = item as? JsonObject ?: throw IOException("Hermes process.list 记录格式无效")
        val id = row.processText("session_id")?.takeIf { it.isNotBlank() }
            ?: throw IOException("Hermes process.list 记录缺少 session_id")
        val rawStatus = row.processText("status")
        HermesProcess(
            session_id = id,
            command = row.processText("command").orEmpty(),
            cwd = row.processText("cwd"),
            pid = row.intField("pid"),
            owner_task_id = row.processText("owner_task_id"),
            started_at = row.processText("started_at"),
            uptime_seconds = row.longField("uptime_seconds"),
            status = HermesProcessStatus.entries.firstOrNull { it.wireValue == rawStatus },
            output_preview = row.processText("output_preview"),
            output_tail = row.processText("output_tail"),
            rawStatus = rawStatus,
        )
    }
}

private fun JsonObject.processText(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal fun mergeHermesSessionMetrics(
    existing: HermesSessionMetrics?,
    payload: JsonObject?,
): HermesSessionMetrics? {
    if (payload == null) return existing
    val usage = payload["usage"] as? JsonObject

    val model = usage?.string("model")
        ?: payload.string("model")
        ?: existing?.model
    val provider = payload.string("provider") ?: existing?.provider
    val profileName = payload.string("profile_name") ?: existing?.profileName

    val contextUsed = usage.intField("context_used")
        ?: payload.intField("context_used")
        ?: payload.intField("context_tokens")
        ?: existing?.contextUsed
    val contextMax = usage.intField("context_max")
        ?: payload.intField("context_max")
        ?: payload.intField("context_length")
        ?: payload.intField("config_context_length")
        ?: existing?.contextMax
    val contextPercent = usage.intField("context_percent")
        ?: payload.intField("context_percent")
        ?: existing?.contextPercent

    val inputTokens = usage.longField("input")
        ?: usage.longField("prompt")
        ?: payload.longField("input_tokens")
        ?: payload.longField("prompt_tokens")
        ?: payload.longField("input")
        ?: existing?.inputTokens
    val outputTokens = usage.longField("output")
        ?: usage.longField("completion")
        ?: payload.longField("output_tokens")
        ?: payload.longField("completion_tokens")
        ?: payload.longField("output")
        ?: existing?.outputTokens
    val reasoningTokens = usage.longField("reasoning")
        ?: payload.longField("reasoning_tokens")
        ?: payload.longField("reasoning")
        ?: existing?.reasoningTokens
    val totalTokens = usage.longField("total")
        ?: payload.longField("total_tokens")
        ?: payload.longField("total")
        ?: if (inputTokens != null || outputTokens != null) {
            (inputTokens ?: 0L) + (outputTokens ?: 0L)
        } else {
            existing?.totalTokens
        }
    val apiCalls = usage.intField("calls")
        ?: payload.intField("api_calls")
        ?: payload.intField("calls")
        ?: existing?.apiCalls
    val cacheHitPct = usage.intField("cache_hit_pct")
        ?: payload.intField("cache_hit_pct")
        ?: existing?.cacheHitPct
    val costUsd = usage.doubleField("cost_usd")
        ?: payload.doubleField("cost_usd")
        ?: existing?.costUsd
    val avgTps = usage.doubleField("avg_tps")
        ?: payload.doubleField("tokens_per_s")
        ?: payload.doubleField("avg_tps")
        ?: existing?.avgTps
    val cwd = payload.string("cwd") ?: existing?.cwd
    val branch = payload.string("branch") ?: existing?.branch

    val merged = HermesSessionMetrics(
        model = model,
        provider = provider,
        profileName = profileName,
        contextUsed = contextUsed,
        contextMax = contextMax,
        contextPercent = contextPercent,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        reasoningTokens = reasoningTokens,
        totalTokens = totalTokens,
        apiCalls = apiCalls,
        cacheHitPct = cacheHitPct,
        costUsd = costUsd,
        avgTps = avgTps,
        cwd = cwd,
        branch = branch,
    )
    return if (merged.hasAnyInfo) merged else existing
}

internal fun mergeHermesTodoState(
    existing: HermesTodoState?,
    payload: JsonObject?,
): HermesTodoState? {
    if (payload == null) return existing
    val rawTodos = payload["todos"] as? JsonArray ?: return existing
    val revision = (payload["revision"] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0) ?: 0
    if (existing != null && revision > 0 && revision < existing.revision) {
        return existing
    }
    if (rawTodos.isEmpty()) {
        return if (revision >= 1) null else existing
    }
    val items = rawTodos.filterIsInstance<JsonObject>().mapIndexedNotNull { idx, row ->
        val content = row.string("content")?.trim() ?: return@mapIndexedNotNull null
        val id = row.string("id") ?: "todo-$idx"
        val status = HermesTodoStatus.fromWire(row.string("status"))
        val parent = row.string("parent")
        HermesTodoItem(id = id, content = content, status = status, parent = parent)
    }
    if (items.isEmpty()) {
        return if (revision >= 1) null else existing
    }
    return HermesTodoState(items = items, revision = maxOf(revision, existing?.revision ?: 0))
}

internal fun parseHermesProfiles(result: JsonObject): List<HermesProfileSummary> {
    val arr = result["profiles"] as? JsonArray ?: return emptyList()
    return arr.filterIsInstance<JsonObject>().mapNotNull { row ->
        val name = row.string("name") ?: return@mapNotNull null
        HermesProfileSummary(
            name = name,
            displayName = row.string("display_name").orEmpty(),
            description = row.string("description").orEmpty(),
            isDefault = (row["is_default"] as? JsonPrimitive)?.booleanOrNull == true,
            model = row.string("model").orEmpty(),
            provider = row.string("provider").orEmpty(),
        )
    }
}

private fun JsonObject?.intField(key: String): Int? =
    (this?.get(key) as? JsonPrimitive)?.intOrNull

private fun JsonObject?.longField(key: String): Long? =
    (this?.get(key) as? JsonPrimitive)?.longOrNull

private fun JsonObject?.doubleField(key: String): Double? =
    (this?.get(key) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
