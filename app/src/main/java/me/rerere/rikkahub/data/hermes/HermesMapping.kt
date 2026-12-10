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
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.model.getStoredAssistantOf
import java.time.Instant
import java.util.UUID
import kotlin.uuid.Uuid

const val HERMES_DEFAULT_PROFILE_KEY = "default"
internal val SECONDARY_DEFAULT_ASSISTANT_ID = Uuid.parse("3d47790c-c415-4b90-9388-751128adb0a0")

data class HermesProfileBindingKey(
    val providerId: Uuid,
    val profileKey: String,
)

data class HermesAssistantDedupePlan(
    val settings: Settings,
    /** key = 被合并移除的重复助手 ID，value = 保留的主助手 ID */
    val mergedIdMap: Map<Uuid, Uuid>,
) {
    val hasChanges: Boolean get() = mergedIdMap.isNotEmpty()
}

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

fun hermesValidProfileStorageKey(providerId: Uuid, profileKey: String): String =
    "$providerId|${hermesProfileKey(profileKey)}"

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
 * 解析助手对应的 Hermes profile 唯一键（providerId + profileKey）。
 * 仅对显式绑定 Hermes 或内置未命名默认助手且当前解析到 Hermes 网关的条目返回键值；
 * 用户自建的本地助手返回 null，绝不受去重和同步影响。
 */
fun resolveHermesBindingKey(
    settings: Settings,
    assistant: Assistant,
): HermesProfileBindingKey? {
    assistant.hermesProviderId?.let { boundProviderId ->
        return HermesProfileBindingKey(
            providerId = boundProviderId,
            profileKey = hermesProfileKey(assistant.hermesProfileName),
        )
    }
    val isBuiltInImplicitDefault = assistant.id == DEFAULT_ASSISTANT_ID ||
        (assistant.id == SECONDARY_DEFAULT_ASSISTANT_ID && assistant.name.isBlank() && assistant.chatModelId == null)
    if (!isBuiltInImplicitDefault) return null
    val target = settings.resolveHermesTarget(assistant) ?: return null
    return HermesProfileBindingKey(
        providerId = target.provider.id,
        profileKey = target.profileKey,
    )
}

/**
 * 计算 Hermes profile 的统一显示名：优先 bot 标题（如「珑」），其次非默认 profile 名，最后由调用方兜底。
 */
fun resolveHermesProfileDisplayName(
    profileName: String,
    botTitle: String,
    fallbackName: String = "",
): String {
    botTitle.trim().takeIf { it.isNotEmpty() }?.let { return it }
    val trimmedProfile = profileName.trim()
    if (trimmedProfile.isNotEmpty() && !trimmedProfile.equals(HERMES_DEFAULT_PROFILE_KEY, ignoreCase = true)) {
        return trimmedProfile
    }
    fallbackName.trim().takeIf { it.isNotEmpty() }?.let { return it }
    return ""
}

/**
 * 统一解析助手显示名：优先已同步的 bot 标题/助手名，其次非默认 profile 名，最后回落到「默认助手」。
 */
fun resolveAssistantDisplayName(
    assistant: Assistant,
    fallbackDefaultName: String,
    profileBotTitle: String? = null,
): String {
    assistant.name.trim().takeIf { it.isNotEmpty() }?.let { return it }
    profileBotTitle?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val profileName = assistant.hermesProfileName?.trim().orEmpty()
    if (profileName.isNotEmpty() && !profileName.equals(HERMES_DEFAULT_PROFILE_KEY, ignoreCase = true)) {
        return profileName
    }
    return fallbackDefaultName
}

private fun isGenericHermesName(name: String, profileKey: String): Boolean {
    val trimmed = name.trim()
    return trimmed.isEmpty() ||
        trimmed.equals("Hermes", ignoreCase = true) ||
        trimmed.equals(profileKey, ignoreCase = true)
}

/**
 * 以 Hermes `(providerId, profileKey)` 为唯一键对存量重复助手去重：
 * - 优先保留有会话绑定（会话数最多）的助手；平手时优先当前选中、已设头像、已有名称及标准 ID；
 * - 将被合并条目的名称/头像/模型等非空信息补齐到保留条目，并输出 `mergedIdMap` 供数据库迁移会话引用；
 * - 用户自建的本地助手（`resolveHermesBindingKey == null`）完全不动。
 */
fun dedupeHermesProfileAssistants(
    settings: Settings,
    conversationCounts: Map<Uuid, Int> = emptyMap(),
): HermesAssistantDedupePlan {
    val groups = LinkedHashMap<HermesProfileBindingKey, MutableList<Int>>()
    settings.assistants.forEachIndexed { index, assistant ->
        val key = resolveHermesBindingKey(settings, assistant) ?: return@forEachIndexed
        groups.getOrPut(key) { mutableListOf() }.add(index)
    }

    val duplicateGroups = groups.filterValues { it.size > 1 }
    if (duplicateGroups.isEmpty()) {
        return HermesAssistantDedupePlan(settings = settings, mergedIdMap = emptyMap())
    }

    val mergedIdMap = LinkedHashMap<Uuid, Uuid>()
    val mergedWinnerByIndex = HashMap<Int, Assistant>()
    val removedIndices = HashSet<Int>()

    for ((key, indices) in duplicateGroups) {
        val canonicalId = if (key.profileKey == HERMES_DEFAULT_PROFILE_KEY) {
            DEFAULT_ASSISTANT_ID
        } else {
            hermesProfileAssistantId(key.providerId, key.profileKey)
        }
        val winnerIndex = indices.maxWith(
            compareBy<Int>(
                { idx -> conversationCounts[settings.assistants[idx].id] ?: 0 },
                { idx -> if (settings.assistants[idx].id == settings.assistantId) 1 else 0 },
                { idx -> if (settings.assistants[idx].avatar !is Avatar.Dummy) 1 else 0 },
                { idx -> if (!isGenericHermesName(settings.assistants[idx].name, key.profileKey)) 1 else 0 },
                { idx -> if (settings.assistants[idx].name.isNotBlank()) 1 else 0 },
                { idx -> if (settings.assistants[idx].id == canonicalId) 1 else 0 },
                { idx -> -idx },
            ),
        )
        val winner = settings.assistants[winnerIndex]
        val losers = indices.filter { it != winnerIndex }.map { settings.assistants[it] }

        val bestName = when {
            !isGenericHermesName(winner.name, key.profileKey) -> winner.name
            else -> losers.firstOrNull { !isGenericHermesName(it.name, key.profileKey) }?.name
                ?: winner.name.takeIf { it.isNotBlank() }
                ?: losers.firstOrNull { it.name.isNotBlank() }?.name
                ?: winner.name
        }
        val bestAvatar = if (winner.avatar !is Avatar.Dummy) {
            winner.avatar
        } else {
            losers.firstOrNull { it.avatar !is Avatar.Dummy }?.avatar ?: winner.avatar
        }
        val bestModelId = winner.chatModelId ?: losers.firstOrNull { it.chatModelId != null }?.chatModelId

        mergedWinnerByIndex[winnerIndex] = winner.copy(
            name = bestName,
            avatar = bestAvatar,
            chatModelId = bestModelId,
            hermesProviderId = key.providerId,
            hermesProfileName = key.profileKey,
        )
        for (idx in indices) {
            if (idx != winnerIndex) {
                removedIndices.add(idx)
                mergedIdMap[settings.assistants[idx].id] = winner.id
            }
        }
    }

    val dedupedAssistants = buildList(settings.assistants.size - removedIndices.size) {
        settings.assistants.forEachIndexed { index, assistant ->
            if (index !in removedIndices) {
                add(mergedWinnerByIndex[index] ?: assistant)
            }
        }
    }
    val nextAssistantId = mergedIdMap[settings.assistantId] ?: settings.assistantId
    return HermesAssistantDedupePlan(
        settings = settings.copy(
            assistants = dedupedAssistants,
            assistantId = nextAssistantId,
        ),
        mergedIdMap = mergedIdMap,
    )
}

/**
 * 将服务端返回的 Hermes profile 列表映射到 RikkaHub 原生 [Settings.assistants]：
 * - 以 `(provider.id, profileKey)` 为唯一键：同一 profile 只保留/更新一个助手实体，绝不重复新建；
 * - 若已有绑定到该 profile 的助手（含已绑定到该网关的 `DEFAULT_ASSISTANT_ID`），就地更新名称（优先 bot 标题）、模型与绑定字段；
 * - 若用户已把官方「默认助手」配给了其他提供商（如 OpenAI），绝不劫持，独立创建 Hermes 默认助手；
 * - 非 Hermes 的用户自建本地助手完全不动。
 */
fun mergeHermesProfileAssistants(
    settings: Settings,
    provider: ProviderSetting.Hermes,
    profiles: List<HermesProfileSummary>,
    conversationCounts: Map<Uuid, Int> = emptyMap(),
    pruneStaleWithoutConversations: Boolean = true,
): Settings {
    val hermesModel = provider.models.firstOrNull() ?: return settings
    val dedupedBase = dedupeHermesProfileAssistants(settings, conversationCounts).settings
    val normalizedProfiles = if (profiles.isEmpty()) {
        listOf(HermesProfileSummary(name = HERMES_DEFAULT_PROFILE_KEY, isDefault = true))
    } else {
        val seenKeys = LinkedHashSet<String>()
        profiles.filter { seenKeys.add(hermesProfileKey(it.name)) }
    }
    val validProfileKeysForProvider = normalizedProfiles.mapTo(LinkedHashSet()) {
        hermesProfileKey(it.name)
    }

    val updatedAssistants = dedupedBase.assistants.toMutableList()

    for (profile in normalizedProfiles) {
        val key = hermesProfileKey(profile.name)
        val isDefault = profile.isDefault || key == HERMES_DEFAULT_PROFILE_KEY
        val bindingKey = HermesProfileBindingKey(providerId = provider.id, profileKey = key)
        val incomingName = resolveHermesProfileDisplayName(
            profileName = profile.name,
            botTitle = profile.displayName,
        )
        val deterministicId = hermesProfileAssistantId(provider.id, key)

        val existingIdx = updatedAssistants.indexOfFirst { assistant ->
            resolveHermesBindingKey(dedupedBase, assistant) == bindingKey || assistant.id == deterministicId
        }

        if (existingIdx >= 0) {
            val existing = updatedAssistants[existingIdx]
            val resolvedName = when {
                existing.name.isBlank() -> incomingName
                incomingName.isNotBlank() && isGenericHermesName(existing.name, key) -> incomingName
                else -> existing.name
            }
            val resolvedModelId = existing.chatModelId?.takeIf { modelId ->
                provider.models.any { it.id == modelId }
            } ?: hermesModel.id
            val desired = existing.copy(
                name = resolvedName,
                chatModelId = resolvedModelId,
                hermesProviderId = provider.id,
                hermesProfileName = key,
            )
            if (desired != existing) {
                updatedAssistants[existingIdx] = desired
            }
        } else {
            val initialName = incomingName.ifBlank {
                if (isDefault) provider.name.ifBlank { "Hermes" } else key
            }
            updatedAssistants.add(
                Assistant(
                    id = deterministicId,
                    name = initialName,
                    chatModelId = hermesModel.id,
                    localTools = emptyList(),
                    hermesProviderId = provider.id,
                    hermesProfileName = key,
                ),
            )
        }
    }

    // 对绑定到本 provider 但已不在服务端 profile 列表中的旧助手：无会话则移除，有会话则保留（由 hermesValidProfileKeys 从托盘排除）
    val prunedAssistants = if (pruneStaleWithoutConversations) {
        updatedAssistants.filter { assistant ->
            val bindingKey = resolveHermesBindingKey(dedupedBase, assistant)
            val isStaleForProvider = bindingKey != null &&
                bindingKey.providerId == provider.id &&
                bindingKey.profileKey !in validProfileKeysForProvider
            if (!isStaleForProvider) {
                true
            } else {
                (conversationCounts[assistant.id] ?: 0) > 0
            }
        }
    } else {
        updatedAssistants
    }

    val nextAssistantId = if (prunedAssistants.any { it.id == dedupedBase.assistantId }) {
        dedupedBase.assistantId
    } else {
        prunedAssistants.firstOrNull { assistant ->
            val key = resolveHermesBindingKey(dedupedBase, assistant)
            key?.providerId == provider.id && key.profileKey == HERMES_DEFAULT_PROFILE_KEY
        }?.id ?: prunedAssistants.firstOrNull { assistant ->
            resolveHermesBindingKey(dedupedBase, assistant)?.providerId == provider.id
        }?.id ?: prunedAssistants.firstOrNull()?.id ?: dedupedBase.assistantId
    }

    val providerPrefix = "${provider.id}|"
    val nextValidProfileKeys = buildSet {
        dedupedBase.hermesValidProfileKeys
            .filterNotTo(this) { it.startsWith(providerPrefix) }
        validProfileKeysForProvider.forEach { key ->
            add(hermesValidProfileStorageKey(provider.id, key))
        }
    }

    val mergedSettings = if (
        prunedAssistants == dedupedBase.assistants &&
        nextAssistantId == dedupedBase.assistantId &&
        nextValidProfileKeys == dedupedBase.hermesValidProfileKeys
    ) {
        dedupedBase
    } else {
        dedupedBase.copy(
            assistants = prunedAssistants,
            assistantId = nextAssistantId,
            hermesValidProfileKeys = nextValidProfileKeys,
        )
    }
    return dedupeHermesProfileAssistants(mergedSettings, conversationCounts).settings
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
