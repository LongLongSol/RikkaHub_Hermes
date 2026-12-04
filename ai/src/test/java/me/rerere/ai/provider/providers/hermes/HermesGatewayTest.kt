package me.rerere.ai.provider.providers.hermes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.StreamChunk
import okhttp3.Call
import okhttp3.Callback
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class HermesGatewayTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `P0-1 ticket fetch cancels underlying call immediately on coroutine cancellation`() = runBlocking {
        val hangingCall = FakeHangingCall()
        val gateway = HermesGateway(
            baseUrl = "http://hermes.test",
            token = "tok",
            conversationId = UUID.randomUUID().toString(),
            initialStoredId = null,
            ticketCallFactory = Call.Factory { hangingCall },
            webSocketFactory = WebSocket.Factory { _, _ -> error("Should not open WS") },
            ticketTimeoutMs = 30_000L,
            saveSessionId = {},
        )
        try {
            val job = launch(Dispatchers.Default) {
                gateway.ensureConnected()
            }
            withTimeout(2_000L) { hangingCall.enqueued.await() }
            val start = System.currentTimeMillis()
            job.cancelAndJoin()
            val elapsed = System.currentTimeMillis() - start
            assertTrue("Expected cancel to propagate to OkHttp Call", hangingCall.isCanceled())
            assertTrue("Expected fast cancellation, took ${elapsed}ms", elapsed < 2_000L)
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `P0-1 ticket fetch timeout cancels call and throws IOException`() = runBlocking {
        val hangingCall = FakeHangingCall()
        val gateway = HermesGateway(
            baseUrl = "http://hermes.test",
            token = "tok",
            conversationId = UUID.randomUUID().toString(),
            initialStoredId = null,
            ticketCallFactory = Call.Factory { hangingCall },
            webSocketFactory = WebSocket.Factory { _, _ -> error("Should not open WS") },
            ticketTimeoutMs = 120L,
            saveSessionId = {},
        )
        try {
            var caught: Throwable? = null
            try {
                gateway.ensureConnected()
            } catch (e: Throwable) {
                caught = e
            }
            assertTrue("Expected IOException on timeout, got $caught", caught is IOException)
            assertTrue("Expected underlying call to be cancelled on timeout", hangingCall.isCanceled())
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `P0-1 interrupt keeps recovery watcher alive and preserves healthy socket`() = runBlocking {
        val harness = FakeHermesServer()
        val gateway = harness.newGateway(initialStoredId = "stored-1")
        try {
            val watcher = launch(Dispatchers.Default) { gateway.watchConnection() }
            val ws1 = harness.awaitSocket(0)
            ws1.emitGatewayReady()
            ws1.awaitClientMethod("client.capabilities")
            val resumeReq = ws1.awaitClientMethod("session.resume")
            ws1.replyResult(resumeReq.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-1")
                put("running", false)
            })
            val pendingReq = ws1.awaitClientMethod("approval.pending")
            ws1.replyResult(pendingReq.id, buildJsonObject { put("approvals", JsonArray(emptyList())) })

            gateway.ensureConnected()
            val chunks = gateway.submit("long task")
            val submitReq = ws1.awaitClientMethod("prompt.submit")
            ws1.replyResult(submitReq.id, buildJsonObject {})

            val collectJob = launch(Dispatchers.Default) { chunks.toList() }
            val interruptJob = launch(Dispatchers.Default) { gateway.interrupt() }

            val interruptReq = ws1.awaitClientMethod("turn.interrupt")
            ws1.replyResult(interruptReq.id, buildJsonObject { put("ok", true) })
            ws1.emitEvent("turn.end", "rt-1", buildJsonObject {})

            withTimeout(2_000L) {
                interruptJob.join()
                collectJob.join()
            }
            assertFalse("Healthy socket must stay open after confirmed interrupt", ws1.closed)
            assertTrue("Recovery watcher must remain alive after interrupt", watcher.isActive)

            // Verify recovery watcher still recovers if socket drops later.
            ws1.fail(IOException("network blip"))
            val ws2 = harness.awaitSocket(1)
            ws2.emitGatewayReady()
            ws2.awaitClientMethod("client.capabilities")
            val resume2 = ws2.awaitClientMethod("session.resume")
            ws2.replyResult(resume2.id, buildJsonObject {
                put("session_id", "rt-2")
                put("stored_session_id", "stored-1")
                put("running", false)
            })
            val pending2 = ws2.awaitClientMethod("approval.pending")
            ws2.replyResult(pending2.id, buildJsonObject { put("approvals", JsonArray(emptyList())) })
            assertTrue("Recovery watcher must still be active after reconnect", watcher.isActive)

            watcher.cancelAndJoin()
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `P0-2 invalid stored session self-heals by clearing id and creating a fresh session`() = runBlocking {
        val harness = FakeHermesServer()
        val savedIds = CopyOnWriteArrayList<String?>()
        val gateway = harness.newGateway(
            initialStoredId = "expired-session",
            saveSessionId = { savedIds.add(it) },
        )
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }

            val ws1 = harness.awaitSocket(0)
            ws1.emitGatewayReady()
            ws1.awaitClientMethod("client.capabilities")
            val resumeReq = ws1.awaitClientMethod("session.resume")
            assertEquals("expired-session", resumeReq.params.string("session_id"))
            ws1.replyError(resumeReq.id, 4404L, "Session not found")

            val ws2 = harness.awaitSocket(1)
            ws2.emitGatewayReady()
            ws2.awaitClientMethod("client.capabilities")
            val createReq = ws2.awaitClientMethod("session.create")
            ws2.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-fresh")
                put("stored_session_id", "stored-fresh")
            })

            withTimeout(2_000L) { connectJob.join() }
            assertEquals(listOf(null, "stored-fresh"), savedIds)

            val chunksDeferred = async(Dispatchers.Default) { gateway.submit("hello").toList() }
            val submitReq = ws2.awaitClientMethod("prompt.submit")
            assertEquals("rt-fresh", submitReq.params.string("session_id"))
            ws2.replyResult(submitReq.id, buildJsonObject {})
            ws2.emitEvent("message.delta", "rt-fresh", buildJsonObject { put("text", "world") })
            ws2.emitEvent("turn.end", "rt-fresh", buildJsonObject {})

            val chunks = withTimeout(2_000L) { chunksDeferred.await() }
            val text = chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text }
            assertEquals("world", text)
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `P0-2 approval pending extracts prompt_id and fills missing generation and choices`() = runBlocking {
        val harness = FakeHermesServer()
        val conversationId = UUID.randomUUID().toString()
        val gateway = harness.newGateway(conversationId = conversationId, initialStoredId = "stored-1")
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val resumeReq = ws.awaitClientMethod("session.resume")
            ws.replyResult(resumeReq.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-1")
                put("authority_epoch", 3)
                put("execution_generation", 7)
                put("running", false)
            })
            val pendingReq = ws.awaitClientMethod("approval.pending")
            ws.replyResult(pendingReq.id, buildJsonObject {
                put("approvals", JsonArray(listOf(
                    buildJsonObject {
                        put("prompt_id", "prm_42")
                        put("tool_name", "terminal")
                        put("command", "echo hi")
                    },
                )))
            })
            withTimeout(2_000L) { connectJob.join() }

            val ask = HermesGateway.pending.value.values.single { it.conversationId == conversationId }
            assertEquals(JsonPrimitive("prm_42"), ask.id)
            assertEquals(JsonPrimitive("prm_42"), ask.params["prompt_id"])
            assertEquals(7L, (ask.params["execution_generation"] as? JsonPrimitive)?.longOrNull)
            val choices = (ask.params["choices"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            assertTrue("Expected default approval choices when omitted", "once" in choices && "deny" in choices)

            val answerDeferred = async(Dispatchers.Default) {
                ask.answer(buildJsonObject { put("choice", "once") })
            }
            val respondReq = ws.awaitClientMethod("approval.respond")
            assertEquals("prm_42", respondReq.params.string("prompt_id"))
            assertEquals(7L, (respondReq.params["execution_generation"] as? JsonPrimitive)?.longOrNull)
            assertEquals("once", respondReq.params.string("choice"))
            ws.replyResult(respondReq.id, buildJsonObject { put("status", "resolved") })

            assertEquals(HermesAnswerResult.Confirmed, withTimeout(2_000L) { answerDeferred.await() })
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `P0-2 concurrent watchConnection callers share a single reconnect loop`() = runBlocking {
        val harness = FakeHermesServer()
        val gateway = harness.newGateway(initialStoredId = "stored-1")
        try {
            val w1 = launch(Dispatchers.Default) { gateway.watchConnection(retryLimit = null) }
            val w2 = launch(Dispatchers.Default) { gateway.watchConnection(retryLimit = 3) }

            val ws1 = harness.awaitSocket(0)
            ws1.emitGatewayReady()
            ws1.awaitClientMethod("client.capabilities")
            val resume1 = ws1.awaitClientMethod("session.resume")
            ws1.replyResult(resume1.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-1")
                put("running", false)
            })
            val pending1 = ws1.awaitClientMethod("approval.pending")
            ws1.replyResult(pending1.id, buildJsonObject { put("approvals", JsonArray(emptyList())) })
            delay(100L)
            assertEquals("Only one ticket should be fetched for two watchers", 1, harness.ticketRequests.get())

            // Disconnect once: only ONE reconnect dial should occur.
            ws1.fail(IOException("drop"))
            val ws2 = harness.awaitSocket(1)
            ws2.emitGatewayReady()
            ws2.awaitClientMethod("client.capabilities")
            val resume2 = ws2.awaitClientMethod("session.resume")
            ws2.replyResult(resume2.id, buildJsonObject {
                put("session_id", "rt-2")
                put("stored_session_id", "stored-1")
                put("running", false)
            })
            val pending2 = ws2.awaitClientMethod("approval.pending")
            ws2.replyResult(pending2.id, buildJsonObject { put("approvals", JsonArray(emptyList())) })
            delay(100L)
            assertEquals("Expected single reconnect ticket fetch, not competing loops", 2, harness.ticketRequests.get())

            w1.cancelAndJoin()
            w2.cancelAndJoin()
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `P0-2 warm resume preserves streaming output when turn finishes offline or continues`() = runBlocking {
        val harness = FakeHermesServer()
        val gateway = harness.newGateway(initialStoredId = null)
        try {
            val watcher = launch(Dispatchers.Default) { gateway.watchConnection() }
            val ws1 = harness.awaitSocket(0)
            ws1.emitGatewayReady()
            ws1.awaitClientMethod("client.capabilities")
            val createReq = ws1.awaitClientMethod("session.create")
            ws1.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-1")
            })
            gateway.ensureConnected()

            val chunksDeferred = async(Dispatchers.Default) { gateway.submit("say hi").toList() }
            val submitReq = ws1.awaitClientMethod("prompt.submit")
            ws1.replyResult(submitReq.id, buildJsonObject {})
            ws1.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "Hel") })

            // Drop mid-turn; server completes the rest while client is offline.
            ws1.fail(IOException("drop"))
            val ws2 = harness.awaitSocket(1)
            ws2.emitGatewayReady()
            ws2.awaitClientMethod("client.capabilities")
            val resumeReq = ws2.awaitClientMethod("session.resume")
            assertEquals(false, (resumeReq.params["omit_messages"] as? JsonPrimitive)?.booleanOrNull)
            ws2.replyResult(resumeReq.id, buildJsonObject {
                put("session_id", "rt-2")
                put("stored_session_id", "stored-1")
                put("running", false)
                put("messages", JsonArray(listOf(
                    buildJsonObject {
                        put("role", "user")
                        put("content", "say hi")
                    },
                    buildJsonObject {
                        put("role", "assistant")
                        put("content", "Hello world")
                    },
                )))
            })
            val pendingReq = ws2.awaitClientMethod("approval.pending")
            ws2.replyResult(pendingReq.id, buildJsonObject { put("approvals", JsonArray(emptyList())) })

            val chunks = withTimeout(2_000L) { chunksDeferred.await() }
            val text = chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text }
            assertEquals("Hello world", text)
            watcher.cancelAndJoin()
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `P0-2 cold resume attaches resumed turn so post-approval streaming events are not dropped`() = runBlocking {
        val harness = FakeHermesServer()
        val conversationId = UUID.randomUUID().toString()
        val gateway = harness.newGateway(conversationId = conversationId, initialStoredId = "stored-1")
        val resumedFlow = CompletableDeferred<Flow<StreamChunk>>()
        try {
            val collector = launch(Dispatchers.Default) {
                gateway.collectResumedTurns { resumed -> resumedFlow.complete(resumed.chunks) }
            }
            val watcher = launch(Dispatchers.Default) { gateway.watchConnection() }

            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val resumeReq = ws.awaitClientMethod("session.resume")
            ws.replyResult(resumeReq.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-1")
                put("authority_epoch", 1)
                put("execution_generation", 2)
                put("running", false)
            })
            val pendingReq = ws.awaitClientMethod("approval.pending")
            ws.replyResult(pendingReq.id, buildJsonObject {
                put("approvals", JsonArray(listOf(
                    buildJsonObject {
                        put("prompt_id", "prm_cold")
                        put("tool_name", "shell")
                        put("command", "date")
                    },
                )))
            })

            val chunksFlow = withTimeout(2_000L) { resumedFlow.await() }
            val collectedDeferred = async(Dispatchers.Default) { chunksFlow.toList() }

            val ask = HermesGateway.pending.value.values.single { it.conversationId == conversationId }
            val answerDeferred = async(Dispatchers.Default) {
                ask.answer(buildJsonObject { put("choice", "once") })
            }
            val respondReq = ws.awaitClientMethod("approval.respond")
            ws.replyResult(respondReq.id, buildJsonObject { put("status", "resolved") })
            assertEquals(HermesAnswerResult.Confirmed, withTimeout(2_000L) { answerDeferred.await() })

            ws.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "Resumed output") })
            ws.emitEvent("turn.end", "rt-1", buildJsonObject {})

            val chunks = withTimeout(2_000L) { collectedDeferred.await() }
            val text = chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text }
            assertEquals("Resumed output", text)
            val approvalEnd = chunks.filterIsInstance<StreamChunk.ServerToolEnd>().single()
            assertEquals(ServerToolStatus.COMPLETED, approvalEnd.status)
            assertEquals("已允许", approvalEnd.metadata?.string("summary"))

            watcher.cancelAndJoin()
            collector.cancelAndJoin()
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `P1-6 unconfirmed answer timeout does not emit FAILED before server confirmation`() = runBlocking {
        val harness = FakeHermesServer()
        val conversationId = UUID.randomUUID().toString()
        val gateway = harness.newGateway(
            conversationId = conversationId,
            initialStoredId = null,
            answerAckTimeoutMs = 150L,
        )
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-1")
                put("authority_epoch", 1)
                put("execution_generation", 1)
            })
            withTimeout(2_000L) { connectJob.join() }

            val collected = CopyOnWriteArrayList<StreamChunk>()
            val chunks = gateway.submit("run tool")
            val collectJob = launch(Dispatchers.Default) { chunks.collect { collected.add(it) } }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})

            ws.emitEvent("approval.request", "rt-1", buildJsonObject {
                put("prompt_id", "prm_timeout")
                put("command", "ls")
                put("execution_generation", 1)
            })
            val ask = withTimeout(2_000L) {
                while (HermesGateway.pending.value.values.none { it.conversationId == conversationId }) delay(10)
                HermesGateway.pending.value.values.single { it.conversationId == conversationId }
            }

            // Server never responds to the first attempt -> local ack timeout expires.
            val firstResult = ask.answer(buildJsonObject { put("choice", "once") })
            assertTrue("Expected Unconfirmed on timeout, got $firstResult", firstResult is HermesAnswerResult.Unconfirmed)
            ws.awaitClientMethod("approval.respond")
            delay(50L)

            // Crucially: NO ServerToolEnd(FAILED) was emitted, and approval card remains available to retry!
            assertTrue(
                "Must not emit ServerToolEnd(FAILED) before server confirmation: $collected",
                collected.filterIsInstance<StreamChunk.ServerToolEnd>().isEmpty(),
            )
            assertNotNull(
                "Pending request must stay available for retry",
                HermesGateway.pending.value.values.firstOrNull { it.conversationId == conversationId },
            )

            // Retry succeeds -> transitions cleanly to COMPLETED.
            val retryDeferred = async(Dispatchers.Default) {
                ask.answer(buildJsonObject { put("choice", "once") })
            }
            val retryReq = ws.awaitClientMethod("approval.respond")
            ws.replyResult(retryReq.id, buildJsonObject { put("status", "resolved") })
            assertEquals(HermesAnswerResult.Confirmed, withTimeout(2_000L) { retryDeferred.await() })

            ws.emitEvent("turn.end", "rt-1", buildJsonObject {})
            withTimeout(2_000L) { collectJob.join() }

            val toolEnds = collected.filterIsInstance<StreamChunk.ServerToolEnd>()
            assertEquals(1, toolEnds.size)
            assertEquals(ServerToolStatus.COMPLETED, toolEnds.single().status)
            assertEquals("已允许", toolEnds.single().metadata?.string("summary"))
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `P1-6 multi-client race reports handled elsewhere instead of send failed`() = runBlocking {
        val harness = FakeHermesServer()
        val conversationId = UUID.randomUUID().toString()
        val gateway = harness.newGateway(conversationId = conversationId, initialStoredId = null)
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-1")
                put("authority_epoch", 1)
                put("execution_generation", 1)
            })
            withTimeout(2_000L) { connectJob.join() }

            val chunksDeferred = async(Dispatchers.Default) { gateway.submit("race").toList() }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})

            // Case 1: approval.settled arrives first, then approval.respond replies resolved=0 (other client won).
            ws.emitEvent("approval.request", "rt-1", buildJsonObject {
                put("prompt_id", "prm_race_1")
                put("command", "cmd1")
                put("execution_generation", 1)
            })
            val ask1 = withTimeout(2_000L) {
                while (HermesGateway.pending.value.values.none { it.id == JsonPrimitive("prm_race_1") }) delay(10)
                HermesGateway.pending.value.values.single { it.id == JsonPrimitive("prm_race_1") }
            }
            val ans1 = async(Dispatchers.Default) { ask1.answer(buildJsonObject { put("choice", "once") }) }
            val req1 = ws.awaitClientMethod("approval.respond")
            ws.emitEvent("approval.settled", "rt-1", buildJsonObject { put("prompt_id", "prm_race_1") })
            ws.replyResult(req1.id, buildJsonObject { put("resolved", 0) })
            assertEquals(HermesAnswerResult.HandledElsewhere, withTimeout(2_000L) { ans1.await() })

            // Case 2: approval.respond replies 409 already resolved directly (before settled event).
            ws.emitEvent("approval.request", "rt-1", buildJsonObject {
                put("prompt_id", "prm_race_2")
                put("command", "cmd2")
                put("execution_generation", 1)
            })
            val ask2 = withTimeout(2_000L) {
                while (HermesGateway.pending.value.values.none { it.id == JsonPrimitive("prm_race_2") }) delay(10)
                HermesGateway.pending.value.values.single { it.id == JsonPrimitive("prm_race_2") }
            }
            val ans2 = async(Dispatchers.Default) { ask2.answer(buildJsonObject { put("choice", "once") }) }
            val req2 = ws.awaitClientMethod("approval.respond")
            ws.replyError(req2.id, 409L, "Approval already resolved by another client")
            assertEquals(HermesAnswerResult.HandledElsewhere, withTimeout(2_000L) { ans2.await() })

            // Case 3: another client settles BEFORE local user tap arrives.
            ws.emitEvent("approval.request", "rt-1", buildJsonObject {
                put("prompt_id", "prm_race_3")
                put("command", "cmd3")
                put("execution_generation", 1)
            })
            val ask3 = withTimeout(2_000L) {
                while (HermesGateway.pending.value.values.none { it.id == JsonPrimitive("prm_race_3") }) delay(10)
                HermesGateway.pending.value.values.single { it.id == JsonPrimitive("prm_race_3") }
            }
            ws.emitEvent("approval.settled", "rt-1", buildJsonObject { put("prompt_id", "prm_race_3") })
            assertEquals(
                HermesAnswerResult.HandledElsewhere,
                ask3.answer(buildJsonObject { put("choice", "once") }),
            )

            ws.emitEvent("turn.end", "rt-1", buildJsonObject {})
            val chunks = withTimeout(2_000L) { chunksDeferred.await() }
            val ends = chunks.filterIsInstance<StreamChunk.ServerToolEnd>()
            assertEquals(3, ends.size)
            for (end in ends) {
                assertEquals(ServerToolStatus.COMPLETED, end.status)
                assertEquals("已在其他客户端处理", end.metadata?.string("summary"))
            }
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `connection tester ephemeral gateway streams without persisting session or accepting server requests`() = runBlocking {
        val harness = FakeHermesServer()
        var saved: String? = "untouched"
        val gateway = harness.newGateway(
            initialStoredId = null,
            ephemeral = true,
            saveSessionId = { saved = it },
        )
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady()
            val caps = ws.awaitClientMethod("client.capabilities")
            assertEquals(false, (caps.params["server_requests"] as? JsonPrimitive)?.booleanOrNull)
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-ephemeral")
                put("stored_session_id", "stored-ephemeral")
            })
            withTimeout(2_000L) { connectJob.join() }

            val chunksDeferred = async(Dispatchers.Default) { gateway.submit("hello").toList() }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})
            ws.emitEvent("message.delta", "rt-ephemeral", buildJsonObject { put("text", "pong") })
            ws.emitEvent("turn.end", "rt-ephemeral", buildJsonObject {})

            val chunks = withTimeout(2_000L) { chunksDeferred.await() }
            val text = chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text }
            assertEquals("pong", text)
            assertEquals("untouched", saved)
        } finally {
            gateway.close()
        }
        assertNull(HermesGateway.pending.value.values.firstOrNull { it.params.string("session_id") == "rt-ephemeral" })
    }

    @Test
    fun `ephemeral gateway fails active turn immediately on socket drop instead of hanging`() = runBlocking {
        val harness = FakeHermesServer()
        val gateway = harness.newGateway(initialStoredId = null, ephemeral = true)
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-eph-drop")
                put("stored_session_id", "stored-eph-drop")
            })
            withTimeout(2_000L) { connectJob.join() }

            val chunks = gateway.submit("ping")
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})

            ws.fail(IOException("drop"))
            var caught: Throwable? = null
            try {
                withTimeout(2_000L) { chunks.toList() }
            } catch (e: Throwable) {
                caught = e
            }
            assertTrue("Expected IOException on ephemeral drop, got $caught", caught is IOException)
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `P0-2 open_requests and approval pending merge alias ids so approval settled clears card`() = runBlocking {
        val harness = FakeHermesServer()
        val conversationId = UUID.randomUUID().toString()
        val gateway = harness.newGateway(conversationId = conversationId, initialStoredId = "stored-alias")
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val resumeReq = ws.awaitClientMethod("session.resume")
            ws.replyResult(resumeReq.id, buildJsonObject {
                put("session_id", "rt-alias")
                put("stored_session_id", "stored-alias")
                put("running", true)
                put("open_requests", JsonArray(listOf(
                    buildJsonObject {
                        put("id", 99)
                        put("method", "approval")
                        put("params", buildJsonObject {
                            put("command", "rm -rf /tmp/demo")
                        })
                    },
                )))
            })
            val pendingReq = ws.awaitClientMethod("approval.pending")
            ws.replyResult(pendingReq.id, buildJsonObject {
                put("approvals", JsonArray(listOf(
                    buildJsonObject {
                        put("prompt_id", "prm_alias_99")
                        put("request_id", 99)
                        put("command", "rm -rf /tmp/demo")
                    },
                )))
            })
            withTimeout(2_000L) { connectJob.join() }

            assertEquals(1, HermesGateway.pending.value.values.count { it.conversationId == conversationId })
            // Settle using prompt_id alias even though card was registered via numeric open_requests id 99.
            ws.emitEvent("approval.settled", "rt-alias", buildJsonObject { put("prompt_id", "prm_alias_99") })
            assertEquals(0, HermesGateway.pending.value.values.count { it.conversationId == conversationId })
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `P1-6 session gone error on approval respond does not lie as handled elsewhere`() = runBlocking {
        val harness = FakeHermesServer()
        val conversationId = UUID.randomUUID().toString()
        val gateway = harness.newGateway(conversationId = conversationId, initialStoredId = null)
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-gone")
                put("stored_session_id", "stored-gone")
                put("authority_epoch", 1)
                put("execution_generation", 1)
            })
            withTimeout(2_000L) { connectJob.join() }

            val chunks = gateway.submit("run")
            val collectJob = launch(Dispatchers.Default) { chunks.toList() }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})

            ws.emitEvent("approval.request", "rt-gone", buildJsonObject {
                put("prompt_id", "prm_gone")
                put("command", "ls")
                put("execution_generation", 1)
            })
            val ask = withTimeout(2_000L) {
                while (HermesGateway.pending.value.values.none { it.id == JsonPrimitive("prm_gone") }) delay(10)
                HermesGateway.pending.value.values.single { it.id == JsonPrimitive("prm_gone") }
            }
            val ans = async(Dispatchers.Default) { ask.answer(buildJsonObject { put("choice", "once") }) }
            val respondReq = ws.awaitClientMethod("approval.respond")
            ws.replyError(respondReq.id, 4404L, "Session not found")

            val outcome = withTimeout(2_000L) { ans.await() }
            assertTrue("Expected Unconfirmed for gone session, got $outcome", outcome is HermesAnswerResult.Unconfirmed)
            assertTrue("Socket should disconnect to allow session self-healing", ws.closed)
            collectJob.cancelAndJoin()
        } finally {
            gateway.close()
        }
    }

    // ---- Test Fakes ----

    private data class ClientFrame(val id: Long, val method: String, val params: JsonObject)

    private inner class FakeHermesServer {
        val ticketRequests = AtomicInteger(0)
        private val sockets = CopyOnWriteArrayList<FakeWebSocket>()
        private val socketSignal = Channel<FakeWebSocket>(Channel.UNLIMITED)

        fun newGateway(
            conversationId: String = UUID.randomUUID().toString(),
            initialStoredId: String? = null,
            ephemeral: Boolean = false,
            answerAckTimeoutMs: Long = 2_000L,
            saveSessionId: (String?) -> Unit = {},
        ): HermesGateway = HermesGateway(
            baseUrl = "http://hermes.test",
            token = "tok",
            conversationId = conversationId,
            initialStoredId = initialStoredId,
            ephemeral = ephemeral,
            ticketCallFactory = Call.Factory { req ->
                val n = ticketRequests.incrementAndGet()
                FakeImmediateCall(req, """{"ticket":"ticket-$n"}""")
            },
            webSocketFactory = WebSocket.Factory { req, listener ->
                FakeWebSocket(req, listener).also {
                    sockets.add(it)
                    socketSignal.trySend(it)
                }
            },
            ticketTimeoutMs = 2_000L,
            connectTimeoutMs = 2_000L,
            interruptTimeoutMs = 2_000L,
            answerAckTimeoutMs = answerAckTimeoutMs,
            retryBaseDelayMs = 30L,
            saveSessionId = saveSessionId,
        )

        suspend fun awaitSocket(index: Int): FakeWebSocket = withTimeout(3_000L) {
            while (sockets.size <= index) {
                socketSignal.receive()
            }
            sockets[index]
        }
    }

    private inner class FakeWebSocket(
        private val req: Request,
        private val listener: WebSocketListener,
    ) : WebSocket {
        private val incoming = Channel<ClientFrame>(Channel.UNLIMITED)
        @Volatile
        var closed = false

        override fun request(): Request = req
        override fun queueSize(): Long = 0L

        override fun send(text: String): Boolean {
            if (closed) return false
            val obj = json.parseToJsonElement(text) as JsonObject
            val id = (obj["id"] as? JsonPrimitive)?.longOrNull ?: -1L
            val method = obj.string("method") ?: ""
            val params = obj["params"] as? JsonObject ?: buildJsonObject {}
            incoming.trySend(ClientFrame(id, method, params))
            return true
        }

        override fun send(bytes: ByteString): Boolean = false

        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            return true
        }

        override fun cancel() {
            closed = true
        }

        suspend fun awaitClientMethod(expected: String): ClientFrame = withTimeout(3_000L) {
            while (true) {
                val frame = incoming.receive()
                if (frame.method == expected) return@withTimeout frame
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }

        fun emitGatewayReady() {
            emitEvent("gateway.ready", null, buildJsonObject {})
        }

        fun emitEvent(type: String, sessionId: String?, payload: JsonObject) {
            val frame = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "event")
                put("params", buildJsonObject {
                    put("type", type)
                    if (sessionId != null) put("session_id", sessionId)
                    put("payload", payload)
                })
            }
            listener.onMessage(this, frame.toString())
        }

        fun replyResult(id: Long, result: JsonObject) {
            val frame = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("result", result)
            }
            listener.onMessage(this, frame.toString())
        }

        fun replyError(id: Long, code: Long, message: String) {
            val frame = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("error", buildJsonObject {
                    put("code", code)
                    put("message", message)
                })
            }
            listener.onMessage(this, frame.toString())
        }

        fun fail(cause: Throwable) {
            closed = true
            listener.onFailure(this, cause, null)
        }
    }

    private class FakeImmediateCall(
        private val req: Request,
        private val body: String,
        private val delegate: Call = baseCallFactory.newCall(req),
    ) : Call by delegate {
        private val executed = AtomicBoolean(false)
        private val canceled = AtomicBoolean(false)

        override fun request(): Request = req
        override fun execute(): Response = error("execute() must not be called; use cancellable enqueue()")
        override fun enqueue(responseCallback: Callback) {
            executed.set(true)
            val response = Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
            responseCallback.onResponse(this, response)
        }

        override fun cancel() {
            canceled.set(true)
        }

        override fun isExecuted(): Boolean = executed.get()
        override fun isCanceled(): Boolean = canceled.get()
        override fun clone(): Call = FakeImmediateCall(req, body)
    }

    private class FakeHangingCall(
        private val req: Request = Request.Builder().url("http://hermes.test/api/auth/ws-ticket").build(),
        private val delegate: Call = baseCallFactory.newCall(req),
    ) : Call by delegate {
        val enqueued = CompletableDeferred<Unit>()
        private val executed = AtomicBoolean(false)
        private val canceled = AtomicBoolean(false)

        override fun request(): Request = req
        override fun execute(): Response = error("execute() must not be called; use cancellable enqueue()")
        override fun enqueue(responseCallback: Callback) {
            executed.set(true)
            enqueued.complete(Unit)
            // Deliberately never invoke callback to simulate hung network request.
        }

        override fun cancel() {
            canceled.set(true)
        }

        override fun isExecuted(): Boolean = executed.get()
        override fun isCanceled(): Boolean = canceled.get()
        override fun clone(): Call = FakeHangingCall(req)
    }

    companion object {
        private val baseCallFactory: Call.Factory = OkHttpClient()
    }

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
}
