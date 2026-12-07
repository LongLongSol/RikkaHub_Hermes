package me.rerere.rikkahub.ui.components.ai

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAnswerResult
import me.rerere.ai.provider.providers.hermes.HermesAsk
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.ai.provider.providers.hermes.HermesProvider
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.rikkahub.R

/** 提问卡片内容区固定高度：确保同批多题轮播与单题/过期态卡片尺寸一致，不随文案长短跳动 */
private val QUESTION_CARD_BODY_HEIGHT = 212.dp
private const val QUESTION_SLIDE_DURATION_MS = 260

@Composable
fun HermesRequestPanel(provider: ProviderSetting.Hermes, conversationId: String) {
    val connectionKey = remember(provider.id, provider.baseUrl, provider.apiKey) {
        HermesProvider.connectionKey(provider)
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pending by HermesGateway.pending.collectAsStateWithLifecycle()
    val asks = pending.values.filter { it.conversationId == conversationId && it.connectionKey == connectionKey }
    if (asks.isEmpty()) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 360.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        asks.forEach { ask ->
            key(ask.id, ask.expired) {
                if (ask.isApproval) {
                    ApprovalRequestCard(ask) { result, onFinished ->
                        submitHermesAsk(scope, context, ask, result, onFinished)
                    }
                } else {
                    QuestionCarouselCard(
                        ask = ask,
                        onSubmit = { result, onFinished ->
                            submitHermesAsk(scope, context, ask, result, onFinished)
                        },
                        onExpire = { timeoutPayload ->
                            scope.launch {
                                runCatching { ask.answer(timeoutPayload) }
                            }
                        },
                    )
                }
            }
        }
    }
}

private fun submitHermesAsk(
    scope: kotlinx.coroutines.CoroutineScope,
    context: android.content.Context,
    ask: HermesAsk,
    result: JsonObject,
    onFinished: () -> Unit,
) {
    scope.launch(start = if (ask.isApproval) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) {
        try {
            when (val outcome = ask.answer(result)) {
                HermesAnswerResult.Confirmed, HermesAnswerResult.Submitted -> Unit
                HermesAnswerResult.SendFailed ->
                    Toast.makeText(context, R.string.hermes_approval_send_failed, Toast.LENGTH_SHORT).show()

                HermesAnswerResult.HandledElsewhere ->
                    Toast.makeText(context, "已在其他客户端处理", Toast.LENGTH_SHORT).show()
                is HermesAnswerResult.Cancelled ->
                    Toast.makeText(context, outcome.summary, Toast.LENGTH_SHORT).show()
                is HermesAnswerResult.Unconfirmed -> if (ask.isApproval) {
                    Unit
                } else {
                    Toast.makeText(context, outcome.message, Toast.LENGTH_SHORT).show()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Toast.makeText(context, e.message ?: "发送失败，请重试", Toast.LENGTH_SHORT).show()
        } finally {
            onFinished()
        }
    }
}

@Composable
private fun ApprovalRequestCard(ask: HermesAsk, answer: (JsonObject, () -> Unit) -> Unit) {
    var submitted by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(ask) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "需要审批",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            val submit: (JsonObject) -> Unit = { result ->
                if (!submitted) {
                    submitted = true
                    answer(result) { submitted = false }
                }
            }
            ApprovalRequest(ask, !submitted, submit)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionCarouselCard(
    ask: HermesAsk,
    onSubmit: (JsonObject, () -> Unit) -> Unit,
    onExpire: (JsonObject) -> Unit,
) {
    val questions = remember(ask.params) { parseHermesQuestions(ask.params) }
    val locked = remember(ask.params) { ask.params["answers"] as? JsonObject ?: JsonObject(emptyMap()) }

    var currentIndex by remember(ask.id) { mutableIntStateOf(0) }
    var textAnswers by remember(ask.id) { mutableStateOf(emptyMap<String, String>()) }
    var selections by remember(ask.id) { mutableStateOf(emptyMap<String, Set<String>>()) }
    var skippedIds by remember(ask.id) { mutableStateOf(emptySet<String>()) }
    var submitted by remember(ask.id, ask.expired) { mutableStateOf(false) }
    var localExpired by remember(ask.id, ask.expired) {
        mutableStateOf(isQuestionExpired(ask.expiresAtEpochMs, System.currentTimeMillis(), ask.expired))
    }

    val isExpired = ask.expired || localExpired
    val safeIndex = if (questions.isEmpty()) 0 else currentIndex.coerceIn(0, questions.lastIndex)
    val currentQuestion = questions.getOrNull(safeIndex)
    val progressText = remember(safeIndex, questions.size) {
        formatQuestionProgress(safeIndex, questions.size)
    }

    LaunchedEffect(ask.id, ask.expired, ask.expiresAtEpochMs) {
        if (ask.expired) {
            localExpired = true
            return@LaunchedEffect
        }
        val expiresAt = ask.expiresAtEpochMs ?: return@LaunchedEffect
        val remaining = remainingQuestionMs(expiresAt, System.currentTimeMillis())
        if (remaining > 0L) {
            delay(remaining)
        }
        if (!submitted) {
            localExpired = true
            val timeoutPayload = buildClarifyTimeoutPayload(
                questions = questions,
                locked = locked,
                selections = selections,
                textAnswers = textAnswers,
                skippedIds = skippedIds,
            )
            onExpire(timeoutPayload)
        }
    }

    fun submitAll(overrideSkippedIds: Set<String> = skippedIds) {
        if (submitted || isExpired) return
        submitted = true
        val payload = buildClarifySubmitPayload(
            questions = questions,
            locked = locked,
            selections = selections,
            textAnswers = textAnswers,
            skippedIds = overrideSkippedIds,
        )
        onSubmit(payload) { submitted = false }
    }

    fun skipCurrentQuestion() {
        if (submitted || isExpired || currentQuestion == null) return
        val qid = currentQuestion.id
        val nextSkipped = skippedIds + qid
        skippedIds = nextSkipped
        textAnswers = textAnswers - qid
        selections = selections - qid
        if (safeIndex < questions.lastIndex) {
            currentIndex = safeIndex + 1
        } else {
            submitAll(overrideSkippedIds = nextSkipped)
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 顶部栏：左侧「提问」，右侧进度（多题时显示如 1/3），最右侧 ×（拒绝回答当前题 / 关闭过期卡片）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "提问",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = if (isExpired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                if (isExpired) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Text(
                            text = "已过期",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                if (!isExpired && progressText != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ) {
                        Text(
                            text = progressText,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                IconButton(
                    onClick = {
                        if (isExpired) {
                            ask.dismissExpired()
                        } else {
                            skipCurrentQuestion()
                        }
                    },
                    enabled = isExpired || (!submitted && currentQuestion != null),
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Cancel01,
                        contentDescription = if (isExpired) "关闭" else "拒绝回答",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 中间固定高度内容区：保证批量多题卡片尺寸一致，左右滑动切换动画真实可见
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(QUESTION_CARD_BODY_HEIGHT),
            ) {
                if (isExpired) {
                    ExpiredQuestionsBody(
                        questions = questions,
                        locked = locked,
                        expiredAnswers = ask.expiredAnswers,
                    )
                } else if (questions.isNotEmpty()) {
                    AnimatedContent(
                        targetState = safeIndex,
                        transitionSpec = {
                            val forward = targetState >= initialState
                            val slideSpec = tween<IntOffset>(durationMillis = QUESTION_SLIDE_DURATION_MS)
                            val fadeSpec = tween<Float>(durationMillis = QUESTION_SLIDE_DURATION_MS - 60)
                            val enter = if (forward) {
                                slideInHorizontally(slideSpec) { width -> width } + fadeIn(fadeSpec)
                            } else {
                                slideInHorizontally(slideSpec) { width -> -width } + fadeIn(fadeSpec)
                            }
                            val exit = if (forward) {
                                slideOutHorizontally(slideSpec) { width -> -width } + fadeOut(fadeSpec)
                            } else {
                                slideOutHorizontally(slideSpec) { width -> width } + fadeOut(fadeSpec)
                            }
                            (enter togetherWith exit).using(SizeTransform(clip = true))
                        },
                        label = "hermes_question_carousel",
                    ) { pageIndex ->
                        val question = questions[pageIndex]
                        QuestionPageContent(
                            question = question,
                            locked = locked,
                            selected = selections[question.id].orEmpty(),
                            customText = textAnswers[question.id].orEmpty(),
                            isSkipped = question.id in skippedIds,
                            enabled = !submitted,
                            onSelectChoices = { next ->
                                selections = selections + (question.id to next)
                                skippedIds = skippedIds - question.id
                            },
                            onTextChange = { next ->
                                textAnswers = textAnswers + (question.id to next)
                                if (next.isNotBlank()) {
                                    skippedIds = skippedIds - question.id
                                }
                            },
                        )
                    }
                }
            }

            // 底部栏：左侧「上一个」，右侧主按钮「下一个」（过期态显示「关闭」）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isExpired) {
                    Text(
                        text = "问题已标记为未回答",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(onClick = { ask.dismissExpired() }) {
                        Text("关闭")
                    }
                } else {
                    TextButton(
                        enabled = !submitted && safeIndex > 0,
                        onClick = {
                            if (safeIndex > 0) {
                                currentIndex = safeIndex - 1
                            }
                        },
                    ) {
                        Text("上一个")
                    }
                    val canAdvance = currentQuestion != null && canAdvanceQuestion(
                        question = currentQuestion,
                        locked = locked,
                        selectedChoices = selections[currentQuestion.id].orEmpty(),
                        customText = textAnswers[currentQuestion.id].orEmpty(),
                        skipped = currentQuestion.id in skippedIds,
                    )
                    Button(
                        enabled = !submitted && canAdvance,
                        onClick = {
                            if (safeIndex < questions.lastIndex) {
                                currentIndex = safeIndex + 1
                            } else {
                                submitAll()
                            }
                        },
                    ) {
                        Text("下一个")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionPageContent(
    question: HermesQuestionItem,
    locked: JsonObject,
    selected: Set<String>,
    customText: String,
    isSkipped: Boolean,
    enabled: Boolean,
    onSelectChoices: (Set<String>) -> Unit,
    onTextChange: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = question.text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (isSkipped) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                Text(
                    text = "已跳过此题（重新作答将取消跳过）",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        if (question.id in locked) {
            Text(
                text = locked.string(question.id) ?: "已跳过",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (question.choices.isEmpty()) {
            OutlinedTextField(
                value = customText,
                onValueChange = onTextChange,
                enabled = enabled,
                placeholder = { Text("输入回答…") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 4,
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (choice in question.choices) {
                    FilterChip(
                        selected = choice in selected,
                        enabled = enabled,
                        onClick = {
                            val next = when {
                                choice in selected -> selected - choice
                                question.multiSelect -> selected + choice
                                else -> setOf(choice)
                            }
                            onSelectChoices(next)
                        },
                        label = { Text(choice) },
                    )
                }
            }
            OutlinedTextField(
                value = customText,
                onValueChange = onTextChange,
                enabled = enabled,
                placeholder = { Text("或自由输入回答…") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 2,
            )
        }
    }
}

@Composable
private fun ExpiredQuestionsBody(
    questions: List<HermesQuestionItem>,
    locked: JsonObject,
    expiredAnswers: JsonObject?,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ) {
            Text(
                text = "该提问已超过 3 分钟有效期，未作答的问题已自动标记为未回答。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
        questions.forEachIndexed { index, question ->
            val status = resolveExpiredQuestionStatus(question, locked, expiredAnswers)
            val (badgeText, badgeBg, badgeFg) = when (status) {
                HermesQuestionAnswerStatus.UNANSWERED -> Triple(
                    "未回答",
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer,
                )
                HermesQuestionAnswerStatus.SKIPPED -> Triple(
                    "已跳过",
                    MaterialTheme.colorScheme.surfaceContainerHighest,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HermesQuestionAnswerStatus.ANSWERED -> Triple(
                    "已回答",
                    MaterialTheme.colorScheme.secondaryContainer,
                    MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (questions.size > 1) "${index + 1}. ${question.text}" else question.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = badgeBg,
                    contentColor = badgeFg,
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

private val approvalLabels = mapOf(
    "once" to "允许一次",
    "session" to "本会话",
    "always" to "总是",
    "deny" to "拒绝",
)

// 同一行里按标签长度分宽度：四个字的「允许一次」最宽，「总是/拒绝」最窄
private val approvalWeights = mapOf(
    "once" to 1.25f,
    "session" to 1f,
    "always" to 0.85f,
    "deny" to 0.85f,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ApprovalRequest(ask: HermesAsk, enabled: Boolean, onSubmit: (JsonObject) -> Unit) {
    val params = ask.params
    val details = remember(ask) { ask.description }
    params.string("tool_name")?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
    if (details.isNotEmpty()) {
        var expanded by remember(details) { mutableStateOf(false) }
        var overflows by remember(details) { mutableStateOf(false) }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 180.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = details,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                maxLines = if (expanded) Int.MAX_VALUE else 6,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
            )
        }
        if (overflows || expanded) {
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "展开") }
        }
    }
    val choices = remember(params) { params.choices() }
    ApprovalChoiceRow(
        choices = choices,
        enabled = enabled,
        onChoose = { choice -> onSubmit(buildJsonObject { put("choice", choice) }) },
    )
}

/** 审批四个选择固定同一行：宽度按标签长度分配，窄屏整体压缩，不允许「拒绝」掉到第二行 */
@Composable
internal fun ApprovalChoiceRow(
    choices: List<String>,
    enabled: Boolean,
    onChoose: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        approvalLabels.forEach { (choice, label) ->
            val isDeny = choice == "deny"
            FilledTonalButton(
                enabled = enabled && choice in choices,
                onClick = { onChoose(choice) },
                modifier = Modifier.weight(approvalWeights[choice] ?: 1f),
                colors = if (isDeny) {
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                } else {
                    ButtonDefaults.filledTonalButtonColors()
                },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
            ) {
                Text(
                    text = label,
                    // 窄屏四个按钮并排时先缩字号，缩到 10sp 还不够才省略
                    autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 14.sp),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun JsonObject.string(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonObject.choices(): List<String> =
    (get("choices") as? JsonArray).orEmpty().mapNotNull {
        (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull
    }
