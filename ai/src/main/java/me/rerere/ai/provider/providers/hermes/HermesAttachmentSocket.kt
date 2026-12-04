package me.rerere.ai.provider.providers.hermes

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** Both attachment upload and prompt submission must travel over the same shared connection. */
internal class HermesAttachmentSocket : WebSocket.Factory, Closeable {
    private val client = HttpClient(CIO) {
        followRedirects = false
        install(WebSockets) {
            pingIntervalMillis = 20_000
            maxFrameSize = 64L * 1024 * 1024
        }
    }

    override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket =
        Socket(request, listener, client)

    override fun close() = client.close()

    private class Socket(
        private val request: Request,
        listener: WebSocketListener,
        client: HttpClient,
    ) : WebSocket {
        private val sendQueue = Channel<Frame>(Channel.UNLIMITED)
        private val bytesQueued = AtomicLong()
        private val job = CoroutineScope(client.coroutineContext + Dispatchers.IO).launch {
            try {
                val url = request.url.toString().replaceFirst("http", "ws")
                client.webSocket(urlString = url, request = {
                    header("Sec-WebSocket-Protocol", request.header("Sec-WebSocket-Protocol"))
                }) {
                    val writer = launch {
                        for (frame in sendQueue) {
                            send(frame)
                            bytesQueued.addAndGet(-frame.data.size.toLong())
                        }
                    }
                    try {
                        for (frame in incoming) {
                            if (frame is Frame.Text) listener.onMessage(this@Socket, frame.readText())
                        }
                        val reason = closeReason.await()
                        listener.onClosed(this@Socket, reason?.code?.toInt() ?: 1006, reason?.message.orEmpty())
                    } finally {
                        writer.cancel()
                    }
                }
            } catch (e: Exception) {
                listener.onFailure(this@Socket, e, null)
            } finally {
                sendQueue.cancel()
            }
        }

        override fun request() = request
        override fun queueSize() = bytesQueued.get()
        override fun send(text: String) = enqueue(Frame.Text(text))
        override fun send(bytes: ByteString) = enqueue(Frame.Binary(true, bytes.toByteArray()))

        private fun enqueue(frame: Frame): Boolean {
            val size = frame.data.size.toLong()
            if (bytesQueued.addAndGet(size) <= 64L * 1024 * 1024 && sendQueue.trySend(frame).isSuccess) {
                return true
            }
            bytesQueued.addAndGet(-size)
            return false
        }

        override fun close(code: Int, reason: String?): Boolean = sendQueue.close()
        override fun cancel() {
            sendQueue.cancel()
            job.cancel()
        }
    }
}
