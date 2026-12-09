package me.rerere.rikkahub.ui.pages.chat

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import me.rerere.ai.provider.providers.hermes.HermesSessionSummary
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Edit03
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.FolderAdd
import me.rerere.hugeicons.stroke.ImageToVideo
import me.rerere.hugeicons.stroke.MessageAdd01
import me.rerere.hugeicons.stroke.MoreHorizontal
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.DEFAULT_USER_GREETING
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.hermes.HermesProjectChange
import me.rerere.rikkahub.data.hermes.HermesProjectFolder
import me.rerere.rikkahub.data.hermes.HermesProjectGroup
import me.rerere.rikkahub.data.hermes.HermesProjectSession
import me.rerere.rikkahub.data.hermes.dedupeHermesProfileAssistants
import me.rerere.rikkahub.data.hermes.resolveAssistantDisplayName
import me.rerere.rikkahub.data.hermes.resolveHermesTarget
import me.rerere.rikkahub.data.hermes.toNativeConversationStub
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Folder
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.ui.components.ui.BackupReminderCard
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.GlobalLoadingOverlay
import me.rerere.rikkahub.ui.components.ui.Greeting
import me.rerere.rikkahub.ui.components.ui.LoadingOverlayEffect
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.components.ui.UpdateCard
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.ui.toast.ToastType
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.readBooleanPreference
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.pages.setting.SettingPageNavigationHint
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.components.Tooltip
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

private const val HERMES_BOT_NAME = "珑"
private const val MAX_GREETING_LENGTH = 24
private val DRAWER_ASSISTANT_CANDIDATE_ROW_HEIGHT = 44.dp
private val DRAWER_ASSISTANT_CANDIDATE_VERTICAL_PADDING = 2.dp
private const val DRAWER_ASSISTANT_CANDIDATE_MAX_VISIBLE_ROWS = 3
private val DRAWER_ASSISTANT_CANDIDATE_MAX_HEIGHT =
    DRAWER_ASSISTANT_CANDIDATE_ROW_HEIGHT * DRAWER_ASSISTANT_CANDIDATE_MAX_VISIBLE_ROWS
private const val DRAWER_ASSISTANT_EXPAND_ANIM_MS = 200
private val DRAWER_BOTTOM_BAR_SPACING = 8.dp

private data class PendingArchiveSession(
    val sessionId: String,
    val title: String,
    val fallbackSummary: HermesSessionSummary,
)

@Composable
fun ChatDrawerContent(
    navController: Navigator,
    vm: ChatVM,
    settings: Settings,
    current: Conversation,
    drawerWidth: Dp = 300.dp,
    permanent: Boolean = false,
    avatarAnchor: Modifier = Modifier,
    searchActive: Boolean = false,
    onOpenSearch: (() -> Unit)? = null,
    onCloseDrawer: () -> Unit = {},
    onEditTitle: (Conversation) -> Unit = {},
    onExport: (Conversation) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val repo = koinInject<ConversationRepository>()

    val activity = context as ComponentActivity
    val drawerVm: ChatDrawerVM = koinViewModel(viewModelStoreOwner = activity)

    val conversations = drawerVm.conversations.collectAsLazyPagingItems()
    val folders by drawerVm.folders.collectAsStateWithLifecycle()
    val selectedFolderId by drawerVm.selectedFolderId.collectAsStateWithLifecycle()
    val memoryDreaming by drawerVm.memoryDreaming.collectAsStateWithLifecycle()
    val isHermesAssistantState by drawerVm.isCurrentAssistantHermes.collectAsStateWithLifecycle()
    val isHermesAssistant = if (!settings.init) {
        settings.resolveHermesTarget(settings.getCurrentAssistant()) != null
    } else {
        isHermesAssistantState
    }
    val hermesSyncing by drawerVm.hermesSyncing.collectAsStateWithLifecycle()
    val hermesSyncError by drawerVm.hermesSyncError.collectAsStateWithLifecycle()
    val hermesProjectsState by drawerVm.hermesProjectsState.collectAsStateWithLifecycle()
    val projectSessions by drawerVm.projectSessions.collectAsStateWithLifecycle()
    val projectExpansion by drawerVm.projectExpansion.collectAsStateWithLifecycle()
    val pinnedIds by drawerVm.hermesPinnedIds.collectAsStateWithLifecycle()
    val unreadIds by drawerVm.hermesUnreadIds.collectAsStateWithLifecycle()
    val archivedIds by drawerVm.hermesArchivedIds.collectAsStateWithLifecycle()
    val hermesPins by drawerVm.hermesPinnedSessions.collectAsStateWithLifecycle()
    val hermesArchivedState by drawerVm.hermesArchivedState.collectAsStateWithLifecycle()
    val nativePins by drawerVm.nativePinnedConversations.collectAsStateWithLifecycle()
    val useHermesProjects = isHermesAssistant && !hermesProjectsState.unsupported
    val pendingProjectChange by drawerVm.pendingProjectChange.collectAsStateWithLifecycle()
    val conversationListState = rememberLazyListState(
        initialFirstVisibleItemIndex = drawerVm.scrollIndex,
        initialFirstVisibleItemScrollOffset = drawerVm.scrollOffset,
    )

    LaunchedEffect(conversationListState) {
        snapshotFlow {
            conversationListState.firstVisibleItemIndex to
                conversationListState.firstVisibleItemScrollOffset
        }
            .distinctUntilChanged()
            .collectLatest { (index, offset) ->
                drawerVm.saveScrollPosition(index, offset)
            }
    }

    val conversationJobs by vm.conversationJobs.collectAsStateWithLifecycle(
        initialValue = emptyMap(),
    )

    // 昵称编辑状态
    val nicknameEditState = useEditState<String> { newNickname ->
        vm.updateSettings {
            it.copy(
                displaySetting = it.displaySetting.copy(
                    userNickname = newNickname
                )
            )
        }
    }

    // 问候语编辑状态
    var showGreetingDialog by remember { mutableStateOf(false) }
    var greetingInput by remember { mutableStateOf(TextFieldValue()) }

    fun openGreetingDialog() {
        val currentGreeting = settings.displaySetting.userGreeting
            .trim()
            .ifEmpty { DEFAULT_USER_GREETING }
        val initial = truncateGreeting(currentGreeting)
        greetingInput = TextFieldValue(
            text = initial,
            selection = TextRange(initial.length),
        )
        showGreetingDialog = true
    }

    fun saveGreeting() {
        val normalized = normalizeGreeting(greetingInput.text)
        vm.updateSettings {
            it.copy(
                displaySetting = it.displaySetting.copy(
                    userGreeting = normalized
                )
            )
        }
        showGreetingDialog = false
    }

    // 文件夹相关状态
    var showMoveToFolderSheet by remember { mutableStateOf(false) }
    var conversationToMoveFolder by remember { mutableStateOf<Conversation?>(null) }
    val folderSheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var folderToRename by remember { mutableStateOf<Folder?>(null) }
    var folderToDelete by remember { mutableStateOf<Folder?>(null) }
    val projectTarget = settings.resolveHermesTarget(settings.getCurrentAssistant())
    var projectDialog by remember(settings.assistantId, projectTarget?.provider?.id, projectTarget?.profileKey) {
        mutableStateOf<HermesProjectDialog?>(null)
    }

    var managingFoldersId by remember(projectTarget) { mutableStateOf<String?>(null) }
    var sessionToMove by remember(projectTarget) { mutableStateOf<String?>(null) }
    var creatingProjectId by remember(projectTarget) { mutableStateOf<String?>(null) }
    var sessionToArchive by remember(projectTarget) { mutableStateOf<PendingArchiveSession?>(null) }
    var archivedExpanded by remember(projectTarget) { mutableStateOf(false) }

    LoadingOverlayEffect(
        source = "drawer_paging",
        visible = conversations.loadState.refresh is LoadState.Loading && conversations.itemCount == 0,
        message = stringResource(R.string.chat_page_conversations_loading),
    )
    LoadingOverlayEffect(
        source = "drawer_project_mutation",
        visible = pendingProjectChange != null || creatingProjectId != null,
        message = stringResource(R.string.loading_processing),
    )

    fun submitProjectChange(change: HermesProjectChange) {
        val submittedDialog = projectDialog
        drawerVm.changeHermesProject(
            change = change,
            expectedProviderId = if (change is HermesProjectChange.Create) {
                projectTarget?.provider?.id
            } else {
                hermesProjectsState.providerId
            },
            expectedProfileKey = if (change is HermesProjectChange.Create) {
                projectTarget?.profileKey ?: hermesProjectsState.profileKey
            } else {
                hermesProjectsState.profileKey
            },
        ) { error ->
            if (error != null) {
                toaster.show(error, type = ToastType.Error)
            } else {
                if (projectDialog === submittedDialog) projectDialog = null
                if (change is HermesProjectChange.Create) {
                    toaster.show(context.getString(R.string.chat_page_hermes_project_create_success), type = ToastType.Success)
                }
            }
        }
    }

    fun openCreateHermesProjectDialog() {
        projectDialog = HermesProjectDialog(HermesProjectAction.Create)
    }

    val namedBots = settings.assistants.filter { it.name.trim() == HERMES_BOT_NAME }
    val hermesBot = namedBots.firstOrNull { settings.resolveHermesTarget(it) != null }
        ?: settings.getCurrentAssistant().takeIf { settings.resolveHermesTarget(it) != null }
        ?: settings.assistants.firstOrNull { assistant ->
            val target = settings.resolveHermesTarget(assistant)
            target != null && target.profileName == null
        }
        ?: settings.assistants.firstOrNull { settings.resolveHermesTarget(it) != null }
        ?: namedBots.firstOrNull()
    var openingHermes by remember { mutableStateOf(false) }
    var hermesBotErrorDetail by remember { mutableStateOf<String?>(null) }

    fun openHermesBot() {
        if (openingHermes) return
        openingHermes = true
        hermesBotErrorDetail = null
        onCloseDrawer()
        scope.launch {
            val progress = toaster.showProgress(context.getString(R.string.chat_page_drawer_hermes_loading))
            try {
                val chatId = drawerVm.openHermesBotChat(hermesBot?.id)
                if (chatId == current.id) {
                    vm.retryHermesConnect()
                } else {
                    navigateToChatPage(navController, chatId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val summary = formatBotChatErrorSummary(e)
                Log.w("ChatDrawer", "Could not open Hermes Bot Chat: $summary", e)
                hermesBotErrorDetail = summary
            } finally {
                progress.dismiss()
                openingHermes = false
            }
        }
    }

    fun withHermesProjectSession(session: HermesProjectSession, action: (Uuid) -> Unit) {
        scope.launch {
            try {
                val id = drawerVm.openHermesProjectSession(session)
                if (id != null) {
                    action(id)
                } else {
                    toaster.show(context.getString(R.string.chat_page_hermes_project_open_failed), type = ToastType.Error)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ChatDrawer", "Could not open Hermes project session ${session.id}", e)
                toaster.show(context.getString(R.string.chat_page_hermes_project_open_failed), type = ToastType.Error)
            }
        }
    }

    fun openProjectChat(project: HermesProjectGroup) {
        if (creatingProjectId != null) return
        creatingProjectId = project.id
        scope.launch {
            try {
                val id = drawerVm.createHermesProjectSession(project)
                onCloseDrawer()
                if (id == null) navigateToChatPage(navController) else navigateToChatPage(navController, id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ChatDrawer", "Could not create Hermes project session", e)
                toaster.show(context.getString(R.string.chat_page_hermes_project_chat_create_failed), type = ToastType.Error)
            } finally {
                creatingProjectId = null
            }
        }
    }

    fun deleteConversation(conversation: Conversation, knownSessionId: String? = null) {
        scope.launch {
            val sessionId = knownSessionId ?: if (isHermesAssistant) drawerVm.hermesSessionId(conversation.id) else null
            val deleted = vm.deleteConversationAndCheck(conversation)
            conversations.refresh()
            if (deleted) {
                if (sessionId != null) drawerVm.removeHermesSessionFromLocalFlags(sessionId)
                if (isHermesAssistant) drawerVm.refreshHermesProjects()
                if (conversation.id == current.id) navigateToChatPage(navController)
            }
        }
    }

    fun withHermesSessionSummary(summary: HermesSessionSummary, action: (Uuid) -> Unit) {
        scope.launch {
            try {
                val id = drawerVm.openHermesSessionSummary(summary)
                if (id != null) {
                    action(id)
                } else {
                    toaster.show(context.getString(R.string.chat_page_hermes_project_open_failed), type = ToastType.Error)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ChatDrawer", "Could not open Hermes session ${summary.id}", e)
                toaster.show(context.getString(R.string.chat_page_hermes_project_open_failed), type = ToastType.Error)
            }
        }
    }

    fun conversationFallbackSummary(
        sessionId: String,
        conversation: Conversation,
        pinned: Boolean,
        unread: Boolean,
        archived: Boolean,
    ): HermesSessionSummary = HermesSessionSummary(
        id = sessionId,
        title = conversation.title,
        preview = "",
        startedAt = conversation.createAt.toEpochMilli() / 1000.0,
        messageCount = 0,
        lastActive = conversation.updateAt.toEpochMilli() / 1000.0,
        pinned = pinned,
        archived = archived,
        unread = unread,
    )

    fun toggleHermesPin(sessionId: String, currentlyPinned: Boolean, fallbackSummary: HermesSessionSummary) {
        drawerVm.updateHermesSessionFlags(
            sessionId = sessionId,
            pinned = !currentlyPinned,
            fallbackSummary = fallbackSummary,
        ) { error ->
            toaster.show(error, type = ToastType.Error)
        }
    }

    fun toggleHermesUnread(sessionId: String, currentlyUnread: Boolean, fallbackSummary: HermesSessionSummary) {
        drawerVm.updateHermesSessionFlags(
            sessionId = sessionId,
            unread = !currentlyUnread,
            fallbackSummary = fallbackSummary,
        ) { error ->
            toaster.show(error, type = ToastType.Error)
        }
    }

    fun requestArchiveSession(sessionId: String, title: String, fallbackSummary: HermesSessionSummary) {
        sessionToArchive = PendingArchiveSession(
            sessionId = sessionId,
            title = title,
            fallbackSummary = fallbackSummary,
        )
    }

    fun unarchiveHermesSession(summary: HermesSessionSummary) {
        drawerVm.updateHermesSessionFlags(
            sessionId = summary.id,
            archived = false,
            fallbackSummary = summary,
        ) { error ->
            toaster.show(error, type = ToastType.Error)
        }
    }

    fun remoteConversation(session: HermesProjectSession): Conversation? {
        val target = projectTarget ?: return null
        val id = drawerVm.resolveHermesSessionConversationId(session.id, target)
        return session.toSessionSummary()
            .toNativeConversationStub(id, settings.assistantId, target.model.id)
            .copy(isPinned = session.id in pinnedIds)
    }

    fun archivedConversation(summary: HermesSessionSummary): Conversation? {
        val target = projectTarget ?: return null
        val id = drawerVm.resolveHermesSessionConversationId(summary.id, target)
        return summary.toNativeConversationStub(id, settings.assistantId, target.model.id)
    }

    val remotePins = hermesPins?.takeIf { it.first == settings.assistantId }?.second.orEmpty()
        .filter { it.id in pinnedIds && it.id !in archivedIds }
        .mapNotNull { session -> remoteConversation(session)?.let { it.id to (session to it) } }
        .toMap()
    val pinned = if (isHermesAssistant) remotePins.values.map { it.second } else nativePins

    val remoteRow: @Composable (HermesProjectSession, Modifier, Boolean) -> Unit = { session, modifier, inContainer ->
        remoteConversation(session)?.let { conversation ->
            val isPinned = session.id in pinnedIds
            val isUnread = session.id in unreadIds
            val fallbackSummary = session.toSessionSummary().copy(
                pinned = isPinned,
                unread = isUnread,
                archived = false,
            )
            ConversationItem(
                conversation = conversation,
                selected = conversation.id == current.id,
                loading = conversation.id in conversationJobs,
                modifier = modifier,
                inContainer = inContainer,
                unread = isUnread,
                archived = false,
                onClick = {
                    withHermesProjectSession(session) { id ->
                        onCloseDrawer()
                        navigateToChatPage(navController, id)
                    }
                },
                onPin = { toggleHermesPin(session.id, isPinned, fallbackSummary) },
                onArchive = { requestArchiveSession(session.id, conversation.title, fallbackSummary) },
                onToggleUnread = { toggleHermesUnread(session.id, isUnread, fallbackSummary) },
                onEditTitle = { withHermesProjectSession(session) { onEditTitle(conversation.copy(id = it)) } },
                onExport = { withHermesProjectSession(session) { onExport(conversation.copy(id = it)) } },
                onDelete = {
                    withHermesProjectSession(session) {
                        deleteConversation(conversation.copy(id = it), knownSessionId = session.id)
                    }
                },
                onMove = if (useHermesProjects) { { sessionToMove = session.id } } else null,
                moveLabel = R.string.chat_page_hermes_project_move,
            )
        }
    }

    val updateCheckDisabledUntil = settings.displaySetting.updateCheckDisabledUntilEpochMillis
    var updateChecksEnabled by remember(updateCheckDisabledUntil) {
        mutableStateOf(updateCheckDisabledUntil <= System.currentTimeMillis())
    }
    LaunchedEffect(updateCheckDisabledUntil) {
        while (true) {
            val remaining = updateCheckDisabledUntil - System.currentTimeMillis()
            if (remaining <= 0) {
                updateChecksEnabled = true
                break
            }
            updateChecksEnabled = false
            delay(minOf(remaining, 60 * 60 * 1_000L))
        }
    }

    val drawerBody: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxSize().padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 用户头像和昵称自定义区域
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(ChatTopBarButtonSize)
                    .padding(horizontal = DrawerTrailingEndPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                UIAvatar(
                    name = settings.displaySetting.userNickname.ifBlank { stringResource(R.string.user_default_name) },
                    value = settings.displaySetting.userAvatar,
                    onUpdate = { newAvatar ->
                        vm.updateSettings {
                            it.copy(
                                displaySetting = it.displaySetting.copy(
                                    userAvatar = newAvatar
                                )
                            )
                        }
                    },
                    modifier = Modifier.size(36.dp).then(avatarAnchor),
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .alpha(if (searchActive) 0f else 1f)
                        .then(if (searchActive) Modifier.clearAndSetSemantics {} else Modifier),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = settings.displaySetting.userNickname.ifBlank { stringResource(R.string.user_default_name) },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .clickable(enabled = !searchActive) {
                                    nicknameEditState.open(settings.displaySetting.userNickname)
                                },
                        )

                        Icon(
                            imageVector = HugeIcons.PencilEdit01,
                            contentDescription = "Edit",
                            modifier = Modifier
                                .clickable(enabled = !searchActive) {
                                    nicknameEditState.open(settings.displaySetting.userNickname)
                                }
                                .size(14.dp),
                        )
                    }
                    Greeting(
                        text = settings.displaySetting.userGreeting,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                enabled = !searchActive,
                                onClickLabel = stringResource(R.string.chat_page_edit_greeting),
                                onClick = { openGreetingDialog() },
                            ),
                    )
                }
                if (onOpenSearch != null) {
                    IconButton(
                        onClick = onOpenSearch,
                        enabled = !searchActive,
                        modifier = Modifier.size(DrawerTrailingButtonSize).alpha(if (searchActive) 0f else 1f),
                    ) {
                        Icon(
                            HugeIcons.Search01,
                            stringResource(R.string.chat_page_search_chats),
                            modifier = Modifier.size(DrawerTrailingIconSize),
                        )
                    }
                }
            }

            val isConversationsLoading = conversations.loadState.refresh is LoadState.Loading ||
                (isHermesAssistant && (hermesSyncing || (useHermesProjects && hermesProjectsState.loading)))
            val emptyContent: (@Composable () -> Unit)? = when {
                isConversationsLoading -> null
                isHermesAssistant && hermesSyncError != null -> null
                else -> {
                    {
                        Text(
                            stringResource(R.string.chat_page_no_conversations),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            var pullRefreshing by remember { mutableStateOf(false) }
            val pullToRefreshState = rememberPullToRefreshState()
            var assistantCandidatesExpanded by remember { mutableStateOf(false) }
            val openBot = { openHermesBot() }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    // 候选块宽度严格对齐内容列（底部助手胶囊宽度），排除右侧间距 + 「…」/设置列 + 右侧内边距
                    val candidateContentWidth = (
                        maxWidth -
                            DrawerTrailingEndPadding * 2 -
                            DrawerTrailingButtonSize -
                            DRAWER_BOTTOM_BAR_SPACING
                        ).coerceAtLeast(0.dp)

                    PullToRefreshBox(
                        isRefreshing = pullRefreshing,
                        onRefresh = {
                            if (pullRefreshing) return@PullToRefreshBox
                            scope.launch {
                                pullRefreshing = true
                                try {
                                    drawerVm.refreshConversations()
                                    conversations.refresh()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    Log.w("ChatDrawer", "Pull-to-refresh conversations failed", e)
                                } finally {
                                    pullRefreshing = false
                                }
                            }
                        },
                        state = pullToRefreshState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = 8.dp),
                    ) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            ConversationList(
                        conversations = conversations,
                        listState = conversationListState,
                        pinned = pinned,
                        onNewChat = if (useHermesProjects) {
                            { navigateToChatPage(navController) }
                        } else null,
                        emptyContent = emptyContent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        header = {
                    item(key = "drawer_actions") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (updateChecksEnabled && !BuildConfig.IS_PLAY_STORE) {
                                UpdateCard(vm)
                            }
                            BackupReminderCard(
                                settings = settings,
                                onClick = { navController.navigate(Screen.Backup) },
                            )
                            DrawerActions(navController = navController)
                        }
                    }
                    if (isHermesAssistant && hermesSyncError != null) {
                        item(key = "hermes_sync") {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = hermesSyncError.orEmpty(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = { drawerVm.refreshHermes(includeProfiles = true) }) {
                                        Text("重试")
                                    }
                                }
                            }
                        }
                    }
                },
                projects = {
                    if (useHermesProjects) {
                        item(key = "projects_header") {
                            DrawerCategoryTitle(R.string.chat_page_hermes_projects_title) {
                                IconButton(
                                    onClick = { openCreateHermesProjectDialog() },
                                    enabled = pendingProjectChange == null,
                                    modifier = Modifier.size(DrawerTrailingButtonSize),
                                ) {
                                    Icon(
                                        imageVector = HugeIcons.Add01,
                                        contentDescription = stringResource(R.string.chat_page_hermes_projects_create),
                                        modifier = Modifier.size(DrawerTrailingIconSize),
                                    )
                                }
                            }
                        }
                        hermesProjectItems(
                            state = hermesProjectsState,
                            sessions = projectSessions,
                            expansion = projectExpansion,
                            archivedIds = archivedIds,
                            pendingChange = pendingProjectChange,
                            creatingProjectId = creatingProjectId,
                            onProjectDialog = { projectDialog = it },
                            onProjectChange = { submitProjectChange(it) },
                            onManageFolders = { managingFoldersId = it.id },
                            onExpand = drawerVm::setHermesProjectExpanded,
                            onLoad = drawerVm::loadHermesProjectSessions,
                            onCreateChat = { openProjectChat(it) },
                            onRefresh = { drawerVm.refreshHermesProjects() },
                            sessionRow = { session, modifier -> remoteRow(session, modifier, true) },
                        )
                    } else {
                        item(key = "projects_header") {
                            DrawerCategoryTitle(R.string.chat_page_hermes_projects_title)
                        }
                        item(key = "project_switcher") {
                            ProjectSwitcher(
                                folders = folders,
                                selectedFolderId = selectedFolderId,
                                onSelect = { folderId ->
                                    drawerVm.selectFolder(folderId)
                                    scope.launch { conversationListState.scrollToItem(0) }
                                },
                                onCreateFolder = { showCreateFolderDialog = true },
                                onNewChat = { navigateToChatPage(navController) },
                                onRename = { folderToRename = it },
                                onDelete = { folderToDelete = it },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = DrawerContainerOuterPadding),
                            )
                        }
                    }
                },
                footer = {
                    if (isHermesAssistant) {
                        item(key = "archived_sessions_toggle") {
                            LaunchedEffect(
                                archivedExpanded,
                                projectTarget?.provider?.id,
                                projectTarget?.profileKey,
                            ) {
                                if (archivedExpanded) {
                                    drawerVm.loadArchivedHermesSessions()
                                }
                            }
                            HermesProjectDisclosure(
                                title = R.string.chat_page_drawer_archived_chats,
                                expanded = archivedExpanded,
                                onClick = { archivedExpanded = !archivedExpanded },
                                modifier = Modifier.padding(horizontal = DrawerContainerOuterPadding),
                            )
                        }
                        if (archivedExpanded) {
                            when {
                                hermesArchivedState.loading -> Unit
                                hermesArchivedState.unsupported -> {
                                    item(key = "archived_sessions_unsupported") {
                                        Text(
                                            text = stringResource(R.string.chat_page_drawer_archived_chats_unsupported),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                                hermesArchivedState.errorMessage != null -> {
                                    item(key = "archived_sessions_error") {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = hermesArchivedState.errorMessage.orEmpty(),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.weight(1f),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            TextButton(
                                                onClick = { drawerVm.loadArchivedHermesSessions(force = true) },
                                            ) {
                                                Text(stringResource(R.string.chat_page_notice_retry))
                                            }
                                        }
                                    }
                                }
                                hermesArchivedState.sessions.isEmpty() -> {
                                    item(key = "archived_sessions_empty") {
                                        Text(
                                            text = stringResource(R.string.chat_page_drawer_archived_chats_empty),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                                else -> {
                                    items(
                                        items = hermesArchivedState.sessions,
                                        key = { "archived:${it.id}" },
                                    ) { summary ->
                                        archivedConversation(summary)?.let { archivedConv ->
                                            val isUnread = summary.id in unreadIds || summary.unread
                                            ConversationItem(
                                                conversation = archivedConv,
                                                selected = archivedConv.id == current.id,
                                                loading = archivedConv.id in conversationJobs,
                                                modifier = Modifier.animateItem(),
                                                unread = isUnread,
                                                archived = true,
                                                onClick = {
                                                    withHermesSessionSummary(summary) { id ->
                                                        onCloseDrawer()
                                                        navigateToChatPage(navController, id)
                                                    }
                                                },
                                                onPin = { toggleHermesPin(summary.id, summary.pinned, summary) },
                                                onArchive = { unarchiveHermesSession(summary) },
                                                onToggleUnread = { toggleHermesUnread(summary.id, isUnread, summary) },
                                                onEditTitle = {
                                                    withHermesSessionSummary(summary) { onEditTitle(archivedConv.copy(id = it)) }
                                                },
                                                onExport = {
                                                    withHermesSessionSummary(summary) { onExport(archivedConv.copy(id = it)) }
                                                },
                                                onDelete = {
                                                    withHermesSessionSummary(summary) {
                                                        deleteConversation(archivedConv.copy(id = it), knownSessionId = summary.id)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (memoryDreaming) {
                        item(key = "memory_dreaming") {
                            MemoryDreamingEntry(
                                onClick = { navController.navigate(Screen.AssistantMemory(settings.assistantId.toString())) },
                            )
                        }
                    }
                },
            ) { conversation, modifier ->
                val remoteSession = remotePins[conversation.id]?.first
                if (remoteSession != null) {
                    remoteRow(remoteSession, modifier, false)
                } else {
                    val sessionId = if (isHermesAssistant) drawerVm.hermesSessionId(conversation.id) else null
                    val canMoveToProject = useHermesProjects && sessionId != null
                    val isPinned = if (isHermesAssistant) {
                        sessionId != null && sessionId in pinnedIds
                    } else {
                        conversation.isPinned
                    }
                    val isUnread = sessionId != null && sessionId in unreadIds
                    ConversationItem(
                        conversation = if (isHermesAssistant) conversation.copy(isPinned = isPinned) else conversation,
                        selected = conversation.id == current.id,
                        loading = conversation.id in conversationJobs,
                        modifier = modifier,
                        unread = isUnread,
                        archived = false,
                        onClick = { navigateToChatPage(navController, it.id) },
                        onEditTitle = onEditTitle,
                        onExport = onExport,
                        onDelete = { deleteConversation(it) },
                        onPin = when {
                            sessionId != null -> {
                                {
                                    toggleHermesPin(
                                        sessionId = sessionId,
                                        currentlyPinned = isPinned,
                                        fallbackSummary = conversationFallbackSummary(
                                            sessionId = sessionId,
                                            conversation = conversation,
                                            pinned = isPinned,
                                            unread = isUnread,
                                            archived = false,
                                        ),
                                    )
                                }
                            }
                            !isHermesAssistant -> vm::updatePinnedStatus
                            else -> null
                        },
                        onArchive = sessionId?.let { sid ->
                            {
                                requestArchiveSession(
                                    sessionId = sid,
                                    title = conversation.title,
                                    fallbackSummary = conversationFallbackSummary(
                                        sessionId = sid,
                                        conversation = conversation,
                                        pinned = isPinned,
                                        unread = isUnread,
                                        archived = false,
                                    ),
                                )
                            }
                        },
                        onToggleUnread = sessionId?.let { sid ->
                            {
                                toggleHermesUnread(
                                    sessionId = sid,
                                    currentlyUnread = isUnread,
                                    fallbackSummary = conversationFallbackSummary(
                                        sessionId = sid,
                                        conversation = conversation,
                                        pinned = isPinned,
                                        unread = isUnread,
                                        archived = false,
                                    ),
                                )
                            }
                        },
                        onMove = when {
                            canMoveToProject -> { { sessionToMove = sessionId } }
                            !isHermesAssistant -> {
                                {
                                    conversationToMoveFolder = it
                                    showMoveToFolderSheet = true
                                }
                            }
                            else -> null
                        },
                        moveLabel = if (canMoveToProject) R.string.chat_page_hermes_project_move else R.string.chat_page_move_to_folder,
                    )
                }
            }
                        }
                    }

                    // 仅在左下内容列展开，右侧（「…」列 + 右侧内边距）不绘制任何元素，让底层对话列表自然可见
                    androidx.compose.animation.AnimatedVisibility(
                        visible = assistantCandidatesExpanded,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .width(DrawerTrailingEndPadding + candidateContentWidth),
                        enter = expandVertically(
                            expandFrom = Alignment.Bottom,
                            animationSpec = tween(durationMillis = DRAWER_ASSISTANT_EXPAND_ANIM_MS),
                        ) + fadeIn(
                            animationSpec = tween(durationMillis = DRAWER_ASSISTANT_EXPAND_ANIM_MS),
                        ),
                        exit = shrinkVertically(
                            shrinkTowards = Alignment.Bottom,
                            animationSpec = tween(durationMillis = DRAWER_ASSISTANT_EXPAND_ANIM_MS),
                        ) + fadeOut(
                            animationSpec = tween(durationMillis = DRAWER_ASSISTANT_EXPAND_ANIM_MS),
                        ),
                    ) {
                        DrawerAssistantCandidatePanel(
                            settings = settings,
                            onClickCandidate = { assistant ->
                                assistantCandidatesExpanded = false
                                if (assistant.id == settings.assistantId || assistant.id == hermesBot?.id) {
                                    openBot()
                                } else {
                                    val updateJob = vm.updateSettings { it.copy(assistantId = assistant.id) }
                                    scope.launch {
                                        updateJob.join()
                                        val id = if (context.readBooleanPreference("create_new_conversation_on_start", true)) {
                                            Uuid.random()
                                        } else {
                                            repo.getConversationsOfAssistant(assistant.id)
                                                .first()
                                                .firstOrNull()
                                                ?.id ?: Uuid.random()
                                        }
                                        navigateToChatPage(navController, id)
                                    }
                                }
                            },
                            onSwitchAssistant = { assistant ->
                                assistantCandidatesExpanded = false
                                val updateJob = vm.updateSettings { it.copy(assistantId = assistant.id) }
                                scope.launch {
                                    updateJob.join()
                                    val id = if (context.readBooleanPreference("create_new_conversation_on_start", true)) {
                                        Uuid.random()
                                    } else {
                                        repo.getConversationsOfAssistant(assistant.id)
                                            .first()
                                            .firstOrNull()
                                            ?.id ?: Uuid.random()
                                    }
                                    navigateToChatPage(navController, id)
                                }
                            },
                            onOpenAssistantSettings = { assistant ->
                                assistantCandidatesExpanded = false
                                if (assistant.id != settings.assistantId) {
                                    vm.updateSettings { it.copy(assistantId = assistant.id) }
                                }
                                onCloseDrawer()
                                SettingPageNavigationHint.requestFocusModelServices()
                                navController.navigate(Screen.Setting)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(DrawerDefaults.modalContainerColor)
                                .clickable(
                                    interactionSource = null,
                                    indication = null,
                                    onClick = {},
                                )
                                .padding(start = DrawerTrailingEndPadding),
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(DRAWER_BOTTOM_BAR_SPACING),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = DrawerTrailingEndPadding),
                ) {
                    DrawerBottomAssistantPill(
                        settings = settings,
                        openingBot = openingHermes,
                        expanded = assistantCandidatesExpanded,
                        onToggleExpanded = { assistantCandidatesExpanded = !assistantCandidatesExpanded },
                        onOpenBot = {
                            assistantCandidatesExpanded = false
                            openBot()
                        },
                        modifier = Modifier.weight(1f),
                    )

                    DrawerAction(
                        icon = {
                            Icon(
                                HugeIcons.Settings03,
                                stringResource(R.string.settings),
                                modifier = Modifier.size(DrawerTrailingIconSize),
                            )
                        },
                        label = { Text(stringResource(R.string.settings)) },
                        onClick = {
                            assistantCandidatesExpanded = false
                            navController.navigate(Screen.Setting)
                        },
                    )
                }
            }
        }
    }

    if (permanent) {
        Surface(
            modifier = Modifier
                .width(drawerWidth)
                .fillMaxHeight(),
            shape = DrawerDefaults.shape,
            color = DrawerDefaults.modalContainerColor,
            contentColor = contentColorFor(DrawerDefaults.modalContainerColor),
            tonalElevation = DrawerDefaults.ModalDrawerElevation,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(DrawerDefaults.windowInsets),
            ) {
                drawerBody()
            }
        }
    } else {
        ModalDrawerSheet(
            modifier = Modifier
                .width(drawerWidth),
        ) {
            drawerBody()
        }
    }

    hermesBotErrorDetail?.let { errorDetail ->
        AlertDialog(
            onDismissRequest = { hermesBotErrorDetail = null },
            title = { Text(HERMES_BOT_NAME) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.chat_page_drawer_hermes_failed))
                    if (errorDetail.isNotBlank()) {
                        Text(
                            text = errorDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { openHermesBot() }) {
                    Text(stringResource(R.string.chat_page_notice_retry))
                }
            },
            dismissButton = {
                TextButton(onClick = { hermesBotErrorDetail = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            },
        )
    }

    // 昵称编辑对话框
    nicknameEditState.EditStateContent { nickname, onUpdate ->
        AlertDialog(
            onDismissRequest = {
                nicknameEditState.dismiss()
            },
            title = {
                Text(stringResource(R.string.chat_page_edit_nickname))
            },
            text = {
                OutlinedTextField(
                    value = nickname,
                    onValueChange = onUpdate,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.chat_page_nickname_placeholder)) }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        nicknameEditState.confirm()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        nicknameEditState.dismiss()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    // 问候语编辑对话框
    RikkaConfirmDialog(
        show = showGreetingDialog,
        title = stringResource(R.string.chat_page_edit_greeting),
        confirmText = stringResource(R.string.chat_page_save),
        dismissText = stringResource(R.string.chat_page_cancel),
        onConfirm = { saveGreeting() },
        onDismiss = { showGreetingDialog = false },
    ) {
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
        }
        OutlinedTextField(
            value = greetingInput,
            onValueChange = { newValue ->
                val truncated = truncateGreeting(newValue.text)
                greetingInput = if (truncated == newValue.text) {
                    newValue
                } else {
                    TextFieldValue(
                        text = truncated,
                        selection = TextRange(
                            newValue.selection.start.coerceAtMost(truncated.length),
                            newValue.selection.end.coerceAtMost(truncated.length),
                        ),
                    )
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.chat_page_greeting_placeholder)) },
            supportingText = {
                val count = greetingInput.text.codePointCount(0, greetingInput.text.length)
                Text("$count/$MAX_GREETING_LENGTH")
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { saveGreeting() }),
        )
    }

    // 移动到文件夹 Bottom Sheet
    if (showMoveToFolderSheet) {
        val doMove: (Uuid?) -> Unit = { folderId ->
            conversationToMoveFolder?.let { conversation ->
                drawerVm.moveConversationToFolder(conversation.id, folderId)
                scope.launch {
                    folderSheetState.hide()
                    showMoveToFolderSheet = false
                    conversationToMoveFolder = null
                    conversations.refresh()
                }
            }
        }
        ModalBottomSheet(
            onDismissRequest = {
                showMoveToFolderSheet = false
                conversationToMoveFolder = null
            },
            sheetState = folderSheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.chat_page_move_to_folder),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                // 移出文件夹（未归类）
                Surface(
                    onClick = { doMove(null) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = if (conversationToMoveFolder?.folderId == null) {
                        MaterialTheme.colorScheme.surfaceVariant
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(HugeIcons.Folder01, null)
                        Text(
                            text = stringResource(R.string.chat_page_remove_from_folder),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(folders) { folder ->
                        val isCurrent = folder.id == conversationToMoveFolder?.folderId
                        Surface(
                            onClick = { doMove(folder.id) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.surfaceVariant
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            tonalElevation = if (isCurrent) 2.dp else 0.dp
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(HugeIcons.Folder01, null)
                                Text(
                                    text = folder.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (useHermesProjects) {
        projectDialog?.let { dialog ->
            key(dialog) {
                HermesProjectActionDialog(
                    dialog = dialog,
                    pending = pendingProjectChange != null,
                    onDismiss = { projectDialog = null },
                    onSubmit = { submitProjectChange(it) },
                )
            }
        }
    }

    // 新建文件夹对话框
    if (showCreateFolderDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            title = { Text(stringResource(R.string.chat_page_create_folder)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.chat_page_folder_name)) }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        drawerVm.createFolder(name)
                        showCreateFolderDialog = false
                    },
                    enabled = name.isNotBlank()
                ) { Text(stringResource(R.string.chat_page_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFolderDialog = false }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    // 重命名文件夹对话框
    folderToRename?.let { folder ->
        var name by remember(folder.id) { mutableStateOf(folder.name) }
        AlertDialog(
            onDismissRequest = { folderToRename = null },
            title = { Text(stringResource(R.string.chat_page_rename_folder)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        drawerVm.renameFolder(folder.id, name)
                        folderToRename = null
                    },
                    enabled = name.isNotBlank()
                ) { Text(stringResource(R.string.chat_page_save)) }
            },
            dismissButton = {
                TextButton(onClick = { folderToRename = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    // 删除文件夹确认
    folderToDelete?.let { folder ->
        AlertDialog(
            onDismissRequest = { folderToDelete = null },
            title = { Text(stringResource(R.string.chat_page_delete_folder)) },
            text = { Text(stringResource(R.string.chat_page_delete_folder_confirm, folder.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (drawerVm.deleteFolder(folder.id)) {
                            folderToDelete = null
                            conversations.refresh()
                        } else {
                            toaster.show(context.getString(R.string.chat_page_delete_folder_generating), type = ToastType.Warning)
                        }
                    }
                ) { Text(stringResource(R.string.chat_page_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { folderToDelete = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    val foldersProject = hermesProjectsState.projects.firstOrNull { it.id == managingFoldersId }
    if (foldersProject != null && projectDialog == null) {
        AlertDialog(
            onDismissRequest = { managingFoldersId = null },
            title = { Text(foldersProject.name) },
            text = {
                GlobalLoadingOverlay(priority = 10)
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    HermesProjectFolders(
                        project = foldersProject,
                        pendingChange = pendingProjectChange,
                        onProjectDialog = { projectDialog = it },
                        onProjectChange = { submitProjectChange(it) },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { managingFoldersId = null }) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        )
    }

    sessionToArchive?.let { pending ->
        AlertDialog(
            onDismissRequest = { sessionToArchive = null },
            title = { Text(stringResource(R.string.chat_page_drawer_archive_chat_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.chat_page_drawer_archive_chat_confirm,
                        pending.title.ifBlank { stringResource(R.string.chat_page_new_message) },
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        sessionToArchive = null
                        drawerVm.updateHermesSessionFlags(
                            sessionId = pending.sessionId,
                            archived = true,
                            fallbackSummary = pending.fallbackSummary,
                        ) { error ->
                            toaster.show(error, type = ToastType.Error)
                        }
                    },
                ) {
                    Text(stringResource(R.string.chat_page_drawer_archive_chat))
                }
            },
            dismissButton = {
                TextButton(onClick = { sessionToArchive = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            },
        )
    }

    sessionToMove?.let { sessionId ->
        AlertDialog(
            onDismissRequest = { sessionToMove = null },
            title = { Text(stringResource(R.string.chat_page_hermes_project_move)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(hermesProjectsState.projects, key = { it.id }) { project ->
                        TextButton(onClick = {
                            sessionToMove = null
                            drawerVm.moveHermesSessionToProject(
                                sessionId, project, hermesProjectsState.providerId, hermesProjectsState.profileKey,
                            ) { toaster.show(it, type = ToastType.Error) }
                        }) {
                            Text(project.name)
                        }
                    }
                    if (hermesProjectsState.projects.isEmpty()) {
                        item { Text(stringResource(R.string.chat_page_hermes_project_no_move_targets)) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { sessionToMove = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            },
        )
    }
}

private fun truncateGreeting(text: String, maxLength: Int = MAX_GREETING_LENGTH): String {
    val singleLine = text.replace('\r', ' ').replace('\n', ' ')
    if (singleLine.codePointCount(0, singleLine.length) <= maxLength) {
        return singleLine
    }
    val endIndex = singleLine.offsetByCodePoints(0, maxLength)
    return singleLine.substring(0, endIndex)
}

private fun normalizeGreeting(raw: String): String {
    val trimmed = raw.replace('\r', ' ').replace('\n', ' ').trim()
    if (trimmed.isEmpty()) return DEFAULT_USER_GREETING
    return truncateGreeting(trimmed)
}

@Composable
private fun DrawerActions(navController: Navigator) {
    Column {
        // 媒体创作入口
        DrawerEntry(
            icon = HugeIcons.ImageToVideo,
            text = stringResource(R.string.media_creation_title),
            onClick = { navController.navigate(Screen.MediaCreationSessions) },
        )

        DrawerEntry(
            icon = HugeIcons.Clock01,
            text = stringResource(R.string.hermes_cron_page_title),
            onClick = { navController.navigate(Screen.HermesCron) },
        )
    }
}

@Composable
private fun DrawerEntry(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(ChatTopBarButtonSize), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(ChatTopBarIconSize),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

// 后台正在整理当前助手的记忆，点开是记忆页
@Composable
private fun MemoryDreamingEntry(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(ChatTopBarButtonSize), contentAlignment = Alignment.Center) {
                ContainedLoadingIndicator(modifier = Modifier.size(ChatTopBarIconSize))
            }
            Text(
                text = stringResource(R.string.memory_dreaming),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun DrawerAction(
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
    label: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = CircleShape,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Tooltip(
            tooltip = {
                label()
            }
        ) {
            Box(
                modifier = Modifier.size(DrawerTrailingButtonSize),
                contentAlignment = Alignment.Center,
            ) {
                icon()
            }
        }
    }
}

@Composable
private fun HermesProjectsErrorBanner(
    onRefresh: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.chat_page_hermes_projects_load_failed),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRefresh) {
                Text(stringResource(R.string.chat_page_notice_retry))
            }
        }
    }
}

private fun LazyListScope.hermesProjectItems(
    state: HermesProjectsUiState,
    sessions: Map<String, HermesProjectSessionsUiState>,
    expansion: Map<String, Boolean>,
    archivedIds: Set<String>,
    pendingChange: HermesProjectChange?,
    creatingProjectId: String?,
    onProjectDialog: (HermesProjectDialog) -> Unit,
    onProjectChange: (HermesProjectChange) -> Unit,
    onManageFolders: (HermesProjectGroup) -> Unit,
    onExpand: (String, Boolean) -> Unit,
    onLoad: (String, Boolean) -> Unit,
    onCreateChat: (HermesProjectGroup) -> Unit,
    onRefresh: () -> Unit,
    sessionRow: @Composable (HermesProjectSession, Modifier) -> Unit,
) {
    if (!state.loading && (state.isStale || state.errorMessage != null)) {
        item(key = "projects_error") { HermesProjectsErrorBanner(onRefresh) }
    }
    state.projects.forEach { project ->
        val expanded = expansion[project.id] ?: (project.id == state.activeProjectId)
        item(key = "project:${project.id}") {
            LaunchedEffect(expanded, state.providerId, state.profileKey, project.id) {
                if (expanded) onLoad(project.id, false)
            }
            HermesProjectContainer(modifier = Modifier.animateItem()) {
                HermesProjectHeader(
                    project = project,
                    isActive = project.id == state.activeProjectId,
                    pendingChange = pendingChange,
                    expanded = expanded,
                    onOpenProject = { onExpand(project.id, !expanded) },
                    onCreateChat = { onCreateChat(project) },
                    creatingProjectId = creatingProjectId,
                    onProjectDialog = onProjectDialog,
                    onProjectChange = onProjectChange,
                    onManageFolders = { onManageFolders(project) },
                )
                if (expanded) {
                    val loaded = sessions[project.id]
                    val rows = (loaded?.sessions ?: project.previewSessions).filterNot { it.id in archivedIds }
                    rows.forEach { session ->
                        key(session.id) {
                            sessionRow(session, Modifier)
                        }
                    }
                    if (loaded?.errorMessage != null) {
                        TextButton(
                            onClick = { onLoad(project.id, true) },
                            modifier = Modifier.padding(start = 12.dp),
                        ) {
                            Text(stringResource(R.string.chat_page_hermes_project_sessions_retry))
                        }
                    }
                }
            }
        }
    }

    if (state.archivedProjects.isNotEmpty()) {
        item(key = "archived_projects") {
            var expanded by remember { mutableStateOf(false) }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HermesProjectDisclosure(
                    title = R.string.chat_page_hermes_project_archived,
                    expanded = expanded,
                    onClick = { expanded = !expanded },
                    modifier = Modifier.padding(horizontal = DrawerContainerOuterPadding),
                )
                if (expanded) {
                    state.archivedProjects.forEach { project ->
                        key(project.id) {
                            HermesProjectContainer {
                                HermesProjectHeader(
                                    project = project,
                                    isActive = false,
                                    pendingChange = pendingChange,
                                    expanded = false,
                                    onOpenProject = null,
                                    onCreateChat = null,
                                    creatingProjectId = creatingProjectId,
                                    onProjectDialog = onProjectDialog,
                                    onProjectChange = onProjectChange,
                                    onManageFolders = null,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HermesProjectContainer(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = DrawerContainerOuterPadding),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = DrawerContainerInnerPadding, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            content = content,
        )
    }
}

private enum class HermesProjectAction(val label: Int) {
    Create(R.string.chat_page_hermes_projects_create),
    Rename(R.string.common_rename),
    Description(R.string.chat_page_hermes_project_edit_description),
    Archive(R.string.chat_page_hermes_project_archive),
    Delete(R.string.common_delete),
    AddFolder(R.string.chat_page_hermes_project_add_folder),
    RemoveFolder(R.string.chat_page_hermes_project_remove_folder),
}

private data class HermesProjectDialog(
    val action: HermesProjectAction,
    val project: HermesProjectGroup? = null,
    val path: String? = null,
)

@Composable
private fun HermesProjectHeader(
    project: HermesProjectGroup,
    isActive: Boolean,
    pendingChange: HermesProjectChange?,
    expanded: Boolean,
    onOpenProject: (() -> Unit)?,
    onCreateChat: (() -> Unit)?,
    creatingProjectId: String?,
    onProjectDialog: (HermesProjectDialog) -> Unit,
    onProjectChange: (HermesProjectChange) -> Unit,
    onManageFolders: (() -> Unit)?,
) {
    val focusManager = LocalFocusManager.current
    var menuOpen by remember { mutableStateOf(false) }
    val busy = pendingChange?.projectId == project.id
    val canManage = !project.isAuto && pendingChange == null
    val canOpenMenu = canManage || (onCreateChat != null && pendingChange == null)
    val projectColor = MaterialTheme.colorScheme.primary

    fun showDialog(action: HermesProjectAction) {
        menuOpen = false
        onProjectDialog(HermesProjectDialog(action, project))
    }

    val arrowRotation by animateFloatAsState(if (expanded) 0f else -90f, label = "project disclosure")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = DrawerTrailingButtonSize),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = DrawerTrailingButtonSize)
                .clip(MaterialTheme.shapes.medium)
                .combinedClickable(
                    interactionSource = null,
                    indication = ripple(color = projectColor),
                    enabled = !busy && (onOpenProject != null || canOpenMenu),
                    onClickLabel = if (onOpenProject != null) stringResource(
                        if (expanded) R.string.chat_page_drawer_collapse_project else R.string.chat_page_drawer_expand_project,
                    ) else null,
                    onClick = { if (onOpenProject != null) onOpenProject() else menuOpen = true },
                    onLongClick = if (canOpenMenu) {
                        {
                            focusManager.clearFocus(force = true)
                            menuOpen = true
                        }
                    } else null,
                )
                .padding(start = 12.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = project.name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = projectColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (onOpenProject != null) {
                Icon(
                    imageVector = HugeIcons.ArrowDown01,
                    contentDescription = null,
                    modifier = Modifier
                        .size(DrawerTrailingIconSize)
                        .rotate(arrowRotation),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Box {
            IconButton(
                onClick = {
                    focusManager.clearFocus(force = true)
                    menuOpen = true
                },
                enabled = canOpenMenu && creatingProjectId != project.id,
                modifier = Modifier.size(DrawerTrailingButtonSize),
                colors = IconButtonDefaults.iconButtonColors(
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            ) {
                Icon(
                    imageVector = HugeIcons.MoreHorizontal,
                    contentDescription = stringResource(R.string.chat_page_drawer_project_menu),
                    modifier = Modifier.size(DrawerTrailingIconSize),
                )
            }
            DropdownMenu(expanded = menuOpen && canOpenMenu, onDismissRequest = { menuOpen = false }) {
                if (project.archived) {
                    HermesProjectMenuItem(R.string.chat_page_hermes_project_restore, HugeIcons.Refresh01) {
                        menuOpen = false
                        onProjectChange(HermesProjectChange.Archive(project.id, restore = true))
                    }
                } else {
                    if (canManage) {
                        HermesProjectMenuItem(HermesProjectAction.Rename.label, HugeIcons.PencilEdit01) {
                            showDialog(HermesProjectAction.Rename)
                        }
                    }
                    if (onCreateChat != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_page_drawer_new_chat)) },
                            leadingIcon = { Icon(HugeIcons.MessageAdd01, contentDescription = null) },
                            enabled = creatingProjectId == null,
                            onClick = {
                                menuOpen = false
                                onCreateChat()
                            },
                        )
                    }
                }
                if (!project.archived && canManage) {
                    HermesProjectMenuItem(HermesProjectAction.Description.label, HugeIcons.PencilEdit01) {
                        showDialog(HermesProjectAction.Description)
                    }
                    val activeLabel = if (isActive) {
                        R.string.chat_page_hermes_project_clear_active
                    } else {
                        R.string.chat_page_hermes_project_set_active
                    }
                    HermesProjectMenuItem(activeLabel, HugeIcons.Tick01) {
                        menuOpen = false
                        onProjectChange(HermesProjectChange.SetActive(project.id, clear = isActive))
                    }
                    if (onManageFolders != null) {
                        HermesProjectMenuItem(R.string.chat_page_hermes_project_folders, HugeIcons.Folder01) {
                            menuOpen = false
                            onManageFolders()
                        }
                    }
                    HermesProjectMenuItem(HermesProjectAction.Archive.label, HugeIcons.Clock01) {
                        showDialog(HermesProjectAction.Archive)
                    }
                }
                if (canManage) {
                    HermesProjectMenuItem(HermesProjectAction.Delete.label, HugeIcons.Delete01) {
                        showDialog(HermesProjectAction.Delete)
                    }
                }
            }
        }
    }
}

@Composable
private fun HermesProjectMenuItem(label: Int, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        leadingIcon = { Icon(icon, contentDescription = null) },
        onClick = onClick,
    )
}

@Composable
private fun HermesProjectDisclosure(
    title: Int,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = DrawerTrailingButtonSize)
                .padding(start = 12.dp, end = DrawerContainerInnerPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Box(
                modifier = Modifier.size(DrawerTrailingButtonSize),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (expanded) HugeIcons.ArrowDown01 else HugeIcons.ArrowRight01,
                    contentDescription = null,
                    modifier = Modifier.size(DrawerTrailingIconSize),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun HermesProjectFolders(
    project: HermesProjectGroup,
    pendingChange: HermesProjectChange?,
    onProjectDialog: (HermesProjectDialog) -> Unit,
    onProjectChange: (HermesProjectChange) -> Unit,
) {
    var expanded by remember { mutableStateOf(true) }
    val folders = project.folders
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        HermesProjectDisclosure(
            title = R.string.chat_page_hermes_project_folders,
            expanded = expanded,
            onClick = { expanded = !expanded },
        )
        if (expanded) {
            CardGroup {
                if (folders.isNullOrEmpty()) {
                    item {
                        Text(stringResource(
                            if (folders == null) R.string.chat_page_hermes_project_unknown
                            else R.string.chat_page_hermes_project_folders_empty,
                        ))
                    }
                }
                folders.orEmpty().forEach { folder ->
                    val path = folder.path
                    val showPath = folder.label != null
                    val primary = folder.isPrimary == true
                    item(
                        supportingContent = if (showPath || folder.isPrimary != false) {
                            {
                                Column {
                                    if (showPath) {
                                        Text(path ?: stringResource(R.string.chat_page_hermes_project_unknown))
                                    }
                                    if (primary) {
                                        Text(
                                            text = stringResource(R.string.chat_page_hermes_project_primary_folder),
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    } else if (folder.isPrimary == null && path != null) {
                                        Text(stringResource(R.string.chat_page_hermes_project_unknown))
                                    }
                                }
                            }
                        } else null,
                        trailingContent = if (path != null) {
                            {
                                HermesProjectFolderMenu(project, folder, path, pendingChange, onProjectDialog, onProjectChange)
                            }
                        } else null,
                    ) {
                        Text(folder.label ?: path ?: stringResource(R.string.chat_page_hermes_project_unknown))
                    }
                }
                item(
                    onClick = if (pendingChange == null) {
                        { onProjectDialog(HermesProjectDialog(HermesProjectAction.AddFolder, project)) }
                    } else null,
                    leadingContent = { Icon(HugeIcons.Add01, contentDescription = null) },
                ) {
                    Text(stringResource(HermesProjectAction.AddFolder.label))
                }
            }
        }
    }
}

@Composable
private fun HermesProjectFolderMenu(
    project: HermesProjectGroup,
    folder: HermesProjectFolder,
    path: String,
    pendingChange: HermesProjectChange?,
    onProjectDialog: (HermesProjectDialog) -> Unit,
    onProjectChange: (HermesProjectChange) -> Unit,
) {
    var menuOpen by remember(path) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menuOpen = true }, enabled = pendingChange == null) {
            Icon(HugeIcons.MoreVertical, stringResource(R.string.chat_page_hermes_project_folder_actions))
        }
        DropdownMenu(expanded = menuOpen && pendingChange == null, onDismissRequest = { menuOpen = false }) {
            if (folder.isPrimary != true) {
                HermesProjectMenuItem(R.string.chat_page_hermes_project_set_primary, HugeIcons.Tick01) {
                    menuOpen = false
                    onProjectChange(HermesProjectChange.FolderChange.SetPrimary(project.id, path))
                }
            }
            HermesProjectMenuItem(HermesProjectAction.RemoveFolder.label, HugeIcons.Delete01) {
                menuOpen = false
                onProjectDialog(HermesProjectDialog(HermesProjectAction.RemoveFolder, project, path))
            }
        }
    }
}

@Composable
private fun HermesProjectActionDialog(
    dialog: HermesProjectDialog,
    pending: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (HermesProjectChange) -> Unit,
) {
    val action = dialog.action
    val project = dialog.project
    val id = project?.id.orEmpty()
    val editsName = action == HermesProjectAction.Create || action == HermesProjectAction.Rename
    val focusRequester = remember { FocusRequester() }
    var name by remember { mutableStateOf(project?.name.orEmpty()) }
    var description by remember { mutableStateOf(project?.description.orEmpty()) }
    var path by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var advanced by remember { mutableStateOf(false) }
    var useAfterCreate by remember { mutableStateOf(true) }
    val trimmedPath = path.trim()
    val invalidPath = trimmedPath.isNotEmpty() && (!trimmedPath.startsWith('/') || '\u0000' in trimmedPath)
    val enabled = !pending && !invalidPath && when (action) {
        HermesProjectAction.Create, HermesProjectAction.Rename -> name.isNotBlank()
        HermesProjectAction.AddFolder -> trimmedPath.isNotEmpty()
        else -> true
    }

    fun submit() {
        if (!enabled) return
        val change = when (action) {
            HermesProjectAction.Create -> HermesProjectChange.Create(
                name.trim(),
                trimmedPath.takeIf { it.isNotEmpty() },
                description.trim().takeIf { it.isNotEmpty() },
                useAfterCreate,
            )
            HermesProjectAction.Rename -> HermesProjectChange.Update(id, name = name.trim())
            HermesProjectAction.Description -> HermesProjectChange.Update(id, description = description.trim())
            HermesProjectAction.Archive -> HermesProjectChange.Archive(id)
            HermesProjectAction.Delete -> HermesProjectChange.Delete(id)
            HermesProjectAction.AddFolder -> HermesProjectChange.FolderChange.Add(
                id, trimmedPath, label.trim().takeIf { it.isNotEmpty() },
            )
            HermesProjectAction.RemoveFolder -> HermesProjectChange.FolderChange.Remove(id, requireNotNull(dialog.path))
        }
        onSubmit(change)
    }

    val confirmLabel = when (action) {
        HermesProjectAction.Create -> R.string.chat_page_hermes_project_create_confirm
        HermesProjectAction.Rename, HermesProjectAction.Description -> R.string.common_save
        else -> action.label
    }
    AlertDialog(
        onDismissRequest = { if (!pending) onDismiss() },
        title = { Text(stringResource(action.label)) },
        text = {
            GlobalLoadingOverlay(priority = 10)
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (editsName) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.chat_page_hermes_project_name_placeholder)) },
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                        enabled = !pending,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                    )
                    LaunchedEffect(focusRequester) { focusRequester.requestFocus() }
                }
                if (action == HermesProjectAction.Create) {
                    HermesProjectDisclosure(
                        title = R.string.chat_page_hermes_project_advanced,
                        expanded = advanced,
                        onClick = { advanced = !advanced },
                        enabled = !pending,
                    )
                }
                if ((action == HermesProjectAction.Create && advanced) || action == HermesProjectAction.AddFolder) {
                    val pathLabel = if (action == HermesProjectAction.Create) R.string.chat_page_hermes_project_primary_path
                    else R.string.chat_page_hermes_project_folder_path
                    OutlinedTextField(
                        value = path,
                        onValueChange = { path = it },
                        label = { Text(stringResource(pathLabel)) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !pending,
                        singleLine = true,
                        isError = invalidPath,
                        supportingText = if (invalidPath) {
                            { Text(stringResource(R.string.chat_page_hermes_project_invalid_path)) }
                        } else null,
                    )
                }
                if ((action == HermesProjectAction.Create && advanced) || action == HermesProjectAction.Description) {
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text(stringResource(R.string.chat_page_hermes_project_description)) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !pending,
                    )
                }
                if (action == HermesProjectAction.Create && advanced) {
                    Row(
                        modifier = Modifier.fillMaxWidth().toggleable(
                            value = useAfterCreate,
                            enabled = !pending,
                            role = Role.Checkbox,
                            onValueChange = { useAfterCreate = it },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Checkbox(checked = useAfterCreate, onCheckedChange = null, enabled = !pending)
                        Text(stringResource(R.string.chat_page_hermes_project_use_after_create))
                    }
                }
                when (action) {
                    HermesProjectAction.AddFolder -> OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text(stringResource(R.string.chat_page_hermes_project_folder_label)) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !pending,
                        singleLine = true,
                    )
                    HermesProjectAction.Archive -> Text(
                        stringResource(R.string.chat_page_hermes_project_archive_message, project?.name.orEmpty()),
                    )
                    HermesProjectAction.Delete -> Text(
                        stringResource(R.string.chat_page_hermes_project_delete_message, project?.name.orEmpty()),
                    )
                    HermesProjectAction.RemoveFolder -> Text(
                        stringResource(R.string.chat_page_hermes_project_remove_folder_message, dialog.path.orEmpty()),
                    )
                    else -> Unit
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { submit() }, enabled = enabled) {
                Text(stringResource(confirmLabel))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !pending) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
private fun ProjectSwitcher(
    folders: List<Folder>,
    selectedFolderId: Uuid?,
    onSelect: (Uuid?) -> Unit,
    onCreateFolder: () -> Unit,
    onNewChat: () -> Unit,
    onRename: (Folder) -> Unit,
    onDelete: (Folder) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    // 重命名/删除挂在这里，不再单独留一条横向项目栏
    var actionTarget by remember { mutableStateOf<Folder?>(null) }
    val selectedFolder = remember(folders, selectedFolderId) {
        folders.firstOrNull { it.id == selectedFolderId }
    }
    val defaultLabel = stringResource(R.string.chat_page_folder_default)
    val currentLabel = selectedFolder?.name ?: defaultLabel

    Box(modifier = modifier) {
        Surface(
            onClick = { expanded = true },
            shape = CircleShape,
            color = if (selectedFolder != null) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
            contentColor = if (selectedFolder != null) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = DrawerTrailingButtonSize)
                    .padding(start = 12.dp, end = DrawerContainerInnerPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Folder01,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = currentLabel,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier.size(DrawerTrailingButtonSize),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = HugeIcons.ArrowDown01,
                        contentDescription = "切换项目",
                        modifier = Modifier.size(DrawerTrailingIconSize),
                    )
                }
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuItem(
                text = { Text("$defaultLabel（默认项目）") },
                leadingIcon = { Icon(HugeIcons.Folder01, null, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (selectedFolderId == null) {
                        Icon(HugeIcons.Tick01, null, modifier = Modifier.size(18.dp))
                    }
                },
                onClick = {
                    expanded = false
                    onSelect(null)
                },
            )
            folders.forEach { folder ->
                Box {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DropdownMenuItem(
                            modifier = Modifier.weight(1f),
                            text = {
                                Text(
                                    text = folder.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingIcon = { Icon(HugeIcons.Folder01, null, modifier = Modifier.size(18.dp)) },
                            trailingIcon = {
                                if (selectedFolderId == folder.id) {
                                    Icon(HugeIcons.Tick01, null, modifier = Modifier.size(18.dp))
                                }
                            },
                            onClick = {
                                expanded = false
                                onSelect(folder.id)
                            },
                        )
                        // 重命名/删除：原来的横向项目栏删掉后，收进这个菜单里，仍只有项目选择器一个入口
                        IconButton(
                            onClick = { actionTarget = folder },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.MoreVertical,
                                contentDescription = stringResource(R.string.chat_page_folder_actions),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = actionTarget?.id == folder.id,
                        onDismissRequest = { actionTarget = null },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_page_rename)) },
                            leadingIcon = { Icon(HugeIcons.PencilEdit01, null) },
                            onClick = {
                                actionTarget = null
                                expanded = false
                                onRename(folder)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_page_delete)) },
                            leadingIcon = { Icon(HugeIcons.Delete01, null) },
                            onClick = {
                                actionTarget = null
                                expanded = false
                                onDelete(folder)
                            },
                        )
                    }
                }
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_page_create_folder)) },
                leadingIcon = { Icon(HugeIcons.FolderAdd, null, modifier = Modifier.size(18.dp)) },
                onClick = {
                    expanded = false
                    onCreateFolder()
                },
            )
            DropdownMenuItem(
                text = { Text("新建聊天") },
                leadingIcon = { Icon(HugeIcons.MessageAdd01, null, modifier = Modifier.size(18.dp)) },
                onClick = {
                    expanded = false
                    onNewChat()
                },
            )
        }
    }
}

@Composable
private fun DrawerAssistantCandidatePanel(
    settings: Settings,
    onClickCandidate: (Assistant) -> Unit,
    onSwitchAssistant: (Assistant) -> Unit,
    onOpenAssistantSettings: (Assistant) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dedupedSettings = remember(settings) { dedupeHermesProfileAssistants(settings).settings }
    val assistants = dedupedSettings.assistants
    val currentAssistant = remember(dedupedSettings) { dedupedSettings.getCurrentAssistant() }
    val defaultAssistantName = stringResource(R.string.assistant_page_default_assistant)

    fun displayNameOf(assistant: Assistant): String {
        val target = dedupedSettings.resolveHermesTarget(assistant)
        val fallbackBotTitle = if (target != null && target.profileName == null) HERMES_BOT_NAME else null
        return resolveAssistantDisplayName(
            assistant = assistant,
            fallbackDefaultName = defaultAssistantName,
            profileBotTitle = fallbackBotTitle,
        )
    }

    // 与抽屉同底色、无卡片/无阴影，宽度由外部约束在内容列内，高度严格等于 候选行数 × 44dp + 4dp 上下内边距（>3 项封顶 132dp 并内部滚动）
    Column(modifier = modifier) {
        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
        )
        val scrollable = assistants.size > DRAWER_ASSISTANT_CANDIDATE_MAX_VISIBLE_ROWS
        val listModifier = if (scrollable) {
            Modifier
                .fillMaxWidth()
                .padding(vertical = DRAWER_ASSISTANT_CANDIDATE_VERTICAL_PADDING)
                .height(DRAWER_ASSISTANT_CANDIDATE_MAX_HEIGHT)
                .verticalScroll(rememberScrollState())
        } else {
            Modifier
                .fillMaxWidth()
                .padding(vertical = DRAWER_ASSISTANT_CANDIDATE_VERTICAL_PADDING)
        }
        Column(modifier = listModifier) {
            assistants.forEach { assistant ->
                val selected = assistant.id == currentAssistant.id
                val itemDisplayName = displayNameOf(assistant)
                var menuExpanded by remember(assistant.id) { mutableStateOf(false) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DRAWER_ASSISTANT_CANDIDATE_ROW_HEIGHT)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable { onClickCandidate(assistant) }
                        .padding(start = 8.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // 选中态以行首 6dp 主色圆点 + 主色加粗名称表达，不再显示 ✓
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .then(
                                if (selected) {
                                    Modifier.background(MaterialTheme.colorScheme.primary)
                                } else {
                                    Modifier
                                },
                            ),
                    )
                    UIAvatar(
                        name = itemDisplayName,
                        value = assistant.avatar,
                        shape = CircleShape,
                        modifier = Modifier.size(26.dp),
                        onClick = { onClickCandidate(assistant) },
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = itemDisplayName,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else null,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        assistant.hermesProfileName?.takeIf { it.isNotBlank() }?.let { profileName ->
                            Text(
                                text = profileName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.size(40.dp),
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        ) {
                            Icon(
                                imageVector = HugeIcons.MoreVertical,
                                contentDescription = stringResource(R.string.setting_page_model_and_services),
                                modifier = Modifier.size(DrawerTrailingIconSize),
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.edit)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = HugeIcons.Edit03,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onOpenAssistantSettings(assistant)
                                },
                            )
                            if (!selected) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.setting_page_assistant_switch)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = HugeIcons.ArrowRight01,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onSwitchAssistant(assistant)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerBottomAssistantPill(
    settings: Settings,
    openingBot: Boolean,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onOpenBot: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dedupedSettings = remember(settings) { dedupeHermesProfileAssistants(settings).settings }
    val currentAssistant = remember(dedupedSettings) { dedupedSettings.getCurrentAssistant() }
    val defaultAssistantName = stringResource(R.string.assistant_page_default_assistant)
    val target = dedupedSettings.resolveHermesTarget(currentAssistant)
    val fallbackBotTitle = if (target != null && target.profileName == null) HERMES_BOT_NAME else null
    val currentDisplayName = resolveAssistantDisplayName(
        assistant = currentAssistant,
        fallbackDefaultName = defaultAssistantName,
        profileBotTitle = fallbackBotTitle,
    )

    Surface(
        modifier = modifier.height(52.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(
                        enabled = !openingBot,
                        onClick = onOpenBot,
                    )
                    .padding(start = 10.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Crossfade(
                    targetState = currentDisplayName to currentAssistant.avatar,
                    animationSpec = tween(durationMillis = DRAWER_ASSISTANT_EXPAND_ANIM_MS),
                    label = "drawerAssistantAvatar",
                ) { (avatarName, avatarValue) ->
                    UIAvatar(
                        name = avatarName,
                        value = avatarValue,
                        shape = CircleShape,
                        modifier = Modifier.size(32.dp),
                        onClick = if (!openingBot) onOpenBot else null,
                    )
                }
                Crossfade(
                    targetState = currentDisplayName,
                    animationSpec = tween(durationMillis = DRAWER_ASSISTANT_EXPAND_ANIM_MS),
                    label = "drawerAssistantName",
                ) { name ->
                    Text(
                        text = name,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(width = 44.dp, height = 52.dp)
                    .clickable(onClick = onToggleExpanded),
                contentAlignment = Alignment.Center,
            ) {
                val arrowRotation by animateFloatAsState(
                    targetValue = if (expanded) 0f else 180f,
                    animationSpec = tween(durationMillis = DRAWER_ASSISTANT_EXPAND_ANIM_MS),
                    label = "drawerAssistantArrow",
                )
                Icon(
                    imageVector = HugeIcons.ArrowDown01,
                    contentDescription = stringResource(R.string.chat_page_drawer_switch_assistant),
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(arrowRotation),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
