package me.rerere.rikkahub.ui.components.ai

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.FloppyDisk
import me.rerere.hugeicons.stroke.PaintBoard
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.ui.components.ui.ImagePreviewDialog
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.ui.sketch.SketchDialog
import me.rerere.ui.toast.ToastType
import java.io.IOException

private data class AnnotationEdit(
    val page: Int,
    val index: Int?,
    val x: Float,
    val y: Float,
    val text: String = "",
)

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
    var drawingOn by remember { mutableStateOf<Int?>(null) }
    var preparingDrawing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val saved = stringResource(R.string.image_preview_saved)
    val saveFailed = stringResource(R.string.image_preview_save_failed)

    DisposableEffect(filesManager) {
        onDispose { filesManager.deleteChatFiles(drawings.values.toList()) }
    }

    fun notes(page: Int) = annotations[page] ?: images[page].imageAnnotations()

    fun save(page: Int) {
        val part = images[page]
        val parts = state.messageContent
        val index = parts.indexOfFirst { it === part }
        if (index < 0) {
            toaster.show(saveFailed, type = ToastType.Error)
            return
        }
        val drawing = drawings.remove(page)
        val updated = part.copy(url = drawing?.toString() ?: part.url).withImageAnnotations(notes(page))
        state.messageContent = parts.toMutableList().apply { this[index] = updated }
        images[page] = updated
        annotations.remove(page)
        if (
            drawing != null && state.shouldDeleteFileOnRemove(part) &&
            state.messageContent.none { it is UIMessagePart.Image && it.url == part.url }
        ) {
            filesManager.deleteChatFiles(listOf(part.url.toUri()))
        }
        toaster.show(saved, type = ToastType.Success)
    }

    ImagePreviewDialog(
        images = images.mapIndexed { page, part -> drawings[page]?.toString() ?: part.url },
        initialPage = initialPage,
        onDismissRequest = onDismiss,
        toolbar = if (!canDraw) null else { page ->
            ImageAnnotationAction(HugeIcons.FloppyDisk, R.string.chat_page_save, enabled = !preparingDrawing) {
                save(page)
            }
            ImageAnnotationAction(
                HugeIcons.BubbleChat,
                R.string.image_preview_annotate,
                enabled = !preparingDrawing,
                selected = annotating,
            ) {
                annotating = !annotating
            }
            ImageAnnotationAction(HugeIcons.PaintBoard, R.string.image_preview_draw, enabled = !preparingDrawing) {
                drawingOn = page
            }
        },
        imageOverlay = { page, imageSize ->
            val notes = notes(page)
            ImageAnnotationOverlay(
                imageSize = imageSize,
                annotations = notes,
                onPlace = if (canDraw && annotating && !preparingDrawing) { x, y ->
                    editing = AnnotationEdit(page, null, x, y)
                } else null,
                onOpen = if (canDraw && !preparingDrawing) { index ->
                    val note = notes[index]
                    editing = AnnotationEdit(page, index, note.x, note.y, note.text)
                } else null,
            )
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

    editing?.let { edit ->
        ImageAnnotationInput(
            edit = edit,
            onDismiss = { editing = null },
            onConfirm = { text ->
                annotations[edit.page] = notes(edit.page).toMutableList().apply {
                    val note = ImageAnnotation(edit.x, edit.y, text)
                    if (edit.index == null) add(note) else this[edit.index] = note
                }
                editing = null
            },
            onDelete = {
                edit.index?.let { index ->
                    annotations[edit.page] = notes(edit.page).toMutableList().apply { removeAt(index) }
                }
                editing = null
            },
        )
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

@Composable
private fun ImageAnnotationInput(
    edit: AnnotationEdit,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    onDelete: () -> Unit,
) {
    var text by remember(edit) {
        mutableStateOf(TextFieldValue(edit.text, TextRange(edit.text.length)))
    }
    fun submit() {
        val trimmed = text.text.trim()
        if (trimmed.isNotEmpty()) onConfirm(trimmed)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.image_preview_annotate)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .enterToSendKeyHandler(
                            onSend = ::submit,
                            onNewLine = {
                                val start = text.selection.min.coerceIn(0, text.text.length)
                                val end = text.selection.max.coerceIn(start, text.text.length)
                                text = text.copy(
                                    text = text.text.replaceRange(start, end, "\n"),
                                    selection = TextRange(start + 1),
                                    composition = null,
                                )
                            },
                        ),
                    label = { Text(stringResource(R.string.image_preview_annotation_text)) },
                    minLines = 2,
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submit() }),
                )
                if (edit.index != null) {
                    TextButton(onClick = onDelete) {
                        Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = ::submit, enabled = text.text.isNotBlank()) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
