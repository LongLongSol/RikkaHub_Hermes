package me.rerere.rikkahub.ui.pages.hermes

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.core.net.toUri
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.ui.components.ai.MediaFileInputRow
import me.rerere.rikkahub.ui.components.ai.rememberChatAttachmentPickerActions
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.hooks.ChatInputState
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
    val sessions = remember(provider.baseUrl, provider.apiKey, okHttpClient) {
        HermesSessions(context, provider, okHttpClient)
    }
    val rooms = remember(sessions) { mutableMapOf<String, HermesSessionState>() }
    val snackbars = remember { SnackbarHostState() }
    var rows by remember(sessions) { mutableStateOf(emptyList<HermesSessionSummary>()) }
    var selected by remember(sessions) { mutableStateOf<HermesSessionSummary?>(null) }
    var busy by remember(sessions) { mutableStateOf(false) }
    var refreshing by remember(sessions) { mutableStateOf(false) }
    var listError by remember(sessions) { mutableStateOf<String?>(null) }
    var rename by remember(sessions) { mutableStateOf<HermesSessionSummary?>(null) }
    var delete by remember(sessions) { mutableStateOf<HermesSessionSummary?>(null) }
    var createRequestId by remember(sessions) { mutableStateOf<String?>(null) }

    DisposableEffect(sessions) {
        onDispose {
            rooms.values.forEach { it.close() }
            sessions.close()
        }
    }

    suspend fun refresh() {
        if (refreshing) return
        refreshing = true
        try {
            rows = sessions.list()
            listError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listError = e.message ?: "无法加载 Hermes 会话"
        } finally {
            refreshing = false
        }
    }

    suspend fun open(row: HermesSessionSummary) {
        rooms.remove(row.id)?.close()
        val room = HermesSessionState(scope, sessions.gateway(row.id)) { ref, part ->
            sessions.rememberAttachment(row.id, ref, part)
        }
        try {
            room.open()
            rooms[row.id] = room
        } catch (e: Exception) {
            room.close()
            throw e
        }
        selected = row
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
        selected = null
    }

    LaunchedEffect(sessions, selected?.id) {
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
                        TextButton(onClick = { nav.navigate(Screen.Setting) }) { Text("设置") }
                        TextButton(
                            enabled = !busy && !refreshing,
                            onClick = {
                                perform {
                                    val requestId = createRequestId ?: UUID.randomUUID().toString()
                                    createRequestId = requestId
                                    val new = sessions.create(requestId)
                                    createRequestId = null
                                    refresh()
                                    open(rows.firstOrNull { it.id == new.id } ?: new)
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
        if (current != null) {
            key(current.id) {
                HermesSessionChat(provider, sessions.requestScope(current.id), rooms.getValue(current.id), Modifier.padding(padding))
            }
        } else {
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = { if (!busy) scope.launch { refresh() } },
                modifier = Modifier.padding(padding).fillMaxSize(),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val error = listError
                    if (error != null) {
                        item {
                            Text(error, color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = { scope.launch { refresh() } }) { Text("重试") }
                        }
                    } else if (!refreshing && rows.isEmpty()) {
                        item { Text("还没有会话") }
                    }
                    item {
                        CardGroup {
                            for (row in rows) {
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
                            val updated = sessions.rename(row.id, title.trim())
                            val renamedRow = row.copy(title = updated)
                            rows = rows.map { if (it.id == row.id) renamedRow else it }
                            if (selected?.id == row.id) selected = renamedRow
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
                        sessions.delete(row.id)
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
    modifier: Modifier = Modifier,
) {
    val model = provider.models.firstOrNull()
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val files: FilesManager = koinInject()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val input = remember { ChatInputState() }
    var importing by remember { mutableStateOf(false) }
    var inputNotice by remember { mutableStateOf<String?>(null) }
    var showAttachments by remember { mutableStateOf(false) }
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

    val messages = room.messages
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.scrollToItem(messages.lastIndex)
    }
    Column(modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(messages, key = { it.id.toString() }) { message ->
                ChatMessage(
                    node = message.toMessageNode(),
                    model = model,
                    loading = room.running && message == messages.lastOrNull(),
                    hermesTranscript = true,
                    onFork = {},
                    onRegenerate = {},
                    onEdit = {},
                    onShare = {},
                    onDelete = {},
                    onUpdate = {},
                )
            }
        }
        HermesRequestPanel(provider, requestScope, watch = false)
        room.error?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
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
                    room.send(input.getContents(), input::clearInput)
                }) { Text("发送") }
            }
        }
    }
}
