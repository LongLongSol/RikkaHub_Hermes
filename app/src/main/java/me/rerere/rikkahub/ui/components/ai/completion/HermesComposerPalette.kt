package me.rerere.rikkahub.ui.components.ai.completion

import android.util.Log
import androidx.annotation.StringRes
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.hermes.HermesSessionRegistry
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.ui.components.ui.LoadingCoordinator
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.ui.pages.chat.ChatVM
import me.rerere.ui.toast.ToastType
import okhttp3.OkHttpClient
import org.koin.compose.koinInject
import java.io.IOException
internal const val HERMES_PALETTE_TAG = "HermesComposerPalette"
private const val HERMES_COMPLETION_DEBOUNCE_MS = 150L

@Composable
internal fun rememberHermesComposerPalette(
    input: ChatInputState,
    vm: ChatVM,
    settings: Settings,
    isHermes: Boolean,
    reportFailure: Boolean,
): HermesComposerPalette? {
    val hermes = vm.hermesTarget.collectAsStateWithLifecycle().value
    val conversation by vm.conversation.collectAsStateWithLifecycle()
    val inputMatches = vm.inputState === input
    if (!isHermes || !inputMatches || hermes == null) {
        if (reportFailure) {
            val failure = when {
                !isHermes -> "hermes_disabled"
                !inputMatches -> "input_mismatch"
                else -> "target_missing"
            }
            // Use the same model and provider lookup as resolveHermesTarget to explain a null target.
            val model = settings.getChatModelOf(conversation)
            val provider = model?.findProvider(settings.providers) as? ProviderSetting.Hermes
            val baseUrlBlank = provider?.baseUrl?.isBlank()
            val targetReason = when {
                hermes != null -> "resolved"
                model == null -> "model_missing"
                provider == null -> "provider_not_hermes"
                !provider.enabled -> "provider_disabled"
                baseUrlBlank == true -> "base_url_blank"
                else -> "target_pending"
            }
            val message = "palette_unavailable reason=$failure targetReason=$targetReason isHermes=$isHermes " +
                "inputMatches=$inputMatches hermesTargetNull=${hermes == null} modelResolved=${model != null} " +
                "providerIsHermes=${provider != null} providerEnabled=${provider?.enabled} baseUrlBlank=$baseUrlBlank"
            LaunchedEffect(message) { Log.w(HERMES_PALETTE_TAG, message) }
        }
        return null
    }
    val context = LocalContext.current.applicationContext
    val registry: HermesSessionRegistry = koinInject()
    val client: OkHttpClient = koinInject()
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val skillsLabel = stringResource(R.string.extension_selector_tab_skills)
    val loadingSkillMessage = stringResource(R.string.loading_skill)
    val id = conversation.id
    val cacheKey = remember(hermes.provider.id, hermes.provider.baseUrl, hermes.profileKey) {
        "${hermes.provider.id}|${hermes.provider.baseUrl.trimEnd('/')}|${hermes.profileKey}"
    }
    fun storedSessionId(): String? = registry.getByConversationId(id)?.takeIf {
        it.providerId == hermes.provider.id.toString() && it.profileKey == hermes.profileKey
    }?.serverSessionId

    val (connection, request) = remember(context, hermes.provider, hermes.profileName, id, registry, client, cacheKey) {
        HermesGateway.openComposerRpc(
            context, hermes.provider, client, hermes.profileName, id.toString(),
            storedSessionId = ::storedSessionId,
            onSessionCreated = { stored ->
                val existing = registry.getByConversationId(id)
                if (existing != null && (existing.serverSessionId != stored ||
                        existing.providerId != hermes.provider.id.toString() || existing.profileKey != hermes.profileKey)
                ) {
                    throw IOException("Hermes 会话已更换")
                }
                registry.bind(id, hermes.provider.id, hermes.profileKey, stored, syncedFromServer = true)
            },
            onReconnected = {
                HermesCompletionCache.invalidateForTarget(cacheKey)
            },
        )
    }
    DisposableEffect(connection) {
        onDispose { connection.close() }
    }
    val palette = remember(input, request, skillsLabel, loadingSkillMessage, cacheKey, toaster) {
        val provider = HermesCompletionProvider(
            rpc = request,
            referenceHints = {
                if (storedSessionId() == null) {
                    HermesGateway.draftReferenceHints(context, hermes.provider, client, hermes.profileName)
                } else {
                    request("complete.path", buildJsonObject { put("word", "@") })
                }
            },
            skillsLabel = skillsLabel,
            cacheKey = cacheKey,
            sessionScopeKey = { storedSessionId() ?: "draft" },
        )
        HermesComposerPalette(
            input = input,
            provider = provider,
            scope = scope,
            loadingSkillMessage = loadingSkillMessage,
            onError = { toaster.show(it, type = ToastType.Error) },
        )
    }
    DisposableEffect(palette) {
        onDispose { palette.dispose() }
    }
    LaunchedEffect(palette) {
        palette.prewarmCatalogIfNeeded()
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
    private val loadingSkillMessage: String = "",
    private val onError: (String) -> Unit,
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

    val isLoading: Boolean
        get() = busy || activeToken()?.let { it != loadedFor } == true

    val isUnavailable: Boolean
        get() = activeToken()?.let { token ->
            token == loadedFor && (result == null || (token.prefix == "/" && result?.items?.isEmpty() == true))
        } == true

    fun activeToken(): HermesCompletionToken? =
        if (focused && !busy) input.hermesCompletionToken()?.takeUnless { it == dismissed } else null

    fun onFocusChanged(hasFocus: Boolean) {
        if (focused == hasFocus) return
        focused = hasFocus
        if (!hasFocus) {
            dismiss()
            capturedKeys.clear()
        }
    }

    fun onSuppressed() {
        capturedKeys.clear()
    }

    suspend fun prewarmCatalogIfNeeded() {
        provider.prewarmCatalogIfNeeded()
    }

    suspend fun load(token: HermesCompletionToken?) {
        if (token == null) {
            result = null
            loadedFor = null
            if (input.hermesCompletionToken() == null) {
                dismissed = null
            }
            return
        }

        selectedIndex = 0
        // 优先同步命中本地缓存并本地过滤：打开面板这一刻零网络等待
        val cached = provider.cachedResult(token)
        if (activeToken() == token && cached.list != null) {
            result = cached.list
            loadedFor = token
        }
        if (!cached.needsRemote) return

        // 需要打服务端（参数补全 / 目录拉取）时做 150ms 防抖，避免每敲一字发一次网络
        if (cached.debounce) {
            delay(HERMES_COMPLETION_DEBOUNCE_MS)
        }
        val response = try {
            provider.complete(token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(
                HERMES_PALETTE_TAG,
                "completion_failed trigger=${if (token.isSlash) "slash" else "reference"} " +
                    "exception=${e.javaClass.simpleName} hasFallback=${cached.list != null}",
            )
            cached.list
        }
        if (token.prefix == "/" && response?.items?.isEmpty() == true) {
            Log.w(HERMES_PALETTE_TAG, "completion_empty trigger=slash method=commands.catalog")
        }
        if (activeToken() == token) {
            // 服务端失败或为空且本地已有缓存时保留旧数据，不清空重来
            result = when {
                response != null && (response.items.isNotEmpty() || cached.list == null) -> response
                else -> cached.list ?: response
            }
            loadedFor = token
        }
    }

    private fun dismiss() {
        dismissed = input.hermesCompletionToken()
    }

    fun retainSkillsIn(text: String) {
        if (selectedSkills.isNotEmpty()) {
            selectedSkills = selectedSkills.intersect(slashWords.findAll(text).map { it.value }.toSet())
        }
    }

    fun dispose() {
        operation?.cancel()
        LoadingCoordinator.hide("hermes_skill_dispatch")
    }

    fun accept(index: Int) {
        val token = activeToken() ?: return
        val list = result?.takeIf { token == loadedFor } ?: return
        val item = list.items.getOrNull(index) ?: return
        if (item.skill) selectedSkills = selectedSkills + item.insertText
        val value = if (token.isSlash) item.insertText + " " else item.insertText
        replace(list.replacement, value)
        if (!item.continuesReference) dismiss()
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
        LoadingCoordinator.show("hermes_skill_dispatch", loadingSkillMessage)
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
                LoadingCoordinator.hide("hermes_skill_dispatch")
            }
        }
        return true
    }
}

private val slashWords = Regex("(?<!\\S)/[^\\s]+")

@Composable
internal fun HermesComposerPaletteStatus(@StringRes text: Int) {
    Text(
        text = stringResource(text),
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun HermesComposerPaletteRows(palette: HermesComposerPalette) {
    val items = palette.items
    if (items.isEmpty()) {
        val status = when {
            palette.isLoading -> R.string.chat_input_hermes_palette_loading
            palette.isUnavailable -> R.string.chat_input_hermes_palette_unavailable
            else -> return
        }
        HermesComposerPaletteStatus(status)
        return
    }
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
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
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
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                item {
                    val selected = index == palette.selectedIndex
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                        contentColor = if (selected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .focusProperties { canFocus = false }
                                .selectable(selected = selected, onClick = { palette.accept(index) })
                                .then(if (row.detail.isNullOrBlank() || row.showDetail) Modifier else Modifier.semantics {
                                    contentDescription = "${row.title}, ${row.detail}"
                                })
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(row.icon, contentDescription = null, modifier = Modifier.size(20.dp))
                            Text(
                                text = row.title,
                                modifier = Modifier.weight(1f, fill = false),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (row.showDetail && !row.detail.isNullOrBlank()) {
                                Text(
                                    text = row.detail,
                                    modifier = Modifier.weight(0.65f, fill = false),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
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
}
