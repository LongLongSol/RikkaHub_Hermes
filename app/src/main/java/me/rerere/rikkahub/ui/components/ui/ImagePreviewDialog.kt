package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import coil3.compose.rememberAsyncImagePainter
import com.jvziyaoyao.scale.image.pager.ImagePager
import com.jvziyaoyao.scale.image.viewer.AnyComposable
import com.jvziyaoyao.scale.zoomable.pager.rememberZoomablePagerState
import com.jvziyaoyao.scale.zoomable.zoomable.ZoomableViewState
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Download01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject

@Composable
fun ImagePreviewDialog(
    images: List<String>,
    initialPage: Int = 0,
    toolbar: (@Composable RowScope.(page: Int) -> Unit)? = null,
    imageOverlay: (@Composable (page: Int, imageSize: Size, currentPage: Boolean) -> Unit)? = null,
    showCloseButton: Boolean = false,
    pageChangesEnabled: Boolean = true,
    onCanvasTap: (() -> Unit)? = null,
    viewportOverlay: (@Composable BoxScope.(page: Int, zoom: ZoomableViewState?) -> Unit)? = null,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val filesManager: FilesManager = koinInject()
    val state = rememberZoomablePagerState(initialPage = initialPage) { images.size }
    val toaster = LocalToaster.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val canvasTap by rememberUpdatedState(onCanvasTap)
    val observeCanvasTap = if (onCanvasTap == null) Modifier else Modifier.pointerInput(Unit) {
        awaitEachGesture {
            // Observe without consuming so the probe and zoom can handle the same stream.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val onTap = canvasTap
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.singleOrNull() ?: break
                if (change.id != down.id ||
                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                    change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis
                ) {
                    break
                }
                if (!change.pressed) {
                    // A tap may already have opened a different probe during Main.
                    awaitPointerEvent(PointerEventPass.Final)
                    onTap?.invoke()
                    break
                }
            }
        }
    }
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = !showCloseButton,
        )
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (showCloseButton) Modifier.safeDrawingPadding() else Modifier)
                .onKeyEvent { event ->
                    !pageChangesEnabled && (event.key == Key.DirectionLeft || event.key == Key.DirectionRight)
                },
        ) {
            ImagePager(
                modifier = Modifier.fillMaxSize().then(observeCanvasTap),
                pagerState = state,
                userScrollEnabled = pageChangesEnabled,
                imageLoader = { index ->
                    val painter = rememberAsyncImagePainter(images[index])
                    val imageSize = painter.intrinsicSize
                    val model = if (imageOverlay == null) painter else AnyComposable {
                        Box(Modifier.fillMaxSize()) {
                            Image(painter, contentDescription = null, modifier = Modifier.fillMaxSize())
                            imageOverlay(index, imageSize, index == state.currentPage)
                        }
                    }
                    Pair(model, imageSize)
                },
            )

            if (showCloseButton) {
                Surface(
                    modifier = Modifier.align(Alignment.TopStart).zIndex(3f).padding(8.dp),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    IconButton(onClick = onDismissRequest) {
                        Icon(HugeIcons.ArrowLeft01, contentDescription = stringResource(R.string.back))
                    }
                }
            }

            viewportOverlay?.invoke(this, state.currentPage, state.zoomableViewState.value)

            val toolbarModifier = Modifier.align(Alignment.BottomCenter).zIndex(1f).padding(8.dp)
            if (toolbar != null) {
                Surface(
                    modifier = toolbarModifier.widthIn(max = 420.dp).fillMaxWidth().then(observeCanvasTap),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(
                            modifier = Modifier.height(48.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            toolbar(state.currentPage)
                        }
                    }
                }
            } else {
                IconButton(
                    modifier = toolbarModifier,
                    onClick = {
                        lifecycleOwner.lifecycleScope.launch {
                            // 保存完成前一直显示，结束后收起，避免和结果提示叠在一起
                            val saving = toaster.showProgress(resources.getString(R.string.image_preview_saving))
                            runCatching {
                                val imgUrl = images[state.currentPage]
                                filesManager.saveMessageImage(context, imgUrl)
                            }.onSuccess {
                                saving.dismiss()
                                toaster.show(message = resources.getString(R.string.image_preview_saved), type = ToastType.Success)
                            }.onFailure {
                                saving.dismiss()
                                it.printStackTrace()
                                toaster.show(
                                    message = it.toString(),
                                    type = ToastType.Error
                                )
                            }
                        }
                    }
                ) {
                    Icon(HugeIcons.Download01, null, tint = Color.White)
                }
            }
        }
    }
}
