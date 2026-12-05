package me.rerere.rikkahub.ui.components.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesQuestionCarouselTest {

    private val threeQuestions = listOf(
        HermesQuestionItem(id = "q0", text = "选择目标环境", choices = listOf("开发", "生产"), multiSelect = false),
        HermesQuestionItem(id = "q1", text = "补充说明", choices = emptyList(), multiSelect = false),
        HermesQuestionItem(id = "q2", text = "需要启用哪些模块", choices = listOf("日志", "监控", "告警"), multiSelect = true),
    )

    @Test
    fun `progress text hides for single question and formats 1-based fraction for batch`() {
        assertNull(formatQuestionProgress(currentIndex = 0, totalCount = 0))
        assertNull(formatQuestionProgress(currentIndex = 0, totalCount = 1))

        assertEquals("1/3", formatQuestionProgress(currentIndex = 0, totalCount = 3))
        assertEquals("2/3", formatQuestionProgress(currentIndex = 1, totalCount = 3))
        assertEquals("3/3", formatQuestionProgress(currentIndex = 2, totalCount = 3))
        assertEquals("1/3", formatQuestionProgress(currentIndex = -1, totalCount = 3))
        assertEquals("3/3", formatQuestionProgress(currentIndex = 9, totalCount = 3))
    }

    @Test
    fun `single question skip sends explicit null with submitted outcome`() {
        val single = listOf(threeQuestions.first())
        val payload = buildClarifySubmitPayload(
            questions = single,
            locked = JsonObject(emptyMap()),
            selections = emptyMap(),
            textAnswers = emptyMap(),
            skippedIds = setOf("q0"),
        )

        assertEquals("submitted", payload["outcome"]?.jsonPrimitive?.content)
        val answers = payload["answers"]!!.jsonObject
        assertTrue("q0" in answers)
        assertEquals(JsonNull, answers["q0"])
    }

    @Test
    fun `multi question batch preserves answered, skipped, and multi-select values`() {
        val payload = buildClarifySubmitPayload(
            questions = threeQuestions,
            locked = JsonObject(emptyMap()),
            selections = mapOf(
                "q0" to setOf("生产"),
                "q2" to setOf("告警", "日志"),
            ),
            textAnswers = mapOf(
                "q1" to "忽略的旧草稿",
                "q2" to "审计",
            ),
            skippedIds = setOf("q1"),
        )

        assertEquals("submitted", payload["outcome"]?.jsonPrimitive?.content)
        val answers = payload["answers"]!!.jsonObject
        assertEquals("生产", answers["q0"]?.jsonPrimitive?.content)
        assertEquals(JsonNull, answers["q1"])
        // 多选按选项原序 + 自定义输入拼成 JSON 数组字符串
        assertEquals("""["日志","告警","审计"]""", answers["q2"]?.jsonPrimitive?.content)
    }

    @Test
    fun `canAdvanceQuestion requires answer, skip, or server lock`() {
        val q0 = threeQuestions[0]
        val emptyLock = JsonObject(emptyMap())
        assertFalse(canAdvanceQuestion(q0, emptyLock, emptySet(), "   ", skipped = false))
        assertTrue(canAdvanceQuestion(q0, emptyLock, setOf("开发"), "", skipped = false))
        assertTrue(canAdvanceQuestion(q0, emptyLock, emptySet(), "自定义方案", skipped = false))
        assertTrue(canAdvanceQuestion(q0, emptyLock, emptySet(), "", skipped = true))
        assertTrue(
            canAdvanceQuestion(
                question = q0,
                locked = buildJsonObject { put("q0", "已锁定") },
                selectedChoices = emptySet(),
                customText = "",
                skipped = false,
            ),
        )
    }

    @Test
    fun `timeout constant is 3 minutes and expiry predicates evaluate boundary accurately`() {
        assertEquals(180_000L, HERMES_QUESTION_TIMEOUT_MS)

        val created = 1_000_000L
        val expiresAt = created + HERMES_QUESTION_TIMEOUT_MS
        assertFalse(isQuestionExpired(expiresAt, nowEpochMs = expiresAt - 1L))
        assertEquals(1L, remainingQuestionMs(expiresAt, nowEpochMs = expiresAt - 1L))

        assertTrue(isQuestionExpired(expiresAt, nowEpochMs = expiresAt))
        assertTrue(isQuestionExpired(expiresAt, nowEpochMs = expiresAt + 5_000L))
        assertEquals(0L, remainingQuestionMs(expiresAt, nowEpochMs = expiresAt + 5_000L))
        assertTrue(isQuestionExpired(expiresAtEpochMs = null, nowEpochMs = created, alreadyExpired = true))
    }

    @Test
    fun `timeout payload omits unanswered questions and preserves answered or skipped ones`() {
        val payload = buildClarifyTimeoutPayload(
            questions = threeQuestions,
            locked = JsonObject(emptyMap()),
            selections = mapOf("q0" to setOf("开发")),
            textAnswers = emptyMap(),
            skippedIds = setOf("q1"),
        )

        assertEquals("timed_out", payload["outcome"]?.jsonPrimitive?.content)
        val answers = payload["answers"]!!.jsonObject
        assertEquals("开发", answers["q0"]?.jsonPrimitive?.content)
        assertEquals(JsonNull, answers["q1"])
        // q2 未作答也未跳过 -> 必须从 answers 中省略，让服务端标为 unanswered
        assertFalse("q2" in answers)

        assertEquals(
            HermesQuestionAnswerStatus.ANSWERED,
            resolveExpiredQuestionStatus(threeQuestions[0], JsonObject(emptyMap()), answers),
        )
        assertEquals(
            HermesQuestionAnswerStatus.SKIPPED,
            resolveExpiredQuestionStatus(threeQuestions[1], JsonObject(emptyMap()), answers),
        )
        assertEquals(
            HermesQuestionAnswerStatus.UNANSWERED,
            resolveExpiredQuestionStatus(threeQuestions[2], JsonObject(emptyMap()), answers),
        )
    }

    @Test
    fun `parseHermesQuestions parses choices and multi_select cleanly`() {
        val params = buildJsonObject {
            put(
                "questions",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("qid", "q0")
                            put("question", "单选问题")
                            put("choices", JsonArray(listOf(JsonPrimitive("A"), JsonPrimitive("B"))))
                            put("multi_select", false)
                        },
                        buildJsonObject {
                            put("qid", "q1")
                            put("question", "开放问题")
                        },
                    ),
                ),
            )
        }
        val parsed = parseHermesQuestions(params)
        assertEquals(2, parsed.size)
        assertEquals("q0", parsed[0].id)
        assertEquals(listOf("A", "B"), parsed[0].choices)
        assertFalse(parsed[0].multiSelect)
        assertEquals("q1", parsed[1].id)
        assertTrue(parsed[1].choices.isEmpty())
    }
}
