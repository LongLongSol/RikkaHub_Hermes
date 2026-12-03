package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Share of the window an inline preview may take before its content starts scrolling internally. */
internal const val PREVIEW_WINDOW_FRACTION = 0.7f

/**
 * Height of an inline preview.
 *
 * The preview is a window into the content, not a full-height embed: it grows with the measured
 * content up to [windowFraction] of the window and then keeps that height while the document
 * scrolls inside it. Only an explicit expand shows the whole document.
 */
internal fun previewHeightPolicy(
    measuredHeightDp: Dp?,
    windowHeightDp: Dp,
    expanded: Boolean,
    initialHeightDp: Dp = 120.dp,
    windowFraction: Float = PREVIEW_WINDOW_FRACTION,
): Dp {
    if (measuredHeightDp == null || !measuredHeightDp.value.isFinite()) {
        // Nothing measured yet (or a bogus estimate): never start from a full-window placeholder.
        val placeholder = if (windowHeightDp > 0.dp && initialHeightDp > windowHeightDp * windowFraction) {
            120.dp
        } else {
            initialHeightDp
        }
        return placeholder.coerceAtLeast(120.dp)
    }
    val height = if (isPreviewCapped(measuredHeightDp, windowHeightDp, expanded, windowFraction)) {
        windowHeightDp * windowFraction
    } else {
        measuredHeightDp
    }
    return height.coerceAtLeast(120.dp)
}

/** True while the preview is a clipped window instead of the whole document. */
internal fun isPreviewCapped(
    measuredHeightDp: Dp?,
    windowHeightDp: Dp,
    expanded: Boolean,
    windowFraction: Float = PREVIEW_WINDOW_FRACTION,
): Boolean {
    val natural = measuredHeightDp ?: return false
    if (expanded || windowHeightDp <= 0.dp || !natural.value.isFinite()) return false
    return natural > windowHeightDp * windowFraction
}