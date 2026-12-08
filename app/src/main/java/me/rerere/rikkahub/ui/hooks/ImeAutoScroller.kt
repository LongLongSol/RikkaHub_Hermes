package me.rerere.rikkahub.ui.hooks

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity

@Composable
fun ImeLazyListAutoScroller(
    lazyListState: LazyListState,
    enabled: Boolean = true,
    // 键盘高度变化 delta 时要不要跟着滚；不滚时高度照样记下，下次按新的差值算
    canScroll: (delta: Int) -> Boolean = { true },
) {
    val ime = WindowInsets.ime
    val localDensity = LocalDensity.current
    val currentEnabled by rememberUpdatedState(enabled)
    val currentCanScroll by rememberUpdatedState(canScroll)
    LaunchedEffect(lazyListState, ime, localDensity) {
        var lastImeHeight = 0
        var wasEnabled = false
        snapshotFlow {
            if (currentEnabled) ime.getBottom(localDensity) else -1
        }.collect { keyboardHeight ->
            if (keyboardHeight < 0) {
                lastImeHeight = 0
                wasEnabled = false
                return@collect
            }
            var targetHeight = keyboardHeight
            if (!wasEnabled) {
                wasEnabled = true
                if (targetHeight > 0) {
                    // 键盘已展开时直接接管焦点：等一帧让输入栏与 Scaffold innerPadding 完成布局再补滚
                    withFrameNanos { }
                    if (!currentEnabled) {
                        lastImeHeight = 0
                        wasEnabled = false
                        return@collect
                    }
                    targetHeight = ime.getBottom(localDensity)
                }
            }
            val delta = targetHeight - lastImeHeight
            if (delta != 0 && currentCanScroll(delta)) {
                lazyListState.scrollBy(delta.toFloat())
            }
            lastImeHeight = targetHeight
        }
    }
}
