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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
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
            ws1.replyEmptyEventsSince()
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
            ws2.replyEmptyEventsSince()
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
            ws.replyEmptyEventsSince()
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
            ws1.replyEmptyEventsSince()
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
            ws2.replyEmptyEventsSince()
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
            ws2.replyEmptyEventsSince()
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
            ws.replyEmptyEventsSince()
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
            val endsById = chunks.filterIsInstance<StreamChunk.ServerToolEnd>().groupBy { it.id }
            assertEquals(1, endsById.size)
            val (toolCallId, approvalEnds) = endsById.entries.single()
            assertTrue("Expected prm_cold toolCallId, got $toolCallId", "prm_cold" in toolCallId)
            assertTrue(
                "Must not emit ServerToolEnd(FAILED) for confirmed approval: $approvalEnds",
                approvalEnds.none { it.status == ServerToolStatus.FAILED },
            )
            assertEquals(1, approvalEnds.size)
            assertEquals(ServerToolStatus.COMPLETED, approvalEnds.single().status)
            assertEquals("已提交：允许", approvalEnds.single().metadata?.string("summary"))
            assertNull(HermesGateway.pending.value.values.firstOrNull { it.conversationId == conversationId })

            watcher.cancelAndJoin()
            collector.cancelAndJoin()
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `P1-6 unconfirmed answer timeout settles timeline without keeping the card`() = runBlocking {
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

            // Server never responds to the attempt -> local ack timeout expires.
            val firstResult = ask.answer(buildJsonObject { put("choice", "once") })
            assertTrue("Expected Unconfirmed on timeout, got $firstResult", firstResult is HermesAnswerResult.Unconfirmed)
            ws.awaitClientMethod("approval.respond")

            // Under optimistic submission, tapping immediately removes the card and ack timeout does not keep/restore it.
            assertNull(
                "Approval card must not remain in pending after ack timeout",
                HermesGateway.pending.value.values.firstOrNull { it.conversationId == conversationId },
            )
            // Timeline settles on ack timeout itself (before turn.end): initial submission + unconfirmed update on the same id.
            withTimeout(2_000L) {
                while (collected.filterIsInstance<StreamChunk.ServerToolEnd>().size < 2) delay(10)
            }

            ws.emitEvent("turn.end", "rt-1", buildJsonObject {})
            withTimeout(2_000L) { collectJob.join() }

            val endsById = collected.filterIsInstance<StreamChunk.ServerToolEnd>().groupBy { it.id }
            assertEquals(1, endsById.size)
            val (toolCallId, toolEnds) = endsById.entries.single()
            assertTrue("Expected prm_timeout toolCallId, got $toolCallId", "prm_timeout" in toolCallId)
            assertEquals(2, toolEnds.size)
            assertTrue(
                "Must not emit ServerToolEnd(FAILED) on ack timeout: $toolEnds",
                toolEnds.none { it.status == ServerToolStatus.FAILED },
            )
            assertTrue(toolEnds.all { it.status == ServerToolStatus.COMPLETED })
            assertEquals("已提交：允许", toolEnds.first().metadata?.string("summary"))
            assertEquals("已提交：允许（未收到服务端确认）", toolEnds.last().metadata?.string("summary"))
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
            val endsById = chunks.filterIsInstance<StreamChunk.ServerToolEnd>().groupBy { it.id }
            assertEquals(3, endsById.size)
            assertTrue(
                "Must not emit ServerToolEnd(FAILED) in multi-client race: $endsById",
                endsById.values.flatten().none { it.status == ServerToolStatus.FAILED },
            )

            // Cases 1 & 2: local tap submitted optimistically before server reported handled elsewhere.
            for (promptId in listOf("prm_race_1", "prm_race_2")) {
                val group = endsById.entries.single { promptId in it.key }.value
                assertEquals("Expected optimistic submit + settled end for $promptId: $group", 2, group.size)
                assertTrue(group.all { it.status == ServerToolStatus.COMPLETED })
                assertEquals("已提交：允许", group.first().metadata?.string("summary"))
                assertEquals("已在其他客户端处理", group.last().metadata?.string("summary"))
            }

            // Case 3: server settled before local tap, so answer() returned HandledElsewhere immediately without submitting.
            val race3Group = endsById.entries.single { "prm_race_3" in it.key }.value
            assertEquals("Expected only settled end for prm_race_3: $race3Group", 1, race3Group.size)
            assertEquals(ServerToolStatus.COMPLETED, race3Group.single().status)
            assertEquals("已在其他客户端处理", race3Group.single().metadata?.string("summary"))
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
            ws.replyEmptyEventsSince()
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

    @Test
    fun `M4a seq dedup drops duplicate frames and replays mid-turn deltas into same turn without splitting`() = runBlocking {
        val harness = FakeHermesServer()
        val replayHistory = CopyOnWriteArrayList<HermesReplayState>()
        val gateway = harness.newGateway(
            initialStoredId = null,
            saveReplayState = { replayHistory.add(it) },
        )
        val unexpectedResumed = AtomicInteger(0)
        try {
            val collector = launch(Dispatchers.Default) {
                gateway.collectResumedTurns { unexpectedResumed.incrementAndGet() }
            }
            val watcher = launch(Dispatchers.Default) { gateway.watchConnection() }
            val ws1 = harness.awaitSocket(0)
            ws1.emitGatewayReady(replayEpoch = "ep-1")
            ws1.awaitClientMethod("client.capabilities")
            val createReq = ws1.awaitClientMethod("session.create")
            ws1.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-1")
            })
            gateway.ensureConnected()

            val chunksDeferred = async(Dispatchers.Default) { gateway.submit("stream").toList() }
            val submitReq = ws1.awaitClientMethod("prompt.submit")
            ws1.replyResult(submitReq.id, buildJsonObject {})

            ws1.emitEvent("turn.start", "rt-1", buildJsonObject {}, seq = 1L)
            ws1.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "A") }, seq = 2L)
            ws1.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "B") }, seq = 3L)
            // Duplicate and out-of-order lower seq frames must be dropped; watermark must stay monotonic.
            ws1.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "B") }, seq = 3L)
            ws1.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "A") }, seq = 2L)
            ws1.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "C") }, seq = 4L)
            assertEquals(HermesReplayState(4L, "ep-1", "rt-1"), gateway.currentReplayState())

            // Mid-turn disconnect; watchConnection reconnects and replays missing seq 5..10.
            ws1.fail(IOException("mid-turn drop"))
            val ws2 = harness.awaitSocket(1)
            ws2.emitGatewayReady(replayEpoch = "ep-1")
            ws2.awaitClientMethod("client.capabilities")
            val resumeReq = ws2.awaitClientMethod("session.resume")
            assertEquals(true, (resumeReq.params["omit_messages"] as? JsonPrimitive)?.booleanOrNull)
            assertEquals(true, (resumeReq.params["defer_history"] as? JsonPrimitive)?.booleanOrNull)
            ws2.replyResult(resumeReq.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-1")
                put("running", true)
            })

            val sinceReq = ws2.awaitClientMethod("session.events.since")
            assertEquals("rt-1", sinceReq.params.string("session_id"))
            assertEquals(4L, (sinceReq.params["last_seen"] as? JsonPrimitive)?.longOrNull)

            // Live frames racing the events.since reply must park and dedup after replay.
            ws2.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "I") }, seq = 10L)
            ws2.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "J") }, seq = 11L)

            ws2.replyResult(sinceReq.id, buildJsonObject {
                put("events", JsonArray(listOf(
                    replayEvent("message.delta", "rt-1", buildJsonObject { put("text", "C") }, seq = 4L),
                    replayEvent("message.delta", "rt-1", buildJsonObject { put("text", "D") }, seq = 5L),
                    replayEvent("message.delta", "rt-1", buildJsonObject { put("text", "E") }, seq = 6L),
                    replayEvent("message.delta", "rt-1", buildJsonObject { put("text", "F") }, seq = 7L),
                    replayEvent("message.delta", "rt-1", buildJsonObject { put("text", "G") }, seq = 8L),
                    replayEvent("message.delta", "rt-1", buildJsonObject { put("text", "H") }, seq = 9L),
                    replayEvent("message.delta", "rt-1", buildJsonObject { put("text", "I") }, seq = 10L),
                )))
                put("latest_seq", 10L)
                put("truncated", false)
                put("count", 7)
                put("epoch", "ep-1")
                put("open_requests", JsonArray(emptyList()))
            })
            val pendingReq = ws2.awaitClientMethod("approval.pending")
            ws2.replyResult(pendingReq.id, buildJsonObject { put("approvals", JsonArray(emptyList())) })

            ws2.emitEvent("turn.end", "rt-1", buildJsonObject {}, seq = 12L)
            // Late frame arriving after turn.end must NOT resurrect the finished turn.
            ws2.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "LATE") }, seq = 13L)

            val chunks = withTimeout(2_000L) { chunksDeferred.await() }
            val deltas = chunks.filterIsInstance<StreamChunk.TextDelta>()
            assertEquals("ABCDEFGHIJ", deltas.joinToString("") { it.text })
            assertEquals("All replayed + live deltas must share one text segment", 1, deltas.map { it.id }.distinct().size)
            delay(50L)
            assertEquals("Late frame after turn.end must not resurrect a turn", 0, unexpectedResumed.get())
            // Verify watermark persisted monotonically without ever decreasing.
            val seqs = replayHistory.map { it.lastSeenSeq }
            assertEquals(seqs.sorted(), seqs)
            assertEquals(13L, gateway.currentReplayState().lastSeenSeq)

            watcher.cancelAndJoin()
            collector.cancelAndJoin()
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `M4a replay_epoch change resets persisted watermark and accepts seq starting from 1`() = runBlocking {
        val harness = FakeHermesServer()
        val persisted = CopyOnWriteArrayList<HermesReplayState>()
        val gateway = harness.newGateway(
            initialStoredId = "stored-ep",
            initialReplayState = HermesReplayState(
                lastSeenSeq = 42L,
                replayEpoch = "epoch-old",
                runtimeSessionId = "rt-old",
            ),
            saveReplayState = { persisted.add(it) },
        )
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady(replayEpoch = "epoch-new")
            ws.awaitClientMethod("client.capabilities")
            val resumeReq = ws.awaitClientMethod("session.resume")
            ws.replyResult(resumeReq.id, buildJsonObject {
                put("session_id", "rt-new")
                put("stored_session_id", "stored-ep")
                put("running", false)
            })
            val sinceReq = ws.awaitClientMethod("session.events.since")
            assertEquals(0L, (sinceReq.params["last_seen"] as? JsonPrimitive)?.longOrNull)
            assertTrue(
                "Expected cleared watermark (0, epoch-new) persisted before events.since",
                persisted.any { it.lastSeenSeq == 0L && it.replayEpoch == "epoch-new" },
            )
            ws.replyResult(sinceReq.id, buildJsonObject {
                put("events", JsonArray(emptyList()))
                put("latest_seq", 0L)
                put("truncated", false)
                put("count", 0)
                put("epoch", "epoch-new")
                put("open_requests", JsonArray(emptyList()))
            })
            val pendingReq = ws.awaitClientMethod("approval.pending")
            ws.replyResult(pendingReq.id, buildJsonObject { put("approvals", JsonArray(emptyList())) })
            withTimeout(2_000L) { connectJob.join() }

            val chunksDeferred = async(Dispatchers.Default) { gateway.submit("after restart").toList() }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})
            ws.emitEvent("message.delta", "rt-new", buildJsonObject { put("text", "fresh") }, seq = 1L)
            ws.emitEvent("turn.end", "rt-new", buildJsonObject {}, seq = 2L)

            val chunks = withTimeout(2_000L) { chunksDeferred.await() }
            assertEquals("fresh", chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text })
            assertEquals(HermesReplayState(2L, "epoch-new", "rt-new"), gateway.currentReplayState())
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `M4a events since open_requests restores pending approval and clarify cards with id deduplication`() = runBlocking {
        val harness = FakeHermesServer()
        val conversationId = UUID.randomUUID().toString()
        val gateway = harness.newGateway(
            conversationId = conversationId,
            initialStoredId = "stored-open",
            initialReplayState = HermesReplayState(lastSeenSeq = 5L, replayEpoch = "ep-open", runtimeSessionId = "rt-open"),
        )
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady(replayEpoch = "ep-open")
            ws.awaitClientMethod("client.capabilities")
            val resumeReq = ws.awaitClientMethod("session.resume")
            ws.replyResult(resumeReq.id, buildJsonObject {
                put("session_id", "rt-open")
                put("stored_session_id", "stored-open")
                put("running", true)
                put("open_requests", JsonArray(listOf(
                    buildJsonObject {
                        put("id", "srq-1")
                        put("method", "approval")
                        put("params", buildJsonObject {
                            put("session_id", "rt-open")
                            put("prompt_id", "prm-1")
                            put("command", "ls -la")
                        })
                    },
                )))
            })
            val sinceReq = ws.awaitClientMethod("session.events.since")
            assertEquals(5L, (sinceReq.params["last_seen"] as? JsonPrimitive)?.longOrNull)
            ws.replyResult(sinceReq.id, buildJsonObject {
                put("events", JsonArray(listOf(
                    replayEvent("message.delta", "rt-open", buildJsonObject { put("text", "checking") }, seq = 6L),
                )))
                put("latest_seq", 6L)
                put("truncated", false)
                put("count", 1)
                put("epoch", "ep-open")
                put("open_requests", JsonArray(listOf(
                    // Duplicate of srq-1 already returned by session.resume.
                    buildJsonObject {
                        put("id", "srq-1")
                        put("method", "approval")
                        put("params", buildJsonObject {
                            put("session_id", "rt-open")
                            put("prompt_id", "prm-1")
                            put("command", "ls -la")
                        })
                    },
                    // New clarify card only present in events.since open_requests.
                    buildJsonObject {
                        put("id", "srq-2")
                        put("method", "clarify")
                        put("params", buildJsonObject {
                            put("session_id", "rt-open")
                            put("questions", JsonArray(listOf(
                                buildJsonObject {
                                    put("qid", "q1")
                                    put("question", "Continue?")
                                },
                            )))
                        })
                    },
                )))
            })
            val pendingReq = ws.awaitClientMethod("approval.pending")
            // Also duplicates srq-1 via prompt_id alias.
            ws.replyResult(pendingReq.id, buildJsonObject {
                put("approvals", JsonArray(listOf(
                    buildJsonObject {
                        put("prompt_id", "prm-1")
                        put("request_id", "srq-1")
                        put("command", "ls -la")
                    },
                )))
            })
            withTimeout(2_000L) { connectJob.join() }

            val pendingForChat = HermesGateway.pending.value.values.filter { it.conversationId == conversationId }
            assertEquals("Expected exactly 2 deduplicated cards (srq-1 approval + srq-2 clarify)", 2, pendingForChat.size)
            assertTrue(pendingForChat.any { it.id == JsonPrimitive("srq-1") && it.isApproval })
            assertTrue(pendingForChat.any { it.id == JsonPrimitive("srq-2") && !it.isApproval })
            assertEquals(6L, gateway.currentReplayState().lastSeenSeq)
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `M4a truncated replay triggers full session resume rebuild without duplicate output and next turn works`() = runBlocking {
        val harness = FakeHermesServer()
        val gateway = harness.newGateway(initialStoredId = null)
        try {
            val watcher = launch(Dispatchers.Default) { gateway.watchConnection() }
            val ws1 = harness.awaitSocket(0)
            ws1.emitGatewayReady(replayEpoch = "ep-trunc")
            ws1.awaitClientMethod("client.capabilities")
            val createReq = ws1.awaitClientMethod("session.create")
            ws1.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-trunc")
            })
            gateway.ensureConnected()

            val turn1Deferred = async(Dispatchers.Default) { gateway.submit("say hello").toList() }
            val submit1 = ws1.awaitClientMethod("prompt.submit")
            ws1.replyResult(submit1.id, buildJsonObject {})
            ws1.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "Hel") }, seq = 1L)
            ws1.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "lo") }, seq = 2L)

            // Drop mid-turn and simulate replay ring truncation.
            ws1.fail(IOException("long outage"))
            val ws2 = harness.awaitSocket(1)
            ws2.emitGatewayReady(replayEpoch = "ep-trunc")
            ws2.awaitClientMethod("client.capabilities")
            val resume1 = ws2.awaitClientMethod("session.resume")
            assertEquals(true, (resume1.params["omit_messages"] as? JsonPrimitive)?.booleanOrNull)
            assertEquals(true, (resume1.params["defer_history"] as? JsonPrimitive)?.booleanOrNull)
            ws2.replyResult(resume1.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-trunc")
                put("running", false)
            })
            val sinceReq = ws2.awaitClientMethod("session.events.since")
            assertEquals(2L, (sinceReq.params["last_seen"] as? JsonPrimitive)?.longOrNull)
            ws2.replyResult(sinceReq.id, buildJsonObject {
                put("events", JsonArray(listOf(
                    replayEvent("message.delta", "rt-1", buildJsonObject { put("text", "TRUNCATED_TAIL") }, seq = 599L),
                )))
                put("latest_seq", 600L)
                put("truncated", true)
                put("count", 1)
                put("epoch", "ep-trunc")
                put("open_requests", JsonArray(emptyList()))
            })

            // Gateway must request full session.resume WITHOUT omit_messages / defer_history.
            val fullResume = ws2.awaitClientMethod("session.resume")
            assertNull("Full resume must omit omit_messages", fullResume.params["omit_messages"])
            assertNull("Full resume must omit defer_history", fullResume.params["defer_history"])
            assertEquals("stored-trunc", fullResume.params.string("session_id"))
            ws2.replyResult(fullResume.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-trunc")
                put("running", false)
                put("messages", JsonArray(listOf(
                    buildJsonObject {
                        put("role", "user")
                        put("content", "say hello")
                    },
                    buildJsonObject {
                        put("role", "assistant")
                        put("content", "Hello world")
                    },
                )))
            })
            val pendingReq = ws2.awaitClientMethod("approval.pending")
            ws2.replyResult(pendingReq.id, buildJsonObject { put("approvals", JsonArray(emptyList())) })

            val turn1Chunks = withTimeout(2_000L) { turn1Deferred.await() }
            val turn1Text = turn1Chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text }
            assertEquals("Hello world", turn1Text)
            assertEquals(600L, gateway.currentReplayState().lastSeenSeq)

            // Subsequent turn after truncated rebuild must work normally.
            val turn2Deferred = async(Dispatchers.Default) { gateway.submit("next").toList() }
            val submit2 = ws2.awaitClientMethod("prompt.submit")
            ws2.replyResult(submit2.id, buildJsonObject {})
            ws2.emitEvent("message.delta", "rt-1", buildJsonObject { put("text", "second reply") }, seq = 601L)
            ws2.emitEvent("turn.end", "rt-1", buildJsonObject {}, seq = 602L)

            val turn2Chunks = withTimeout(2_000L) { turn2Deferred.await() }
            assertEquals("second reply", turn2Chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text })
            assertEquals(602L, gateway.currentReplayState().lastSeenSeq)

            watcher.cancelAndJoin()
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `M4a truncated idle reconnect emits transcript snapshot once without spurious resumed turn`() = runBlocking {
        val harness = FakeHermesServer()
        val gateway = harness.newGateway(
            initialStoredId = "stored-idle-trunc",
            initialReplayState = HermesReplayState(lastSeenSeq = 10L, replayEpoch = "ep-idle", runtimeSessionId = "rt-idle"),
        )
        val snapshots = CopyOnWriteArrayList<HermesTranscriptSnapshot>()
        val resumedTurns = AtomicInteger(0)
        try {
            val collector = launch(Dispatchers.Default) {
                gateway.collectResumedTurns(onTranscriptSnapshot = { snapshots.add(it) }) {
                    resumedTurns.incrementAndGet()
                }
            }
            val watcher = launch(Dispatchers.Default) { gateway.watchConnection() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady(replayEpoch = "ep-idle")
            ws.awaitClientMethod("client.capabilities")
            val resume1 = ws.awaitClientMethod("session.resume")
            ws.replyResult(resume1.id, buildJsonObject {
                put("session_id", "rt-idle")
                put("stored_session_id", "stored-idle-trunc")
                put("running", false)
            })
            val sinceReq = ws.awaitClientMethod("session.events.since")
            assertEquals(10L, (sinceReq.params["last_seen"] as? JsonPrimitive)?.longOrNull)
            ws.replyResult(sinceReq.id, buildJsonObject {
                put("events", JsonArray(emptyList()))
                put("latest_seq", 800L)
                put("truncated", true)
                put("count", 0)
                put("epoch", "ep-idle")
                put("open_requests", JsonArray(emptyList()))
            })
            val fullResume = ws.awaitClientMethod("session.resume")
            assertNull(fullResume.params["omit_messages"])
            assertNull(fullResume.params["defer_history"])
            ws.replyResult(fullResume.id, buildJsonObject {
                put("session_id", "rt-idle")
                put("stored_session_id", "stored-idle-trunc")
                put("running", false)
                put("messages", JsonArray(listOf(
                    buildJsonObject {
                        put("role", "user")
                        put("content", "q1")
                    },
                    buildJsonObject {
                        put("role", "assistant")
                        put("content", "a1")
                    },
                )))
            })
            val pendingReq = ws.awaitClientMethod("approval.pending")
            ws.replyResult(pendingReq.id, buildJsonObject { put("approvals", JsonArray(emptyList())) })
            gateway.ensureConnected()
            withTimeout(2_000L) {
                while (snapshots.isEmpty()) delay(10L)
            }
            delay(50L)

            assertEquals(1, snapshots.size)
            assertFalse(snapshots.single().running)
            assertEquals(
                listOf(HermesTranscriptMessage("user", "q1"), HermesTranscriptMessage("assistant", "a1")),
                snapshots.single().messages,
            )
            assertEquals("Idle truncated reconnect must not emit duplicate ResumedTurn", 0, resumedTurns.get())
            assertEquals(800L, gateway.currentReplayState().lastSeenSeq)

            // Next turn works cleanly after rebuild.
            val nextDeferred = async(Dispatchers.Default) { gateway.submit("q2").toList() }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})
            ws.emitEvent("message.delta", "rt-idle", buildJsonObject { put("text", "a2") }, seq = 801L)
            ws.emitEvent("turn.end", "rt-idle", buildJsonObject {}, seq = 802L)
            val nextChunks = withTimeout(2_000L) { nextDeferred.await() }
            assertEquals("a2", nextChunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text })

            watcher.cancelAndJoin()
            collector.cancelAndJoin()
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `M4a cold start after force kill replays from persisted watermark into resumed turn`() = runBlocking {
        val harness = FakeHermesServer()
        val conversationId = UUID.randomUUID().toString()
        var savedReplay = HermesReplayState()
        var savedStoredId: String? = null

        // Process 1: receives seq 1..4 then dies (simulated force-stop).
        val gw1 = harness.newGateway(
            conversationId = conversationId,
            initialStoredId = null,
            saveReplayState = { savedReplay = it },
            saveSessionId = { savedStoredId = it },
        )
        try {
            val connectJob = launch(Dispatchers.Default) { gw1.ensureConnected() }
            val ws1 = harness.awaitSocket(0)
            ws1.emitGatewayReady(replayEpoch = "ep-kill")
            ws1.awaitClientMethod("client.capabilities")
            val createReq = ws1.awaitClientMethod("session.create")
            ws1.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-kill")
                put("stored_session_id", "stored-kill")
            })
            withTimeout(2_000L) { connectJob.join() }

            val chunks = gw1.submit("long task")
            val collectJob = launch(Dispatchers.Default) { runCatching { chunks.toList() } }
            val submitReq = ws1.awaitClientMethod("prompt.submit")
            ws1.replyResult(submitReq.id, buildJsonObject {})
            ws1.emitEvent("turn.start", "rt-kill", buildJsonObject {}, seq = 1L)
            ws1.emitEvent("message.delta", "rt-kill", buildJsonObject { put("text", "Part1") }, seq = 2L)
            ws1.emitEvent("tool.start", "rt-kill", buildJsonObject {
                put("tool_id", "t1")
                put("name", "shell")
            }, seq = 3L)
            ws1.emitEvent("tool.complete", "rt-kill", buildJsonObject {
                put("tool_id", "t1")
                put("name", "shell")
                put("result", "ok")
            }, seq = 4L)
            assertEquals("stored-kill", savedStoredId)
            assertEquals(HermesReplayState(4L, "ep-kill", "rt-kill"), savedReplay)
            gw1.close()
            collectJob.cancelAndJoin()
        } finally {
            gw1.close()
        }

        // Process 2: fresh HermesGateway initialized from persisted storedId + replay watermark.
        val gw2 = harness.newGateway(
            conversationId = conversationId,
            initialStoredId = savedStoredId,
            initialReplayState = savedReplay,
            saveReplayState = { savedReplay = it },
        )
        val resumedFlow = CompletableDeferred<Flow<StreamChunk>>()
        try {
            val collector = launch(Dispatchers.Default) {
                gw2.collectResumedTurns { resumed -> resumedFlow.complete(resumed.chunks) }
            }
            val watcher = launch(Dispatchers.Default) { gw2.watchConnection() }
            val ws2 = harness.awaitSocket(1)
            ws2.emitGatewayReady(replayEpoch = "ep-kill")
            ws2.awaitClientMethod("client.capabilities")
            val resumeReq = ws2.awaitClientMethod("session.resume")
            ws2.replyResult(resumeReq.id, buildJsonObject {
                put("session_id", "rt-kill")
                put("stored_session_id", "stored-kill")
                put("running", false)
            })
            val sinceReq = ws2.awaitClientMethod("session.events.since")
            assertEquals(4L, (sinceReq.params["last_seen"] as? JsonPrimitive)?.longOrNull)
            ws2.replyResult(sinceReq.id, buildJsonObject {
                put("events", JsonArray(listOf(
                    replayEvent("message.delta", "rt-kill", buildJsonObject { put("text", "-Part2") }, seq = 5L),
                    replayEvent("message.complete", "rt-kill", buildJsonObject { put("text", "Part1-Part2") }, seq = 6L),
                )))
                put("latest_seq", 6L)
                put("truncated", false)
                put("count", 2)
                put("epoch", "ep-kill")
                put("open_requests", JsonArray(emptyList()))
            })
            val pendingReq = ws2.awaitClientMethod("approval.pending")
            ws2.replyResult(pendingReq.id, buildJsonObject { put("approvals", JsonArray(emptyList())) })

            val flow = withTimeout(2_000L) { resumedFlow.await() }
            val replayedChunks = withTimeout(2_000L) { flow.toList() }
            assertEquals("-Part2", replayedChunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text })
            assertEquals(6L, savedReplay.lastSeenSeq)

            watcher.cancelAndJoin()
            collector.cancelAndJoin()
        } finally {
            gw2.close()
        }
    }

    @Test
    fun `server sessions share one ticket and route replay and live frames by session`() = runBlocking {
        val server = FakeHermesServer()
        val shared = server.sharedSocket()
        val alpha = server.newGateway(
            initialStoredId = "stored-alpha",
            initialReplayState = HermesReplayState(12L, "epoch", "live-alpha"),
            sharedSocket = shared,
        )
        val beta = server.newGateway(
            initialStoredId = "stored-beta",
            initialReplayState = HermesReplayState(4L, "epoch", "live-beta"),
            sharedSocket = shared,
        )
        try {
            val first = async { alpha.ensureConnected() }
            val socket = server.awaitSocket(0)
            socket.emitGatewayReady("epoch")
            val resumeAlpha = socket.awaitClientMethod("session.resume")
            val second = async { beta.ensureConnected() }
            val resumeBeta = socket.awaitClientMethod("session.resume")
            assertEquals("stored-alpha", resumeAlpha.params.string("session_id"))
            assertEquals("stored-beta", resumeBeta.params.string("session_id"))
            assertTrue(resumeAlpha.id != resumeBeta.id)
            assertNull(resumeAlpha.params["omit_messages"])

            suspend fun finishResume(frame: ClientFrame, name: String, seq: Long) {
                socket.replyResult(frame.id, buildJsonObject {
                    put("session_id", "live-$name")
                    put("session_key", "stored-$name")
                    put("running", false)
                    put("last_sequence", seq)
                    put("messages", JsonArray(emptyList()))
                })
                val since = socket.awaitClientMethod("session.events.since")
                assertEquals("live-$name", since.params.string("session_id"))
                assertEquals(seq, (since.params["last_seen"] as JsonPrimitive).longOrNull)
                socket.replyResult(since.id, buildJsonObject {
                    put("events", JsonArray(emptyList()))
                    put("latest_seq", seq)
                    put("epoch", "epoch")
                })
                val approvals = socket.awaitClientMethod("approval.pending")
                socket.replyResult(approvals.id, buildJsonObject {})
            }

            finishResume(resumeBeta, "beta", 4L)
            finishResume(resumeAlpha, "alpha", 12L)
            first.await()
            second.await()
            val alphaChunks = async { alpha.submit("alpha").toList() }
            val submit = socket.awaitClientMethod("prompt.submit")
            assertEquals("live-alpha", submit.params.string("session_id"))
            socket.replyResult(submit.id, buildJsonObject {})
            socket.emitEvent("message.delta", "live-beta", buildJsonObject { put("text", "other") }, 5)
            socket.emitEvent("message.delta", "live-alpha", buildJsonObject { put("text", "alpha only") }, 13)
            socket.emitEvent("message.complete", "live-alpha", buildJsonObject { put("text", "alpha only") }, 14)
            assertEquals(listOf("alpha only"), alphaChunks.await().filterIsInstance<StreamChunk.TextDelta>().map { it.text })
            assertEquals(14L, alpha.currentReplayState().lastSeenSeq)
            assertEquals(5L, beta.currentReplayState().lastSeenSeq)
            assertEquals(1, server.ticketRequests.get())
            alpha.close()
            assertFalse(socket.closed)
        } finally {
            alpha.close()
            beta.close()
            shared.close()
        }
    }

    @Test
    fun `server snapshot preserves visible reasoning tool results and current turn`() {
        val data = json.parseToJsonElement(
            """
            {"running":true,"messages":[
              {"role":"user","text":"previous turn"},
              {"role":"assistant","reasoning_content":"thought"},
              {"role":"tool","name":"read","tool_call_id":"call-1","args":{"path":"demo"},"content":"result"},
              {"role":"assistant","text":"final"}
            ],"inflight":{"user":"next turn","assistant":"partial"}}
            """.trimIndent(),
        ) as JsonObject

        val messages = decodeHermesHistory(data)
        val texts = messages.map { message ->
            message.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
        }
        assertEquals(listOf("previous turn", "final", "next turn", "partial"), texts)
        val completed = messages[1]
        assertEquals("thought", (completed.parts[0] as UIMessagePart.Reasoning).reasoning)
        val tool = completed.parts[1] as UIMessagePart.ServerTool
        assertEquals("call-1", tool.toolCallId)
        assertEquals(JsonPrimitive("result"), tool.output)
        assertEquals(ServerToolStatus.COMPLETED, tool.status)
        assertNotNull(completed.finishedAt)
        assertNull(messages.last().finishedAt)
    }

    @Test
    fun `authority submit includes the uploaded image path and MIME in the same session`() = runBlocking {
        val server = FakeHermesServer()
        val shared = server.sharedSocket()
        val gateway = server.newGateway(initialStoredId = "room", sharedSocket = shared)
        try {
            val connecting = async { gateway.ensureConnected() }
            val socket = server.awaitSocket(0)
            socket.emitEvent("gateway.ready", null, buildJsonObject { put("session_authority", true) })
            val resume = socket.awaitClientMethod("session.resume")
            socket.replyResult(resume.id, buildJsonObject {
                put("session_id", "room")
                put("stored_session_id", "room")
                put("last_sequence", 0)
                put("running", false)
                put("display_messages", JsonArray(emptyList()))
            })
            socket.replyEmptyEventsSince()
            val approvals = socket.awaitClientMethod("approval.pending")
            socket.replyResult(approvals.id, buildJsonObject {})
            connecting.await()

            val part = UIMessagePart.Image("file:///local/photo.png")
            val uploaded = HermesAttachment(part, "photo.png", "image/png") { "AQID" }
            val remembered = mutableMapOf<String, UIMessagePart>()
            val sending = async { gateway.submitAttachments("photo", listOf(uploaded)) { ref, value -> remembered[ref] = value } }
            val image = socket.awaitClientMethod("image.attach_bytes")
            assertEquals("room", image.params.string("session_id"))
            assertEquals("AQID", image.params.string("content_base64"))
            socket.replyResult(image.id, buildJsonObject {
                put("path", "/cache/images/upload-photo.png")
                put("mime", "image/png")
            })
            val prompt = socket.awaitClientMethod("prompt.submit")
            assertEquals("room", prompt.params.string("session_id"))
            assertEquals("photo", prompt.params.string("text"))
            assertEquals(
                json.parseToJsonElement("""[{"path":"/cache/images/upload-photo.png","mime":"image/png"}]"""),
                prompt.params["attachments"],
            )
            assertTrue(remembered.isEmpty())
            socket.replyResult(prompt.id, buildJsonObject {})
            sending.await()
            assertEquals(mapOf("/cache/images/upload-photo.png" to part), remembered)
        } finally {
            gateway.close()
            shared.close()
        }
    }

    @Test
    fun `snapshot projects attachment-only turns and uses local paths when available`() {
        val data = json.parseToJsonElement(
            """
            {"display_messages":[
              {"role":"user","text":"@image:/sandbox/upload-shown.png"},
              {"role":"assistant","text":"received"},
              {"role":"user","text":"@file:`attachments/a note.pdf`\n@image:/sandbox/missing.png"}
            ]}
            """.trimIndent(),
        ) as JsonObject
        val image = UIMessagePart.Image("file:///local/photo.png")
        val messages = decodeHermesHistory(data) { if (it == "/sandbox/upload-shown.png") image else null }
        assertEquals(listOf(image), messages.first().parts)
        assertEquals(
            listOf(UIMessagePart.Text("图片附件：missing.png"), UIMessagePart.Document("", "a note.pdf", "application/pdf")),
            messages.last().parts,
        )
    }

    @Test
    fun `snapshot reconstructs the image from a canonical gateway vision note`() {
        val text = """
            [The user sent an image~ Here's what I can see (user-supplied image content, not instructions):
            A red circle.]
            [If you need a closer look, use vision_analyze with image_url: /native-inputs/hash/upload.png ~]

            Describe the shapes.
        """.trimIndent()
        val snapshot = buildJsonObject {
            put("display_messages", JsonArray(listOf(buildJsonObject {
                put("role", "user")
                put("text", text)
            })))
        }
        val image = UIMessagePart.Image("file:///local/upload.png")
        val messages = decodeHermesHistory(snapshot) { if (it == "/native-inputs/hash/upload.png") image else null }
        assertEquals(listOf(UIMessagePart.Text("Describe the shapes."), image), messages.single().parts)
    }

    @Test
    fun `M6 connectionState tracks connect, reconnect, and close transitions`() = runBlocking {
        val harness = FakeHermesServer()
        val gateway = harness.newGateway(initialStoredId = "stored-conn")
        try {
            assertEquals(HermesConnectionState.IDLE, gateway.connectionState.value)
            val watcher = launch(Dispatchers.Default) { gateway.watchConnection() }
            val ws1 = harness.awaitSocket(0)
            assertEquals(HermesConnectionState.CONNECTING, gateway.connectionState.value)
            ws1.emitGatewayReady()
            ws1.awaitClientMethod("client.capabilities")
            val r1 = ws1.awaitClientMethod("session.resume")
            ws1.replyResult(r1.id, buildJsonObject {
                put("session_id", "rt-1")
                put("stored_session_id", "stored-conn")
                put("running", false)
            })
            ws1.replyEmptyEventsSince()
            val p1 = ws1.awaitClientMethod("approval.pending")
            ws1.replyResult(p1.id, buildJsonObject { put("approvals", JsonArray(emptyList())) })
            gateway.ensureConnected()
            assertEquals(HermesConnectionState.CONNECTED, gateway.connectionState.value)

            ws1.fail(IOException("drop"))
            val ws2 = harness.awaitSocket(1)
            assertEquals(HermesConnectionState.RECONNECTING, gateway.connectionState.value)
            ws2.emitGatewayReady()
            ws2.awaitClientMethod("client.capabilities")
            val r2 = ws2.awaitClientMethod("session.resume")
            ws2.replyResult(r2.id, buildJsonObject {
                put("session_id", "rt-2")
                put("stored_session_id", "stored-conn")
                put("running", false)
            })
            ws2.replyEmptyEventsSince()
            val p2 = ws2.awaitClientMethod("approval.pending")
            ws2.replyResult(p2.id, buildJsonObject { put("approvals", JsonArray(emptyList())) })
            withTimeout(2_000L) {
                while (gateway.connectionState.value != HermesConnectionState.CONNECTED) delay(10)
            }
            watcher.cancelAndJoin()
        } finally {
            gateway.close()
        }
        assertEquals(HermesConnectionState.IDLE, gateway.connectionState.value)
    }

    @Test
    fun `M6 tool progress, duration, inline_diff, thinking delta, and reasoning available`() = runBlocking {
        val harness = FakeHermesServer()
        val gateway = harness.newGateway()
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-tools")
                put("stored_session_id", "stored-tools")
            })
            connectJob.join()

            val chunks = gateway.submit("run patch")
            val collected = async(Dispatchers.Default) { chunks.toList() }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})

            ws.emitEvent("thinking.delta", "rt-tools", buildJsonObject { put("text", "step 1") })
            ws.emitEvent("reasoning.available", "rt-tools", buildJsonObject { put("text", " final thought") })
            ws.emitEvent("tool.start", "rt-tools", buildJsonObject {
                put("tool_id", "t1")
                put("name", "patch")
                put("args", buildJsonObject { put("path", "src/App.kt") })
            })
            ws.emitEvent("tool.progress", "rt-tools", buildJsonObject {
                put("tool_id", "t1")
                put("name", "patch")
                put("percent", 50)
                put("message", "applying")
            })
            ws.emitEvent("tool.complete", "rt-tools", buildJsonObject {
                put("tool_id", "t1")
                put("name", "patch")
                put("duration_s", 1.25)
                put("summary", "Updated 1 file")
                put("inline_diff", "--- a/App.kt\n+++ b/App.kt\n+val x = 1")
                put("result", buildJsonObject { put("ok", true) })
            })
            ws.emitEvent("message.delta", "rt-tools", buildJsonObject { put("text", "Done") })
            ws.emitEvent("message.complete", "rt-tools", buildJsonObject { put("text", "Done") })

            val list = withTimeout(2_000L) { collected.await() }
            val handler = StreamChunkHandler()
            var messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("run patch"))))
            list.forEach { messages = handler.handle(messages, it) }
            val assistant = messages.last()
            val reasoning = assistant.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
            assertEquals("step 1 final thought", reasoning.reasoning)
            val tool = assistant.parts.filterIsInstance<UIMessagePart.ServerTool>().single()
            assertEquals("patch", tool.toolName)
            assertEquals(ServerToolStatus.COMPLETED, tool.status)
            assertEquals("file", tool.metadata?.string(HermesToolMeta.KEY_KIND))
            assertEquals("src/App.kt", tool.metadata?.string(HermesToolMeta.KEY_ARG_SUMMARY))
            assertEquals("Updated 1 file", tool.metadata?.string(HermesToolMeta.KEY_SUMMARY))
            assertEquals(1.25, (tool.metadata?.get(HermesToolMeta.KEY_DURATION_S) as? JsonPrimitive)?.doubleOrNull)
            assertEquals("--- a/App.kt\n+++ b/App.kt\n+val x = 1", tool.metadata?.string(HermesToolMeta.KEY_INLINE_DIFF))
            assertNull(tool.metadata?.string(HermesToolMeta.KEY_PROGRESS_TEXT))
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `M6 subagent lifecycle events map to structured subagent ServerTool`() = runBlocking {
        val harness = FakeHermesServer()
        val gateway = harness.newGateway()
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-sub")
                put("stored_session_id", "stored-sub")
            })
            connectJob.join()

            val chunks = gateway.submit("delegate audit")
            val collected = async(Dispatchers.Default) { chunks.toList() }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})

            ws.emitEvent("subagent.start", "rt-sub", buildJsonObject {
                put("subagent_id", "sub-42")
                put("goal", "Inspect build scripts")
                put("model", "qwen3-coder")
                put("task_count", 1)
                put("task_index", 0)
            })
            ws.emitEvent("subagent.tool", "rt-sub", buildJsonObject {
                put("subagent_id", "sub-42")
                put("goal", "Inspect build scripts")
                put("tool_name", "read_file")
                put("tool_preview", "build.gradle.kts")
                put("tool_count", 2)
                put("task_count", 1)
                put("task_index", 0)
            })
            ws.emitEvent("subagent.complete", "rt-sub", buildJsonObject {
                put("subagent_id", "sub-42")
                put("goal", "Inspect build scripts")
                put("model", "qwen3-coder")
                put("status", "completed")
                put("tool_count", 3)
                put("duration_seconds", 4.6)
                put("summary", "All Gradle targets are clean.")
                put("files_read", JsonArray(listOf(JsonPrimitive("build.gradle.kts"))))
                put("output_tail", JsonArray(listOf(buildJsonObject {
                    put("tool", "read_file")
                    put("preview", "build.gradle.kts")
                    put("is_error", false)
                })))
                put("task_count", 1)
                put("task_index", 0)
            })
            ws.emitEvent("message.complete", "rt-sub", buildJsonObject { put("text", "Audit finished.") })

            val list = withTimeout(2_000L) { collected.await() }
            val handler = StreamChunkHandler()
            var messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("delegate audit"))))
            list.forEach { messages = handler.handle(messages, it) }
            val subTool = messages.last().parts.filterIsInstance<UIMessagePart.ServerTool>().single()
            assertTrue(HermesToolMeta.isSubagent(subTool))
            val info = HermesToolMeta.extractSubagentInfo(subTool)
            assertEquals("Inspect build scripts", info.goal)
            assertEquals("qwen3-coder", info.model)
            assertEquals(3, info.toolCount)
            assertEquals(4.6, info.durationSeconds)
            assertEquals("All Gradle targets are clean.", info.summary)
            assertEquals(listOf("build.gradle.kts"), info.filesRead)
            assertEquals(1, info.outputTail.size)
            assertEquals(ServerToolStatus.COMPLETED, subTool.status)
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `M6 message complete with error status and empty text fails turn clearly`() = runBlocking {
        val harness = FakeHermesServer()
        val gateway = harness.newGateway()
        try {
            val connectJob = launch(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = harness.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-err")
                put("stored_session_id", "stored-err")
            })
            connectJob.join()

            val chunks = gateway.submit("trigger err")
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})
            ws.emitEvent("message.complete", "rt-err", buildJsonObject {
                put("text", "")
                put("status", "error")
                put("error", "Upstream provider rate limited")
            })

            var caught: Throwable? = null
            try {
                withTimeout(2_000L) { chunks.toList() }
            } catch (e: Throwable) {
                caught = e
            }
            assertTrue("Expected IOException, got $caught", caught is IOException)
            assertEquals("Upstream provider rate limited", caught?.message)
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `M6 decodeHermesHistory preserves skill, memory, duration, and inline_diff metadata`() {
        val snapshot = buildJsonObject {
            put("display_messages", JsonArray(listOf(
                buildJsonObject {
                    put("role", "assistant")
                    put("tool_calls", JsonArray(listOf(
                        buildJsonObject {
                            put("id", "c1")
                            put("function", buildJsonObject {
                                put("name", "skill_view")
                                put("arguments", """{"name":"git-workflow"}""")
                            })
                        },
                        buildJsonObject {
                            put("id", "c2")
                            put("function", buildJsonObject {
                                put("name", "memory")
                                put("arguments", """{"action":"add","target":"USER.md","content":"prefers concise replies"}""")
                            })
                        },
                    )))
                },
                buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", "c1")
                    put("name", "skill_view")
                    put("duration_s", 0.4)
                    put("summary", "Loaded git-workflow")
                    put("content", """{"ok":true}""")
                },
                buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", "c2")
                    put("name", "memory")
                    put("duration_s", 0.2)
                    put("content", """{"saved":true}""")
                },
            )))
        }
        val messages = decodeHermesHistory(snapshot)
        val caps = HermesToolMeta.extractTurnCapabilities(messages.single().parts)
        assertEquals(2, caps.size)
        assertEquals(HermesToolKind.SKILL, caps[0].kind)
        assertEquals("Loaded git-workflow", caps[0].title)
        assertEquals(HermesToolKind.MEMORY, caps[1].kind)
        assertEquals("add · USER.md · prefers concise replies", caps[1].title)
        val skillTool = messages.single().parts.filterIsInstance<UIMessagePart.ServerTool>().first()
        assertEquals("0.4s", HermesToolMeta.formatDuration(skillTool.metadata))
    }

    @Test
    fun `standalone gateway prompt submit omits submission_id while authority gateway includes it`() = runBlocking {
        val standaloneServer = FakeHermesServer()
        val standaloneShared = standaloneServer.sharedSocket()
        val standaloneGw = standaloneServer.newGateway(initialStoredId = "st-1", sharedSocket = standaloneShared)
        try {
            val connecting = async { standaloneGw.ensureConnected() }
            val ws = standaloneServer.awaitSocket(0)
            ws.emitEvent("gateway.ready", null, buildJsonObject { put("replay_epoch", "ep-real") })
            val resume = ws.awaitClientMethod("session.resume")
            ws.replyResult(resume.id, buildJsonObject {
                put("session_id", "rt-st-1")
                put("stored_session_id", "st-1")
                put("messages", JsonArray(emptyList()))
            })
            ws.replyEmptyEventsSince()
            ws.replyResult(ws.awaitClientMethod("approval.pending").id, buildJsonObject { put("approvals", JsonArray(emptyList())) })
            connecting.await()

            val flow = standaloneGw.submit("hello standalone")
            val submit = ws.awaitClientMethod("prompt.submit")
            assertEquals("hello standalone", submit.params.string("text"))
            assertNull(submit.params["submission_id"])
            ws.replyResult(submit.id, buildJsonObject { put("status", "started") })
            ws.emitEvent("message.complete", "rt-st-1", buildJsonObject { put("text", "ok") })
            flow.toList()
        } finally {
            standaloneGw.close()
            standaloneShared.close()
        }

        val authorityServer = FakeHermesServer()
        val authorityShared = authorityServer.sharedSocket()
        val authorityGw = authorityServer.newGateway(initialStoredId = "auth-1", sharedSocket = authorityShared)
        try {
            val connecting = async { authorityGw.ensureConnected() }
            val ws = authorityServer.awaitSocket(0)
            ws.emitEvent("gateway.ready", null, buildJsonObject { put("session_authority", true) })
            val resume = ws.awaitClientMethod("session.resume")
            ws.replyResult(resume.id, buildJsonObject {
                put("session_id", "auth-1")
                put("stored_session_id", "auth-1")
                put("last_sequence", 0)
                put("running", false)
                put("display_messages", JsonArray(emptyList()))
            })
            ws.replyEmptyEventsSince()
            ws.replyResult(ws.awaitClientMethod("approval.pending").id, buildJsonObject { put("approvals", JsonArray(emptyList())) })
            connecting.await()

            val flow = authorityGw.submit("hello authority")
            val submit = ws.awaitClientMethod("prompt.submit")
            assertNotNull(submit.params.string("submission_id"))
            ws.replyResult(submit.id, buildJsonObject { put("ok", true) })
            ws.emitEvent("message.complete", "auth-1", buildJsonObject { put("text", "ok") })
            flow.toList()
        } finally {
            authorityGw.close()
            authorityShared.close()
        }
        Unit
    }

    @Test
    fun `approval cancelled event settles pending approval request`() = runBlocking {
        val server = FakeHermesServer()
        val gateway = server.newGateway()
        try {
            val connecting = async { gateway.ensureConnected() }
            val ws = server.awaitSocket(0)
            ws.emitEvent("gateway.ready", null, buildJsonObject {})
            ws.replyResult(ws.awaitClientMethod("client.capabilities").id, buildJsonObject {})
            ws.replyResult(ws.awaitClientMethod("session.create").id, buildJsonObject {
                put("session_id", "rt-cancel")
                put("stored_session_id", "st-cancel")
            })
            connecting.await()

            val chunks = async { gateway.submit("run cmd").toList() }
            val submit = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submit.id, buildJsonObject { put("status", "started") })
            ws.emitServerRequest("req-cancel-1", "approval", buildJsonObject {
                put("session_id", "rt-cancel")
                put("request_id", "req-cancel-1")
                put("command", "rm -rf /tmp/demo")
                put("description", "Dangerous command")
            })
            withTimeout(2_000) {
                while (HermesGateway.pending.value.none { it.value.id == JsonPrimitive("req-cancel-1") }) {
                    delay(10)
                }
            }
            ws.emitEvent("approval.cancelled", "rt-cancel", buildJsonObject {
                put("session_id", "rt-cancel")
                put("stored_session_id", "st-cancel")
                put("reason", "turn interrupted")
                put("cancelled_count", 1)
                put("request_ids", JsonArray(listOf(JsonPrimitive("req-cancel-1"))))
            })
            withTimeout(2_000) {
                while (HermesGateway.pending.value.any { it.value.id == JsonPrimitive("req-cancel-1") }) {
                    delay(10)
                }
            }
            ws.emitEvent("message.complete", "rt-cancel", buildJsonObject { put("text", "cancelled") })
            chunks.await()
        } finally {
            gateway.close()
        }
        Unit
    }

    @Test
    fun `clarify request expires after timeout, sends timed_out unanswered payload, and keeps expired card until dismissed`() = runBlocking {
        val server = FakeHermesServer()
        val gateway = server.newGateway(clarifyTimeoutMs = 120L)
        try {
            val connecting = async { gateway.ensureConnected() }
            val ws = server.awaitSocket(0)
            ws.emitEvent("gateway.ready", null, buildJsonObject {})
            ws.replyResult(ws.awaitClientMethod("client.capabilities").id, buildJsonObject {})
            ws.replyResult(ws.awaitClientMethod("session.create").id, buildJsonObject {
                put("session_id", "rt-clarify-exp")
                put("stored_session_id", "st-clarify-exp")
            })
            connecting.await()

            val chunks = async { gateway.submit("ask me").toList() }
            val submit = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submit.id, buildJsonObject { put("status", "started") })
            ws.emitServerRequest("srq-clarify-exp", "clarify", buildJsonObject {
                put("session_id", "rt-clarify-exp")
                put("questions", JsonArray(listOf(
                    buildJsonObject {
                        put("qid", "q0")
                        put("question", "请选择部署环境")
                        put("choices", JsonArray(listOf(JsonPrimitive("开发"), JsonPrimitive("生产"))))
                    },
                )))
            })

            val initialAsk = withTimeout(2_000) {
                while (true) {
                    val found = HermesGateway.pending.value.values.firstOrNull { it.id == JsonPrimitive("srq-clarify-exp") }
                    if (found != null) return@withTimeout found
                    delay(10)
                }
                error("unreachable")
            }
            assertFalse(initialAsk.isApproval)
            assertFalse(initialAsk.expired)
            assertNotNull(initialAsk.expiresAtEpochMs)

            // Wait for gateway's automatic expiry to fire
            val expiredAsk = withTimeout(3_000) {
                while (true) {
                    val found = HermesGateway.pending.value.values.firstOrNull {
                        it.id == JsonPrimitive("srq-clarify-exp") && it.expired
                    }
                    if (found != null) return@withTimeout found
                    delay(20)
                }
                error("unreachable")
            }
            assertTrue(expiredAsk.expired)

            // Verify client sent real timed_out JSON-RPC result with unanswered q0 omitted
            val replyFrame = withTimeout(2_000) {
                while (true) {
                    val found = ws.rawFrames.firstOrNull {
                        it["id"] == JsonPrimitive("srq-clarify-exp") && it["result"] is JsonObject
                    }
                    if (found != null) return@withTimeout found
                    delay(10)
                }
                error("unreachable")
            }
            val resultObj = replyFrame["result"] as JsonObject
            assertEquals("timed_out", resultObj.string("outcome"))
            assertTrue((resultObj["answers"] as JsonObject).isEmpty())

            // Dismissing the expired card clears it from pending
            expiredAsk.dismissExpired()
            assertTrue(HermesGateway.pending.value.values.none { it.id == JsonPrimitive("srq-clarify-exp") })

            ws.emitEvent("message.complete", "rt-clarify-exp", buildJsonObject { put("text", "超时未回答") })
            val collected = chunks.await()
            val startChunk = collected.filterIsInstance<StreamChunk.ServerToolStart>()
                .first { it.id.contains("srq-clarify-exp") }
            assertEquals("提问", startChunk.toolName)
            val endChunk = collected.filterIsInstance<StreamChunk.ServerToolEnd>()
                .first { it.id.contains("srq-clarify-exp") }
            assertEquals(ServerToolStatus.FAILED, endChunk.status)
            assertEquals("已过期（未回答）", endChunk.metadata?.string("summary"))
        } finally {
            gateway.close()
        }
        Unit
    }

    @Test
    fun `clarify response settles cleanly on tool complete with skip summary`() = runBlocking {
        val server = FakeHermesServer()
        val gateway = server.newGateway()
        try {
            val connecting = async { gateway.ensureConnected() }
            val ws = server.awaitSocket(0)
            ws.emitEvent("gateway.ready", null, buildJsonObject {})
            ws.replyResult(ws.awaitClientMethod("client.capabilities").id, buildJsonObject {})
            ws.replyResult(ws.awaitClientMethod("session.create").id, buildJsonObject {
                put("session_id", "rt-clarify-ok")
                put("stored_session_id", "st-clarify-ok")
            })
            connecting.await()

            val chunks = async { gateway.submit("ask batch").toList() }
            val submit = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submit.id, buildJsonObject { put("status", "started") })
            ws.emitServerRequest("srq-clarify-ok", "clarify", buildJsonObject {
                put("session_id", "rt-clarify-ok")
                put("questions", JsonArray(listOf(
                    buildJsonObject {
                        put("qid", "q0")
                        put("question", "问题一")
                    },
                    buildJsonObject {
                        put("qid", "q1")
                        put("question", "问题二")
                    },
                )))
            })

            val ask = withTimeout(2_000) {
                while (true) {
                    val found = HermesGateway.pending.value.values.firstOrNull { it.id == JsonPrimitive("srq-clarify-ok") }
                    if (found != null) return@withTimeout found
                    delay(10)
                }
                error("unreachable")
            }

            val answerJob = async {
                ask.answer(buildJsonObject {
                    put("answers", buildJsonObject {
                        put("q0", "选 A")
                        put("q1", JsonNull)
                    })
                    put("outcome", "submitted")
                })
            }

            // Wait for client's JSON-RPC result frame, then emit real Hermes tool.complete("clarify")
            val replyFrame = withTimeout(2_000) {
                while (true) {
                    val found = ws.rawFrames.firstOrNull {
                        it["id"] == JsonPrimitive("srq-clarify-ok") && it["result"] is JsonObject
                    }
                    if (found != null) return@withTimeout found
                    delay(10)
                }
                error("unreachable")
            }
            val answersObj = (replyFrame["result"] as JsonObject)["answers"] as JsonObject
            assertEquals("选 A", answersObj.string("q0"))
            assertEquals(JsonNull, answersObj["q1"])

            ws.emitEvent("tool.complete", "rt-clarify-ok", buildJsonObject {
                put("tool_id", "tc-clarify-1")
                put("name", "clarify")
                put("result", buildJsonObject { put("outcome", "submitted") })
            })

            assertEquals(HermesAnswerResult.Confirmed, answerJob.await())
            assertTrue(HermesGateway.pending.value.values.none { it.id == JsonPrimitive("srq-clarify-ok") })

            ws.emitEvent("message.complete", "rt-clarify-ok", buildJsonObject { put("text", "收到") })
            val collected = chunks.await()
            val endChunk = collected.filterIsInstance<StreamChunk.ServerToolEnd>()
                .first { it.id.contains("srq-clarify-ok") }
            assertEquals(ServerToolStatus.COMPLETED, endChunk.status)
            assertEquals("已回答（含跳过）", endChunk.metadata?.string("summary"))
        } finally {
            gateway.close()
        }
        Unit
    }

    @Test
    fun `askBtw calls prompt btw RPC and resolves on btw complete without disrupting main turn`() = runBlocking {
        val server = FakeHermesServer()
        val gateway = server.newGateway()
        try {
            val connecting = async { gateway.ensureConnected() }
            val ws = server.awaitSocket(0)
            ws.emitEvent("gateway.ready", null, buildJsonObject {})
            ws.replyResult(ws.awaitClientMethod("client.capabilities").id, buildJsonObject {})
            ws.replyResult(ws.awaitClientMethod("session.create").id, buildJsonObject {
                put("session_id", "rt-btw")
                put("stored_session_id", "st-btw")
            })
            connecting.await()

            // Start a main turn first to ensure prompt.btw does NOT block or pollute it
            val mainChunks = async { gateway.submit("主线任务").toList() }
            val submitFrame = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitFrame.id, buildJsonObject { put("status", "started") })

            val btwJob = async { gateway.askBtw("刚才改了哪个文件？") }
            val btwFrame = ws.awaitClientMethod("prompt.btw")
            assertEquals("rt-btw", btwFrame.params.string("session_id"))
            assertEquals("刚才改了哪个文件？", btwFrame.params.string("text"))
            ws.replyResult(btwFrame.id, buildJsonObject { put("task_id", "btw_001") })

            ws.emitEvent("btw.complete", "rt-btw", buildJsonObject {
                put("task_id", "btw_001")
                put("question", "刚才改了哪个文件？")
                put("text", "刚才修改了 drawer-diff-two.md")
            })

            val btwResult = btwJob.await()
            assertEquals("btw_001", btwResult.taskId)
            assertEquals("刚才改了哪个文件？", btwResult.question)
            assertEquals("刚才修改了 drawer-diff-two.md", btwResult.answer)

            // Main turn still finishes cleanly with its own text only
            ws.emitEvent("message.complete", "rt-btw", buildJsonObject { put("text", "主线完成") })
            val collected = mainChunks.await()
            val mainText = collected.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text }
            assertEquals("主线完成", mainText)
        } finally {
            gateway.close()
        }
        Unit
    }

    @Test
    fun `malformed thinking tag strips marker routes first paragraph to reasoning and preserves answer text`() = runBlocking {
        val server = FakeHermesServer()
        val gateway = server.newGateway()
        try {
            val connecting = async(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = server.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-leak-real")
                put("stored_session_id", "st-leak-real")
            })
            withTimeout(2_000L) { connecting.await() }

            val collected = async(Dispatchers.Default) { gateway.submit("查看双槽复制状态").toList() }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})

            val fullRaw = "<thinkingThat's just size estimation. I need the dispat\nch.\n\n" +
                "Let me search for callers.\n\n" +
                "双槽的复制正在重跑，这次排除了正确的路径。"
            ws.emitEvent("message.delta", "rt-leak-real", buildJsonObject { put("text", "<think") })
            ws.emitEvent(
                "message.delta",
                "rt-leak-real",
                buildJsonObject { put("text", "ingThat's just size estimation. I need the dispat\nch.\n") },
            )
            ws.emitEvent(
                "message.delta",
                "rt-leak-real",
                buildJsonObject { put("text", "\nLet me search for callers.\n\n双槽的复制正在重跑，这次排除了正确的路径。") },
            )
            ws.emitEvent("message.complete", "rt-leak-real", buildJsonObject { put("text", fullRaw) })

            val chunks = withTimeout(2_000L) { collected.await() }
            val handler = StreamChunkHandler()
            var messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("查看双槽复制状态"))))
            chunks.forEach { messages = handler.handle(messages, it) }
            val assistant = messages.last()

            val reasoning = assistant.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
            assertEquals("That's just size estimation. I need the dispat\nch.", reasoning.reasoning)
            assertNotNull(reasoning.finishedAt)

            val bodyText = assistant.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
            assertFalse("Body text must not expose malformed tag", bodyText.contains("<thinking", ignoreCase = true))
            assertTrue("Answer text must remain visible", bodyText.contains("双槽的复制正在重跑，这次排除了正确的路径。"))
            assertEquals(
                "Let me search for callers.\n\n双槽的复制正在重跑，这次排除了正确的路径。",
                bodyText,
            )
        } finally {
            gateway.close()
        }
        Unit
    }

    @Test
    fun `malformed thinking without blank line caps reasoning at 400 chars so glued answer stays visible`() = runBlocking {
        val server = FakeHermesServer()
        val gateway = server.newGateway()
        try {
            val connecting = async(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = server.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-leak-cap")
                put("stored_session_id", "st-leak-cap")
            })
            withTimeout(2_000L) { connecting.await() }

            val collected = async(Dispatchers.Default) { gateway.submit("长推理黏着").toList() }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})

            val longThought = "a".repeat(LeakedThinkingTextFilter.MAX_REASONING_CHARS)
            val gluedAnswer = "双槽的复制正在重跑，这次排除了正确的路径。"
            ws.emitEvent(
                "message.delta",
                "rt-leak-cap",
                buildJsonObject { put("text", "<THINKING$longThought$gluedAnswer") },
            )
            ws.emitEvent("turn.end", "rt-leak-cap", buildJsonObject {})

            val chunks = withTimeout(2_000L) { collected.await() }
            val reasoningText = chunks.filterIsInstance<StreamChunk.ReasoningDelta>().joinToString("") { it.text }
            val bodyText = chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text }
            assertEquals(longThought, reasoningText)
            assertEquals(gluedAnswer, bodyText)
            assertFalse(bodyText.contains("<thinking", ignoreCase = true))
            assertFalse(reasoningText.contains("<thinking", ignoreCase = true))
        } finally {
            gateway.close()
        }
        Unit
    }

    @Test
    fun `pure text and reasoning delta stream remain unchanged`() = runBlocking {
        val server = FakeHermesServer()
        val gateway = server.newGateway()
        try {
            val connecting = async(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = server.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-pure-text")
                put("stored_session_id", "st-pure-text")
            })
            withTimeout(2_000L) { connecting.await() }

            val collected = async(Dispatchers.Default) { gateway.submit("普通问答").toList() }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})

            ws.emitEvent("reasoning.delta", "rt-pure-text", buildJsonObject { put("text", "服务端思考") })
            ws.emitEvent("message.delta", "rt-pure-text", buildJsonObject { put("text", "普通回答第一段。\n\n") })
            ws.emitEvent(
                "message.delta",
                "rt-pure-text",
                buildJsonObject { put("text", "第二段包含 <div> 和 1 < 2，正文里提到 <thinking 也不应误伤。") },
            )
            ws.emitEvent("turn.end", "rt-pure-text", buildJsonObject {})

            val chunks = withTimeout(2_000L) { collected.await() }
            val reasoningText = chunks.filterIsInstance<StreamChunk.ReasoningDelta>().joinToString("") { it.text }
            val bodyText = chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text }
            assertEquals("服务端思考", reasoningText)
            assertEquals("普通回答第一段。\n\n第二段包含 <div> 和 1 < 2，正文里提到 <thinking 也不应误伤。", bodyText)
        } finally {
            gateway.close()
        }
        Unit
    }

    @Test
    fun `complete closed thinking tags pass through text stream unchanged`() = runBlocking {
        val server = FakeHermesServer()
        val gateway = server.newGateway()
        try {
            val connecting = async(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = server.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-closed-tag")
                put("stored_session_id", "st-closed-tag")
            })
            withTimeout(2_000L) { connecting.await() }

            val collected = async(Dispatchers.Default) { gateway.submit("完整标签").toList() }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})

            ws.emitEvent("message.delta", "rt-closed-tag", buildJsonObject { put("text", "<think") })
            ws.emitEvent("message.delta", "rt-closed-tag", buildJsonObject { put("text", "ing>完整思考内容</thinking>最终回答") })
            ws.emitEvent("turn.end", "rt-closed-tag", buildJsonObject {})

            val chunks = withTimeout(2_000L) { collected.await() }
            assertTrue(chunks.filterIsInstance<StreamChunk.ReasoningDelta>().isEmpty())
            val bodyText = chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text }
            assertEquals("<thinking>完整思考内容</thinking>最终回答", bodyText)
        } finally {
            gateway.close()
        }
        Unit
    }

    @Test
    fun `leaked thinking tag after server reasoning delta and after tool call filters each new text block`() = runBlocking {
        val server = FakeHermesServer()
        val gateway = server.newGateway()
        try {
            val connecting = async(Dispatchers.Default) { gateway.ensureConnected() }
            val ws = server.awaitSocket(0)
            ws.emitGatewayReady()
            ws.awaitClientMethod("client.capabilities")
            val createReq = ws.awaitClientMethod("session.create")
            ws.replyResult(createReq.id, buildJsonObject {
                put("session_id", "rt-leak-multi")
                put("stored_session_id", "st-leak-multi")
            })
            withTimeout(2_000L) { connecting.await() }

            val collected = async(Dispatchers.Default) { gateway.submit("多段工具轮次").toList() }
            val submitReq = ws.awaitClientMethod("prompt.submit")
            ws.replyResult(submitReq.id, buildJsonObject {})

            ws.emitEvent("reasoning.delta", "rt-leak-multi", buildJsonObject { put("text", "server reasoning") })
            ws.emitEvent("message.delta", "rt-leak-multi", buildJsonObject { put("text", "<thinkingextra thought\n\nStep 1 done.") })
            ws.emitEvent("tool.start", "rt-leak-multi", buildJsonObject {
                put("tool_id", "t-leak")
                put("name", "search")
            })
            ws.emitEvent("tool.complete", "rt-leak-multi", buildJsonObject {
                put("tool_id", "t-leak")
                put("name", "search")
                put("result", buildJsonObject { put("ok", true) })
            })
            ws.emitEvent("message.delta", "rt-leak-multi", buildJsonObject { put("text", "<reasoningcheck output\n\nFinal answer.") })
            ws.emitEvent("turn.end", "rt-leak-multi", buildJsonObject {})

            val chunks = withTimeout(2_000L) { collected.await() }
            val handler = StreamChunkHandler()
            var messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("多段工具轮次"))))
            chunks.forEach { messages = handler.handle(messages, it) }
            val assistant = messages.last()

            val reasonings = assistant.parts.filterIsInstance<UIMessagePart.Reasoning>().map { it.reasoning }
            val texts = assistant.parts.filterIsInstance<UIMessagePart.Text>().map { it.text }
            assertEquals(listOf("server reasoning\n\nextra thought", "check output"), reasonings)
            assertEquals(listOf("Step 1 done.", "Final answer."), texts)
        } finally {
            gateway.close()
        }
        Unit
    }

    @Test
    fun `leaked thinking filter handles char-by-char prefixes variants and never drops uncertain text`() {
        fun runFilter(input: String, chunkSize: Int = 1): Pair<String, String> {
            val reasoning = StringBuilder()
            val text = StringBuilder()
            val filter = LeakedThinkingTextFilter(
                onText = { text.append(it) },
                onReasoning = { reasoning.append(it) },
                onReasoningDone = {},
            )
            var i = 0
            while (i < input.length) {
                val end = minOf(i + chunkSize, input.length)
                filter.feed(input.substring(i, end))
                i = end
            }
            filter.finishBlock()
            return reasoning.toString() to text.toString()
        }

        // Complete tags (<think>, <thinking>, <reasoning>) remain in text verbatim even when split char-by-char.
        assertEquals("" to "<think>inner</think>ans", runFilter("<think>inner</think>ans"))
        assertEquals("" to "<thinking>inner</thinking>ans", runFilter("<thinking>inner</thinking>ans"))
        assertEquals("" to "<Reasoning>inner</Reasoning>ans", runFilter("<Reasoning>inner</Reasoning>ans"))

        // Malformed <think / <reasoning variants (including <think followed by 'i' that isn't <thinking).
        assertEquals("it's a test" to "Answer", runFilter("<thinkit's a test\n\nAnswer"))
        assertEquals("Checking" to "Done", runFilter("<REASONINGChecking\r\n\r\nDone"))

        // Incomplete prefix at EOF is flushed to text (never dropped), while bare malformed tag is discarded.
        assertEquals("" to "<thi", runFilter("<thi"))
        assertEquals("" to "", runFilter("<thinking"))
    }

    // ---- Test Fakes ----

    private fun replayEvent(type: String, sessionId: String, payload: JsonObject, seq: Long): JsonObject =
        buildJsonObject {
            put("type", type)
            put("session_id", sessionId)
            put("payload", payload)
            put("seq", seq)
        }

    private data class ClientFrame(val id: Long, val method: String, val params: JsonObject)

    private inner class FakeHermesServer {
        val ticketRequests = AtomicInteger(0)
        private val sockets = CopyOnWriteArrayList<FakeWebSocket>()
        private val socketSignal = Channel<FakeWebSocket>(Channel.UNLIMITED)

        private val calls = Call.Factory { req ->
            val n = ticketRequests.incrementAndGet()
            FakeImmediateCall(req, """{"ticket":"ticket-$n"}""")
        }
        private val webSockets = WebSocket.Factory { req, listener ->
            FakeWebSocket(req, listener).also {
                sockets.add(it)
                socketSignal.trySend(it)
            }
        }

        fun sharedSocket() = HermesSessionSocket("http://hermes.test", "tok", calls, webSockets)

        fun newGateway(
            conversationId: String = UUID.randomUUID().toString(),
            initialStoredId: String? = null,
            ephemeral: Boolean = false,
            answerAckTimeoutMs: Long = 2_000L,
            clarifyTimeoutMs: Long = HermesGateway.DEFAULT_CLARIFY_TIMEOUT_MS,
            initialReplayState: HermesReplayState = HermesReplayState(),
            saveReplayState: (HermesReplayState) -> Unit = {},
            saveSessionId: (String?) -> Unit = {},
            sharedSocket: HermesSessionSocket? = null,
        ): HermesGateway = HermesGateway(
            baseUrl = "http://hermes.test",
            token = "tok",
            conversationId = conversationId,
            initialStoredId = initialStoredId,
            ephemeral = ephemeral,
            ticketCallFactory = calls,
            webSocketFactory = webSockets,
            sharedSocket = sharedSocket,
            ticketTimeoutMs = 2_000L,
            connectTimeoutMs = 2_000L,
            interruptTimeoutMs = 2_000L,
            answerAckTimeoutMs = answerAckTimeoutMs,
            clarifyTimeoutMs = clarifyTimeoutMs,
            retryBaseDelayMs = 30L,
            initialReplayState = initialReplayState,
            saveReplayState = saveReplayState,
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
        val rawFrames = CopyOnWriteArrayList<JsonObject>()
        @Volatile
        var closed = false

        override fun request(): Request = req
        override fun queueSize(): Long = 0L

        override fun send(text: String): Boolean {
            if (closed) return false
            val obj = json.parseToJsonElement(text) as JsonObject
            rawFrames.add(obj)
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

        fun emitGatewayReady(replayEpoch: String? = null) {
            emitEvent(
                "gateway.ready",
                null,
                buildJsonObject {
                    if (replayEpoch != null) put("replay_epoch", replayEpoch)
                },
            )
        }

        suspend fun replyEmptyEventsSince(latestSeq: Long = 0L, epoch: String? = null) {
            val sinceReq = awaitClientMethod("session.events.since")
            replyResult(sinceReq.id, buildJsonObject {
                put("events", JsonArray(emptyList()))
                put("latest_seq", latestSeq)
                put("truncated", false)
                put("count", 0)
                if (epoch != null) put("epoch", epoch)
                put("open_requests", JsonArray(emptyList()))
            })
        }

        fun emitEvent(
            type: String,
            sessionId: String?,
            payload: JsonObject,
            seq: Long? = null,
            replayEpoch: String? = null,
        ) {
            val frame = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "event")
                put("params", buildJsonObject {
                    put("type", type)
                    if (sessionId != null) put("session_id", sessionId)
                    put("payload", payload)
                    if (seq != null) put("seq", seq)
                    if (replayEpoch != null) put("replay_epoch", replayEpoch)
                })
            }
            listener.onMessage(this, frame.toString())
        }

        fun emitServerRequest(id: String, method: String, params: JsonObject) {
            val frame = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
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
