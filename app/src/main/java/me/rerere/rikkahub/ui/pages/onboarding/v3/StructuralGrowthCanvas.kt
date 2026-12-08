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
import androidx.compose.foundation.layout.fillMaxWidth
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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

internal const val INTRO_TOTAL_DURATION_MS = 2250
internal const val INTRO_SKIP_COLLAPSE_MS = 280

internal enum class EmblemVisualState {
    STEP_ONE,
    STEP_TWO,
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

        // 顶部/左侧极克制的仪表面板微光，不破坏纯黑 AMOLED 背景的深邃感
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

        // 测绘基准点阵：每 4 格在交点绘制微十字标尺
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
            // 分割线中点铆标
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
 * 开场「结构生长 → 坍缩成界」连续矢量画布。
 *
 * 时间轴（0f..1f 对应 0.00s..2.25s）：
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

        // 各阶段标准化曲线
        val originT = ArchitecturalDecel.transform(segment(progress, 0.00f, 0.09f))
        val axisT = ArchitecturalDecel.transform(segment(progress, 0.04f, 0.21f))
        val frameT = StructuralSnap.transform(segment(progress, 0.20f, 0.39f))
        val trussT = ArchitecturalDecel.transform(segment(progress, 0.28f, 0.46f))
        val rivetT = segment(progress, 0.37f, 0.52f)
        val portalT = StructuralSnap.transform(segment(progress, 0.51f, 0.66f))
        val calibrationAngle = 15f * (1f - StructuralSnap.transform(segment(progress, 0.51f, 0.66f)))
        val sweepT = CrispInOut.transform(segment(progress, 0.64f, 0.74f))
        val collapseT = StructuralSnap.transform(segment(progress, 0.73f, 0.97f))

        // 坍缩阶段起止中心与尺度
        val startCenter = Offset(w * 0.5f, h * 0.45f)
        val startRadius = min(w, h) * if (isExpandedLandscape) 0.20f else 0.24f

        val endCenter = if (isExpandedLandscape) {
            Offset(w * 0.21f, h * 0.43f)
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

        // 坍缩末段淡出以便无缝交接给常驻 Live Emblem
        val fadeOutToLive = 1f - segment(progress, 0.94f, 1.00f)

        // 1. 起：全屏基准轴线（坍缩时演变为页眉/工作区结构基准线）
        if (axisT > 0f && fadeOutToLive > 0f) {
            val hSpan = w * 0.42f * axisT * (1f - collapseT * 0.35f)
            val vSpan = h * 0.34f * axisT * (1f - collapseT)
            val axisAlpha = lerpF(0.45f, 0.16f, collapseT) * fadeOutToLive
            val axisStroke = 1.dp.toPx()

            // 水平基准轴（坍缩时向下落位为界面水平标尺）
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

            // 垂直基准轴（坍缩时向中心收束消失）
            if (vSpan > 1f) {
                drawLine(
                    color = outline.copy(alpha = axisAlpha * (1f - collapseT)),
                    start = Offset(currentCenter.x, currentCenter.y - vSpan),
                    end = Offset(currentCenter.x, currentCenter.y + vSpan),
                    strokeWidth = axisStroke,
                )
            }

            // 轴线测绘刻度（沿主轴向外逐格浮现）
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

        // 2. 坍缩期四角工作区定位准星（从结构四角向外撑开界定出表单边界）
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

        // 3. 原点锁点微脉冲环（仅在“起”阶段闪现）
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

        // 4. 主建筑结构组装（承 + 转 + 落）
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
 * 常驻活体几何徽标：坍缩完成后接管开场几何结构，并实时响应步骤切换、连接握手、出错与锁定成功。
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

    // 步骤二切换时内菱形旋转 45° 锁定，连接中叠加节奏性校平旋转
    val stepRotation by animateFloatAsState(
        targetValue = when (visualState) {
            EmblemVisualState.STEP_ONE -> 0f
            EmblemVisualState.STEP_TWO -> 45f
            EmblemVisualState.CONNECTING -> 45f
            EmblemVisualState.ERROR -> 45f
            EmblemVisualState.SUCCESS -> 0f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "step_rotation",
    )

    val accentColor by animateColorAsState(
        targetValue = when (visualState) {
            EmblemVisualState.ERROR -> colorScheme.error
            EmblemVisualState.SUCCESS -> colorScheme.primary
            EmblemVisualState.CONNECTING -> colorScheme.primary
            else -> colorScheme.primary
        },
        animationSpec = tween(durationMillis = 240),
        label = "accent_color",
    )

    // 出错时执行克制的阻尼水平微震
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

    // 成功时绘制矢量勾选 + 方形共振波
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

        // 连接中的脉冲相位旋转：每次半拍加速、半拍停顿，有机械校准节拍而非匀速转圈
        val kineticDeltaDeg = if (visualState == EmblemVisualState.CONNECTING) {
            val beat = (connectPhase * 2f) % 1f
            val stepped = StructuralSnap.transform(beat.coerceAtMost(0.7f) / 0.7f)
            val halfIndex = if (connectPhase >= 0.5f) 1f else 0f
            (halfIndex + stepped) * 90f
        } else {
            0f
        }

        // 成功共振外框波纹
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

        // 绘制主体几何网关结构
        drawHermesArchitectureRig(
            center = center,
            radius = radius,
            frameProgress = 1f,
            trussProgress = 1f,
            rivetProgress = 1f,
            portalProgress = if (visualState == EmblemVisualState.SUCCESS) {
                (1f - segment(successProgress.value, 0f, 0.35f))
            } else {
                1f
            },
            trussRotationDeg = stepRotation + kineticDeltaDeg,
            sweepProgress = 0f,
            primaryColor = accentColor,
            structuralColor = structuralColor,
            secondaryLineColor = secondaryLineColor,
            fillTint = fillTint,
            accentNodeColor = accentColor.copy(
                alpha = if (visualState == EmblemVisualState.CONNECTING) {
                    0.65f + 0.35f * sin(connectPhase * 2f * PI).toFloat()
                } else {
                    0.78f + 0.22f * idleBreath
                },
            ),
            strokeScale = strokeScale,
        )

        // 连接中：四向轴线向中心汇聚的信号脉冲粒子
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

        // 成功：中心实心菱形 + 利落的矢量勾选路径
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
 * 12 格精密建筑脉冲遥测条：替代传统旋转进度圈，用于连接握手中。
 */
@Composable
internal fun StructuralTelemetryBar(
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val infinite = rememberInfiniteTransition(label = "telemetry_bar")
    val waveHead by infinite.animateFloat(
        initialValue = -0.25f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = CrispInOut),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wave_head",
    )

    val activeColor = colorScheme.primary
    val baseColor = colorScheme.outlineVariant.copy(alpha = 0.45f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp),
    ) {
        val count = 16
        val gap = 4.dp.toPx()
        val segWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
        val baseHeight = 4.dp.toPx()
        val maxHeight = size.height

        for (i in 0 until count) {
            val norm = i.toFloat() / (count - 1).coerceAtLeast(1)
            val dist = abs(norm - waveHead)
            val intensity = (1f - (dist / 0.28f)).coerceIn(0f, 1f)
            val barHeight = lerpF(baseHeight, maxHeight, intensity * intensity)
            val left = i * (segWidth + gap)
            val top = (size.height - barHeight) * 0.5f

            drawRoundRect(
                color = if (intensity > 0.05f) {
                    activeColor.copy(alpha = lerpF(0.28f, 1f, intensity))
                } else {
                    baseColor
                },
                topLeft = Offset(left, top),
                size = Size(segWidth, barHeight),
                cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
            )
        }
    }
}

/**
 * 主按钮内部三柱几何脉冲指示器（与 H 门拱语言呼应）。
 */
@Composable
internal fun StructuralButtonPulse(
    color: Color,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "btn_pulse")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 960, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "btn_phase",
    )

    Canvas(modifier = modifier.size(width = 18.dp, height = 14.dp)) {
        val barWidth = 2.6.dp.toPx()
        val gap = (size.width - barWidth * 3f) / 2f
        val minH = size.height * 0.34f
        val maxH = size.height

        for (i in 0 until 3) {
            val wave = (sin(phase - i * 0.95f) * 0.5f + 0.5f)
            val h = lerpF(minH, maxH, wave)
            val left = i * (barWidth + gap)
            val top = (size.height - h) * 0.5f
            drawRect(
                color = color.copy(alpha = lerpF(0.45f, 1f, wave)),
                topLeft = Offset(left, top),
                size = Size(barWidth, h),
            )
        }
    }
}

/**
 * 绘制完整的 Hermes 建筑几何骨架：
 * 1) 外切角工程框架（从四角向中点生长围合）
 * 2) 四向斜撑与内层 45° 菱形桁架
 * 3) 八个结构交点铆钉
 * 4) 中央 Hermes 抽象「H」双柱门拱 + 核心菱形
 * 5) 可选的定格斜向扫光
 */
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

    // 1. 外围工程框架（四角向中点生长围合）
    if (frameProgress > 0f) {
        val half = radius
        val chamfer = radius * 0.18f

        // 极浅结构底面填充
        if (frameProgress > 0.4f) {
            val fillAlpha = ((frameProgress - 0.4f) / 0.6f).coerceIn(0f, 1f)
            val bgPath = buildChamferedOctagon(center, half, chamfer)
            drawPath(
                path = bgPath,
                color = fillTint.copy(alpha = fillTint.alpha * fillAlpha),
            )
        }

        // 四角向四边中点生长的 L 形结构梁
        val span = (half - chamfer) * frameProgress
        val corners = listOf(
            // 左上
            Pair(Offset(center.x - half + chamfer, center.y - half), Offset(1f, 0f)),
            Pair(Offset(center.x - half, center.y - half + chamfer), Offset(0f, 1f)),
            // 右上
            Pair(Offset(center.x + half - chamfer, center.y - half), Offset(-1f, 0f)),
            Pair(Offset(center.x + half, center.y - half + chamfer), Offset(0f, 1f)),
            // 右下
            Pair(Offset(center.x + half - chamfer, center.y + half), Offset(-1f, 0f)),
            Pair(Offset(center.x + half, center.y + half - chamfer), Offset(0f, -1f)),
            // 左下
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

        // 四个 45° 切角斜边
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

        // 外缘四个独立角标刻度（Corner Ticks）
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

    // 2. 内层斜撑与旋转 45° 菱形桁架
    if (trussProgress > 0f) {
        val innerR = radius * 0.72f
        rotate(degrees = trussRotationDeg, pivot = center) {
            // 四条从中心顶出的对角斜撑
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

            // 菱形桁架四边同步绘制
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

    // 3. 八个结构节点铆钉（顺时针依次咬合点亮）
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

    // 4. 中央 Hermes 抽象「H」双柱门拱 + 核心菱形
    if (portalProgress > 0f) {
        val pillarT = segment(portalProgress, 0.0f, 0.68f)
        val beamT = segment(portalProgress, 0.42f, 1.0f)
        val pillarOffsetX = radius * 0.26f
        val pillarHalfH = radius * 0.36f * pillarT

        // 左柱（自下而上立起）
        drawLine(
            color = primaryColor,
            start = Offset(center.x - pillarOffsetX, center.y + radius * 0.36f),
            end = Offset(center.x - pillarOffsetX, center.y + radius * 0.36f - pillarHalfH * 2f),
            strokeWidth = portalStroke,
            cap = StrokeCap.Square,
        )
        // 右柱（自上而下立起）
        drawLine(
            color = primaryColor,
            start = Offset(center.x + pillarOffsetX, center.y - radius * 0.36f),
            end = Offset(center.x + pillarOffsetX, center.y - radius * 0.36f + pillarHalfH * 2f),
            strokeWidth = portalStroke,
            cap = StrokeCap.Square,
        )
        // 中央横梁（从两侧向中点合龙）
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
            // 核心菱形锚点
            drawDiamond(
                center = center,
                radius = radius * 0.115f * beamT,
                color = accentNodeColor,
                filled = true,
            )
        }
    }

    // 5. 定格瞬间的一束克制斜向扫光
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

    // 左上
    drawLine(color, Offset(l, t), Offset(l + armLength, t), strokeWidth)
    drawLine(color, Offset(l, t), Offset(l, t + armLength), strokeWidth)
    // 右上
    drawLine(color, Offset(r, t), Offset(r - armLength, t), strokeWidth)
    drawLine(color, Offset(r, t), Offset(r, t + armLength), strokeWidth)
    // 右下
    drawLine(color, Offset(r, b), Offset(r - armLength, b), strokeWidth)
    drawLine(color, Offset(r, b), Offset(r, b - armLength), strokeWidth)
    // 左下
    drawLine(color, Offset(l, b), Offset(l + armLength, b), strokeWidth)
    drawLine(color, Offset(l, b), Offset(l, b - armLength), strokeWidth)
}
