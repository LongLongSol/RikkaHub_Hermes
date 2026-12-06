package me.rerere.rikkahub.data.model

import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import kotlin.uuid.Uuid

/** Hermes 服务商下模型的稳定选择键（上游服务商 slug + 模型名）。 */
fun hermesModelKey(providerSlug: String, modelId: String): String =
    "${providerSlug.trim().lowercase()}::${modelId.trim()}"

/** 判断指定 Hermes 上游模型是否已被勾选为聊天可用；未筛选过（null）时默认全部可用。 */
fun Assistant.isHermesModelEnabled(providerSlug: String, modelId: String): Boolean {
    val enabled = hermesEnabledModels ?: return true
    return hermesModelKey(providerSlug, modelId) in enabled
}

/** 判断助手是否属于 Hermes 类型。 */
fun Settings.isHermesAssistant(assistant: Assistant): Boolean {
    if (assistant.hermesProviderId != null) return true
    val model = findModelById(assistant.chatModelId ?: chatModelId) ?: return false
    return model.findProvider(providers) is ProviderSetting.Hermes
}

/** 展示层按助手类型隔离服务商：Hermes 助手仅见 Hermes 服务商，非 Hermes 助手不见 Hermes。 */
fun Settings.providersForAssistant(assistant: Assistant): List<ProviderSetting> {
    if (!isHermesAssistant(assistant)) {
        return providers.filter { it !is ProviderSetting.Hermes }
    }
    val bound = assistant.hermesProviderId?.let { id ->
        providers.filter { it is ProviderSetting.Hermes && it.id == id }
    }.orEmpty()
    return bound.ifEmpty { providers.filterIsInstance<ProviderSetting.Hermes>() }
}

/** 聊天模型选择器使用的服务商列表：同时按助手类型隔离，并只保留服务商页勾选的模型。 */
fun Settings.chatProvidersForAssistant(assistant: Assistant): List<ProviderSetting> {
    val disabled = assistant.disabledChatModelIds
    return providersForAssistant(assistant).mapNotNull { provider ->
        if (!provider.enabled) return@mapNotNull null
        val activeModels = provider.models.filter { it.id !in disabled }
        if (activeModels.isEmpty()) return@mapNotNull null
        provider.copyProvider(models = activeModels)
    }
}

/** 读取指定 Hermes 服务商当前生效的勾选模型集合（null 表示尚未筛选）。 */
fun Settings.hermesEnabledModelsForProvider(providerId: Uuid): Set<String>? {
    val current = getCurrentAssistant()
    if (current.hermesProviderId == providerId) {
        return current.hermesEnabledModels
    }
    return assistants.firstOrNull { it.hermesProviderId == providerId }?.hermesEnabledModels
        ?: assistants.firstOrNull { isHermesAssistant(it) }?.hermesEnabledModels
}

/** 更新非 Hermes 助手下单个模型的聊天可用状态。 */
fun Settings.withNonHermesModelChatEnabled(modelId: Uuid, enabled: Boolean): Settings =
    withNonHermesModelsChatEnabled(listOf(modelId), enabled)

/** 批量更新非 Hermes 助手下多个模型的聊天可用状态。 */
fun Settings.withNonHermesModelsChatEnabled(modelIds: Collection<Uuid>, enabled: Boolean): Settings {
    if (modelIds.isEmpty()) return this
    val idSet = modelIds.toSet()
    val updated = assistants.map { assistant ->
        if (isHermesAssistant(assistant)) {
            assistant
        } else {
            val nextDisabled = if (enabled) {
                assistant.disabledChatModelIds - idSet
            } else {
                assistant.disabledChatModelIds + idSet
            }
            if (nextDisabled == assistant.disabledChatModelIds) {
                assistant
            } else {
                assistant.copy(disabledChatModelIds = nextDisabled)
            }
        }
    }
    return if (updated == assistants) this else copy(assistants = updated)
}

/** 更新绑定到指定 Hermes 服务商的助手的勾选模型集合。 */
fun Settings.withHermesEnabledModels(providerId: Uuid, enabledKeys: Set<String>): Settings {
    val hasBound = assistants.any { it.hermesProviderId == providerId }
    val updated = assistants.map { assistant ->
        val matches = if (hasBound) {
            assistant.hermesProviderId == providerId
        } else {
            isHermesAssistant(assistant)
        }
        if (matches) {
            assistant.copy(hermesEnabledModels = enabledKeys)
        } else {
            assistant
        }
    }
    return if (updated == assistants) this else copy(assistants = updated)
}

/** 记录助手最近选中的 Hermes 上游服务商、真实模型与推理强度，供顶栏与草稿展示复用。 */
fun Settings.withHermesSelection(
    assistantId: Uuid,
    provider: String? = null,
    model: String? = null,
    reasoningEffort: String? = null,
): Settings {
    val updated = assistants.map { assistant ->
        if (assistant.id != assistantId) {
            assistant
        } else {
            assistant.copy(
                hermesSelectedProvider = provider?.takeIf { it.isNotBlank() } ?: assistant.hermesSelectedProvider,
                hermesSelectedModel = model?.takeIf { it.isNotBlank() } ?: assistant.hermesSelectedModel,
                hermesReasoningEffort = reasoningEffort?.takeIf { it.isNotBlank() } ?: assistant.hermesReasoningEffort,
            )
        }
    }
    return if (updated == assistants) this else copy(assistants = updated)
}
