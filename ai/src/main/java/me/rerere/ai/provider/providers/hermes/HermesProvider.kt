package me.rerere.ai.provider.providers.hermes

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderQuota
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import okhttp3.OkHttpClient
import okio.ByteString.Companion.encodeUtf8
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    private val context: Context,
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
        // TODO: 通过 Hermes 的附件协议发送本条消息的附件。
        val prompt = messages.lastOrNull { it.role == MessageRole.USER && !it.isSynthetic && !it.isContextCheckpoint }
            ?.parts?.filterIsInstance<UIMessagePart.Text>()?.joinToString("") { it.originalUserText ?: it.text }.orEmpty()
        if (prompt.isBlank()) return@flow

        val conversationId = params.sessionId
        val entry = if (conversationId != null) {
            session(context, providerSetting, conversationId)
        } else {
            CachedSession(
                HermesGateway(providerSetting.baseUrl, providerSetting.apiKey, UUID.randomUUID().toString(), null) {},
            )
        }
        val gateway = entry.gateway
        try {
            entry.turnMutex.withLock {
                gateway.ensureConnected()
                val chunks = gateway.submit(prompt)
                try {
                    coroutineScope {
                        val reconnect = launch { gateway.watchConnection(retryLimit = 3) }
                        try {
                            emitAll(chunks)
                        } finally {
                            reconnect.cancelAndJoin()
                        }
                    }
                } catch (e: CancellationException) {
                    withContext(NonCancellable) { gateway.interrupt() }
                    throw e
                } catch (e: Exception) {
                    gateway.failTurn(e)
                    throw e
                }
            }
        } finally {
            if (conversationId == null) gateway.close()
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

        private fun persistenceKey(provider: ProviderSetting.Hermes, conversationId: String) =
            "${sessionKey(provider.baseUrl, provider.apiKey)}:$conversationId"

        private fun preferences(context: Context) =
            context.applicationContext.getSharedPreferences("hermes_sessions", Context.MODE_PRIVATE)

        private fun session(context: Context, provider: ProviderSetting.Hermes, conversationId: String): CachedSession {
            val key = persistenceKey(provider, conversationId)
            return sessions.computeIfAbsent(key) {
                val storage = preferences(context)
                val gateway = HermesGateway(provider.baseUrl, provider.apiKey, conversationId, storage.getString(key, null)) { id ->
                    if (!storage.edit().putString(key, id).commit()) throw IOException("无法保存 Hermes 会话 ID")
                }
                CachedSession(gateway)
            }
        }

        suspend fun recover(context: Context, provider: ProviderSetting.Hermes, conversationId: String) {
            val key = persistenceKey(provider, conversationId)
            if (!preferences(context).contains(key)) return
            session(context, provider, conversationId).gateway.watchConnection()
        }
    }
}
