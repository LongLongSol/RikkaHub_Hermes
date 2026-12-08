package me.rerere.rikkahub.ui.pages.chat

import android.net.Uri
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.ChatScrollMode
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.hermes.HermesSideQuestion
import me.rerere.rikkahub.data.hermes.hermesAttachmentMessage
import me.rerere.rikkahub.data.hermes.importHermesAttachment
import me.rerere.rikkahub.ui.components.ai.ChatInput
import me.rerere.rikkahub.ui.components.ai.HermesErrorBanner
import me.rerere.rikkahub.ui.components.ai.rememberChatAttachmentPickerActions
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.utils.base64Decode
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.ui.toast.ToastType
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf
import kotlin.uuid.Uuid

internal data class SideQuestionRoute(
    val entry: HermesSideQuestion,
    val text: String?,
    val files: List<Uri>,
    val nodeId: Uuid?,
)

internal class SideQuestionTabScope : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
    val listState = LazyListState()
}

@Composable
internal fun RightBrowserSideQuestion(
    entry: HermesSideQuestion,
    tabScope: SideQuestionTabScope,
    route: SideQuestionRoute?,
    textInputOwner: TextInputOwner = LocalTextInputOwner.current,
) {
    val vm: ChatVM = koinViewModel(
        viewModelStoreOwner = tabScope,
        parameters = { parametersOf(entry.conversationId) },
    )
    val conversation by vm.conversation.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val model by vm.currentChatModel.collectAsStateWithLifecycle()
    val loadingJob by vm.conversationJob.collectAsStateWithLifecycle()
    val processingStatus by vm.processingStatus.collectAsStateWithLifecycle()
    val history by vm.hermesHistoryState.collectAsStateWithLifecycle()
    val hermesError by vm.hermesError.collectAsStateWithLifecycle()
    val allErrors by vm.errors.collectAsStateWithLifecycle()
    val queue by vm.messageQueue.collectAsStateWithLifecycle()
    val errors = remember(allErrors, conversation.id) { allErrors.filter { it.conversationId == conversation.id } }
    val inputState = vm.inputState
    val listState = tabScope.listState
    val hazeState = rememberHazeState()
    val selectionState = rememberChatSelectionState()
    val scrollAnchor = remember(settings.displaySetting.chatScrollMode) {
        ChatScrollAnchorState(followReply = settings.displaySetting.chatScrollMode == ChatScrollMode.FOLLOW_REPLY)
    }
    val toaster = LocalToaster.current
    val context = LocalContext.current
    val navController = LocalNavController.current
    val scope = rememberCoroutineScope()
    val filesManager: FilesManager = koinInject()
    var attachmentDrawerOpen by remember { mutableStateOf(false) }
    var importingAttachments by remember { mutableStateOf(false) }
    var attachmentError by remember { mutableStateOf<String?>(null) }
    var dictationStatus by remember { mutableStateOf<String?>(null) }
    val attachmentPicker = rememberChatAttachmentPickerActions(
        inputState = inputState,
        setting = settings,
        onAttachmentAdded = {
            attachmentError = null
            attachmentDrawerOpen = false
        },
        importAttachment = { uri, image -> importHermesAttachment(context, filesManager, uri, image) },
        onAttachmentError = { attachmentError = it.hermesAttachmentMessage() },
        onImporting = { importingAttachments = it },
    )

    LaunchedEffect(vm, route) {
        if (route != null) vm.applyIncomingContent(route.files, route.text?.base64Decode())
    }
    LaunchedEffect(route?.nodeId, conversation.messageNodes.size) {
        if (!vm.chatListInitialized && conversation.messageNodes.isNotEmpty()) {
            val nodeIndex = conversation.messageNodes.indexOfFirst { it.id == route?.nodeId }
            listState.requestScrollToItem(if (nodeIndex >= 0) nodeIndex else conversation.messageNodes.size + 5)
            vm.chatListInitialized = true
        }
    }

    fun send(answer: Boolean) {
        if (model == null) {
            toaster.show("请先选择模型", type = ToastType.Error)
            return
        }
        val parts = inputState.getContents()
        val editingMessage = inputState.editingMessage
        if (editingMessage != null) {
            vm.handleMessageEdit(parts, editingMessage)
        } else {
            scrollAnchor.anchorNextUserMessage(conversation.messageNodes)
            vm.handleMessageSend(parts, answer)
        }
        inputState.clearInput()
    }

    val sideQuestionFocusToken = remember { Any() }
    val ownsSideQuestion = textInputOwner.owns(TextInputTarget.SideQuestion)
    val imeBottomInsets = rememberImeBottomInsets()

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .consumeWindowInsets(if (ownsSideQuestion) ZeroWindowInsets else imeBottomInsets),
        bottomBar = {
            ChatInput(
                state = inputState,
                hermesViewModel = vm,
                loading = loadingJob != null,
                settings = settings,
                hazeState = hazeState,
                attachmentDrawerOpen = attachmentDrawerOpen,
                onAttachmentDrawerOpenChange = { attachmentDrawerOpen = it },
                attachmentDrawer = { dismiss ->
                    ChatFilesDrawer(
                        inputState = inputState,
                        conversation = conversation,
                        assistant = assistant,
                        chatModel = model,
                        vm = vm,
                        attachmentPickerActions = attachmentPicker,
                        onStartVoiceMode = null,
                        onDismiss = dismiss,
                    )
                },
                hermesDictationEnabled = true,
                onHermesDictationStatus = { dictationStatus = it },
                sendBlocked = importingAttachments,
                onCancelClick = vm::stopGeneration,
                onSendClick = { send(answer = true) },
                onLongSendClick = { send(answer = false) },
                messageQueue = queue,
                onRemoveQueuedMessage = vm::removeQueuedMessage,
                onBeginEditQueuedMessage = vm::beginEditQueuedMessage,
                onFinishEditQueuedMessage = vm::finishEditQueuedMessage,
                onResumeMessageQueue = vm::resumeMessageQueue,
                aboveInput = {
                    dictationStatus?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                    val error = attachmentError ?: hermesError?.message
                    if (!error.isNullOrBlank()) {
                        HermesErrorBanner(
                            rawMessage = error,
                            onRetry = if (attachmentError == null) vm::retryHermesConnect else null,
                            onDismiss = {
                                if (attachmentError != null) attachmentError = null else vm.clearHermesError()
                            },
                        )
                    }
                },
                imeEnabled = ownsSideQuestion,
                onInputFocusChanged = { focused ->
                    textInputOwner.onFocusChanged(
                        target = TextInputTarget.SideQuestion,
                        focused = focused,
                        token = sideQuestionFocusToken,
                    )
                },
            )
        },
    ) { innerPadding ->
        ChatList(
            innerPadding = innerPadding,
            conversation = conversation,
            state = listState,
            selectionState = selectionState,
            scrollAnchor = scrollAnchor,
            loading = loadingJob != null,
            processingStatus = processingStatus,
            settings = settings,
            hazeState = hazeState,
            errors = errors,
            onDismissError = vm::dismissError,
            onClearAllErrors = { errors.forEach { vm.dismissError(it.id) } },
            onRegenerate = {
                scrollAnchor.anchorTurnOf(conversation.messageNodes, it.id)
                vm.regenerateAtMessage(it)
            },
            onEdit = {
                inputState.editingMessage = it.id
                inputState.setContents(it.parts)
            },
            onForkMessage = { message ->
                scope.launch {
                    val fork = vm.forkMessage(message)
                    navigateToChatPage(navController, chatId = fork.id)
                }
            },
            onDelete = {
                if (loadingJob != null) vm.showDeleteBlockedWhileGeneratingError() else vm.deleteMessage(it)
            },
            onUpdateMessage = { vm.selectMessageNode(it.id, it.selectIndex) },
            onTranslate = vm::translateMessage,
            onClearTranslation = { vm.clearTranslationField(it.id) },
            onToolApproval = vm::handleToolApproval,
            onToolAnswer = vm::handleToolAnswer,
            onToggleFavorite = vm::toggleMessageFavorite,
            onConversationSystemPromptChange = vm::updateConversationSystemPrompt,
            isHermes = true,
            hermesHistoryState = history,
            chatListInitialized = vm.chatListInitialized,
            onLoadOlderMessages = vm::loadOlderHermesMessages,
            imeEnabled = ownsSideQuestion,
        )
    }
}
