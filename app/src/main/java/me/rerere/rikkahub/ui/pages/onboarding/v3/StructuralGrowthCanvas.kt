package me.rerere.rikkahub.ui.pages.onboarding.v3

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

internal const val INTRO_TOTAL_DURATION_MS = 2250

internal enum class EmblemVisualState {
    IDLE,
    AUTHORIZING,
    VERIFIED,
    CONNECTING,
    ERROR,
    SUCCESS,
}

private val ArchitecturalDecel = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private val StructuralSnap = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val CrispInOut = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

private fun lerpF(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction

private fun segment(progress: Float, start: Float, end: Float): Float {
    if (end <= start) return if (progress >= end) 1f else 0f
    return ((progress - start) / (end - start)).coerceIn(0f, 1f)
}

/**
 * 精密建筑底图：极低对比度的点阵网格、十字测绘交点与克制的仪表微光。
 * 全部取色自 MaterialTheme.colorScheme，在浅色、深色与纯黑 AMOLED 下均保持清晰秩序。
 */
@Composable
internal fun ArchitecturalBlueprintBackground(
    isExpandedLandscape: Boolean,
    collapseProgress: Float,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isDark = LocalDarkMode.current

    val gridDotColor = colorScheme.outlineVariant.copy(alpha = if (isDark) 0.28f else 0.38f)
    val crossHairColor = colorScheme.outline.copy(alpha = if (isDark) 0.22f else 0.25f)
    val radialGlowColor = colorScheme.primary.copy(alpha = if (isDark) 0.08f else 0.06f)
    val secondaryGlowColor = colorScheme.tertiary.copy(alpha = if (isDark) 0.05f else 0.04f)
    val frameRuleColor = colorScheme.outlineVariant.copy(alpha = if (isDark) 0.34f else 0.45f)

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(colorScheme.background),
    ) {
        val w = size.width
        val h = size.height
        val cell = 28.dp.toPx()

        val glowCenter = if (isExpandedLandscape) {
            Offset(w * 0.22f, h * 0.45f)
        } else {
            Offset(w * 0.5f, h * 0.16f)
        }
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(radialGlowColor, Color.Transparent),
                center = glowCenter,
                radius = maxOf(w, h) * 0.58f,
            ),
            radius = maxOf(w, h) * 0.58f,
            center = glowCenter,
        )

        val secondaryCenter = if (isExpandedLandscape) {
            Offset(w * 0.78f, h * 0.82f)
        } else {
            Offset(w * 0.85f, h * 0.78f)
        }
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(secondaryGlowColor, Color.Transparent),
                center = secondaryCenter,
                radius = maxOf(w, h) * 0.42f,
            ),
            radius = maxOf(w, h) * 0.42f,
            center = secondaryCenter,
        )

        val cols = (w / cell).toInt() + 1
        val rows = (h / cell).toInt() + 1
        val dotRadius = 0.85.dp.toPx()
        val crossArm = 3.dp.toPx()
        val crossStroke = 0.8.dp.toPx()

        for (col in 1 until cols) {
            val x = col * cell
            for (row in 1 until rows) {
                val y = row * cell
                if (col % 4 == 0 && row % 4 == 0) {
                    drawLine(
                        color = crossHairColor,
                        start = Offset(x - crossArm, y),
                        end = Offset(x + crossArm, y),
                        strokeWidth = crossStroke,
                    )
                    drawLine(
                        color = crossHairColor,
                        start = Offset(x, y - crossArm),
                        end = Offset(x, y + crossArm),
                        strokeWidth = crossStroke,
                    )
                } else {
                    drawCircle(
                        color = gridDotColor,
                        radius = dotRadius,
                        center = Offset(x, y),
                    )
                }
            }
        }

        // 平板横屏双栏中轴分割基准线（坍缩后浮现）
        if (isExpandedLandscape && collapseProgress > 0.05f) {
            val splitX = w * 0.42f
            val lineAlpha = ((collapseProgress - 0.05f) / 0.95f).coerceIn(0f, 1f)
            val margin = 32.dp.toPx()
            val halfSpan = (h * 0.5f - margin) * lineAlpha
            drawLine(
                color = frameRuleColor.copy(alpha = frameRuleColor.alpha * lineAlpha),
                start = Offset(splitX, h * 0.5f - halfSpan),
                end = Offset(splitX, h * 0.5f + halfSpan),
                strokeWidth = 1.dp.toPx(),
            )
            val markerSize = 4.dp.toPx() * lineAlpha
            drawDiamond(
                center = Offset(splitX, h * 0.5f),
                radius = markerSize,
                color = colorScheme.primary.copy(alpha = 0.65f * lineAlpha),
                filled = true,
            )
        }
    }
}

/**
 * 开场「结构生长 → 坍缩成界」连续矢量画布（2.25s，不可跳过）：
 * - 起 (0.00..0.20)：原点锁点 + 四向基准轴高速射出与刻度点亮
 * - 承 (0.20..0.51)：外框四角围合 + 斜撑与内菱形桁架生长 + 八节点顺时针铆合
 * - 转 (0.51..0.73)：Hermes H 双柱门拱立起 + 15°→0° 精密校平 + 扫描定格呼吸
 * - 落 (0.73..1.00)：整体坍缩平移至页眉/左展板锚点，基准线延展为表单分界与角标
 */
@Composable
internal fun StructuralIntroCanvas(
    progress: Float,
    isExpandedLandscape: Boolean,
    isCompactHeight: Boolean,
    targetPortraitCenter: Offset,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme

    val primary = colorScheme.primary
    val onSurface = colorScheme.onSurface
    val outline = colorScheme.outline
    val outlineVariant = colorScheme.outlineVariant
    val surfaceContainerHigh = colorScheme.surfaceContainerHigh

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height

        val originT = ArchitecturalDecel.transform(segment(progress, 0.00f, 0.09f))
        val axisT = ArchitecturalDecel.transform(segment(progress, 0.04f, 0.21f))
        val frameT = StructuralSnap.transform(segment(progress, 0.20f, 0.39f))
        val trussT = ArchitecturalDecel.transform(segment(progress, 0.28f, 0.46f))
        val rivetT = segment(progress, 0.37f, 0.52f)
        val portalT = StructuralSnap.transform(segment(progress, 0.51f, 0.66f))
        val calibrationAngle = 15f * (1f - StructuralSnap.transform(segment(progress, 0.51f, 0.66f)))
        val sweepT = CrispInOut.transform(segment(progress, 0.64f, 0.74f))
        val collapseT = StructuralSnap.transform(segment(progress, 0.73f, 0.97f))

        val startCenter = Offset(w * 0.5f, h * 0.45f)
        val startRadius = min(w, h) * if (isExpandedLandscape) 0.20f else 0.24f

        val endCenter = if (isExpandedLandscape) {
            Offset(w * 0.21f, h * 0.44f)
        } else {
            targetPortraitCenter
        }
        val endRadius = if (isExpandedLandscape) {
            if (isCompactHeight) 46.dp.toPx() else 74.dp.toPx()
        } else {
            if (isCompactHeight) 19.5.dp.toPx() else 23.dp.toPx()
        }

        val currentCenter = Offset(
            x = lerpF(startCenter.x, endCenter.x, collapseT),
            y = lerpF(startCenter.y, endCenter.y, collapseT),
        )
        val currentRadius = lerpF(startRadius, endRadius, collapseT)
        val fadeOutToLive = 1f - segment(progress, 0.94f, 1.00f)

        // 1. 起：全屏基准轴线
        if (axisT > 0f && fadeOutToLive > 0f) {
            val hSpan = w * 0.42f * axisT * (1f - collapseT * 0.35f)
            val vSpan = h * 0.34f * axisT * (1f - collapseT)
            val axisAlpha = lerpF(0.45f, 0.16f, collapseT) * fadeOutToLive
            val axisStroke = 1.dp.toPx()

            val hAxisY = if (isExpandedLandscape) {
                currentCenter.y
            } else {
                lerpF(startCenter.y, targetPortraitCenter.y + 44.dp.toPx(), collapseT)
            }
            val hAxisCenterX = lerpF(startCenter.x, w * 0.5f, collapseT)
            val hAxisHalfW = lerpF(hSpan, w * 0.44f, collapseT)
            drawLine(
                color = outline.copy(alpha = axisAlpha),
                start = Offset(hAxisCenterX - hAxisHalfW, hAxisY),
                end = Offset(hAxisCenterX + hAxisHalfW, hAxisY),
                strokeWidth = axisStroke,
            )

            if (vSpan > 1f) {
                drawLine(
                    color = outline.copy(alpha = axisAlpha * (1f - collapseT)),
                    start = Offset(currentCenter.x, currentCenter.y - vSpan),
                    end = Offset(currentCenter.x, currentCenter.y + vSpan),
                    strokeWidth = axisStroke,
                )
            }

            val tickAlpha = (1f - collapseT) * 0.55f * fadeOutToLive
            if (tickAlpha > 0.01f) {
                val tickStep = currentRadius * 0.35f
                val tickLen = 3.5.dp.toPx()
                for (i in 1..4) {
                    val dist = tickStep * i
                    if (dist <= hSpan) {
                        drawLine(
                            color = outlineVariant.copy(alpha = tickAlpha),
                            start = Offset(startCenter.x - dist, startCenter.y - tickLen),
                            end = Offset(startCenter.x - dist, startCenter.y + tickLen),
                            strokeWidth = axisStroke,
                        )
                        drawLine(
                            color = outlineVariant.copy(alpha = tickAlpha),
                            start = Offset(startCenter.x + dist, startCenter.y - tickLen),
                            end = Offset(startCenter.x + dist, startCenter.y + tickLen),
                            strokeWidth = axisStroke,
                        )
                    }
                    if (dist <= vSpan) {
                        drawLine(
                            color = outlineVariant.copy(alpha = tickAlpha),
                            start = Offset(startCenter.x - tickLen, startCenter.y - dist),
                            end = Offset(startCenter.x + tickLen, startCenter.y - dist),
                            strokeWidth = axisStroke,
                        )
                        drawLine(
                            color = outlineVariant.copy(alpha = tickAlpha),
                            start = Offset(startCenter.x - tickLen, startCenter.y + dist),
                            end = Offset(startCenter.x + tickLen, startCenter.y + dist),
                            strokeWidth = axisStroke,
                        )
                    }
                }
            }
        }

        // 2. 坍缩期四角工作区定位准星
        if (collapseT > 0.02f && fadeOutToLive > 0f) {
            val bracketAlpha = sin(collapseT * PI).toFloat().coerceIn(0f, 1f) * 0.55f * fadeOutToLive
            if (bracketAlpha > 0.01f) {
                val boxHalfW = lerpF(currentRadius, min(w * 0.44f, 240.dp.toPx()), collapseT)
                val boxHalfH = lerpF(currentRadius, h * 0.24f, collapseT)
                val boxCenter = Offset(
                    x = if (isExpandedLandscape) lerpF(startCenter.x, w * 0.71f, collapseT) else w * 0.5f,
                    y = lerpF(startCenter.y, h * 0.52f, collapseT),
                )
                drawCornerBrackets(
                    center = boxCenter,
                    halfWidth = boxHalfW,
                    halfHeight = boxHalfH,
                    armLength = 12.dp.toPx(),
                    color = primary.copy(alpha = bracketAlpha),
                    strokeWidth = 1.25.dp.toPx(),
                )
            }
        }

        // 3. 原点锁点微脉冲环
        if (originT > 0f && progress < 0.28f) {
            val pulseAlpha = (1f - segment(progress, 0.08f, 0.26f)).coerceIn(0f, 1f)
            val pulseRadius = lerpF(4.dp.toPx(), currentRadius * 0.42f, originT)
            drawCircle(
                color = primary.copy(alpha = 0.45f * pulseAlpha),
                radius = pulseRadius,
                center = currentCenter,
                style = Stroke(width = 1.2.dp.toPx()),
            )
            drawDiamond(
                center = currentCenter,
                radius = 4.dp.toPx() * originT,
                color = primary.copy(alpha = pulseAlpha),
                filled = true,
            )
        }

        // 4. 主建筑结构组装
        if (fadeOutToLive > 0f) {
            drawHermesArchitectureRig(
                center = currentCenter,
                radius = currentRadius,
                frameProgress = frameT,
                trussProgress = trussT,
                rivetProgress = rivetT,
                portalProgress = portalT,
                trussRotationDeg = calibrationAngle,
                sweepProgress = sweepT,
                primaryColor = primary.copy(alpha = fadeOutToLive),
                structuralColor = onSurface.copy(alpha = 0.85f * fadeOutToLive),
                secondaryLineColor = outline.copy(alpha = 0.65f * fadeOutToLive),
                fillTint = surfaceContainerHigh.copy(alpha = 0.55f * fadeOutToLive),
                accentNodeColor = primary.copy(alpha = fadeOutToLive),
                strokeScale = lerpF(1f, 0.72f, collapseT),
            )
        }
    }
}

/**
 * 常驻活体几何徽标：坍缩完成后接管开场几何结构，实时响应授权等待、凭据就绪、连接握手、出错与成功。
 */
@Composable
internal fun HermesStructuralEmblem(
    visualState: EmblemVisualState,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val infinite = rememberInfiniteTransition(label = "emblem_kinetic")

    val connectPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "connect_phase",
    )

    val idleBreath by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "idle_breath",
    )

    val targetRotation by animateFloatAsState(
        targetValue = when (visualState) {
            EmblemVisualState.IDLE -> 0f
            EmblemVisualState.AUTHORIZING -> 22.5f
            EmblemVisualState.VERIFIED -> 45f
            EmblemVisualState.CONNECTING -> 45f
            EmblemVisualState.ERROR -> 45f
            EmblemVisualState.SUCCESS -> 0f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "emblem_rotation",
    )

    val accentColor by animateColorAsState(
        targetValue = when (visualState) {
            EmblemVisualState.ERROR -> colorScheme.error
            else -> colorScheme.primary
        },
        animationSpec = tween(durationMillis = 240),
        label = "accent_color",
    )

    val errorShake = remember { Animatable(0f) }
    LaunchedEffect(visualState) {
        if (visualState == EmblemVisualState.ERROR) {
            errorShake.snapTo(0f)
            val offsets = listOf(-6f, 5.5f, -4f, 2.5f, -1f, 0f)
            for (target in offsets) {
                errorShake.animateTo(
                    targetValue = target,
                    animationSpec = tween(durationMillis = 48, easing = LinearEasing),
                )
            }
        } else {
            errorShake.snapTo(0f)
        }
    }

    val successProgress = remember { Animatable(0f) }
    LaunchedEffect(visualState) {
        if (visualState == EmblemVisualState.SUCCESS) {
            successProgress.snapTo(0f)
            successProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 520, easing = ArchitecturalDecel),
            )
        } else {
            successProgress.snapTo(0f)
        }
    }

    val structuralColor = colorScheme.onSurface.copy(alpha = 0.85f)
    val secondaryLineColor = colorScheme.outline.copy(alpha = 0.6f)
    val fillTint = colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
    val onPrimaryColor = colorScheme.onPrimary

    Canvas(modifier = modifier.size(size)) {
        val radius = min(this.size.width, this.size.height) * 0.44f
        val shakePx = errorShake.value.dp.toPx() * (radius / 48.dp.toPx()).coerceIn(0.45f, 1.2f)
        val center = Offset(this.size.width * 0.5f + shakePx, this.size.height * 0.5f)
        val strokeScale = (radius / 64.dp.toPx()).coerceIn(0.68f, 1.15f)

        val kineticDeltaDeg = when (visualState) {
            EmblemVisualState.CONNECTING -> {
                val beat = (connectPhase * 2f) % 1f
                val stepped = StructuralSnap.transform(beat.coerceAtMost(0.7f) / 0.7f)
                val halfIndex = if (connectPhase >= 0.5f) 1f else 0f
                (halfIndex + stepped) * 90f
            }
            EmblemVisualState.AUTHORIZING -> sin(connectPhase * 2f * PI).toFloat() * 8f
            else -> 0f
        }

        if (visualState == EmblemVisualState.SUCCESS && successProgress.value > 0f) {
            val wave = successProgress.value
            val waveRadius = radius * lerpF(0.95f, 1.28f, wave)
            val waveAlpha = (1f - wave) * 0.65f
            drawRect(
                color = accentColor.copy(alpha = waveAlpha),
                topLeft = Offset(center.x - waveRadius, center.y - waveRadius),
                size = Size(waveRadius * 2f, waveRadius * 2f),
                style = Stroke(width = 1.6.dp.toPx() * strokeScale),
            )
        }

        drawHermesArchitectureRig(
            center = center,
            radius = radius,
            frameProgress = 1f,
            trussProgress = 1f,
            rivetProgress = 1f,
            portalProgress = if (visualState == EmblemVisualState.SUCCESS) {
                1f - segment(successProgress.value, 0f, 0.35f)
            } else {
                1f
            },
            trussRotationDeg = targetRotation + kineticDeltaDeg,
            sweepProgress = 0f,
            primaryColor = accentColor,
            structuralColor = structuralColor,
            secondaryLineColor = secondaryLineColor,
            fillTint = fillTint,
            accentNodeColor = accentColor.copy(
                alpha = if (
                    visualState == EmblemVisualState.CONNECTING ||
                    visualState == EmblemVisualState.AUTHORIZING
                ) {
                    0.62f + 0.38f * sin(connectPhase * 2f * PI).toFloat()
                } else {
                    0.78f + 0.22f * idleBreath
                },
            ),
            strokeScale = strokeScale,
        )

        if (visualState == EmblemVisualState.CONNECTING) {
            val p = connectPhase
            val travelDist = lerpF(radius * 1.12f, radius * 0.22f, ArchitecturalDecel.transform(p))
            val dotAlpha = sin(p * PI).toFloat().coerceIn(0f, 1f)
            val dotRadius = 2.6.dp.toPx() * strokeScale
            val directions = listOf(
                Offset(-travelDist, 0f),
                Offset(travelDist, 0f),
                Offset(0f, -travelDist),
                Offset(0f, travelDist),
            )
            for (offset in directions) {
                drawCircle(
                    color = accentColor.copy(alpha = dotAlpha),
                    radius = dotRadius,
                    center = center + offset,
                )
            }
        }

        if (visualState == EmblemVisualState.SUCCESS && successProgress.value > 0.15f) {
            val checkT = StructuralSnap.transform(segment(successProgress.value, 0.18f, 0.85f))
            val badgeR = radius * 0.42f * StructuralSnap.transform(segment(successProgress.value, 0.10f, 0.45f))
            drawDiamond(
                center = center,
                radius = badgeR,
                color = accentColor,
                filled = true,
            )
            if (checkT > 0f) {
                val p0 = Offset(center.x - radius * 0.16f, center.y + radius * 0.01f)
                val p1 = Offset(center.x - radius * 0.03f, center.y + radius * 0.14f)
                val p2 = Offset(center.x + radius * 0.19f, center.y - radius * 0.12f)
                val checkPath = Path().apply {
                    moveTo(p0.x, p0.y)
                    val seg1 = (checkT / 0.42f).coerceIn(0f, 1f)
                    lineTo(lerpF(p0.x, p1.x, seg1), lerpF(p0.y, p1.y, seg1))
                    if (checkT > 0.42f) {
                        val seg2 = ((checkT - 0.42f) / 0.58f).coerceIn(0f, 1f)
                        lineTo(lerpF(p1.x, p2.x, seg2), lerpF(p1.y, p2.y, seg2))
                    }
                }
                drawPath(
                    path = checkPath,
                    color = onPrimaryColor,
                    style = Stroke(
                        width = 2.4.dp.toPx() * strokeScale,
                        cap = StrokeCap.Square,
                        join = StrokeJoin.Miter,
                    ),
                )
            }
        }
    }
}

/**
 * 登录按钮内置的分段式金色连接进度条（替代独立进度框）：
 * 按当前连接阶段平滑推进已点亮段数，前沿活跃段附带呼吸脉冲，就绪时全段锁定满亮。
 */
@Composable
internal fun SegmentedLoginProgressTrack(
    progress: Float,
    isReady: Boolean,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 360, easing = ArchitecturalDecel),
        label = "login_bar_progress",
    )
    val infinite = rememberInfiniteTransition(label = "login_bar_pulse")
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 820, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "login_active_pulse",
    )

    val activeColor = colorScheme.primary
    val inactiveColor = colorScheme.outlineVariant.copy(alpha = 0.42f)

    Canvas(modifier = modifier.height(12.dp)) {
        val segmentCount = 10
        val gap = 4.dp.toPx()
        val segWidth = ((size.width - gap * (segmentCount - 1)) / segmentCount).coerceAtLeast(3f)
        val radius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
        val filledFloat = animatedProgress * segmentCount
        val activeIndex = filledFloat.toInt().coerceIn(0, segmentCount - 1)

        for (i in 0 until segmentCount) {
            val left = i * (segWidth + gap)
            val fill = (filledFloat - i).coerceIn(0f, 1f)

            // 底层未点亮槽位
            drawRoundRect(
                color = inactiveColor,
                topLeft = Offset(left, 1.dp.toPx()),
                size = Size(segWidth, size.height - 2.dp.toPx()),
                cornerRadius = radius,
            )

            // 已点亮金色段落
            if (fill > 0.01f) {
                val isLeading = !isReady && i == activeIndex
                val segAlpha = if (isLeading) lerpF(0.62f, 1f, pulse) else 1f
                val extraH = if (isLeading) lerpF(0f, 1.dp.toPx(), pulse) else 0.5.dp.toPx()
                drawRoundRect(
                    color = activeColor.copy(alpha = segAlpha),
                    topLeft = Offset(left, 1.dp.toPx() - extraH),
                    size = Size(segWidth * fill, (size.height - 2.dp.toPx()) + extraH * 2f),
                    cornerRadius = radius,
                )
            } else if (!isReady && i == activeIndex) {
                // 前沿准备中的微光段
                drawRoundRect(
                    color = activeColor.copy(alpha = lerpF(0.18f, 0.5f, pulse)),
                    topLeft = Offset(left, 1.dp.toPx()),
                    size = Size(segWidth, size.height - 2.dp.toPx()),
                    cornerRadius = radius,
                )
            }
        }
    }
}

private fun DrawScope.drawHermesArchitectureRig(
    center: Offset,
    radius: Float,
    frameProgress: Float,
    trussProgress: Float,
    rivetProgress: Float,
    portalProgress: Float,
    trussRotationDeg: Float,
    sweepProgress: Float,
    primaryColor: Color,
    structuralColor: Color,
    secondaryLineColor: Color,
    fillTint: Color,
    accentNodeColor: Color,
    strokeScale: Float,
) {
    val outerStroke = 1.65.dp.toPx() * strokeScale
    val hairlineStroke = 1.05.dp.toPx() * strokeScale
    val portalStroke = 2.8.dp.toPx() * strokeScale

    if (frameProgress > 0f) {
        val half = radius
        val chamfer = radius * 0.18f

        if (frameProgress > 0.4f) {
            val fillAlpha = ((frameProgress - 0.4f) / 0.6f).coerceIn(0f, 1f)
            val bgPath = buildChamferedOctagon(center, half, chamfer)
            drawPath(
                path = bgPath,
                color = fillTint.copy(alpha = fillTint.alpha * fillAlpha),
            )
        }

        val span = (half - chamfer) * frameProgress
        val corners = listOf(
            Pair(Offset(center.x - half + chamfer, center.y - half), Offset(1f, 0f)),
            Pair(Offset(center.x - half, center.y - half + chamfer), Offset(0f, 1f)),
            Pair(Offset(center.x + half - chamfer, center.y - half), Offset(-1f, 0f)),
            Pair(Offset(center.x + half, center.y - half + chamfer), Offset(0f, 1f)),
            Pair(Offset(center.x + half - chamfer, center.y + half), Offset(-1f, 0f)),
            Pair(Offset(center.x + half, center.y + half - chamfer), Offset(0f, -1f)),
            Pair(Offset(center.x - half + chamfer, center.y + half), Offset(1f, 0f)),
            Pair(Offset(center.x - half, center.y + half - chamfer), Offset(0f, -1f)),
        )
        for ((origin, dir) in corners) {
            drawLine(
                color = structuralColor,
                start = origin,
                end = Offset(origin.x + dir.x * span, origin.y + dir.y * span),
                strokeWidth = outerStroke,
                cap = StrokeCap.Square,
            )
        }

        val bevelT = segment(frameProgress, 0.35f, 1f)
        if (bevelT > 0f) {
            val bevelPairs = listOf(
                Offset(center.x - half, center.y - half + chamfer) to
                    Offset(center.x - half + chamfer, center.y - half),
                Offset(center.x + half - chamfer, center.y - half) to
                    Offset(center.x + half, center.y - half + chamfer),
                Offset(center.x + half, center.y + half - chamfer) to
                    Offset(center.x + half - chamfer, center.y + half),
                Offset(center.x - half + chamfer, center.y + half) to
                    Offset(center.x - half, center.y + half - chamfer),
            )
            for ((a, b) in bevelPairs) {
                drawLine(
                    color = primaryColor.copy(alpha = primaryColor.alpha * 0.85f * bevelT),
                    start = a,
                    end = Offset(lerpF(a.x, b.x, bevelT), lerpF(a.y, b.y, bevelT)),
                    strokeWidth = outerStroke,
                    cap = StrokeCap.Square,
                )
            }
        }

        val tickOut = radius * 1.13f
        val tickArm = radius * 0.12f * frameProgress
        drawCornerBrackets(
            center = center,
            halfWidth = tickOut,
            halfHeight = tickOut,
            armLength = tickArm,
            color = secondaryLineColor.copy(alpha = secondaryLineColor.alpha * frameProgress),
            strokeWidth = hairlineStroke,
        )
    }

    if (trussProgress > 0f) {
        val innerR = radius * 0.72f
        rotate(degrees = trussRotationDeg, pivot = center) {
            val strutLen = innerR * trussProgress
            val diag = strutLen * 0.7071f
            val strutAlpha = secondaryLineColor.alpha * 0.65f
            drawLine(
                color = secondaryLineColor.copy(alpha = strutAlpha),
                start = Offset(center.x - diag, center.y - diag),
                end = Offset(center.x + diag, center.y + diag),
                strokeWidth = hairlineStroke,
            )
            drawLine(
                color = secondaryLineColor.copy(alpha = strutAlpha),
                start = Offset(center.x + diag, center.y - diag),
                end = Offset(center.x - diag, center.y + diag),
                strokeWidth = hairlineStroke,
            )

            val top = Offset(center.x, center.y - innerR)
            val right = Offset(center.x + innerR, center.y)
            val bottom = Offset(center.x, center.y + innerR)
            val left = Offset(center.x - innerR, center.y)
            val edges = listOf(top to right, right to bottom, bottom to left, left to top)
            for ((a, b) in edges) {
                drawLine(
                    color = secondaryLineColor,
                    start = a,
                    end = Offset(lerpF(a.x, b.x, trussProgress), lerpF(a.y, b.y, trussProgress)),
                    strokeWidth = hairlineStroke * 1.15f,
                    cap = StrokeCap.Square,
                )
            }
        }
    }

    if (rivetProgress > 0f) {
        val nodeRadius = 2.1.dp.toPx() * strokeScale
        val innerR = radius * 0.72f
        val rad = Math.toRadians(trussRotationDeg.toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()

        fun rot(dx: Float, dy: Float) = Offset(
            center.x + dx * cosA - dy * sinA,
            center.y + dx * sinA + dy * cosA,
        )

        val nodes = listOf(
            Offset(center.x, center.y - radius),
            rot(0f, -innerR),
            Offset(center.x + radius, center.y),
            rot(innerR, 0f),
            Offset(center.x, center.y + radius),
            rot(0f, innerR),
            Offset(center.x - radius, center.y),
            rot(-innerR, 0f),
        )
        for (idx in nodes.indices) {
            val localT = segment(rivetProgress, idx * 0.09f, idx * 0.09f + 0.28f)
            if (localT > 0f) {
                val isPrimaryNode = idx % 2 == 1
                drawCircle(
                    color = if (isPrimaryNode) {
                        accentNodeColor.copy(alpha = accentNodeColor.alpha * localT)
                    } else {
                        structuralColor.copy(alpha = structuralColor.alpha * localT)
                    },
                    radius = nodeRadius * (0.5f + 0.5f * localT),
                    center = nodes[idx],
                )
            }
        }
    }

    if (portalProgress > 0f) {
        val pillarT = segment(portalProgress, 0.0f, 0.68f)
        val beamT = segment(portalProgress, 0.42f, 1.0f)
        val pillarOffsetX = radius * 0.26f
        val pillarHalfH = radius * 0.36f * pillarT

        drawLine(
            color = primaryColor,
            start = Offset(center.x - pillarOffsetX, center.y + radius * 0.36f),
            end = Offset(center.x - pillarOffsetX, center.y + radius * 0.36f - pillarHalfH * 2f),
            strokeWidth = portalStroke,
            cap = StrokeCap.Square,
        )
        drawLine(
            color = primaryColor,
            start = Offset(center.x + pillarOffsetX, center.y - radius * 0.36f),
            end = Offset(center.x + pillarOffsetX, center.y - radius * 0.36f + pillarHalfH * 2f),
            strokeWidth = portalStroke,
            cap = StrokeCap.Square,
        )
        if (beamT > 0f) {
            val halfSpan = pillarOffsetX * beamT
            drawLine(
                color = primaryColor,
                start = Offset(center.x - pillarOffsetX, center.y),
                end = Offset(center.x - pillarOffsetX + halfSpan, center.y),
                strokeWidth = portalStroke * 0.88f,
                cap = StrokeCap.Square,
            )
            drawLine(
                color = primaryColor,
                start = Offset(center.x + pillarOffsetX, center.y),
                end = Offset(center.x + pillarOffsetX - halfSpan, center.y),
                strokeWidth = portalStroke * 0.88f,
                cap = StrokeCap.Square,
            )
            drawDiamond(
                center = center,
                radius = radius * 0.115f * beamT,
                color = accentNodeColor,
                filled = true,
            )
        }
    }

    if (sweepProgress > 0.01f && sweepProgress < 0.99f) {
        val sweepOffset = lerpF(-radius * 1.4f, radius * 1.4f, sweepProgress)
        val sweepAlpha = sin(sweepProgress * PI).toFloat() * 0.28f
        val clipOctagon = buildChamferedOctagon(center, radius, radius * 0.18f)
        drawPath(
            path = clipOctagon,
            brush = Brush.linearGradient(
                colors = listOf(
                    Color.Transparent,
                    primaryColor.copy(alpha = sweepAlpha),
                    Color.Transparent,
                ),
                start = Offset(center.x + sweepOffset - radius * 0.45f, center.y - radius),
                end = Offset(center.x + sweepOffset + radius * 0.45f, center.y + radius),
            ),
        )
    }
}

private fun buildChamferedOctagon(center: Offset, half: Float, chamfer: Float): Path = Path().apply {
    moveTo(center.x - half + chamfer, center.y - half)
    lineTo(center.x + half - chamfer, center.y - half)
    lineTo(center.x + half, center.y - half + chamfer)
    lineTo(center.x + half, center.y + half - chamfer)
    lineTo(center.x + half - chamfer, center.y + half)
    lineTo(center.x - half + chamfer, center.y + half)
    lineTo(center.x - half, center.y + half - chamfer)
    lineTo(center.x - half, center.y - half + chamfer)
    close()
}

private fun DrawScope.drawDiamond(
    center: Offset,
    radius: Float,
    color: Color,
    filled: Boolean,
    strokeWidth: Float = 1.dp.toPx(),
) {
    if (radius <= 0.1f) return
    val path = Path().apply {
        moveTo(center.x, center.y - radius)
        lineTo(center.x + radius, center.y)
        lineTo(center.x, center.y + radius)
        lineTo(center.x - radius, center.y)
        close()
    }
    if (filled) {
        drawPath(path = path, color = color)
    } else {
        drawPath(path = path, color = color, style = Stroke(width = strokeWidth))
    }
}

private fun DrawScope.drawCornerBrackets(
    center: Offset,
    halfWidth: Float,
    halfHeight: Float,
    armLength: Float,
    color: Color,
    strokeWidth: Float,
) {
    val l = center.x - halfWidth
    val r = center.x + halfWidth
    val t = center.y - halfHeight
    val b = center.y + halfHeight

    drawLine(color, Offset(l, t), Offset(l + armLength, t), strokeWidth)
    drawLine(color, Offset(l, t), Offset(l, t + armLength), strokeWidth)
    drawLine(color, Offset(r, t), Offset(r - armLength, t), strokeWidth)
    drawLine(color, Offset(r, t), Offset(r, t + armLength), strokeWidth)
    drawLine(color, Offset(r, b), Offset(r - armLength, b), strokeWidth)
    drawLine(color, Offset(r, b), Offset(r, b - armLength), strokeWidth)
    drawLine(color, Offset(l, b), Offset(l + armLength, b), strokeWidth)
    drawLine(color, Offset(l, b), Offset(l, b - armLength), strokeWidth)
}
