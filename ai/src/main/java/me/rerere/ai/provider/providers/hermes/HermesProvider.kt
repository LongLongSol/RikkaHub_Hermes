package me.rerere.ai.provider.providers.hermes

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 把 Hermes 当作“远程 agent”的 Provider：
 *
 * - 只声明一个模型 `Hermes`，能力只有文本，不声明任何工具——客户端的工具循环因此不会被触发；
 * - `streamText` 只把**最后一条用户消息**交给服务器会话，历史由服务器自己维护，
 *   不重复上传，也不会和服务端的系统提示打架；
 * - 记忆、skill、工具调用、审批全部在服务器那一侧，客户端只做渲染。
 */
class HermesProvider(
    private val client: OkHttpClient,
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

        val conversationId = params.sessionId?.takeIf { it.isNotBlank() }
        val entry = if (conversationId != null) {
            session(context, providerSetting, conversationId, client)
        } else {
            val resolver = tokenResolver(context, providerSetting, client)
            CachedSession(
                HermesGateway(
                    baseUrl = providerSetting.baseUrl,
                    token = providerSetting.apiKey,
                    conversationId = UUID.randomUUID().toString(),
                    initialStoredId = null,
                    ephemeral = true,
                    client = client,
                    tokenResolver = resolver,
                    connectionKeyOverride = connectionKey(providerSetting),
                ) {},
            )
        }
        val gateway = entry.gateway
        try {
            entry.turnMutex.withLock {
                gateway.ensureConnected()
                currentCoroutineContext().ensureActive()
                val chunks = gateway.submit(prompt)
                emitTurn(gateway, chunks, allowReconnect = conversationId != null)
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
        private val sessionVersion = MutableStateFlow(0L)

        fun sessionKey(baseUrl: String, apiKey: String): String {
            val base = baseUrl.trimEnd('/')
            return "${base.length}:$base$apiKey".encodeUtf8().sha256().hex()
        }

        fun connectionKey(provider: ProviderSetting.Hermes): String =
            if (provider.apiKey.isNotBlank()) {
                sessionKey(provider.baseUrl, provider.apiKey)
            } else {
                sessionKey(provider.baseUrl, "secure:${provider.id}")
            }

        private fun persistenceKey(provider: ProviderSetting.Hermes, conversationId: String) =
            "${connectionKey(provider)}:$conversationId"

        internal fun tokenResolver(
            context: Context,
            provider: ProviderSetting.Hermes,
            client: OkHttpClient,
        ): suspend (String?) -> String? {
            val store = HermesCredentialStore.forContext(context)
            return { rejected -> HermesAuthClient.resolveSessionToken(store, provider, client, rejected) }
        }

        internal fun preferences(context: Context) =
            context.applicationContext.getSharedPreferences("hermes_sessions", Context.MODE_PRIVATE)

        internal fun loadReplayState(storage: SharedPreferences, key: String): HermesReplayState =
            HermesReplayState(
                lastSeenSeq = storage.getLong("$key:seq", 0L).coerceAtLeast(0L),
                replayEpoch = storage.getString("$key:epoch", null)?.takeIf { it.isNotBlank() },
                runtimeSessionId = storage.getString("$key:rt", null)?.takeIf { it.isNotBlank() },
            )

        internal fun persistReplayState(storage: SharedPreferences, key: String, state: HermesReplayState) {
            val editor = storage.edit()
            if (state.lastSeenSeq > 0L) editor.putLong("$key:seq", state.lastSeenSeq) else editor.remove("$key:seq")
            if (state.replayEpoch != null) editor.putString("$key:epoch", state.replayEpoch) else editor.remove("$key:epoch")
            if (state.runtimeSessionId != null) {
                editor.putString("$key:rt", state.runtimeSessionId)
            } else {
                editor.remove("$key:rt")
            }
            editor.apply()
        }

        private fun session(
            context: Context,
            provider: ProviderSetting.Hermes,
            conversationId: String,
            client: OkHttpClient,
        ): CachedSession {
            val key = persistenceKey(provider, conversationId)
            return sessions.computeIfAbsent(key) {
                val storage = preferences(context)
                val gateway = HermesGateway(
                    baseUrl = provider.baseUrl,
                    token = provider.apiKey,
                    conversationId = conversationId,
                    initialStoredId = storage.getString(key, null),
                    client = client,
                    initialReplayState = loadReplayState(storage, key),
                    saveReplayState = { state -> persistReplayState(storage, key, state) },
                    tokenResolver = tokenResolver(context, provider, client),
                    connectionKeyOverride = connectionKey(provider),
                ) { id ->
                    val editor = storage.edit()
                    if (id == null) {
                        editor.remove(key)
                        editor.remove("$key:seq")
                        editor.remove("$key:epoch")
                        editor.remove("$key:rt")
                    } else {
                        editor.putString(key, id)
                    }
                    if (!editor.commit()) throw IOException("无法保存 Hermes 会话 ID")
                    sessionVersion.update { it + 1L }
                }
                CachedSession(gateway)
            }
        }

        private suspend fun FlowCollector<StreamChunk>.emitTurn(
            gateway: HermesGateway,
            chunks: Flow<StreamChunk>,
            allowReconnect: Boolean = true,
        ) {
            try {
                if (allowReconnect) {
                    coroutineScope {
                        val reconnect = launch { gateway.watchConnection(retryLimit = 3) }
                        try {
                            emitAll(chunks)
                        } finally {
                            reconnect.cancelAndJoin()
                        }
                    }
                } else {
                    emitAll(chunks)
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable) { gateway.interrupt() }
                throw e
            } catch (e: Exception) {
                gateway.failTurn(e)
                throw e
            }
        }

        private fun wrapResumedTurn(
            entry: CachedSession,
            resumed: HermesGateway.ResumedTurn,
        ): HermesGateway.ResumedTurn {
            val started = AtomicBoolean(false)
            return HermesGateway.ResumedTurn(
                chunks = flow {
                    try {
                        entry.turnMutex.withLock {
                            started.set(true)
                            emitTurn(entry.gateway, resumed.chunks, allowReconnect = true)
                        }
                    } catch (e: CancellationException) {
                        if (!started.get()) {
                            withContext(NonCancellable) { resumed.cancelBeforeCollect() }
                        }
                        throw e
                    }
                },
                onCancelBeforeCollect = {
                    if (!started.get()) resumed.cancelBeforeCollect()
                },
                onAbandonBeforeCollect = { cause ->
                    if (!started.get()) resumed.abandonBeforeCollect(cause)
                },
            )
        }

        suspend fun recover(
            context: Context,
            provider: ProviderSetting.Hermes,
            conversationId: String,
            client: OkHttpClient = HermesGateway.httpClient,
            onTranscriptSnapshot: ((HermesTranscriptSnapshot) -> Unit)? = null,
            onResumedTurn: (HermesGateway.ResumedTurn) -> Unit = {},
        ) {
            val key = persistenceKey(provider, conversationId)
            val prefs = preferences(context)
            sessionVersion.first { prefs.contains(key) }
            val entry = session(context, provider, conversationId, client)
            coroutineScope {
                val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                    entry.gateway.collectResumedTurns(onTranscriptSnapshot = onTranscriptSnapshot) { resumed ->
                        onResumedTurn(wrapResumedTurn(entry, resumed))
                    }
                }
                try {
                    entry.gateway.watchConnection()
                } finally {
                    collector.cancelAndJoin()
                }
            }
        }
    }
}
