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
import androidx.compose.ui.platform.LocalDensity

@Composable
fun ImeLazyListAutoScroller(
    lazyListState: LazyListState,
    // 键盘高度变化 delta 时要不要跟着滚；不滚时高度照样记下，下次按新的差值算
    canScroll: (delta: Int) -> Boolean = { true },
) {
    val ime = WindowInsets.ime
    val localDensity = LocalDensity.current
    val currentCanScroll by rememberUpdatedState(canScroll)
    LaunchedEffect(lazyListState, ime, localDensity) {
        var lastImeHeight = 0
        snapshotFlow {
            ime.getBottom(localDensity)
        }.collect { keyboardHeight ->
            if (keyboardHeight > 0) {
                val delta = keyboardHeight - lastImeHeight
                if (delta != 0 && currentCanScroll(delta)) {
                    lazyListState.scrollBy(delta.toFloat())
                }
                lastImeHeight = keyboardHeight
            }
        }
    }
}
