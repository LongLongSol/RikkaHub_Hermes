package me.rerere.rikkahub.ui.pages.chat

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.FolderAdd
import me.rerere.hugeicons.stroke.ImageToVideo
import me.rerere.hugeicons.stroke.MessageAdd01
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Refresh01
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
import me.rerere.rikkahub.data.hermes.resolveHermesTarget
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Folder
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.ui.components.ai.DrawerAssistantSwitch
import me.rerere.rikkahub.ui.components.ui.BackupReminderCard
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.Greeting
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.components.ui.UpdateCard
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.ui.toast.ToastType
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.readBooleanPreference
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.modifier.onClick
import me.rerere.rikkahub.ui.theme.extendColors
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.rikkahub.utils.toDp
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.components.Tooltip
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import kotlin.math.roundToInt
import kotlin.uuid.Uuid

private const val HERMES_BOT_NAME = "珑"
private const val MAX_GREETING_LENGTH = 24

@Composable
fun ChatDrawerContent(
    navController: Navigator,
    vm: ChatVM,
    settings: Settings,
    current: Conversation,
    drawerWidth: Dp = 300.dp,
    permanent: Boolean = false,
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
    val openedHermesProject by drawerVm.openedHermesProject.collectAsStateWithLifecycle()
    val inlineSearchState by drawerVm.inlineSearchState.collectAsStateWithLifecycle()
    var drawerLeftPx by remember { mutableIntStateOf(0) }

    DisposableEffect(Unit) {
        onDispose {
            drawerVm.collapseInlineSearch()
        }
    }

    LaunchedEffect(drawerLeftPx, inlineSearchState.expanded, permanent) {
        if (!permanent && inlineSearchState.expanded && drawerLeftPx < -32) {
            drawerVm.collapseInlineSearch()
        }
    }

    fun openInlineSearchResult(item: InlineSearchResultItem) {
        drawerVm.collapseInlineSearch()
        drawerVm.openInlineSearchResult(item) { conversationId, nodeId ->
            if (!permanent) {
                onCloseDrawer()
            }
            navigateToChatPage(navController, chatId = conversationId, nodeId = nodeId)
        }
    }
    val useHermesProjects = isHermesAssistant && !hermesProjectsState.unsupported
    val pendingProjectChange by drawerVm.pendingProjectChange.collectAsStateWithLifecycle()
    val hasHermesProjects = useHermesProjects &&
        (hermesProjectsState.projects.isNotEmpty() || hermesProjectsState.archivedProjects.isNotEmpty())
    val hasHermesProjectsErrorOnly = useHermesProjects &&
        hermesProjectsState.projects.isEmpty() &&
        !hermesProjectsState.loading &&
        hermesProjectsState.errorMessage != null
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

    // 移动对话状态
    var showMoveToAssistantSheet by remember { mutableStateOf(false) }
    var conversationToMove by remember { mutableStateOf<Conversation?>(null) }
    val bottomSheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)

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
        ?: namedBots.firstOrNull()
    var openingHermes by remember { mutableStateOf(false) }
    var showHermesBotError by remember { mutableStateOf(false) }

    fun openHermesBot() {
        if (openingHermes) return
        openingHermes = true
        showHermesBotError = false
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
                Log.w("ChatDrawer", "Could not open Hermes Bot Chat", e)
                showHermesBotError = true
            } finally {
                progress.dismiss()
                openingHermes = false
            }
        }
    }

    fun openHermesProjectSession(session: HermesProjectSession) {
        scope.launch {
            try {
                val convId = drawerVm.openHermesProjectSession(session)
                if (convId != null) {
                    onCloseDrawer()
                    navigateToChatPage(navController, convId)
                } else {
                    toaster.show(
                        context.getString(R.string.chat_page_hermes_project_open_failed),
                        type = ToastType.Error,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ChatDrawer", "Could not open Hermes project session ${session.id}", e)
                toaster.show(
                    context.getString(R.string.chat_page_hermes_project_open_failed),
                    type = ToastType.Error,
                )
            }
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

    // 只有极矮的容器（横屏手机、手表）才让顶部跟随列表滚动；分屏/折叠小窗保持固定
    val windowHeight = LocalWindowInfo.current.containerDpSize.height
    val scrollableHeader = windowHeight < 480.dp

    // 抽屉顶部：更新/备份提醒、用户信息、常用入口和文件夹栏
    val drawerHeader: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (updateChecksEnabled && !BuildConfig.IS_PLAY_STORE) {
                UpdateCard(vm)
            }

            BackupReminderCard(
                settings = settings,
                onClick = { navController.navigate(Screen.Backup) },
            )

            // 用户头像和昵称自定义区域
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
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
                    modifier = Modifier.size(50.dp),
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = settings.displaySetting.userNickname.ifBlank { stringResource(R.string.user_default_name) },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable {
                                nicknameEditState.open(settings.displaySetting.userNickname)
                            }
                        )

                        Icon(
                            imageVector = HugeIcons.PencilEdit01,
                            contentDescription = "Edit",
                            modifier = Modifier
                                .onClick {
                                    nicknameEditState.open(settings.displaySetting.userNickname)
                                }
                                .size(LocalTextStyle.current.fontSize.toDp())
                        )
                    }
                    Greeting(
                        text = settings.displaySetting.userGreeting,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                onClickLabel = stringResource(R.string.chat_page_edit_greeting),
                                onClick = { openGreetingDialog() },
                            ),
                    )
                }
            }

            DrawerActions(navController = navController)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (useHermesProjects) {
                    HermesProjectSwitcher(
                        projects = hermesProjectsState.projects,
                        activeProjectId = hermesProjectsState.activeProjectId,
                        openedProject = openedHermesProject?.project,
                        loading = hermesProjectsState.loading,
                        writePending = pendingProjectChange != null,
                        onSelectAll = {
                            drawerVm.closeHermesProject()
                            scope.launch { conversationListState.scrollToItem(0) }
                        },
                        onSelectProject = { project ->
                            drawerVm.openHermesProject(project)
                        },
                        onCreateProject = { openCreateHermesProjectDialog() },
                        onNewChat = { navigateToChatPage(navController) },
                        modifier = Modifier.weight(1f),
                    )
                } else {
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
                        modifier = Modifier.weight(1f),
                    )
                }

                ChatSearchInlineTrigger(
                    state = inlineSearchState,
                    drawerWidth = drawerWidth,
                    permanent = permanent,
                    drawerLeftPx = drawerLeftPx,
                    onExpand = drawerVm::expandInlineSearch,
                    onCollapse = drawerVm::collapseInlineSearch,
                    onQueryChange = drawerVm::onInlineSearchQueryChange,
                    onSelectResult = { openInlineSearchResult(it) },
                    onSearchImmediate = drawerVm::searchInlineImmediately,
                    modifier = Modifier.padding(end = 4.dp),
                )
            }

        }
    }

    val drawerBody: @Composable () -> Unit = {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!scrollableHeader) {
                drawerHeader()
            }

            if (isHermesAssistant && (hermesSyncing || hermesSyncError != null)) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (hermesSyncError != null) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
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
                        if (hermesSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                            )
                        }
                        Text(
                            text = hermesSyncError ?: "正在同步 Hermes 会话…",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hermesSyncError != null) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (hermesSyncError != null && !hermesSyncing) {
                            TextButton(onClick = { drawerVm.refreshHermes(includeProfiles = true) }) {
                                Text("重试")
                            }
                        }
                    }
                }
            }

            val openedProject = openedHermesProject
            if (hasHermesProjects && openedProject != null) {
                HermesProjectSessionsPanel(
                    state = openedProject,
                    pendingChange = pendingProjectChange,
                    onProjectDialog = { projectDialog = it },
                    onProjectChange = { submitProjectChange(it) },
                    currentConversationId = current.id,
                    conversationJobs = conversationJobs.keys,
                    resolveConversationId = { drawerVm.resolveHermesProjectSessionConversationId(it) },
                    header = if (scrollableHeader) drawerHeader else null,
                    onBack = { drawerVm.closeHermesProject() },
                    onRefresh = { drawerVm.openHermesProject(openedProject.project, force = true) },
                    onOpenSession = { openHermesProjectSession(it) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            } else {
                val projectsHeader: (@Composable () -> Unit)? = when {
                    hasHermesProjects -> {
                        {
                            HermesProjectGroupsSection(
                                state = hermesProjectsState,
                                pendingChange = pendingProjectChange,
                                onProjectDialog = { projectDialog = it },
                                onProjectChange = { submitProjectChange(it) },
                                currentConversationId = current.id,
                                conversationJobs = conversationJobs.keys,
                                resolveConversationId = { drawerVm.resolveHermesProjectSessionConversationId(it) },
                                onOpenProject = { drawerVm.openHermesProject(it) },
                                onOpenSession = { openHermesProjectSession(it) },
                                onCreateProject = { openCreateHermesProjectDialog() },
                                onRefresh = { drawerVm.refreshHermesProjects(force = true) },
                            )
                        }
                    }

                    hasHermesProjectsErrorOnly -> {
                        {
                            HermesProjectsErrorBanner(
                                onRefresh = { drawerVm.refreshHermesProjects(force = true) },
                            )
                        }
                    }

                    else -> null
                }

                val listHeader: (@Composable () -> Unit)? = when {
                    scrollableHeader && projectsHeader != null -> {
                        {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                drawerHeader()
                                projectsHeader()
                            }
                        }
                    }

                    scrollableHeader -> drawerHeader
                    projectsHeader != null -> projectsHeader
                    else -> null
                }

                val isPagingLoading = conversations.loadState.refresh is LoadState.Loading
                val isConversationsLoading = conversations.itemCount == 0 && (
                    isPagingLoading ||
                        (isHermesAssistant && (hermesSyncing || (useHermesProjects && hermesProjectsState.loading)))
                    )
                val isConversationsSyncFailedEmpty = conversations.itemCount == 0 &&
                    isHermesAssistant && !hermesSyncing && hermesSyncError != null
                val hasProjectSessionsOnly = conversations.itemCount == 0 &&
                    hasHermesProjects &&
                    hermesProjectsState.projects.any { it.sessionCount > 0 || it.previewSessions.isNotEmpty() }

                if (isConversationsLoading) {
                    LazyColumn(
                        state = conversationListState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (listHeader != null) {
                            item(key = "header", contentType = "header") {
                                listHeader()
                            }
                        }
                        item(key = "conversations_loading") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 20.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = stringResource(R.string.chat_page_conversations_loading),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else if (isConversationsSyncFailedEmpty || hasProjectSessionsOnly) {
                    LazyColumn(
                        state = conversationListState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (listHeader != null) {
                            item(key = "header", contentType = "header") {
                                listHeader()
                            }
                        }
                    }
                } else {
                    ConversationList(
                        current = current,
                        conversations = conversations,
                        conversationJobs = conversationJobs.keys,
                        listState = conversationListState,
                        header = listHeader,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        onClick = {
                            navigateToChatPage(navController, it.id)
                        },
                        onEditTitle = onEditTitle,
                        onExport = onExport,
                        onDelete = {
                            scope.launch {
                                val deleted = vm.deleteConversationAndCheck(it)
                                conversations.refresh()
                                if (deleted && it.id == current.id) {
                                    navigateToChatPage(navController)
                                }
                            }
                        },
                        onPin = {
                            vm.updatePinnedStatus(it)
                        },
                        onMoveToAssistant = {
                            conversationToMove = it
                            showMoveToAssistantSheet = true
                        },
                        onMoveToFolder = {
                            if (useHermesProjects) {
                                toaster.show(
                                    context.getString(R.string.chat_page_hermes_projects_write_unsupported),
                                    type = ToastType.Info,
                                )
                            } else {
                                conversationToMoveFolder = it
                                showMoveToFolderSheet = true
                            }
                        }
                    )
                }
            }

            if (memoryDreaming) {
                MemoryDreamingEntry(
                    onClick = { navController.navigate(Screen.AssistantMemory(settings.assistantId.toString())) },
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
            ) {
                val openBot = { openHermesBot() }
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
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
                                    enabled = !openingHermes,
                                    onClick = openBot,
                                )
                                .padding(start = 10.dp, end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            UIAvatar(
                                name = HERMES_BOT_NAME,
                                value = hermesBot?.avatar ?: Avatar.Dummy,
                                onClick = openBot,
                            )
                            Text(
                                text = HERMES_BOT_NAME,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        DrawerAssistantSwitch(
                            settings = settings,
                            onSelectAssistant = { assistant ->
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
                            modifier = Modifier.fillMaxHeight(),
                        )
                    }
                }

                DrawerAction(
                    icon = {
                        Icon(HugeIcons.Settings03, stringResource(R.string.settings))
                    },
                    label = { Text(stringResource(R.string.settings)) },
                    onClick = {
                        navController.navigate(Screen.Setting)
                    },
                )
            }
        }
    }

    if (permanent) {
        Surface(
            modifier = Modifier
                .width(drawerWidth)
                .fillMaxHeight()
                .onGloballyPositioned { drawerLeftPx = it.boundsInWindow().left.roundToInt() },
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
                .width(drawerWidth)
                .onGloballyPositioned { drawerLeftPx = it.boundsInWindow().left.roundToInt() },
        ) {
            drawerBody()
        }
    }

    if (showHermesBotError) {
        AlertDialog(
            onDismissRequest = { showHermesBotError = false },
            title = { Text(HERMES_BOT_NAME) },
            text = { Text(stringResource(R.string.chat_page_drawer_hermes_failed)) },
            confirmButton = {
                TextButton(onClick = { openHermesBot() }) {
                    Text(stringResource(R.string.chat_page_notice_retry))
                }
            },
            dismissButton = {
                TextButton(onClick = { showHermesBotError = false }) {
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

    // 移动到助手 Bottom Sheet
    if (showMoveToAssistantSheet) {
        ModalBottomSheet(
            onDismissRequest = {
                showMoveToAssistantSheet = false
                conversationToMove = null
            },
            sheetState = bottomSheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.chat_page_move_to_assistant),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(settings.assistants) { assistant ->
                        AssistantItem(
                            assistant = assistant,
                            isCurrentAssistant = assistant.id == conversationToMove?.assistantId,
                            onClick = {
                                conversationToMove?.let { conversation ->
                                    vm.moveConversationToAssistant(conversation, assistant.id)
                                    scope.launch {
                                        bottomSheetState.hide()
                                        showMoveToAssistantSheet = false
                                        conversationToMove = null
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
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
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurface,
            )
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
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ContainedLoadingIndicator(modifier = Modifier.size(18.dp))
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
                modifier = Modifier
                    .padding(10.dp)
                    .size(20.dp),
            ) {
                icon()
            }
        }
    }
}

@Composable
private fun HermesProjectSwitcher(
    projects: List<HermesProjectGroup>,
    activeProjectId: String?,
    openedProject: HermesProjectGroup?,
    loading: Boolean,
    writePending: Boolean,
    onSelectAll: () -> Unit,
    onSelectProject: (HermesProjectGroup) -> Unit,
    onCreateProject: () -> Unit,
    onNewChat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val allLabel = stringResource(R.string.chat_page_hermes_projects_all)
    val currentLabel = openedProject?.name ?: allLabel

    Box(modifier = modifier) {
        Surface(
            onClick = { expanded = true },
            shape = CircleShape,
            color = if (openedProject != null) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
            contentColor = if (openedProject != null) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Folder01,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "${stringResource(R.string.chat_page_hermes_projects_title)} · $currentLabel",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 1.8.dp,
                    )
                } else {
                    Icon(
                        imageVector = HugeIcons.ArrowDown01,
                        contentDescription = stringResource(R.string.chat_page_hermes_projects_title),
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuItem(
                text = { Text(allLabel) },
                leadingIcon = { Icon(HugeIcons.Folder01, null, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (openedProject == null) {
                        Icon(HugeIcons.Tick01, null, modifier = Modifier.size(18.dp))
                    }
                },
                onClick = {
                    expanded = false
                    onSelectAll()
                },
            )
            projects.forEach { project ->
                val isActive = project.id == activeProjectId
                DropdownMenuItem(
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = project.name,
                                color = if (isActive) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    Color.Unspecified
                                },
                                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Text(
                                text = project.sessionCount.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = HugeIcons.Folder01,
                            contentDescription = null,
                            tint = if (isActive) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingIcon = {
                        if (openedProject?.id == project.id) {
                            Icon(HugeIcons.Tick01, null, modifier = Modifier.size(18.dp))
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelectProject(project)
                    },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_page_hermes_projects_create)) },
                enabled = !writePending,
                leadingIcon = { Icon(HugeIcons.Add01, null, modifier = Modifier.size(18.dp)) },
                onClick = {
                    expanded = false
                    onCreateProject()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_page_new_chat)) },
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

@Composable
private fun HermesProjectGroupsSection(
    state: HermesProjectsUiState,
    pendingChange: HermesProjectChange?,
    onProjectDialog: (HermesProjectDialog) -> Unit,
    onProjectChange: (HermesProjectChange) -> Unit,
    currentConversationId: Uuid,
    conversationJobs: Collection<Uuid>,
    resolveConversationId: (String) -> Uuid?,
    onOpenProject: (HermesProjectGroup) -> Unit,
    onOpenSession: (HermesProjectSession) -> Unit,
    onCreateProject: () -> Unit,
    onRefresh: () -> Unit,
) {
    var archivedExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Folder01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.chat_page_hermes_projects_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            if (state.isStale) {
                Text(
                    text = stringResource(R.string.chat_page_hermes_projects_stale),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (state.loading || pendingChange is HermesProjectChange.Create) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.8.dp,
                )
            } else {
                Icon(
                    imageVector = HugeIcons.Add01,
                    contentDescription = stringResource(R.string.chat_page_hermes_projects_create),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .clickable(enabled = pendingChange == null, onClick = onCreateProject),
                )
            }
        }

        if (state.isStale && !state.loading) {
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
                        text = stringResource(R.string.chat_page_hermes_projects_stale_banner),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onRefresh,
                        enabled = !state.loading,
                    ) {
                        Text(stringResource(R.string.chat_page_notice_retry))
                    }
                }
            }
        }

        state.projects.forEach { project ->
            key(project.id) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        HermesProjectHeader(
                            project = project,
                            isActive = project.id == state.activeProjectId,
                            pendingChange = pendingChange,
                            onOpenProject = { onOpenProject(project) },
                            onProjectDialog = onProjectDialog,
                            onProjectChange = onProjectChange,
                        )

                        project.previewSessions.forEach { session ->
                            val resolvedId = resolveConversationId(session.id)
                            HermesProjectSessionRow(
                                session = session,
                                selected = resolvedId != null && resolvedId == currentConversationId,
                                loading = resolvedId != null && resolvedId in conversationJobs,
                                onClick = { onOpenSession(session) },
                                modifier = Modifier.padding(horizontal = 6.dp),
                            )
                        }

                        if (project.sessionCount > project.previewSessions.size) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = pendingChange?.projectId != project.id) { onOpenProject(project) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.chat_page_hermes_project_view_all,
                                        project.sessionCount,
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (state.archivedProjects.isNotEmpty()) {
            HermesProjectDisclosure(
                title = R.string.chat_page_hermes_project_archived,
                expanded = archivedExpanded,
                onClick = { archivedExpanded = !archivedExpanded },
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            if (archivedExpanded) {
                state.archivedProjects.forEach { project ->
                    key(project.id) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        ) {
                            HermesProjectHeader(
                                project = project,
                                isActive = false,
                                pendingChange = pendingChange,
                                onOpenProject = null,
                                onProjectDialog = onProjectDialog,
                                onProjectChange = onProjectChange,
                            )
                        }
                    }
                }
            }
        }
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
    onOpenProject: (() -> Unit)?,
    onProjectDialog: (HermesProjectDialog) -> Unit,
    onProjectChange: (HermesProjectChange) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var menuOpen by remember { mutableStateOf(false) }
    val busy = pendingChange?.projectId == project.id
    val canManage = !project.isAuto && pendingChange == null

    fun showDialog(action: HermesProjectAction) {
        menuOpen = false
        onProjectDialog(HermesProjectDialog(action, project))
    }

    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    enabled = !busy && (onOpenProject != null || canManage),
                    onClick = { if (onOpenProject != null) onOpenProject() else menuOpen = true },
                    onLongClick = if (canManage) {
                        {
                            focusManager.clearFocus(force = true)
                            menuOpen = true
                        }
                    } else {
                        null
                    },
                )
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Folder01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = project.name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
            } else if (onOpenProject != null) {
                Text(
                    text = project.sessionCount.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(HugeIcons.ArrowRight01, null, modifier = Modifier.size(15.dp))
            } else {
                Icon(HugeIcons.MoreVertical, null, modifier = Modifier.size(15.dp))
            }
        }
        DropdownMenu(expanded = menuOpen && canManage, onDismissRequest = { menuOpen = false }) {
            if (project.archived) {
                HermesProjectMenuItem(R.string.chat_page_hermes_project_restore, HugeIcons.Refresh01) {
                    menuOpen = false
                    onProjectChange(HermesProjectChange.Archive(project.id, restore = true))
                }
            } else {
                HermesProjectMenuItem(HermesProjectAction.Rename.label, HugeIcons.PencilEdit01) {
                    showDialog(HermesProjectAction.Rename)
                }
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
                HermesProjectMenuItem(HermesProjectAction.Archive.label, HugeIcons.Clock01) {
                    showDialog(HermesProjectAction.Archive)
                }
            }
            HermesProjectMenuItem(HermesProjectAction.Delete.label, HugeIcons.Delete01) {
                showDialog(HermesProjectAction.Delete)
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
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Icon(
                if (expanded) HugeIcons.ArrowDown01 else HugeIcons.ArrowRight01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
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
    var expanded by remember { mutableStateOf(false) }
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
                    trailingContent = {
                        if ((pendingChange as? HermesProjectChange.FolderChange.Add)?.id == project.id) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        }
                    },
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
    val busy = when (pendingChange) {
        is HermesProjectChange.FolderChange.Remove -> pendingChange.id == project.id && pendingChange.path == path
        is HermesProjectChange.FolderChange.SetPrimary -> pendingChange.id == project.id && pendingChange.path == path
        else -> false
    }
    Box {
        IconButton(onClick = { menuOpen = true }, enabled = pendingChange == null) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(HugeIcons.MoreVertical, stringResource(R.string.chat_page_hermes_project_folder_actions))
            }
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
                if (pending) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(confirmLabel))
                }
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
private fun HermesProjectSessionsPanel(
    state: HermesOpenedProjectUiState,
    pendingChange: HermesProjectChange?,
    onProjectDialog: (HermesProjectDialog) -> Unit,
    onProjectChange: (HermesProjectChange) -> Unit,
    currentConversationId: Uuid,
    conversationJobs: Collection<Uuid>,
    resolveConversationId: (String) -> Uuid?,
    header: (@Composable () -> Unit)? = null,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSession: (HermesProjectSession) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (header != null) {
            item(key = "project_drawer_header", contentType = "header") {
                header()
            }
        }

        item(key = "project_detail_header") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.ArrowLeft01,
                            contentDescription = stringResource(R.string.chat_page_hermes_projects_back),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.project.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val count = if (!state.loading && state.errorMessage == null) {
                        state.sessions.size
                    } else {
                        maxOf(state.project.sessionCount, state.sessions.size)
                    }
                    Text(
                        text = count.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    IconButton(
                        onClick = onRefresh,
                        enabled = !state.loading,
                        modifier = Modifier.size(34.dp),
                    ) {
                        if (state.loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = HugeIcons.Refresh01,
                                contentDescription = stringResource(R.string.chat_page_hermes_projects_refresh),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        if (!state.project.isAuto) {
            item(key = "project_detail_folders") {
                key(state.project.id) {
                    HermesProjectFolders(
                        project = state.project,
                        pendingChange = pendingChange,
                        onProjectDialog = onProjectDialog,
                        onProjectChange = onProjectChange,
                    )
                }
            }
        }

        if (state.isStale || state.errorMessage != null) {
            item(key = "project_detail_stale") {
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
                            text = if (state.isStale) {
                                stringResource(R.string.chat_page_hermes_projects_stale_banner)
                            } else {
                                state.errorMessage.orEmpty()
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onRefresh,
                            enabled = !state.loading,
                        ) {
                            Text(stringResource(R.string.chat_page_notice_retry))
                        }
                    }
                }
            }
        }

        if (state.loading && state.sessions.isEmpty()) {
            item(key = "project_detail_loading") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.chat_page_conversations_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else if (state.sessions.isEmpty() && state.errorMessage == null) {
            item(key = "project_detail_empty") {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Text(
                        text = stringResource(id = R.string.chat_page_hermes_project_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else if (state.sessions.isNotEmpty()) {
            items(
                items = state.sessions,
                key = { it.id },
            ) { session ->
                val resolvedId = resolveConversationId(session.id)
                HermesProjectSessionRow(
                    session = session,
                    selected = resolvedId != null && resolvedId == currentConversationId,
                    loading = resolvedId != null && resolvedId in conversationJobs,
                    onClick = { onOpenSession(session) },
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun HermesProjectSessionRow(
    session: HermesProjectSession,
    selected: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val backgroundColor = if (selected) {
        MaterialTheme.colorScheme.surfaceColorAtElevation(8.dp)
    } else {
        Color.Transparent
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50f))
            .clickable(onClick = onClick)
            .background(backgroundColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = session.displayTitle(stringResource(id = R.string.chat_page_new_message)),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (loading) {
                Spacer(Modifier.size(6.dp))
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.extendColors.green6)
                        .size(4.dp),
                )
            }
        }
    }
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
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Folder01,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "项目 · $currentLabel",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = HugeIcons.ArrowDown01,
                    contentDescription = "切换项目",
                    modifier = Modifier.size(15.dp),
                )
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
private fun AssistantItem(
    assistant: Assistant,
    isCurrentAssistant: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (isCurrentAssistant) {
            MaterialTheme.colorScheme.surfaceVariant
        } else {
            MaterialTheme.colorScheme.surface
        },
        tonalElevation = if (isCurrentAssistant) 2.dp else 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            UIAvatar(
                name = assistant.name,
                value = assistant.avatar,
                onUpdate = {},
                modifier = Modifier.size(40.dp),
            )
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (isCurrentAssistant) {
                    Text(
                        text = stringResource(R.string.assistant_page_current_assistant),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
