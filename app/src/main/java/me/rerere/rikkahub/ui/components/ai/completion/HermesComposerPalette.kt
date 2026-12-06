package me.rerere.rikkahub.ui.components.ai.completion

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.files.FileUtils
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.files.saveUploadFromUri
import me.rerere.rikkahub.data.hermes.HermesSessionRegistry
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.ui.pages.chat.ChatVM
import me.rerere.ui.toast.ToastType
import me.rerere.workspace.WorkspaceStorageArea
import okhttp3.OkHttpClient
import org.koin.compose.koinInject
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.io.path.createTempDirectory
import kotlin.jvm.internal.CallableReference

@Composable
internal fun rememberHermesComposerPalette(
    input: ChatInputState,
    resumeQueue: () -> Unit,
): HermesComposerPalette? {
    // Both chat hosts already pass a bound ChatVM method. Match its actual input so a
    // side-question composer cannot accidentally address the main chat's session.
    val vm = (resumeQueue as? CallableReference)?.boundReceiver as? ChatVM ?: return null
    if (vm.inputState !== input) return null
    val target by vm.hermesTarget.collectAsStateWithLifecycle()
    val hermes = target ?: return null
    val conversation by vm.conversation.collectAsStateWithLifecycle()
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val workspaceId = assistant.workspaceId?.toString()
    val context = LocalContext.current.applicationContext
    val registry: HermesSessionRegistry = koinInject()
    val client: OkHttpClient = koinInject()
    val repository: WorkspaceRepository = koinInject()
    val files: FilesManager = koinInject()
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val skillsLabel = stringResource(R.string.extension_selector_tab_skills)
    val id = conversation.id
    val (connection, request) = remember(context, hermes.provider, hermes.profileName, id, registry, client) {
        HermesGateway.openComposerRpc(
            context, hermes.provider, client, hermes.profileName, id.toString(),
            storedSessionId = {
                registry.getByConversationId(id)?.takeIf {
                    it.providerId == hermes.provider.id.toString() && it.profileKey == hermes.profileKey
                }?.serverSessionId
            },
            onSessionCreated = { stored ->
                val existing = registry.getByConversationId(id)
                if (existing != null && (existing.serverSessionId != stored ||
                        existing.providerId != hermes.provider.id.toString() || existing.profileKey != hermes.profileKey)
                ) {
                    throw IOException("Hermes 会话已更换")
                }
                registry.bind(id, hermes.provider.id, hermes.profileKey, stored, syncedFromServer = true)
            },
        )
    }
    DisposableEffect(connection) {
        onDispose { connection.close() }
    }
    val workspace = remember(workspaceId, repository, conversation.workspaceCwd) {
        workspaceId?.let {
            WorkspaceCompletionProvider(it, repository, conversation.workspaceCwd, filesOnly = true)
        }
    }
    val palette = remember(input, request, workspace, skillsLabel, toaster) {
        HermesComposerPalette(
            input = input,
            provider = HermesCompletionProvider(request, workspace, skillsLabel),
            scope = scope,
            onError = { toaster.show(it, type = ToastType.Error) },
            attachFile = { path ->
                attachWorkspaceFile(context, repository, files, checkNotNull(workspaceId), path)
            },
            discardAttachment = { url -> files.deleteChatFiles(listOf(url.toUri())) },
        )
    }
    DisposableEffect(palette) {
        onDispose { palette.dispose() }
    }
    LaunchedEffect(palette, input) {
        snapshotFlow { input.textContent.text.toString() }.collect { palette.retainSkillsIn(it) }
    }
    return palette
}

internal class HermesComposerPalette(
    private val input: ChatInputState,
    private val provider: HermesCompletionProvider,
    private val scope: CoroutineScope,
    private val onError: (String) -> Unit,
    private val attachFile: suspend (String) -> UIMessagePart.Document,
    private val discardAttachment: (String) -> Unit,
) {
    private var focused by mutableStateOf(false)
    private var dismissed by mutableStateOf<HermesCompletionToken?>(null)
    private var loadedFor by mutableStateOf<HermesCompletionToken?>(null)
    private var result by mutableStateOf<HermesCompletionList?>(null)
    private var selectedSkills = setOf<String>()
    private val capturedKeys = mutableSetOf<Key>()
    private var operation: Job? = null

    var selectedIndex by mutableIntStateOf(0)
        private set

    var busy by mutableStateOf(false)
        private set

    val items: List<HermesCompletionItem>
        get() = if (activeToken() == loadedFor) result?.items.orEmpty() else emptyList()

    private fun context() = ChatCompletionContext(input.textContent.text.toString(), input.textContent.selection)

    fun activeToken(): HermesCompletionToken? =
        if (focused && !busy) context().hermesToken()?.takeUnless { it == dismissed } else null

    fun onFocusChanged(hasFocus: Boolean) {
        focused = hasFocus
        if (!hasFocus) {
            dismiss()
            capturedKeys.clear()
        }
    }

    suspend fun load(token: HermesCompletionToken?) {
        if (token == null) {
            result = null
            loadedFor = null
            if (context().hermesToken() == null) {
                dismissed = null
                provider.clearCatalog()
            }
            return
        }

        selectedIndex = 0
        val snapshot = context()
        delay(100)
        val response = try {
            provider.complete(snapshot, token)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (activeToken() == token) {
            result = response
            loadedFor = token
        }
    }

    private fun dismiss() {
        dismissed = context().hermesToken()
    }

    fun retainSkillsIn(text: String) {
        if (selectedSkills.isNotEmpty()) {
            selectedSkills = selectedSkills.intersect(slashWords.findAll(text).map { it.value }.toSet())
        }
    }

    fun dispose() {
        operation?.cancel()
    }

    fun accept(index: Int) {
        val token = activeToken() ?: return
        val list = result?.takeIf { token == loadedFor } ?: return
        val item = list.items.getOrNull(index) ?: return
        val path = item.workspacePath
        if (path == null) {
            if (item.skill) selectedSkills = selectedSkills + item.insertText
            val value = if (token.isSlash) item.insertText + " " else item.insertText
            replace(list.replacement, value)
            if (value.endsWith(' ')) dismiss()
            return
        }

        val snapshot = context()
        val editing = input.editingMessage
        busy = true
        operation = scope.launch {
            try {
                val attachment = attachFile(path)
                if (context() == snapshot && input.editingMessage == editing) {
                    replace(list.replacement, "")
                    dismiss()
                    input.addFiles(listOf(attachment))
                } else {
                    discardAttachment(attachment.url)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e.message ?: "无法附加工作区文件")
            } finally {
                busy = false
            }
        }
    }

    private fun replace(range: TextRange, value: String) {
        val text = input.textContent.text
        val insertion = if (value.endsWith(' ') && text.getOrNull(range.end)?.isWhitespace() == true) {
            value.dropLast(1)
        } else {
            value
        }
        input.textContent.edit {
            replace(range.start, range.end, insertion)
            selection = TextRange(range.start + insertion.length)
        }
    }

    fun acceptEnter(): Boolean {
        if (busy) return true
        if (activeToken() == null) return false
        if (items.isNotEmpty()) {
            accept(selectedIndex)
            return true
        }
        return activeToken() != loadedFor
    }

    fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.type == KeyEventType.KeyUp) return capturedKeys.remove(event.key)
        if (event.type != KeyEventType.KeyDown) return false
        if (event.key in capturedKeys && event.key != Key.DirectionUp && event.key != Key.DirectionDown) return true
        val consumed = when (event.key) {
            Key.Enter, Key.NumPadEnter -> acceptEnter()
            Key.Escape -> {
                if (activeToken() == null) return false
                dismiss()
                true
            }
            Key.DirectionUp, Key.DirectionDown -> {
                val count = items.size
                if (count == 0) return false
                val movement = if (event.key == Key.DirectionDown) 1 else -1
                selectedIndex = (selectedIndex + movement).coerceIn(0, count - 1)
                true
            }
            else -> false
        }
        if (consumed) capturedKeys.add(event.key)
        return consumed
    }

    fun prepareSkillSend(onPrepared: () -> Unit): Boolean {
        if (busy) return true
        val draft = input.toDraft()
        val invocation = slashWords.findAll(draft.text)
            .firstOrNull { it.value in selectedSkills } ?: return false
        val argument = draft.text.removeRange(invocation.range).trim()
        dismiss()
        busy = true
        operation = scope.launch {
            try {
                val (display, message) = provider.dispatchSkill(invocation.value, argument)
                if (input.toDraft() != draft) return@launch
                val part = UIMessagePart.Text(display ?: draft.text.trim(), originalUserText = message)
                input.setMessageText("")
                input.messageContent = listOf(part) + input.messageContent
                onPrepared()
                selectedSkills = emptySet()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e.message ?: "无法加载 Hermes 技能")
            } finally {
                busy = false
            }
        }
        return true
    }
}

private val slashWords = Regex("(?<!\\S)/[^\\s]+")

@Composable
internal fun HermesComposerPaletteRows(palette: HermesComposerPalette) {
    val items = palette.items
    if (items.isEmpty()) return
    val listState = rememberLazyListState()
    val headers = remember(items) {
        items.mapIndexed { index, item -> item.group?.takeIf { it != items.getOrNull(index - 1)?.group } }
    }
    LaunchedEffect(items, palette.selectedIndex) {
        val selected = palette.selectedIndex
        val position = selected + headers.take(selected + 1).count { it != null }
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == position }) {
            listState.scrollToItem(if (selected == 0) 0 else position)
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color(0xFF202124),
        contentColor = Color(0xFFE8EAED),
        shadowElevation = 4.dp,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .heightIn(max = 244.dp)
                .padding(horizontal = 6.dp, vertical = 4.dp),
        ) {
            items.forEachIndexed { index, row ->
                headers[index]?.let { header ->
                    item {
                        Text(
                            text = header,
                            modifier = Modifier.padding(start = 14.dp, top = 8.dp, bottom = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFBDC1C6),
                        )
                    }
                }
                item {
                    val selected = index == palette.selectedIndex
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) Color(0xFF3C4043) else Color.Transparent,
                        contentColor = Color(0xFFE8EAED),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .focusProperties { canFocus = false }
                                .selectable(selected = selected, onClick = { palette.accept(index) })
                                .then(if (row.detail.isNullOrBlank()) Modifier else Modifier.semantics {
                                    contentDescription = "${row.title}, ${row.detail}"
                                })
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(row.icon, contentDescription = null, modifier = Modifier.size(20.dp))
                            Text(
                                text = row.title,
                                style = MaterialTheme.typography.bodyMedium,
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

private suspend fun attachWorkspaceFile(
    context: Context,
    repository: WorkspaceRepository,
    files: FilesManager,
    workspaceId: String,
    path: String,
): UIMessagePart.Document {
    var savedUrl: String? = null
    try {
        return withContext(Dispatchers.IO) {
            val directory = createTempDirectory(context.cacheDir.toPath(), "hermes-attachment-").toFile()
            try {
                val name = path.substringAfterLast('/')
                require(name.isNotBlank() && name != "." && name != "..") { "无效的工作区文件名" }
                val file = File(directory, name)
                file.outputStream().use { output ->
                    repository.exportFile(workspaceId, WorkspaceStorageArea.FILES, path, AttachmentOutput(output))
                }
                val mime = FileUtils.guessMimeType(file, name)
                withContext(NonCancellable) {
                    val saved = files.saveUploadFromUri(file.toUri(), displayName = name, mimeType = mime)
                    val url = files.getFile(saved).toUri().toString()
                    savedUrl = url
                    UIMessagePart.Document(url, name, mime)
                }
            } finally {
                directory.deleteRecursively()
            }
        }
    } catch (e: CancellationException) {
        savedUrl?.let { files.deleteChatFiles(listOf(it.toUri())) }
        throw e
    }
}

private class AttachmentOutput(output: OutputStream) : FilterOutputStream(output) {
    // Same document size limit as the Hermes attachment picker.
    private var remaining = 25 * 1024 * 1024

    private fun reserve(count: Int) {
        if (count > remaining) throw IOException("Hermes 附件不能超过 25 MB")
        remaining -= count
    }

    override fun write(value: Int) {
        reserve(1)
        out.write(value)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        reserve(length)
        out.write(buffer, offset, length)
    }
}
