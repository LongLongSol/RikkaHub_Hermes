package me.rerere.ai.provider.providers.hermes

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderQuota
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import okhttp3.OkHttpClient
import kotlin.uuid.Uuid

/**
 * 把 Hermes 当作“远程 agent”的 Provider：
 *
 * - 只声明一个模型 `Hermes`，能力只有文本，不声明任何工具——客户端的工具循环因此不会被触发；
 * - `streamText` 只把**最后一条用户消息**交给服务器会话，历史由服务器自己维护，
 *   不重复上传，也不会和服务端的系统提示打架；
 * - 记忆、skill、工具调用、审批全部在服务器那一侧，客户端只做渲染。
 */
class HermesProvider(
    @Suppress("unused") private val client: OkHttpClient,
    @Suppress("unused") context: Context? = null,
) : Provider<ProviderSetting.Hermes> {

    override suspend fun listModels(providerSetting: ProviderSetting.Hermes): List<Model> = listOf(
        Model(modelId = "hermes", displayName = "Hermes"),
    )

    override suspend fun getQuota(providerSetting: ProviderSetting.Hermes): ProviderQuota? = null

    override suspend fun generateText(
        providerSetting: ProviderSetting.Hermes,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): TextGenerationResult = error("Hermes 只支持流式生成")

    override suspend fun streamText(
        providerSetting: ProviderSetting.Hermes,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): Flow<StreamChunk> = flow {
        val prompt = messages.lastOrNull { it.role == MessageRole.USER }?.toText().orEmpty()
        if (prompt.isBlank()) return@flow

        val gateway = HermesGateway(providerSetting.baseUrl, providerSetting.apiKey)
        val textId = Uuid.random().toString()
        try {
            gateway.connect()
            emit(StreamChunk.TextStart(textId))
            gateway.submit(prompt)
            gateway.events().collect { event ->
                when (event) {
                    is HermesGateway.Event.Delta -> emit(StreamChunk.TextDelta(textId, event.text))
                    is HermesGateway.Event.Failed -> error(event.message)
                    HermesGateway.Event.Done -> Unit
                }
            }
            emit(StreamChunk.TextEnd(textId))
        } finally {
            gateway.close()
        }
    }
}