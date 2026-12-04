package me.rerere.rikkahub.ui.pages.hermes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

internal class HermesSessionState(
    private val scope: CoroutineScope,
    private val gateway: HermesGateway,
) {
    var messages by mutableStateOf(emptyList<UIMessage>())
        private set
    var running by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private val snapshotReady = CompletableDeferred<Unit>()
    private var subscription: Job? = null
    private var watcher: Job? = null
    private var turn: Job? = null

    suspend fun open() {
        subscription = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            gateway.collectResumedTurns(onTranscriptSnapshot = { snapshot ->
                messages = snapshot.uiMessages
                running = snapshot.running
                snapshotReady.complete(Unit)
            }) { resumed ->
                collectTurn(resumed.chunks)
            }
        }
        gateway.ensureConnected()
        snapshotReady.await()
        watcher = scope.launch {
            try {
                gateway.watchConnection()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Hermes 连接失败"
            }
        }
    }

    fun send(text: String): Boolean {
        if (text.isBlank() || running) return false
        try {
            val chunks = gateway.submit(text)
            messages = messages + UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text(text)))
            collectTurn(chunks)
            return true
        } catch (e: Exception) {
            error = e.message ?: "发送失败"
            return false
        }
    }

    private fun collectTurn(chunks: Flow<StreamChunk>) {
        running = true
        error = null
        val handler = StreamChunkHandler()
        turn = scope.launch {
            try {
                chunks.collect { chunk ->
                    if (messages.isEmpty()) {
                        messages = listOf(UIMessage(role = MessageRole.ASSISTANT, parts = emptyList()))
                    }
                    messages = handler.handle(messages, chunk)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "本轮回复失败"
            } finally {
                running = false
            }
        }
    }

    fun interrupt() {
        scope.launch { gateway.interrupt() }
    }

    fun close() {
        turn?.cancel()
        watcher?.cancel()
        subscription?.cancel()
        gateway.close()
    }
}
