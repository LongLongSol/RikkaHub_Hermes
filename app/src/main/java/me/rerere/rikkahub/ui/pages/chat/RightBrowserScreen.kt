package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Earth
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.FileEdit
import me.rerere.hugeicons.stroke.Fullscreen
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.Message01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.hermes.HermesSessionHub
import me.rerere.rikkahub.data.hermes.HermesSideQuestion
import me.rerere.rikkahub.data.hermes.SideQuestionIndex
import me.rerere.rikkahub.data.hermes.resolveHermesTarget
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.message.tools.ConversationDiffEntry
import me.rerere.rikkahub.ui.components.message.tools.extractRecentConversationDiffs
import me.rerere.rikkahub.ui.components.ui.LoadingCoordinator
import me.rerere.rikkahub.ui.components.ui.RegionLoading
import me.rerere.rikkahub.ui.components.ui.RegionLoadingEffect
import me.rerere.rikkahub.ui.components.ui.SkeletonListPlaceholder
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

internal val RightBrowserPanelIcon = ImageVector.Builder(
    name = "RightBrowserPanel",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
    moveTo(5f, 3f)
    horizontalLineTo(19f)
    curveTo(20.66f, 3f, 22f, 4.34f, 22f, 6f)
    verticalLineTo(18f)
    curveTo(22f, 19.66f, 20.66f, 21f, 19f, 21f)
    horizontalLineTo(5f)
    curveTo(3.34f, 21f, 2f, 19.66f, 2f, 18f)
    verticalLineTo(6f)
    curveTo(2f, 4.34f, 3.34f, 3f, 5f, 3f)
    close()

    moveTo(5f, 5f)
    horizontalLineTo(11f)
    verticalLineTo(19f)
    horizontalLineTo(5f)
    curveTo(4.45f, 19f, 4f, 18.55f, 4f, 18f)
    verticalLineTo(6f)
    curveTo(4f, 5.45f, 4.45f, 5f, 5f, 5f)
    close()
}.build()

private val RightBrowserExitFullscreenIcon = ImageVector.Builder(
    name = "RightBrowserExitFullscreen",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).path(
    stroke = SolidColor(Color.Black),
    strokeLineWidth = 1.8f,
    strokeLineCap = StrokeCap.Round,
    strokeLineJoin = StrokeJoin.Round,
) {
    moveTo(4f, 9f)
    horizontalLineTo(9f)
    verticalLineTo(4f)
    moveTo(15f, 4f)
    verticalLineTo(9f)
    horizontalLineTo(20f)
    moveTo(20f, 15f)
    horizontalLineTo(15f)
    verticalLineTo(20f)
    moveTo(9f, 20f)
    verticalLineTo(15f)
    horizontalLineTo(4f)
}.build()

@Composable
internal fun RightBrowserScreen(
    conversation: Conversation,
    isHermes: Boolean,
    isSideQuestion: Boolean,
    sideQuestions: List<HermesSideQuestion>,
    sideQuestionBusy: Boolean,
    sideQuestionError: String?,
    onCreateSideQuestion: () -> Unit,
    onPromoteSideQuestion: (HermesSideQuestion) -> Unit,
    onOpenSideQuestion: (HermesSideQuestion) -> Unit,
    onRenameSideQuestion: (HermesSideQuestion, String) -> Unit,
    onDismissSideQuestionError: () -> Unit,
    state: RightBrowserState,
    sideQuestionContent: @Composable (tabId: String, entry: HermesSideQuestion) -> Unit,
    onStateChange: ((RightBrowserState) -> RightBrowserState) -> Unit,
    fullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onExitRightScreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val appScope = koinInject<AppScope>()
    val chatService = koinInject<ChatService>()
    val settingsStore = koinInject<SettingsStore>()
    val hermesSessionHub = koinInject<HermesSessionHub>()
    val sideQuestionIndex = koinInject<SideQuestionIndex>()
    val toaster = LocalToaster.current
    val recentDiffs = remember(conversation.messageNodes) {
        extractRecentConversationDiffs(conversation)
    }
    val deliverables = remember(conversation.messageNodes) {
        extractConversationDeliverables(conversation)
    }
    var selectedDiff by remember(conversation.id) { mutableStateOf<ConversationDiffEntry?>(null) }
    var selectedDeliverable by remember(conversation.id) { mutableStateOf<ConversationDeliverable?>(null) }
    val effectiveSideQuestions = remember(conversation.id, sideQuestions) {
        sideQuestions.ifEmpty { sideQuestionIndex.of(conversation.id.toString()) }
    }
    val sideQuestionsById = remember(effectiveSideQuestions) {
        effectiveSideQuestions.associateBy { it.conversationId }
    }
    val sideQuestionsByServerId = remember(effectiveSideQuestions) {
        effectiveSideQuestions.associateBy { it.serverSessionId }
    }
    val activeTab = state.activeTab

    RegionLoadingEffect(
        region = LoadingCoordinator.REGION_RIGHT_BROWSER,
        source = "right_browser_side_question_create",
        visible = sideQuestionBusy,
        message = stringResource(R.string.loading_side_question),
    )
    RegionLoadingEffect(
        region = LoadingCoordinator.REGION_RIGHT_BROWSER,
        source = "right_browser_side_question_delete",
        visible = state.deletingSideQuestionId != null,
        message = stringResource(R.string.loading_deleting),
    )

    fun deleteSideQuestion(entry: HermesSideQuestion) {
        var started = false
        onStateChange { latest ->
            if (latest.deletingSideQuestionId != null) {
                latest
            } else {
                started = true
                latest.copy(deletingSideQuestionId = entry.conversationId)
            }
        }
        if (!started) return

        appScope.launch {
            val failureMessage = "删除侧问 ${entry.label} 失败"
            var deletedRemote = false
            try {
                // 仅保留必要校验：侧问索引中该条目必须仍存在；binding 缺失或字段不一致交由 hub 尽力校验与修正。
                check(sideQuestionIndex.byConversationId(entry.conversationId) != null) { "侧问列表中已不存在该条目" }
                val id = Uuid.parse(entry.conversationId)
                val settings = settingsStore.awaitLoaded()
                val fallbackTarget = chatService.getConversation(id)?.let { settings.resolveHermesTarget(it) }
                    ?: settings.resolveHermesTarget(conversation)
                chatService.stopGeneration(id)
                hermesSessionHub.deleteSideQuestionRemote(entry, fallbackTarget = fallbackTarget)
                deletedRemote = true
                // 显式移除侧问索引条目，不依赖后续同步刷新。
                sideQuestionIndex.removeByConversationId(entry.conversationId)
                val deleted = chatService.deleteConversation(id)
                if (!deleted || sideQuestionIndex.byConversationId(entry.conversationId) != null) {
                    toaster.show(failureMessage, type = ToastType.Error)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = e.message?.takeIf { it.isNotBlank() }
                val message = if (reason == null) failureMessage else "$failureMessage：$reason"
                toaster.show(message, type = ToastType.Error)
            } finally {
                onStateChange { latest ->
                    val updated = latest.copy(deletingSideQuestionId = null)
                    if (deletedRemote || sideQuestionIndex.byConversationId(entry.conversationId) == null) {
                        updated.closeSideQuestionTab(entry.conversationId)
                    } else {
                        updated
                    }
                }
            }
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = DrawerDefaults.modalContainerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            RightBrowserTabBar(
                state = state,
                sideQuestionsByServerId = sideQuestionsByServerId,
                sideQuestionsById = sideQuestionsById,
                onSelectTab = { tabId -> onStateChange { it.selectTab(tabId) } },
                onCloseTab = { tabId -> onStateChange { it.closeTab(tabId) } },
                onNewTab = { onStateChange { it.openNewTab() } },
                fullscreen = fullscreen,
                onToggleFullscreen = onToggleFullscreen,
                onClosePanel = onExitRightScreen,
            )

            val addAction: RightBrowserAddAction? = when (activeTab.destination) {
                RightBrowserDestination.BTW -> if (isSideQuestion) {
                    null
                } else {
                    val disabledHint: String? = when {
                        sideQuestionBusy -> null
                        !isHermes -> stringResource(R.string.right_browser_btw_hermes_disconnected)
                        !state.canOpenSideQuestionTab -> stringResource(
                            R.string.right_browser_side_question_tab_limit,
                            MaxSideQuestionTabs,
                        )
                        else -> null
                    }
                    RightBrowserAddAction(
                        contentDescription = stringResource(R.string.right_browser_action_new_side_question),
                        enabled = isHermes && !sideQuestionBusy && state.canOpenSideQuestionTab,
                        busy = sideQuestionBusy,
                        disabledHint = disabledHint,
                        onClick = onCreateSideQuestion,
                    )
                }

                else -> null
            }

            RightBrowserContentHeader(
                title = activeTab.displayTitle(sideQuestionsById),
                addAction = addAction,
                onDisabledHint = { message ->
                    toaster.show(message, type = ToastType.Warning)
                },
            )

            RegionLoading(
                visible = sideQuestionBusy || state.deletingSideQuestionId != null,
                region = LoadingCoordinator.REGION_RIGHT_BROWSER,
                containerColor = DrawerDefaults.modalContainerColor,
                skeleton = {
                    SkeletonListPlaceholder(
                        items = 5,
                        itemHeight = 68.dp,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                when (activeTab.destination) {
                    RightBrowserDestination.START -> {
                        RightBrowserStartPage(
                            changesCount = recentDiffs.size,
                            deliverablesCount = deliverables.size,
                            btwCount = effectiveSideQuestions.size,
                            sideQuestions = effectiveSideQuestions,
                            onOpenDestination = { destination ->
                                onStateChange { it.openNewTab(destination) }
                            },
                            onOpenSideQuestion = onOpenSideQuestion,
                        )
                    }

                    RightBrowserDestination.BROWSER -> {
                        RightBrowserBrowserPlaceholder(
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    RightBrowserDestination.CHANGES -> {
                        ChatDrawerChangesSection(
                            entries = recentDiffs,
                            onSelectEntry = { selectedDiff = it },
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }

                    RightBrowserDestination.FILES -> {
                        RightBrowserDeliverablesSection(
                            deliverables = deliverables,
                            onSelectDeliverable = { selectedDeliverable = it },
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }

                    RightBrowserDestination.BTW -> {
                        RightBrowserBtwSection(
                            isHermes = isHermes,
                            isSideQuestion = isSideQuestion,
                            sideQuestions = effectiveSideQuestions,
                            error = sideQuestionError,
                            onOpen = onOpenSideQuestion,
                            onRename = onRenameSideQuestion,
                            onPromote = onPromoteSideQuestion,
                            onDelete = ::deleteSideQuestion,
                            deletingSideQuestionId = state.deletingSideQuestionId,
                            onDismissError = onDismissSideQuestionError,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    RightBrowserDestination.SIDE_QUESTION -> {
                        val entry = activeTab.sideQuestion
                        if (entry != null) {
                            key(activeTab.id) {
                                sideQuestionContent(activeTab.id, sideQuestionsById[entry.conversationId] ?: entry)
                            }
                        }
                    }
                }
            }
        }
    }

    selectedDiff?.let { entry ->
        DrawerDiffDetailSheet(
            entry = entry,
            onDismissRequest = { selectedDiff = null },
        )
    }

    selectedDeliverable?.let { entry ->
        DeliverablePreviewSheet(
            entry = entry,
            onDismissRequest = { selectedDeliverable = null },
        )
    }
}

@Composable
private fun RightBrowserTabBar(
    state: RightBrowserState,
    sideQuestionsByServerId: Map<String, HermesSideQuestion>,
    sideQuestionsById: Map<String, HermesSideQuestion>,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onNewTab: () -> Unit,
    fullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onClosePanel: () -> Unit,
) {
    var tabMenuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            state.tabs.forEach { tab ->
                key(tab.id) {
                    RightBrowserTabChip(
                        tab = tab,
                        title = tab.resolveTabLabel(
                            sideQuestionsByServerId = sideQuestionsByServerId,
                            destinationLabel = tab.destination.displayTitle(),
                            sideQuestionsByConversationId = sideQuestionsById,
                        ),
                        active = tab.id == state.activeTab.id,
                        onClick = { onSelectTab(tab.id) },
                        onClose = { onCloseTab(tab.id) },
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box {
                Surface(
                    onClick = { tabMenuExpanded = true },
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .height(30.dp)
                        .semantics { contentDescription = "展开标签列表" },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = state.tabs.size.toString(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Icon(
                            imageVector = HugeIcons.ArrowDown01,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                DropdownMenu(
                    expanded = tabMenuExpanded,
                    onDismissRequest = { tabMenuExpanded = false },
                ) {
                    state.tabs.forEach { tab ->
                        val active = tab.id == state.activeTab.id
                        val title = tab.resolveTabLabel(
                            sideQuestionsByServerId = sideQuestionsByServerId,
                            destinationLabel = tab.destination.displayTitle(),
                            sideQuestionsByConversationId = sideQuestionsById,
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (active) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = tab.destination.icon(),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = if (active) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    imageVector = HugeIcons.Cancel01,
                                    contentDescription = "关闭$title",
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            onCloseTab(tab.id)
                                            if (state.tabs.size <= 1) {
                                                tabMenuExpanded = false
                                            }
                                        },
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            onClick = {
                                tabMenuExpanded = false
                                onSelectTab(tab.id)
                            },
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("新标签页") },
                        leadingIcon = {
                            Icon(
                                imageVector = HugeIcons.Add01,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            tabMenuExpanded = false
                            onNewTab()
                        },
                    )
                }
            }

            IconButton(
                onClick = onToggleFullscreen,
            ) {
                Icon(
                    imageVector = if (fullscreen) RightBrowserExitFullscreenIcon else HugeIcons.Fullscreen,
                    contentDescription = stringResource(
                        if (fullscreen) R.string.right_browser_exit_fullscreen else R.string.right_browser_enter_fullscreen,
                    ),
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = onClosePanel,
            ) {
                Icon(
                    imageVector = HugeIcons.Cancel01,
                    contentDescription = stringResource(R.string.right_browser_close_panel),
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RightBrowserTabChip(
    tab: RightBrowserTab,
    title: String,
    active: Boolean,
    onClick: () -> Unit,
    onClose: () -> Unit,
) {
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(active) {
        if (active) bringIntoViewRequester.bringIntoView()
    }
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (active) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        contentColor = if (active) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier
            .bringIntoViewRequester(bringIntoViewRequester)
            .semantics { contentDescription = "标签：$title" },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = tab.destination.icon(),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = title,
                modifier = Modifier.widthIn(max = 140.dp),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.Cancel01,
                    contentDescription = "关闭${title}标签",
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

private data class RightBrowserAddAction(
    val contentDescription: String,
    val enabled: Boolean,
    val busy: Boolean = false,
    val disabledHint: String? = null,
    val onClick: () -> Unit,
)

@Composable
private fun RightBrowserContentHeader(
    title: String,
    addAction: RightBrowserAddAction?,
    onDisabledHint: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (addAction != null) {
            val disabledHint = addAction.disabledHint
            val tooltipText = if (!addAction.enabled && !disabledHint.isNullOrBlank()) {
                disabledHint
            } else {
                addAction.contentDescription
            }
            TooltipBox(
                positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                tooltip = { PlainTooltip { Text(tooltipText) } },
                state = rememberTooltipState(),
            ) {
                Box(
                    modifier = if (!addAction.enabled && !disabledHint.isNullOrBlank()) {
                        Modifier.pointerInput(disabledHint) {
                            detectTapGestures(onTap = { onDisabledHint(disabledHint) })
                        }
                    } else {
                        Modifier
                    },
                ) {
                    IconButton(
                        onClick = addAction.onClick,
                        enabled = addAction.enabled,
                        modifier = Modifier.size(48.dp),
                    ) {
                        val tint = MaterialTheme.colorScheme.onSurfaceVariant
                        Icon(
                            imageVector = HugeIcons.Add01,
                            contentDescription = tooltipText,
                            modifier = Modifier.size(20.dp),
                            tint = if (addAction.enabled) tint else tint.copy(alpha = 0.38f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RightBrowserDestination.displayTitle(): String = when (this) {
    RightBrowserDestination.START -> stringResource(R.string.right_browser_tab_start)
    RightBrowserDestination.BROWSER -> stringResource(R.string.right_browser_tab_browser)
    RightBrowserDestination.CHANGES -> stringResource(R.string.right_browser_tab_changes)
    RightBrowserDestination.FILES -> stringResource(R.string.right_browser_tab_files)
    RightBrowserDestination.BTW, RightBrowserDestination.SIDE_QUESTION ->
        stringResource(R.string.right_browser_tab_btw)
}

@Composable
private fun RightBrowserTab.displayTitle(sideQuestionsById: Map<String, HermesSideQuestion>): String {
    val original = sideQuestion ?: return destination.displayTitle()
    val entry = sideQuestionsById[original.conversationId] ?: original
    return if (entry.title == "侧问 ${entry.label}") entry.title else "${entry.label} ${entry.title}"
}

@Composable
private fun RightBrowserStartPage(
    changesCount: Int,
    deliverablesCount: Int,
    btwCount: Int,
    sideQuestions: List<HermesSideQuestion>,
    onOpenDestination: (RightBrowserDestination) -> Unit,
    onOpenSideQuestion: (HermesSideQuestion) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val entries = remember(query) { filterStartPageEntries(query) }
    // 侧问按标题 / 序号 / 内容摘要命中，与分区入口一起出现在搜索结果里。
    val matchedSideQuestions = remember(query, sideQuestions) {
        if (query.isBlank()) emptyList() else sideQuestions.filter { it.matches(query) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(56.dp))

        Text(
            text = "LONG",
            style = MaterialTheme.typography.displaySmall.copy(
                fontWeight = FontWeight.Medium,
                letterSpacing = 6.sp,
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )

        Spacer(modifier = Modifier.height(28.dp))

        // 浏览器地址栏样式搜索框
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Search01,
                    contentDescription = "搜索",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = "搜索或打开分区",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = {
                                if (entries.size == 1) {
                                    onOpenDestination(entries.first())
                                }
                            },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = { query = "" },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Cancel01,
                            contentDescription = "清除搜索",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(28.dp))

        if (matchedSideQuestions.isNotEmpty()) {
            Text(
                text = "侧问命中 ${matchedSideQuestions.size} 条",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                matchedSideQuestions.forEach { entry ->
                    Surface(
                        onClick = { onOpenSideQuestion(entry) },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = entry.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = entry.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatSideQuestionTime(entry.createdAtMillis),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(20.dp))
        }

        if (entries.isEmpty()) {
            if (matchedSideQuestions.isEmpty()) {
                Text(
                    text = "未找到匹配分区",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 24.dp),
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                entries.forEach { destination ->
                    RightBrowserStartCard(
                        destination = destination,
                        badgeCount = when (destination) {
                            RightBrowserDestination.CHANGES -> changesCount
                            RightBrowserDestination.FILES -> deliverablesCount
                            RightBrowserDestination.BTW -> btwCount
                            else -> 0
                        },
                        onClick = { onOpenDestination(destination) },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(32.dp))
    }
}

@Composable
private fun RightBrowserStartCard(
    destination: RightBrowserDestination,
    badgeCount: Int,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(68.dp),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = destination.icon(),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = destination.displayTitle(),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        destination == RightBrowserDestination.BROWSER ->
                            stringResource(R.string.right_browser_tab_browser_subtitle)
                        destination == RightBrowserDestination.CHANGES && badgeCount > 0 ->
                            "最近 $badgeCount 条改动"
                        destination == RightBrowserDestination.FILES && badgeCount > 0 ->
                            "共 $badgeCount 个文件"
                        destination == RightBrowserDestination.BTW && badgeCount > 0 ->
                            "已问 $badgeCount 条"
                        else -> destination.subtitle
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (badgeCount > 0) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Text(
                        text = badgeCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RightBrowserBrowserPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Earth,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.right_browser_tab_browser),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.right_browser_browser_placeholder),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun RightBrowserDestination.icon(): ImageVector = when (this) {
    RightBrowserDestination.START -> HugeIcons.GridView
    RightBrowserDestination.BROWSER -> HugeIcons.Earth
    RightBrowserDestination.CHANGES -> HugeIcons.FileEdit
    RightBrowserDestination.FILES -> HugeIcons.File02
    RightBrowserDestination.BTW, RightBrowserDestination.SIDE_QUESTION -> HugeIcons.Message01
}
