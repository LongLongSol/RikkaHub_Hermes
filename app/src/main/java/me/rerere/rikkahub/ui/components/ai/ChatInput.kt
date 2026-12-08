package me.rerere.rikkahub.ui.components.ai

import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.chrisbanes.haze.HazeState
import kotlin.math.roundToInt
import kotlin.uuid.Uuid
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
    @Suppress("UNUSED_PARAMETER") allowKeyboardRestore: Boolean = true,
    voiceState: VoiceSessionState = VoiceSessionState(),
    onStopVoiceMode: () -> Unit = {},
    hermesDictationEnabled: Boolean = false,
    hermesPaletteExpected: Boolean = hermesDictationEnabled,
    sendBlocked: Boolean = false,
    onHermesDictationStatus: (String?) -> Unit = {},
    aboveInput: @Composable () -> Unit = {},
    imeEnabled: Boolean = true,
    onInputFocusChanged: (Boolean) -> Unit = {},
) {
    val toaster = LocalToaster.current
    val containerColor = MaterialTheme.colorScheme.surfaceContainerLow

    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var hermesFieldFocused by remember { mutableStateOf(false) }
    val latestOnInputFocusChanged by rememberUpdatedState(onInputFocusChanged)
    DisposableEffect(Unit) {
        onDispose {
            latestOnInputFocusChanged(false)
        }
    }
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

    val imeInsets = WindowInsets.ime
    val navigationBars = WindowInsets.navigationBars
    val toggleGuard = remember { AttachmentToggleGuard() }
    val currentDrawerOpen by rememberUpdatedState(attachmentDrawerOpen)
    val inputAnchorBoundsState = remember { mutableStateOf<IntRect?>(null) }

    fun toggleDrawer() {
        if (toggleGuard.suppressNextToggle) {
            toggleGuard.suppressNextToggle = false
            if (attachmentDrawerOpen) onAttachmentDrawerOpenChange(false)
            return
        }
        onAttachmentDrawerOpenChange(!attachmentDrawerOpen)
    }

    fun dismissDrawer() {
        if (attachmentDrawerOpen) onAttachmentDrawerOpenChange(false)
    }

    BackHandler(enabled = attachmentDrawerOpen) {
        onAttachmentDrawerOpenChange(false)
    }

    // 输入栏底部 inset 仅跟随系统键盘与导航栏，不随加号弹层变化，保证输入框位置零跳动。
    // 非归属面板由外层 consumeWindowInsets 消费 IME，此处仍以 union 计算以保留导航栏底边距。
    val bottomInsets = remember(imeInsets, navigationBars) {
        imeInsets.union(navigationBars).only(WindowInsetsSides.Bottom)
    }
    val scrimBottomInsets = remember(bottomInsets, navigationBars, imeEnabled) {
        if (imeEnabled) bottomInsets else navigationBars.only(WindowInsetsSides.Bottom)
    }
    val popupImeInsets = remember(imeInsets, imeEnabled) {
        if (imeEnabled) imeInsets else WindowInsets(0, 0, 0, 0)
    }
    fun finishInput() {
        dismissDrawer()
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
    val scrimBrushCache = remember(scrimColor) {
        ScrimBrushCache(listOf(scrimColor.copy(alpha = 0f), scrimColor))
    }
    Surface(
        color = Color.Transparent,
        modifier = modifier.drawBehind {
            val endY = (size.height - scrimBottomInsets.getBottom(this)).coerceAtLeast(1f)
            drawRect(scrimBrushCache.get(endY))
        },
    ) {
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
            Box(modifier = Modifier.fillMaxWidth()) {
                val anchorBoundsModifier = if (attachmentDrawerOpen) {
                    Modifier.onGloballyPositioned { coordinates ->
                        if (!coordinates.isAttached) return@onGloballyPositioned
                        val rect = coordinates.boundsInWindow()
                        val next = IntRect(
                            left = rect.left.roundToInt(),
                            top = rect.top.roundToInt(),
                            right = rect.right.roundToInt(),
                            bottom = rect.bottom.roundToInt(),
                        )
                        if (inputAnchorBoundsState.value != next) {
                            inputAnchorBoundsState.value = next
                        }
                    }
                } else {
                    Modifier
                }
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(anchorBoundsModifier)
                        .clip(ChatInputContainerShape)
                        .chatInputHaze(
                            hazeState = hazeState,
                            displaySetting = settings.displaySetting,
                            containerColor = containerColor,
                            shape = ChatInputContainerShape,
                        ),
                    shape = ChatInputContainerShape,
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
                                .onFocusChanged { focus ->
                                    hermesFieldFocused = focus.isFocused
                                    palette?.onFocusChanged(focus.isFocused)
                                    latestOnInputFocusChanged(focus.isFocused)
                                }
                                .then(
                                    if (palette != null && !suppressPalette) {
                                        Modifier.onPreviewKeyEvent { event ->
                                            if (
                                                (event.key == Key.Enter || event.key == Key.NumPadEnter) &&
                                                event.isShiftPressed
                                            ) {
                                                false
                                            } else {
                                                palette.onKeyEvent(event)
                                            }
                                        }
                                    } else {
                                        Modifier
                                    }
                                ),
                            onAcceptCompletion = palette?.takeUnless { suppressPalette }?.let { it::acceptEnter },
                            onSendMessage = { if (!composerBlocked) sendMessage() },
                            leading = {
                                IconToggleButton(
                                    checked = attachmentDrawerOpen,
                                    onCheckedChange = { toggleDrawer() },
                                    modifier = Modifier
                                        .focusProperties { canFocus = false }
                                        .pointerInput(toggleGuard) {
                                            awaitEachGesture {
                                                awaitFirstDown(
                                                    requireUnconsumed = false,
                                                    pass = PointerEventPass.Initial,
                                                )
                                                val dismissedJustNow =
                                                    SystemClock.uptimeMillis() -
                                                        toggleGuard.lastOutsideDismissUptimeMs <=
                                                        OUTSIDE_DISMISS_TOGGLE_GUARD_MS
                                                toggleGuard.suppressNextToggle =
                                                    currentDrawerOpen || dismissedJustNow
                                            }
                                        },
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

                if (attachmentDrawerOpen) {
                    AttachmentSheetPopup(
                        inputAnchorBoundsState = inputAnchorBoundsState,
                        imeInsets = popupImeInsets,
                        navigationBars = navigationBars,
                        onDismissRequest = {
                            toggleGuard.lastOutsideDismissUptimeMs = SystemClock.uptimeMillis()
                            onAttachmentDrawerOpenChange(false)
                        },
                        content = {
                            attachmentDrawer(::dismissDrawer)
                        },
                    )
                }
            }
        }
    }
}

private const val OUTSIDE_DISMISS_TOGGLE_GUARD_MS = 100L
private val ChatInputContainerShape = RoundedCornerShape(28.dp)
private val AttachmentSheetShape = RoundedCornerShape(24.dp)
private val VoiceWaveBarHeights = floatArrayOf(0.25f, 0.55f, 0.85f, 0.55f, 0.25f)

private class AttachmentToggleGuard {
    var lastOutsideDismissUptimeMs: Long = 0L
    var suppressNextToggle: Boolean = false
}

private class ScrimBrushCache(private val colors: List<Color>) {
    private var cachedEndY: Float = Float.NaN
    private var cachedBrush: Brush? = null

    fun get(endY: Float): Brush {
        val existing = cachedBrush
        if (existing != null && cachedEndY == endY) return existing
        return Brush.verticalGradient(
            colors = colors,
            startY = 0f,
            endY = endY,
        ).also {
            cachedEndY = endY
            cachedBrush = it
        }
    }
}

private data class AttachmentPopupMetrics(
    val safeTopPx: Int,
    val imeVisible: Boolean,
    val availableBelowPx: Int,
    val availableAbovePx: Int,
)

private fun computeAttachmentPopupMetrics(
    windowHeightPx: Int,
    imeBottomPx: Int,
    imeTargetBottomPx: Int,
    navBottomPx: Int,
    statusBarTopPx: Int,
    anchorBounds: IntRect?,
    gapPx: Int,
    fallbackInputHeightPx: Int,
): AttachmentPopupMetrics {
    val safeTopPx = statusBarTopPx + gapPx

    // 仅当软键盘已展开且未处于收起动画中，才把键盘可用高度（扣除导航栏）视为向下覆盖区域。
    // 无软键盘或使用外接/硬件键盘时 imeBottomPx <= navBottomPx，统一向上弹出。
    val imeVisible = imeBottomPx > navBottomPx && imeTargetBottomPx > navBottomPx
    val effectiveImeBottomPx = if (imeVisible) minOf(imeBottomPx, imeTargetBottomPx) else 0
    val keyboardUsablePx = (effectiveImeBottomPx - navBottomPx).coerceAtLeast(0)

    val availableBelowPx = if (imeVisible) {
        val belowAnchorPx = if (anchorBounds != null && windowHeightPx > 0) {
            (windowHeightPx - navBottomPx - (anchorBounds.bottom + gapPx)).coerceAtLeast(0)
        } else {
            keyboardUsablePx
        }
        minOf(keyboardUsablePx, belowAnchorPx)
    } else {
        0
    }

    val availableAbovePx = if (anchorBounds != null) {
        (anchorBounds.top - gapPx - safeTopPx).coerceAtLeast(0)
    } else if (windowHeightPx > 0) {
        (windowHeightPx - maxOf(effectiveImeBottomPx, navBottomPx) - safeTopPx - fallbackInputHeightPx)
            .coerceAtLeast(0)
    } else {
        0
    }

    return AttachmentPopupMetrics(
        safeTopPx = safeTopPx,
        imeVisible = imeVisible,
        availableBelowPx = availableBelowPx,
        availableAbovePx = availableAbovePx,
    )
}

private class AttachmentPopupClampState {
    var lastAvailableAbovePx: Int = -1
    var lastAvailableBelowPx: Int = -1
    var forceUpwardClamp by mutableStateOf(false)

    fun resetIfSpaceChanged(availableAbovePx: Int, availableBelowPx: Int) {
        if (lastAvailableAbovePx != availableAbovePx || lastAvailableBelowPx != availableBelowPx) {
            lastAvailableAbovePx = availableAbovePx
            lastAvailableBelowPx = availableBelowPx
            forceUpwardClamp = false
        }
    }
}

@Composable
private fun AttachmentSheetPopup(
    inputAnchorBoundsState: MutableState<IntRect?>,
    imeInsets: WindowInsets,
    navigationBars: WindowInsets,
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val windowInfo = LocalWindowInfo.current
    val imeTargetInsets = WindowInsets.imeAnimationTarget
    val statusBars = WindowInsets.statusBars

    val gapPx = remember(density) { with(density) { 6.dp.roundToPx() } }
    val horizontalFallbackPaddingPx = remember(density) { with(density) { 6.dp.roundToPx() } }
    val fallbackInputHeightPx = remember(density) { with(density) { 72.dp.roundToPx() } }
    val clampState = remember { AttachmentPopupClampState() }

    DisposableEffect(inputAnchorBoundsState) {
        onDispose { inputAnchorBoundsState.value = null }
    }

    val positionProvider = remember(
        density,
        windowInfo,
        imeInsets,
        imeTargetInsets,
        navigationBars,
        statusBars,
        gapPx,
        fallbackInputHeightPx,
        clampState,
    ) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val windowHeightPx = windowInfo.containerSize.height.takeIf { it > 0 } ?: windowSize.height
                val metrics = computeAttachmentPopupMetrics(
                    windowHeightPx = windowHeightPx,
                    imeBottomPx = imeInsets.getBottom(density),
                    imeTargetBottomPx = imeTargetInsets.getBottom(density),
                    navBottomPx = navigationBars.getBottom(density),
                    statusBarTopPx = statusBars.getTop(density),
                    anchorBounds = anchorBounds,
                    gapPx = gapPx,
                    fallbackInputHeightPx = fallbackInputHeightPx,
                )
                val expandDown = !clampState.forceUpwardClamp &&
                    metrics.imeVisible &&
                    metrics.availableBelowPx > 0 &&
                    popupContentSize.height > 0 &&
                    popupContentSize.height < metrics.availableBelowPx

                val x = anchorBounds.left.coerceIn(
                    0,
                    (windowSize.width - popupContentSize.width).coerceAtLeast(0),
                )
                val y = if (expandDown) {
                    anchorBounds.bottom + gapPx
                } else {
                    (anchorBounds.top - gapPx - popupContentSize.height).coerceAtLeast(metrics.safeTopPx)
                }
                return IntOffset(x, y)
            }
        }
    }

    val reveal = remember { MutableTransitionState(false).apply { targetState = true } }

    // 不夺焦 Popup（FLAG_NOT_FOCUSABLE）保证输入法不收起；clippingEnabled = false 允许向下覆盖键盘区域。
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = true,
            clippingEnabled = false,
        ),
    ) {
        AnimatedVisibility(
            visibleState = reveal,
            enter = fadeIn(),
        ) {
            Surface(
                modifier = Modifier.layout { measurable, constraints ->
                    val anchorBounds = inputAnchorBoundsState.value
                    val windowHeightPx = windowInfo.containerSize.height
                    val metrics = computeAttachmentPopupMetrics(
                        windowHeightPx = windowHeightPx,
                        imeBottomPx = imeInsets.getBottom(this),
                        imeTargetBottomPx = imeTargetInsets.getBottom(this),
                        navBottomPx = navigationBars.getBottom(this),
                        statusBarTopPx = statusBars.getTop(this),
                        anchorBounds = anchorBounds,
                        gapPx = gapPx,
                        fallbackInputHeightPx = fallbackInputHeightPx,
                    )

                    // 矮屏横屏下可能出现 availableBelowPx > availableAbovePx：
                    // 若内容放不进键盘区域而改走向上弹，锁存为按 availableAbovePx 限高，避免收缩后反向抖动。
                    clampState.resetIfSpaceChanged(metrics.availableAbovePx, metrics.availableBelowPx)
                    val clampedUpward = clampState.forceUpwardClamp
                    val measureMaxHeightPx = when {
                        clampedUpward || !metrics.imeVisible || metrics.availableBelowPx <= 0 ->
                            metrics.availableAbovePx
                        else -> maxOf(metrics.availableAbovePx, metrics.availableBelowPx)
                    }

                    val targetWidthPx = if (anchorBounds != null && anchorBounds.width > 0) {
                        anchorBounds.width.coerceIn(constraints.minWidth, constraints.maxWidth)
                    } else if (constraints.hasBoundedWidth) {
                        (constraints.maxWidth - horizontalFallbackPaddingPx * 2)
                            .coerceAtLeast(0)
                            .coerceIn(constraints.minWidth, constraints.maxWidth)
                    } else if (windowInfo.containerSize.width > 0) {
                        (windowInfo.containerSize.width - horizontalFallbackPaddingPx * 2)
                            .coerceAtLeast(0)
                            .coerceIn(constraints.minWidth, constraints.maxWidth)
                    } else {
                        null
                    }
                    val targetMaxHeightPx = if (windowHeightPx > 0 || measureMaxHeightPx > 0) {
                        measureMaxHeightPx.coerceAtLeast(1).coerceIn(constraints.minHeight, constraints.maxHeight)
                    } else {
                        constraints.maxHeight
                    }

                    val childConstraints = if (targetWidthPx != null) {
                        constraints.copy(
                            minWidth = targetWidthPx,
                            maxWidth = targetWidthPx,
                            minHeight = constraints.minHeight,
                            maxHeight = targetMaxHeightPx,
                        )
                    } else {
                        constraints.copy(
                            minHeight = constraints.minHeight,
                            maxHeight = targetMaxHeightPx,
                        )
                    }
                    val placeable = measurable.measure(childConstraints)

                    if (
                        !clampedUpward &&
                        metrics.imeVisible &&
                        metrics.availableBelowPx > metrics.availableAbovePx &&
                        metrics.availableAbovePx > 0 &&
                        placeable.height >= metrics.availableBelowPx
                    ) {
                        clampState.forceUpwardClamp = true
                    }

                    layout(placeable.width, placeable.height) {
                        placeable.placeRelative(0, 0)
                    }
                },
                shape = AttachmentSheetShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Box(modifier = Modifier.padding(top = 8.dp)) {
                    content()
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
                    for (index in VoiceWaveBarHeights.indices) {
                        val fraction = VoiceWaveBarHeights[index]
                        val x = size.width * (index + 1) / (VoiceWaveBarHeights.size + 1)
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

/**
 * 统一回车键位：Enter 发送，Shift+Enter 插入换行。
 * 硬件键盘及直接派发 KEYCODE_ENTER 的软键盘均走此入口，与软键盘 ImeAction.Send 保持一致。
 */
internal fun Modifier.enterToSendKeyHandler(
    onSend: () -> Unit,
    onNewLine: () -> Unit,
): Modifier = onPreviewKeyEvent { event ->
    if (event.key != Key.Enter && event.key != Key.NumPadEnter) return@onPreviewKeyEvent false
    when (event.type) {
        KeyEventType.KeyDown -> {
            when {
                event.isShiftPressed -> {
                    onNewLine()
                    true
                }
                !event.isAltPressed && !event.isCtrlPressed && !event.isMetaPressed -> {
                    if (event.nativeKeyEvent.repeatCount == 0) {
                        onSend()
                    }
                    true
                }
                else -> false
            }
        }
        KeyEventType.KeyUp -> {
            event.isShiftPressed || (!event.isAltPressed && !event.isCtrlPressed && !event.isMetaPressed)
        }
        else -> false
    }
}

@Composable
private fun ComposerField(
    state: ChatInputState,
    modifier: Modifier,
    onAcceptCompletion: (() -> Boolean)?,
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

    fun submitFromKeyboard() {
        if (onAcceptCompletion?.invoke() != true && !state.isEmpty()) {
            onSendMessage()
        }
    }

    fun insertNewLine() {
        state.textContent.edit {
            val start = selection.min
            replace(start, selection.max, "\n")
            selection = TextRange(start + 1)
        }
    }

    val bodyLarge = MaterialTheme.typography.bodyLarge
    val onSurface = MaterialTheme.colorScheme.onSurface
    val textStyle = remember(bodyLarge, onSurface) { bodyLarge.copy(color = onSurface) }
    val primaryColor = MaterialTheme.colorScheme.primary
    val cursorBrush = remember(primaryColor) { SolidColor(primaryColor) }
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
                    .enterToSendKeyHandler(
                        onSend = ::submitFromKeyboard,
                        onNewLine = ::insertNewLine,
                    )
                    .contentReceiver(receiveContentListener),
                textStyle = textStyle,
                cursorBrush = cursorBrush,
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 10),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Send,
                ),
                onKeyboardAction = { submitFromKeyboard() },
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
