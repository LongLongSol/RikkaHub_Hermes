package me.rerere.rikkahub.ui.components.ai

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.chrisbanes.haze.HazeState
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.ai.ui.UIMessagePart
import me.rerere.asr.ASRStatus
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowUp02
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Mic01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.service.InboxState
import me.rerere.rikkahub.service.QueuedMessage
import me.rerere.rikkahub.ui.components.ai.completion.HERMES_PALETTE_TAG
import me.rerere.rikkahub.ui.components.ai.completion.HermesComposerPaletteRows
import me.rerere.rikkahub.ui.components.ai.completion.HermesComposerPaletteStatus
import me.rerere.rikkahub.ui.components.ai.completion.hermesCompletionToken
import me.rerere.rikkahub.ui.components.ai.completion.rememberHermesComposerPalette
import me.rerere.rikkahub.ui.components.ui.KeepScreenOn
import me.rerere.rikkahub.ui.components.ui.permission.PermissionManager
import me.rerere.rikkahub.ui.components.ui.permission.PermissionRecordAudio
import me.rerere.rikkahub.ui.components.ui.permission.rememberPermissionState
import me.rerere.rikkahub.ui.context.LocalASRState
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.ui.pages.chat.ChatVM
import me.rerere.rikkahub.ui.pages.chat.VoicePhase
import me.rerere.rikkahub.ui.pages.chat.VoiceSessionState
import me.rerere.rikkahub.utils.SoundEffectPlayer
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject

@Composable
fun ChatInput(
    state: ChatInputState,
    hermesViewModel: ChatVM,
    loading: Boolean,
    settings: Settings,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
    attachmentDrawerOpen: Boolean,
    onAttachmentDrawerOpenChange: (Boolean) -> Unit,
    attachmentDrawer: @Composable (dismiss: () -> Unit) -> Unit,
    onCancelClick: () -> Unit,
    onSendClick: () -> Unit,
    onLongSendClick: () -> Unit,
    messageQueue: InboxState = InboxState(),
    onRemoveQueuedMessage: (Uuid) -> Unit = {},
    onBeginEditQueuedMessage: (Uuid) -> QueuedMessage? = { null },
    onFinishEditQueuedMessage: (Uuid, List<UIMessagePart>?) -> Unit = { _, _ -> },
    onResumeMessageQueue: () -> Unit = {},
    onStartVoiceMode: (() -> Unit)? = null,
    allowKeyboardRestore: Boolean = true,
    voiceState: VoiceSessionState = VoiceSessionState(),
    onStopVoiceMode: () -> Unit = {},
    hermesDictationEnabled: Boolean = false,
    hermesPaletteExpected: Boolean = hermesDictationEnabled,
    sendBlocked: Boolean = false,
    onHermesDictationStatus: (String?) -> Unit = {},
    aboveInput: @Composable () -> Unit = {},
) {
    val toaster = LocalToaster.current
    val containerColor = MaterialTheme.colorScheme.surfaceContainerLow

    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var hermesFieldFocused by remember { mutableStateOf(false) }
    val suppressPalette = attachmentDrawerOpen || voiceState.isActive || sendBlocked
    val hasHermesTrigger = hermesPaletteExpected && state.hermesCompletionToken() != null
    val palette = if (hermesPaletteExpected) {
        rememberHermesComposerPalette(
            input = state,
            vm = hermesViewModel,
            settings = settings,
            isHermes = hermesDictationEnabled,
            reportFailure = hasHermesTrigger,
        )
    } else {
        null
    }
    if (hasHermesTrigger && suppressPalette) {
        LaunchedEffect(attachmentDrawerOpen, voiceState.isActive, sendBlocked, hermesFieldFocused) {
            Log.w(
                HERMES_PALETTE_TAG,
                "palette_suppressed attachmentDrawerOpen=$attachmentDrawerOpen voiceActive=${voiceState.isActive} " +
                    "sendBlocked=$sendBlocked focused=$hermesFieldFocused",
            )
        }
    } else if (hasHermesTrigger && palette != null && !hermesFieldFocused) {
        LaunchedEffect(Unit) {
            Log.w(HERMES_PALETTE_TAG, "palette_unfocused focused=false")
        }
    }
    val paletteToken = if (suppressPalette) null else palette?.activeToken()
    if (palette != null) {
        LaunchedEffect(palette, hermesFieldFocused, suppressPalette) {
            palette.onFocusChanged(hermesFieldFocused)
            if (suppressPalette) palette.onSuppressed()
        }
        LaunchedEffect(palette, paletteToken) {
            palette.load(paletteToken)
        }
    }
    val composerBlocked = sendBlocked || palette?.busy == true

    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val imeTarget = WindowInsets.imeAnimationTarget
    val navigationBars = WindowInsets.navigationBars
    val focusRequester = remember { FocusRequester() }
    var keyboardHeight by remember { mutableIntStateOf(0) }
    var drawerHeight by remember { mutableIntStateOf(0) }
    var drawerPlaced by remember { mutableStateOf(false) }
    var restoreKeyboard by remember { mutableStateOf(false) }

    LaunchedEffect(imeInsets, imeTarget, navigationBars, density) {
        snapshotFlow {
            val ime = imeInsets.getBottom(density)
            val target = imeTarget.getBottom(density)
            val nav = navigationBars.getBottom(density)
            ime.takeIf { ime > nav && ime == target } ?: 0
        }.collect { height ->
            if (height > 0) keyboardHeight = height
        }
    }

    fun toggleDrawer() {
        if (attachmentDrawerOpen) {
            onAttachmentDrawerOpenChange(false)
        } else {
            val ime = imeInsets.getBottom(density)
            val nav = navigationBars.getBottom(density)
            val target = imeTarget.getBottom(density)
            val keyboardVisible = ime > nav || target > nav
            restoreKeyboard = restoreKeyboard || keyboardVisible
            drawerHeight = if (keyboardVisible) {
                if (target > nav) keyboardHeight = target
                maxOf(ime, target, drawerHeight)
            } else {
                drawerHeight.takeIf { it > 0 } ?: keyboardHeight.takeIf { it > nav }
                    ?: with(density) { 280.dp.roundToPx() }
            }
            drawerPlaced = false
            onAttachmentDrawerOpenChange(true)
        }
    }

    fun dismissDrawerWithoutKeyboard() {
        restoreKeyboard = false
        drawerHeight = 0
        if (attachmentDrawerOpen) onAttachmentDrawerOpenChange(false)
    }

    BackHandler(enabled = attachmentDrawerOpen) {
        onAttachmentDrawerOpenChange(false)
    }

    LaunchedEffect(attachmentDrawerOpen, drawerPlaced) {
        if (attachmentDrawerOpen && drawerPlaced) {
            // 等底部占位完成布局，再让系统开始隐藏键盘。
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }

    LaunchedEffect(attachmentDrawerOpen, allowKeyboardRestore, drawerHeight) {
        if (attachmentDrawerOpen || drawerHeight == 0) return@LaunchedEffect
        if (restoreKeyboard && allowKeyboardRestore && keyboardController != null) {
            focusRequester.requestFocus()
            keyboardController.show()
            // 系统键盘接管同一块空间。硬件键盘等场景没有软键盘回调。
            withTimeoutOrNull(1_000L) {
                snapshotFlow {
                    val ime = imeInsets.getBottom(density)
                    ime > navigationBars.getBottom(density) && ime == imeTarget.getBottom(density)
                }.first { it }
            }
        }
        drawerHeight = 0
        restoreKeyboard = false
    }

    val bottomInsets = imeInsets.union(navigationBars)
        .union(WindowInsets(bottom = drawerHeight))
        .only(WindowInsetsSides.Bottom)

    val containerShape = RoundedCornerShape(28.dp)
    fun finishInput() {
        dismissDrawerWithoutKeyboard()
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    fun sendMessage() {
        if (palette?.busy == true) {
            if (loading) onCancelClick()
            return
        }
        if (!sendBlocked && !state.isEmpty() && palette != null) {
            val preparing = palette.prepareSkillSend {
                finishInput()
                onSendClick()
            }
            if (preparing) return
        }
        finishInput()
        if (loading && (state.isEmpty() || sendBlocked)) onCancelClick() else onSendClick()
    }

    fun sendMessageWithoutAnswer() {
        if (palette?.busy == true) {
            if (loading) onCancelClick()
            return
        }
        finishInput()
        if (loading && (state.isEmpty() || sendBlocked)) onCancelClick() else onLongSendClick()
    }

    val asr = LocalASRState.current
    val asrState by asr.state.collectAsState()
    val hapticFeedback = LocalHapticFeedback.current
    val soundEffectPlayer: SoundEffectPlayer = koinInject()
    LaunchedEffect(Unit) {
        soundEffectPlayer.preload(R.raw.asr_start, R.raw.asr_stop)
    }
    val asrPermission = rememberPermissionState(PermissionRecordAudio)
    PermissionManager(permissionState = asrPermission)
    var asrBaseText by remember { mutableStateOf("") }
    LaunchedEffect(asrState.status) {
        when (asrState.status) {
            ASRStatus.Listening -> {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                soundEffectPlayer.play(R.raw.asr_start)
            }

            ASRStatus.Stopping -> {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.GestureEnd)
                soundEffectPlayer.play(R.raw.asr_stop)
            }

            else -> {}
        }
    }
    LaunchedEffect(asrState.errorMessage) {
        asrState.errorMessage?.takeIf { it.isNotBlank() }?.let { message ->
            toaster.show(message = message, type = ToastType.Error)
        }
    }

    // 底部渐变遮罩：从输入区顶部一直过渡到屏幕底部（键盘弹出时到键盘上沿），避免消息透到系统导航栏
    val scrimColor = MaterialTheme.colorScheme.background
    Surface(
        color = Color.Transparent,
        modifier = modifier.drawWithCache {
            val brush = Brush.verticalGradient(
                colors = listOf(scrimColor.copy(alpha = 0f), scrimColor),
                startY = 0f,
                endY = (size.height - bottomInsets.getBottom(this)).coerceAtLeast(1f),
            )
            onDrawBehind { drawRect(brush) }
        },
    ) {
        Box(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(bottomInsets)
                    .padding(start = 6.dp, end = 6.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MessageQueuePanel(
                    state = messageQueue,
                    onRemove = onRemoveQueuedMessage,
                    onBeginEdit = onBeginEditQueuedMessage,
                    onFinishEdit = onFinishEditQueuedMessage,
                    onResume = onResumeMessageQueue,
                )
                aboveInput()
                if (!suppressPalette) {
                    if (palette != null) {
                        HermesComposerPaletteRows(palette)
                    } else if (hasHermesTrigger) {
                        HermesComposerPaletteStatus(R.string.chat_input_hermes_palette_unavailable)
                    }
                }
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(containerShape)
                        .chatInputHaze(
                            hazeState = hazeState,
                            displaySetting = settings.displaySetting,
                            containerColor = containerColor,
                            shape = containerShape,
                        ),
                    shape = containerShape,
                    tonalElevation = 0.dp,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    color = if (settings.displaySetting.enableBlurEffect) Color.Transparent else containerColor,
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 3.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (voiceState.phase != VoicePhase.Off) {
                            VoiceModeRow(
                                state = voiceState,
                                onStop = onStopVoiceMode,
                                onRetry = { onStartVoiceMode?.invoke() },
                            )
                            androidx.compose.material3.HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            )
                        }
                        if (state.messageContent.isNotEmpty()) {
                            MediaFileInputRow(state = state)
                        }

                        EditMessageRow(state)

                        ComposerField(
                            state = state,
                            modifier = Modifier
                                .focusRequester(focusRequester)
                                .onFocusChanged { focus ->
                                    hermesFieldFocused = focus.isFocused
                                    palette?.onFocusChanged(focus.isFocused)
                                    if (focus.isFocused && attachmentDrawerOpen) {
                                        restoreKeyboard = true
                                        onAttachmentDrawerOpenChange(false)
                                    }
                                }
                                .then(
                                    if (palette != null && !suppressPalette) {
                                        Modifier.onPreviewKeyEvent(palette::onKeyEvent)
                                    } else Modifier
                                ),
                            onAcceptCompletion = palette?.takeUnless { suppressPalette }?.let { it::acceptEnter },
                            completionImeAction = paletteToken != null,
                            onSendMessage = { if (!composerBlocked) sendMessage() },
                            leading = {
                                IconToggleButton(
                                    checked = attachmentDrawerOpen,
                                    onCheckedChange = { toggleDrawer() },
                                ) {
                                    Icon(
                                        imageVector = HugeIcons.Add01,
                                        contentDescription = stringResource(R.string.more_options),
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            },
                            trailing = {
                                if (!voiceState.isActive && (asrState.isAvailable || asrState.isRecording)) {
                                    AsrButton(
                                        state = asrState,
                                        onClick = {
                                            when (asrState.status) {
                                                ASRStatus.Listening -> asr.stop()
                                                ASRStatus.Idle, ASRStatus.Error -> {
                                                    if (!asrPermission.allRequiredPermissionsGranted) {
                                                        asrPermission.requestPermissions()
                                                    } else {
                                                        asrBaseText = state.textContent.text.toString()
                                                        asr.start { transcript ->
                                                            val spacer =
                                                                if (asrBaseText.isBlank() || transcript.isBlank()) "" else " "
                                                            state.setMessageText(asrBaseText + spacer + transcript)
                                                        }
                                                    }
                                                }

                                                ASRStatus.Connecting, ASRStatus.Stopping -> {}
                                            }
                                        }
                                    )
                                } else if (hermesDictationEnabled && !voiceState.isActive) {
                                    HermesDictation(
                                        enabled = !sendBlocked,
                                        onStatus = onHermesDictationStatus,
                                        onTranscript = { transcript ->
                                            val existing = state.textContent.text.toString()
                                            val spacer = if (existing.isBlank() || transcript.isBlank()) "" else " "
                                            state.setMessageText(existing + spacer + transcript)
                                        },
                                    )
                                } else {
                                    IconButton(onClick = {}, enabled = false) {
                                        Icon(HugeIcons.Mic01, stringResource(R.string.asr_button_content_description))
                                    }
                                }

                                AnimatedVisibility(
                                    visible = !asrState.isRecording,
                                    enter = fadeIn() + scaleIn(),
                                    exit = fadeOut() + scaleOut(),
                                ) {
                                    SendButton(
                                        loading = loading,
                                        empty = state.isEmpty(),
                                        blocked = composerBlocked,
                                        onClick = { sendMessage() },
                                        onLongClick = { sendMessageWithoutAnswer() },
                                        onVoiceClick = onStartVoiceMode?.takeIf {
                                            voiceState.phase == VoicePhase.Off
                                        }?.let { startVoice ->
                                            {
                                                finishInput()
                                                startVoice()
                                            }
                                        },
                                    )
                                }
                            },
                        )

                        if (loading || asrState.isRecording) {
                            KeepScreenOn()
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .windowInsetsBottomHeight(bottomInsets)
                    .clipToBounds(),
            ) {
                if (attachmentDrawerOpen) {
                    val reveal = remember { MutableTransitionState(false).apply { targetState = true } }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .onGloballyPositioned { drawerPlaced = true },
                    ) {
                        AnimatedVisibility(
                            visibleState = reveal,
                            enter = expandVertically(expandFrom = Alignment.Top),
                        ) {
                            Surface(
                                modifier = Modifier.fillMaxSize(),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .navigationBarsPadding()
                                        .pointerInput(onAttachmentDrawerOpenChange) {
                                            detectTapGestures { onAttachmentDrawerOpenChange(false) }
                                        }
                                        .padding(top = 8.dp),
                                ) {
                                    attachmentDrawer(::dismissDrawerWithoutKeyboard)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SendButton(
    loading: Boolean,
    empty: Boolean,
    blocked: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onVoiceClick: (() -> Unit)?,
) {
    val showStop = loading && (empty || blocked)
    val showVoice = empty && !showStop
    val enabled = showStop || (!blocked && (!showVoice || onVoiceClick != null))
    val containerColor = when {
        showStop -> MaterialTheme.colorScheme.errorContainer
        enabled -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when {
        showStop -> MaterialTheme.colorScheme.onErrorContainer
        enabled -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(38.dp)
                .testTag("chat_send_button")
                .clip(CircleShape)
                .background(containerColor)
                .combinedClickable(
                    enabled = enabled,
                    onClick = { if (showVoice) onVoiceClick?.invoke() else onClick() },
                    onLongClick = onLongClick.takeIf { !showVoice },
                ),
        ) {
            if (showVoice) {
                val label = stringResource(R.string.chat_page_voice_title)
                Canvas(Modifier.size(22.dp).semantics { contentDescription = label }) {
                    val heights = listOf(0.25f, 0.55f, 0.85f, 0.55f, 0.25f)
                    heights.forEachIndexed { index, fraction ->
                        val x = size.width * (index + 1) / (heights.size + 1)
                        val half = size.height * fraction / 2
                        drawLine(
                            color = contentColor,
                            start = Offset(x, center.y - half),
                            end = Offset(x, center.y + half),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }
            } else {
                Icon(
                    imageVector = if (showStop) HugeIcons.Cancel01 else HugeIcons.ArrowUp02,
                    contentDescription = stringResource(if (showStop) R.string.stop else R.string.send),
                    tint = contentColor,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun EditMessageRow(state: ChatInputState) {
    var isEditingReasoning by remember { mutableStateOf(false) }
    if (state.isEditing()) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = stringResource(R.string.editing))
                Spacer(Modifier.weight(1f))
                if (state.editingReasoning != null) {
                    TextButton(onClick = { isEditingReasoning = true }) {
                        Text(stringResource(R.string.chat_input_edit_reasoning))
                    }
                }
                Icon(
                    imageVector = HugeIcons.Cancel01,
                    contentDescription = stringResource(R.string.cancel_edit),
                    modifier = Modifier.clickable { state.clearInput() }
                )
            }
        }
    }

    val reasoningState = state.editingReasoning
    if (isEditingReasoning && reasoningState != null) {
        ReasoningEditor(textState = reasoningState) { isEditingReasoning = false }
    }
}

@Composable
private fun ComposerField(
    state: ChatInputState,
    modifier: Modifier,
    onAcceptCompletion: (() -> Boolean)?,
    completionImeAction: Boolean,
    onSendMessage: () -> Unit,
    leading: @Composable () -> Unit,
    trailing: @Composable RowScope.() -> Unit,
) {
    val settings = LocalSettings.current
    val filesManager: FilesManager = koinInject()
    val receiveContentListener = remember(
        settings.displaySetting.pasteLongTextAsFile, settings.displaySetting.pasteLongTextThreshold
    ) {
        ReceiveContentListener { transferableContent ->
            when {
                transferableContent.hasMediaType(MediaType.Image) -> {
                    transferableContent.consume { item ->
                        val uri = item.uri
                        if (uri != null) {
                            state.addImages(
                                filesManager.createChatFilesByContents(
                                    listOf(uri)
                                )
                            )
                        }
                        uri != null
                    }
                }

                settings.displaySetting.pasteLongTextAsFile && transferableContent.hasMediaType(MediaType.Text) -> {
                    transferableContent.consume { item ->
                        val text = item.text?.toString()
                        if (text != null && text.length > settings.displaySetting.pasteLongTextThreshold) {
                            val document = filesManager.createChatTextFile(text)
                            state.addFiles(listOf(document))
                            true
                        } else {
                            false
                        }
                    }
                }

                else -> transferableContent
            }
        }
    }

    val textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    val textMeasurer = rememberTextMeasurer()
    val horizontalPadding = 6.dp
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            Box { leading() }
            Row(verticalAlignment = Alignment.CenterVertically, content = trailing)
            BasicTextField(
                state = state.textContent,
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("chat_input")
                    .contentReceiver(receiveContentListener),
                textStyle = textStyle,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 10),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = when {
                        settings.displaySetting.sendOnEnter -> ImeAction.Send
                        completionImeAction -> ImeAction.Done
                        else -> ImeAction.Default
                    },
                ),
                onKeyboardAction = {
                    if (onAcceptCompletion?.invoke() != true) {
                        if (settings.displaySetting.sendOnEnter && !state.isEmpty()) {
                            onSendMessage()
                        } else if (completionImeAction && !settings.displaySetting.sendOnEnter) {
                            state.textContent.edit {
                                val start = selection.min
                                replace(start, selection.max, "\n")
                                selection = TextRange(start + 1)
                            }
                        }
                    }
                },
                decorator = { innerTextField ->
                    Box(
                        modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 6.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (state.textContent.text.isEmpty()) {
                            Text(
                                text = stringResource(R.string.chat_input_placeholder),
                                style = textStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    }
                },
            )
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val left = measurables[0].measure(loose)
        val right = measurables[1].measure(loose.copy(maxWidth = width - left.width))
        val inlineWidth = width - left.width - right.width
        val text = state.textContent.text.toString()
        // 始终按单行位置测量，避免切到全宽后又因文字放得下而切回来。
        val multiline = text.isNotEmpty() && textMeasurer.measure(
            text = text,
            style = textStyle,
            maxLines = 1,
            constraints = Constraints(maxWidth = (inlineWidth - 2 * horizontalPadding.roundToPx()).coerceAtLeast(0)),
        ).hasVisualOverflow
        val toolbarHeight = maxOf(left.height, right.height)
        val input = measurables[2].measure(
            loose.copy(
                maxWidth = if (multiline) width else inlineWidth,
                maxHeight = if (multiline && loose.hasBoundedHeight) {
                    (loose.maxHeight - toolbarHeight).coerceAtLeast(0)
                } else {
                    loose.maxHeight
                },
            )
        )
        val toolbarTop = if (multiline) input.height else 0
        val height = if (multiline) input.height + toolbarHeight else maxOf(input.height, toolbarHeight)
        val controlsCenter = toolbarTop + (height - toolbarTop) / 2
        layout(width, height) {
            left.placeRelative(0, controlsCenter - left.height / 2)
            right.placeRelative(width - right.width, controlsCenter - right.height / 2)
            input.placeRelative(
                x = if (multiline) 0 else left.width,
                y = if (multiline) 0 else controlsCenter - input.height / 2,
            )
        }
    }
}

@Composable
private fun ReasoningEditor(
    textState: TextFieldState,
    onDone: () -> Unit
) {
    BasicAlertDialog(
        onDismissRequest = {
            onDone()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
            verticalArrangement = Arrangement.Bottom
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 800.dp)
                    .fillMaxHeight(0.9f),
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .padding(8.dp)
                        .fillMaxSize(),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row {
                        TextButton(
                            onClick = {
                                onDone()
                            }) {
                            Text(stringResource(R.string.chat_page_save))
                        }
                    }
                    TextField(
                        state = textState,
                        modifier = Modifier
                            .padding(bottom = 2.dp)
                            .fillMaxSize(),
                        shape = RoundedCornerShape(32.dp),
                        placeholder = {
                            Text(stringResource(R.string.chat_input_reasoning_placeholder))
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                        ),
                        colors = TextFieldDefaults.colors().copy(
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                        ),
                    )
                }
            }
        }
    }
}
