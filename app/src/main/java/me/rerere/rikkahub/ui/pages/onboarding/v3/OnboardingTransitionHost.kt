package me.rerere.rikkahub.ui.pages.onboarding.v3

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer

/**
 * 引导页整屏右移退场与底层主界面露出的编排宿主（总时长 380ms）：
 * - 使用 [Box] 叠放，主界面在下层预先挂载，引导页覆盖于上层，不用淡入淡出叠影；
 * - [isExiting] 为 true 时，引导页整屏向右滑出（`translationX` 0 → +屏宽，380ms，[OnboardingMotionSpec.ExitSlideEasing]），
 *   下层主界面保持静止并带极轻微 0.98 → 1 景深缩放；
 * - 滑出结束后通过 [onExitCompleted] 将引导页从组合中移除，主界面在同一时刻即可交互；
 * - 所有动画属性均延迟至 `graphicsLayer` 绘制期读取，不触发每帧重组。
 */
@Composable
fun OnboardingTransitionHost(
    showOnboarding: Boolean,
    isExiting: Boolean,
    onExitCompleted: () -> Unit,
    onboardingContent: @Composable () -> Unit,
    mainContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnExitCompleted by rememberUpdatedState(onExitCompleted)

    val transition = updateTransition(
        targetState = isExiting,
        label = "onboarding_to_main_transition",
    )

    val onboardingSlideProgress by transition.animateFloat(
        transitionSpec = {
            tween(
                durationMillis = OnboardingMotionSpec.EXIT_TRANSITION_DURATION_MS,
                delayMillis = 0,
                easing = OnboardingMotionSpec.ExitSlideEasing,
            )
        },
        label = "onboarding_exit_slide_progress",
    ) { exiting -> if (exiting) 1f else 0f }

    val mainScale by transition.animateFloat(
        transitionSpec = {
            tween(
                durationMillis = OnboardingMotionSpec.EXIT_TRANSITION_DURATION_MS,
                delayMillis = 0,
                easing = OnboardingMotionSpec.ExitMainScaleEasing,
            )
        },
        label = "main_depth_scale",
    ) { exiting -> if (exiting) 1f else OnboardingMotionSpec.EXIT_MAIN_INITIAL_SCALE }

    LaunchedEffect(isExiting, transition.currentState, transition.isRunning) {
        if (isExiting && transition.currentState && !transition.isRunning) {
            currentOnExitCompleted()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .clipToBounds(),
    ) {
        // 下层：主界面预先存在于下层，不用淡入叠影；滑出期仅做极轻微 0.98 → 1 景深缩放
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val scale = if (showOnboarding) mainScale else 1f
                    scaleX = scale
                    scaleY = scale
                },
        ) {
            mainContent()
        }

        // 上层：引导页整屏覆盖，退场时整屏右移 translationX: 0 → +屏宽，完成后从组合移除
        if (showOnboarding) {
            val touchBlockerInteraction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = onboardingSlideProgress * size.width
                    }
                    .background(MaterialTheme.colorScheme.background)
                    .clickable(
                        interactionSource = touchBlockerInteraction,
                        indication = null,
                        enabled = !isExiting,
                        onClick = {},
                    ),
            ) {
                onboardingContent()
            }
        }
    }
}
