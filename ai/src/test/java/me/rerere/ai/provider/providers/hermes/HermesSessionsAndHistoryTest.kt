package me.rerere.ai.provider.providers.hermes

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessagePart
import okhttp3.Call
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

class HermesSessionsAndHistoryTest {

    @Test
    fun `isExcludedHermesSession filters cron and automated sources while keeping interactive chats`() {
        val cronRow = parseHermesSessionSummary(
            buildJsonObject {
                put("id", "20261205_220700_abc123")
                put("title", "rikkahub-hermes-nightly · Dec 05 22:07")
                put("source", "cron")
                put("started_at", 1_764_943_620.0)
                put("message_count", 4)
            },
        )!!
        assertTrue(isExcludedHermesSession(cronRow))

        val oneshot = HermesSessionSummary("s1", "tmp", "", 1.0, 2, source = "oneshot")
        val subagent = HermesSessionSummary("s2", "sub", "", 1.0, 2, source = "subagent")
        val webhook = HermesSessionSummary("s3", "hook", "", 1.0, 2, source = "webhook")
        val byCronJobId = HermesSessionSummary("s4", "job", "", 1.0, 2, source = "", cronJobId = "job-99")
        val legacyPrefix = HermesSessionSummary("cron_nightly_1", "nightly", "", 1.0, 2, source = "")
        assertTrue(isExcludedHermesSession(oneshot))
        assertTrue(isExcludedHermesSession(subagent))
        assertTrue(isExcludedHermesSession(webhook))
        assertTrue(isExcludedHermesSession(byCronJobId))
        assertTrue(isExcludedHermesSession(legacyPrefix))

        val desktop = HermesSessionSummary("s10", "RikkaHub", "ok", 10.0, 530, lastActive = 20.0, source = "desktop")
        val gui = HermesSessionSummary("s11", "Mobile", "hi", 10.0, 4, source = "gui")
        val tui = HermesSessionSummary("s12", "Terminal", "hi", 10.0, 6, source = "tui")
        val cli = HermesSessionSummary("s13", "CLI", "hi", 10.0, 3, source = "cli")
        assertFalse(isExcludedHermesSession(desktop))
        assertFalse(isExcludedHermesSession(gui))
        assertFalse(isExcludedHermesSession(tui))
        assertFalse(isExcludedHermesSession(cli))
        assertEquals(20.0, desktop.effectiveUpdatedAt, 0.001)
    }

    @Test
    fun `parseHermesSessionSummary extracts and normalizes workspace while mapping default or blank to null`() {
        val byString = parseHermesSessionSummary(
            buildJsonObject {
                put("id", "s-ws-1")
                put("title", "Test")
                put("workspace", "testproject")
            },
        )!!
        assertEquals("testproject", byString.workspace)

        val byObject = parseHermesSessionSummary(
            buildJsonObject {
                put("id", "s-ws-2")
                put("workspace", buildJsonObject { put("name", "alpha-app") })
            },
        )!!
        assertEquals("alpha-app", byObject.workspace)

        val byPath = parseHermesSessionSummary(
            buildJsonObject {
                put("id", "s-ws-3")
                put("workspace_path", "/home/ants/work/testproject/")
            },
        )!!
        assertEquals("testproject", byPath.workspace)

        val byMetadata = parseHermesSessionSummary(
            buildJsonObject {
                put("id", "s-ws-4")
                put("metadata", buildJsonObject { put("project", "beta") })
            },
        )!!
        assertEquals("beta", byMetadata.workspace)

        val defaultWs = parseHermesSessionSummary(
            buildJsonObject {
                put("id", "s-ws-5")
                put("workspace", "default")
            },
        )!!
        assertNull(defaultWs.workspace)

        val noWs = parseHermesSessionSummary(
            buildJsonObject {
                put("id", "s-ws-6")
                put("title", "Unfiled")
            },
        )!!
        assertNull(noWs.workspace)
    }

    @Test
    fun `parseHermesMessagesPage respects order=latest echo guard and computes hasMore`() {
        val latestFull = parseHermesMessagesPage(
            fallbackSessionId = "s-1",
            requestedLimit = 2,
            requestedOffset = 0,
            payload = buildJsonObject {
                put("session_id", "s-1")
                put("messages", buildJsonArray {
                    add(buildJsonObject { put("id", 10); put("role", "user"); put("content", "a") })
                    add(buildJsonObject { put("id", 11); put("role", "assistant"); put("content", "b") })
                })
                put("pagination", buildJsonObject {
                    put("limit", 2)
                    put("offset", 0)
                    put("order", "latest")
                    put("returned", 2)
                })
            },
        )
        assertTrue(latestFull.orderHonored)
        assertTrue(latestFull.hasMore)

        val latestTail = parseHermesMessagesPage(
            fallbackSessionId = "s-1",
            requestedLimit = 30,
            requestedOffset = 30,
            payload = buildJsonObject {
                put("session_id", "s-1")
                put("messages", buildJsonArray {
                    add(buildJsonObject { put("id", 1); put("role", "user"); put("content", "first") })
                })
                put("pagination", buildJsonObject {
                    put("limit", 30)
                    put("offset", 30)
                    put("order", "latest")
                    put("returned", 1)
                })
            },
        )
        assertTrue(latestTail.orderHonored)
        assertFalse(latestTail.hasMore)

        val unhonoredOrder = parseHermesMessagesPage(
            fallbackSessionId = "s-1",
            requestedLimit = 2,
            requestedOffset = 0,
            payload = buildJsonObject {
                put("session_id", "s-1")
                put("messages", buildJsonArray {
                    add(buildJsonObject { put("id", 1); put("role", "user"); put("content", "a") })
                    add(buildJsonObject { put("id", 2); put("role", "assistant"); put("content", "b") })
                })
                put("pagination", buildJsonObject {
                    put("limit", 2)
                    put("offset", 0)
                    put("order", "oldest")
                    put("returned", 2)
                })
            },
        )
        assertFalse(unhonoredOrder.orderHonored)
        assertFalse(unhonoredOrder.hasMore)
    }

    @Test
    fun `decodeHermesHistoryRows skips hidden rows, prefers display_content, merges tools, and keeps stable IDs across page prepend`() {
        val olderRows = listOf(
            buildJsonObject {
                put("id", 100)
                put("role", "user")
                put("content", "scaffold hidden")
                put("display_kind", "hidden")
            },
            buildJsonObject {
                put("id", 101)
                put("role", "user")
                put("content", "raw carrier")
                put("display_content", "用户原文")
                put("timestamp", 1_700_000_001.0)
            },
            buildJsonObject {
                put("id", 102)
                put("role", "assistant")
                put("content", "开始检查")
                put("tool_calls", """[{"id":"tc-1","function":{"name":"terminal","arguments":"{\"command\":\"pwd\"}"}}]""")
                put("timestamp", 1_700_000_002.0)
            },
        )
        val recentRows = listOf(
            buildJsonObject {
                put("id", 103)
                put("role", "tool")
                put("tool_call_id", "tc-1")
                put("tool_name", "terminal")
                put("content", """{"exit_code":1,"error":"boom"}""")
                put("display_metadata", buildJsonObject {
                    put("duration_s", 1.25)
                    put("inline_diff", "--- a\n+++ b\n+fix")
                })
                put("timestamp", 1_700_000_003.0)
            },
            buildJsonObject {
                put("id", 104)
                put("role", "user")
                put("content", "最新消息")
                put("timestamp", 1_700_000_004.0)
            },
            buildJsonObject {
                put("id", 105)
                put("role", "assistant")
                put("content", "最新回复")
                put("timestamp", 1_700_000_005.0)
            },
        )

        val page1 = decodeHermesHistoryRows(recentRows, sessionKey = "sess-xyz")
        val combined = decodeHermesHistoryRows(olderRows + recentRows, sessionKey = "sess-xyz")

        // Hidden row 100 skipped; combined has [user(101), assistant(102+103), user(104), assistant(105)]
        assertEquals(4, combined.size)
        assertEquals(MessageRole.USER, combined[0].role)
        assertEquals("用户原文", combined[0].toText())

        val mergedTool = combined[1].parts.filterIsInstance<UIMessagePart.ServerTool>().single()
        assertEquals("tc-1", mergedTool.toolCallId)
        assertEquals(ServerToolStatus.FAILED, mergedTool.status)
        assertEquals("--- a\n+++ b\n+fix", (mergedTool.metadata?.get(HermesToolMeta.KEY_INLINE_DIFF) as? JsonPrimitive)?.content)

        // Trailing messages keep identical deterministic IDs after older page prepend!
        assertEquals(page1[1].id, combined[2].id)
        assertEquals(page1[2].id, combined[3].id)
    }

    @Test
    fun `decodeHermesHistory cleans malformed leaked thinking tag into reasoning and preserves answer text`() {
        val rawLeaked = "<thinkingThat's just size estimation. I need the dispat\nch.\n\n" +
            "Let me search for callers.\n\n" +
            "双槽的复制正在重跑，这次排除了正确的路径。"
        val longThought = "a".repeat(LeakedThinkingTextFilter.MAX_REASONING_CHARS)
        val gluedAnswer = "双槽的复制正在重跑，这次排除了正确的路径。"

        val snapshot = buildJsonObject {
            put("running", false)
            put("display_messages", buildJsonArray {
                add(buildJsonObject {
                    put("id", 201)
                    put("role", "user")
                    put("content", "查看双槽复制状态")
                    put("timestamp", 1_700_000_100.0)
                })
                add(buildJsonObject {
                    put("id", 202)
                    put("role", "assistant")
                    put("content", rawLeaked)
                    put("timestamp", 1_700_000_101.0)
                })
                add(buildJsonObject {
                    put("id", 203)
                    put("role", "user")
                    put("content", "长推理黏着")
                    put("timestamp", 1_700_000_102.0)
                })
                add(buildJsonObject {
                    put("id", 204)
                    put("role", "assistant")
                    put("content", "<THINKING$longThought$gluedAnswer")
                    put("timestamp", 1_700_000_103.0)
                })
                add(buildJsonObject {
                    put("id", 205)
                    put("role", "user")
                    put("content", "已有思考叠加残缺标签")
                    put("timestamp", 1_700_000_104.0)
                })
                add(buildJsonObject {
                    put("id", 206)
                    put("role", "assistant")
                    put("reasoning_content", "server reasoning")
                    put("content", "<reasoningcheck output\r\n\r\nFinal answer.")
                    put("timestamp", 1_700_000_105.0)
                })
                add(buildJsonObject {
                    put("id", 207)
                    put("role", "user")
                    put("content", "短前缀与 think 变体")
                    put("timestamp", 1_700_000_106.0)
                })
                add(buildJsonObject {
                    put("id", 208)
                    put("role", "assistant")
                    put("content", "<thinkit's a test\n\nAnswer")
                    put("timestamp", 1_700_000_107.0)
                })
                add(buildJsonObject {
                    put("id", 209)
                    put("role", "user")
                    put("content", "不确定前缀")
                    put("timestamp", 1_700_000_108.0)
                })
                add(buildJsonObject {
                    put("id", 210)
                    put("role", "assistant")
                    put("content", "<thi")
                    put("timestamp", 1_700_000_109.0)
                })
            })
        }

        val messages = decodeHermesHistory(snapshot, sessionKey = "sess-leak")
        assertEquals(10, messages.size)

        // 1. 真实片段：<thinkingThat's just... 黏着段
        val realAssistant = messages[1]
        val realReasoning = realAssistant.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        val realBody = realAssistant.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
        assertEquals("That's just size estimation. I need the dispat\nch.", realReasoning.reasoning)
        assertFalse("Body text must not expose malformed tag", realBody.contains("<thinking", ignoreCase = true))
        assertTrue("Answer text must remain visible", realBody.contains("双槽的复制正在重跑，这次排除了正确的路径。"))
        assertEquals("Let me search for callers.\n\n双槽的复制正在重跑，这次排除了正确的路径。", realBody)

        // 2. 400 字符内无空行：前 400 字符进 reasoning，黏着回答保在正文
        val capAssistant = messages[3]
        val capReasoning = capAssistant.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning
        val capBody = capAssistant.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
        assertEquals(longThought, capReasoning)
        assertEquals(gluedAnswer, capBody)
        assertFalse(capBody.contains("<thinking", ignoreCase = true))
        assertFalse(capReasoning.contains("<thinking", ignoreCase = true))

        // 3. 已有 reasoning_content + 残缺 <reasoning 合并规则与流式一致
        val mergedAssistant = messages[5]
        val mergedReasoning = mergedAssistant.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning
        val mergedBody = mergedAssistant.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
        assertEquals("server reasoning\n\ncheck output", mergedReasoning)
        assertEquals("Final answer.", mergedBody)

        // 4. <think 变体
        val thinkAssistant = messages[7]
        assertEquals("it's a test", thinkAssistant.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning)
        assertEquals("Answer", thinkAssistant.parts.filterIsInstance<UIMessagePart.Text>().single().text)

        // 5. 不确定前缀绝不丢内容，保留在正文
        val uncertainAssistant = messages[9]
        assertTrue(uncertainAssistant.parts.filterIsInstance<UIMessagePart.Reasoning>().isEmpty())
        assertEquals("<thi", uncertainAssistant.parts.filterIsInstance<UIMessagePart.Text>().single().text)
    }

    @Test
    fun `decodeHermesHistory preserves pure text assistant messages unchanged`() {
        val pureBody = "普通回答第一段。\n\n第二段包含 <div> 和 1 < 2，正文里提到 <thinking 也不应误伤。"
        val rows = listOf(
            buildJsonObject {
                put("id", 301)
                put("role", "user")
                put("content", "<thinking用户自己贴的日志不应被改写")
                put("timestamp", 1_700_000_200.0)
            },
            buildJsonObject {
                put("id", 302)
                put("role", "assistant")
                put("reasoning_content", "服务端思考")
                put("content", pureBody)
                put("timestamp", 1_700_000_201.0)
            },
        )

        val messages = decodeHermesHistoryRows(rows, sessionKey = "sess-pure")
        assertEquals(2, messages.size)
        assertEquals("<thinking用户自己贴的日志不应被改写", messages[0].toText())

        val assistant = messages[1]
        assertEquals("服务端思考", assistant.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning)
        assertEquals(pureBody, assistant.parts.filterIsInstance<UIMessagePart.Text>().single().text)
    }

    @Test
    fun `decodeHermesHistory preserves complete closed thinking tags unchanged`() {
        val closedThinking = "<thinking>完整思考内容</thinking>最终回答"
        val closedThink = "<think>inner</think>ans"
        val closedReasoning = "<Reasoning>inner</Reasoning>ans"
        val snapshot = buildJsonObject {
            put("running", false)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("id", 401)
                    put("role", "user")
                    put("content", "q1")
                })
                add(buildJsonObject {
                    put("id", 402)
                    put("role", "assistant")
                    put("content", closedThinking)
                })
                add(buildJsonObject {
                    put("id", 403)
                    put("role", "user")
                    put("content", "q2")
                })
                add(buildJsonObject {
                    put("id", 404)
                    put("role", "assistant")
                    put("content", closedThink)
                })
                add(buildJsonObject {
                    put("id", 405)
                    put("role", "user")
                    put("content", "q3")
                })
                add(buildJsonObject {
                    put("id", 406)
                    put("role", "assistant")
                    put("content", closedReasoning)
                })
            })
        }

        val messages = decodeHermesHistory(snapshot, sessionKey = "sess-closed")
        assertEquals(6, messages.size)

        listOf(
            messages[1] to closedThinking,
            messages[3] to closedThink,
            messages[5] to closedReasoning,
        ).forEach { (assistant, expected) ->
            assertTrue(assistant.parts.filterIsInstance<UIMessagePart.Reasoning>().isEmpty())
            assertEquals(expected, assistant.parts.filterIsInstance<UIMessagePart.Text>().single().text)
        }
    }

    @Test
    fun `HermesGateway deferInitialHistory omits bulk messages on resume and signals REST tail refresh on truncated`() = runBlocking {
        val sentFrames = CopyOnWriteArrayList<JsonObject>()
        val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "fake-ws").apply { isDaemon = true } }
        var capturedListener: WebSocketListener? = null
        val fakeSocket = object : WebSocket {
            override fun request(): Request = Request.Builder().url("http://localhost/api/ws").build()
            override fun queueSize(): Long = 0L
            override fun send(text: String): Boolean {
                val frame = Json.parseToJsonElement(text) as JsonObject
                sentFrames.add(frame)
                val id = (frame["id"] as? JsonPrimitive)?.content?.toLongOrNull() ?: return true
                val method = (frame["method"] as? JsonPrimitive)?.content ?: return true
                val reply = when (method) {
                    "session.resume" -> buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id)
                        put("result", buildJsonObject {
                            put("session_id", "rt-1")
                            put("stored_session_id", "stored-big")
                            put("message_count", 892)
                            put("messages", buildJsonArray {})
                            put("hydrating", true)
                            put("running", false)
                            put("info", buildJsonObject {
                                put("model", "claude-opus-4-6")
                                put("context_used", 40_000)
                                put("context_max", 200_000)
                            })
                            put("todo_state", buildJsonObject {
                                put("revision", 2)
                                put("todos", buildJsonArray {
                                    add(buildJsonObject {
                                        put("id", "t1")
                                        put("content", "重构原生入口")
                                        put("status", "in_progress")
                                    })
                                })
                            })
                        })
                    }
                    "session.events.since" -> buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id)
                        put("result", buildJsonObject {
                            put("events", buildJsonArray {})
                            put("latest_seq", 500)
                            put("truncated", true)
                        })
                    }
                    "approval.pending" -> buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id)
                        put("result", buildJsonObject { put("approvals", buildJsonArray {}) })
                    }
                    else -> null
                }
                if (reply != null) {
                    val ws = this
                    executor.execute { capturedListener?.onMessage(ws, reply.toString()) }
                }
                return true
            }
            override fun send(bytes: ByteString): Boolean = true
            override fun close(code: Int, reason: String?): Boolean = true
            override fun cancel() = Unit
        }
        val fakeTicketFactory: Call.Factory = OkHttpClient.Builder()
            .addInterceptor { chain -> ticketResponse(chain.request()) }
            .build()
        val fakeWsFactory = WebSocket.Factory { _, listener ->
            capturedListener = listener
            val ready = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "event")
                put("params", buildJsonObject {
                    put("type", "gateway.ready")
                    put("payload", buildJsonObject { put("session_authority", true) })
                })
            }
            executor.execute { listener.onMessage(fakeSocket, ready.toString()) }
            fakeSocket
        }

        val snapshots = CopyOnWriteArrayList<HermesTranscriptSnapshot>()
        val resumedTurns = CopyOnWriteArrayList<HermesGateway.ResumedTurn>()
        val gateway = HermesGateway(
            baseUrl = "http://localhost:9119",
            token = "tok",
            conversationId = "conv-uuid-1",
            initialStoredId = "stored-big",
            ticketCallFactory = fakeTicketFactory,
            webSocketFactory = fakeWsFactory,
            initialReplayState = HermesReplayState(lastSeenSeq = 100L),
            deferInitialHistory = true,
            saveSessionId = {},
        )
        val collector = launch {
            gateway.collectResumedTurns(onTranscriptSnapshot = { snapshots.add(it) }) {
                resumedTurns.add(it)
            }
        }
        try {
            withTimeout(5_000L) {
                gateway.ensureConnected()
                while (snapshots.isEmpty()) delay(20)
            }
            val resumeFrames = sentFrames.filter { (it["method"] as? JsonPrimitive)?.content == "session.resume" }
            assertEquals("deferInitialHistory must NOT send a second full session.resume on truncated", 1, resumeFrames.size)
            val resumeParams = resumeFrames.single()["params"] as JsonObject
            assertEquals("true", resumeParams["omit_messages"].toString())
            assertEquals("true", resumeParams["defer_history"].toString())

            val snap = snapshots.first()
            assertTrue(snap.deferredHistory)
            assertEquals(892, snap.totalMessageCount)
            assertTrue("truncated after non-zero lastSeenSeq must trigger REST tail refresh", snap.requiresTailRefresh)
            assertTrue("idle truncated resume must not spawn phantom ResumedTurn", resumedTurns.isEmpty())

            assertEquals("claude-opus-4-6", gateway.sessionMetrics.value?.model)
            assertNotNull(gateway.todoState.value)
            assertEquals(1, gateway.todoState.value?.items?.size)
        } finally {
            collector.cancel()
            gateway.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `deferInitialHistory at lastSeen 0 advances watermark without replaying finished turns or double-fetching tail`() = runBlocking {
        val executor = Executors.newSingleThreadExecutor()
        var capturedListener: WebSocketListener? = null
        val fakeSocket = object : WebSocket {
            override fun request(): Request = Request.Builder().url("http://localhost/api/ws").build()
            override fun queueSize(): Long = 0L
            override fun send(text: String): Boolean {
                val frame = Json.parseToJsonElement(text) as JsonObject
                val id = (frame["id"] as? JsonPrimitive)?.content?.toLongOrNull() ?: return true
                val method = (frame["method"] as? JsonPrimitive)?.content ?: return true
                val reply = when (method) {
                    "session.resume" -> buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id)
                        put("result", buildJsonObject {
                            put("session_id", "rt-hist")
                            put("stored_session_id", "stored-hist")
                            put("message_count", 4)
                            put("messages", buildJsonArray {})
                            put("running", false)
                        })
                    }
                    "session.events.since" -> buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id)
                        put("result", buildJsonObject {
                            put("events", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "message.start")
                                    put("session_id", "rt-hist")
                                    put("seq", 1)
                                    put("payload", buildJsonObject {})
                                })
                                add(buildJsonObject {
                                    put("type", "message.delta")
                                    put("session_id", "rt-hist")
                                    put("seq", 2)
                                    put("payload", buildJsonObject { put("text", "Old turn reply") })
                                })
                                add(buildJsonObject {
                                    put("type", "session.usage")
                                    put("session_id", "rt-hist")
                                    put("seq", 3)
                                    put("payload", buildJsonObject {
                                        put("usage", buildJsonObject {
                                            put("model", "deepseek-v4.1-flash-1017")
                                            put("total", 12000)
                                        })
                                    })
                                })
                                add(buildJsonObject {
                                    put("type", "message.complete")
                                    put("session_id", "rt-hist")
                                    put("seq", 4)
                                    put("payload", buildJsonObject { put("text", "Old turn reply") })
                                })
                            })
                            put("latest_seq", 46)
                            put("truncated", false)
                        })
                    }
                    "approval.pending" -> buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id)
                        put("result", buildJsonObject { put("approvals", buildJsonArray {}) })
                    }
                    else -> null
                }
                if (reply != null) {
                    val ws = this
                    executor.execute { capturedListener?.onMessage(ws, reply.toString()) }
                }
                return true
            }
            override fun send(bytes: ByteString): Boolean = true
            override fun close(code: Int, reason: String?): Boolean = true
            override fun cancel() = Unit
        }
        val fakeTicketFactory: Call.Factory = OkHttpClient.Builder()
            .addInterceptor { chain -> ticketResponse(chain.request()) }
            .build()
        val fakeWsFactory = WebSocket.Factory { _, listener ->
            capturedListener = listener
            val ready = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "event")
                put("params", buildJsonObject {
                    put("type", "gateway.ready")
                    put("payload", buildJsonObject { put("session_authority", false) })
                })
            }
            executor.execute { listener.onMessage(fakeSocket, ready.toString()) }
            fakeSocket
        }

        val snapshots = CopyOnWriteArrayList<HermesTranscriptSnapshot>()
        val resumedTurns = CopyOnWriteArrayList<HermesGateway.ResumedTurn>()
        val gateway = HermesGateway(
            baseUrl = "http://localhost:9119",
            token = "tok",
            conversationId = "conv-uuid-2",
            initialStoredId = "stored-hist",
            ticketCallFactory = fakeTicketFactory,
            webSocketFactory = fakeWsFactory,
            deferInitialHistory = true,
            saveSessionId = {},
        )
        val collector = launch {
            gateway.collectResumedTurns(onTranscriptSnapshot = { snapshots.add(it) }) {
                resumedTurns.add(it)
            }
        }
        try {
            withTimeout(5_000L) {
                gateway.ensureConnected()
                while (snapshots.isEmpty()) delay(20)
            }
            delay(100)
            assertTrue("Finished historical events at last_seen=0 must NOT spawn phantom ResumedTurn", resumedTurns.isEmpty())
            val snap = snapshots.first()
            assertTrue(snap.deferredHistory)
            assertFalse("Initial last_seen=0 cursor sync must NOT trigger redundant tail refresh", snap.requiresTailRefresh)
            assertEquals(46L, gateway.currentReplayState().lastSeenSeq)
            assertEquals("deepseek-v4.1-flash-1017", gateway.sessionMetrics.value?.model)
            assertEquals(12000L, gateway.sessionMetrics.value?.totalTokens)
        } finally {
            collector.cancel()
            gateway.close()
            executor.shutdownNow()
        }
    }

    private fun ticketResponse(req: Request): Response = Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body("""{"ticket":"t-1"}""".toResponseBody("application/json".toMediaType()))
        .build()
}
