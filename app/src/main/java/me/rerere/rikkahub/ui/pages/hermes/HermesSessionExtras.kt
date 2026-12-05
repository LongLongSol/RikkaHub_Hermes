package me.rerere.rikkahub.ui.pages.hermes

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.ai.provider.providers.hermes.HermesProfileSummary
import me.rerere.ai.provider.providers.hermes.HermesSessionMetrics
import me.rerere.ai.provider.providers.hermes.HermesTodoItem
import me.rerere.ai.provider.providers.hermes.HermesTodoState
import me.rerere.ai.provider.providers.hermes.HermesTodoStatus
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.DashboardSpeed02
import me.rerere.hugeicons.stroke.Hourglass
import me.rerere.hugeicons.stroke.Layers01
import me.rerere.hugeicons.stroke.Tick01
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HermesSessionUsageBar(
    metrics: HermesSessionMetrics?,
    modifier: Modifier = Modifier,
) {
    if (metrics == null || !metrics.hasAnyInfo) return
    var expanded by remember { mutableStateOf(false) }
    val modelLabel = remember(metrics.model) { shortHermesModelName(metrics.model) }
    val summary = remember(metrics) { formatHermesUsageSummary(metrics) }
    val pct = metrics.effectiveContextPercent
    val pctColor = when {
        pct == null -> MaterialTheme.colorScheme.primary
        pct >= 90 -> MaterialTheme.colorScheme.error
        pct >= 75 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = HugeIcons.DashboardSpeed02,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = pctColor,
                )
                Text(
                    text = listOfNotNull(modelLabel, summary).joinToString(" · ").ifBlank { "会话用量" },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (pct != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = pctColor.copy(alpha = 0.14f),
                        contentColor = pctColor,
                    ) {
                        Text(
                            text = "$pct%",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = if (expanded) "收起会话用量" else "展开会话用量",
                    modifier = Modifier.size(14.dp),
                )
            }

            if (pct != null) {
                LinearProgressIndicator(
                    progress = { (pct / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = pctColor,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }

            if (expanded) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    metrics.model?.takeIf { it.isNotBlank() }?.let {
                        UsageMetricPill("模型", it)
                    }
                    metrics.profileName?.takeIf { it.isNotBlank() }?.let {
                        UsageMetricPill("Profile", it)
                    }
                    metrics.inputTokens?.let {
                        UsageMetricPill("输入", HermesSessionMetrics.formatTokens(it))
                    }
                    metrics.outputTokens?.let {
                        UsageMetricPill("输出", HermesSessionMetrics.formatTokens(it))
                    }
                    metrics.reasoningTokens?.takeIf { it > 0L }?.let {
                        UsageMetricPill("推理", HermesSessionMetrics.formatTokens(it))
                    }
                    metrics.cacheHitPct?.let {
                        UsageMetricPill("缓存命中", "$it%")
                    }
                    metrics.apiCalls?.takeIf { it > 0 }?.let {
                        UsageMetricPill("调用", "${it} 次")
                    }
                    metrics.costUsd?.takeIf { it > 0.0 }?.let {
                        UsageMetricPill("费用", HermesSessionMetrics.formatCost(it))
                    }
                    metrics.cwd?.takeIf { it.isNotBlank() }?.let { cwd ->
                        val label = listOfNotNull(
                            cwd.substringAfterLast('/').ifBlank { cwd },
                            metrics.branch?.takeIf { it.isNotBlank() },
                        ).joinToString(" @ ")
                        UsageMetricPill("工作区", label)
                    }
                }
            }
        }
    }
}

@Composable
private fun UsageMetricPill(label: String, value: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Text(
            text = "$label：$value",
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}

@Composable
internal fun HermesTodoCard(
    todoState: HermesTodoState?,
    modifier: Modifier = Modifier,
) {
    if (todoState == null || todoState.isEmpty) return
    var expanded by remember(todoState.items.size <= 5) { mutableStateOf(todoState.items.size <= 5) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { expanded = !expanded }
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = HugeIcons.CheckList,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "任务清单",
                    style = MaterialTheme.typography.titleSmallEmphasized,
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Text(
                        text = "${todoState.completedCount}/${todoState.items.size}",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                if (!expanded) {
                    val activeText = todoState.activeItem?.content
                    if (!activeText.isNullOrBlank()) {
                        Text(
                            text = activeText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Box(Modifier.weight(1f))
                    }
                } else {
                    Box(Modifier.weight(1f))
                }
                Icon(
                    imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = if (expanded) "收起任务清单" else "展开任务清单",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    todoState.items.forEach { item ->
                        HermesTodoRow(item)
                    }
                }
            }
        }
    }
}

@Composable
private fun HermesTodoRow(item: HermesTodoItem) {
    val startPad = if (!item.parent.isNullOrBlank()) 18.dp else 2.dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = startPad, top = 2.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (item.status) {
            HermesTodoStatus.COMPLETED -> Icon(
                imageVector = HugeIcons.Tick01,
                contentDescription = "已完成",
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            HermesTodoStatus.IN_PROGRESS -> DotLoading(size = 8.dp)
            HermesTodoStatus.PENDING -> Icon(
                imageVector = HugeIcons.Hourglass,
                contentDescription = "待执行",
                modifier = Modifier.size(13.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HermesTodoStatus.CANCELLED -> Icon(
                imageVector = HugeIcons.Cancel01,
                contentDescription = "已取消",
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.outline,
            )
        }
        val textColor = when (item.status) {
            HermesTodoStatus.IN_PROGRESS -> MaterialTheme.colorScheme.onSurface
            HermesTodoStatus.COMPLETED -> MaterialTheme.colorScheme.onSurfaceVariant
            HermesTodoStatus.PENDING -> MaterialTheme.colorScheme.onSurface
            HermesTodoStatus.CANCELLED -> MaterialTheme.colorScheme.outline
        }
        Text(
            text = item.content,
            style = MaterialTheme.typography.bodySmall,
            color = textColor,
            textDecoration = if (item.status == HermesTodoStatus.CANCELLED || item.status == HermesTodoStatus.COMPLETED) {
                TextDecoration.LineThrough
            } else {
                TextDecoration.None
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun HermesProfileSelector(
    profiles: List<HermesProfileSummary>,
    selectedProfileName: String?,
    enabled: Boolean,
    onSelect: (HermesProfileSummary) -> Unit,
) {
    if (profiles.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    val active = remember(profiles, selectedProfileName) {
        profiles.firstOrNull { it.name == selectedProfileName }
            ?: profiles.firstOrNull { it.isDefault }
            ?: profiles.first()
    }
    Box {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = enabled) { expanded = true },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = HugeIcons.Layers01,
                    contentDescription = "切换 Profile",
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = active.label,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (profiles.size > 1) {
                    Icon(
                        imageVector = HugeIcons.ArrowDown01,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            profiles.forEach { profile ->
                val isSelected = profile.name == active.name
                DropdownMenuItem(
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = profile.label,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = listOfNotNull(
                                shortHermesModelName(profile.model),
                                profile.description.takeIf { it.isNotBlank() },
                            ).joinToString(" · ")
                            if (sub.isNotBlank()) {
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    trailingIcon = if (isSelected) {
                        {
                            Icon(
                                imageVector = HugeIcons.Tick01,
                                contentDescription = "当前 Profile",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        expanded = false
                        if (!isSelected) onSelect(profile)
                    },
                )
            }
        }
    }
}
