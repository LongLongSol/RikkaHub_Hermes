package me.rerere.ai.provider.providers.hermes

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderQuota
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import okhttp3.OkHttpClient
import okio.ByteString.Companion.encodeUtf8
import java.util.concurrent.ConcurrentHashMap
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

        val key = sessionKey(providerSetting.baseUrl, providerSetting.apiKey)
        while (true) {
            val entry = sessions.computeIfAbsent(key) {
                CachedSession(HermesGateway(providerSetting.baseUrl, providerSetting.apiKey))
            }
            entry.turnMutex.withLock {
                // 等待期间会话可能已被重置，或被上一轮失败清除。
                if (sessions[key] !== entry) return@withLock

                val gateway = entry.gateway
                val textId = Uuid.random().toString()
                try {
                    gateway.ensureConnected()
                    emit(StreamChunk.TextStart(textId))
                    gateway.submit(prompt).collect { event ->
                        when (event) {
                            is HermesGateway.Event.Delta -> emit(StreamChunk.TextDelta(textId, event.text))
                            HermesGateway.Event.Done -> Unit
                        }
                    }
                } catch (e: Exception) {
                    gateway.close()
                    sessions.remove(key, entry)
                    throw e
                }
                emit(StreamChunk.TextEnd(textId))
                return@flow
            }
        }
    }

    private class CachedSession(val gateway: HermesGateway) {
        val turnMutex = Mutex()
    }

    companion object {
        private val sessions = ConcurrentHashMap<String, CachedSession>()

        fun sessionKey(baseUrl: String, apiKey: String): String {
            val base = baseUrl.trimEnd('/')
            return "${base.length}:$base$apiKey".encodeUtf8().sha256().hex()
        }

        fun resetSession(key: String) {
            sessions.remove(key)?.gateway?.close()
        }
    }
}
