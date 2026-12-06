package me.rerere.ai.provider.providers.hermes

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HermesStoredSessionMutationsTest {
    @Test
    fun `public gateway falls back for branch and uses legacy rename for the child until reconnect`() = runBlocking {
        withBackend(authority = true, reply = { method, params ->
            when (method) {
                "session.resume" -> resumeReply(params)
                "session.mutate" -> errorReply("unknown method: session.mutate — not available on this Hermes backend")
                "session.branch_stored" -> {
                    assertEquals("parent", params.string("parent_session_id"))
                    assertEquals("work", params.string("profile"))
                    assertTrue(params.string("idempotency_key").orEmpty().isNotEmpty())
                    resultReply("stored_session_id", "child")
                }
                "session.title" -> {
                    assertEquals("runtime-child", params.string("session_id"))
                    assertEquals("Side question", params.string("title"))
                    resultReply("title", "Side question")
                }
                else -> error("Unexpected RPC: $method")
            }
        }) { mutations ->
            assertEquals("child", mutations.branch("parent", "Side question", "work"))
            assertEquals("child", mutations.branch("parent", "Side question", "work"))
            disconnect()
            assertEquals("child", mutations.branch("parent", "Side question", "work"))

            val initialBranch = listOf(
                "session.resume", "session.mutate/branch", "session.branch_stored", "session.resume", "session.title",
            )
            assertEquals(
                initialBranch + listOf("session.branch_stored", "session.resume", "session.title") + initialBranch,
                requests,
            )
        }
    }

    @Test
    fun `legacy routes fall back independently and remember successful canonical routes`() = runBlocking {
        withBackend(authority = false, reply = { method, params ->
            when (method) {
                "session.branch_stored" -> errorReply("RPC unavailable", code = -32601)
                "session.resume" -> resumeReply(params)
                "session.title" -> errorReply("METHOD NOT FOUND")
                "session.mutate" -> {
                    assertEquals("7", params["expected_revision"].toString())
                    assertEquals("3", params["expected_generation"].toString())
                    when (params.string("operation")) {
                        "branch" -> resultReply("branched_session_id", "child")
                        "rename" -> resultReply("title", "Renamed")
                        else -> error("Unexpected operation: $params")
                    }
                }
                else -> error("Unexpected RPC: $method")
            }
        }) { mutations ->
            assertEquals("child", mutations.branch("parent", "Renamed", null))
            assertEquals("child", mutations.branch("parent", "Renamed", null))
            assertEquals("Renamed", mutations.renameStored("child", "Renamed", null))
            assertEquals(
                listOf(
                    "session.branch_stored", "session.resume", "session.mutate/branch",
                    "session.resume", "session.title", "session.resume", "session.mutate/rename",
                    "session.resume", "session.mutate/branch", "session.resume", "session.mutate/rename",
                    "session.resume", "session.mutate/rename",
                ),
                requests,
            )
        }
    }

    @Test
    fun `standalone rename detects method-not-found code in the message and remembers legacy route`() = runBlocking {
        withBackend(authority = true, reply = { method, params ->
            when (method) {
                "session.resume" -> resumeReply(params)
                "session.mutate" -> errorReply("JSON-RPC -32601")
                "session.title" -> resultReply("title", "Renamed")
                else -> error("Unexpected RPC: $method")
            }
        }) { mutations ->
            repeat(2) { assertEquals("Renamed", mutations.renameStored("child", "New title", null)) }
            assertEquals(
                listOf(
                    "session.resume", "session.mutate/rename", "session.resume", "session.title",
                    "session.resume", "session.title",
                ),
                requests,
            )
        }
    }

    @Test
    fun `both failures are reported and an unsuccessful fallback is retried on the next call`() = runBlocking {
        withBackend(authority = true, reply = { method, params ->
            when (method) {
                "session.resume" -> resumeReply(params)
                "session.mutate" -> errorReply("method not found")
                "session.branch_stored" -> errorReply("parent is archived", code = 4000)
                else -> error("Unexpected RPC: $method")
            }
        }) { mutations ->
            repeat(2) {
                val failure = runCatching { mutations.branch("parent", "Side question", null) }
                    .exceptionOrNull() as IOException
                assertTrue(failure.message.orEmpty().contains("session.mutate: method not found"))
                assertTrue(failure.message.orEmpty().contains("session.branch_stored: (4000) parent is archived"))
            }
            val expected = listOf("session.resume", "session.mutate/branch", "session.branch_stored")
            assertEquals(expected + expected, requests)
        }
    }

    @Test
    fun `an ordinary RPC rejection does not trigger a second mutation route`() = runBlocking {
        withBackend(authority = true, reply = { method, params ->
            when (method) {
                "session.resume" -> resumeReply(params)
                "session.mutate" -> errorReply("permission denied", code = 403)
                else -> error("Unexpected RPC: $method")
            }
        }) { mutations ->
            val failure = runCatching { mutations.branch("parent", "Side question", null) }
                .exceptionOrNull() as HermesRpcException
            assertEquals("permission denied", failure.message)
            assertEquals(listOf("session.resume", "session.mutate/branch"), requests)
        }
    }

    private suspend fun CoroutineScope.withBackend(
        authority: Boolean,
        reply: (String, JsonObject) -> JsonObject,
        test: suspend FakeBackend.(HermesStoredSessionMutations) -> Unit,
    ) {
        val backend = FakeBackend(this, authority, reply)
        try {
            backend.test(HermesStoredSessionMutations(backend.socket))
        } finally {
            backend.socket.close()
        }
    }

    private class FakeBackend(
        scope: CoroutineScope,
        authority: Boolean,
        reply: (String, JsonObject) -> JsonObject,
    ) {
        val requests = mutableListOf<String>()
        private lateinit var activeListener: WebSocketListener
        private lateinit var activeSocket: WebSocket
        val socket = HermesSessionSocket(
            base = "http://localhost:9119",
            token = "token",
            calls = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"ticket":"test-ticket"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }.build(),
            sockets = WebSocket.Factory { request, listener ->
                val webSocket = object : WebSocket {
                    override fun request(): Request = request
                    override fun queueSize(): Long = 0
                    override fun send(text: String): Boolean {
                        val frame = Json.parseToJsonElement(text) as JsonObject
                        val method = checkNotNull(frame.string("method"))
                        if (method == "client.capabilities") return true
                        val params = frame.getValue("params") as JsonObject
                        requests.add(params.string("operation")?.let { "$method/$it" } ?: method)
                        val response = buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", frame.getValue("id"))
                            reply(method, params).forEach { (key, value) -> put(key, value) }
                        }
                        listener.onMessage(this, response.toString())
                        return true
                    }
                    override fun send(bytes: ByteString): Boolean = error("Unexpected binary frame")
                    override fun close(code: Int, reason: String?): Boolean = true
                    override fun cancel() = Unit
                }
                activeListener = listener
                activeSocket = webSocket
                scope.launch {
                    val ready = buildJsonObject {
                        put("method", "event")
                        put("params", buildJsonObject {
                            put("type", "gateway.ready")
                            put("payload", buildJsonObject { put("session_authority", authority) })
                        })
                    }
                    listener.onMessage(webSocket, ready.toString())
                }
                webSocket
            },
        )

        fun disconnect() {
            activeListener.onClosed(activeSocket, 1000, "Reconnect")
        }
    }

    private fun resumeReply(params: JsonObject) = buildJsonObject {
        put("result", buildJsonObject {
            put("session_id", "runtime-${params.string("session_id")}")
            put("revision", 7)
            put("execution_generation", 3)
        })
    }

    private fun resultReply(key: String, value: String) = buildJsonObject {
        put("result", buildJsonObject { put(key, value) })
    }

    private fun errorReply(message: String, code: Long? = null) = buildJsonObject {
        put("error", buildJsonObject {
            code?.let { put("code", it) }
            put("message", message)
        })
    }
}
