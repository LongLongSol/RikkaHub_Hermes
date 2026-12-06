package me.rerere.rikkahub.ui.components.ai

import me.rerere.ai.provider.providers.hermes.HermesConnectionState
import me.rerere.ai.provider.providers.hermes.HermesProfileSummary
import me.rerere.ai.provider.providers.hermes.HermesSessionMetrics
import me.rerere.ai.provider.providers.hermes.HermesTodoState

internal fun shortHermesModelName(raw: String?): String? {
    val clean = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val tail = clean.substringAfterLast('/')
    return if (tail.length <= 28) tail else tail.take(27) + "…"
}

internal fun formatHermesUsageSummary(metrics: HermesSessionMetrics): String? {
    val parts = buildList {
        val used = metrics.contextUsed
        val max = metrics.contextMax?.takeIf { it > 0 }
        val pct = metrics.effectiveContextPercent
        when {
            used != null && max != null && pct != null ->
                add("上下文 ${HermesSessionMetrics.formatTokens(used.toLong())}/${HermesSessionMetrics.formatTokens(max.toLong())} ($pct%)")
            pct != null -> add("上下文 $pct%")
            used != null -> add("上下文 ${HermesSessionMetrics.formatTokens(used.toLong())}")
        }
        val total = metrics.totalTokens
        if (total != null && total > 0L) {
            add("累计 ${HermesSessionMetrics.formatTokens(total)} tok")
        }
        metrics.costUsd?.takeIf { it > 0.0 }?.let { add(HermesSessionMetrics.formatCost(it)) }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

internal fun resolveEffectiveRpcProfile(
    profiles: List<HermesProfileSummary>,
    selectedProfileName: String?,
): String? {
    val clean = selectedProfileName?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val matched = profiles.firstOrNull { it.name == clean }
    if (matched != null) {
        return if (matched.isDefault) null else matched.name
    }
    return if (clean == "default") null else clean
}

/**
 * 顶部常驻会话摘要条的纯数据部分：连接状态、上下文用量、待办进度。
 * 与 UI 分离，便于单测覆盖取值规则。
 */
internal data class HermesSessionStripSummary(
    val statusLabel: String,
    val isConnected: Boolean,
    val isConnecting: Boolean,
    val isDisconnected: Boolean,
    val usageLabel: String?,
    val usagePercent: Int?,
    val todoLabel: String?,
)

internal fun buildHermesSessionStripSummary(
    connectionState: HermesConnectionState,
    metrics: HermesSessionMetrics?,
    todoState: HermesTodoState?,
): HermesSessionStripSummary {
    val statusLabel = when (connectionState) {
        HermesConnectionState.CONNECTED -> "已连接"
        HermesConnectionState.CONNECTING -> "连接中"
        HermesConnectionState.RECONNECTING -> "重连中"
        HermesConnectionState.DISCONNECTED -> "已断开"
        HermesConnectionState.IDLE -> "未连接"
    }
    val percent = metrics?.effectiveContextPercent
    val usageLabel = when {
        percent != null -> "$percent%"
        metrics != null -> metrics.totalTokens?.takeIf { it > 0L }?.let { HermesSessionMetrics.formatTokens(it) }
        else -> null
    }
    val todoLabel = todoState
        ?.takeIf { it.items.isNotEmpty() }
        ?.let { "${it.completedCount}/${it.items.size}" }
    return HermesSessionStripSummary(
        statusLabel = statusLabel,
        isConnected = connectionState == HermesConnectionState.CONNECTED,
        isConnecting = connectionState == HermesConnectionState.CONNECTING ||
            connectionState == HermesConnectionState.RECONNECTING,
        isDisconnected = connectionState == HermesConnectionState.DISCONNECTED,
        usageLabel = usageLabel,
        usagePercent = percent,
        todoLabel = todoLabel,
    )
}
