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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.providers.hermes.HermesConnectionState
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.ai.provider.providers.hermes.HermesSessionMetrics
import me.rerere.ai.provider.providers.hermes.HermesTodoState
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

internal class HermesSessionState(
    private val scope: CoroutineScope,
    private val gateway: HermesGateway,
    private val rememberAttachment: (String, UIMessagePart) -> Unit,
) {
    var messages by mutableStateOf(emptyList<UIMessage>())
        private set
    var running by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val connectionState: StateFlow<HermesConnectionState>
        get() = gateway.connectionState
    val sessionMetrics: StateFlow<HermesSessionMetrics?>
        get() = gateway.sessionMetrics
    val todoState: StateFlow<HermesTodoState?>
        get() = gateway.todoState
    private val snapshotReady = CompletableDeferred<Unit>()
    private var subscription: Job? = null
    private var watcher: Job? = null
    private var turn: Job? = null
    private var upload: Job? = null

    suspend fun open() {
        subscription = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                gateway.collectResumedTurns(onTranscriptSnapshot = { snapshot ->
                    messages = snapshot.uiMessages
                    running = snapshot.running
                    snapshotReady.complete(Unit)
                }) { resumed ->
                    collectTurn(resumed.chunks)
                }
                if (!snapshotReady.isCompleted) {
                    snapshotReady.completeExceptionally(java.io.IOException("Hermes 会话连接已关闭"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!snapshotReady.isCompleted) {
                    snapshotReady.completeExceptionally(e)
                }
                error = e.message ?: "Hermes 连接失败"
            }
        }
        gateway.ensureConnected()
        snapshotReady.await()
        watcher = scope.launch {
            try {
                gateway.watchConnection()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: "Hermes 连接失败"
            }
        }
    }

    fun send(parts: List<UIMessagePart>, onSent: () -> Unit) {
        if (parts.isEmpty() || running || sending) return
        sending = true
        error = null
        upload = scope.launch {
            try {
                val text = parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
                val attachments = parts.filterNot { it is UIMessagePart.Text }.map { it.hermesAttachment() }
                val chunks = if (attachments.isEmpty()) {
                    gateway.ensureConnected()
                    gateway.submit(text)
                } else {
                    gateway.submitAttachments(text, attachments, rememberAttachment)
                }
                messages = messages + UIMessage(role = MessageRole.USER, parts = parts)
                onSent()
                collectTurn(chunks)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.hermesAttachmentMessage()
            } finally {
                sending = false
            }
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
                error = e.hermesAttachmentMessage()
            } finally {
                running = false
            }
        }
    }

    fun interrupt() {
        scope.launch {
            try {
                gateway.interrupt()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: "中断请求失败"
            }
        }
    }

    fun clearError() {
        error = null
    }

    fun retryConnect() {
        error = null
        watcher?.cancel()
        watcher = scope.launch {
            try {
                gateway.ensureConnected()
                gateway.watchConnection()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Hermes 连接失败"
            }
        }
    }

    fun close() {
        upload?.cancel()
        turn?.cancel()
        watcher?.cancel()
        subscription?.cancel()
        gateway.close()
    }
}
