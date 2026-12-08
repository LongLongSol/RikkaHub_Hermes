package me.rerere.rikkahub.ui.pages.chat

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalPointerSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.currentWindowDpSize
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.toast.ToastType
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesSessionMetrics
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.LeftToRightListBullet
import me.rerere.hugeicons.stroke.Menu03
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.hugeicons.stroke.Share04
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.ChatScrollMode
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getSelectedASRProvider
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.hermes.HermesSessionHub
import me.rerere.rikkahub.data.hermes.HermesSideQuestion
import me.rerere.rikkahub.data.hermes.HermesTarget
import me.rerere.rikkahub.data.hermes.hermesAttachmentMessage
import me.rerere.rikkahub.data.hermes.importHermesAttachment
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.chatProvidersForAssistant
import me.rerere.rikkahub.data.model.getStoredAssistantOf
import me.rerere.rikkahub.data.model.isHermesAssistant
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.SessionActivity
import me.rerere.rikkahub.ui.components.ai.BackgroundTasksSheet
import me.rerere.rikkahub.ui.components.ai.ChatAttachmentPickerActions
import me.rerere.rikkahub.ui.components.ai.ChatEmptyGreeting
import me.rerere.rikkahub.ui.components.ai.ChatInput
import me.rerere.rikkahub.ui.components.ai.ChatModelTwoTierSheet
import me.rerere.rikkahub.ui.components.ai.ChatStatusPanel
import me.rerere.rikkahub.ui.components.ai.ChatStatusTopBar
import me.rerere.rikkahub.ui.components.ai.ChatTopBarCapsule
import me.rerere.rikkahub.ui.components.ai.extractRunningSubagents
import me.rerere.rikkahub.ui.components.ai.FilesPicker
import me.rerere.rikkahub.ui.components.ai.HermesErrorBanner
import me.rerere.rikkahub.ui.components.ai.HermesModelFavoritesStore
import me.rerere.rikkahub.ui.components.ai.HermesModelPickerSheet
import me.rerere.rikkahub.ui.components.ai.HermesRequestPanel
import me.rerere.rikkahub.ui.components.ai.SearchMode
import me.rerere.rikkahub.ui.components.ai.rememberChatAttachmentPickerActions
import me.rerere.rikkahub.ui.components.ai.rememberModelListState
import me.rerere.rikkahub.ui.components.ui.GlobalLoadingOverlay
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.utils.base64Decode
import me.rerere.rikkahub.utils.navigateToChatPage
import okhttp3.OkHttpClient
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.uuid.Uuid

private const val SideQuestionTabLimitMessage = "最多同时打开 ${MaxSideQuestionTabs} 个侧问标签，请先关闭一个"
private const val STATUS_BAR_ENTER_DURATION_MS = 240
private const val STATUS_BAR_ENTER_STAGGER_MS = 80
private const val STATUS_BAR_EXIT_DURATION_MS = 180

private data class TitleEditTarget(
    val conversationId: Uuid,
    val title: String,
)

@Composable
fun ChatPage(id: Uuid, text: String?, files: List<Uri>, nodeId: Uuid? = null) {
    val hermesHub: HermesSessionHub = koinInject()
    val chatService: ChatService = koinInject()
    val sideQuestionRoute = remember(id, text, files, nodeId) {
        hermesHub.sideQuestionFor(id)?.let { SideQuestionRoute(it, text, files, nodeId) }
    }
    val vm: ChatVM = koinViewModel(
        parameters = {
            parametersOf(sideQuestionRoute?.entry?.parentConversationId ?: id.toString())
        }
    )
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    val setting by vm.settings.collectAsStateWithLifecycle()
    val conversation by vm.conversation.collectAsStateWithLifecycle()
    val loadingJob by vm.conversationJob.collectAsStateWithLifecycle()
    val processingStatus by vm.processingStatus.collectAsStateWithLifecycle()
    val currentChatModel by vm.currentChatModel.collectAsStateWithLifecycle()
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val errors by vm.errors.collectAsStateWithLifecycle()

    // 新会话发出第一条消息前，跟随抽屉当前选中的文件夹（#2133）
    val drawerVm: ChatDrawerVM = koinViewModel(viewModelStoreOwner = LocalContext.current as ComponentActivity)
    DisposableEffect(drawerVm) {
        onDispose { drawerVm.collapseInlineSearch() }
    }
    val selectedFolderId by drawerVm.selectedFolderId.collectAsStateWithLifecycle()
    LaunchedEffect(selectedFolderId) {
        vm.updateDraftFolder(selectedFolderId)
    }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val windowAdaptiveInfo = currentWindowDpSize()
    val isBigScreen =
        windowAdaptiveInfo.width > windowAdaptiveInfo.height && windowAdaptiveInfo.width >= 1100.dp
    val useCenterSearch = isBigScreen || LocalConfiguration.current.smallestScreenWidthDp >= 600

    val searchAnchors = remember { ChatSearchAnchors() }
    val textInputOwner = remember { TextInputOwner() }
    val searchState = drawerVm.inlineSearchState.collectAsStateWithLifecycle()
    val searchExpanded by remember(searchState) { derivedStateOf { searchState.value.expanded } }
    val searchTransition = remember {
        InlineSearchTransitionState(initialExpanded = drawerVm.inlineSearchState.value.expanded)
    }
    val searchTransitionVisible by remember(searchTransition) {
        derivedStateOf { searchTransition.isVisible }
    }
    val searchVisuallyActive = searchExpanded || searchTransitionVisible

    // Handle back press when drawer is open (search collapse takes priority while expanded)
    BackHandler(enabled = drawerState.isOpen && !searchExpanded) {
        scope.launch {
            drawerState.close()
        }
    }

    // Clear input focus so popup transitions cannot reopen the keyboard; refresh Hermes drawer sessions on open.
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            if (useCenterSearch && drawerVm.inlineSearchState.value.expanded) drawerVm.collapseInlineSearch()
            focusManager.clearFocus(force = true)
            softwareKeyboardController?.hide()
            drawerVm.refreshHermes()
        }
    }

    var rightBrowserPresentation by rememberSaveable {
        mutableStateOf(
            if (sideQuestionRoute == null) RightBrowserPresentation.CLOSED else RightBrowserPresentation.PANEL,
        )
    }
    var rightDrawerActive by remember { mutableStateOf(false) }
    var rightBrowserWidthFraction by rememberSaveable { mutableStateOf<Float?>(null) }
    var leftDrawerWidthDp by rememberSaveable { mutableStateOf(LeftDrawerDefaultWidth.value) }
    var leftDrawerVisible by rememberSaveable { mutableStateOf(true) }

    val searchAvailable = rightBrowserPresentation != RightBrowserPresentation.FULLSCREEN &&
        (isBigScreen || rightBrowserPresentation == RightBrowserPresentation.CLOSED)
    var pendingOpenSearchJob by remember { mutableStateOf<Job?>(null) }
    fun openSearch() {
        if (!searchAvailable || (!useCenterSearch && !drawerState.isOpen)) return
        if (drawerVm.inlineSearchState.value.expanded || pendingOpenSearchJob?.isActive == true) return
        focusManager.clearFocus(force = true)
        softwareKeyboardController?.hide()
        if (useCenterSearch && (drawerState.isOpen || drawerState.targetValue == DrawerValue.Open)) {
            pendingOpenSearchJob = scope.launch {
                try {
                    drawerState.close()
                    drawerVm.expandInlineSearch()
                } finally {
                    pendingOpenSearchJob = null
                }
            }
        } else {
            drawerVm.expandInlineSearch()
        }
    }

    LaunchedEffect(drawerState.targetValue, useCenterSearch) {
        if (!useCenterSearch && drawerState.targetValue == DrawerValue.Closed && drawerVm.inlineSearchState.value.expanded) {
            drawerVm.collapseInlineSearch()
        }
    }

    // 进入大屏（永久抽屉）模式时重置抽屉状态为关闭，
    // 避免从横屏旋转回竖屏后，模态抽屉残留为打开状态且无法关闭（#1304）
    LaunchedEffect(isBigScreen) {
        if (isBigScreen && drawerState.isOpen) {
            drawerState.close()
        }
    }

    val startVoiceMode = rememberVoiceModeStarter(vm, setting)

    val inputState = vm.inputState

    // 处理传入的 files 和 text 参数，和草稿的先后由 VM 决定
    LaunchedEffect(files, text) {
        if (sideQuestionRoute == null) vm.applyIncomingContent(files, text?.base64Decode())
    }
    LaunchedEffect(vm, sideQuestionRoute) {
        if (sideQuestionRoute != null && !vm.openRoutedSideQuestion(sideQuestionRoute.entry)) {
            toaster.show(SideQuestionTabLimitMessage, type = ToastType.Warning)
        }
    }

    val chatListState = rememberLazyListState()
    val mainNodeId = nodeId.takeIf { sideQuestionRoute == null }
    LaunchedEffect(mainNodeId, conversation.messageNodes.size) {
        if (!vm.chatListInitialized && conversation.messageNodes.isNotEmpty()) {
            if (mainNodeId != null) {
                val index = conversation.messageNodes.indexOfFirst { it.id == mainNodeId }
                if (index >= 0) {
                    chatListState.scrollToItem(index)
                }
            } else {
                chatListState.requestScrollToItem(conversation.currentMessages.size + 5)
            }
            vm.chatListInitialized = true
        }
    }

    val titleEditState = useEditState<TitleEditTarget> { target ->
        scope.launch {
            chatService.updateTitle(target.conversationId, target.title)
        }
    }
    var exportingConversation by remember { mutableStateOf<Conversation?>(null) }

    fun exportConversation(target: Conversation) {
        scope.launch {
            val loaded = if (target.id == conversation.id) {
                conversation
            } else {
                chatService.getConversation(target.id)
            }
            if (loaded == null || loaded.messageNodes.isEmpty()) {
                toaster.show("该对话暂无可导出的消息", type = ToastType.Warning)
                return@launch
            }
            exportingConversation = loaded
        }
    }

    val searchHost = Modifier
        .fillMaxSize()
        .onGloballyPositioned { searchAnchors.overlayOrigin = it.positionInRoot() }
    val searchOverlayMounted = searchAvailable && (useCenterSearch || drawerState.isOpen)
    LaunchedEffect(searchOverlayMounted) {
        if (!searchOverlayMounted) {
            searchTransition.wings.snapTo(0f)
            searchTransition.icon.snapTo(0f)
        }
    }
    val searchOverlay: @Composable BoxScope.() -> Unit = {
        // Keep the center overlay measured while the modal drawer closes on compact tablets.
        if (searchOverlayMounted) {
            ChatSearchOverlay(
                anchors = searchAnchors,
                searchState = searchState,
                transitionState = searchTransition,
                useCenterSearch = useCenterSearch,
                drawerVm = drawerVm,
                textInputOwner = textInputOwner,
                onOpenResult = { conversationId, nodeId ->
                    if (!useCenterSearch) scope.launch { drawerState.close() }
                    navigateToChatPage(navController, chatId = conversationId, nodeId = nodeId)
                },
            )
        }
    }

    GlobalLoadingOverlay(priority = 0)

    CompositionLocalProvider(LocalTextInputOwner provides textInputOwner) {
    when {
        isBigScreen -> {
            val density = LocalDensity.current
            val leftDrawerWidth = leftDrawerWidthDp.dp.coerceIn(LeftDrawerMinWidth, LeftDrawerMaxWidth)
            val leftResizeLabel = stringResource(R.string.left_drawer_resize_panel)

            Box(modifier = searchHost) {
                PermanentNavigationDrawer(
                    drawerContent = {
                        if (leftDrawerVisible) {
                            ChatDrawerContent(
                                navController = navController,
                                current = conversation,
                                vm = vm,
                                settings = setting,
                                drawerWidth = leftDrawerWidth,
                                permanent = true,
                                onOpenSearch = ::openSearch,
                                onEditTitle = { target ->
                                    titleEditState.open(
                                        TitleEditTarget(
                                            conversationId = target.id,
                                            title = target.title,
                                        )
                                    )
                                },
                                onExport = { target -> exportConversation(target) },
                            )
                        }
                    }
                ) {
                    ChatPageContent(
                        onStartVoiceMode = startVoiceMode,
                        inputState = inputState,
                        loadingJob = loadingJob,
                        processingStatus = processingStatus,
                        setting = setting,
                        conversation = conversation,
                        drawerState = drawerState,
                        navController = navController,
                        vm = vm,
                        chatListState = chatListState,
                        assistant = assistant,
                        currentChatModel = currentChatModel,
                        bigScreen = true,
                        drawerVm = drawerVm,
                        searchAnchors = searchAnchors,
                        searchTransition = searchTransition,
                        textInputOwner = textInputOwner,
                        showCenterSearch = useCenterSearch,
                        searchActive = searchVisuallyActive,
                        onToggleLeftDrawer = { leftDrawerVisible = !leftDrawerVisible },
                        rightBrowserPresentation = rightBrowserPresentation,
                        onRightBrowserPresentationChange = { rightBrowserPresentation = it },
                        onRightDrawerActiveChange = { rightDrawerActive = it },
                        rightBrowserWidthFraction = rightBrowserWidthFraction,
                        onRightBrowserWidthFractionChange = { rightBrowserWidthFraction = it(rightBrowserWidthFraction) },
                        errors = errors,
                        sideQuestionRoute = sideQuestionRoute,
                        onDismissError = { vm.dismissError(it) },
                        onClearAllErrors = { vm.clearAllErrors() },
                    )
                }

                if (leftDrawerVisible) {
                    var draggingLeftDrawer by remember { mutableStateOf(false) }
                    val leftDividerX = (leftDrawerWidth - LeftDrawerDividerOverlapLeft).coerceAtLeast(0.dp)
                    Box(
                        modifier = Modifier
                            .align(AbsoluteAlignment.CenterLeft)
                            .absoluteOffset { IntOffset(x = with(density) { leftDividerX.roundToPx() }, y = 0) }
                            .fillMaxHeight()
                            .width(LeftDrawerDividerTouchWidth)
                            .draggable(
                                orientation = Orientation.Horizontal,
                                state = rememberDraggableState { deltaPx ->
                                    val deltaDp = with(density) { deltaPx.toDp().value }
                                    leftDrawerWidthDp = (leftDrawerWidthDp + deltaDp)
                                        .coerceIn(LeftDrawerMinWidth.value, LeftDrawerMaxWidth.value)
                                },
                                onDragStarted = { draggingLeftDrawer = true },
                                onDragStopped = { draggingLeftDrawer = false },
                            )
                            .semantics {
                                contentDescription = leftResizeLabel
                                val range = LeftDrawerMinWidth.value..LeftDrawerMaxWidth.value
                                progressBarRangeInfo = ProgressBarRangeInfo(leftDrawerWidth.value, range)
                                setProgress { value ->
                                    leftDrawerWidthDp = value.coerceIn(range)
                                    true
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (draggingLeftDrawer) {
                            Box(
                                modifier = Modifier
                                    .size(width = 4.dp, height = 48.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
                            )
                        }
                    }
                }
                searchOverlay()
            }
        }

        else -> {
            Box(modifier = searchHost) {
                ModalNavigationDrawer(
                    drawerState = drawerState,
                    // An open drawer still uses Material's drag and scrim to dismiss.
                    gesturesEnabled = (setting.enableLeftDrawerSwipe || drawerState.isOpen) &&
                        rightBrowserPresentation == RightBrowserPresentation.CLOSED &&
                        !rightDrawerActive,
                    drawerContent = {
                        ChatDrawerContent(
                            navController = navController,
                            current = conversation,
                            vm = vm,
                            settings = setting,
                            avatarAnchor = Modifier.reportRootBounds { searchAnchors.avatar = it },
                            searchActive = !useCenterSearch && searchVisuallyActive,
                            onOpenSearch = ::openSearch,
                            onCloseDrawer = { scope.launch { drawerState.close() } },
                            onEditTitle = { target ->
                                titleEditState.open(
                                    TitleEditTarget(
                                        conversationId = target.id,
                                        title = target.title,
                                    )
                                )
                            },
                            onExport = { target -> exportConversation(target) },
                        )
                    }
                ) {
                    ChatPageContent(
                        onStartVoiceMode = startVoiceMode,
                        inputState = inputState,
                        loadingJob = loadingJob,
                        processingStatus = processingStatus,
                        setting = setting,
                        conversation = conversation,
                        drawerState = drawerState,
                        navController = navController,
                        vm = vm,
                        chatListState = chatListState,
                        assistant = assistant,
                        currentChatModel = currentChatModel,
                        bigScreen = false,
                        drawerVm = drawerVm,
                        searchAnchors = searchAnchors,
                        searchTransition = searchTransition,
                        textInputOwner = textInputOwner,
                        showCenterSearch = useCenterSearch,
                        searchActive = searchVisuallyActive,
                        onToggleLeftDrawer = { scope.launch { drawerState.open() } },
                        rightBrowserPresentation = rightBrowserPresentation,
                        onRightBrowserPresentationChange = { rightBrowserPresentation = it },
                        onRightDrawerActiveChange = { rightDrawerActive = it },
                        rightBrowserWidthFraction = rightBrowserWidthFraction,
                        onRightBrowserWidthFractionChange = { rightBrowserWidthFraction = it(rightBrowserWidthFraction) },
                        errors = errors,
                        sideQuestionRoute = sideQuestionRoute,
                        onDismissError = { vm.dismissError(it) },
                        onClearAllErrors = { vm.clearAllErrors() },
                    )
                }
                searchOverlay()
            }
        }
    }
    }

    titleEditState.EditStateContent { target, onUpdate ->
        AlertDialog(
            onDismissRequest = {
                titleEditState.dismiss()
            },
            title = {
                Text(stringResource(R.string.chat_page_edit_title))
            },
            text = {
                OutlinedTextField(
                    value = target.title,
                    onValueChange = { onUpdate(target.copy(title = it)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        titleEditState.confirm()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        titleEditState.dismiss()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    ChatExportSheet(
        visible = exportingConversation != null,
        onDismissRequest = { exportingConversation = null },
        conversation = exportingConversation ?: conversation,
        selectedMessages = exportingConversation?.messageNodes?.map { it.currentMessage }.orEmpty(),
    )
}

private val ChatTopBarHeight = 64.dp
private val ChatTopBarHorizontalPadding = 8.dp
private val ChatTopBarMinWidth = ChatTopBarButtonSize * 3 + ChatTopBarHorizontalPadding * 2

private class ChatSearchAnchors {
    var overlayOrigin by mutableStateOf<Offset?>(null)
    var avatar by mutableStateOf<Rect?>(null)
    var hamburger by mutableStateOf<Rect?>(null)
    var tray by mutableStateOf<Rect?>(null)
}

private fun Modifier.reportRootBounds(onBounds: (Rect) -> Unit): Modifier = onGloballyPositioned { coordinates ->
    // The modal drawer scrim and sheet may cover an icon without moving its layout bounds.
    val position = coordinates.positionInRoot()
    onBounds(Rect(position.x, position.y, position.x + coordinates.size.width, position.y + coordinates.size.height))
}

@Composable
private fun BoxScope.ChatSearchOverlay(
    anchors: ChatSearchAnchors,
    searchState: State<InlineSearchState>,
    transitionState: InlineSearchTransitionState,
    useCenterSearch: Boolean,
    drawerVm: ChatDrawerVM,
    textInputOwner: TextInputOwner,
    onOpenResult: (Uuid, Uuid?) -> Unit,
) {
    val state by searchState
    val origin = anchors.overlayOrigin ?: return
    val leading = (if (useCenterSearch) anchors.hamburger else anchors.avatar) ?: return
    val tray = anchors.tray ?: return
    val leadingOnLeft = leading.center.x < tray.center.x
    // 平板与手机共用同一套锚点内缘贴合公式，仅左侧锚点来源不同（汉堡 vs 头像）。
    val leftEdge = if (leadingOnLeft) leading.right else tray.right
    val rightEdge = if (leadingOnLeft) tray.left else leading.left
    val left = floor(leftEdge - origin.x).toInt()
    val right = ceil(rightEdge - origin.x).toInt()
    if (right <= left) return

    val density = LocalDensity.current
    val buttonSize = with(density) { ChatTopBarButtonSize.roundToPx() }
    val top = (tray.center.y - origin.y - buttonSize / 2f).roundToInt()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val ownsDrawerSearch = textInputOwner.owns(TextInputTarget.DrawerSearch)
    val imeBottomInsets = rememberImeBottomInsets()
    val showTraySearchButton by remember(transitionState) {
        derivedStateOf { transitionState.iconProgress > 0f }
    }
    val collapseSearch by rememberUpdatedState(
        newValue = { clearFocus: Boolean ->
            if (drawerVm.inlineSearchState.value.expanded) {
                drawerVm.collapseInlineSearch()
                if (clearFocus &&
                    (textInputOwner.owns(TextInputTarget.DrawerSearch) || textInputOwner.active == TextInputTarget.None)
                ) {
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                }
            }
        },
    )

    if (state.expanded) {
        // 展开态拦截搜索条与预览窗之外的点击，优先收起搜索且不穿透触发底层动作。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val up = waitForUpOrCancellation()
                        if (up != null) {
                            up.consume()
                            collapseSearch(true)
                        }
                    }
                },
        )
    }

    Box(
        modifier = Modifier
            .align(AbsoluteAlignment.TopLeft)
            .absoluteOffset { IntOffset(left, top) }
            .width(with(density) { (right - left).toDp() })
            .consumeWindowInsets(if (ownsDrawerSearch) ZeroWindowInsets else imeBottomInsets),
    ) {
        ChatSearchInline(
            state = state,
            onCollapse = { collapseSearch(true) },
            onFocusLost = { collapseSearch(false) },
            onQueryChange = { query ->
                if (drawerVm.inlineSearchState.value.expanded) drawerVm.onInlineSearchQueryChange(query)
            },
            onSelectResult = { item ->
                collapseSearch(true)
                drawerVm.openInlineSearchResult(item, onOpenResult)
            },
            onSearchImmediate = drawerVm::searchInlineImmediately,
            textInputOwner = textInputOwner,
            transitionState = transitionState,
        )
    }

    if (showTraySearchButton) {
        val trayLeft = (tray.left - origin.x).roundToInt()
        val trayTop = (tray.top - origin.y).roundToInt()
        val trayWidthDp = with(density) { tray.width.roundToInt().coerceAtLeast(buttonSize).toDp() }
        val trayHeightDp = with(density) { tray.height.roundToInt().coerceAtLeast(buttonSize).toDp() }
        Surface(
            onClick = { collapseSearch(true) },
            enabled = state.expanded,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            modifier = Modifier
                .align(AbsoluteAlignment.TopLeft)
                .absoluteOffset { IntOffset(trayLeft, trayTop) }
                .size(width = trayWidthDp, height = trayHeightDp)
                .graphicsLayer { alpha = transitionState.iconProgress },
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.Search01,
                    contentDescription = if (state.expanded) stringResource(R.string.chat_page_search_close) else null,
                    modifier = Modifier.size(ChatTopBarIconSize),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

private val LeftDrawerDefaultWidth = 300.dp
private val LeftDrawerMinWidth = 240.dp
private val LeftDrawerMaxWidth = 420.dp
private val LeftDrawerDividerTouchWidth = 20.dp
private val LeftDrawerDividerOverlapLeft = 8.dp

private val RightBrowserDefaultWidth = 300.dp
private val RightBrowserMinWidth = 260.dp
private val RightBrowserDividerWidth = 12.dp
private val RightBrowserDividerOverlapRight = 8.dp
private val RightBrowserDividerTouchWidth = RightBrowserDividerWidth + RightBrowserDividerOverlapRight
private val RightBrowserBackExclusionHeight = 160.dp
// 照抄 Material3 1.5.0-rc01 NavigationDrawer.kt (DrawerState) 的阈值常量
private const val RightDrawerPositionalThreshold = 0.5f
private val RightDrawerVelocityThreshold = 400.dp
private const val RightBrowserMaxWidthFraction = 0.6f
private const val RightBrowserFullscreenThresholdFraction = 0.75f

private fun calculateDrawerFraction(closedAnchor: Float, openAnchor: Float, pos: Float): Float {
    val span = openAnchor - closedAnchor
    if (span == 0f || pos.isNaN()) return 0f
    return ((pos - closedAnchor) / span).coerceIn(0f, 1f)
}

/**
 * 右侧模态抽屉状态：照抄 Material3 1.5.0-rc01 [DrawerState] 的 AnchoredDraggable 运动模型，
 * 方向取反（Open = 0f，Closed = +panelWidthPx）。
 */
@Stable
private class RightDrawerState(
    initialValue: DrawerValue,
    initialMotionSpec: FiniteAnimationSpec<Float>,
    density: Density,
) {
    var openMotionSpec: FiniteAnimationSpec<Float> = initialMotionSpec
    var closeMotionSpec: FiniteAnimationSpec<Float> = initialMotionSpec
    var density: Density by mutableStateOf(density)

    @Suppress("DEPRECATION")
    val anchoredDraggableState = AnchoredDraggableState(
        initialValue = initialValue,
        positionalThreshold = { distance: Float -> distance * RightDrawerPositionalThreshold },
        velocityThreshold = { with(this.density) { RightDrawerVelocityThreshold.toPx() } },
        snapAnimationSpec = initialMotionSpec,
        decayAnimationSpec = AnchoredDraggableDefaults.DecayAnimationSpec,
    )

    val currentValue: DrawerValue
        get() = anchoredDraggableState.settledValue

    val targetValue: DrawerValue
        get() = anchoredDraggableState.targetValue

    val isOpen: Boolean
        get() = currentValue == DrawerValue.Open

    val isClosed: Boolean
        get() = currentValue == DrawerValue.Closed

    val isAnimationRunning: Boolean
        get() = anchoredDraggableState.isAnimationRunning

    val currentOffset: Float
        get() = anchoredDraggableState.offset

    suspend fun open() {
        animateTo(targetValue = DrawerValue.Open, animationSpec = openMotionSpec)
    }

    suspend fun close() {
        animateTo(targetValue = DrawerValue.Closed, animationSpec = closeMotionSpec)
    }

    private suspend fun animateTo(
        targetValue: DrawerValue,
        animationSpec: AnimationSpec<Float>,
        velocity: Float = anchoredDraggableState.lastVelocity,
    ) {
        anchoredDraggableState.anchoredDrag(targetValue = targetValue) { anchors, latestTarget ->
            val targetOffset = anchors.positionOf(latestTarget)
            if (!targetOffset.isNaN()) {
                val prev = if (currentOffset.isNaN()) 0f else currentOffset
                animate(prev, targetOffset, velocity, animationSpec) { value, velocity ->
                    dragTo(value, velocity)
                }
            }
        }
    }
}

private fun Modifier.openRightBrowserOnDrawerSwipe(
    rightDrawerState: RightDrawerState,
    scope: CoroutineScope,
    sharesOpeningDirectionWithLeftDrawer: Boolean,
): Modifier = pointerInput(rightDrawerState, sharesOpeningDirectionWithLeftDrawer) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // In RTL, Material's start drawer also opens leftward. Give each drawer half the surface.
        if (sharesOpeningDirectionWithLeftDrawer && down.position.x < size.width / 2f) {
            return@awaitEachGesture
        }

        // Main pass gives code blocks, pagers and the chat list first refusal, and lets rightward
        // drags pass through unconsumed to the outer left ModalNavigationDrawer.
        var rejected = false
        var initialOverSlop = 0f
        val start = awaitHorizontalPointerSlopOrCancellation(down.id, down.type) { change, overSlop ->
            val delta = change.position - down.position
            rejected = rejected || change.id != down.id || currentEvent.changes.size != 1 ||
                -delta.x <= abs(delta.y)
            if (!rejected) {
                initialOverSlop = overSlop
                change.consume()
            }
        } ?: return@awaitEachGesture

        val state = rightDrawerState.anchoredDraggableState
        val deltaChannel = Channel<Float>(Channel.UNLIMITED)
        val dragJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            state.anchoredDrag(MutatePriority.UserInput) { anchors ->
                val minPos = anchors.minPosition()
                val maxPos = anchors.maxPosition()
                if (minPos.isNaN() || maxPos.isNaN()) return@anchoredDrag
                for (delta in deltaChannel) {
                    val current = if (state.offset.isNaN()) maxPos else state.offset
                    dragTo((current + delta).coerceIn(minPos, maxPos))
                }
            }
        }

        val tracker = VelocityTracker()
        tracker.addPointerInputChange(down)
        tracker.addPointerInputChange(start)
        deltaChannel.trySend(initialOverSlop)

        var completed = false
        var cancelled = false
        try {
            while (true) {
                val change = awaitPointerEvent().changes.singleOrNull() ?: break
                if (change.id != down.id || change.isConsumed) break
                tracker.addPointerInputChange(change)
                if (change.changedToUpIgnoreConsumed()) {
                    completed = true
                    break
                }
                val dx = change.positionChange().x
                if (dx != 0f) {
                    deltaChannel.trySend(dx)
                    change.consume()
                }
            }
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            deltaChannel.close()
            if (!cancelled) {
                val velocityX = if (completed) tracker.calculateVelocity().x else 0f
                scope.launch {
                    dragJob.join()
                    @Suppress("DEPRECATION")
                    state.settle(velocityX)
                }
            }
        }
    }
}

private fun Modifier.openRightBrowserOnDrawerSwipe(
    panelWidth: Dp,
    sharesOpeningDirectionWithLeftDrawer: Boolean,
    onOpen: () -> Unit,
): Modifier = pointerInput(panelWidth, sharesOpeningDirectionWithLeftDrawer) {
    val panelWidthPx = panelWidth.toPx()
    val distanceThreshold = panelWidthPx * RightDrawerPositionalThreshold
    val velocityThreshold = RightDrawerVelocityThreshold.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // In RTL, Material's start drawer also opens leftward. Give each drawer half the surface.
        if (sharesOpeningDirectionWithLeftDrawer && down.position.x < size.width / 2f) {
            return@awaitEachGesture
        }

        // Main pass gives code blocks, pagers and the chat list first refusal.
        var rejected = false
        var distance = 0f
        val start = awaitHorizontalPointerSlopOrCancellation(down.id, down.type) { change, overSlop ->
            val delta = change.position - down.position
            rejected = rejected || change.id != down.id || currentEvent.changes.size != 1 ||
                -delta.x <= abs(delta.y)
            if (!rejected) {
                distance = (-overSlop).coerceIn(0f, panelWidthPx)
                change.consume()
            }
        } ?: return@awaitEachGesture

        val tracker = VelocityTracker()
        tracker.addPointerInputChange(down)
        tracker.addPointerInputChange(start)
        while (true) {
            val change = awaitPointerEvent().changes.singleOrNull() ?: return@awaitEachGesture
            if (change.id != down.id || change.isConsumed) return@awaitEachGesture
            tracker.addPointerInputChange(change)
            if (change.changedToUpIgnoreConsumed()) break
            distance = (distance - change.positionChange().x).coerceIn(0f, panelWidthPx)
            change.consume()
        }

        val velocity = -tracker.calculateVelocity().x
        val shouldOpen = when {
            abs(velocity) >= velocityThreshold -> velocity > 0f
            else -> distance >= distanceThreshold
        }
        if (shouldOpen) onOpen()
    }
}

@Composable
private fun ChatPageContent(
    onStartVoiceMode: () -> Unit,
    inputState: ChatInputState,
    loadingJob: Job?,
    processingStatus: String? = null,
    setting: Settings,
    bigScreen: Boolean,
    drawerVm: ChatDrawerVM,
    searchAnchors: ChatSearchAnchors,
    searchTransition: InlineSearchTransitionState,
    textInputOwner: TextInputOwner,
    showCenterSearch: Boolean,
    searchActive: Boolean,
    onToggleLeftDrawer: () -> Unit,
    rightBrowserPresentation: RightBrowserPresentation,
    onRightBrowserPresentationChange: (RightBrowserPresentation) -> Unit,
    onRightDrawerActiveChange: (Boolean) -> Unit = {},
    rightBrowserWidthFraction: Float?,
    onRightBrowserWidthFractionChange: ((Float?) -> Float) -> Unit,
    conversation: Conversation,
    drawerState: DrawerState,
    navController: Navigator,
    vm: ChatVM,
    chatListState: LazyListState,
    assistant: Assistant,
    currentChatModel: Model?,
    errors: List<ChatError>,
    sideQuestionRoute: SideQuestionRoute?,
    onDismissError: (Uuid) -> Unit,
    onClearAllErrors: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val filesManager: FilesManager = koinInject()
    val hermesHub: HermesSessionHub = koinInject()
    val sessionActivity by vm.sessionActivity.collectAsStateWithLifecycle()
    val hermesTarget by vm.hermesTarget.collectAsStateWithLifecycle()
    val hermesSessionMetrics by vm.hermesSessionMetrics.collectAsStateWithLifecycle()
    val hermesTodoState by vm.hermesTodoState.collectAsStateWithLifecycle()
    val hermesHistoryState by vm.hermesHistoryState.collectAsStateWithLifecycle()
    val hermesSideQuestions by vm.hermesSideQuestions.collectAsStateWithLifecycle()
    val isSideQuestion by vm.isSideQuestion.collectAsStateWithLifecycle()
    val mainErrors = remember(errors, hermesSideQuestions) {
        val childIds = hermesSideQuestions.mapTo(HashSet()) { it.conversationId }
        errors.filterNot { it.conversationId?.toString()?.let(childIds::contains) == true }
    }

    val hermesError by vm.hermesError.collectAsStateWithLifecycle()
    val runningSubagents = remember(conversation.messageNodes) {
        extractRunningSubagents(conversation)
    }
    val currentProvider = hermesTarget?.provider ?: currentChatModel?.findProvider(setting.providers)
    val isHermes = currentProvider is ProviderSetting.Hermes
    val hermesPaletteExpected = isHermes || setting.isHermesAssistant(setting.getStoredAssistantOf(conversation))
    val hasMessages = conversation.messageNodes.isNotEmpty()
    val hermesBoundOnEntry = remember(conversation.id) { hermesHub.isHermesBound(conversation.id) }
    val isNewUnboundConversation = conversation.newConversation && !hermesBoundOnEntry
    val showEmptyGreeting = isNewUnboundConversation && !hasMessages && !hermesHistoryState.initialLoading
    var expandedStatusPanel by remember(vm, isHermes) { mutableStateOf<ChatStatusPanel?>(null) }
    LaunchedEffect(hasMessages) {
        if (!hasMessages) expandedStatusPanel = null
    }
    val hermesProcesses = key(vm, isHermes) {
        if (isHermes) {
            val processes by vm.hermesChatProcesses.collectAsStateWithLifecycle()
            processes
        } else {
            null
        }
    }
    val backgroundTasks = key(vm, isHermes) {
        if (hermesProcesses != null) {
            hermesProcesses.backgroundTasks
        } else {
            val tasks by vm.localBackgroundTasks.collectAsStateWithLifecycle()
            tasks
        }
    }
    val allowAudioVideoAttachments = currentProvider is ProviderSetting.Google

    val rightBrowserOpen = rightBrowserPresentation != RightBrowserPresentation.CLOSED
    val rightBrowserFullscreen = rightBrowserPresentation == RightBrowserPresentation.FULLSCREEN
    val rightBrowserInPanel = rightBrowserPresentation == RightBrowserPresentation.PANEL
    fun closeRightBrowser() = onRightBrowserPresentationChange(RightBrowserPresentation.CLOSED)

    val rightBrowserState = vm.rightBrowserState
    fun openSideQuestion(entry: HermesSideQuestion, newlyCreated: Boolean = false) {
        val next = vm.rightBrowserState.openSideQuestion(entry)
        if (next != null) {
            vm.updateRightBrowserState { next }
        } else {
            val message = if (newlyCreated) {
                "侧问已创建，可从侧问列表打开。$SideQuestionTabLimitMessage"
            } else {
                SideQuestionTabLimitMessage
            }
            toaster.show(message, type = ToastType.Warning)
        }
    }

    LaunchedEffect(vm.openedSideQuestion) {
        val entry = vm.openedSideQuestion ?: return@LaunchedEffect
        openSideQuestion(entry, newlyCreated = true)
        vm.consumeOpenedSideQuestion()
    }
    val currentRightBrowserOpen by rememberUpdatedState(rightBrowserOpen)
    val changeRightBrowserPresentation by rememberUpdatedState(onRightBrowserPresentationChange)
    val layoutDirection = LocalLayoutDirection.current
    val focusManager = LocalFocusManager.current
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val motionScheme = MaterialTheme.motionScheme
    val rightDrawerOpenMotion = remember(motionScheme) { motionScheme.defaultSpatialSpec<Float>() }
    val rightDrawerCloseMotion = remember(motionScheme) { motionScheme.fastEffectsSpec<Float>() }
    val rightDrawerState = remember {
        RightDrawerState(
            initialValue = if (!bigScreen && rightBrowserOpen) DrawerValue.Open else DrawerValue.Closed,
            initialMotionSpec = rightDrawerOpenMotion,
            density = density,
        )
    }
    SideEffect {
        rightDrawerState.density = density
        rightDrawerState.openMotionSpec = rightDrawerOpenMotion
        rightDrawerState.closeMotionSpec = rightDrawerCloseMotion
    }
    var attachmentDrawerOpen by remember(conversation.id) { mutableStateOf(false) }
    LaunchedEffect(rightBrowserOpen, rightDrawerState.targetValue) {
        if (rightBrowserOpen || (!bigScreen && rightDrawerState.targetValue == DrawerValue.Open)) {
            attachmentDrawerOpen = false
            focusManager.clearFocus(force = true)
            softwareKeyboardController?.hide()
        }
    }
    val imeOnlyBottomInsets = rememberImeOnlyBottomInsets()
    val imeBottomInsets = rememberImeBottomInsets()
    val mainComposerFocusToken = remember { Any() }
    val ownsMainComposer = textInputOwner.owns(TextInputTarget.MainComposer)
    val selectionState = rememberChatSelectionState()
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val hazeState = rememberHazeState()
    var showBackgroundTasksSheet by remember(vm, isHermes) { mutableStateOf(false) }
    var attachmentError by remember { mutableStateOf<String?>(null) }
    var importingAttachments by remember { mutableStateOf(false) }
    var dictationStatus by remember { mutableStateOf<String?>(null) }
    val attachmentPickerActions = rememberChatAttachmentPickerActions(
        inputState = inputState,
        setting = setting,
        onAttachmentAdded = {
            attachmentError = null
            attachmentDrawerOpen = false
        },
        importAttachment = if (isHermes) {
            { uri, image -> importHermesAttachment(context, filesManager, uri, image) }
        } else {
            null
        },
        onAttachmentError = { err -> attachmentError = err.hermesAttachmentMessage() },
        onImporting = { importingAttachments = it },
    )

    // 列表滚到标题栏下面时才显示胶囊背景，空页面或在顶部时按钮直接浮在背景上
    val chatScrollAnchor = remember(setting.displaySetting.chatScrollMode) {
        ChatScrollAnchorState(followReply = setting.displaySetting.chatScrollMode == ChatScrollMode.FOLLOW_REPLY)
    }
    val listScrolledUnderTopBar by remember(chatListState) {
        derivedStateOf { chatListState.canScrollBackward }
    }

    TTSAutoPlay(vm = vm, setting = setting, conversation = conversation)

    BackHandler(
        (!bigScreen && (rightBrowserOpen || rightDrawerState.targetValue == DrawerValue.Open)) ||
            (bigScreen && rightBrowserFullscreen),
    ) {
        if (!bigScreen && !rightBrowserOpen) {
            scope.launch { rightDrawerState.close() }
        } else {
            onRightBrowserPresentationChange(
                if (rightBrowserFullscreen) RightBrowserPresentation.PANEL else RightBrowserPresentation.CLOSED,
            )
        }
    }

    LaunchedEffect(bigScreen, rightBrowserOpen) {
        if (bigScreen) return@LaunchedEffect
        if (rightBrowserOpen) {
            if (!rightDrawerState.isOpen) {
                try {
                    rightDrawerState.open()
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                }
            }
        } else {
            if (!rightDrawerState.isClosed) {
                try {
                    rightDrawerState.close()
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                }
            }
        }
    }
    LaunchedEffect(bigScreen, rightDrawerState) {
        if (bigScreen) return@LaunchedEffect
        snapshotFlow { rightDrawerState.currentValue }
            .distinctUntilChanged()
            .drop(1)
            .collect { settled ->
                when (settled) {
                    DrawerValue.Open -> if (!currentRightBrowserOpen) {
                        changeRightBrowserPresentation(RightBrowserPresentation.PANEL)
                    }
                    DrawerValue.Closed -> if (currentRightBrowserOpen) {
                        changeRightBrowserPresentation(RightBrowserPresentation.CLOSED)
                    }
                }
            }
    }

    val canSwipeOpenRightBrowser = setting.enableRightBrowserSwipe && !rightBrowserOpen &&
        drawerState.isClosed && drawerState.targetValue == DrawerValue.Closed
    val systemGestureInset = WindowInsets.systemGestures.getRight(density, layoutDirection)
    val swipeModifier = if (canSwipeOpenRightBrowser && systemGestureInset > 0) {
        val exclusionHeight = with(density) { RightBrowserBackExclusionHeight.toPx() }
        // Android limits edge exclusions. Keep Back available above and below the middle strip.
        Modifier.systemGestureExclusion { coordinates ->
            val width = coordinates.size.width.toFloat()
            val height = coordinates.size.height.toFloat()
            val top = ((height - exclusionHeight) / 2).coerceAtLeast(0f)
            Rect((width - systemGestureInset).coerceAtLeast(0f), top, width, height - top)
        }
    } else {
        Modifier
    }
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize().then(swipeModifier),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds(),
        ) {
            val splitWidth = (maxWidth - RightBrowserDividerWidth).coerceAtLeast(0.dp)
            val maxPanelWidth = (maxWidth * RightBrowserMaxWidthFraction).coerceAtMost(splitWidth)
            val minPanelWidth = RightBrowserMinWidth.coerceAtMost(maxPanelWidth)
            val fullscreenThresholdWidth = maxWidth * RightBrowserFullscreenThresholdFraction
            fun splitPanelWidth(fraction: Float?) =
                (fraction?.let { splitWidth * it } ?: RightBrowserDefaultWidth)
                    .coerceIn(minPanelWidth, maxPanelWidth)

            val dockedPanelWidth = if (bigScreen) {
                splitPanelWidth(rightBrowserWidthFraction)
            } else {
                RightBrowserDefaultWidth.coerceAtMost(maxWidth)
            }
            val showSplit = bigScreen && rightBrowserInPanel && splitWidth > 0.dp
            var draggingRightWidth by remember { mutableStateOf<Dp?>(null) }
            LaunchedEffect(showSplit) {
                if (!showSplit) draggingRightWidth = null
            }
            val maxDraggedPanelWidth = (splitWidth - ChatTopBarMinWidth).coerceAtLeast(maxPanelWidth)
            val effectivePanelWidth = if (showSplit) {
                draggingRightWidth?.coerceIn(minPanelWidth, maxDraggedPanelWidth) ?: dockedPanelWidth
            } else {
                dockedPanelWidth
            }
            val reachedFullscreenThreshold =
                draggingRightWidth != null && (draggingRightWidth ?: 0.dp) >= fullscreenThresholdWidth
            val centerRightInset = if (showSplit) {
                (effectivePanelWidth + RightBrowserDividerWidth).coerceAtMost(maxWidth)
            } else {
                0.dp
            }
            val centerObscured = rightBrowserOpen && (!bigScreen || rightBrowserFullscreen)
            LaunchedEffect(centerObscured) {
                if (centerObscured && drawerVm.inlineSearchState.value.expanded) {
                    drawerVm.collapseInlineSearch()
                }
            }
            var closingFromFullscreen by remember { mutableStateOf(false) }
            LaunchedEffect(rightBrowserPresentation) {
                if (rightBrowserPresentation == RightBrowserPresentation.FULLSCREEN) {
                    closingFromFullscreen = true
                } else if (rightBrowserPresentation == RightBrowserPresentation.PANEL) {
                    closingFromFullscreen = false
                }
            }
            val modalFullWidth = rightBrowserFullscreen ||
                (!bigScreen && !rightBrowserOpen && closingFromFullscreen)
            val modalSheetWidth = if (modalFullWidth) maxWidth else effectivePanelWidth
            val closedAnchorPx = with(density) { modalSheetWidth.toPx() }
            val latestClosedAnchorPx by rememberUpdatedState(closedAnchorPx)
            SideEffect {
                if (!bigScreen && closedAnchorPx > 0f) {
                    val currentClosedAnchor =
                        rightDrawerState.anchoredDraggableState.anchors.positionOf(DrawerValue.Closed)
                    if (currentClosedAnchor != closedAnchorPx) {
                        val target = if (rightBrowserOpen) DrawerValue.Open else DrawerValue.Closed
                        rightDrawerState.anchoredDraggableState.updateAnchors(
                            newAnchors = DraggableAnchors {
                                DrawerValue.Open at 0f
                                DrawerValue.Closed at closedAnchorPx
                            },
                            newTarget = target,
                        )
                    }
                }
            }
            val rightDrawerVisiblyEngaged by remember(rightDrawerState) {
                derivedStateOf {
                    val offset = rightDrawerState.currentOffset
                    val anchorPx = latestClosedAnchorPx
                    val fraction = if (offset.isNaN() || anchorPx <= 0f) {
                        0f
                    } else {
                        calculateDrawerFraction(anchorPx, 0f, offset)
                    }
                    fraction > 0f ||
                        rightDrawerState.targetValue == DrawerValue.Open ||
                        rightDrawerState.isAnimationRunning
                }
            }
            val showModalRightDrawer = !bigScreen && (rightBrowserOpen || rightDrawerVisiblyEngaged)
            LaunchedEffect(showModalRightDrawer, rightBrowserPresentation) {
                onRightDrawerActiveChange(showModalRightDrawer)
                if (!showModalRightDrawer && rightBrowserPresentation == RightBrowserPresentation.CLOSED) {
                    closingFromFullscreen = false
                }
            }
            LaunchedEffect(bigScreen, rightDrawerState) {
                if (bigScreen) return@LaunchedEffect
                snapshotFlow { rightDrawerVisiblyEngaged }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { engaged ->
                        if (!engaged && currentRightBrowserOpen && rightDrawerState.isClosed) {
                            changeRightBrowserPresentation(RightBrowserPresentation.CLOSED)
                        }
                    }
            }
            val openRightBrowserSwipe = if (canSwipeOpenRightBrowser && dockedPanelWidth > 0.dp) {
                if (bigScreen) {
                    Modifier.openRightBrowserOnDrawerSwipe(
                        panelWidth = dockedPanelWidth,
                        sharesOpeningDirectionWithLeftDrawer = false,
                    ) {
                        changeRightBrowserPresentation(RightBrowserPresentation.PANEL)
                    }
                } else {
                    Modifier.openRightBrowserOnDrawerSwipe(
                        rightDrawerState = rightDrawerState,
                        scope = scope,
                        sharesOpeningDirectionWithLeftDrawer =
                            setting.enableLeftDrawerSwipe && layoutDirection == LayoutDirection.Rtl,
                    )
                }
            } else {
                Modifier
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .absolutePadding(right = centerRightInset)
                    .clipToBounds()
                    .consumeWindowInsets(if (ownsMainComposer) ZeroWindowInsets else imeOnlyBottomInsets)
                    .then(openRightBrowserSwipe)
                    .then(if (centerObscured) Modifier.clearAndSetSemantics {} else Modifier),
            ) {
                AssistantBackground(setting = setting, modifier = Modifier.hazeSource(hazeState))
                Scaffold(
            topBar = {
                Column {
                    TopBar(
                        settings = setting,
                        assistant = assistant,
                        chatModel = currentChatModel,
                        hermesTarget = hermesTarget,
                        hermesSessionMetrics = hermesSessionMetrics,
                        conversation = conversation,
                        centerSearchActive = showCenterSearch && searchActive,
                        traySearchActive = searchActive,
                        searchIconProgress = { searchTransition.iconProgress },
                        searchAnchors = searchAnchors,
                        onToggleLeftDrawer = onToggleLeftDrawer,
                        hazeState = hazeState,
                        showCapsuleBackground = listScrolledUnderTopBar,
                        onShowOverview = {
                            selectionState.selecting = false
                            onRightBrowserPresentationChange(RightBrowserPresentation.PANEL)
                        },
                        onToggleRightBrowser = {
                            if (rightBrowserOpen) {
                                if (!bigScreen) closeRightBrowser()
                            } else {
                                selectionState.selecting = false
                                onRightBrowserPresentationChange(RightBrowserPresentation.PANEL)
                            }
                        },
                        onExport = {
                            // 跟消息上的分享一样进入多选，默认全选，用户可以再挑
                            if (!bigScreen) closeRightBrowser()
                            selectionState.start(conversation.messageNodes.map { it.id })
                        },
                        onDelete = {
                            showDeleteConfirm = true
                        },
                        onUpdateChatModel = vm::setChatModel,
                        onUpdateReasoningLevel = { level ->
                            vm.updateAssistant(assistant.copy(reasoningLevel = level))
                        },
                    )
                    if (isHermes) {
                        key(conversation.id) {
                            AnimatedVisibility(
                                visible = hasMessages,
                                enter = if (isNewUnboundConversation) {
                                    fadeIn(
                                        animationSpec = tween(
                                            durationMillis = STATUS_BAR_ENTER_DURATION_MS,
                                            delayMillis = STATUS_BAR_ENTER_STAGGER_MS,
                                            easing = FastOutSlowInEasing,
                                        ),
                                    ) + expandVertically(
                                        animationSpec = tween(
                                            durationMillis = STATUS_BAR_ENTER_DURATION_MS,
                                            delayMillis = STATUS_BAR_ENTER_STAGGER_MS,
                                            easing = FastOutSlowInEasing,
                                        ),
                                        expandFrom = Alignment.Top,
                                    ) + slideInVertically(
                                        animationSpec = tween(
                                            durationMillis = STATUS_BAR_ENTER_DURATION_MS,
                                            delayMillis = STATUS_BAR_ENTER_STAGGER_MS,
                                            easing = FastOutSlowInEasing,
                                        ),
                                        initialOffsetY = { -it / 3 },
                                    )
                                } else {
                                    EnterTransition.None
                                },
                                exit = fadeOut(
                                    animationSpec = tween(
                                        durationMillis = STATUS_BAR_EXIT_DURATION_MS,
                                        easing = FastOutLinearInEasing,
                                    ),
                                ) + shrinkVertically(
                                    animationSpec = tween(
                                        durationMillis = STATUS_BAR_EXIT_DURATION_MS,
                                        easing = FastOutLinearInEasing,
                                    ),
                                    shrinkTowards = Alignment.Top,
                                ),
                                label = "ChatStatusTopBar",
                            ) {
                                ChatStatusTopBar(
                                    metrics = hermesSessionMetrics,
                                    todoState = hermesTodoState,
                                    backgroundTasks = backgroundTasks,
                                    runningSubagents = runningSubagents,
                                    externalAgents = hermesProcesses?.externalAgents.orEmpty(),
                                    expandedPanel = expandedStatusPanel,
                                    onExpandedPanelChange = { expandedStatusPanel = it },
                                    onStopBackgroundTask = vm::stopBackgroundTask,
                                    onOpenBackgroundTasksSheet = { showBackgroundTasksSheet = true },
                                )
                            }
                        }
                    }
                }
            },
            bottomBar = {
                val messageQueue by vm.messageQueue.collectAsStateWithLifecycle()
                val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
                val canStartVoiceMode = setting.getSelectedASRProvider()?.supportsServerVadVoiceMode == true
                ChatInput(
                    hermesViewModel = vm,
                    imeEnabled = ownsMainComposer,
                    onInputFocusChanged = { focused ->
                        textInputOwner.onFocusChanged(
                            target = TextInputTarget.MainComposer,
                            focused = focused,
                            token = mainComposerFocusToken,
                        )
                    },
                    attachmentDrawerOpen = attachmentDrawerOpen,
                    onAttachmentDrawerOpenChange = { attachmentDrawerOpen = it },
                    allowKeyboardRestore = !rightBrowserOpen,
                    attachmentDrawer = { dismiss ->
                        ChatFilesDrawer(
                            inputState = inputState,
                            conversation = conversation,
                            assistant = assistant,
                            chatModel = currentChatModel,
                            vm = vm,
                            attachmentPickerActions = attachmentPickerActions,
                            onStartVoiceMode = onStartVoiceMode.takeIf {
                                canStartVoiceMode && voiceState.phase == VoicePhase.Off
                            },
                            onDismiss = dismiss,
                        )
                    },
                    aboveInput = {
                        if (isHermes) {
                            val hermesProvider = currentProvider
                            dictationStatus?.let { status ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = status,
                                            style = MaterialTheme.typography.labelMedium,
                                            modifier = Modifier.weight(1f),
                                        )
                                        IconButton(
                                            onClick = { dictationStatus = null },
                                            modifier = Modifier.size(24.dp),
                                        ) {
                                            Icon(
                                                imageVector = HugeIcons.Cancel01,
                                                contentDescription = "关闭语音提示",
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            val bannerError = attachmentError ?: hermesError?.message
                            if (!bannerError.isNullOrBlank()) {
                                HermesErrorBanner(
                                    rawMessage = bannerError,
                                    onRetry = if (attachmentError == null) vm::retryHermesConnect else null,
                                    onOpenSettings = {
                                        navController.navigate(
                                            Screen.SettingProviderDetail(hermesProvider.id.toString()),
                                        )
                                    },
                                    onDismiss = {
                                        if (attachmentError != null) {
                                            attachmentError = null
                                        } else {
                                            vm.clearHermesError()
                                        }
                                    },
                                )
                            }
                            HermesRequestPanel(hermesProvider, conversation.id.toString())
                        }
                    },
                    hermesDictationEnabled = isHermes,
                    hermesPaletteExpected = hermesPaletteExpected,
                    sendBlocked = importingAttachments,
                    onHermesDictationStatus = { dictationStatus = it },
                    onStartVoiceMode = onStartVoiceMode,
                    voiceState = voiceState,
                    onStopVoiceMode = vm.voiceSession::stop,
                    state = inputState,
                    messageQueue = messageQueue,
                    onRemoveQueuedMessage = vm::removeQueuedMessage,
                    onBeginEditQueuedMessage = vm::beginEditQueuedMessage,
                    onFinishEditQueuedMessage = vm::finishEditQueuedMessage,
                    onResumeMessageQueue = vm::resumeMessageQueue,
                    loading = loadingJob != null,
                    settings = setting,
                    hazeState = hazeState,
                    onCancelClick = {
                        vm.stopGeneration()
                    },
                    onSendClick = {
                        if (currentChatModel == null) {
                            toaster.show("请先选择模型", type = ToastType.Error)
                            return@ChatInput
                        }
                        if (inputState.isEditing()) {
                            vm.handleMessageEdit(
                                parts = inputState.getContents(),
                                messageId = inputState.editingMessage!!,
                            )
                        } else {
                            chatScrollAnchor.anchorNextUserMessage(conversation.messageNodes)
                            vm.handleMessageSend(inputState.getContents())
                        }
                        inputState.clearInput()
                    },
                    onLongSendClick = {
                        if (inputState.isEditing()) {
                            vm.handleMessageEdit(
                                parts = inputState.getContents(),
                                messageId = inputState.editingMessage!!,
                            )
                        } else {
                            chatScrollAnchor.anchorNextUserMessage(conversation.messageNodes)
                            vm.handleMessageSend(content = inputState.getContents(), answer = false)
                        }
                        inputState.clearInput()
                    },
                )
            },
            containerColor = Color.Transparent,
        ) { innerPadding ->
            val dismissDrawerOnTap = if (attachmentDrawerOpen) {
                Modifier.pointerInput(Unit) {
                    detectTapGestures { attachmentDrawerOpen = false }
                }
            } else {
                Modifier
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .consumeWindowInsets(if (ownsMainComposer) ZeroWindowInsets else imeBottomInsets)
                    .then(dismissDrawerOnTap),
            ) {
                ChatList(
                innerPadding = innerPadding,
                conversation = conversation,
                state = chatListState,
                selectionState = selectionState,
                scrollAnchor = chatScrollAnchor,
                loading = loadingJob != null,
                compressing = sessionActivity == SessionActivity.Compressing,
                processingStatus = processingStatus,
                settings = setting,
                hazeState = hazeState,
                errors = mainErrors,
                onDismissError = onDismissError,
                onClearAllErrors = {
                    if (mainErrors.size == errors.size) {
                        onClearAllErrors()
                    } else {
                        mainErrors.forEach { onDismissError(it.id) }
                    }
                },
                onRegenerate = {
                    if (!vm.needsHermesDeepTruncateConfirm(it)) {
                        chatScrollAnchor.anchorTurnOf(conversation.messageNodes, it.id)
                    }
                    vm.requestRegenerateAtMessage(it)
                },
                onEdit = {
                    inputState.editingMessage = it.id
                    inputState.setContents(it.parts)
                },
                onForkMessage = {
                    scope.launch {
                        vm.forkMessageResult(message = it)
                            .onSuccess { fork ->
                                toaster.show(context.getString(R.string.hermes_branch_created), type = ToastType.Success)
                                navigateToChatPage(navController, chatId = fork.id)
                            }
                            .onFailure { error ->
                                val detail = error.message?.takeIf { msg -> msg.isNotBlank() }
                                toaster.show(
                                    detail ?: context.getString(R.string.hermes_branch_failed),
                                    type = ToastType.Error,
                                )
                            }
                    }
                },
                onDelete = {
                    if (loadingJob != null) {
                        vm.showDeleteBlockedWhileGeneratingError()
                    } else {
                        vm.deleteMessage(it)
                    }
                },
                onUpdateMessage = { newNode ->
                    vm.selectMessageNode(newNode.id, newNode.selectIndex)
                },
                onTranslate = { message, locale ->
                    vm.translateMessage(message, locale)
                },
                onClearTranslation = { message ->
                    vm.clearTranslationField(message.id)
                },
                onToolApproval = { toolCallId, approved, reason ->
                    vm.handleToolApproval(toolCallId, approved, reason)
                },
                onToolAnswer = { toolCallId, answer ->
                    vm.handleToolAnswer(toolCallId, answer)
                },
                onToggleFavorite = { node ->
                    vm.toggleMessageFavorite(node)
                },
                onConversationSystemPromptChange = { newPrompt ->
                    vm.updateConversationSystemPrompt(newPrompt)
                },
                isHermes = isHermes,
                hermesHistoryState = hermesHistoryState,
                chatListInitialized = vm.chatListInitialized,
                onLoadOlderMessages = vm::loadOlderHermesMessages,
                imeEnabled = ownsMainComposer,
            )
                ChatEmptyGreeting(
                    visible = showEmptyGreeting,
                    conversationId = conversation.id,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                )
            }
        }
            }

            val renderRightBrowser: @Composable (Modifier) -> Unit = { sheetModifier ->
                RightBrowserScreen(
                    conversation = conversation,
                    isHermes = isHermes,
                    isSideQuestion = isSideQuestion,
                    sideQuestions = hermesSideQuestions,
                    sideQuestionBusy = vm.sideQuestionBusy,
                    sideQuestionError = vm.sideQuestionError,
                    onCreateSideQuestion = {
                        if (vm.rightBrowserState.canOpenSideQuestionTab) {
                            vm.createHermesSideQuestion()
                        } else {
                            toaster.show(SideQuestionTabLimitMessage, type = ToastType.Warning)
                        }
                    },
                    onPromoteSideQuestion = vm::promoteHermesSideQuestion,
                    onOpenSideQuestion = { openSideQuestion(it) },
                    onRenameSideQuestion = vm::renameHermesSideQuestion,
                    onDismissSideQuestionError = vm::dismissSideQuestionError,
                    state = rightBrowserState,
                    sideQuestionContent = { tabId, entry ->
                        RightBrowserSideQuestion(
                            entry = entry,
                            tabScope = vm.sideQuestionTabScope(tabId),
                            route = sideQuestionRoute?.takeIf { vm.routedSideQuestionTabId == tabId },
                            textInputOwner = textInputOwner,
                        )
                    },
                    onStateChange = vm::updateRightBrowserState,
                    fullscreen = rightBrowserFullscreen,
                    onToggleFullscreen = {
                        onRightBrowserPresentationChange(
                            if (rightBrowserFullscreen) RightBrowserPresentation.PANEL else RightBrowserPresentation.FULLSCREEN,
                        )
                    },
                    onExitRightScreen = {
                        if (bigScreen && rightBrowserFullscreen) {
                            onRightBrowserPresentationChange(RightBrowserPresentation.PANEL)
                        } else {
                            closeRightBrowser()
                        }
                    },
                    modifier = sheetModifier,
                )
            }

            if (bigScreen) {
                if (rightBrowserOpen) {
                    renderRightBrowser(
                        Modifier
                            .align(AbsoluteAlignment.CenterRight)
                            .width(if (rightBrowserFullscreen) maxWidth else effectivePanelWidth),
                    )
                }
            } else if (showModalRightDrawer) {
                val closeLabel = stringResource(R.string.right_browser_close_panel)
                val scrimColor = DrawerDefaults.scrimColor
                val sheetContainerColor = DrawerDefaults.modalContainerColor
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .anchoredDraggable(
                            state = rightDrawerState.anchoredDraggableState,
                            orientation = Orientation.Horizontal,
                            enabled = !rightBrowserFullscreen,
                            reverseDirection = false,
                        ),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawBehind {
                                val fraction = calculateDrawerFraction(
                                    closedAnchor = closedAnchorPx,
                                    openAnchor = 0f,
                                    pos = rightDrawerState.currentOffset,
                                )
                                if (fraction > 0f) {
                                    drawRect(color = scrimColor, alpha = fraction)
                                }
                            }
                            .then(
                                if (rightBrowserInPanel) {
                                    Modifier
                                        .clickable(
                                            interactionSource = null,
                                            indication = null,
                                            role = Role.Button,
                                            onClickLabel = closeLabel,
                                            onClick = ::closeRightBrowser,
                                        )
                                        .semantics { contentDescription = closeLabel }
                                } else {
                                    Modifier
                                },
                            ),
                    )

                    Box(
                        modifier = Modifier
                            .align(AbsoluteAlignment.CenterRight)
                            .absoluteOffset {
                                val offset = rightDrawerState.currentOffset
                                val offsetX = when {
                                    !offset.isNaN() -> offset.roundToInt()
                                    rightBrowserOpen -> 0
                                    else -> closedAnchorPx.roundToInt()
                                }
                                IntOffset(offsetX, 0)
                            }
                            .drawBehind {
                                val offset = rightDrawerState.currentOffset
                                if (!offset.isNaN() && offset < 0f) {
                                    // DefaultSpatial 弹簧回弹略微越过 0f 时补齐右侧边缘，避免露缝
                                    drawRect(
                                        color = sheetContainerColor,
                                        topLeft = Offset(size.width - 1f, 0f),
                                        size = Size(-offset + 2f, size.height),
                                    )
                                }
                            },
                    ) {
                        renderRightBrowser(Modifier.width(modalSheetWidth))
                    }
                }
            }

            if (showSplit) {
                val density = LocalDensity.current
                val resizeLabel = stringResource(R.string.right_browser_resize_panel)
                val minFraction = (minPanelWidth / splitWidth).coerceIn(0f, 1f)
                val maxFraction = (maxPanelWidth / splitWidth).coerceIn(minFraction, 1f)
                val fractionRange = minFraction..maxFraction
                val latestDockedPanelWidth by rememberUpdatedState(dockedPanelWidth)
                val latestMinPanelWidth by rememberUpdatedState(minPanelWidth)
                val latestMaxPanelWidth by rememberUpdatedState(maxPanelWidth)
                val latestMaxWidth by rememberUpdatedState(maxWidth)
                val latestSplitWidth by rememberUpdatedState(splitWidth)
                val latestFullscreenThreshold by rememberUpdatedState(fullscreenThresholdWidth)
                val latestFractionRange by rememberUpdatedState(fractionRange)
                val latestOnWidthFractionChange by rememberUpdatedState(onRightBrowserWidthFractionChange)
                val dividerLeftDp = (maxWidth - effectivePanelWidth - RightBrowserDividerWidth)
                    .coerceIn(0.dp, (maxWidth - RightBrowserDividerTouchWidth).coerceAtLeast(0.dp))
                Box(
                    modifier = Modifier
                        .align(AbsoluteAlignment.CenterLeft)
                        .absoluteOffset { IntOffset(x = with(density) { dividerLeftDp.roundToPx() }, y = 0) }
                        .fillMaxHeight()
                        .width(RightBrowserDividerTouchWidth)
                        .draggable(
                            orientation = Orientation.Horizontal,
                            state = rememberDraggableState { deltaPx ->
                                val current = draggingRightWidth ?: latestDockedPanelWidth
                                draggingRightWidth = (current - with(density) { deltaPx.toDp() })
                                    .coerceIn(latestMinPanelWidth, latestMaxWidth)
                            },
                            onDragStarted = {
                                draggingRightWidth = latestDockedPanelWidth
                            },
                            onDragStopped = {
                                val finalWidth = draggingRightWidth
                                draggingRightWidth = null
                                if (finalWidth != null) {
                                    if (finalWidth >= latestFullscreenThreshold) {
                                        changeRightBrowserPresentation(RightBrowserPresentation.FULLSCREEN)
                                    } else {
                                        val settled = finalWidth.coerceIn(latestMinPanelWidth, latestMaxPanelWidth)
                                        val targetSplit = latestSplitWidth
                                        if (targetSplit > 0.dp) {
                                            val targetRange = latestFractionRange
                                            latestOnWidthFractionChange {
                                                (settled / targetSplit).coerceIn(targetRange)
                                            }
                                        }
                                    }
                                }
                            },
                        )
                        .semantics {
                            contentDescription = resizeLabel
                            progressBarRangeInfo = ProgressBarRangeInfo(
                                (effectivePanelWidth / splitWidth).coerceIn(fractionRange),
                                fractionRange,
                            )
                            setProgress { fraction ->
                                onRightBrowserWidthFractionChange { fraction.coerceIn(fractionRange) }
                                true
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (draggingRightWidth != null) {
                        Box(
                            modifier = Modifier
                                .size(width = 4.dp, height = 48.dp)
                                .clip(CircleShape)
                                .background(
                                    if (reachedFullscreenThreshold) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
                                    },
                                ),
                        )
                    }
                }
            }
        }

        RikkaConfirmDialog(
            show = showDeleteConfirm,
            title = stringResource(R.string.confirm_delete),
            confirmText = stringResource(R.string.delete),
            dismissText = stringResource(R.string.cancel),
            onConfirm = {
                showDeleteConfirm = false
                scope.launch {
                    val deleted = vm.deleteConversationAndCheck(conversation)
                    if (deleted) {
                        navigateToChatPage(navController)
                    }
                }
            },
            onDismiss = { showDeleteConfirm = false },
            text = { Text(stringResource(R.string.chat_page_delete_conversation_confirm)) },
        )

        val pendingDeepTruncateMessage = vm.pendingHermesDeepTruncateMessage
        RikkaConfirmDialog(
            show = pendingDeepTruncateMessage != null,
            title = stringResource(R.string.hermes_retry_deep_truncate_title),
            confirmText = stringResource(R.string.hermes_retry_deep_truncate_confirm),
            dismissText = stringResource(R.string.cancel),
            onConfirm = {
                pendingDeepTruncateMessage?.let { msg ->
                    chatScrollAnchor.anchorTurnOf(conversation.messageNodes, msg.id)
                }
                vm.confirmHermesDeepTruncate()
            },
            onDismiss = vm::dismissHermesDeepTruncate,
            text = { Text(stringResource(R.string.hermes_retry_deep_truncate_message)) },
        )

        if (showBackgroundTasksSheet) {
            BackgroundTasksSheet(
                tasks = backgroundTasks,
                onStop = vm::stopBackgroundTask,
                onDismiss = { showBackgroundTasksSheet = false },
            )
        }
    }
}

@Composable
internal fun ChatFilesDrawer(
    inputState: ChatInputState,
    conversation: Conversation,
    assistant: Assistant,
    chatModel: Model?,
    vm: ChatVM,
    attachmentPickerActions: ChatAttachmentPickerActions,
    onStartVoiceMode: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var showCompressDialog by remember { mutableStateOf(false) }

    FilesPicker(
        conversation = conversation,
        state = inputState,
        assistant = assistant,
        chatModel = chatModel,
        mcpManager = vm.mcpManager,
        onCompressContext = vm::handleCompressContext,
        onUpdateAssistant = vm::updateAssistant,
        onUpdateWorkspaceCwd = vm::updateWorkspaceCwd,
        onUpdateSearchMode = { mode ->
            vm.updateSearch(
                enableWebSearch = mode == SearchMode.LOCAL,
                builtInSearch = mode == SearchMode.BUILT_IN,
            )
        },
        onUpdateSearchService = { index ->
            vm.updateSettings { it.copy(searchServiceSelected = index) }
        },
        showCompressDialog = showCompressDialog,
        onShowCompressDialogChange = { showCompressDialog = it },
        onDismiss = onDismiss,
        onTakePic = attachmentPickerActions.onTakePicture,
        onPickImage = attachmentPickerActions.onPickImage,
        onPickVideo = attachmentPickerActions.onPickVideo,
        onPickAudio = attachmentPickerActions.onPickAudio,
        onPickFile = attachmentPickerActions.onPickFile,
        onSketch = attachmentPickerActions.onSketch,
        onStartVoiceMode = onStartVoiceMode?.let { start ->
            {
                onDismiss()
                start()
            }
        },
    )
}

@Composable
private fun TopBar(
    settings: Settings,
    assistant: Assistant,
    chatModel: Model?,
    hermesTarget: HermesTarget?,
    hermesSessionMetrics: HermesSessionMetrics?,
    conversation: Conversation,
    centerSearchActive: Boolean,
    traySearchActive: Boolean,
    searchIconProgress: () -> Float,
    searchAnchors: ChatSearchAnchors,
    onToggleLeftDrawer: () -> Unit,
    hazeState: HazeState,
    showCapsuleBackground: Boolean,
    onShowOverview: () -> Unit,
    onToggleRightBrowser: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onUpdateChatModel: (Model) -> Unit,
    onUpdateReasoningLevel: (ReasoningLevel) -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    val appScope: AppScope = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val okHttpClient: OkHttpClient = koinInject()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val chatProviders = remember(settings, assistant) {
        settings.chatProvidersForAssistant(assistant)
    }
    val modelListState = rememberModelListState(
        modelId = chatModel?.id,
        providers = chatProviders,
        type = ModelType.CHAT,
    )
    var showPicker by remember(conversation.id, hermesTarget != null) { mutableStateOf(false) }

    LaunchedEffect(hermesTarget?.provider?.id, hermesTarget?.profileKey) {
        val target = hermesTarget ?: return@LaunchedEffect
        appScope.launch {
            HermesModelFavoritesStore.syncIfNeeded(
                context = appContext,
                target = target,
                client = okHttpClient,
                settingsStore = settingsStore,
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(TopAppBarDefaults.windowInsets)
            .height(ChatTopBarHeight)
            .padding(horizontal = ChatTopBarHorizontalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChatTopBarCapsule(
                hazeState = hazeState,
                displaySetting = settings.displaySetting,
                showBackground = showCapsuleBackground,
                modifier = Modifier.reportRootBounds { searchAnchors.hamburger = it },
            ) {
                IconButton(
                    onClick = onToggleLeftDrawer,
                    modifier = Modifier.size(ChatTopBarButtonSize),
                ) {
                    Icon(
                        imageVector = HugeIcons.Menu03,
                        contentDescription = stringResource(R.string.chat_page_drawer_all_chats),
                        modifier = Modifier.size(ChatTopBarIconSize),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(ChatTopBarButtonSize),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = Modifier.fillMaxHeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                AnimatedVisibility(
                    visible = !centerSearchActive,
                    enter = fadeIn(
                        animationSpec = tween(
                            durationMillis = 150,
                            easing = FastOutSlowInEasing,
                        ),
                    ),
                    exit = fadeOut(
                        animationSpec = tween(
                            durationMillis = 100,
                            easing = FastOutLinearInEasing,
                        ),
                    ),
                    label = "TopBarModelSelector",
                ) {
                    Surface(
                        onClick = {
                            focusManager.clearFocus(force = true)
                            keyboardController?.hide()
                            showPicker = true
                        },
                        enabled = !centerSearchActive,
                        modifier = Modifier.height(ChatTopBarButtonSize),
                        shape = MaterialTheme.shapes.medium,
                        color = Color.Transparent,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = conversation.title.ifBlank { stringResource(R.string.chat_page_new_chat) },
                                modifier = Modifier.weight(1f, fill = false),
                                maxLines = 1,
                                style = MaterialTheme.typography.titleMediumEmphasized.copy(
                                    fontSize = 18.sp,
                                    lineHeight = 24.sp,
                                ),
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                imageVector = HugeIcons.ArrowDown01,
                                contentDescription = stringResource(R.string.model_list_select_model),
                                modifier = Modifier.size(ChatTopBarIconSize),
                            )
                        }
                    }
                }
                }
            }

            ChatTopBarCapsule(
                hazeState = hazeState,
                displaySetting = settings.displaySetting,
                showBackground = showCapsuleBackground,
                modifier = Modifier.reportRootBounds { searchAnchors.tray = it },
            ) {
                ChatPageMenu(
                    enabled = conversation.messageNodes.isNotEmpty() || conversation.title.isNotBlank(),
                    searchActive = traySearchActive,
                    searchIconProgress = searchIconProgress,
                    onShowOverview = onShowOverview,
                    onToggleRightBrowser = onToggleRightBrowser,
                    onExport = onExport,
                    onDelete = onDelete,
                )
            }
        }
    }
    if (hermesTarget != null) {
        HermesModelPickerSheet(
            visible = showPicker,
            hermesTarget = hermesTarget,
            assistant = assistant,
            conversationId = conversation.id,
            title = hermesSessionMetrics?.model?.takeIf { it.isNotBlank() }
                ?: hermesTarget.model.displayName.takeIf { it.isNotBlank() },
            liveModel = hermesSessionMetrics?.model,
            liveProvider = hermesSessionMetrics?.provider,
            onDismiss = { showPicker = false },
        )
    } else {
        ChatModelTwoTierSheet(
            visible = showPicker,
            state = modelListState,
            title = chatModel?.displayName?.takeIf { it.isNotBlank() },
            reasoningLevel = assistant.reasoningLevel,
            onDismiss = { showPicker = false },
            onUpdateReasoningLevel = onUpdateReasoningLevel,
            onSelect = onUpdateChatModel,
        )
    }
}

// 空对话的会话菜单项置灰
@Composable
private fun ChatPageMenu(
    enabled: Boolean,
    searchActive: Boolean,
    searchIconProgress: () -> Float,
    onShowOverview: () -> Unit,
    onToggleRightBrowser: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(searchActive) {
        if (searchActive) expanded = false
    }

    @Composable
    fun MenuItem(
        text: String,
        icon: ImageVector,
        index: Int,
        count: Int,
        destructive: Boolean = false,
        onClick: () -> Unit,
    ) {
        DropdownMenuItem(
            text = { Text(text) },
            onClick = {
                expanded = false
                onClick()
            },
            shape = MenuDefaults.itemShape(index = index, count = count).shape,
            leadingIcon = { Icon(icon, contentDescription = null) },
            enabled = enabled,
            colors = if (destructive) {
                val errorColor = MaterialTheme.colorScheme.error
                MenuDefaults.itemColors(textColor = errorColor, leadingIconColor = errorColor)
            } else {
                MenuDefaults.itemColors()
            },
        )
    }

    Box {
        Box(
            modifier = Modifier
                .size(ChatTopBarButtonSize)
                .clip(CircleShape)
                .combinedClickable(
                    enabled = !searchActive,
                    role = Role.Button,
                    onClick = onToggleRightBrowser,
                    onLongClickLabel = stringResource(R.string.more_options),
                    onLongClick = { expanded = true },
                )
                .then(if (searchActive) Modifier.clearAndSetSemantics {} else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = RightBrowserPanelIcon,
                contentDescription = stringResource(R.string.right_browser_open_panel),
                modifier = Modifier
                    .size(ChatTopBarIconSize)
                    .graphicsLayer { alpha = 1f - searchIconProgress() },
            )
        }
        DropdownMenuPopup(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 0, count = 2)) {
                MenuItem(
                    text = stringResource(R.string.chat_page_conversation_map),
                    icon = HugeIcons.LeftToRightListBullet,
                    index = 0,
                    count = 1,
                    onClick = onShowOverview,
                )
            }
            Spacer(Modifier.height(MenuDefaults.GroupSpacing))
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 1, count = 2)) {
                MenuItem(
                    text = stringResource(R.string.delete),
                    icon = HugeIcons.Delete01,
                    index = 0,
                    count = 1,
                    destructive = true,
                    onClick = onDelete,
                )
            }
        }
    }
}
