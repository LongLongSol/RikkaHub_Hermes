package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import kotlinx.coroutines.flow.distinctUntilChanged
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.modifier.shimmer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.uuid.Uuid

internal const val INLINE_SEARCH_MAX_RESULTS = 20
private const val INLINE_SEARCH_VISIBLE_ROWS = 3
private const val SEARCH_BAR_DURATION_MS = 240

internal val ChatTopBarButtonSize = 48.dp
internal val ChatTopBarIconSize = 24.dp
private val DROPDOWN_GAP = 6.dp
private val DROPDOWN_BOTTOM_MARGIN = 16.dp
private val INLINE_SEARCH_ROW_HEIGHT = 72.dp
private val INLINE_SEARCH_ROW_SPACING = 2.dp
private val INLINE_SEARCH_LIST_VERTICAL_PADDING = 6.dp
private val INLINE_SEARCH_DROPDOWN_HEIGHT =
    INLINE_SEARCH_LIST_VERTICAL_PADDING * 2 +
        INLINE_SEARCH_ROW_HEIGHT * INLINE_SEARCH_VISIBLE_ROWS +
        INLINE_SEARCH_ROW_SPACING * (INLINE_SEARCH_VISIBLE_ROWS - 1)
private val SCROLLBAR_WIDTH = 4.dp
private val SCROLLBAR_END_INSET = 4.dp
private val SCROLLBAR_VERTICAL_INSET = 8.dp
private val SCROLLBAR_MIN_THUMB_HEIGHT = 24.dp
private val SKELETON_BAR_CORNER_RADIUS = 6.dp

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

@Stable
internal class InlineSearchTransitionState(initialExpanded: Boolean = false) {
    val progressAnim = Animatable(if (initialExpanded) 1f else 0f)

    val progress: Float
        get() = progressAnim.value

    val isVisible: Boolean
        get() = progressAnim.value > 0f
}

@Composable
internal fun ChatSearchInline(
    state: InlineSearchState,
    onCollapse: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectResult: (InlineSearchResultItem) -> Unit,
    onSearchImmediate: () -> Unit,
    onFocusLost: () -> Unit = onCollapse,
    textInputOwner: TextInputOwner = LocalTextInputOwner.current,
    transitionState: InlineSearchTransitionState = remember { InlineSearchTransitionState(state.expanded) },
) {
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val navigationBars = WindowInsets.navigationBars

    LaunchedEffect(state.expanded, transitionState) {
        val target = if (state.expanded) 1f else 0f
        val current = transitionState.progressAnim.value
        if (current != target) {
            val durationMs = (SEARCH_BAR_DURATION_MS * abs(target - current))
                .roundToInt()
                .coerceAtLeast(1)
            transitionState.progressAnim.animateTo(
                targetValue = target,
                animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
            )
        }
    }
    BackHandler(enabled = state.expanded, onBack = onCollapse)

    fun submitSearch() {
        val first = state.results.firstOrNull().takeUnless { state.loading }
        if (first != null) {
            onSelectResult(first)
        } else if (state.query.isNotBlank()) {
            onSearchImmediate()
        }
    }

    val inputReady by remember(state.expanded, transitionState) {
        derivedStateOf { state.expanded && transitionState.progress == 1f }
    }
    val showEndAction by remember(transitionState) {
        derivedStateOf { transitionState.isVisible }
    }
    val containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    val wingPath = remember { Path() }
    val barBoundsState = remember { mutableStateOf(IntRect.Zero) }
    val hasBarBounds by remember { derivedStateOf { barBoundsState.value.width > 0 } }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(ChatTopBarButtonSize)
            .onGloballyPositioned { coordinates ->
                val bounds = coordinates.boundsInWindow()
                val leftPx = bounds.left.roundToInt()
                val topPx = bounds.top.roundToInt()
                val next = IntRect(
                    left = leftPx,
                    top = topPx,
                    right = leftPx + coordinates.size.width,
                    bottom = topPx + coordinates.size.height,
                )
                if (barBoundsState.value != next) {
                    barBoundsState.value = next
                }
            }
            .drawBehind {
                val progress = transitionState.progress
                if (progress > 0f) {
                    val radius = size.height / 2f
                    val halfWidth = size.width / 2f
                    val startWidth = size.height.coerceAtMost(halfWidth)
                    val wingWidth = lerp(startWidth, halfWidth, progress)
                    val gap = (size.width - wingWidth * 2f).coerceAtLeast(0f)
                    val fillAlpha = (progress / 0.15f).coerceIn(0f, 1f)
                    val fillColor = containerColor.copy(alpha = fillAlpha)
                    val outerCorner = CornerRadius(radius, radius)

                    if (progress >= 1f || gap <= 0.5f) {
                        // 两半在中点合拢后改为整条圆角胶囊，确保接合处无缝隙。
                        drawRoundRect(
                            color = fillColor,
                            cornerRadius = outerCorner,
                        )
                    } else {
                        // 左半从左端点 1 向右延长，右半从右端点 2 向左延长；
                        // 临近中点时内侧圆角随剩余间距平滑收平，合拢成完整搜索栏。
                        val innerRadius = (gap / 2f).coerceIn(0f, radius)
                        val innerCorner = CornerRadius(innerRadius, innerRadius)
                        wingPath.rewind()
                        wingPath.addRoundRect(
                            RoundRect(
                                left = 0f,
                                top = 0f,
                                right = wingWidth,
                                bottom = size.height,
                                topLeftCornerRadius = outerCorner,
                                topRightCornerRadius = innerCorner,
                                bottomRightCornerRadius = innerCorner,
                                bottomLeftCornerRadius = outerCorner,
                            ),
                        )
                        wingPath.addRoundRect(
                            RoundRect(
                                left = size.width - wingWidth,
                                top = 0f,
                                right = size.width,
                                bottom = size.height,
                                topLeftCornerRadius = innerCorner,
                                topRightCornerRadius = outerCorner,
                                bottomRightCornerRadius = outerCorner,
                                bottomLeftCornerRadius = innerCorner,
                            ),
                        )
                        drawPath(path = wingPath, color = fillColor)
                    }

                    val borderAlpha = ((progress - 0.85f) / 0.15f).coerceIn(0f, 1f)
                    if (borderAlpha > 0f) {
                        val strokePx = 1.dp.toPx()
                        val halfStroke = strokePx / 2f
                        val insetRadius = (radius - halfStroke).coerceAtLeast(0f)
                        drawRoundRect(
                            color = borderColor.copy(alpha = borderColor.alpha * borderAlpha),
                            topLeft = Offset(halfStroke, halfStroke),
                            size = Size(
                                width = (size.width - strokePx).coerceAtLeast(0f),
                                height = (size.height - strokePx).coerceAtLeast(0f),
                            ),
                            cornerRadius = CornerRadius(insetRadius, insetRadius),
                            style = Stroke(width = strokePx),
                        )
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        if (state.expanded) {
            // 展开时拦截整条搜索胶囊的点击，避免留白穿透到外层收起遮罩或被覆盖的按钮。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = true)
                            down.consume()
                            waitForUpOrCancellation()?.consume()
                        }
                    },
            )
        }
        if (inputReady) {
            InlineSearchInput(
                state = state,
                imeInsets = imeInsets,
                textInputOwner = textInputOwner,
                onCollapse = onCollapse,
                onFocusLost = onFocusLost,
                onQueryChange = onQueryChange,
                onSubmit = { submitSearch() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(ChatTopBarButtonSize)
                    .padding(start = 16.dp, end = ChatTopBarButtonSize),
            )
            if (state.query.isNotBlank() && hasBarBounds) {
                val windowInfo = LocalWindowInfo.current
                val gapPx = remember(density) { with(density) { DROPDOWN_GAP.roundToPx() } }
                val bottomMarginPx = remember(density) { with(density) { DROPDOWN_BOTTOM_MARGIN.roundToPx() } }
                val maxDropdownHeightPx = remember(density) {
                    with(density) { INLINE_SEARCH_DROPDOWN_HEIGHT.roundToPx() }
                }
                val positionProvider = remember(gapPx) {
                    object : PopupPositionProvider {
                        override fun calculatePosition(
                            anchorBounds: IntRect,
                            windowSize: IntSize,
                            layoutDirection: LayoutDirection,
                            popupContentSize: IntSize,
                        ) = IntOffset(anchorBounds.left, anchorBounds.bottom + gapPx)
                    }
                }
                Popup(
                    popupPositionProvider = positionProvider,
                    properties = PopupProperties(
                        focusable = false,
                        dismissOnBackPress = false,
                        dismissOnClickOutside = false,
                        clippingEnabled = false,
                    ),
                ) {
                    InlineSearchResultsDropdown(
                        state = state,
                        onSelectResult = onSelectResult,
                        modifier = Modifier.layout { measurable, constraints ->
                            val bounds = barBoundsState.value
                            val windowHeightPx = windowInfo.containerSize.height
                            val imeBottomPx = if (textInputOwner.owns(TextInputTarget.DrawerSearch)) {
                                imeInsets.getBottom(this)
                            } else {
                                0
                            }
                            val bottomInsetPx = maxOf(imeBottomPx, navigationBars.getBottom(this))
                            val availableHeightPx = (
                                windowHeightPx - bottomInsetPx - bounds.bottom - gapPx - bottomMarginPx
                                ).coerceAtLeast(0)
                            val targetWidthPx = bounds.width.coerceIn(constraints.minWidth, constraints.maxWidth)
                            if (availableHeightPx <= 0 || targetWidthPx <= 0) {
                                return@layout layout(0, 0) {}
                            }
                            val targetHeightPx = minOf(maxDropdownHeightPx, availableHeightPx)
                                .coerceIn(constraints.minHeight, constraints.maxHeight)
                            val placeable = measurable.measure(
                                constraints.copy(
                                    minWidth = targetWidthPx,
                                    maxWidth = targetWidthPx,
                                    minHeight = targetHeightPx,
                                    maxHeight = targetHeightPx,
                                ),
                            )
                            layout(placeable.width, placeable.height) {
                                placeable.placeRelative(0, 0)
                            }
                        },
                    )
                }
            }
        }
        if (showEndAction) {
            IconButton(
                onClick = { submitSearch() },
                enabled = inputReady,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(ChatTopBarButtonSize),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = RightBrowserPanelIcon,
                        contentDescription = null,
                        modifier = Modifier
                            .size(ChatTopBarIconSize)
                            .graphicsLayer {
                                val t = (transitionState.progress * 2f).coerceIn(0f, 1f)
                                alpha = 1f - t
                                val scale = lerp(1f, 0.72f, t)
                                scaleX = scale
                                scaleY = scale
                            },
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                    Icon(
                        imageVector = HugeIcons.Search01,
                        contentDescription = if (inputReady) stringResource(R.string.chat_page_search_chats) else null,
                        modifier = Modifier
                            .size(ChatTopBarIconSize)
                            .graphicsLayer {
                                val t = ((transitionState.progress - 0.4f) / 0.6f).coerceIn(0f, 1f)
                                alpha = t
                                val scale = lerp(0.72f, 1f, t)
                                scaleX = scale
                                scaleY = scale
                            },
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun InlineSearchInput(
    state: InlineSearchState,
    imeInsets: WindowInsets,
    textInputOwner: TextInputOwner,
    onCollapse: () -> Unit,
    onFocusLost: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val textFieldState = remember { TextFieldState(initialText = state.query) }
    val latestState by rememberUpdatedState(state)
    val latestOnQueryChange by rememberUpdatedState(onQueryChange)
    val latestOnCollapse by rememberUpdatedState(onCollapse)
    val latestOnFocusLost by rememberUpdatedState(onFocusLost)
    val focusRequester = remember { FocusRequester() }
    val focusToken = remember { Any() }
    val density = LocalDensity.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var hadFocus by remember { mutableStateOf(false) }

    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }.collect { text ->
            if (text != latestState.query) latestOnQueryChange(text)
        }
    }
    LaunchedEffect(focusRequester) {
        withFrameNanos { }
        focusRequester.requestFocus()
        keyboardController?.show()
    }
    LaunchedEffect(imeInsets, density) {
        var imeSeenOpen = false
        snapshotFlow { hadFocus to (imeInsets.getBottom(density) > 0) }
            .distinctUntilChanged()
            .collect { (focused, imeVisible) ->
                if (!focused) {
                    imeSeenOpen = false
                } else if (imeVisible) {
                    imeSeenOpen = true
                } else if (imeSeenOpen) {
                    imeSeenOpen = false
                    latestOnCollapse()
                }
            }
    }
    DisposableEffect(keyboardController, textInputOwner) {
        onDispose {
            if (textInputOwner.active == TextInputTarget.DrawerSearch ||
                textInputOwner.active == TextInputTarget.None
            ) {
                keyboardController?.hide()
            }
            textInputOwner.release(TextInputTarget.DrawerSearch, focusToken)
        }
    }

    val textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface)
    BasicTextField(
        state = textFieldState,
        modifier = modifier
            .focusRequester(focusRequester)
            .onFocusChanged { focus ->
                textInputOwner.onFocusChanged(
                    target = TextInputTarget.DrawerSearch,
                    focused = focus.isFocused,
                    token = focusToken,
                )
                if (focus.isFocused) {
                    hadFocus = true
                } else if (hadFocus) {
                    hadFocus = false
                    latestOnFocusLost()
                }
            }
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && (event.key == Key.Enter || event.key == Key.NumPadEnter)) {
                    onSubmit()
                    true
                } else {
                    false
                }
            },
        textStyle = textStyle,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        onKeyboardAction = { onSubmit() },
        decorator = { innerTextField ->
            Box(
                modifier = Modifier.fillMaxHeight(),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (textFieldState.text.isEmpty()) {
                    Text(
                        text = stringResource(R.string.chat_page_search_placeholder),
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

@Composable
private fun InlineSearchResultsDropdown(
    state: InlineSearchState,
    onSelectResult: (InlineSearchResultItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val visibleResults = remember(state.results) {
        state.results.take(INLINE_SEARCH_MAX_RESULTS)
    }
    val listState = rememberLazyListState()
    LaunchedEffect(visibleResults) {
        if (visibleResults.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }
    val scrollbarThumbBaseColor = MaterialTheme.colorScheme.onSurfaceVariant
    val scrollbarTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)

    Surface(
        modifier = modifier,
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
        when {
            state.loading -> {
                InlineSearchSkeletonList(
                    modifier = Modifier.fillMaxSize(),
                )
            }

            visibleResults.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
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

            else -> {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(vertical = INLINE_SEARCH_LIST_VERTICAL_PADDING),
                    verticalArrangement = Arrangement.spacedBy(INLINE_SEARCH_ROW_SPACING),
                    modifier = Modifier
                        .fillMaxSize()
                        .inlineSearchVerticalScrollbar(
                            listState = listState,
                            itemCount = visibleResults.size,
                            rowHeight = INLINE_SEARCH_ROW_HEIGHT,
                            rowSpacing = INLINE_SEARCH_ROW_SPACING,
                            verticalPadding = INLINE_SEARCH_LIST_VERTICAL_PADDING,
                            thumbBaseColor = scrollbarThumbBaseColor,
                            trackColor = scrollbarTrackColor,
                        ),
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

private data class SkeletonRowSpec(
    val titleFraction: Float,
    val snippetLine1Fraction: Float,
    val snippetLine2Fraction: Float,
)

private val SKELETON_ROW_SPECS = listOf(
    SkeletonRowSpec(titleFraction = 0.48f, snippetLine1Fraction = 0.92f, snippetLine2Fraction = 0.68f),
    SkeletonRowSpec(titleFraction = 0.38f, snippetLine1Fraction = 0.84f, snippetLine2Fraction = 0.56f),
    SkeletonRowSpec(titleFraction = 0.54f, snippetLine1Fraction = 0.88f, snippetLine2Fraction = 0.62f),
)

@Composable
private fun InlineSearchSkeletonList(
    modifier: Modifier = Modifier,
) {
    val searchingLabel = stringResource(R.string.loading_searching)
    val titleBarColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)
    val snippetBarColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f)
    val barShape = RoundedCornerShape(SKELETON_BAR_CORNER_RADIUS)

    Column(
        modifier = modifier
            .padding(vertical = INLINE_SEARCH_LIST_VERTICAL_PADDING)
            .shimmer(isLoading = true)
            .semantics { contentDescription = searchingLabel },
        verticalArrangement = Arrangement.spacedBy(INLINE_SEARCH_ROW_SPACING),
    ) {
        for (index in 0 until INLINE_SEARCH_VISIBLE_ROWS) {
            val spec = SKELETON_ROW_SPECS[index % SKELETON_ROW_SPECS.size]
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(INLINE_SEARCH_ROW_HEIGHT)
                    .padding(start = 6.dp, end = 12.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(spec.titleFraction)
                            .height(14.dp)
                            .background(titleBarColor, barShape),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(spec.snippetLine1Fraction)
                            .height(11.dp)
                            .background(snippetBarColor, barShape),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(spec.snippetLine2Fraction)
                            .height(11.dp)
                            .background(snippetBarColor, barShape),
                    )
                }
            }
        }
    }
}

private fun Modifier.inlineSearchVerticalScrollbar(
    listState: LazyListState,
    itemCount: Int,
    rowHeight: Dp,
    rowSpacing: Dp,
    verticalPadding: Dp,
    thumbBaseColor: Color,
    trackColor: Color,
): Modifier = drawWithContent {
    drawContent()
    if (itemCount <= 0) return@drawWithContent
    val viewportHeight = size.height
    if (viewportHeight <= 0f) return@drawWithContent

    val rowHeightPx = rowHeight.toPx()
    val spacingPx = rowSpacing.toPx()
    val paddingPx = verticalPadding.toPx()
    val stridePx = rowHeightPx + spacingPx
    val totalContentHeight = paddingPx * 2f + itemCount * rowHeightPx + (itemCount - 1) * spacingPx
    if (totalContentHeight <= viewportHeight + 0.5f) return@drawWithContent

    val layoutInfo = listState.layoutInfo
    val firstVisible = layoutInfo.visibleItemsInfo.firstOrNull()
    val scrollOffsetPx = if (firstVisible != null) {
        val itemTopInContent = paddingPx + firstVisible.index * stridePx
        val itemTopInViewport = firstVisible.offset - layoutInfo.viewportStartOffset
        itemTopInContent - itemTopInViewport
    } else {
        listState.firstVisibleItemIndex * stridePx + listState.firstVisibleItemScrollOffset
    }
    val maxScrollPx = (totalContentHeight - viewportHeight).coerceAtLeast(1f)
    val scrollFraction = (scrollOffsetPx / maxScrollPx).coerceIn(0f, 1f)

    val trackInset = SCROLLBAR_VERTICAL_INSET.toPx()
    val trackHeight = (viewportHeight - trackInset * 2f).coerceAtLeast(0f)
    if (trackHeight <= 0f) return@drawWithContent

    val barWidth = SCROLLBAR_WIDTH.toPx()
    val endInset = SCROLLBAR_END_INSET.toPx()
    val barLeft = if (layoutDirection == LayoutDirection.Ltr) {
        size.width - endInset - barWidth
    } else {
        endInset
    }
    val cornerRadius = CornerRadius(barWidth / 2f)

    drawRoundRect(
        color = trackColor,
        topLeft = Offset(barLeft, trackInset),
        size = Size(barWidth, trackHeight),
        cornerRadius = cornerRadius,
    )

    val minThumbHeight = SCROLLBAR_MIN_THUMB_HEIGHT.toPx().coerceAtMost(trackHeight)
    val thumbHeight = (trackHeight * (viewportHeight / totalContentHeight))
        .coerceIn(minThumbHeight, trackHeight)
    val thumbTop = trackInset + (trackHeight - thumbHeight) * scrollFraction
    val thumbAlpha = if (listState.isScrollInProgress) 0.8f else 0.5f
    drawRoundRect(
        color = thumbBaseColor.copy(alpha = thumbAlpha),
        topLeft = Offset(barLeft, thumbTop),
        size = Size(barWidth, thumbHeight),
        cornerRadius = cornerRadius,
    )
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
            .height(INLINE_SEARCH_ROW_HEIGHT)
            .padding(start = 6.dp, end = 12.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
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
