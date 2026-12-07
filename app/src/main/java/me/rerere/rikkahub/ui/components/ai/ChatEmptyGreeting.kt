package me.rerere.rikkahub.ui.components.ai

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import me.rerere.rikkahub.R
import java.time.LocalTime
import kotlin.uuid.Uuid

private const val GREETING_ENTER_DURATION_MS = 200
private const val GREETING_EXIT_DURATION_MS = 220
private const val GREETING_VERTICAL_BIAS = -0.16f
private const val GREETING_TEXT_ALPHA = 0.72f
private val GREETING_EXIT_SLIDE_DP = 16.dp
private const val GREETING_OPTIONAL_FONT_NAME = "yati"

/**
 * 优先加载可选字体资源 `res/font/yati.ttf`（对应 `R.font.yati`）；
 * 后续只需将 `yati.ttf` 放入 `app/src/main/res/font/` 即可生效，无需修改代码。
 * 资源不存在或加载失败时回退到 [FontFamily.Serif]。
 */
@SuppressLint("DiscouragedApi")
private fun resolveGreetingFontFamily(context: Context): FontFamily = runCatching {
    val fontResId = context.resources.getIdentifier(
        GREETING_OPTIONAL_FONT_NAME,
        "font",
        context.packageName,
    )
    if (fontResId != 0 && ResourcesCompat.getFont(context, fontResId) != null) {
        FontFamily(Font(resId = fontResId))
    } else {
        FontFamily.Serif
    }
}.getOrDefault(FontFamily.Serif)

private enum class GreetingPeriod {
    MORNING,
    NOON,
    DUSK,
    NIGHT,
}

private fun greetingPeriodForHour(hour: Int): GreetingPeriod = when (hour) {
    in 5..10 -> GreetingPeriod.MORNING
    in 11..16 -> GreetingPeriod.NOON
    in 17..21 -> GreetingPeriod.DUSK
    else -> GreetingPeriod.NIGHT
}

private fun greetingCandidates(period: GreetingPeriod): List<Int> = when (period) {
    GreetingPeriod.MORNING -> listOf<Int>(
        R.string.chat_empty_greeting_morning_1,
        R.string.chat_empty_greeting_morning_2,
        R.string.chat_empty_greeting_morning_3,
    )

    GreetingPeriod.NOON -> listOf<Int>(
        R.string.chat_empty_greeting_noon_1,
        R.string.chat_empty_greeting_noon_2,
        R.string.chat_empty_greeting_noon_3,
    )

    GreetingPeriod.DUSK -> listOf<Int>(
        R.string.chat_empty_greeting_dusk_1,
        R.string.chat_empty_greeting_dusk_2,
        R.string.chat_empty_greeting_dusk_3,
    )

    GreetingPeriod.NIGHT -> listOf<Int>(
        R.string.chat_empty_greeting_night_1,
        R.string.chat_empty_greeting_night_2,
        R.string.chat_empty_greeting_night_3,
    )
}

@StringRes
internal fun selectEmptyGreetingRes(
    conversationId: Uuid,
    hourOfDay: Int,
): Int {
    val candidates: List<Int> = greetingCandidates(greetingPeriodForHour(hourOfDay))
    val index = Math.floorMod(conversationId.hashCode(), candidates.size)
    return candidates[index]
}

@Composable
fun ChatEmptyGreeting(
    visible: Boolean,
    conversationId: Uuid,
    modifier: Modifier = Modifier,
) {
    val greetingRes = remember(conversationId) {
        selectEmptyGreetingRes(
            conversationId = conversationId,
            hourOfDay = LocalTime.now().hour,
        )
    }
    val context = LocalContext.current
    val greetingFontFamily = remember(context) {
        resolveGreetingFontFamily(context)
    }
    val exitSlidePx = with(LocalDensity.current) { GREETING_EXIT_SLIDE_DP.roundToPx() }

    Box(
        modifier = modifier,
        contentAlignment = BiasAlignment(horizontalBias = 0f, verticalBias = GREETING_VERTICAL_BIAS),
    ) {
        key(conversationId) {
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(
                    animationSpec = tween(
                        durationMillis = GREETING_ENTER_DURATION_MS,
                        easing = FastOutSlowInEasing,
                    ),
                ),
                exit = fadeOut(
                    animationSpec = tween(
                        durationMillis = GREETING_EXIT_DURATION_MS,
                        easing = FastOutLinearInEasing,
                    ),
                ) + slideOutVertically(
                    animationSpec = tween(
                        durationMillis = GREETING_EXIT_DURATION_MS,
                        easing = FastOutLinearInEasing,
                    ),
                    targetOffsetY = { -exitSlidePx },
                ),
                label = "ChatEmptyGreeting",
            ) {
                Text(
                    text = stringResource(greetingRes),
                    style = MaterialTheme.typography.titleLarge,
                    fontFamily = greetingFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = GREETING_TEXT_ALPHA),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp),
                )
            }
        }
    }
}
