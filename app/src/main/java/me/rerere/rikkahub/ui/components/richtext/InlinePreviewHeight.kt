package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal fun previewHeightPolicy(
    measuredHeightDp: Dp?,
    windowHeightDp: Dp,
    expanded: Boolean,
    initialHeightDp: Dp = 120.dp,
): Dp {
    val naturalHeight = measuredHeightDp ?: initialHeightDp
    val exceedsThreshold = windowHeightDp > 0.dp && naturalHeight > windowHeightDp * 3f
    val previewHeight = when {
        // A very tall SVG estimate can exceed native layout limits before the first DOM measurement.
        measuredHeightDp == null && (exceedsThreshold || !naturalHeight.value.isFinite()) -> 120.dp
        !expanded && exceedsThreshold -> windowHeightDp * 1.2f
        else -> naturalHeight
    }
    return previewHeight.coerceAtLeast(120.dp)
}
