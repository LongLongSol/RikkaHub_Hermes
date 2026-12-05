package me.rerere.rikkahub.ui.components.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.providers.hermes.HermesGateway

/** 提问卡片硬性过期时间：3 分钟 */
internal const val HERMES_QUESTION_TIMEOUT_MS: Long = HermesGateway.DEFAULT_CLARIFY_TIMEOUT_MS

internal data class HermesQuestionItem(
    val id: String,
    val text: String,
    val choices: List<String>,
    val multiSelect: Boolean,
)

internal enum class HermesQuestionAnswerStatus {
    ANSWERED,
    SKIPPED,
    UNANSWERED,
}

internal fun parseHermesQuestions(params: JsonObject): List<HermesQuestionItem> =
    (params["questions"] as? JsonArray).orEmpty().mapNotNull { value ->
        val json = value as? JsonObject ?: return@mapNotNull null
        val id = json.questionString("qid") ?: return@mapNotNull null
        val text = json.questionString("question") ?: return@mapNotNull null
        HermesQuestionItem(
            id = id,
            text = text,
            choices = json.questionChoices(),
            multiSelect = (json["multi_select"] as? JsonPrimitive)?.booleanOrNull == true,
        )
    }

/**
 * 顶部进度文案：
 * - 多题时返回 `"1/3"`、`"2/3"` 等；
 * - 单题（或空列表）返回 `null`，顶部不显示进度。
 */
internal fun formatQuestionProgress(currentIndex: Int, totalCount: Int): String? {
    if (totalCount <= 1) return null
    val clamped = currentIndex.coerceIn(0, totalCount - 1)
    return "${clamped + 1}/$totalCount"
}

/** 解析单题当前已选/已填的有效答案；未填写时返回 null。 */
internal fun resolveQuestionAnswer(
    question: HermesQuestionItem,
    selectedChoices: Set<String>,
    customText: String,
): String? {
    val trimmed = customText.trim().takeIf { it.isNotEmpty() }
    return when {
        question.choices.isEmpty() -> trimmed
        question.multiSelect -> {
            val orderedSelected = question.choices.filter { it in selectedChoices } +
                selectedChoices.filter { it !in question.choices }
            val combined = orderedSelected + listOfNotNull(trimmed)
            if (combined.isEmpty()) null else JsonArray(combined.map(::JsonPrimitive)).toString()
        }
        trimmed != null -> trimmed
        selectedChoices.isNotEmpty() -> selectedChoices.first()
        else -> null
    }
}

/** 当前题目是否可点「下一个」（已作答、已跳过或已被服务端锁定）。 */
internal fun canAdvanceQuestion(
    question: HermesQuestionItem,
    locked: JsonObject,
    selectedChoices: Set<String>,
    customText: String,
    skipped: Boolean,
): Boolean = question.id in locked ||
    skipped ||
    resolveQuestionAnswer(question, selectedChoices, customText) != null

/**
 * 构造正常提交载荷（`outcome = "submitted"`）：
 * - 已作答题：写入答案字符串（多选为 JSON 数组字符串）；
 * - 点 `×` 拒绝回答的题：写入显式 `null`（Hermes 协议将该题标为 `skipped`）。
 */
internal fun buildClarifySubmitPayload(
    questions: List<HermesQuestionItem>,
    locked: JsonObject,
    selections: Map<String, Set<String>>,
    textAnswers: Map<String, String>,
    skippedIds: Set<String>,
): JsonObject = buildJsonObject {
    put("answers", buildJsonObject {
        for (question in questions) {
            if (question.id in locked) continue
            if (question.id in skippedIds) {
                put(question.id, JsonNull)
                continue
            }
            val answer = resolveQuestionAnswer(
                question = question,
                selectedChoices = selections[question.id].orEmpty(),
                customText = textAnswers[question.id].orEmpty(),
            )
            put(question.id, answer?.let(::JsonPrimitive) ?: JsonNull)
        }
    })
    put("outcome", "submitted")
}

/**
 * 构造 3 分钟超时载荷（`outcome = "timed_out"`）：
 * - 已显式跳过（`×`）的题保留 `null`（`skipped`）；
 * - 此前已作答的题保留答案（`answered`）；
 * - 尚未作答的题从 `answers` 中省略，让 Hermes 服务端将其标记为 `unanswered`（未回答）。
 */
internal fun buildClarifyTimeoutPayload(
    questions: List<HermesQuestionItem>,
    locked: JsonObject,
    selections: Map<String, Set<String>>,
    textAnswers: Map<String, String>,
    skippedIds: Set<String>,
): JsonObject = buildJsonObject {
    put("answers", buildJsonObject {
        for (question in questions) {
            if (question.id in locked) continue
            if (question.id in skippedIds) {
                put(question.id, JsonNull)
                continue
            }
            val answer = resolveQuestionAnswer(
                question = question,
                selectedChoices = selections[question.id].orEmpty(),
                customText = textAnswers[question.id].orEmpty(),
            )
            if (answer != null) {
                put(question.id, JsonPrimitive(answer))
            }
        }
    })
    put("outcome", "timed_out")
}

internal fun isQuestionExpired(
    expiresAtEpochMs: Long?,
    nowEpochMs: Long,
    alreadyExpired: Boolean = false,
): Boolean = alreadyExpired || (expiresAtEpochMs != null && nowEpochMs >= expiresAtEpochMs)

internal fun remainingQuestionMs(
    expiresAtEpochMs: Long?,
    nowEpochMs: Long,
): Long = expiresAtEpochMs?.let { (it - nowEpochMs).coerceAtLeast(0L) } ?: HERMES_QUESTION_TIMEOUT_MS

internal fun resolveExpiredQuestionStatus(
    question: HermesQuestionItem,
    locked: JsonObject,
    expiredAnswers: JsonObject?,
): HermesQuestionAnswerStatus {
    if (question.id in locked) {
        return if (locked[question.id] == JsonNull) {
            HermesQuestionAnswerStatus.SKIPPED
        } else {
            HermesQuestionAnswerStatus.ANSWERED
        }
    }
    if (expiredAnswers == null || question.id !in expiredAnswers) {
        return HermesQuestionAnswerStatus.UNANSWERED
    }
    val value = expiredAnswers[question.id]
    return if (value == null || value == JsonNull || (value as? JsonPrimitive)?.contentOrNull.isNullOrBlank()) {
        HermesQuestionAnswerStatus.SKIPPED
    } else {
        HermesQuestionAnswerStatus.ANSWERED
    }
}

private fun JsonObject.questionString(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }

private fun JsonObject.questionChoices(): List<String> =
    (get("choices") as? JsonArray).orEmpty().mapNotNull {
        (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull?.takeIf { s -> s.isNotBlank() }
    }
