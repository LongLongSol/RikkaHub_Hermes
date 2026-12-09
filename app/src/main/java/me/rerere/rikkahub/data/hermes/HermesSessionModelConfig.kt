package me.rerere.rikkahub.data.hermes

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.providers.hermes.HERMES_REASONING_EFFORT_VALUES
import me.rerere.ai.provider.providers.hermes.HermesGateway
import okhttp3.OkHttpClient
import java.io.IOException
import kotlin.uuid.Uuid

/**
 * 单条 Hermes 会话在本地记住的模型与推理档位状态（按 conversationId 隔离，绝不写回助手全局）。
 */
@Serializable
data class HermesSessionModelState(
    val provider: String? = null,
    val model: String? = null,
    val reasoningEffort: String? = null,
    /** 草稿期暂存的模型尚未通过 config.set 同步到服务端会话。 */
    val pendingModelSync: Boolean = false,
    /** 草稿期暂存的推理档位尚未通过 config.set 同步到服务端会话。 */
    val pendingReasoningSync: Boolean = false,
    /** 服务端 session.model_override.model（已通过会话级 config.set 写入或从服务端确认）。 */
    val serverModelOverride: String? = null,
    /** 服务端 session.model_override.provider。 */
    val serverProviderOverride: String? = null,
)

data class HermesResolvedSessionModel(
    val model: String,
    val provider: String,
)

data class HermesSessionModelSwitchResult(
    val applied: Boolean,
    val model: String? = null,
    val provider: String? = null,
    val scope: String? = null,
    val deferred: Boolean = false,
    val warning: String? = null,
    val confirmRequired: Boolean = false,
    val confirmMessage: String? = null,
)

data class HermesModelSwitchNotice(
    val conversationId: Uuid,
    val message: String,
    val isError: Boolean,
)

/**
 * 构造发送给 Hermes 网关 `config.set(key="model")` 的 `value` 字符串：
 * - 显式携带 `--session`，确保服务端 `parse_model_switch_args` / `resolve_persist_behavior`
 *   只写入 `session["model_override"]`，绝不落盘到 profile 全局配置；
 * - 显式携带 `--provider`（若有），避免类似 `openrouter` 下含斜杠的模型名被误拆。
 */
internal fun formatHermesSessionModelSwitchValue(
    modelId: String,
    upstreamProvider: String,
    reasoningEffort: String? = null,
): String = buildString {
    append(modelId.trim())
    val cleanProvider = upstreamProvider.trim()
    if (cleanProvider.isNotEmpty()) {
        append(" --provider ")
        append(cleanProvider)
    }
    append(" --session")
    val cleanEffort = reasoningEffort?.trim()?.lowercase().orEmpty()
    if (cleanEffort.isNotEmpty()) {
        append(" --reasoning ")
        append(cleanEffort)
    }
}

/**
 * 解析 Hermes 会话展示用的实际模型，严格遵循优先级：
 * `session.model_override.model` -> `session.model` -> 本地会话 config -> 助手默认。
 */
fun resolveHermesSessionDisplayModel(
    sessionModelOverride: String?,
    sessionProviderOverride: String?,
    sessionModel: String?,
    sessionProvider: String?,
    localSessionModel: String?,
    localSessionProvider: String?,
    assistantDefaultModel: String?,
    assistantDefaultProvider: String?,
): HermesResolvedSessionModel {
    val cleanOverrideModel = sessionModelOverride?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanOverrideModel != null) {
        return HermesResolvedSessionModel(
            model = cleanOverrideModel,
            provider = sessionProviderOverride?.trim()?.takeIf { it.isNotEmpty() }
                ?: sessionProvider?.trim()?.takeIf { it.isNotEmpty() }
                ?: localSessionProvider?.trim()?.takeIf { it.isNotEmpty() }
                ?: assistantDefaultProvider?.trim().orEmpty(),
        )
    }
    val cleanSessionModel = sessionModel?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanSessionModel != null) {
        return HermesResolvedSessionModel(
            model = cleanSessionModel,
            provider = sessionProvider?.trim()?.takeIf { it.isNotEmpty() }
                ?: localSessionProvider?.trim()?.takeIf { it.isNotEmpty() }
                ?: assistantDefaultProvider?.trim().orEmpty(),
        )
    }
    val cleanLocalModel = localSessionModel?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanLocalModel != null) {
        return HermesResolvedSessionModel(
            model = cleanLocalModel,
            provider = localSessionProvider?.trim()?.takeIf { it.isNotEmpty() }
                ?: assistantDefaultProvider?.trim().orEmpty(),
        )
    }
    return HermesResolvedSessionModel(
        model = assistantDefaultModel?.trim().orEmpty(),
        provider = assistantDefaultProvider?.trim().orEmpty(),
    )
}

/**
 * Hermes 会话级 `config.set` 封装（复用 `HermesGateway.openComposerRpc`）：
 * - 只对已有 `serverSessionId` 发会话级 `config.set`，不传 `scope="global"`，不建空会话、不改 profile 配置。
 */
object HermesSessionModelConfig {
    suspend fun setSessionModel(
        context: Context,
        target: HermesTarget,
        client: OkHttpClient,
        serverSessionId: String,
        upstreamProvider: String,
        modelId: String,
        reasoningEffort: String? = null,
        confirmExpensiveModel: Boolean = false,
    ): HermesSessionModelSwitchResult = withContext(Dispatchers.IO) {
        val cleanSessionId = serverSessionId.trim()
        if (cleanSessionId.isEmpty()) throw IOException("Hermes 会话 ID 不能为空")
        val cleanModel = modelId.trim()
        if (cleanModel.isEmpty()) throw IOException("模型名不能为空")
        val cleanUpstream = upstreamProvider.trim()
        val switchValue = formatHermesSessionModelSwitchValue(
            modelId = cleanModel,
            upstreamProvider = cleanUpstream,
            reasoningEffort = reasoningEffort,
        )

        val (closeable, rpc) = HermesGateway.openComposerRpc(
            context = context,
            provider = target.provider,
            client = client,
            profile = target.profileName,
            draftId = "",
            storedSessionId = { cleanSessionId },
            onSessionCreated = {},
        )
        try {
            val result = rpc(
                "config.set",
                buildJsonObject {
                    put("key", "model")
                    put("value", switchValue)
                    if (confirmExpensiveModel) {
                        put("confirm_expensive_model", true)
                    }
                    // 严禁传 scope="global"，仅作用于当前 session_id
                },
            )
            val confirmRequired = (result["confirm_required"] as? JsonPrimitive)?.booleanOrNull == true
            val resolvedValue = (result["value"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val warning = (result["warning"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val confirmMessage = (result["confirm_message"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() } ?: warning
            val scope = (result["scope"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val deferred = (result["deferred"] as? JsonPrimitive)?.booleanOrNull == true
            if (confirmRequired) {
                return@withContext HermesSessionModelSwitchResult(
                    applied = false,
                    model = resolvedValue ?: cleanModel,
                    provider = cleanUpstream.ifEmpty { null },
                    scope = scope,
                    warning = warning,
                    confirmRequired = true,
                    confirmMessage = confirmMessage,
                )
            }
            HermesSessionModelSwitchResult(
                applied = true,
                model = resolvedValue ?: cleanModel,
                provider = cleanUpstream.ifEmpty { null },
                scope = scope ?: "session",
                deferred = deferred,
                warning = warning,
            )
        } finally {
            runCatching { closeable.close() }
        }
    }

    suspend fun setSessionReasoningEffort(
        context: Context,
        target: HermesTarget,
        client: OkHttpClient,
        serverSessionId: String,
        effort: String,
    ): String = withContext(Dispatchers.IO) {
        val cleanSessionId = serverSessionId.trim()
        if (cleanSessionId.isEmpty()) throw IOException("Hermes 会话 ID 不能为空")
        val cleanEffort = effort.trim().lowercase()
        if (cleanEffort !in HERMES_REASONING_EFFORT_VALUES) {
            throw IOException("不支持的推理强度档位：$effort")
        }

        val (closeable, rpc) = HermesGateway.openComposerRpc(
            context = context,
            provider = target.provider,
            client = client,
            profile = target.profileName,
            draftId = "",
            storedSessionId = { cleanSessionId },
            onSessionCreated = {},
        )
        try {
            val result = rpc(
                "config.set",
                buildJsonObject {
                    put("key", "reasoning")
                    put("value", cleanEffort)
                    put("scope", "session")
                },
            )
            (result["value"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
                ?.takeIf { it.isNotEmpty() }
                ?: cleanEffort
        } finally {
            runCatching { closeable.close() }
        }
    }
}
