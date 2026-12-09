package me.rerere.rikkahub.ui.pages.onboarding.v3

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * 引导页退场与主界面入场的编排宿主（总时长 380ms）：
 * - 底层恒定铺设主题背景色，避免切换期间闪白或透底；
 * - 0..240ms 引导页淡出（1→0），0..260ms 轻微上移（-16dp）并缩放（1→0.98）；
 * - 100..380ms 主界面同步淡入（0→1）并由 0.985 缓扩至 1，全过程两屏叠加透明度 ≤ 1，不出现两屏同时全亮或跳变；
 * - 所有动画属性均延迟至 `graphicsLayer` 绘制阶段读取，不触发每帧重组。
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
    val density = LocalDensity.current
    val exitTranslateYPx = with(density) { -16.dp.toPx() }
    val currentOnExitCompleted by rememberUpdatedState(onExitCompleted)

    val transition = updateTransition(
        targetState = isExiting,
        label = "onboarding_to_main_transition",
    )

    val onboardingAlpha by transition.animateFloat(
        transitionSpec = {
            tween(
                durationMillis = OnboardingMotionSpec.EXIT_ONBOARDING_FADE_MS,
                delayMillis = 0,
                easing = OnboardingMotionSpec.ExitOnboardingFadeEasing,
            )
        },
        label = "onboarding_exit_alpha",
    ) { exiting -> if (exiting) 0f else 1f }

    val onboardingTranslateY by transition.animateFloat(
        transitionSpec = {
            tween(
                durationMillis = OnboardingMotionSpec.EXIT_ONBOARDING_TRANSFORM_MS,
                delayMillis = 0,
                easing = OnboardingMotionSpec.ExitTransformEasing,
            )
        },
        label = "onboarding_exit_translate_y",
    ) { exiting -> if (exiting) exitTranslateYPx else 0f }

    val onboardingScale by transition.animateFloat(
        transitionSpec = {
            tween(
                durationMillis = OnboardingMotionSpec.EXIT_ONBOARDING_TRANSFORM_MS,
                delayMillis = 0,
                easing = OnboardingMotionSpec.ExitTransformEasing,
            )
        },
        label = "onboarding_exit_scale",
    ) { exiting -> if (exiting) 0.98f else 1f }

    val mainAlpha by transition.animateFloat(
        transitionSpec = {
            tween(
                durationMillis = OnboardingMotionSpec.EXIT_MAIN_ENTER_DURATION_MS,
                delayMillis = OnboardingMotionSpec.EXIT_MAIN_ENTER_DELAY_MS,
                easing = OnboardingMotionSpec.ExitTransformEasing,
            )
        },
        label = "main_enter_alpha",
    ) { exiting -> if (exiting) 1f else 0f }

    val mainScale by transition.animateFloat(
        transitionSpec = {
            tween(
                durationMillis = OnboardingMotionSpec.EXIT_MAIN_ENTER_DURATION_MS,
                delayMillis = OnboardingMotionSpec.EXIT_MAIN_ENTER_DELAY_MS,
                easing = OnboardingMotionSpec.ExitTransformEasing,
            )
        },
        label = "main_enter_scale",
    ) { exiting -> if (exiting) 1f else 0.985f }

    LaunchedEffect(isExiting, transition.currentState, transition.isRunning) {
        if (isExiting && transition.currentState && !transition.isRunning) {
            currentOnExitCompleted()
        }
    }

    val mountMain = !showOnboarding || isExiting
    val applyMainEnterTransform = showOnboarding && isExiting

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        if (mountMain) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (applyMainEnterTransform) {
                            alpha = mainAlpha
                            scaleX = mainScale
                            scaleY = mainScale
                        }
                    },
            ) {
                mainContent()
            }
        }

        if (showOnboarding) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = onboardingAlpha
                        translationY = onboardingTranslateY
                        scaleX = onboardingScale
                        scaleY = onboardingScale
                    },
            ) {
                onboardingContent()
            }
        }
    }
}
