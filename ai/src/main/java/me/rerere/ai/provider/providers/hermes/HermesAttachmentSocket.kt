package me.rerere.ai.provider.providers.hermes

import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.availableForRead
import io.ktor.utils.io.cancel
import io.ktor.utils.io.jvm.javaio.toByteReadChannel
import io.ktor.utils.io.readAvailable
import io.ktor.websocket.CloseReason
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.RawWebSocket
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import okio.buffer
import java.io.Closeable
import java.io.IOException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * OkHttp-backed WebSocket factory for the shared Hermes session socket.
 *
 * Uses OkHttp for the HTTP/1.1 upgrade transport so proxy (HTTP/SOCKS5 + auth),
 * TLS/certificate config, DNS, interceptors, and timeouts are inherited from the
 * App's [OkHttpClient], while framing over the upgraded [okio.Socket] supports
 * >16 MiB base64 attachment payloads (beyond OkHttp RealWebSocket's 16 MiB queue cap).
 */
internal class HermesAttachmentSocket(
    baseClient: OkHttpClient,
    private val pingTimeoutMillis: Long = DEFAULT_PING_TIMEOUT_MS,
) : WebSocket.Factory, Closeable {
    internal val upgradeClient: OkHttpClient = baseClient.newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    internal val pingIntervalMillis: Long =
        baseClient.pingIntervalMillis.takeIf { it > 0 }?.toLong() ?: DEFAULT_PING_INTERVAL_MS

    private val socketJobs = SupervisorJob()
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(socketJobs + Dispatchers.IO + exceptionHandler)
    private val random = SecureRandom()

    override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket =
        Socket(request, listener)

    override fun close() {
        scope.cancel()
    }

    fun finishClosing() {
        socketJobs.complete()
    }

    private sealed interface Outgoing {
        data class Data(val frame: Frame, val size: Long) : Outgoing
        data class Close(val code: Int, val reason: String) : Outgoing
    }

    private inner class Socket(
        private val request: Request,
        private val listener: WebSocketListener,
    ) : WebSocket {
        private val sendQueue = Channel<Outgoing>(Channel.UNLIMITED)
        private val bytesQueued = AtomicLong()
        private val closingOrClosed = AtomicBoolean(false)
        private val cancelled = AtomicBoolean(false)
        private val terminated = AtomicBoolean(false)
        private val callRef = AtomicReference<Call?>()
        private val okioSocketRef = AtomicReference<okio.Socket?>()

        private val job = scope.launch {
            var openedSocket: okio.Socket? = null
            try {
                val wsKey = ByteArray(16).also(random::nextBytes).toByteString().base64()
                val expectedAccept = (wsKey + WS_ACCEPT_GUID).encodeUtf8().sha1().base64()
                val upgradeRequest = request.newBuilder()
                    .header("Upgrade", "websocket")
                    .header("Connection", "Upgrade")
                    .header("Sec-WebSocket-Key", wsKey)
                    .header("Sec-WebSocket-Version", "13")
                    .build()

                val call = upgradeClient.newCall(upgradeRequest)
                callRef.set(call)
                if (cancelled.get()) {
                    call.cancel()
                    return@launch
                }

                val response = call.awaitResponse()
                callRef.set(null)

                val okioSocket = try {
                    validateUpgradeResponse(response, expectedAccept)
                } catch (e: IOException) {
                    response.socket?.cancel()
                    response.close()
                    notifyFailure(e, response)
                    return@launch
                }

                openedSocket = okioSocket
                okioSocketRef.set(okioSocket)
                if (cancelled.get()) {
                    okioSocket.cancel()
                    return@launch
                }

                // Handshake done: clear read timeout for long-lived WebSocket reads (heartbeat detects
                // dead links), and ensure okioSocket.sink has enough write timeout for large 10-20 MiB
                // base64 attachment frames without altering upgradeClient's configured timeouts.
                okioSocket.source.timeout().clearTimeout()
                okioSocket.source.timeout().clearDeadline()
                val configuredWriteTimeoutMs = upgradeClient.writeTimeoutMillis.toLong()
                if (configuredWriteTimeoutMs in 1L until DEFAULT_ATTACHMENT_WRITE_TIMEOUT_MS) {
                    okioSocket.sink.timeout().timeout(DEFAULT_ATTACHMENT_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                }

                listener.onOpen(this@Socket, response)

                runWebSocketSession(okioSocket)
            } catch (e: CancellationException) {
                if (!cancelled.get()) {
                    notifyFailure(IOException("Hermes 连接已关闭", e), null)
                }
            } catch (e: Throwable) {
                notifyFailure(e, null)
            } finally {
                closingOrClosed.set(true)
                callRef.getAndSet(null)?.cancel()
                okioSocketRef.getAndSet(null)?.cancel()
                openedSocket?.cancel()
                sendQueue.cancel()
                bytesQueued.set(0L)
            }
        }

        @OptIn(InternalAPI::class)
        private suspend fun runWebSocketSession(okioSocket: okio.Socket) {
            val bufferedSource = okioSocket.source.buffer()
            val bufferedSink = okioSocket.sink.buffer()
            val writeChannel = ByteChannel(autoFlush = true)
            val sessionJob = SupervisorJob(coroutineContext[Job])
            val sessionContext = coroutineContext + sessionJob
            val readChannel = bufferedSource.inputStream().toByteReadChannel(
                context = sessionContext + Dispatchers.IO,
            )
            val raw = RawWebSocket(
                input = readChannel,
                output = writeChannel,
                maxFrameSize = MAX_FRAME_SIZE,
                masking = true,
                coroutineContext = sessionContext,
            )
            val session = DefaultWebSocketSession(
                session = raw,
                pingIntervalMillis = pingIntervalMillis,
                timeoutMillis = pingTimeoutMillis,
            )
            session.maxFrameSize = MAX_FRAME_SIZE

            val ioFailure = AtomicReference<Throwable?>()
            val sinkPump = scope.launch(sessionContext + Dispatchers.IO) {
                val buffer = ByteArray(IO_BUFFER_SIZE)
                try {
                    while (!writeChannel.isClosedForRead) {
                        val count = writeChannel.readAvailable(buffer, 0, buffer.size)
                        if (count < 0) break
                        if (count > 0) {
                            bufferedSink.write(buffer, 0, count)
                            if (writeChannel.availableForRead == 0) {
                                bufferedSink.flush()
                            }
                        }
                    }
                    bufferedSink.flush()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    ioFailure.compareAndSet(null, e)
                    writeChannel.cancel(e)
                    okioSocket.cancel()
                    session.cancel()
                }
            }

            session.start(emptyList())

            val writer = scope.launch(sessionContext) {
                try {
                    for (item in sendQueue) {
                        when (item) {
                            is Outgoing.Data -> {
                                session.send(item.frame)
                                bytesQueued.addAndGet(-item.size)
                            }
                            is Outgoing.Close -> {
                                session.close(CloseReason(item.code.toShort(), item.reason))
                                break
                            }
                        }
                    }
                } catch (_: CancellationException) {
                    // Normal teardown when session ends or is cancelled.
                } catch (e: Throwable) {
                    ioFailure.compareAndSet(null, e)
                    okioSocket.cancel()
                    session.cancel()
                }
            }

            var gracefulClose = false
            try {
                for (frame in session.incoming) {
                    when (frame) {
                        is Frame.Text -> listener.onMessage(this@Socket, frame.readText())
                        is Frame.Binary -> listener.onMessage(this@Socket, frame.data.toByteString())
                        else -> Unit
                    }
                }

                val failure = ioFailure.get() ?: readChannel.closedCause?.takeUnless { it is CancellationException }
                if (failure != null) {
                    notifyFailure(failure, null)
                } else {
                    val reason = withTimeoutOrNull(1_000L) { session.closeReason.await() }
                    if (reason != null &&
                        reason.code == CloseReason.Codes.INTERNAL_ERROR.code &&
                        reason.message == PING_TIMEOUT_REASON
                    ) {
                        notifyFailure(SocketTimeoutException("Hermes WebSocket ping timeout"), null)
                    } else {
                        gracefulClose = reason != null
                        notifyClosed(reason?.code?.toInt() ?: 1006, reason?.message.orEmpty())
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    writer.cancel()
                    if (gracefulClose && !cancelled.get()) {
                        writeChannel.close()
                        withTimeoutOrNull(200L) { sinkPump.join() }
                    }
                    session.cancel()
                    sessionJob.cancel()
                    writeChannel.cancel()
                    sinkPump.cancel()
                    readChannel.cancel()
                    okioSocket.cancel()
                    runCatching { bufferedSource.close() }
                    runCatching { bufferedSink.close() }
                }
            }
        }

        private fun notifyClosed(code: Int, reason: String) {
            if (terminated.compareAndSet(false, true)) {
                closingOrClosed.set(true)
                listener.onClosed(this, code, reason)
            }
        }

        private fun notifyFailure(cause: Throwable, response: Response?) {
            if (terminated.compareAndSet(false, true)) {
                closingOrClosed.set(true)
                listener.onFailure(this, cause, response)
            }
        }

        override fun request() = request
        override fun queueSize() = bytesQueued.get()
        override fun send(text: String) = enqueue(Frame.Text(text))
        override fun send(bytes: ByteString) = enqueue(Frame.Binary(true, bytes.toByteArray()))

        private fun enqueue(frame: Frame): Boolean {
            if (closingOrClosed.get()) return false
            val size = frame.data.size.toLong()
            if (bytesQueued.addAndGet(size) <= MAX_FRAME_SIZE &&
                sendQueue.trySend(Outgoing.Data(frame, size)).isSuccess
            ) {
                return true
            }
            bytesQueued.addAndGet(-size)
            return false
        }

        override fun close(code: Int, reason: String?): Boolean {
            if (!closingOrClosed.compareAndSet(false, true)) return false
            sendQueue.trySend(Outgoing.Close(code, reason.orEmpty()))
            sendQueue.close()
            scope.launch {
                runCatching {
                    val finished = withTimeoutOrNull(CLOSE_TIMEOUT_MS) { job.join() }
                    if (finished == null) this@Socket.cancel()
                }
            }
            return true
        }

        override fun cancel() {
            cancelled.set(true)
            closingOrClosed.set(true)
            callRef.getAndSet(null)?.cancel()
            okioSocketRef.getAndSet(null)?.cancel()
            sendQueue.cancel()
            job.cancel()
        }
    }

    companion object {
        private const val WS_ACCEPT_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private const val PING_TIMEOUT_REASON = "Ping timeout"
        private const val CLOSE_TIMEOUT_MS = 3_000L
        internal const val DEFAULT_PING_INTERVAL_MS = 30_000L
        internal const val DEFAULT_PING_TIMEOUT_MS = 180_000L
        internal const val DEFAULT_ATTACHMENT_WRITE_TIMEOUT_MS = 180_000L
        internal const val MAX_FRAME_SIZE = 64L * 1024 * 1024
        private const val IO_BUFFER_SIZE = 64 * 1024

        private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { cancel() }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        response.socket?.cancel()
                        response.close()
                    }
                }
            })
        }

        private fun validateUpgradeResponse(response: Response, expectedAccept: String): okio.Socket {
            if (response.code != 101) {
                throw ProtocolException("Expected HTTP 101 response but was '${response.code} ${response.message}'")
            }
            val connection = response.header("Connection").orEmpty()
            val hasUpgradeToken = connection.split(',').any { it.trim().equals("upgrade", ignoreCase = true) }
            if (!hasUpgradeToken) {
                throw ProtocolException("Expected 'Connection' header value 'Upgrade' but was '$connection'")
            }
            val upgrade = response.header("Upgrade").orEmpty()
            if (!upgrade.equals("websocket", ignoreCase = true)) {
                throw ProtocolException("Expected 'Upgrade' header value 'websocket' but was '$upgrade'")
            }
            val accept = response.header("Sec-WebSocket-Accept").orEmpty()
            if (accept != expectedAccept) {
                throw ProtocolException("Expected 'Sec-WebSocket-Accept' header value '$expectedAccept' but was '$accept'")
            }
            return response.socket ?: throw ProtocolException("HTTP 101 response did not upgrade to a socket")
        }
    }
}
