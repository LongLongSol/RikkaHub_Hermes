package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.R
import kotlin.math.roundToInt
import kotlin.uuid.Uuid

internal const val INLINE_SEARCH_MAX_RESULTS = 20
private const val INLINE_SEARCH_ANIM_DURATION_MS = 220

private val INLINE_SEARCH_ICON_SIZE = 32.dp
private val INLINE_SEARCH_BAR_HEIGHT = 40.dp
private val PHONE_HORIZONTAL_INSET = 8.dp

// 与 ChatPage.kt 的 RightBrowserDefaultWidth (300.dp) + RightBrowserDividerWidth (12.dp) 对齐：
// 平板端右边缘采用“中屏初始右边缘”（右屏默认初始分隔条所在 x 位置），
// 不读取当前可能已被右屏压缩或遮挡的中屏实时宽度。
private val TABLET_RIGHT_BROWSER_INITIAL_WIDTH = 300.dp
private val TABLET_RIGHT_BROWSER_DIVIDER_WIDTH = 12.dp
private val TABLET_RIGHT_INITIAL_RESERVED =
    TABLET_RIGHT_BROWSER_INITIAL_WIDTH + TABLET_RIGHT_BROWSER_DIVIDER_WIDTH
private val TABLET_MIN_SEARCH_BAR_WIDTH = 320.dp
private val TABLET_BAR_END_MARGIN = 12.dp

private val DROPDOWN_GAP = 6.dp
private val DROPDOWN_BOTTOM_MARGIN = 16.dp
private val DROPDOWN_MIN_HEIGHT = 120.dp
private val DROPDOWN_MAX_HEIGHT_PHONE = 360.dp
private val DROPDOWN_MAX_HEIGHT_TABLET = 420.dp

@Immutable
data class InlineSearchResultItem(
    val key: String,
    val conversationId: Uuid,
    val nodeId: Uuid? = null,
    val messageId: Uuid? = null,
    val title: String,
    val snippet: String = "",
)

@Immutable
data class InlineSearchState(
    val expanded: Boolean = false,
    val query: String = "",
    val results: List<InlineSearchResultItem> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false,
)

internal data class PhoneSearchBarBoundsPx(
    val popupLeftPx: Int,
    val popupWidthPx: Int,
    val anchorOffsetInPopupPx: Int,
)

internal fun calculatePhoneSearchBarBoundsPx(
    windowWidthPx: Int,
    drawerLeftPx: Int,
    drawerWidthPx: Int,
    anchorLeftPx: Int,
    anchorWidthPx: Int,
    horizontalInsetPx: Int,
): PhoneSearchBarBoundsPx {
    val safeDrawerLeftPx = drawerLeftPx.coerceIn(0, (windowWidthPx - anchorWidthPx).coerceAtLeast(0))
    val effectiveDrawerWidthPx = drawerWidthPx
        .coerceAtLeast(anchorWidthPx + horizontalInsetPx * 2)
        .coerceAtMost((windowWidthPx - safeDrawerLeftPx).coerceAtLeast(anchorWidthPx))
    val targetLeftPx = (safeDrawerLeftPx + horizontalInsetPx)
        .coerceAtMost(anchorLeftPx)
        .coerceAtLeast(0)
    val targetRightPx = (safeDrawerLeftPx + effectiveDrawerWidthPx - horizontalInsetPx)
        .coerceAtLeast(anchorLeftPx + anchorWidthPx)
        .coerceAtMost(windowWidthPx)
    val targetWidthPx = (targetRightPx - targetLeftPx).coerceAtLeast(anchorWidthPx)
    val anchorOffsetInPopupPx = (anchorLeftPx - targetLeftPx)
        .coerceIn(0, (targetWidthPx - anchorWidthPx).coerceAtLeast(0))
    return PhoneSearchBarBoundsPx(
        popupLeftPx = targetLeftPx,
        popupWidthPx = targetWidthPx,
        anchorOffsetInPopupPx = anchorOffsetInPopupPx,
    )
}

internal fun calculateTabletTargetWidthPx(
    windowWidthPx: Int,
    drawerWidthPx: Int,
    anchorLeftPx: Int,
    anchorWidthPx: Int,
    rightInitialReservedPx: Int,
    endMarginPx: Int,
    minBarWidthPx: Int,
): Int {
    // 中屏初始宽度 = 窗口宽 - 左屏当前宽 - 右屏初始占用宽度（300dp + 12dp 分隔条），不读当前中屏实宽
    val initialCenterWidthPx = (windowWidthPx - drawerWidthPx - rightInitialReservedPx)
        .coerceAtLeast(0)
    // 扩展后右边缘 = 左屏当前宽 + 中屏初始宽（即中屏初始右边缘 / 初始分隔条 x 位置）
    val targetRightEdgePx = (drawerWidthPx + initialCenterWidthPx - endMarginPx)
        .coerceAtMost(windowWidthPx - endMarginPx)
    val maxAvailableToRightPx = (windowWidthPx - anchorLeftPx - endMarginPx)
        .coerceAtLeast(anchorWidthPx)
    val desiredWidthPx = (targetRightEdgePx - anchorLeftPx)
        .coerceAtLeast(minBarWidthPx)
    return desiredWidthPx.coerceAtMost(maxAvailableToRightPx)
}

/**
 * 左屏内联搜索入口：渲染搜索图标按钮，点击后原地展开搜索条与悬浮候选列表。
 * 手机端从图标向左右两侧同步展开到左屏两端；平板端只向右展开至中屏初始右边缘。
 */
@Composable
fun ChatSearchInlineTrigger(
    state: InlineSearchState,
    drawerWidth: Dp,
    permanent: Boolean,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectResult: (InlineSearchResultItem) -> Unit,
    modifier: Modifier = Modifier,
    drawerLeftPx: Int = 0,
    onSearchImmediate: (() -> Unit)? = null,
) {
    val density = LocalDensity.current
    val hostImeBottomPx = WindowInsets.ime.getBottom(density)
    var popupImeBottomPx by remember { mutableIntStateOf(0) }
    val effectiveImeBottomPx = maxOf(hostImeBottomPx, popupImeBottomPx)
    val imeVisible = effectiveImeBottomPx > 0

    val latestOnCollapse by rememberUpdatedState(onCollapse)
    var imeSeenOpen by remember(state.expanded) { mutableStateOf(false) }

    // 键盘弹出后再收起时，自动收起搜索条并清空输入
    LaunchedEffect(state.expanded, imeVisible) {
        if (!state.expanded) {
            imeSeenOpen = false
        } else if (imeVisible) {
            imeSeenOpen = true
        } else if (imeSeenOpen) {
            latestOnCollapse()
        }
    }

    // 展开态下按返回键先收起搜索条，不回退页面
    BackHandler(enabled = state.expanded) {
        latestOnCollapse()
    }

    var anchorRect by remember { mutableStateOf(IntRect.Zero) }
    var showPopup by remember { mutableStateOf(state.expanded) }
    val expandProgress = remember { Animatable(if (state.expanded) 1f else 0f) }

    LaunchedEffect(state.expanded) {
        if (state.expanded) {
            showPopup = true
            expandProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = INLINE_SEARCH_ANIM_DURATION_MS,
                    easing = FastOutSlowInEasing,
                ),
            )
        } else if (showPopup) {
            expandProgress.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = INLINE_SEARCH_ANIM_DURATION_MS,
                    easing = FastOutSlowInEasing,
                ),
            )
            showPopup = false
            popupImeBottomPx = 0
        }
    }

    Box(
        modifier = modifier
            .size(INLINE_SEARCH_ICON_SIZE)
            .onGloballyPositioned { coordinates ->
                val bounds = coordinates.boundsInWindow()
                anchorRect = IntRect(
                    left = bounds.left.roundToInt(),
                    top = bounds.top.roundToInt(),
                    right = bounds.right.roundToInt(),
                    bottom = bounds.bottom.roundToInt(),
                )
            }
            .clip(CircleShape)
            .clickable(
                enabled = !state.expanded,
                onClickLabel = stringResource(R.string.chat_page_search_chats),
                onClick = onExpand,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = HugeIcons.Search01,
            contentDescription = stringResource(R.string.chat_page_search_chats),
            modifier = Modifier
                .size(18.dp)
                .graphicsLayer { alpha = if (showPopup) 0f else 1f },
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (showPopup) {
            ChatSearchInlinePopup(
                state = state,
                expandProgress = expandProgress.value,
                anchorRect = anchorRect,
                drawerWidth = drawerWidth,
                drawerLeftPx = drawerLeftPx,
                permanent = permanent,
                effectiveImeBottomPx = effectiveImeBottomPx,
                onPopupImeBottomChange = { popupImeBottomPx = it },
                onCollapse = onCollapse,
                onQueryChange = onQueryChange,
                onSelectResult = onSelectResult,
                onSearchImmediate = onSearchImmediate,
            )
        }
    }
}

@Composable
private fun ChatSearchInlinePopup(
    state: InlineSearchState,
    expandProgress: Float,
    anchorRect: IntRect,
    drawerWidth: Dp,
    drawerLeftPx: Int,
    permanent: Boolean,
    effectiveImeBottomPx: Int,
    onPopupImeBottomChange: (Int) -> Unit,
    onCollapse: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectResult: (InlineSearchResultItem) -> Unit,
    onSearchImmediate: (() -> Unit)?,
) {
    val density = LocalDensity.current
    val windowSize = LocalWindowInfo.current.containerSize
    val statusBarTopPx = WindowInsets.statusBars.getTop(density)
    val navBarBottomPx = WindowInsets.navigationBars.getBottom(density)

    val iconSizePx = with(density) { INLINE_SEARCH_ICON_SIZE.roundToPx() }
    val barHeightPx = with(density) { INLINE_SEARCH_BAR_HEIGHT.roundToPx() }
    val drawerWidthPx = with(density) { drawerWidth.roundToPx() }
    val phoneHorizontalInsetPx = with(density) { PHONE_HORIZONTAL_INSET.roundToPx() }
    val tabletRightReservedPx = with(density) { TABLET_RIGHT_INITIAL_RESERVED.roundToPx() }
    val tabletMinWidthPx = with(density) { TABLET_MIN_SEARCH_BAR_WIDTH.roundToPx() }
    val tabletEndMarginPx = with(density) { TABLET_BAR_END_MARGIN.roundToPx() }
    val dropdownGapPx = with(density) { DROPDOWN_GAP.roundToPx() }
    val dropdownBottomMarginPx = with(density) { DROPDOWN_BOTTOM_MARGIN.roundToPx() }
    val dropdownMinHeightPx = with(density) { DROPDOWN_MIN_HEIGHT.roundToPx() }

    val fallbackAnchorWidthPx = anchorRect.width.takeIf { it > 0 } ?: iconSizePx
    val fallbackAnchorHeightPx = anchorRect.height.takeIf { it > 0 } ?: iconSizePx
    val fallbackAnchorLeftPx = if (anchorRect != IntRect.Zero) {
        anchorRect.left
    } else {
        (drawerLeftPx + drawerWidthPx - fallbackAnchorWidthPx - phoneHorizontalInsetPx).coerceAtLeast(0)
    }
    val fallbackAnchorTopPx = if (anchorRect != IntRect.Zero) anchorRect.top else statusBarTopPx

    val effectiveWindowWidthPx = windowSize.width.coerceAtLeast(drawerWidthPx)
    val effectiveWindowHeightPx = windowSize.height.coerceAtLeast(barHeightPx + dropdownMinHeightPx)

    val phoneBounds = remember(
        effectiveWindowWidthPx,
        drawerLeftPx,
        drawerWidthPx,
        fallbackAnchorLeftPx,
        fallbackAnchorWidthPx,
        phoneHorizontalInsetPx,
    ) {
        calculatePhoneSearchBarBoundsPx(
            windowWidthPx = effectiveWindowWidthPx,
            drawerLeftPx = drawerLeftPx,
            drawerWidthPx = drawerWidthPx,
            anchorLeftPx = fallbackAnchorLeftPx,
            anchorWidthPx = fallbackAnchorWidthPx,
            horizontalInsetPx = phoneHorizontalInsetPx,
        )
    }

    val tabletTargetWidthPx = remember(
        effectiveWindowWidthPx,
        drawerWidthPx,
        fallbackAnchorLeftPx,
        fallbackAnchorWidthPx,
        tabletRightReservedPx,
        tabletEndMarginPx,
        tabletMinWidthPx,
    ) {
        calculateTabletTargetWidthPx(
            windowWidthPx = effectiveWindowWidthPx,
            drawerWidthPx = drawerWidthPx,
            anchorLeftPx = fallbackAnchorLeftPx,
            anchorWidthPx = fallbackAnchorWidthPx,
            rightInitialReservedPx = tabletRightReservedPx,
            endMarginPx = tabletEndMarginPx,
            minBarWidthPx = tabletMinWidthPx,
        )
    }

    val popupWidthPx = if (permanent) tabletTargetWidthPx else phoneBounds.popupWidthPx
    val popupTopPx = (fallbackAnchorTopPx - (barHeightPx - fallbackAnchorHeightPx) / 2)
        .coerceIn(statusBarTopPx, (effectiveWindowHeightPx - barHeightPx).coerceAtLeast(statusBarTopPx))

    val positionProvider = remember(
        permanent,
        drawerLeftPx,
        drawerWidthPx,
        phoneHorizontalInsetPx,
        barHeightPx,
        statusBarTopPx,
    ) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val x = if (permanent) {
                    anchorBounds.left.coerceIn(
                        0,
                        (windowSize.width - anchorBounds.width).coerceAtLeast(0),
                    )
                } else {
                    calculatePhoneSearchBarBoundsPx(
                        windowWidthPx = windowSize.width,
                        drawerLeftPx = drawerLeftPx,
                        drawerWidthPx = drawerWidthPx,
                        anchorLeftPx = anchorBounds.left,
                        anchorWidthPx = anchorBounds.width,
                        horizontalInsetPx = phoneHorizontalInsetPx,
                    ).popupLeftPx
                }
                val y = (anchorBounds.top - (barHeightPx - anchorBounds.height) / 2)
                    .coerceIn(
                        statusBarTopPx,
                        (windowSize.height - barHeightPx).coerceAtLeast(statusBarTopPx),
                    )
                return IntOffset(x, y)
            }
        }
    }

    val latestState by rememberUpdatedState(state)
    val latestOnCollapse by rememberUpdatedState(onCollapse)
    val latestOnQueryChange by rememberUpdatedState(onQueryChange)
    val latestOnSelectResult by rememberUpdatedState(onSelectResult)
    val latestOnSearchImmediate by rememberUpdatedState(onSearchImmediate)

    val textFieldState = remember { TextFieldState(initialText = state.query) }

    LaunchedEffect(state.query) {
        if (textFieldState.text.toString() != state.query) {
            textFieldState.setTextAndPlaceCursorAtEnd(state.query)
        }
    }

    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }
            .distinctUntilChanged()
            .collectLatest { text ->
                if (text != latestState.query) {
                    latestOnQueryChange(text)
                }
            }
    }

    DisposableEffect(Unit) {
        onDispose {
            onPopupImeBottomChange(0)
        }
    }

    val progress = expandProgress.coerceIn(0f, 1f)
    val barLeftInPopupPx = if (permanent) {
        0
    } else {
        lerp(phoneBounds.anchorOffsetInPopupPx.toFloat(), 0f, progress).roundToInt()
    }
    val barRightInPopupPx = if (permanent) {
        lerp(fallbackAnchorWidthPx.toFloat(), popupWidthPx.toFloat(), progress).roundToInt()
    } else {
        lerp(
            (phoneBounds.anchorOffsetInPopupPx + fallbackAnchorWidthPx).toFloat(),
            popupWidthPx.toFloat(),
            progress,
        ).roundToInt()
    }
    val barWidthPx = (barRightInPopupPx - barLeftInPopupPx).coerceAtLeast(fallbackAnchorWidthPx)
    val inputAlpha = ((progress - 0.12f) / 0.65f).coerceIn(0f, 1f)

    val bottomObstructionPx = maxOf(effectiveImeBottomPx, navBarBottomPx)
    val availableBelowPx = (
        effectiveWindowHeightPx - bottomObstructionPx - (popupTopPx + barHeightPx + dropdownGapPx) -
            dropdownBottomMarginPx
        ).coerceAtLeast(dropdownMinHeightPx)
    val maxDropdownHeightDp = with(density) { availableBelowPx.toDp() }
        .coerceAtMost(if (permanent) DROPDOWN_MAX_HEIGHT_TABLET else DROPDOWN_MAX_HEIGHT_PHONE)

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = {
            if (latestState.expanded) {
                latestOnCollapse()
            }
        },
        properties = PopupProperties(
            focusable = true,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            clippingEnabled = false,
        ),
    ) {
        val popupKeyboardController = LocalSoftwareKeyboardController.current
        val focusRequester = remember { FocusRequester() }
        val popupImeBottomPx = WindowInsets.ime.getBottom(density)

        LaunchedEffect(popupImeBottomPx) {
            onPopupImeBottomChange(popupImeBottomPx)
        }

        LaunchedEffect(state.expanded) {
            if (state.expanded) {
                withFrameNanos { }
                runCatching { focusRequester.requestFocus() }
                popupKeyboardController?.show()
            } else {
                popupKeyboardController?.hide()
            }
        }

        fun dismissSearch() {
            popupKeyboardController?.hide()
            if (latestState.expanded) {
                latestOnCollapse()
            }
        }

        fun submitFirstResult() {
            val first = latestState.results.firstOrNull()
            if (first != null) {
                popupKeyboardController?.hide()
                latestOnSelectResult(first)
            } else if (latestState.query.isNotBlank()) {
                latestOnSearchImmediate?.invoke()
            }
        }

        val closeLabel = stringResource(R.string.chat_page_search_close)
        val placeholderText = stringResource(R.string.chat_page_search_placeholder)
        val textStyle = MaterialTheme.typography.bodyMedium.copy(
            color = MaterialTheme.colorScheme.onSurface,
        )

        Column(
            modifier = Modifier.width(with(density) { popupWidthPx.toDp() }),
        ) {
            Surface(
                modifier = Modifier
                    .offset { IntOffset(x = barLeftInPopupPx, y = 0) }
                    .width(with(density) { barWidthPx.toDp() })
                    .height(INLINE_SEARCH_BAR_HEIGHT),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = progress),
                contentColor = MaterialTheme.colorScheme.onSurface,
                tonalElevation = 3.dp * progress,
                shadowElevation = 6.dp * progress,
                border = if (progress > 0.05f) {
                    BorderStroke(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f * progress),
                    )
                } else {
                    null
                },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(end = 4.dp * progress),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 14.dp * progress, end = 4.dp * progress)
                            .graphicsLayer { alpha = inputAlpha },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        BasicTextField(
                            state = textFieldState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown &&
                                        (event.key == Key.Enter || event.key == Key.NumPadEnter)
                                    ) {
                                        submitFirstResult()
                                        true
                                    } else {
                                        false
                                    }
                                },
                            textStyle = textStyle,
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            lineLimits = TextFieldLineLimits.SingleLine,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            onKeyboardAction = { submitFirstResult() },
                            decorator = { innerTextField ->
                                Box(contentAlignment = Alignment.CenterStart) {
                                    if (textFieldState.text.isEmpty()) {
                                        Text(
                                            text = placeholderText,
                                            style = textStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    innerTextField()
                                }
                            },
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(INLINE_SEARCH_ICON_SIZE)
                            .clip(CircleShape)
                            .clickable(
                                onClickLabel = closeLabel,
                                onClick = { dismissSearch() },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = HugeIcons.Search01,
                            contentDescription = closeLabel,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // 无输入时不显示候选区；展开后输入关键字才在下方悬浮弹出候选列表
            if (state.expanded && state.query.isNotBlank() && progress > 0.5f) {
                Spacer(modifier = Modifier.height(DROPDOWN_GAP))
                InlineSearchResultsDropdown(
                    state = state,
                    maxHeight = maxDropdownHeightDp,
                    onSelectResult = { item ->
                        popupKeyboardController?.hide()
                        latestOnSelectResult(item)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun InlineSearchResultsDropdown(
    state: InlineSearchState,
    maxHeight: Dp,
    onSelectResult: (InlineSearchResultItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val visibleResults = remember(state.results) {
        state.results.take(INLINE_SEARCH_MAX_RESULTS)
    }

    Surface(
        modifier = modifier.heightIn(max = maxHeight),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (state.loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            when {
                visibleResults.isEmpty() && !state.loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(
                                if (state.failed) R.string.error_title_operation else R.string.search_page_no_results,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                visibleResults.isNotEmpty() -> {
                    LazyColumn(
                        contentPadding = PaddingValues(vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(
                            items = visibleResults,
                            key = { it.key },
                        ) { item ->
                            InlineSearchResultRow(
                                item = item,
                                onClick = { onSelectResult(item) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineSearchResultRow(
    item: InlineSearchResultItem,
    onClick: () -> Unit,
) {
    val untitled = stringResource(R.string.search_page_untitled)
    val highlightColor = MaterialTheme.colorScheme.tertiaryContainer
    val snippetText = remember(item.snippet, highlightColor) {
        if (item.snippet.isBlank()) null else buildHighlightedSnippet(item.snippet, highlightColor)
    }

    Surface(
        onClick = onClick,
        color = Color.Transparent,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = item.title.ifBlank { untitled },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (snippetText != null) {
                Text(
                    text = snippetText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun buildHighlightedSnippet(
    snippet: String,
    highlightColor: Color,
) = buildAnnotatedString {
    var index = 0
    while (index < snippet.length) {
        val start = snippet.indexOf('[', index)
        if (start == -1) {
            append(snippet.substring(index))
            break
        }
        if (start > index) {
            append(snippet.substring(index, start))
        }
        val end = snippet.indexOf(']', start + 1)
        if (end == -1) {
            append(snippet.substring(start))
            break
        }
        val matched = snippet.substring(start + 1, end)
        withStyle(SpanStyle(background = highlightColor)) {
            append(matched)
        }
        index = end + 1
    }
}
