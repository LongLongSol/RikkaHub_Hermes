package me.rerere.rikkahub.ui.pages.chat

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalScrollCaptureInProgress
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlin.uuid.Uuid
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.ai.ui.UIMessage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.hermes.HermesHistoryState
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.model.withConversation
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.ui.components.message.ChatMessage
import me.rerere.rikkahub.ui.components.ui.ErrorCardsDisplay
import me.rerere.rikkahub.ui.components.ui.SkeletonChatMessagesPlaceholder
import me.rerere.rikkahub.ui.hooks.ImeLazyListAutoScroller
import me.rerere.rikkahub.ui.theme.ChatFontProvider
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.ListSelectableItem

private const val TAG = "ChatList"
private const val HermesOlderHeaderKey = "HermesOlderHistoryHeader"
private const val HermesInitialSkeletonKey = "HermesInitialMessageSkeleton"
private const val LoadingIndicatorKey = "LoadingIndicator"
private const val ScrollBottomKey = "ScrollBottomKey"

private data class ReplyScrollState(
    val layout: LazyListLayoutInfo,
    val scrolling: Boolean,
    val canScrollForward: Boolean,
    val loading: Boolean,
    val scrollRequest: Int,
)

@Composable
fun ChatList(
    innerPadding: PaddingValues,
    conversation: Conversation,
    state: LazyListState,
    selectionState: ChatSelectionState,
    scrollAnchor: ChatScrollAnchorState,
    loading: Boolean,
    compressing: Boolean = false,
    processingStatus: String? = null,
    settings: Settings,
    hazeState: HazeState,
    errors: List<ChatError> = emptyList(),
    onDismissError: (Uuid) -> Unit = {},
    onClearAllErrors: () -> Unit = {},
    onRegenerate: (UIMessage) -> Unit = {},
    onEdit: (UIMessage) -> Unit = {},
    onForkMessage: (UIMessage) -> Unit = {},
    onDelete: (UIMessage) -> Unit = {},
    onUpdateMessage: (MessageNode) -> Unit = {},
    onTranslate: ((UIMessage, java.util.Locale) -> Unit)? = null,
    onClearTranslation: (UIMessage) -> Unit = {},
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onToggleFavorite: ((MessageNode) -> Unit)? = null,
    onConversationSystemPromptChange: ((String?) -> Unit)? = null,
    isHermes: Boolean = false,
    hermesHistoryState: HermesHistoryState = HermesHistoryState(),
    chatListInitialized: Boolean = true,
    onLoadOlderMessages: (() -> Unit)? = null,
    imeEnabled: Boolean = true,
) {
    ChatListNormal(
        innerPadding = innerPadding,
        conversation = conversation,
        state = state,
        scrollAnchor = scrollAnchor,
        loading = loading,
        compressing = compressing,
        processingStatus = processingStatus,
        settings = settings,
        hazeState = hazeState,
        errors = errors,
        onDismissError = onDismissError,
        onClearAllErrors = onClearAllErrors,
        onRegenerate = onRegenerate,
        onEdit = onEdit,
        onForkMessage = onForkMessage,
        onDelete = onDelete,
        onUpdateMessage = onUpdateMessage,
        onTranslate = onTranslate,
        onClearTranslation = onClearTranslation,
        onToolApproval = onToolApproval,
        onToolAnswer = onToolAnswer,
        onToggleFavorite = onToggleFavorite,
        onConversationSystemPromptChange = onConversationSystemPromptChange,
        selectionState = selectionState,
        isHermes = isHermes,
        hermesHistoryState = hermesHistoryState,
        chatListInitialized = chatListInitialized,
        onLoadOlderMessages = onLoadOlderMessages,
        imeEnabled = imeEnabled,
    )
}

// 顶部渐隐：消息滚到标题栏下面时逐渐透明，从状态栏一直淡出到标题栏下沿之外，保证标题可读。
// 让内容自己变透明而不是盖一层背景色，背景图和动态渐变背景才不会被盖住。
internal fun Modifier.topFadingEdge(
    height: Dp,
    opaqueCoverHeight: Dp = 0.dp,
): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        val fadeHeight = height.toPx().coerceAtLeast(1f)
        val coverPx = opaqueCoverHeight.toPx().coerceIn(0f, fadeHeight)
        val brush = if (coverPx > 0f) {
            val coverStop = (coverPx / fadeHeight).coerceIn(0f, 0.98f)
            Brush.verticalGradient(
                0f to Color.Transparent,
                coverStop to Color.Transparent,
                1f to Color.Black,
                startY = 0f,
                endY = fadeHeight,
            )
        } else {
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.6f to Color.Black.copy(alpha = 0.15f),
                1f to Color.Black,
                startY = 0f,
                endY = fadeHeight,
            )
        }
        onDrawWithContent {
            drawContent()
            drawRect(brush, size = Size(size.width, fadeHeight), blendMode = BlendMode.DstIn)
        }
    }

@Composable
private fun ChatListNormal(
    innerPadding: PaddingValues,
    conversation: Conversation,
    state: LazyListState,
    scrollAnchor: ChatScrollAnchorState,
    loading: Boolean,
    compressing: Boolean,
    processingStatus: String? = null,
    settings: Settings,
    hazeState: HazeState,
    errors: List<ChatError>,
    onDismissError: (Uuid) -> Unit,
    onClearAllErrors: () -> Unit,
    onRegenerate: (UIMessage) -> Unit,
    onEdit: (UIMessage) -> Unit,
    onForkMessage: (UIMessage) -> Unit,
    onDelete: (UIMessage) -> Unit,
    onUpdateMessage: (MessageNode) -> Unit,
    onTranslate: ((UIMessage, java.util.Locale) -> Unit)?,
    onClearTranslation: (UIMessage) -> Unit,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onToggleFavorite: ((MessageNode) -> Unit)? = null,
    onConversationSystemPromptChange: ((String?) -> Unit)? = null,
    selectionState: ChatSelectionState,
    isHermes: Boolean = false,
    hermesHistoryState: HermesHistoryState = HermesHistoryState(),
    chatListInitialized: Boolean = true,
    onLoadOlderMessages: (() -> Unit)? = null,
    imeEnabled: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val loadingState by rememberUpdatedState(loading)
    val currentHermesHistoryState by rememberUpdatedState(hermesHistoryState)
    val currentOnLoadOlder by rememberUpdatedState(onLoadOlderMessages)
    var isRecentScroll by remember { mutableStateOf(false) }
    var stickyFollowBottom by remember(state, conversation.id, scrollAnchor) { mutableStateOf(true) }
    val conversationUpdated by rememberUpdatedState(conversation)
    val density = LocalDensity.current
    val inputBarHeight by rememberUpdatedState(with(density) { innerPadding.calculateBottomPadding().roundToPx() })
    val activity = context as? me.rerere.rikkahub.RouteActivity

    DisposableEffect(Unit) {
        val listener: (Boolean) -> Boolean = { isVolumeUp ->
            if (settings.displaySetting.enableVolumeKeyScroll) {
                // 列表视口包含标题栏和输入区遮住的部分，翻页时只按可见区域计算
                val coveredPx = with(density) {
                    (innerPadding.calculateTopPadding() + 32.dp + innerPadding.calculateBottomPadding()).toPx()
                }
                val scrollAmount = (state.layoutInfo.viewportSize.height - coveredPx) *
                    settings.displaySetting.volumeKeyScrollRatio
                scope.launch { state.scrollBy(if (isVolumeUp) -scrollAmount else scrollAmount) }
                true
            } else false
        }
        activity?.volumeKeyListeners?.add(listener)
        onDispose {
            activity?.volumeKeyListeners?.remove(listener)
        }
    }

    fun LazyListLayoutInfo.isAtBottom(): Boolean {
        val lastItem = visibleItemsInfo.lastOrNull() ?: return false
        if (lastItem.key != ScrollBottomKey) return false
        val lastPos = lastItem.offset + lastItem.size
        val inputPos = viewportEndOffset - inputBarHeight
        return lastPos <= inputPos - 8
    }

    // 聊天选择
    val selectedItems = selectionState.selectedItems
    var showExportSheet by remember { mutableStateOf(false) }

    // 自动跟随键盘滚动（仅在当前面板持有文本输入焦点时生效）
    ImeLazyListAutoScroller(
        lazyListState = state,
        enabled = imeEnabled,
        canScroll = scrollAnchor::allowsImeScroll,
    )

    // 发送后用户消息置顶，最后一条消息把下面不够一屏的部分用空白补上
    val lastNodeMinHeight = scrollAnchor.rememberLastNodeMinHeight(
        listState = state,
        nodes = conversation.messageNodes,
        bottomKey = ScrollBottomKey,
    )

    val assistant = remember(
        settings.assistants,
        conversation.assistantId,
        conversation.config,
        conversation.modeInjectionIds,
        conversation.lorebookIds,
    ) {
        // 工作区等配置在会话开始后以会话上固定的为准
        settings.getAssistantById(conversation.assistantId)?.withConversation(conversation)
    }
    val modelById = remember(settings.providers) {
        settings.providers
            .flatMap { it.models }
            .associateBy { it.id }
    }
    val fallbackHermesModel = remember(settings, conversation, isHermes) {
        if (isHermes) settings.getChatModelOf(conversation) else null
    }
    val lastMessageIndex = conversation.messageNodes.lastIndex
    val showOlderHistoryHeader = isHermes && (hermesHistoryState.hasMoreOlder || hermesHistoryState.isLoadingOlder)
    var hadOlderHeaderBeforePrepend by remember(conversation.id) { mutableStateOf(showOlderHistoryHeader) }
    var lastHandledPrependToken by remember(conversation.id) { mutableStateOf(0L) }

    // 仅在列表已完成初始滚底且用户主动向上滑动到顶部附近时自动触发懒加载，避免刚打开就误拉全量历史。
    LaunchedEffect(state, conversation.id, isHermes, chatListInitialized) {
        if (!isHermes || !chatListInitialized) return@LaunchedEffect
        snapshotFlow { state.isScrollInProgress to state.firstVisibleItemIndex }
            .collect { (scrolling, firstVisible) ->
                val history = currentHermesHistoryState
                if (scrolling && firstVisible <= 1 && history.hasMoreOlder && !history.isLoadingOlder) {
                    hadOlderHeaderBeforePrepend = true
                    currentOnLoadOlder?.invoke()
                }
            }
    }

    // 顶部 prepend 更早一批消息后保持当前阅读位置不跳动。
    LaunchedEffect(hermesHistoryState.prependedEvent?.token) {
        val event = hermesHistoryState.prependedEvent ?: return@LaunchedEffect
        if (event.token == lastHandledPrependToken) return@LaunchedEffect
        lastHandledPrependToken = event.token
        if (event.addedNodeCount > 0) {
            val headerShift = if (hadOlderHeaderBeforePrepend && !showOlderHistoryHeader) -1 else 0
            val targetIndex = (state.firstVisibleItemIndex + event.addedNodeCount + headerShift).coerceAtLeast(0)
            state.scrollToItem(targetIndex, state.firstVisibleItemScrollOffset)
        }
        hadOlderHeaderBeforePrepend = showOlderHistoryHeader
    }

    val showInitialMessageSkeleton = isHermes && hermesHistoryState.initialLoading && conversation.messageNodes.isEmpty()
    val showTopRefreshBar = isHermes && (
        (hermesHistoryState.initialLoading && conversation.messageNodes.isNotEmpty()) ||
            hermesHistoryState.isLoadingOlder
        )

    Box(
        modifier = Modifier
            .fillMaxSize(),
    ) {
        // 停在底部时跟随输出；有置顶的用户消息时回复在它下面展开，不跟随
        LaunchedEffect(state, conversation.id, scrollAnchor) {
            var wasLoading = false
            var wasAtBottom = false
            var lastScrollRequest = scrollAnchor.scrollRequest
            snapshotFlow {
                ReplyScrollState(
                    state.layoutInfo,
                    state.isScrollInProgress,
                    state.canScrollForward,
                    loadingState,
                    scrollAnchor.scrollRequest,
                )
            }.collect { (layout, scrolling, canScrollForward, loadingNow, scrollRequest) ->
                val followsRequest = scrollAnchor.followReply && scrollRequest != lastScrollRequest
                lastScrollRequest = scrollRequest
                if (scrollAnchor.nodeId != null || layout.visibleItemsInfo.isEmpty()) return@collect

                val atBottom = layout.isAtBottom() || !canScrollForward
                when {
                    followsRequest -> stickyFollowBottom = true
                    scrolling -> stickyFollowBottom = atBottom
                    atBottom -> stickyFollowBottom = true
                    loadingNow && !wasLoading ->
                        stickyFollowBottom = wasAtBottom || (scrollAnchor.followReply && scrollAnchor.scrollPending)
                }
                wasAtBottom = atBottom
                wasLoading = loadingNow

                // Keep following even if a newly measured preview pushes the bottom out of view.
                if (!scrolling && loadingNow && stickyFollowBottom && canScrollForward) {
                    state.requestScrollToItem(conversationUpdated.messageNodes.lastIndex + 10)
                }
            }
        }

        // 判断最近是否滚动
        LaunchedEffect(state.isScrollInProgress) {
            if (state.isScrollInProgress) {
                isRecentScroll = true
                delay(1500)
                isRecentScroll = false
            } else {
                delay(1500)
                isRecentScroll = false
            }
        }

        ChatFontProvider(displaySetting = settings.displaySetting) {
            LazyColumn(
                state = state,
                // 顶部留白放进 contentPadding，让消息可以滚动到透明标题栏下面
                contentPadding = PaddingValues(16.dp) + PaddingValues(
                    top = innerPadding.calculateTopPadding(),
                    bottom = 32.dp + innerPadding.calculateBottomPadding(),
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .topFadingEdge(
                        height = innerPadding.calculateTopPadding() + if (isHermes) 14.dp else 24.dp,
                        opaqueCoverHeight = if (isHermes) {
                            (innerPadding.calculateTopPadding() - 2.dp).coerceAtLeast(0.dp)
                        } else {
                            0.dp
                        },
                    )
                    .hazeSource(state = hazeState),
            ) {
            if (showOlderHistoryHeader) {
                item(key = HermesOlderHeaderKey) {
                    Surface(
                        onClick = {
                            if (!hermesHistoryState.isLoadingOlder) {
                                hadOlderHeaderBeforePrepend = true
                                onLoadOlderMessages?.invoke()
                            }
                        },
                        enabled = !hermesHistoryState.isLoadingOlder,
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (hermesHistoryState.isLoadingOlder) {
                                    stringResource(R.string.loading_older_messages)
                                } else {
                                    "加载更早消息"
                                },
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }

            if (showInitialMessageSkeleton) {
                item(key = HermesInitialSkeletonKey) {
                    SkeletonChatMessagesPlaceholder(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 8.dp),
                    )
                }
            }

            itemsIndexed(
                items = conversation.messageNodes,
                key = { index, item -> item.id },
            ) { index, node ->
                val isLastNode = index == lastMessageIndex
                Column(
                    // 常驻 modifier：随状态增删 layout/onSizeChanged 节点会在列表测量途中替换布局节点，
                    // 崩溃点是 "LayoutNode should be attached to an owner"。非最后一条时补高恒为 0。
                    modifier = Modifier.chatAnchorMinHeight(
                        remember(isLastNode) { { if (isLastNode) lastNodeMinHeight.intValue else 0 } },
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ListSelectableItem(
                        key = node.id,
                        modifier = Modifier.chatAnchorMessage(scrollAnchor, node.id),
                        onSelectChange = {
                            if (!selectedItems.contains(node.id)) {
                                selectedItems.add(node.id)
                            } else {
                                selectedItems.remove(node.id)
                            }
                        },
                        selectedKeys = selectedItems,
                        enabled = selectionState.selecting,
                    ) {
                        ChatMessage(
                            node = node,
                            model = node.currentMessage.modelId?.let(modelById::get)
                                ?: node.currentMessage.snapshotModel()
                                ?: fallbackHermesModel,
                            assistant = assistant,
                            loading = loading && !compressing && index == lastMessageIndex,
                            hermesTranscript = isHermes,
                            onRegenerate = {
                                onRegenerate(node.currentMessage)
                            },
                            onEdit = {
                                onEdit(node.currentMessage)
                            },
                            onFork = {
                                onForkMessage(node.currentMessage)
                            },
                            onDelete = {
                                onDelete(node.currentMessage)
                            },
                            onShare = {
                                if (isHermes) {
                                    val shareText = node.currentMessage.toText().trim()
                                    if (shareText.isNotEmpty()) {
                                        val intent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, shareText)
                                        }
                                        context.startActivity(Intent.createChooser(intent, "分享消息"))
                                    }
                                } else {
                                    // 默认选中从第一条到这一条
                                    selectionState.start(
                                        conversation.messageNodes.map { it.id }
                                            .subList(0, conversation.messageNodes.indexOf(node) + 1)
                                    )
                                }
                            },
                            onUpdate = {
                                onUpdateMessage(it)
                            },
                            isFavorite = node.isFavorite,
                            onToggleFavorite = {
                                onToggleFavorite?.invoke(node)
                            },
                            onTranslate = onTranslate,
                            onClearTranslation = onClearTranslation,
                            onToolApproval = onToolApproval,
                            onToolAnswer = onToolAnswer,
                            lastMessage = index == lastMessageIndex,
                        )
                    }
                    // 加载行放在最后一条消息的 item 里，置顶补的空白才会在它下面，而不是把它挤到输入框上面
                    if (loading && index == lastMessageIndex) {
                        ChatLoadingIndicator(
                            processingStatus = processingStatus,
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        )
                    }
                }
            }

            if (!loading && assistant?.allowConversationSystemPrompt == true && onConversationSystemPromptChange != null) {
                item(key = "ConversationSystemPrompt") {
                    ConversationSystemPromptButton(
                        customSystemPrompt = conversation.customSystemPrompt,
                        onSystemPromptChange = onConversationSystemPromptChange,
                    )
                }
            }

            // 还没有消息时没有地方放加载行，单独占一项
            if (loading && conversation.messageNodes.isEmpty() && !showInitialMessageSkeleton) {
                item(LoadingIndicatorKey) {
                    ChatLoadingIndicator(processingStatus = processingStatus)
                }
            }

            // 为了能正确滚动到这
            item(ScrollBottomKey) {
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                )
            }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (showTopRefreshBar) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .align(Alignment.TopCenter),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.72f),
                    trackColor = Color.Transparent,
                )
            }

            // 错误消息卡片
            ErrorCardsDisplay(
                errors = errors,
                onDismissError = onDismissError,
                onClearAllErrors = onClearAllErrors,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(5f)
            )

            // 完成选择
            ChatSelectionToolbar(
                state = selectionState,
                allIds = conversation.messageNodes.map { it.id },
                onConfirm = {
                    selectionState.selecting = false
                    if (conversation.messageNodes.any { it.id in selectedItems }) {
                        showExportSheet = true
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = -(48).dp),
            )

            // 导出对话框
            ChatExportSheet(
                visible = showExportSheet,
                onDismissRequest = {
                    showExportSheet = false
                    selectedItems.clear()
                },
                conversation = conversation,
                selectedMessages = conversation.messageNodes.filter { it.id in selectedItems }
                    .map { it.currentMessage }
            )

            val captureProgress = LocalScrollCaptureInProgress.current

            // 消息快速跳转
            MessageJumper(
                show = isRecentScroll && !state.isScrollInProgress && settings.displaySetting.showMessageJumper && !captureProgress,
                onLeft = settings.displaySetting.messageJumperOnLeft,
                scope = scope,
                state = state
            )

            // 回到底部 FAB（Hermes 长历史/流式输出时便捷回到最新位置）
            AnimatedVisibility(
                visible = isHermes &&
                    !stickyFollowBottom &&
                    state.canScrollForward &&
                    conversation.messageNodes.isNotEmpty() &&
                    !captureProgress,
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 12.dp),
            ) {
                SmallFloatingActionButton(
                    onClick = {
                        stickyFollowBottom = true
                        scope.launch {
                            state.animateScrollToItem(conversation.messageNodes.size + 5)
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Icon(
                        imageVector = HugeIcons.ArrowDown01,
                        contentDescription = "回到底部",
                    )
                }
            }
        }
    }
}

// 压缩时也用这一行，processingStatus 显示的是压缩中
@Composable
private fun ChatLoadingIndicator(processingStatus: String?, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ContainedLoadingIndicator(
            modifier = Modifier.size(28.dp)
        )
        AnimatedVisibility(
            visible = processingStatus != null,
        ) {
            Text(
                text = processingStatus ?: "",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
