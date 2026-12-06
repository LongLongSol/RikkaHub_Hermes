package me.rerere.rikkahub.ui.components.ai

import me.rerere.ai.provider.providers.hermes.HermesConnectionState
import me.rerere.ai.provider.providers.hermes.HermesSessionMetrics
import me.rerere.ai.provider.providers.hermes.HermesTodoItem
import me.rerere.ai.provider.providers.hermes.HermesTodoState
import me.rerere.ai.provider.providers.hermes.HermesTodoStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesSessionHeaderStripTest {

    @Test
    fun `connected session keeps showing usage and todo summary`() {
        val metrics = HermesSessionMetrics(contextUsed = 42_000, contextMax = 100_000)
        val todo = HermesTodoState(
            items = listOf(
                HermesTodoItem(id = "1", content = "A", status = HermesTodoStatus.COMPLETED),
                HermesTodoItem(id = "2", content = "B", status = HermesTodoStatus.IN_PROGRESS),
                HermesTodoItem(id = "3", content = "C", status = HermesTodoStatus.PENDING),
            ),
            revision = 2,
        )

        val summary = buildHermesSessionStripSummary(
            connectionState = HermesConnectionState.CONNECTED,
            metrics = metrics,
            todoState = todo,
        )

        assertEquals("已连接", summary.statusLabel)
        assertTrue(summary.isConnected)
        assertFalse(summary.isConnecting)
        assertFalse(summary.isDisconnected)
        assertEquals("42%", summary.usageLabel)
        assertEquals(42, summary.usagePercent)
        assertEquals("1/3", summary.todoLabel)
    }

    @Test
    fun `disconnected session still renders with retry affordance`() {
        val summary = buildHermesSessionStripSummary(
            connectionState = HermesConnectionState.DISCONNECTED,
            metrics = null,
            todoState = null,
        )

        assertEquals("已断开", summary.statusLabel)
        assertTrue(summary.isDisconnected)
        assertFalse(summary.isConnected)
        assertNull(summary.usageLabel)
        assertNull(summary.todoLabel)
    }

    @Test
    fun `connecting and reconnecting both count as in-flight`() {
        assertEquals(
            "连接中",
            buildHermesSessionStripSummary(HermesConnectionState.CONNECTING, null, null).statusLabel,
        )
        val reconnecting = buildHermesSessionStripSummary(
            connectionState = HermesConnectionState.RECONNECTING,
            metrics = HermesSessionMetrics(contextPercent = 91),
            todoState = HermesTodoState(items = emptyList(), revision = 0),
        )
        assertEquals("重连中", reconnecting.statusLabel)
        assertTrue(reconnecting.isConnecting)
        assertEquals("91%", reconnecting.usageLabel)
        assertNull(reconnecting.todoLabel)
    }

    @Test
    fun `usage falls back to total tokens when percent unknown`() {
        val summary = buildHermesSessionStripSummary(
            connectionState = HermesConnectionState.CONNECTED,
            metrics = HermesSessionMetrics(totalTokens = 12_400L),
            todoState = null,
        )

        assertNull(summary.usagePercent)
        assertEquals("12.4k", summary.usageLabel)
    }
}
