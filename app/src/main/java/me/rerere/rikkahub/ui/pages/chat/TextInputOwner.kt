package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

enum class TextInputTarget {
    MainComposer,
    DrawerSearch,
    SideQuestion,
    None,
}

/**
 * 聊天页文本输入焦点归属的唯一真相源。
 *
 * 每个输入框在 `onFocusChanged { it.isFocused }` 为真时登记自己的 [TextInputTarget]，
 * 失焦或退出组合时仅当当前仍由同一实例持有才清回 [TextInputTarget.None]，避免 A 失焦误清 B 的登记。
 */
@Stable
class TextInputOwner(initial: TextInputTarget = TextInputTarget.None) {
    var active by mutableStateOf(initial)
        private set

    private var activeToken: Any? = if (initial == TextInputTarget.None) null else initial

    fun claim(target: TextInputTarget, token: Any = target) {
        if (target == TextInputTarget.None) return
        active = target
        activeToken = token
    }

    fun release(target: TextInputTarget, token: Any = target) {
        if (active == target && activeToken == token) {
            active = TextInputTarget.None
            activeToken = null
        }
    }

    fun onFocusChanged(target: TextInputTarget, focused: Boolean, token: Any = target) {
        if (focused) {
            claim(target, token)
        } else {
            release(target, token)
        }
    }

    fun owns(target: TextInputTarget): Boolean = active == target
}

internal val LocalTextInputOwner = compositionLocalOf { TextInputOwner() }

internal val ZeroWindowInsets = WindowInsets(0, 0, 0, 0)

/**
 * 仅表示软键盘高出导航栏的底部 insets。
 * 适用于外层尚未应用 `navigationBarsPadding()` 的面板（如中屏主输入栏）：
 * 非归属时消费它，可使 `ime.union(navigationBars)` 恰好退化为 `navigationBars`，避免输入框贴底错位。
 */
@Composable
internal fun rememberImeOnlyBottomInsets(): WindowInsets {
    val ime = WindowInsets.ime
    val navBars = WindowInsets.navigationBars
    return remember(ime, navBars) {
        ime.exclude(navBars).only(WindowInsetsSides.Bottom)
    }
}

/**
 * 完整的底部 IME insets。
 * 适用于外层已消费导航栏（如右屏 `RightBrowserScreen` 内的侧问）或本身不依赖导航栏的子树（如聊天列表、搜索浮层）。
 */
@Composable
internal fun rememberImeBottomInsets(): WindowInsets {
    val ime = WindowInsets.ime
    return remember(ime) {
        ime.only(WindowInsetsSides.Bottom)
    }
}
