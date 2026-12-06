package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.ai.provider.providers.hermes.HermesConnectionState
import me.rerere.ai.provider.providers.hermes.HermesProfileSummary
import me.rerere.ai.provider.providers.hermes.HermesSessionMetrics
import me.rerere.ai.provider.providers.hermes.HermesTodoState
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.DashboardSpeed02
import me.rerere.ui.components.DotLoading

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

/**
 * 中屏顶部（`Scaffold.topBar` 内、TopBar 下方）常驻的 Hermes 会话摘要条。
 *
 * 连接正常时也一直显示，只有状态点颜色变化；断线时整条变红并给出重连入口。
 * 只放三样摘要：连接状态点、上下文用量百分比、待办进度。详细面板仍在底部图标栏
 * （[ChatStatusIconBar]），点顶部摘要会把对应面板在底部展开。
 */
@Composable
fun HermesSessionHeaderStrips(
    connectionState: HermesConnectionState,
    metrics: HermesSessionMetrics?,
    todoState: HermesTodoState?,
    onRetryConnect: () -> Unit,
    onOpenUsage: () -> Unit,
    onOpenTodo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val summary = remember(connectionState, metrics, todoState) {
        buildHermesSessionStripSummary(
            connectionState = connectionState,
            metrics = metrics,
            todoState = todoState,
        )
    }
    val pct = summary.usagePercent
    val statusColor = when {
        summary.isDisconnected -> MaterialTheme.colorScheme.error
        summary.isConnecting -> MaterialTheme.colorScheme.tertiary
        summary.isConnected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline
    }
    val usageColor = when {
        pct == null -> MaterialTheme.colorScheme.primary
        pct >= 90 -> MaterialTheme.colorScheme.error
        pct >= 75 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
    val chipContainer = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.9f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 24.dp)
            .padding(start = 12.dp, end = 12.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HermesSessionStripChip(
            containerColor = if (summary.isDisconnected) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                chipContainer
            },
            contentColor = if (summary.isDisconnected) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            onClick = if (summary.isDisconnected) onRetryConnect else null,
        ) {
            if (summary.isConnecting) {
                DotLoading(size = 7.dp)
            } else {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
            }
            Text(
                text = summary.statusLabel,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (summary.isDisconnected) {
                Text(
                    text = "重连",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
        }

        summary.usageLabel?.let { label ->
            HermesSessionStripChip(
                containerColor = chipContainer,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = onOpenUsage,
            ) {
                Icon(
                    imageVector = HugeIcons.DashboardSpeed02,
                    contentDescription = "上下文用量",
                    modifier = Modifier.size(12.dp),
                    tint = usageColor,
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = usageColor,
                    maxLines = 1,
                )
            }
        }

        summary.todoLabel?.let { label ->
            HermesSessionStripChip(
                containerColor = chipContainer,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = onOpenTodo,
            ) {
                Icon(
                    imageVector = HugeIcons.CheckList,
                    contentDescription = "待办进度",
                    modifier = Modifier.size(12.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
        }

        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun HermesSessionStripChip(
    containerColor: Color,
    contentColor: Color,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = RoundedCornerShape(50)
    Surface(
        modifier = if (onClick != null) {
            Modifier
                .clip(shape)
                .clickable(onClick = onClick)
        } else {
            Modifier
        },
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}
