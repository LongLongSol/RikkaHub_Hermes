package me.rerere.rikkahub.data.hermes

import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesProfileSummary
import me.rerere.ai.provider.providers.hermes.HermesSessionSummary
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANT_ID
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.model.getStoredAssistantOf
import java.time.Instant
import java.util.UUID
import kotlin.uuid.Uuid

const val HERMES_DEFAULT_PROFILE_KEY = "default"

data class HermesTarget(
    val provider: ProviderSetting.Hermes,
    val model: Model,
    /** 非默认 profile 名称；默认 profile（`default`）为 null，对应服务端默认配置。 */
    val profileName: String?,
) {
    val profileKey: String get() = hermesProfileKey(profileName)
}

fun hermesProfileKey(profileName: String?): String {
    val trimmed = profileName?.trim().orEmpty()
    return if (trimmed.isEmpty() || trimmed.equals(HERMES_DEFAULT_PROFILE_KEY, ignoreCase = true)) {
        HERMES_DEFAULT_PROFILE_KEY
    } else {
        trimmed
    }
}

fun normalizeHermesProfileParam(profileName: String?): String? {
    val key = hermesProfileKey(profileName)
    return if (key == HERMES_DEFAULT_PROFILE_KEY) null else key
}

/** 确定性派生非默认 profile 对应的原生 [Assistant.id]。 */
fun hermesProfileAssistantId(providerId: Uuid, profileName: String): Uuid =
    stableUuid("hermes-assistant:$providerId:${hermesProfileKey(profileName)}")

/** 确定性派生服务端会话对应的原生 [Conversation.id]（无本地先建绑定时使用）。 */
fun hermesConversationId(providerId: Uuid, profileKey: String, serverSessionId: String): Uuid =
    stableUuid("hermes-conv:$providerId:${hermesProfileKey(profileKey)}:$serverSessionId")

/** 确定性派生 Hermes workspace 对应的原生文件夹（项目）[me.rerere.rikkahub.data.model.Folder.id]。 */
fun hermesWorkspaceFolderId(assistantId: Uuid, workspaceName: String): Uuid =
    stableUuid("hermes-workspace-folder:$assistantId:${workspaceName.trim()}")

private fun stableUuid(seed: String): Uuid =
    Uuid.parse(UUID.nameUUIDFromBytes(seed.toByteArray(Charsets.UTF_8)).toString())

/** 解析助手是否指向一个有效的 Hermes 提供商及 profile。非 Hermes 助手返回 null。 */
fun Settings.resolveHermesTarget(assistant: Assistant): HermesTarget? {
    val model = findModelById(assistant.chatModelId ?: chatModelId) ?: return null
    val provider = model.findProvider(providers) as? ProviderSetting.Hermes ?: return null
    if (!provider.enabled || provider.baseUrl.isBlank()) return null
    val profileName = if (assistant.hermesProviderId == null || assistant.hermesProviderId == provider.id) {
        normalizeHermesProfileParam(assistant.hermesProfileName)
    } else {
        null
    }
    return HermesTarget(
        provider = provider,
        model = model,
        profileName = profileName,
    )
}

/** 解析会话是否使用 Hermes，以及对应的服务端 profile。 */
fun Settings.resolveHermesTarget(conversation: Conversation): HermesTarget? {
    val model = getChatModelOf(conversation) ?: return null
    val provider = model.findProvider(providers) as? ProviderSetting.Hermes ?: return null
    if (!provider.enabled || provider.baseUrl.isBlank()) return null
    val assistant = getStoredAssistantOf(conversation)
    val profileName = if (assistant.hermesProviderId == null || assistant.hermesProviderId == provider.id) {
        normalizeHermesProfileParam(assistant.hermesProfileName)
    } else {
        null
    }
    return HermesTarget(
        provider = provider,
        model = model,
        profileName = profileName,
    )
}

/**
 * 将服务端返回的 Hermes profile 列表映射到 RikkaHub 原生 [Settings.assistants]：
 * - `default` profile：若官方「默认助手」（[DEFAULT_ASSISTANT_ID]）当前指向该 Hermes 提供商，则直接绑定到它，
 *   保留 `name = ""` 以继续显示官方「默认助手」；若用户已把默认助手配给了其他提供商（如 OpenAI），绝不劫持，
 *   改为创建/更新独立的 Hermes 默认助手。
 * - 其他 profile（如 `coder`）：生成确定性 ID 的原生 [Assistant]，绑定 `chatModelId = hermesModel.id`、
 *   `hermesProviderId = provider.id`、`hermesProfileName = profile.name`。
 * - 非 Hermes 助手完全不动。
 */
fun mergeHermesProfileAssistants(
    settings: Settings,
    provider: ProviderSetting.Hermes,
    profiles: List<HermesProfileSummary>,
): Settings {
    val hermesModel = provider.models.firstOrNull() ?: return settings
    val normalizedProfiles = if (profiles.isEmpty()) {
        listOf(HermesProfileSummary(name = HERMES_DEFAULT_PROFILE_KEY, isDefault = true))
    } else {
        profiles
    }

    val updatedAssistants = settings.assistants.toMutableList()
    val defaultAssistantIdx = updatedAssistants.indexOfFirst { it.id == DEFAULT_ASSISTANT_ID }
    val defaultAssistantUsesThisHermes = defaultAssistantIdx >= 0 && run {
        val candidate = updatedAssistants[defaultAssistantIdx]
        val resolvedModel = settings.findModelById(candidate.chatModelId ?: settings.chatModelId)
        val resolvedProvider = resolvedModel?.findProvider(settings.providers)
        resolvedProvider?.id == provider.id || candidate.hermesProviderId == provider.id
    }

    for (profile in normalizedProfiles) {
        val key = hermesProfileKey(profile.name)
        val isDefault = profile.isDefault || key == HERMES_DEFAULT_PROFILE_KEY
        if (isDefault) {
            if (defaultAssistantUsesThisHermes) {
                val existing = updatedAssistants[defaultAssistantIdx]
                val desired = existing.copy(
                    hermesProviderId = provider.id,
                    hermesProfileName = HERMES_DEFAULT_PROFILE_KEY,
                )
                if (desired != existing) {
                    updatedAssistants[defaultAssistantIdx] = desired
                }
            } else {
                val dedicatedId = hermesProfileAssistantId(provider.id, HERMES_DEFAULT_PROFILE_KEY)
                val idx = updatedAssistants.indexOfFirst { it.id == dedicatedId }
                val label = profile.displayName.ifBlank { provider.name.ifBlank { "Hermes" } }
                if (idx >= 0) {
                    val existing = updatedAssistants[idx]
                    updatedAssistants[idx] = existing.copy(
                        name = existing.name.ifBlank { label },
                        chatModelId = existing.chatModelId ?: hermesModel.id,
                        hermesProviderId = provider.id,
                        hermesProfileName = HERMES_DEFAULT_PROFILE_KEY,
                    )
                } else {
                    updatedAssistants.add(
                        Assistant(
                            id = dedicatedId,
                            name = label,
                            chatModelId = hermesModel.id,
                            localTools = emptyList(),
                            hermesProviderId = provider.id,
                            hermesProfileName = HERMES_DEFAULT_PROFILE_KEY,
                        ),
                    )
                }
            }
        } else {
            val assistantId = hermesProfileAssistantId(provider.id, key)
            val idx = updatedAssistants.indexOfFirst { it.id == assistantId }
            val label = profile.label
            if (idx >= 0) {
                val existing = updatedAssistants[idx]
                updatedAssistants[idx] = existing.copy(
                    name = label,
                    chatModelId = hermesModel.id,
                    hermesProviderId = provider.id,
                    hermesProfileName = key,
                )
            } else {
                updatedAssistants.add(
                    Assistant(
                        id = assistantId,
                        name = label,
                        chatModelId = hermesModel.id,
                        localTools = emptyList(),
                        hermesProviderId = provider.id,
                        hermesProfileName = key,
                    ),
                )
            }
        }
    }

    return if (updatedAssistants == settings.assistants) {
        settings
    } else {
        settings.copy(assistants = updatedAssistants)
    }
}

/** 将 Hermes 服务端会话摘要映射为 RikkaHub 原生 [Conversation] 元数据实体（消息体懒加载，不写入 Room）。 */
fun HermesSessionSummary.toNativeConversationStub(
    conversationId: Uuid,
    assistantId: Uuid,
    modelId: Uuid,
    folderId: Uuid? = null,
): Conversation {
    val now = Instant.now()
    val created = startedAt.takeIf { it.isFinite() && it > 0.0 }
        ?.let { Instant.ofEpochMilli((it * 1000.0).toLong()) }
        ?: now
    val updated = effectiveUpdatedAt.takeIf { it.isFinite() && it > 0.0 }
        ?.let { Instant.ofEpochMilli((it * 1000.0).toLong()) }
        ?: created
    val resolvedTitle = title.trim().ifBlank {
        preview.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(48).orEmpty()
    }
    return Conversation(
        id = conversationId,
        assistantId = assistantId,
        title = resolvedTitle,
        messageNodes = emptyList(),
        createAt = created,
        updateAt = if (updated.isBefore(created)) created else updated,
        isPinned = pinned,
        folderId = folderId,
        config = ConversationConfig(chatModelId = modelId),
    )
}
