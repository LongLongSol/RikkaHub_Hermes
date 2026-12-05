package me.rerere.rikkahub.ui.pages.hermes

import android.content.Intent
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ai.provider.providers.hermes.HermesConnectionState
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.ai.provider.providers.hermes.HermesProfileSummary
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.ui.components.ai.MediaFileInputRow
import me.rerere.rikkahub.ui.components.ai.rememberChatAttachmentPickerActions
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.ui.components.DotLoading
import org.koin.compose.koinInject
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesRpcException
import me.rerere.ai.provider.providers.hermes.HermesSessionSummary
import me.rerere.ai.provider.providers.hermes.HermesSessions
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.model.toMessageNode
import me.rerere.rikkahub.ui.components.ai.HermesRequestPanel
import me.rerere.rikkahub.ui.components.message.ChatMessage
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.context.LocalNavController
import okhttp3.OkHttpClient
import java.util.UUID

private val HermesSessionSummary.displayTitle get() = title.ifBlank { "(未命名会话)" }

@Composable
fun HermesSessionsPage(provider: ProviderSetting.Hermes, onExit: (() -> Unit)? = null) {
    val nav = LocalNavController.current
    val context = LocalContext.current
    val okHttpClient = koinInject<OkHttpClient>()
    val scope = rememberCoroutineScope()
    val authVersion by HermesCredentialStore.version.collectAsStateWithLifecycle()
    val sessions = remember(provider.id, provider.baseUrl, provider.apiKey, authVersion, okHttpClient) {
        HermesSessions(context, provider, okHttpClient)
    }
    val rooms = remember(sessions) { mutableMapOf<String, HermesSessionState>() }
    val snackbars = remember { SnackbarHostState() }
    var rows by remember(sessions) { mutableStateOf(emptyList<HermesSessionSummary>()) }
    var profiles by remember(sessions) { mutableStateOf(emptyList<HermesProfileSummary>()) }
    var selectedProfileName by rememberSaveable(provider.id.toString()) {
        mutableStateOf(sessions.savedSelectedProfile())
    }
    var selected by remember(sessions) { mutableStateOf<HermesSessionSummary?>(null) }
    var restoreAttempted by remember(sessions, selectedProfileName) { mutableStateOf(false) }
    var busy by remember(sessions) { mutableStateOf(false) }
    var refreshing by remember(sessions) { mutableStateOf(false) }
    var listError by remember(sessions) { mutableStateOf<String?>(null) }
    var rename by remember(sessions) { mutableStateOf<HermesSessionSummary?>(null) }
    var delete by remember(sessions) { mutableStateOf<HermesSessionSummary?>(null) }
    var createRequestId by remember(sessions) { mutableStateOf<String?>(null) }
    var searchQuery by remember(sessions) { mutableStateOf("") }

    val effectiveRpcProfile = remember(profiles, selectedProfileName) {
        resolveEffectiveRpcProfile(profiles, selectedProfileName)
    }
    val openHermesLoginSettings = {
        nav.navigate(Screen.SettingProviderDetail(provider.id.toString()))
    }

    DisposableEffect(sessions) {
        onDispose {
            rooms.values.forEach { it.close() }
            sessions.close()
        }
    }

    suspend fun open(row: HermesSessionSummary, profileOverride: String? = effectiveRpcProfile) {
        rooms.remove(row.id)?.close()
        val room = HermesSessionState(scope, sessions.gateway(row.id, profileOverride)) { ref, part ->
            sessions.rememberAttachment(row.id, ref, part, profileOverride)
        }
        try {
            room.open()
            rooms[row.id] = room
        } catch (e: Exception) {
            room.close()
            throw e
        }
        sessions.rememberOpenedSession(row.id, row.title, profileOverride)
        selected = row
    }

    suspend fun refresh() {
        if (refreshing) return
        refreshing = true
        try {
            val loadedProfiles = runCatching { sessions.profiles() }.getOrDefault(emptyList())
            if (loadedProfiles.isNotEmpty()) {
                profiles = loadedProfiles
                if (selectedProfileName != null && loadedProfiles.none { it.name == selectedProfileName }) {
                    selectedProfileName = loadedProfiles.firstOrNull { it.isDefault }?.name
                    sessions.rememberSelectedProfile(selectedProfileName)
                }
            }
            val rpcProfile = resolveEffectiveRpcProfile(
                if (loadedProfiles.isNotEmpty()) loadedProfiles else profiles,
                selectedProfileName,
            )
            val loadedRows = sessions.list(rpcProfile)
            rows = loadedRows
            listError = null

            // 进程重建 / 旋转后自动恢复上次打开的会话
            if (selected == null && !restoreAttempted) {
                restoreAttempted = true
                val lastOpened = sessions.lastOpenedSession(rpcProfile)
                if (lastOpened != null) {
                    val target = loadedRows.firstOrNull { it.id == lastOpened.id }
                        ?: HermesSessionSummary(lastOpened.id, lastOpened.title, "", 0.0, 0)
                    runCatching { open(target, rpcProfile) }
                        .onFailure { sessions.clearOpenedSession(rpcProfile) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listError = e.message ?: "无法加载 Hermes 会话"
        } finally {
            refreshing = false
        }
    }

    fun switchProfile(target: HermesProfileSummary) {
        if (busy || refreshing) return
        val activeRoom = selected?.id?.let { rooms[it] }
        if (activeRoom?.sending == true) return
        rooms.values.forEach { it.close() }
        rooms.clear()
        selected = null
        rows = emptyList()
        searchQuery = ""
        listError = null
        selectedProfileName = target.name
        restoreAttempted = false
        sessions.rememberSelectedProfile(target.name)
    }

    fun perform(action: suspend () -> Unit) {
        if (busy || refreshing) return
        busy = true
        scope.launch {
            val failure = try {
                action()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is HermesRpcException && e.code == 4023L) "无法删除活动会话（4023）"
                else e.message ?: "Hermes 请求失败"
            } finally {
                busy = false
            }
            if (failure != null) snackbars.showSnackbar(failure)
        }
    }

    fun backToList() {
        selected?.id?.let { id ->
            if (rooms[id]?.sending == true) return
            if (rooms[id]?.running == false) rooms.remove(id)?.close()
        }
        sessions.clearOpenedSession(effectiveRpcProfile)
        selected = null
    }

    LaunchedEffect(sessions, selected?.id, selectedProfileName) {
        if (selected == null) refresh()
    }
    BackHandler(selected != null) { backToList() }

    Scaffold(
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbars) },
        topBar = {
            val current = selected
            TopAppBar(
                title = {
                    Text(current?.displayTitle ?: "Hermes 会话", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    when {
                        current != null -> TextButton(
                            enabled = rooms[current.id]?.sending != true,
                            onClick = ::backToList,
                        ) { Text("会话列表") }
                        onExit != null -> TextButton(onClick = onExit) { Text("返回") }
                    }
                },
                actions = {
                    if (current == null) {
                        HermesProfileSelector(
                            profiles = profiles,
                            selectedProfileName = selectedProfileName,
                            enabled = !busy && !refreshing,
                            onSelect = ::switchProfile,
                        )
                        TextButton(onClick = { nav.navigate(Screen.Setting) }) { Text("设置") }
                        TextButton(
                            enabled = !busy && !refreshing,
                            onClick = {
                                perform {
                                    val requestId = createRequestId ?: UUID.randomUUID().toString()
                                    createRequestId = requestId
                                    val new = sessions.create(requestId, effectiveRpcProfile)
                                    createRequestId = null
                                    refresh()
                                    open(rows.firstOrNull { it.id == new.id } ?: new, effectiveRpcProfile)
                                }
                            },
                        ) { Text("新建") }
                    } else {
                        SessionMenu(current, !busy && rooms[current.id]?.sending != true, { rename = it }, { delete = it })
                    }
                },
            )
        },
    ) { padding ->
        val current = selected
        val currentRoom = current?.let { rooms[it.id] }
        if (current != null && currentRoom != null) {
            key(current.id) {
                HermesSessionChat(
                    provider = provider,
                    requestScope = sessions.requestScope(current.id),
                    room = currentRoom,
                    onOpenSettings = openHermesLoginSettings,
                    modifier = Modifier.padding(padding),
                )
            }
        } else {
            val filteredRows = remember(rows, searchQuery) { filterHermesSessions(rows, searchQuery) }
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = { if (!busy) scope.launch { refresh() } },
                modifier = Modifier.padding(padding).fillMaxSize(),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (rows.isNotEmpty() || searchQuery.isNotBlank()) {
                        item(key = "__search__") {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                placeholder = { Text("搜索会话标题或内容…") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = HugeIcons.Search01,
                                        contentDescription = "搜索会话",
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                trailingIcon = if (searchQuery.isNotEmpty()) {
                                    {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(
                                                imageVector = HugeIcons.Cancel01,
                                                contentDescription = "清除搜索",
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                    val error = listError
                    if (error != null) {
                        item(key = "__error__") {
                            HermesErrorBanner(
                                rawMessage = error,
                                onRetry = { scope.launch { refresh() } },
                                onOpenSettings = openHermesLoginSettings,
                            )
                        }
                    } else if (!refreshing && rows.isEmpty()) {
                        item(key = "__empty__") { Text("还没有会话") }
                    } else if (searchQuery.isNotBlank() && filteredRows.isEmpty()) {
                        item(key = "__no_match__") {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("没有找到匹配的会话", style = MaterialTheme.typography.bodyMedium)
                                    TextButton(onClick = { searchQuery = "" }) { Text("清除搜索") }
                                }
                            }
                        }
                    }
                    if (filteredRows.isNotEmpty()) {
                        item(key = "__sessions__") {
                            CardGroup {
                                for (row in filteredRows) {
                                    item(
                                        onClick = { perform { open(row) } },
                                        supportingContent = {
                                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                if (row.preview.isNotBlank()) {
                                                    Text(row.preview, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                                val startedAt = row.startedAt.takeIf { it.isFinite() && it > 0 }
                                                val time = startedAt?.let {
                                                    DateUtils.getRelativeTimeSpanString(
                                                        (it * 1000).toLong(),
                                                        System.currentTimeMillis(),
                                                        DateUtils.MINUTE_IN_MILLIS,
                                                    )
                                                }
                                                Text(listOfNotNull(time, "${row.messageCount} 条消息").joinToString(" · "))
                                            }
                                        },
                                        trailingContent = {
                                            SessionMenu(row, !busy && !refreshing, { rename = it }, { delete = it })
                                        },
                                    ) {
                                        Text(
                                            row.displayTitle,
                                            style = MaterialTheme.typography.titleSmallEmphasized,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }
    }

    rename?.let { row ->
        var title by remember(row.id) { mutableStateOf(row.title) }
        AlertDialog(
            onDismissRequest = { rename = null },
            title = { Text("重命名会话") },
            text = { OutlinedTextField(title, { title = it }, label = { Text("会话名称") }, singleLine = true) },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("取消") } },
            confirmButton = {
                TextButton(
                    enabled = title.isNotBlank(),
                    onClick = {
                        rename = null
                        perform {
                            val updated = sessions.rename(row.id, title.trim(), effectiveRpcProfile)
                            val renamedRow = row.copy(title = updated)
                            rows = rows.map { if (it.id == row.id) renamedRow else it }
                            if (selected?.id == row.id) {
                                selected = renamedRow
                                sessions.rememberOpenedSession(row.id, updated, effectiveRpcProfile)
                            }
                            refresh()
                        }
                    },
                ) { Text("保存") }
            },
        )
    }

    delete?.let { row ->
        AlertDialog(
            onDismissRequest = { delete = null },
            title = { Text("删除会话？") },
            text = { Text(row.displayTitle) },
            dismissButton = { TextButton(onClick = { delete = null }) { Text("取消") } },
            confirmButton = {
                TextButton(onClick = {
                    delete = null
                    perform {
                        sessions.delete(row.id, effectiveRpcProfile)
                        rows = rows.filterNot { it.id == row.id }
                        rooms.remove(row.id)?.close()
                        if (selected?.id == row.id) backToList()
                        refresh()
                    }
                }) { Text("删除") }
            },
        )
    }
}

@Composable
private fun SessionMenu(
    row: HermesSessionSummary,
    enabled: Boolean,
    onRename: (HermesSessionSummary) -> Unit,
    onDelete: (HermesSessionSummary) -> Unit,
) {
    var expanded by remember(row.id) { mutableStateOf(false) }
    Box {
        TextButton(enabled = enabled, onClick = { expanded = true }) { Text("更多") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("重命名") }, onClick = {
                expanded = false
                onRename(row)
            })
            DropdownMenuItem(text = { Text("删除") }, onClick = {
                expanded = false
                onDelete(row)
            })
        }
    }
}

@Composable
private fun HermesSessionChat(
    provider: ProviderSetting.Hermes,
    requestScope: String,
    room: HermesSessionState,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val model = provider.models.firstOrNull()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val files: FilesManager = koinInject()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val input = remember { ChatInputState() }
    val connectionState by room.connectionState.collectAsStateWithLifecycle()
    val sessionMetrics by room.sessionMetrics.collectAsStateWithLifecycle()
    val todoState by room.todoState.collectAsStateWithLifecycle()
    var importing by remember { mutableStateOf(false) }
    var inputNotice by remember { mutableStateOf<String?>(null) }
    var showAttachments by remember { mutableStateOf(false) }
    var followBottom by remember(room) { mutableStateOf(true) }
    val dragging by listState.interactionSource.collectIsDraggedAsState()
    val picker = rememberChatAttachmentPickerActions(
        inputState = input,
        setting = LocalSettings.current,
        onAttachmentAdded = {},
        importAttachment = { uri, image -> importHermesAttachment(context, files, uri, image) },
        onAttachmentError = { inputNotice = it.hermesAttachmentMessage() },
        onImporting = { importing = it },
    )

    DisposableEffect(input, files) {
        onDispose {
            files.deleteChatFiles(input.messageContent.mapNotNull { part ->
                when (part) {
                    is UIMessagePart.Image -> part.url.toUri()
                    is UIMessagePart.Document -> part.url.toUri()
                    else -> null
                }
            })
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { Triple(dragging, listState.isScrollInProgress, listState.canScrollForward) }
            .collect { (isDragged, scrolling, canForward) ->
                if (isDragged) {
                    followBottom = !canForward
                } else if (!scrolling && !canForward) {
                    followBottom = true
                }
            }
    }

    val messages = room.messages
    val scrollSignature = remember(messages) {
        val last = messages.lastOrNull()
        val textLen = last?.toText()?.length ?: 0
        val partsCount = last?.parts?.size ?: 0
        val finishedTools = last?.parts?.count { it is UIMessagePart.ServerTool && it.isFinished } ?: 0
        "${messages.size}:$partsCount:$textLen:$finishedTools"
    }
    LaunchedEffect(scrollSignature) {
        if (messages.isNotEmpty() && followBottom) {
            listState.scrollToItem(messages.size)
        }
    }

    fun shareMessage(message: UIMessage) {
        val text = message.toText().trim()
        if (text.isEmpty()) return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "分享消息")) }
    }

    Column(modifier.fillMaxSize()) {
        HermesConnectionStatusStrip(
            state = connectionState,
            onRetry = room::retryConnect,
        )
        HermesSessionUsageBar(metrics = sessionMetrics)
        HermesTodoCard(todoState = todoState)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(messages, key = { _, it -> it.id.toString() }) { index, message ->
                    ChatMessage(
                        node = message.toMessageNode(),
                        model = model,
                        loading = room.running && index == messages.lastIndex,
                        lastMessage = index == messages.lastIndex,
                        hermesTranscript = true,
                        onFork = {},
                        onRegenerate = {},
                        onEdit = {},
                        onShare = { shareMessage(message) },
                        onDelete = {},
                        onUpdate = {},
                    )
                }
                item(key = "__bottom_sentinel__") {
                    Spacer(Modifier.height(1.dp))
                }
            }
            val hasMessages = messages.isNotEmpty()
            val showJumpToBottom by remember(listState, hasMessages) {
                derivedStateOf { !followBottom && listState.canScrollForward && hasMessages }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = showJumpToBottom,
                enter = fadeIn() + slideInVertically { it / 2 },
                exit = fadeOut() + slideOutVertically { it / 2 },
                modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
            ) {
                SmallFloatingActionButton(
                    onClick = {
                        followBottom = true
                        scope.launch { listState.animateScrollToItem(messages.size) }
                    },
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Icon(
                        imageVector = HugeIcons.ArrowDown01,
                        contentDescription = "回到底部",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        HermesRequestPanel(provider, requestScope, watch = false)
        room.error?.let { err ->
            HermesErrorBanner(
                rawMessage = err,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                onRetry = room::retryConnect,
                onOpenSettings = onOpenSettings,
                onDismiss = room::clearError,
            )
        }
        inputNotice?.let { Text(it, Modifier.padding(horizontal = 16.dp)) }
        if (input.messageContent.isNotEmpty()) {
            MediaFileInputRow(state = input, canRemove = !room.sending, canDraw = false)
        }
        OutlinedTextField(
            state = input.textContent,
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
            enabled = !room.sending,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            label = { Text("消息") },
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.weight(1f)) {
                TextButton(
                    enabled = !room.sending && !importing,
                    onClick = { showAttachments = true },
                ) { Text("添加附件") }
                DropdownMenu(expanded = showAttachments, onDismissRequest = { showAttachments = false }) {
                    for ((label, action) in listOf(
                        "相册" to picker.onPickImage,
                        "拍照" to picker.onTakePicture,
                        "文件与 PDF" to picker.onPickFile,
                    )) {
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            showAttachments = false
                            inputNotice = null
                            action()
                        })
                    }
                }
            }
            HermesDictation(
                enabled = !room.sending,
                onStatus = { inputNotice = it },
                onTranscript = input::appendText,
            )
            when {
                room.sending -> Text("正在发送…")
                room.running -> FilledTonalButton(onClick = room::interrupt) { Text("停止") }
                else -> Button(enabled = !importing && !input.isEmpty(), onClick = {
                    focus.clearFocus()
                    keyboard?.hide()
                    inputNotice = null
                    followBottom = true
                    room.send(input.getContents(), input::clearInput)
                }) { Text("发送") }
            }
        }
    }
}

@Composable
private fun HermesConnectionStatusStrip(
    state: HermesConnectionState,
    onRetry: () -> Unit,
) {
    val visible = state == HermesConnectionState.CONNECTING ||
        state == HermesConnectionState.RECONNECTING ||
        state == HermesConnectionState.DISCONNECTED
    AnimatedVisibility(visible = visible) {
        val isError = state == HermesConnectionState.DISCONNECTED
        val text = when (state) {
            HermesConnectionState.CONNECTING -> "正在连接 Hermes 网关…"
            HermesConnectionState.RECONNECTING -> "连接已断开，正在自动重连…"
            HermesConnectionState.DISCONNECTED -> "与 Hermes 网关断开连接"
            else -> ""
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = if (isError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            },
            contentColor = if (isError) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isError) {
                    DotLoading(size = 8.dp)
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isError) {
                    TextButton(onClick = onRetry) { Text("重连") }
                }
            }
        }
    }
}
