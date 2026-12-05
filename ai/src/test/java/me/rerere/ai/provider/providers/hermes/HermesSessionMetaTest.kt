package me.rerere.ai.provider.providers.hermes

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesSessionMetaTest {

    @Test
    fun `mergeHermesSessionMetrics merges session info and usage payloads without dropping fields`() {
        val infoPayload = buildJsonObject {
            put("model", "anthropic/claude-sonnet-4")
            put("provider", "anthropic")
            put("profile_name", "default")
            put("cwd", "/home/ants/project")
            put("branch", "feat/hermes-connect")
        }
        val afterInfo = mergeHermesSessionMetrics(null, infoPayload)
        assertEquals("anthropic/claude-sonnet-4", afterInfo?.model)
        assertEquals("/home/ants/project", afterInfo?.cwd)
        assertEquals("feat/hermes-connect", afterInfo?.branch)

        val usagePayload = buildJsonObject {
            put("usage", buildJsonObject {
                put("input", 12000)
                put("output", 850)
                put("reasoning", 400)
                put("total", 12850)
                put("calls", 3)
                put("context_used", 24000)
                put("context_max", 200000)
                put("cache_hit_pct", 64)
                put("cost_usd", 0.042)
            })
        }
        val afterUsage = mergeHermesSessionMetrics(afterInfo, usagePayload)
        assertEquals("anthropic/claude-sonnet-4", afterUsage?.model)
        assertEquals("/home/ants/project", afterUsage?.cwd)
        assertEquals(12_850L, afterUsage?.totalTokens)
        assertEquals(12, afterUsage?.effectiveContextPercent)
        assertEquals(64, afterUsage?.cacheHitPct)
        assertEquals(3, afterUsage?.apiCalls)
    }

    @Test
    fun `mergeHermesTodoState respects monotonic revision and clears on empty list with revision ge 1`() {
        val rev2 = buildJsonObject {
            put("revision", 2)
            put("todos", JsonArray(listOf(
                buildJsonObject {
                    put("id", "t1")
                    put("content", "Check auth")
                    put("status", "completed")
                },
                buildJsonObject {
                    put("id", "t2")
                    put("content", "Run emulator test")
                    put("status", "in_progress")
                },
            )))
        }
        val state2 = mergeHermesTodoState(null, rev2)
        assertEquals(2, state2?.revision)
        assertEquals(1, state2?.completedCount)
        assertEquals("Run emulator test", state2?.activeItem?.content)

        // Older revision 1 must be ignored
        val staleRev1 = buildJsonObject {
            put("revision", 1)
            put("todos", JsonArray(listOf(
                buildJsonObject {
                    put("id", "t1")
                    put("content", "Old step")
                    put("status", "pending")
                },
            )))
        }
        assertEquals(state2, mergeHermesTodoState(state2, staleRev1))

        // Empty list with revision 0 is a no-op
        val emptyRev0 = buildJsonObject {
            put("revision", 0)
            put("todos", JsonArray(emptyList()))
        }
        assertEquals(state2, mergeHermesTodoState(state2, emptyRev0))

        // Empty list with revision >= current clears the todo card
        val clearRev3 = buildJsonObject {
            put("revision", 3)
            put("todos", JsonArray(emptyList()))
        }
        assertNull(mergeHermesTodoState(state2, clearRev3))
    }

    @Test
    fun `parseHermesProfiles decodes default and secondary profiles cleanly`() {
        val payload = buildJsonObject {
            put("profiles", JsonArray(listOf(
                buildJsonObject {
                    put("name", "default")
                    put("display_name", "主助手")
                    put("is_default", true)
                    put("model", "gpt-5.2")
                    put("provider", "openai")
                },
                buildJsonObject {
                    put("name", "coder")
                    put("display_name", "")
                    put("description", "代码工作区")
                    put("is_default", false)
                    put("model", "claude-sonnet-4")
                },
            )))
        }
        val profiles = parseHermesProfiles(payload)
        assertEquals(2, profiles.size)
        assertEquals("主助手", profiles[0].label)
        assertTrue(profiles[0].isDefault)
        assertEquals("coder", profiles[1].label)
        assertEquals("代码工作区", profiles[1].description)
    }
}
