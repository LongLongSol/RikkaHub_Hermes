package me.rerere.rikkahub.ui.components.ai

import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAnswerResult
import me.rerere.ai.provider.providers.hermes.HermesAsk
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.ai.provider.providers.hermes.HermesProvider
import me.rerere.rikkahub.service.ChatService
import okhttp3.OkHttpClient
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

@Composable
fun HermesRequestPanel(provider: ProviderSetting.Hermes, conversationId: String, watch: Boolean = true) {
    val connectionKey = remember(provider.id, provider.baseUrl, provider.apiKey) {
        HermesProvider.connectionKey(provider)
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (watch) {
        val chatService = koinInject<ChatService>()
        val okHttpClient = koinInject<OkHttpClient>()
        LaunchedEffect(connectionKey, conversationId, okHttpClient) {
            try {
                val id = Uuid.parseOrNull(conversationId)
                if (id != null) {
                    chatService.watchHermesSession(id, provider)
                } else {
                    HermesProvider.recover(context, provider, conversationId, client = okHttpClient)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("HermesRequestPanel", "Hermes session watch ended with error", e)
            }
        }
    }
    val pending by HermesGateway.pending.collectAsStateWithLifecycle()
    val asks = pending.values.filter { it.conversationId == conversationId && it.connectionKey == connectionKey }
    if (asks.isEmpty()) return

    Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        asks.forEach { ask ->
            key(ask.id, ask) {
                HermesRequestCard(ask) { result, onFinished ->
                    scope.launch {
                        try {
                            when (val outcome = ask.answer(result)) {
                                HermesAnswerResult.Confirmed -> Unit
                                HermesAnswerResult.HandledElsewhere ->
                                    Toast.makeText(context, "已在其他客户端处理", Toast.LENGTH_SHORT).show()
                                is HermesAnswerResult.Cancelled ->
                                    Toast.makeText(context, outcome.summary, Toast.LENGTH_SHORT).show()
                                is HermesAnswerResult.Unconfirmed ->
                                    Toast.makeText(context, outcome.message, Toast.LENGTH_SHORT).show()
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
            }
        }
    }
}

@Composable
private fun HermesRequestCard(ask: HermesAsk, answer: (JsonObject, () -> Unit) -> Unit) {
    var submitted by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(ask) {
        if (ask.isApproval) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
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
                text = if (ask.isApproval) "需要审批" else "需要澄清",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            val submit: (JsonObject) -> Unit = { result ->
                if (!submitted) {
                    submitted = true
                    answer(result) { submitted = false }
                }
            }
            if (ask.isApproval) {
                ApprovalRequest(ask, !submitted, submit)
            } else {
                ClarifyRequest(ask, !submitted, submit)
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

@Composable
private fun ApprovalRequest(ask: HermesAsk, enabled: Boolean, onSubmit: (JsonObject) -> Unit) {
    val params = ask.params
    val details = remember(ask) { ask.description }
    params.string("tool_name")?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
    if (details.isNotEmpty()) {
        var expanded by remember(details) { mutableStateOf(false) }
        var overflows by remember(details) { mutableStateOf(false) }
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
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
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val choices = remember(params) { params.choices() }
        approvalLabels.forEach { (choice, label) ->
            FilledTonalButton(
                enabled = enabled && choice in choices,
                onClick = { onSubmit(buildJsonObject { put("choice", choice) }) },
            ) { Text(label) }
        }
    }
}

@Composable
private fun ClarifyRequest(ask: HermesAsk, enabled: Boolean, onSubmit: (JsonObject) -> Unit) {
    val questions = remember(ask) {
        (ask.params["questions"] as? JsonArray).orEmpty().mapNotNull { value ->
            val json = value as? JsonObject ?: return@mapNotNull null
            val id = json.string("qid") ?: return@mapNotNull null
            val text = json.string("question") ?: return@mapNotNull null
            ClarifyQuestion(id, text, json.choices(), (json["multi_select"] as? JsonPrimitive)?.booleanOrNull == true)
        }
    }
    val locked = remember(ask) { ask.params["answers"] as? JsonObject ?: JsonObject(emptyMap()) }
    var textAnswers by remember { mutableStateOf(emptyMap<String, String>()) }
    var selections by remember { mutableStateOf(emptyMap<String, Set<String>>()) }
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 204.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (question in questions) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(question.text, style = MaterialTheme.typography.bodyMedium)
                if (question.id in locked) {
                    Text(
                        locked.string(question.id) ?: "已跳过",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else if (question.choices.isEmpty()) {
                    OutlinedTextField(
                        value = textAnswers[question.id].orEmpty(),
                        onValueChange = { textAnswers = textAnswers + (question.id to it) },
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3,
                    )
                } else {
                    val selected = selections[question.id].orEmpty()
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                    selections = selections + (question.id to next)
                                },
                                label = { Text(choice) },
                            )
                        }
                    }
                }
            }
        }
    }
    Button(
        enabled = enabled && questions.isNotEmpty(),
        onClick = {
            val answers = buildJsonObject {
                for (question in questions) {
                    if (question.id in locked) continue
                    val selected = selections[question.id].orEmpty()
                    val answer = when {
                        question.choices.isEmpty() -> textAnswers[question.id]?.takeIf { it.isNotBlank() }
                        selected.isEmpty() -> null
                        question.multiSelect -> JsonArray(selected.map { JsonPrimitive(it) }).toString()
                        else -> selected.single()
                    }
                    put(question.id, answer?.let { JsonPrimitive(it) } ?: JsonNull)
                }
            }
            onSubmit(buildJsonObject {
                put("answers", answers)
                put("outcome", "submitted")
            })
        },
    ) { Text("提交") }
}

private data class ClarifyQuestion(
    val id: String,
    val text: String,
    val choices: List<String>,
    val multiSelect: Boolean,
)

private fun JsonObject.string(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonObject.choices(): List<String> =
    (get("choices") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { value ->
        value.isString
    }?.contentOrNull }
