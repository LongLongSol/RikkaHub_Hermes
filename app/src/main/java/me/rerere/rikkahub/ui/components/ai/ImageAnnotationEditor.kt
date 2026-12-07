package me.rerere.rikkahub.ui.components.ai

import android.net.Uri
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
    val images = remember { state.messageContent.filterIsInstance<UIMessagePart.Image>() }
    if (images.isEmpty()) return
    val initialPage = remember { images.indexOfFirst { it === start }.coerceAtLeast(0) }
    val annotations = remember { mutableStateMapOf<Int, List<ImageAnnotation>>() }
    val drawings = remember { mutableStateMapOf<Int, Uri>() }
    var annotating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<AnnotationEdit?>(null) }
    var dragging by remember { mutableStateOf<AnnotationDrag?>(null) }
    var dismissAfterDrawing by remember { mutableStateOf(false) }
    var drawingOn by remember { mutableStateOf<Int?>(null) }
    var preparingDrawing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val saveFailed = stringResource(R.string.image_preview_save_failed)

    DisposableEffect(filesManager) {
        onDispose { filesManager.deleteChatFiles(drawings.values.toList()) }
    }

    fun notes(page: Int) = annotations[page] ?: images[page].imageAnnotations()

    fun positionOf(edit: AnnotationEdit): Offset =
        dragging?.takeIf { it.page == edit.page && it.index == edit.index }?.position ?: edit.position

    fun saveAndDismiss() {
        editing = null
        if (preparingDrawing) {
            dismissAfterDrawing = true
            return
        }

        val changedPages = annotations.keys + drawings.keys
        if (changedPages.isNotEmpty()) {
            val parts = state.messageContent
            val updatedParts = parts.toMutableList()
            val replacedImages = mutableListOf<UIMessagePart.Image>()
            var missingImage = false
            for (page in changedPages) {
                val part = images[page]
                val index = parts.indexOfFirst { it === part }
                if (index < 0) {
                    missingImage = true
                    continue
                }
                val drawing = drawings.remove(page)
                updatedParts[index] = part.copy(url = drawing?.toString() ?: part.url)
                    .withImageAnnotations(notes(page))
                if (drawing != null) replacedImages.add(part)
            }
            state.messageContent = updatedParts
            val remainingImageUrls = updatedParts.filterIsInstance<UIMessagePart.Image>().map { it.url }.toSet()
            val obsoleteDrawings = replacedImages
                .filter { it.url !in remainingImageUrls && state.shouldDeleteFileOnRemove(it) }
                .map { it.url.toUri() }
                .distinct()
            if (obsoleteDrawings.isNotEmpty()) filesManager.deleteChatFiles(obsoleteDrawings)
            if (missingImage) toaster.show(saveFailed, type = ToastType.Error)
        }
        onDismiss()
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
        onCanvasTap = if (activeEdit == null) null else ({
            if (editing === activeEdit) editing = null
        }),
        onDismissRequest = ::saveAndDismiss,
        toolbar = if (!canDraw) null else { page ->
            ImageAnnotationAction(
                HugeIcons.BubbleChat,
                R.string.image_preview_annotate,
                enabled = !preparingDrawing,
                selected = annotating,
            ) {
                editing = null
                annotating = !annotating
            }
            ImageAnnotationAction(HugeIcons.PaintBoard, R.string.image_preview_draw, enabled = !preparingDrawing) {
                editing = null
                drawingOn = page
            }
        },
        imageOverlay = { page, imageSize, currentPage ->
            val pageNotes = notes(page)
            val edit = activeEdit?.takeIf { it.page == page }
            val draft = edit?.takeIf { it.index == pageNotes.size }
            val pins = if (draft == null) pageNotes else pageNotes + ImageAnnotation(
                x = draft.position.x,
                y = draft.position.y,
                text = "",
            )
            val drag = dragging?.takeIf { it.page == page }
            val editable = currentPage && canDraw && !preparingDrawing
            ImageAnnotationOverlay(
                imageSize = imageSize,
                annotations = pins,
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
                key(edit.page, edit.index) {
                    ImageAnnotationInput(
                        position = positionOf(edit),
                        zoom = zoom,
                        initialText = edit.text,
                        onConfirm = { text ->
                            val position = positionOf(edit)
                            val note = ImageAnnotation(position.x, position.y, text)
                            annotations[page] = notes(page).toMutableList().apply {
                                if (edit.index == size) add(note) else this[edit.index] = note
                            }
                            editing = null
                        },
                        onDelete = {
                            val notes = notes(page)
                            if (edit.index < notes.size) {
                                annotations[page] = notes.toMutableList().apply { removeAt(edit.index) }
                            }
                            editing = null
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
