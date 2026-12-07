package me.rerere.rikkahub.ui.components.ai

import android.net.Uri
import android.os.Build
import android.speech.SpeechRecognizer
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.net.toUri
import com.jvziyaoyao.scale.zoomable.zoomable.ZoomableViewState
import java.io.IOException
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessagePart
import me.rerere.asr.ASRState
import me.rerere.asr.ASRStatus
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowUp02
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Delete02
import me.rerere.hugeicons.stroke.Mic01
import me.rerere.hugeicons.stroke.PaintBoard
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.ui.components.ui.ImagePreviewDialog
import me.rerere.rikkahub.ui.components.ui.KeepScreenOn
import me.rerere.rikkahub.ui.components.ui.permission.PermissionManager
import me.rerere.rikkahub.ui.components.ui.permission.PermissionRecordAudio
import me.rerere.rikkahub.ui.components.ui.permission.rememberPermissionState
import me.rerere.rikkahub.ui.context.LocalASRState
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.utils.SoundEffectPlayer
import me.rerere.ui.sketch.SketchDialog
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject

// 对齐 Material 3 Small 圆角（8dp），与站内信息卡片/预览块一致，同时避免裁剪图片四角内容。
private val AnnotationImageCornerRadius = 8.dp
// 图片舞台最大占安全区域高度的 72%，并在 ImagePreviewDialog 内与上下 64dp 安全区取较小值。
private const val AnnotationImageMaxHeightFraction = 0.72f

private data class AnnotationEdit(
    val page: Int,
    val index: Int,
    val position: Offset,
    val text: String = "",
)

private data class AnnotationDrag(val page: Int, val index: Int, val position: Offset)

@Composable
internal fun ImageAnnotationEditor(
    state: ChatInputState,
    filesManager: FilesManager,
    start: UIMessagePart.Image,
    canDraw: Boolean,
    onDismiss: () -> Unit,
) {
    val images = remember {
        mutableStateListOf<UIMessagePart.Image>().apply {
            addAll(state.messageContent.filterIsInstance<UIMessagePart.Image>())
        }
    }
    if (images.isEmpty()) return
    val initialPage = remember { images.indexOfFirst { it === start }.coerceAtLeast(0) }
    val annotations = remember { mutableStateMapOf<Int, List<ImageAnnotation>>() }
    val drawings = remember { mutableStateMapOf<Int, Uri>() }
    var annotating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<AnnotationEdit?>(null) }
    var dragging by remember { mutableStateOf<AnnotationDrag?>(null) }
    var dismissAfterDrawing by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf(false) }
    var drawingOn by remember { mutableStateOf<Int?>(null) }
    var preparingDrawing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val saveFailed = stringResource(R.string.image_preview_save_failed)

    // 在 Dialog 外层（Activity 上下文）挂载语音与录音权限，与主 ChatInput 保持一致。
    val asr = LocalASRState.current
    val asrState by asr.state.collectAsState()
    val hapticFeedback = LocalHapticFeedback.current
    val soundEffectPlayer: SoundEffectPlayer = koinInject()
    LaunchedEffect(Unit) {
        soundEffectPlayer.preload(R.raw.asr_start, R.raw.asr_stop)
    }
    val asrPermission = rememberPermissionState(PermissionRecordAudio)
    PermissionManager(permissionState = asrPermission)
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
    if (asrState.isRecording) {
        KeepScreenOn()
    }

    DisposableEffect(filesManager, asr) {
        onDispose {
            if (asr.state.value.isRecording) asr.stop()
            filesManager.deleteChatFiles(drawings.values.toList())
        }
    }

    fun notes(page: Int) = annotations[page] ?: images[page].imageAnnotations()

    fun positionOf(edit: AnnotationEdit): Offset =
        dragging?.takeIf { it.page == edit.page && it.index == edit.index }?.position ?: edit.position

    fun stopRecordingIfNeeded() {
        if (asr.state.value.isRecording) asr.stop()
    }

    // 幂等保存：仅在批注列表或涂鸦相对最新已提交快照真正变化时写回；
    // 写回后同步更新 images[page] 并清理脏标记，重复调用为空操作。
    fun persistChanges(): Boolean {
        val candidatePages = (annotations.keys + drawings.keys).toList()
        if (candidatePages.isEmpty()) return true

        val parts = state.messageContent
        val updatedParts = parts.toMutableList()
        val replacedImages = mutableListOf<UIMessagePart.Image>()
        val committedPages = mutableListOf<Pair<Int, UIMessagePart.Image>>()
        val drawingsToRemove = mutableListOf<Int>()
        var anyPartModified = false
        var failed = false

        for (page in candidatePages) {
            val part = images[page]
            val targetNotes = notes(page)
            val drawing = drawings[page]
            val notesChanged = part.hasImageAnnotationsChanged(targetNotes)

            if (drawing == null && !notesChanged) {
                annotations.remove(page)
                continue
            }

            val index = parts.indexOfFirst { it === part }
            if (index < 0) {
                failed = true
                continue
            }

            val updated = runCatching {
                val withUrl = if (drawing != null) part.copy(url = drawing.toString()) else part
                if (notesChanged) withUrl.withImageAnnotations(targetNotes) else withUrl
            }.getOrElse {
                failed = true
                continue
            }

            updatedParts[index] = updated
            committedPages.add(page to updated)
            if (drawing != null) {
                drawingsToRemove.add(page)
                replacedImages.add(part)
            }
            anyPartModified = true
        }

        if (anyPartModified) {
            state.messageContent = updatedParts
            for ((page, updated) in committedPages) {
                images[page] = updated
                annotations.remove(page)
            }
            for (page in drawingsToRemove) {
                drawings.remove(page)
            }
            val remainingImageUrls = updatedParts.filterIsInstance<UIMessagePart.Image>().map { it.url }.toSet()
            val obsoleteDrawings = replacedImages
                .filter { it.url !in remainingImageUrls && state.shouldDeleteFileOnRemove(it) }
                .map { it.url.toUri() }
                .distinct()
            if (obsoleteDrawings.isNotEmpty()) filesManager.deleteChatFiles(obsoleteDrawings)
        }

        if (failed) {
            toaster.show(saveFailed, type = ToastType.Error)
            return false
        }
        return true
    }

    fun dismissEditing() {
        editing = null
        stopRecordingIfNeeded()
        persistChanges()
    }

    fun saveAndDismiss() {
        editing = null
        stopRecordingIfNeeded()
        if (preparingDrawing) {
            dismissAfterDrawing = true
            return
        }
        persistChanges()
        if (!dismissed) {
            dismissed = true
            onDismiss()
        }
    }

    LaunchedEffect(preparingDrawing, dismissAfterDrawing) {
        if (!preparingDrawing && dismissAfterDrawing) saveAndDismiss()
    }

    val activeEdit = editing
    ImagePreviewDialog(
        images = images.mapIndexed { page, part -> drawings[page]?.toString() ?: part.url },
        initialPage = initialPage,
        showCloseButton = true,
        pageChangesEnabled = activeEdit == null,
        imageCornerRadius = AnnotationImageCornerRadius,
        maxImageHeightFraction = AnnotationImageMaxHeightFraction,
        onCanvasTap = if (activeEdit == null) null else ({
            if (editing === activeEdit) dismissEditing()
        }),
        onOutsideImageTap = if (activeEdit == null) ({
            if (editing == null) saveAndDismiss()
        }) else null,
        onDismissRequest = ::saveAndDismiss,
        toolbar = if (!canDraw) null else { page ->
            ImageAnnotationAction(
                HugeIcons.BubbleChat,
                R.string.image_preview_annotate,
                enabled = !preparingDrawing,
                selected = annotating,
            ) {
                if (editing != null) dismissEditing()
                annotating = !annotating
            }
            ImageAnnotationAction(HugeIcons.PaintBoard, R.string.image_preview_draw, enabled = !preparingDrawing) {
                if (editing != null) dismissEditing()
                drawingOn = page
            }
        },
        imageOverlay = { page, imageSize, currentPage ->
            val pageNotes = notes(page)
            val edit = activeEdit?.takeIf { it.page == page }
            val draft = edit?.takeIf { it.index == pageNotes.size }
            val drag = dragging?.takeIf { it.page == page }
            val editable = currentPage && canDraw && !preparingDrawing
            ImageAnnotationOverlay(
                imageSize = imageSize,
                annotations = pageNotes,
                draftPosition = draft?.position,
                draggedIndex = drag?.index,
                draggedPosition = drag?.position,
                onPlace = if (editable && annotating && activeEdit == null) { position ->
                    editing = AnnotationEdit(page, pageNotes.size, position)
                } else null,
                onOpen = if (editable) { index ->
                    if (index != edit?.index) {
                        val note = pageNotes[index]
                        editing = AnnotationEdit(page, index, Offset(note.x, note.y), note.text)
                    }
                } else null,
                onDrag = { index, position -> dragging = AnnotationDrag(page, index, position) },
                onDragEnd = { index, position ->
                    if (dragging?.let { it.page == page && it.index == index } == true) dragging = null
                    if (position != null) {
                        val latestNotes = notes(page)
                        if (index < latestNotes.size) {
                            annotations[page] = latestNotes.toMutableList().apply {
                                this[index] = this[index].copy(x = position.x, y = position.y)
                            }
                        }
                        val currentEdit = editing
                        if (currentEdit?.page == page && currentEdit.index == index) {
                            editing = currentEdit.copy(position = position)
                        }
                    }
                },
            )
        },
        viewportOverlay = { page, zoom ->
            val edit = activeEdit?.takeIf { it.page == page }
            if (edit != null && zoom != null) {
                val isExisting = edit.index < notes(page).size
                key(edit.page, edit.index) {
                    AnnotationInputBar(
                        position = positionOf(edit),
                        zoom = zoom,
                        initialText = edit.text,
                        isExisting = isExisting,
                        asrState = asrState,
                        onStartAsr = { onTranscript ->
                            if (!asrPermission.allRequiredPermissionsGranted) {
                                asrPermission.requestPermissions()
                            } else {
                                asr.start(onTranscript)
                            }
                        },
                        onStopAsr = { asr.stop() },
                        onDictationError = { message ->
                            toaster.show(message = message, type = ToastType.Error)
                        },
                        onConfirm = { text ->
                            val trimmed = text.trim()
                            if (trimmed.isNotEmpty()) {
                                val position = positionOf(edit)
                                val note = ImageAnnotation(position.x, position.y, trimmed)
                                annotations[page] = notes(page).toMutableList().apply {
                                    if (edit.index == size) add(note) else this[edit.index] = note
                                }
                            }
                            editing = null
                            stopRecordingIfNeeded()
                        },
                        onCancel = {
                            editing = null
                            stopRecordingIfNeeded()
                        },
                        onDelete = {
                            val pageNotes = notes(page)
                            if (edit.index < pageNotes.size) {
                                annotations[page] = pageNotes.toMutableList().apply { removeAt(edit.index) }
                            }
                            editing = null
                            stopRecordingIfNeeded()
                        },
                    )
                }
            }
        },
    )

    drawingOn?.let { page ->
        SketchDialog(
            image = drawings[page] ?: images[page].url.toUri(),
            onDismiss = { drawingOn = null },
            onConfirm = { result ->
                drawingOn = null
                preparingDrawing = true
                scope.launch {
                    val jobScope = this
                    try {
                        // Keep ownership of the file if the preview closes while encoding.
                        withContext(NonCancellable) {
                            val uri = filesManager.createChatFileBySketch(result)
                            if (!jobScope.isActive) {
                                uri?.let { filesManager.deleteChatFiles(listOf(it)) }
                            } else if (uri != null) {
                                drawings.put(page, uri)?.let { filesManager.deleteChatFiles(listOf(it)) }
                            } else {
                                toaster.show(saveFailed, type = ToastType.Error)
                            }
                        }
                    } catch (_: IOException) {
                        toaster.show(saveFailed, type = ToastType.Error)
                    } finally {
                        preparingDrawing = false
                    }
                }
            },
        )
    }
}

@Composable
private fun AnnotationInputBar(
    position: Offset,
    zoom: ZoomableViewState,
    initialText: String,
    isExisting: Boolean,
    asrState: ASRState,
    onStartAsr: (onTranscript: (String) -> Unit) -> Unit,
    onStopAsr: () -> Unit,
    onDictationError: (String) -> Unit,
    onConfirm: (String) -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val text = rememberTextFieldState(initialText, TextRange(initialText.length))
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val onDeviceDictationAvailable = remember(context) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    }
    val isAsrRecording by rememberUpdatedState(asrState.isRecording)
    val currentStopAsr by rememberUpdatedState(onStopAsr)
    val placeholder = stringResource(R.string.image_preview_annotation_text)
    val colors = MaterialTheme.colorScheme

    LaunchedEffect(focusRequester) {
        focusRequester.requestFocus()
        keyboard?.show()
    }
    DisposableEffect(keyboard) {
        onDispose {
            keyboard?.hide()
            if (isAsrRecording) currentStopAsr()
        }
    }

    Layout(
        modifier = Modifier.fillMaxSize().zIndex(2f),
        content = {
            Surface(
                modifier = Modifier.pointerInput(Unit) {
                    detectTapGestures { /* 吸收输入栏内边距点击，防止穿透为输入栏外侧点击 */ }
                },
                shape = RoundedCornerShape(28.dp),
                color = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, colors.outlineVariant),
                shadowElevation = 4.dp,
            ) {
                Row(
                    modifier = Modifier.padding(
                        start = if (isExisting) 4.dp else 16.dp,
                        end = 4.dp,
                        top = 2.dp,
                        bottom = 2.dp,
                    ),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    if (isExisting) {
                        IconButton(onClick = onDelete) {
                            Icon(
                                imageVector = HugeIcons.Delete02,
                                contentDescription = stringResource(R.string.delete),
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    BasicTextField(
                        state = text,
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 12.dp)
                            .focusRequester(focusRequester)
                            .enterToSendKeyHandler(
                                onSend = { if (text.text.isNotBlank()) onConfirm(text.text.toString().trim()) },
                                onNewLine = {
                                    text.edit {
                                        val start = selection.min
                                        replace(start, selection.max, "\n")
                                        selection = TextRange(start + 1)
                                    }
                                },
                            ),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                        cursorBrush = SolidColor(colors.primary),
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 1, maxHeightInLines = 5),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Send,
                        ),
                        onKeyboardAction = {
                            if (text.text.isNotBlank()) onConfirm(text.text.toString().trim())
                        },
                        decorator = { innerTextField ->
                            Box {
                                if (text.text.isEmpty()) {
                                    Text(placeholder, color = colors.onSurfaceVariant, maxLines = 1)
                                }
                                innerTextField()
                            }
                        },
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (asrState.isAvailable || asrState.isRecording) {
                            AsrButton(
                                state = asrState,
                                onClick = {
                                    when (asrState.status) {
                                        ASRStatus.Listening -> onStopAsr()
                                        ASRStatus.Idle, ASRStatus.Error -> {
                                            val baseText = text.text.toString()
                                            onStartAsr { transcript ->
                                                val spacer =
                                                    if (baseText.isBlank() || transcript.isBlank()) "" else " "
                                                text.setTextAndPlaceCursorAtEnd(baseText + spacer + transcript)
                                            }
                                        }

                                        ASRStatus.Connecting, ASRStatus.Stopping -> {}
                                    }
                                },
                            )
                        } else if (onDeviceDictationAvailable) {
                            HermesDictation(
                                enabled = true,
                                onStatus = { status ->
                                    if (!status.isNullOrBlank() && !status.endsWith("…")) {
                                        onDictationError(status)
                                    }
                                },
                                onTranscript = { transcript ->
                                    val existing = text.text.toString()
                                    val spacer = if (existing.isBlank() || transcript.isBlank()) "" else " "
                                    text.setTextAndPlaceCursorAtEnd(existing + spacer + transcript)
                                },
                            )
                        } else {
                            IconButton(onClick = {}, enabled = false) {
                                Icon(
                                    imageVector = HugeIcons.Mic01,
                                    contentDescription = stringResource(R.string.asr_button_content_description),
                                )
                            }
                        }

                        AnimatedVisibility(
                            visible = !asrState.isRecording,
                            enter = fadeIn() + scaleIn(),
                            exit = fadeOut() + scaleOut(),
                        ) {
                            AnnotationPrimaryActionButton(
                                hasText = text.text.isNotBlank(),
                                isExisting = isExisting,
                                onConfirm = { onConfirm(text.text.toString().trim()) },
                                onAbort = { if (isExisting) onDelete() else onCancel() },
                            )
                        }
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val margin = 8.dp.roundToPx().coerceAtMost(width / 2)
        val reservedTop = 64.dp.roundToPx()
        val reservedBottom = 64.dp.roundToPx()
        val reserveControls = height >= reservedTop + reservedBottom + 52.dp.roundToPx()
        val top = if (reserveControls) reservedTop else 0
        val bottom = height - if (reserveControls) reservedBottom else 0
        val availableHeight = (bottom - top).coerceAtLeast(0)
        val capsuleWidth = (width - margin * 2).coerceAtMost(352.dp.roundToPx())
        val capsule = measurables.single().measure(
            Constraints(minWidth = capsuleWidth, maxWidth = capsuleWidth, maxHeight = availableHeight),
        )
        val gap = 12.dp.toPx()
        val pinRadius = AnnotationPinSize.toPx() / 2

        layout(width, height) {
            // 与 Scale 中心锚点变换保持一致；由于图片舞台居中，视口中心与图片舞台中心重合。
            val scale = zoom.scale.value
            val x = (position.x - 0.5f) * zoom.displayWidth * scale
            val y = (position.y - 0.5f) * zoom.displayHeight * scale
            val radians = Math.toRadians(zoom.rotation.value.toDouble())
            val pinX = width / 2f + zoom.offsetX.value + (x * cos(radians) - y * sin(radians)).toFloat()
            val pinY = height / 2f + zoom.offsetY.value + (x * sin(radians) + y * cos(radians)).toFloat()
            val clearance = pinRadius * scale + gap
            val below = (pinY + clearance).roundToInt()
            val above = (pinY - clearance).roundToInt() - capsule.height
            val left = (pinX - capsule.width / 2f).roundToInt().coerceIn(margin, width - margin - capsule.width)
            val preferredTop = if (below + capsule.height <= bottom) below else above
            val maxTop = (bottom - capsule.height).coerceAtLeast(top)
            capsule.place(left, preferredTop.coerceIn(top, maxTop))
        }
    }
}

// 复用主对话框 ChatInput.SendButton 的尺寸（48dp 触控区 / 38dp 圆形 / 22dp 图标）与状态配色：
// 有内容显示主色向上箭头确认；无内容显示错误容器色取消/中止图标。
@Composable
private fun AnnotationPrimaryActionButton(
    hasText: Boolean,
    isExisting: Boolean,
    onConfirm: () -> Unit,
    onAbort: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val showAbort = !hasText
    val containerColor = if (showAbort) colors.errorContainer else colors.primary
    val contentColor = if (showAbort) colors.onErrorContainer else colors.onPrimary
    val icon = if (showAbort) HugeIcons.Cancel01 else HugeIcons.ArrowUp02
    val contentDescription = stringResource(
        when {
            !showAbort -> R.string.send
            isExisting -> R.string.delete
            else -> R.string.cancel
        }
    )
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(containerColor)
                .clickable(role = Role.Button) {
                    if (showAbort) onAbort() else onConfirm()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = contentColor,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun RowScope.ImageAnnotationAction(
    icon: ImageVector,
    label: Int,
    enabled: Boolean,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.weight(1f),
        contentPadding = PaddingValues(0.dp),
        colors = if (selected) {
            ButtonDefaults.textButtonColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        } else {
            ButtonDefaults.textButtonColors()
        },
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text = stringResource(label),
            modifier = Modifier.weight(1f, fill = false),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
