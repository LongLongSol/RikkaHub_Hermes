package me.rerere.ai.provider.providers.hermes

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 侧问重命名/分支的栅栏值解析。
 *
 * 服务端 `session.mutate` 对 rename/branch 强制要求 `expected_revision` 与
 * `expected_generation`，缺一个就 `invalid_params`；值只能从 `session.resume` 回包里读。
 * 这里锁住三种回包形状：顶层、嵌在 `handle`、嵌在 `session`，以及读不到时的 null。
 */
class HermesSessionFenceTest {

    @Test
    fun `reads fences from top level`() {
        val reply = buildJsonObject {
            put("session_id", "local-abc")
            put("revision", 7)
            put("execution_generation", 3)
        }
        assertEquals(7 to 3, fenceValuesFrom(reply))
    }

    @Test
    fun `reads fences nested under handle`() {
        val reply = buildJsonObject {
            put("session_id", "local-abc")
            put("handle", buildJsonObject {
                put("revision", 11)
                put("execution_generation", 0)
            })
        }
        assertEquals(11 to 0, fenceValuesFrom(reply))
    }

    @Test
    fun `reads fences nested under session`() {
        val reply = buildJsonObject {
            put("session", buildJsonObject {
                put("revision", 2)
                put("execution_generation", 9)
            })
        }
        assertEquals(2 to 9, fenceValuesFrom(reply))
    }

    @Test
    fun `falls back to null when revision is missing`() {
        val reply = buildJsonObject {
            put("session_id", "local-abc")
            put("execution_generation", 1)
        }
        assertNull(fenceValuesFrom(reply))
    }

    @Test
    fun `keeps revision when generation is absent`() {
        val reply = buildJsonObject { put("revision", 5) }
        assertEquals(5 to null, fenceValuesFrom(reply))
    }
}
