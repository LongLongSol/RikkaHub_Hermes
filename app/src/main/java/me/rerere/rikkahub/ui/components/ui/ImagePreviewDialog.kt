package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Download01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject

// 顶部返回按钮区与底部工具栏各自占 8dp 外边距 + 48dp 控件 + 8dp 呼吸间隙，对称预留以保持画布居中。
private val PreviewStageVerticalSafeInset = 64.dp
private val PreviewStageHorizontalPadding = 16.dp

@Composable
fun ImagePreviewDialog(
    images: List<String>,
    initialPage: Int = 0,
    toolbar: (@Composable RowScope.(page: Int) -> Unit)? = null,
    imageOverlay: (@Composable (page: Int, imageSize: Size, currentPage: Boolean) -> Unit)? = null,
    showCloseButton: Boolean = false,
    pageChangesEnabled: Boolean = true,
    onCanvasTap: (() -> Unit)? = null,
    onOutsideImageTap: (() -> Unit)? = null,
    imageCornerRadius: Dp = 0.dp,
    maxImageHeightFraction: Float = 1f,
    viewportOverlay: (@Composable BoxScope.(page: Int, zoom: ZoomableViewState?) -> Unit)? = null,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val resources = LocalResources.current
    val filesManager: FilesManager = koinInject()
    val state = rememberZoomablePagerState(initialPage = initialPage) { images.size }
    val toaster = LocalToaster.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentCanvasTap by rememberUpdatedState(onCanvasTap)
    val currentOutsideImageTap by rememberUpdatedState(onOutsideImageTap)

    val observeBackdropTap = if (onCanvasTap == null && onOutsideImageTap == null) {
        Modifier
    } else {
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val canvasTap = currentCanvasTap
                val outsideImageTap = currentOutsideImageTap
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.singleOrNull() ?: break
                    if (change.id != down.id ||
                        (change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                        change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis
                    ) {
                        break
                    }
                    if (!change.pressed) {
                        if (canvasTap != null) {
                            canvasTap()
                        } else {
                            outsideImageTap?.invoke()
                        }
                        break
                    }
                }
            }
        }
    }

    val observeStageTap = if (onCanvasTap == null && onOutsideImageTap == null) {
        Modifier
    } else {
        Modifier.pointerInput(state) {
            awaitEachGesture {
                // Observe without consuming so the probe and zoom can handle the same stream.
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val canvasTap = currentCanvasTap
                val outsideImageTap = currentOutsideImageTap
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
                        if (canvasTap != null) {
                            canvasTap()
                        } else if (
                            outsideImageTap != null &&
                            isOutsideDisplayedImage(change.position, size, state.zoomableViewState.value)
                        ) {
                            outsideImageTap()
                        }
                        break
                    }
                }
            }
        }
    }

    val observeToolbarTap = if (onCanvasTap == null) {
        Modifier
    } else {
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val canvasTap = currentCanvasTap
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
                        awaitPointerEvent(PointerEventPass.Final)
                        canvasTap?.invoke()
                        break
                    }
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = !showCloseButton,
        )
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .then(if (showCloseButton) Modifier.safeDrawingPadding() else Modifier)
                .onKeyEvent { event ->
                    !pageChangesEnabled && (event.key == Key.DirectionLeft || event.key == Key.DirectionRight)
                },
        ) {
            // 背景层承接图片舞台外侧的点击（不拦截返回键、工具栏和输入栏）
            Box(Modifier.fillMaxSize().then(observeBackdropTap))

            val constrainStage = showCloseButton || maxImageHeightFraction < 1f
            val stageModifier = if (constrainStage) {
                val safeMiddleHeight = (maxHeight - PreviewStageVerticalSafeInset * 2).coerceAtLeast(0.dp)
                val cappedHeight = maxHeight * maxImageHeightFraction.coerceIn(0.1f, 1f)
                val stageHeight = minOf(safeMiddleHeight, cappedHeight)
                Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = PreviewStageHorizontalPadding)
                    .fillMaxWidth()
                    .height(stageHeight)
            } else {
                Modifier.fillMaxSize()
            }

            Box(stageModifier) {
                ImagePager(
                    modifier = Modifier.fillMaxSize().then(observeStageTap),
                    pagerState = state,
                    userScrollEnabled = pageChangesEnabled,
                    imageLoader = { index ->
                        val painter = rememberAsyncImagePainter(images[index])
                        val imageSize = painter.intrinsicSize
                        val useComposable = imageOverlay != null || imageCornerRadius > 0.dp
                        val model = if (!useComposable) painter else AnyComposable {
                            BoxWithConstraints(Modifier.fillMaxSize()) {
                                val cornerShape = if (imageCornerRadius > 0.dp) {
                                    RoundedCornerShape(imageCornerRadius)
                                } else {
                                    RectangleShape
                                }
                                if (imageSize.isSpecified &&
                                    !imageSize.isEmpty() &&
                                    constraints.maxWidth > 0 &&
                                    constraints.maxHeight > 0
                                ) {
                                    val frame = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
                                    val scale = ContentScale.Fit.computeScaleFactor(imageSize, frame)
                                    val fittedWidth = with(density) { (imageSize.width * scale.scaleX).toDp() }
                                    val fittedHeight = with(density) { (imageSize.height * scale.scaleY).toDp() }
                                    Image(
                                        painter = painter,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .align(Alignment.Center)
                                            .size(width = fittedWidth, height = fittedHeight)
                                            .clip(cornerShape),
                                    )
                                } else {
                                    Image(
                                        painter = painter,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(cornerShape),
                                    )
                                }
                                imageOverlay?.invoke(index, imageSize, index == state.currentPage)
                            }
                        }
                        Pair(model, imageSize)
                    },
                )
            }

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
                    modifier = toolbarModifier.widthIn(max = 420.dp).fillMaxWidth().then(observeToolbarTap),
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

private fun isOutsideDisplayedImage(
    tap: Offset,
    stageSize: IntSize,
    zoom: ZoomableViewState?,
): Boolean {
    if (zoom == null || zoom.displayWidth <= 0f || zoom.displayHeight <= 0f) return false
    val scale = zoom.scale.value
    if (scale <= 0f) return false
    val centerX = stageSize.width / 2f + zoom.offsetX.value
    val centerY = stageSize.height / 2f + zoom.offsetY.value
    val dx = tap.x - centerX
    val dy = tap.y - centerY
    val radians = Math.toRadians(-zoom.rotation.value.toDouble())
    val localX = (dx * cos(radians) - dy * sin(radians)).toFloat()
    val localY = (dx * sin(radians) + dy * cos(radians)).toFloat()
    val halfW = (zoom.displayWidth * scale) / 2f
    val halfH = (zoom.displayHeight * scale) / 2f
    return abs(localX) > halfW || abs(localY) > halfH
}
