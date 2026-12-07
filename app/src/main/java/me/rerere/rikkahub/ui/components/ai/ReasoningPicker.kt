package me.rerere.rikkahub.ui.components.ai

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import me.rerere.ai.core.ReasoningLevel
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Idea
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.rikkahub.R
import me.rerere.ui.components.ToggleSurface
import me.rerere.ui.icons.ReasoningHigh
import me.rerere.ui.icons.ReasoningLow
import me.rerere.ui.icons.ReasoningMedium
import kotlin.math.roundToInt

private const val PANEL_MAX_HEIGHT_FRACTION = 0.50f
private const val PANEL_ANIMATION_DURATION_MS = 220
private const val PANEL_EXPAND_THRESHOLD = 0.20f
private const val PANEL_COLLAPSE_THRESHOLD = 0.80f
private val PANEL_DEFAULT_MAX_HEIGHT = 360.dp
private val PANEL_FLING_VELOCITY_THRESHOLD = 400.dp
private val PANEL_DISMISS_DRAG_THRESHOLD = 64.dp

private class PanelDragState(
    var targetHeightPx: Float = 0f,
    var startExpanded: Boolean = false,
    var dragProgress: Float = 0f,
    var maxDragProgress: Float = 0f,
    var downwardDismissPx: Float = 0f,
)

private val levels = ReasoningLevel.entries
private val levelShapes = levels.map { it.shape() }

@Composable
fun ReasoningButton(
    modifier: Modifier = Modifier,
    onlyIcon: Boolean = false,
    reasoningLevel: ReasoningLevel,
    onUpdateReasoningLevel: (ReasoningLevel) -> Unit,
) {
    var showPicker by remember { mutableStateOf(false) }

    if (showPicker) {
        ReasoningPicker(
            reasoningLevel = reasoningLevel,
            onDismissRequest = { showPicker = false },
            onUpdateReasoningLevel = onUpdateReasoningLevel
        )
    }

    ToggleSurface(
        checked = reasoningLevel.isEnabled,
        onClick = { showPicker = true },
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier.size(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(reasoningLevel.icon(), null)
            }
            if (!onlyIcon) Text(stringResource(R.string.setting_provider_page_reasoning))
        }
    }
}

/**
 * Shows the reasoning slider in a modal bottom sheet.
 *
 * @param reasoningLevel The selected reasoning level.
 * @param onDismissRequest Called when the sheet is dismissed.
 * @param title Optional model name or other title. Null uses the localized reasoning title.
 * @param onHeroClick Optional action for the light bulb. When null and [panelSlot] is provided,
 *                    tapping the light bulb toggles the expandable panel as a secondary entry.
 * @param panelSlot Optional content directly below the drag handle and above the title, expanded
 *                  by dragging up from the drag handle (or tapping the light bulb) up to a capped height.
 * @param onUpdateReasoningLevel Called when the user finishes choosing a level.
 */
@Composable
fun ReasoningPicker(
    reasoningLevel: ReasoningLevel,
    onDismissRequest: () -> Unit = {},
    title: String? = null,
    onHeroClick: (() -> Unit)? = null,
    panelSlot: (@Composable () -> Unit)? = null,
    onUpdateReasoningLevel: (ReasoningLevel) -> Unit,
) = ReasoningPicker(
    reasoningLevels = levels,
    reasoningLevel = reasoningLevel,
    levelLabel = { it.reasoningPickerLabel() },
    heroLevel = { it },
    sliderEnabled = true,
    onDismissRequest = onDismissRequest,
    title = title,
    onHeroClick = onHeroClick,
    panelSlot = panelSlot,
    onUpdateReasoningLevel = onUpdateReasoningLevel,
)

@Composable
internal fun <T> ReasoningPicker(
    reasoningLevels: List<T>,
    reasoningLevel: T,
    levelLabel: @Composable (T) -> String,
    heroLevel: (T) -> ReasoningLevel,
    sliderEnabled: Boolean,
    onDismissRequest: () -> Unit,
    title: String?,
    onHeroClick: (() -> Unit)?,
    panelSlot: (@Composable () -> Unit)?,
    onUpdateReasoningLevel: (T) -> Unit,
) {
    val lastIndex = reasoningLevels.lastIndex
    val currentIndex = reasoningLevels.indexOf(reasoningLevel).coerceAtLeast(0)
    val sliderState = remember(reasoningLevels) {
        SliderState(
            value = currentIndex.toFloat(),
            trackRange = 0f..lastIndex.toFloat(),
            steps = lastIndex - 1,
        )
    }
    val interactionSource = remember { MutableInteractionSource() }
    val hapticFeedback = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val windowHeight = LocalWindowInfo.current.containerDpSize.height
    val panelMaxHeight = if (windowHeight > 0.dp) {
        windowHeight * PANEL_MAX_HEIGHT_FRACTION
    } else {
        PANEL_DEFAULT_MAX_HEIGHT
    }
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    var panelExpanded by remember { mutableStateOf(false) }
    val panelProgress = remember { Animatable(0f) }
    val panelDragState = remember { PanelDragState() }
    val shouldComposePanel by remember { derivedStateOf { panelProgress.value > 0f } }

    fun animatePanelTo(expanded: Boolean) {
        panelExpanded = expanded
        scope.launch {
            panelProgress.animateTo(
                targetValue = if (expanded) 1f else 0f,
                animationSpec = tween(
                    durationMillis = PANEL_ANIMATION_DURATION_MS,
                    easing = FastOutSlowInEasing,
                ),
            )
        }
    }

    val dragHandleState = rememberDraggableState { delta ->
        val fallbackPx = with(density) { panelMaxHeight.toPx() }
        val rangePx = (if (panelDragState.targetHeightPx > 0f) {
            panelDragState.targetHeightPx
        } else {
            fallbackPx
        }).coerceAtLeast(1f)

        if (!panelDragState.startExpanded && panelDragState.dragProgress <= 0f && delta > 0f) {
            panelDragState.downwardDismissPx += delta
            return@rememberDraggableState
        }

        panelDragState.downwardDismissPx = 0f
        val nextProgress = (panelDragState.dragProgress - delta / rangePx).coerceIn(0f, 1f)
        panelDragState.dragProgress = nextProgress
        if (nextProgress > panelDragState.maxDragProgress) {
            panelDragState.maxDragProgress = nextProgress
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            panelProgress.snapTo(nextProgress)
        }
    }

    val effectiveHeroClick: (() -> Unit)? = onHeroClick ?: if (panelSlot != null) {
        { animatePanelTo(!panelExpanded) }
    } else {
        null
    }

    // 拖动过程中就跟随滑块预览，松手后才真正提交
    val previewIndex = sliderState.value.roundToInt().coerceIn(0, lastIndex)
    val previewLevel = heroLevel(reasoningLevels[previewIndex])

    LaunchedEffect(sliderState, currentIndex, sliderEnabled) {
        sliderState.value = currentIndex.toFloat()
    }

    LaunchedEffect(sliderState) {
        snapshotFlow { sliderState.value.roundToInt() }
            .drop(1)
            .collect { hapticFeedback.performHapticFeedback(HapticFeedbackType.SegmentTick) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        dragHandle = {
            if (panelSlot != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .draggable(
                            state = dragHandleState,
                            orientation = Orientation.Vertical,
                            onDragStarted = {
                                panelDragState.startExpanded = panelExpanded
                                panelDragState.dragProgress = panelProgress.value
                                panelDragState.maxDragProgress = panelProgress.value
                                panelDragState.downwardDismissPx = 0f
                            },
                            onDragStopped = { velocity ->
                                val flingThresholdPx = with(density) { PANEL_FLING_VELOCITY_THRESHOLD.toPx() }
                                val dismissThresholdPx = with(density) { PANEL_DISMISS_DRAG_THRESHOLD.toPx() }
                                if (
                                    !panelDragState.startExpanded &&
                                    panelDragState.maxDragProgress <= 0f &&
                                    (panelDragState.downwardDismissPx >= dismissThresholdPx || velocity > flingThresholdPx)
                                ) {
                                    scope.launch {
                                        sheetState.hide()
                                        onDismissRequest()
                                    }
                                } else {
                                    val targetExpanded = when {
                                        velocity < -flingThresholdPx -> true
                                        velocity > flingThresholdPx -> false
                                        !panelDragState.startExpanded -> panelDragState.dragProgress >= PANEL_EXPAND_THRESHOLD
                                        else -> panelDragState.dragProgress > PANEL_COLLAPSE_THRESHOLD
                                    }
                                    animatePanelTo(targetExpanded)
                                }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    BottomSheetDefaults.DragHandle()
                }
            } else {
                BottomSheetDefaults.DragHandle()
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 16.dp),
        ) {
            if (panelSlot != null) {
                // 先锁定面板最大高度上限，展开时只做纯高度裁剪与淡入，避免二次测量卡跳
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = panelMaxHeight)
                        .clipToBounds()
                        .layout { measurable, constraints ->
                            val progress = panelProgress.value
                            if (progress <= 0f) {
                                layout(constraints.minWidth, 0) {}
                            } else {
                                val maxAllowedPx = constraints.maxHeight.coerceAtLeast(0)
                                panelDragState.targetHeightPx = maxAllowedPx.toFloat()
                                val placeable = measurable.measure(
                                    constraints.copy(
                                        minHeight = 0,
                                        maxHeight = maxAllowedPx,
                                    ),
                                )
                                val visibleHeight = (placeable.height * progress)
                                    .roundToInt()
                                    .coerceIn(0, maxAllowedPx)
                                layout(placeable.width, visibleHeight) {
                                    placeable.placeRelative(0, 0)
                                }
                            }
                        }
                        .graphicsLayer {
                            alpha = (panelProgress.value * 2f).coerceIn(0f, 1f)
                        },
                ) {
                    if (shouldComposePanel) {
                        panelSlot()
                    }
                }
            }
            PickerValueHeader(
                title = title ?: stringResource(R.string.reasoning_picker_title),
                value = previewIndex,
                hint = stringResource(R.string.reasoning_picker_hint),
                label = { levelLabel(reasoningLevels[it]) },
            ) {
                // 等级越高形状越「激烈」
                PickerHero(
                    shapes = levelShapes,
                    index = levels.indexOf(previewLevel),
                    icon = previewLevel.icon(),
                    containerColor = when {
                        !previewLevel.isEnabled -> MaterialTheme.colorScheme.surfaceContainerHighest
                        previewLevel >= ReasoningLevel.HIGH -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.primaryContainer
                    },
                    contentColor = when {
                        !previewLevel.isEnabled -> MaterialTheme.colorScheme.onSurfaceVariant
                        previewLevel >= ReasoningLevel.HIGH -> MaterialTheme.colorScheme.onPrimary
                        else -> MaterialTheme.colorScheme.onPrimaryContainer
                    },
                    modifier = if (effectiveHeroClick != null) {
                        Modifier.clickable(
                            onClickLabel = stringResource(R.string.model_list_select_model),
                            role = Role.Button,
                            onClick = effectiveHeroClick,
                        )
                    } else {
                        Modifier
                    },
                )
            }

            Spacer(Modifier.height(16.dp))
            Slider(
                state = sliderState,
                enabled = sliderEnabled,
                onValueChange = { sliderState.value = it },
                onValueChangeFinished = {
                    val snappedIndex = sliderState.value.roundToInt().coerceIn(0, lastIndex)
                    sliderState.value = snappedIndex.toFloat()
                    onUpdateReasoningLevel(reasoningLevels[snappedIndex])
                },
                modifier = Modifier.fillMaxWidth(),
                interactionSource = interactionSource,
                thumb = {
                    SliderDefaults.Thumb(
                        interactionSource = interactionSource,
                        isVertical = false,
                        thumbSize = DpSize(4.dp, 52.dp),
                    )
                },
                track = { sliderState ->
                    SliderDefaults.Track(
                        sliderState = sliderState,
                        trackCornerSize = 12.dp,
                        modifier = Modifier.height(40.dp),
                    )
                }
            )
        }
    }
}

private fun ReasoningLevel.icon(): ImageVector = when (this) {
    ReasoningLevel.OFF -> HugeIcons.Idea
    ReasoningLevel.AUTO -> HugeIcons.Idea01
    ReasoningLevel.LOW -> ReasoningLow
    ReasoningLevel.MEDIUM -> ReasoningMedium
    ReasoningLevel.HIGH -> ReasoningHigh
    ReasoningLevel.XHIGH -> ReasoningHigh
    ReasoningLevel.MAX -> ReasoningHigh
}

private fun ReasoningLevel.shape(): RoundedPolygon = when (this) {
    ReasoningLevel.OFF -> MaterialShapes.Circle
    ReasoningLevel.AUTO -> MaterialShapes.Cookie4Sided
    ReasoningLevel.LOW -> MaterialShapes.Cookie6Sided
    ReasoningLevel.MEDIUM -> MaterialShapes.Cookie7Sided
    ReasoningLevel.HIGH -> MaterialShapes.Cookie9Sided
    ReasoningLevel.XHIGH -> MaterialShapes.Cookie12Sided
    ReasoningLevel.MAX -> MaterialShapes.SoftBurst
}

@Composable
internal fun reasoningEffortLabel(effort: String): String = when (effort) {
    "none" -> stringResource(R.string.reasoning_level_none)
    "minimal" -> stringResource(R.string.reasoning_level_minimal)
    "low" -> stringResource(R.string.reasoning_level_low)
    "medium" -> stringResource(R.string.reasoning_level_medium)
    "high" -> stringResource(R.string.reasoning_level_high)
    "xhigh" -> stringResource(R.string.reasoning_level_xhigh)
    "max" -> stringResource(R.string.reasoning_level_max)
    "ultra" -> stringResource(R.string.reasoning_level_ultra)
    else -> effort
}

@Composable
internal fun ReasoningLevel.reasoningPickerLabel(): String = when (this) {
    ReasoningLevel.AUTO -> stringResource(R.string.reasoning_auto)
    else -> reasoningEffortLabel(effort)
}

@Composable
@Preview(showBackground = true)
private fun ReasoningPickerPreview() {
    MaterialTheme {
        var level by remember { mutableStateOf(ReasoningLevel.AUTO) }
        ReasoningPicker(
            reasoningLevel = level,
            onUpdateReasoningLevel = { level = it }
        )
    }
}
