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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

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

/**
 * 复用几何 Path 缓冲区，避免绘制帧内重复分配对象。
 */
private class ArchitectureRigScratch {
    val octagonPath = Path()
    val diamondPath = Path()
    val checkPath = Path()
}

private fun lerpF(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction

private fun segment(progress: Float, start: Float, end: Float): Float {
    if (end <= start) return if (progress >= end) 1f else 0f
    return ((progress - start) / (end - start)).coerceIn(0f, 1f)
}

/**
 * 精密建筑底图：极低对比度的点阵网格、十字测绘交点与克制的仪表微光。
 * - 使用 `drawWithCache` 缓存径向渐变 Brush、全部点阵坐标与十字合并路径；
 * - 竖屏模式在开场位移期间不读取 `collapseProgressProvider`，完全跳过逐帧重绘；
 * - 零逐帧对象分配（单次 `drawPoints` + 单次 `drawPath` 替代原先 400+ 次循环绘制）。
 */
@Composable
internal fun ArchitecturalBlueprintBackground(
    isExpandedLandscape: Boolean,
    collapseProgressProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isDark = LocalDarkMode.current

    val backgroundColor = colorScheme.background
    val primaryColor = colorScheme.primary
    val gridDotColor = colorScheme.outlineVariant.copy(alpha = if (isDark) 0.28f else 0.38f)
    val crossHairColor = colorScheme.outline.copy(alpha = if (isDark) 0.22f else 0.25f)
    val radialGlowColor = primaryColor.copy(alpha = if (isDark) 0.08f else 0.06f)
    val secondaryGlowColor = colorScheme.tertiary.copy(alpha = if (isDark) 0.05f else 0.04f)
    val frameRuleColor = colorScheme.outlineVariant.copy(alpha = if (isDark) 0.34f else 0.45f)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(backgroundColor)
            .drawWithCache {
                val w = size.width
                val h = size.height
                val maxDim = maxOf(w, h)
                val cell = 28.dp.toPx()

                val glowCenter = if (isExpandedLandscape) {
                    Offset(w * 0.22f, h * 0.45f)
                } else {
                    Offset(w * 0.5f, h * 0.16f)
                }
                val primaryGlowRadius = maxDim * 0.58f
                val primaryGlowBrush = Brush.radialGradient(
                    colors = listOf(radialGlowColor, Color.Transparent),
                    center = glowCenter,
                    radius = primaryGlowRadius.coerceAtLeast(1f),
                )

                val secondaryCenter = if (isExpandedLandscape) {
                    Offset(w * 0.78f, h * 0.82f)
                } else {
                    Offset(w * 0.85f, h * 0.78f)
                }
                val secondaryGlowRadius = maxDim * 0.42f
                val secondaryGlowBrush = Brush.radialGradient(
                    colors = listOf(secondaryGlowColor, Color.Transparent),
                    center = secondaryCenter,
                    radius = secondaryGlowRadius.coerceAtLeast(1f),
                )

                val cols = (w / cell).toInt() + 1
                val rows = (h / cell).toInt() + 1
                val dotDiameter = 1.7.dp.toPx()
                val crossArm = 3.dp.toPx()
                val crossStroke = Stroke(width = 0.8.dp.toPx())
                val crosshairPath = Path()
                val dotPoints = ArrayList<Offset>((cols * rows).coerceAtLeast(16))

                for (col in 1 until cols) {
                    val x = col * cell
                    for (row in 1 until rows) {
                        val y = row * cell
                        if (col % 4 == 0 && row % 4 == 0) {
                            crosshairPath.moveTo(x - crossArm, y)
                            crosshairPath.lineTo(x + crossArm, y)
                            crosshairPath.moveTo(x, y - crossArm)
                            crosshairPath.lineTo(x, y + crossArm)
                        } else {
                            dotPoints.add(Offset(x, y))
                        }
                    }
                }

                val splitX = w * 0.42f
                val splitMargin = 32.dp.toPx()
                val splitStrokeWidth = 1.dp.toPx()
                val splitMarkerMax = 4.dp.toPx()
                val splitDiamondPath = Path()

                onDrawBehind {
                    drawCircle(
                        brush = primaryGlowBrush,
                        radius = primaryGlowRadius,
                        center = glowCenter,
                    )
                    drawCircle(
                        brush = secondaryGlowBrush,
                        radius = secondaryGlowRadius,
                        center = secondaryCenter,
                    )
                    if (dotPoints.isNotEmpty()) {
                        drawPoints(
                            points = dotPoints,
                            pointMode = PointMode.Points,
                            color = gridDotColor,
                            strokeWidth = dotDiameter,
                            cap = StrokeCap.Round,
                        )
                    }
                    drawPath(
                        path = crosshairPath,
                        color = crossHairColor,
                        style = crossStroke,
                    )

                    if (isExpandedLandscape) {
                        val collapseProgress = collapseProgressProvider()
                        if (collapseProgress > 0.05f) {
                            val lineAlpha = ((collapseProgress - 0.05f) / 0.95f).coerceIn(0f, 1f)
                            val halfSpan = (h * 0.5f - splitMargin) * lineAlpha
                            drawLine(
                                color = frameRuleColor.copy(alpha = frameRuleColor.alpha * lineAlpha),
                                start = Offset(splitX, h * 0.5f - halfSpan),
                                end = Offset(splitX, h * 0.5f + halfSpan),
                                strokeWidth = splitStrokeWidth,
                            )
                            drawDiamond(
                                path = splitDiamondPath,
                                center = Offset(splitX, h * 0.5f),
                                radius = splitMarkerMax * lineAlpha,
                                color = primaryColor.copy(alpha = 0.65f * lineAlpha),
                                filled = true,
                            )
                        }
                    }
                }
            },
    )
}

/**
 * 开场「结构生长 → GPU 层坍缩落位」叠加层：
 * 1. 辅助基准线/定位准星层：通过 `drawWithCache` 延迟到绘制期读取进度，零对象分配；
 * 2. 主徽标层：生长阶段原地组装；位移段（420–520ms，`CubicBezierEasing(0.22, 1, 0.36, 1)`）
 *    全程仅走 `graphicsLayer { translationX/translationY/scaleX/scaleY/alpha }`，不触发重组与重排；
 * 3. 字标层：固定常驻于开场层中，仅通过 `graphicsLayer { alpha; translationY }` 淡入淡出。
 */
@Composable
internal fun StructuralIntroOverlay(
    growthProgressProvider: () -> Float,
    collapseProgressProvider: () -> Float,
    isExpandedLandscape: Boolean,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    startCenter: Offset,
    startRadiusPx: Float,
    endCenter: Offset,
    endRadiusPx: Float,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current

    val primary = colorScheme.primary
    val onSurface = colorScheme.onSurface
    val outline = colorScheme.outline
    val outlineVariant = colorScheme.outlineVariant
    val surfaceContainerHigh = colorScheme.surfaceContainerHigh

    val emblemCanvasSidePx = (startRadiusPx * 2.5f).coerceAtLeast(1f)
    val emblemCanvasSideDp = with(density) { emblemCanvasSidePx.toDp() }
    val targetScale = (endRadiusPx / startRadiusPx.coerceAtLeast(1f)).coerceIn(0.15f, 1f)

    val wordmarkTopOffsetPx = with(density) {
        val minDimDp = min(viewportWidthPx, viewportHeightPx).toDp().value
        (minDimDp * 0.28f).coerceIn(74f, 116f).dp.toPx()
    }
    val wordmarkRisePx = with(density) { 14.dp.toPx() }
    val wordmarkExitShiftPx = with(density) { 12.dp.toPx() }
    // 抵消 letterSpacing 尾随空白与首尾字形光学重心偏差，仅整体右移按墨迹居中
    val wordmarkInkShiftPx = with(density) {
        2.4.sp.toPx() * 0.5f + 2.5.dp.toPx()
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 1. 辅助基准轴线、原点锁点与坍缩定位准星（纯绘制层，零逐帧分配）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val axisStroke = 1.dp.toPx()
                    val tickLen = 3.5.dp.toPx()
                    val bracketArm = 12.dp.toPx()
                    val bracketStroke = 1.25.dp.toPx()
                    val originMinRadius = 4.dp.toPx()
                    val originDiamondMax = 4.dp.toPx()
                    val portraitAxisOffset = 44.dp.toPx()
                    val maxBoxHalfW = min(w * 0.44f, 240.dp.toPx())
                    val pulseStroke = Stroke(width = 1.2.dp.toPx())
                    val scratch = ArchitectureRigScratch()

                    onDrawBehind {
                        val growth = growthProgressProvider()
                        val collapseT = collapseProgressProvider()
                        val fadeOutToLive = 1f - segment(collapseT, 0.82f, 1.0f)
                        if (fadeOutToLive <= 0f) return@onDrawBehind

                        val originT = ArchitecturalDecel.transform(segment(growth, 0.00f, 0.13f))
                        val axisT = ArchitecturalDecel.transform(segment(growth, 0.05f, 0.29f))

                        val currentCenterX = lerpF(startCenter.x, endCenter.x, collapseT)
                        val currentCenterY = lerpF(startCenter.y, endCenter.y, collapseT)
                        val currentRadius = lerpF(startRadiusPx, endRadiusPx, collapseT)

                        // 全屏基准轴线与刻度
                        if (axisT > 0f) {
                            val hSpan = w * 0.42f * axisT * (1f - collapseT * 0.35f)
                            val vSpan = h * 0.34f * axisT * (1f - collapseT)
                            val axisAlpha = lerpF(0.45f, 0.16f, collapseT) * fadeOutToLive

                            val hAxisY = if (isExpandedLandscape) {
                                currentCenterY
                            } else {
                                lerpF(startCenter.y, endCenter.y + portraitAxisOffset, collapseT)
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
                                    start = Offset(currentCenterX, currentCenterY - vSpan),
                                    end = Offset(currentCenterX, currentCenterY + vSpan),
                                    strokeWidth = axisStroke,
                                )
                            }

                            val tickAlpha = (1f - collapseT) * 0.55f * fadeOutToLive
                            if (tickAlpha > 0.01f) {
                                val tickStep = currentRadius * 0.35f
                                val tickColor = outlineVariant.copy(alpha = tickAlpha)
                                for (i in 1..4) {
                                    val dist = tickStep * i
                                    if (dist <= hSpan) {
                                        drawLine(
                                            color = tickColor,
                                            start = Offset(startCenter.x - dist, startCenter.y - tickLen),
                                            end = Offset(startCenter.x - dist, startCenter.y + tickLen),
                                            strokeWidth = axisStroke,
                                        )
                                        drawLine(
                                            color = tickColor,
                                            start = Offset(startCenter.x + dist, startCenter.y - tickLen),
                                            end = Offset(startCenter.x + dist, startCenter.y + tickLen),
                                            strokeWidth = axisStroke,
                                        )
                                    }
                                    if (dist <= vSpan) {
                                        drawLine(
                                            color = tickColor,
                                            start = Offset(startCenter.x - tickLen, startCenter.y - dist),
                                            end = Offset(startCenter.x + tickLen, startCenter.y - dist),
                                            strokeWidth = axisStroke,
                                        )
                                        drawLine(
                                            color = tickColor,
                                            start = Offset(startCenter.x - tickLen, startCenter.y + dist),
                                            end = Offset(startCenter.x + tickLen, startCenter.y + dist),
                                            strokeWidth = axisStroke,
                                        )
                                    }
                                }
                            }
                        }

                        // 坍缩期四角工作区定位准星
                        if (collapseT > 0.02f) {
                            val bracketAlpha = sin(collapseT * PI).toFloat().coerceIn(0f, 1f) * 0.55f * fadeOutToLive
                            if (bracketAlpha > 0.01f) {
                                val boxHalfW = lerpF(currentRadius, maxBoxHalfW, collapseT)
                                val boxHalfH = lerpF(currentRadius, h * 0.24f, collapseT)
                                val boxCenter = Offset(
                                    x = if (isExpandedLandscape) lerpF(startCenter.x, w * 0.71f, collapseT) else w * 0.5f,
                                    y = lerpF(startCenter.y, h * 0.52f, collapseT),
                                )
                                drawCornerBrackets(
                                    center = boxCenter,
                                    halfWidth = boxHalfW,
                                    halfHeight = boxHalfH,
                                    armLength = bracketArm,
                                    color = primary.copy(alpha = bracketAlpha),
                                    strokeWidth = bracketStroke,
                                )
                            }
                        }

                        // 原点锁点微脉冲环
                        if (originT > 0f && growth < 0.39f) {
                            val pulseAlpha = (1f - segment(growth, 0.11f, 0.36f)).coerceIn(0f, 1f)
                            val pulseRadius = lerpF(originMinRadius, startRadiusPx * 0.42f, originT)
                            drawCircle(
                                color = primary.copy(alpha = 0.45f * pulseAlpha),
                                radius = pulseRadius,
                                center = startCenter,
                                style = pulseStroke,
                            )
                            drawDiamond(
                                path = scratch.diamondPath,
                                center = startCenter,
                                radius = originDiamondMax * originT,
                                color = primary.copy(alpha = pulseAlpha),
                                filled = true,
                            )
                        }
                    }
                },
        )

        // 2. 主徽标层：生长原地绘制，坍缩位移全程仅走 graphicsLayer（不触发布局重排与路径重建）
        Box(
            modifier = Modifier
                .size(emblemCanvasSideDp)
                .graphicsLayer {
                    val collapseT = collapseProgressProvider()
                    val cx = lerpF(startCenter.x, endCenter.x, collapseT)
                    val cy = lerpF(startCenter.y, endCenter.y, collapseT)
                    val scale = lerpF(1f, targetScale, collapseT)
                    translationX = cx - emblemCanvasSidePx * 0.5f
                    translationY = cy - emblemCanvasSidePx * 0.5f
                    scaleX = scale
                    scaleY = scale
                    alpha = 1f - segment(collapseT, 0.80f, 1.0f)
                }
                .drawWithCache {
                    val localCenter = Offset(size.width * 0.5f, size.height * 0.5f)
                    val scratch = ArchitectureRigScratch()
                    val outerStroke = 1.65.dp.toPx()
                    val hairlineStroke = 1.05.dp.toPx()
                    val portalStroke = 2.8.dp.toPx()
                    val nodeRadius = 2.1.dp.toPx()
                    val structuralColor = onSurface.copy(alpha = 0.85f)
                    val secondaryLineColor = outline.copy(alpha = 0.65f)
                    val fillTint = surfaceContainerHigh.copy(alpha = 0.55f)

                    onDrawBehind {
                        val growth = growthProgressProvider()
                        val frameT = StructuralSnap.transform(segment(growth, 0.27f, 0.53f))
                        val trussT = ArchitecturalDecel.transform(segment(growth, 0.38f, 0.63f))
                        val rivetT = segment(growth, 0.50f, 0.71f)
                        val portalT = StructuralSnap.transform(segment(growth, 0.69f, 0.90f))
                        val calibrationAngle = 15f * (1f - portalT)
                        val sweepT = CrispInOut.transform(segment(growth, 0.87f, 1.00f))

                        drawHermesArchitectureRig(
                            scratch = scratch,
                            center = localCenter,
                            radius = startRadiusPx,
                            frameProgress = frameT,
                            trussProgress = trussT,
                            rivetProgress = rivetT,
                            portalProgress = portalT,
                            trussRotationDeg = calibrationAngle,
                            sweepProgress = sweepT,
                            primaryColor = primary,
                            structuralColor = structuralColor,
                            secondaryLineColor = secondaryLineColor,
                            fillTint = fillTint,
                            accentNodeColor = primary,
                            outerStroke = outerStroke,
                            hairlineStroke = hairlineStroke,
                            portalStroke = portalStroke,
                            nodeRadius = nodeRadius,
                        )
                    }
                },
        )

        // 3. 中央字标层：常驻于开场树中，通过 graphicsLayer 驱动透明度与位移，避免中途插拔导致重排
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .graphicsLayer {
                    val growth = growthProgressProvider()
                    val collapseT = collapseProgressProvider()
                    val wordmarkIn = segment(growth, 0.76f, 0.94f)
                    val wordmarkOut = 1f - segment(collapseT, 0.00f, 0.42f)
                    alpha = wordmarkIn * wordmarkOut
                    translationY = wordmarkTopOffsetPx +
                        (1f - wordmarkIn) * wordmarkRisePx -
                        collapseT * wordmarkExitShiftPx
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = OnboardingStrings.BRAND_CODE,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = JetbrainsMono,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 2.4.sp,
                ),
                color = onSurface,
                modifier = Modifier.graphicsLayer {
                    translationX = wordmarkInkShiftPx
                },
            )
            Text(
                text = OnboardingStrings.BRAND_SUBTITLE,
                style = MaterialTheme.typography.bodySmall.copy(
                    letterSpacing = 1.2.sp,
                ),
                color = colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 常驻活体几何徽标：坍缩完成后接管开场几何结构，实时响应授权等待、凭据就绪、连接握手、出错与成功。
 * 所有 Path / Stroke 均在 `drawWithCache` 内缓存复用，零逐帧对象分配。
 */
@Composable
internal fun HermesStructuralEmblem(
    visualState: EmblemVisualState,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val infinite = rememberInfiniteTransition(label = "emblem_kinetic")

    val connectPhase = infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "connect_phase",
    )

    val idleBreath = infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "idle_breath",
    )

    val targetRotation = animateFloatAsState(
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

    val accentColorState = animateColorAsState(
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
            val offsets = floatArrayOf(-6f, 5.5f, -4f, 2.5f, -1f, 0f)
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

    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val radius = min(this.size.width, this.size.height) * 0.44f
                val strokeScale = (radius / 64.dp.toPx()).coerceIn(0.68f, 1.15f)
                val shakeFactor = (radius / 48.dp.toPx()).coerceIn(0.45f, 1.2f)
                val outerStroke = 1.65.dp.toPx() * strokeScale
                val hairlineStroke = 1.05.dp.toPx() * strokeScale
                val portalStroke = 2.8.dp.toPx() * strokeScale
                val nodeRadius = 2.1.dp.toPx() * strokeScale
                val dotRadius = 2.6.dp.toPx() * strokeScale
                val successWaveStroke = Stroke(width = 1.6.dp.toPx() * strokeScale)
                val checkStroke = Stroke(
                    width = 2.4.dp.toPx() * strokeScale,
                    cap = StrokeCap.Square,
                    join = StrokeJoin.Miter,
                )
                val scratch = ArchitectureRigScratch()

                onDrawBehind {
                    val accentColor = accentColorState.value
                    val shakePx = errorShake.value.dp.toPx() * shakeFactor
                    val center = Offset(this.size.width * 0.5f + shakePx, this.size.height * 0.5f)
                    val phase = connectPhase.value

                    val kineticDeltaDeg = when (visualState) {
                        EmblemVisualState.CONNECTING -> {
                            val beat = (phase * 2f) % 1f
                            val stepped = StructuralSnap.transform(beat.coerceAtMost(0.7f) / 0.7f)
                            val halfIndex = if (phase >= 0.5f) 1f else 0f
                            (halfIndex + stepped) * 90f
                        }
                        EmblemVisualState.AUTHORIZING -> sin(phase * 2f * PI).toFloat() * 8f
                        else -> 0f
                    }

                    val successVal = successProgress.value
                    if (visualState == EmblemVisualState.SUCCESS && successVal > 0f) {
                        val waveRadius = radius * lerpF(0.95f, 1.28f, successVal)
                        val waveAlpha = (1f - successVal) * 0.65f
                        drawRect(
                            color = accentColor.copy(alpha = waveAlpha),
                            topLeft = Offset(center.x - waveRadius, center.y - waveRadius),
                            size = Size(waveRadius * 2f, waveRadius * 2f),
                            style = successWaveStroke,
                        )
                    }

                    val nodeAlpha = if (
                        visualState == EmblemVisualState.CONNECTING ||
                        visualState == EmblemVisualState.AUTHORIZING
                    ) {
                        0.62f + 0.38f * sin(phase * 2f * PI).toFloat()
                    } else {
                        0.78f + 0.22f * idleBreath.value
                    }

                    drawHermesArchitectureRig(
                        scratch = scratch,
                        center = center,
                        radius = radius,
                        frameProgress = 1f,
                        trussProgress = 1f,
                        rivetProgress = 1f,
                        portalProgress = if (visualState == EmblemVisualState.SUCCESS) {
                            1f - segment(successVal, 0f, 0.35f)
                        } else {
                            1f
                        },
                        trussRotationDeg = targetRotation.value + kineticDeltaDeg,
                        sweepProgress = 0f,
                        primaryColor = accentColor,
                        structuralColor = structuralColor,
                        secondaryLineColor = secondaryLineColor,
                        fillTint = fillTint,
                        accentNodeColor = accentColor.copy(alpha = nodeAlpha),
                        outerStroke = outerStroke,
                        hairlineStroke = hairlineStroke,
                        portalStroke = portalStroke,
                        nodeRadius = nodeRadius,
                    )

                    if (visualState == EmblemVisualState.CONNECTING) {
                        val travelDist = lerpF(radius * 1.12f, radius * 0.22f, ArchitecturalDecel.transform(phase))
                        val dotColor = accentColor.copy(alpha = sin(phase * PI).toFloat().coerceIn(0f, 1f))
                        drawCircle(dotColor, dotRadius, Offset(center.x - travelDist, center.y))
                        drawCircle(dotColor, dotRadius, Offset(center.x + travelDist, center.y))
                        drawCircle(dotColor, dotRadius, Offset(center.x, center.y - travelDist))
                        drawCircle(dotColor, dotRadius, Offset(center.x, center.y + travelDist))
                    }

                    if (visualState == EmblemVisualState.SUCCESS && successVal > 0.15f) {
                        val checkT = StructuralSnap.transform(segment(successVal, 0.18f, 0.85f))
                        val badgeR = radius * 0.42f * StructuralSnap.transform(segment(successVal, 0.10f, 0.45f))
                        drawDiamond(
                            path = scratch.diamondPath,
                            center = center,
                            radius = badgeR,
                            color = accentColor,
                            filled = true,
                        )
                        if (checkT > 0f) {
                            val p0x = center.x - radius * 0.16f
                            val p0y = center.y + radius * 0.01f
                            val p1x = center.x - radius * 0.03f
                            val p1y = center.y + radius * 0.14f
                            val p2x = center.x + radius * 0.19f
                            val p2y = center.y - radius * 0.12f
                            val checkPath = scratch.checkPath
                            checkPath.rewind()
                            checkPath.moveTo(p0x, p0y)
                            val seg1 = (checkT / 0.42f).coerceIn(0f, 1f)
                            checkPath.lineTo(lerpF(p0x, p1x, seg1), lerpF(p0y, p1y, seg1))
                            if (checkT > 0.42f) {
                                val seg2 = ((checkT - 0.42f) / 0.58f).coerceIn(0f, 1f)
                                checkPath.lineTo(lerpF(p1x, p2x, seg2), lerpF(p1y, p2y, seg2))
                            }
                            drawPath(
                                path = checkPath,
                                color = onPrimaryColor,
                                style = checkStroke,
                            )
                        }
                    }
                }
            },
    )
}

/**
 * 「登录凭据」行内置向右扫描脉冲光带画布：
 * - 单周期 1150ms（900ms 自左向右推进 + 250ms 波间静息），循环播放直至满足三波门控且网络就绪；
 * - 主光带采用左柔尾、右亮锋的非对称线性渐变，配合向右凸起的波前弧脊与底边同步微光轨，
 *   全过程仅在 `drawWithCache` 内缓存 Brush / Path / Stroke，零逐帧对象分配。
 */
@Composable
internal fun CredentialSweepWaveCanvas(
    cyclePhaseProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val waveColor = colorScheme.primary

    Box(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val bandWidth = (w * 0.46f).coerceAtLeast(1f)
            val bandHalfW = bandWidth * 0.5f
            val railWidth = (w * 0.40f).coerceAtLeast(1f)
            val railHeight = 2.dp.toPx()
            val railTop = (h - railHeight).coerceAtLeast(0f)
            val crestBowPx = 7.dp.toPx()
            val crestGlowStroke = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
            val crestCoreStroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
            val crestPath = Path()

            val sweepBandBrush = Brush.linearGradient(
                colors = listOf(
                    Color.Transparent,
                    waveColor.copy(alpha = 0.06f),
                    waveColor.copy(alpha = 0.14f),
                    waveColor.copy(alpha = 0.26f),
                    Color.Transparent,
                ),
                start = Offset(0f, 0f),
                end = Offset(bandWidth, h * 0.14f),
            )
            val railBrush = Brush.linearGradient(
                colors = listOf(
                    Color.Transparent,
                    waveColor.copy(alpha = 0.18f),
                    waveColor.copy(alpha = 0.52f),
                    Color.Transparent,
                ),
                start = Offset(0f, railTop),
                end = Offset(railWidth, railTop),
            )

            onDrawBehind {
                val cyclePhase = cyclePhaseProvider().coerceIn(0f, 1f)
                val activeFraction = OnboardingMotionSpec.WAVE_ACTIVE_FRACTION
                if (cyclePhase >= activeFraction) return@onDrawBehind

                val waveT = (cyclePhase / activeFraction).coerceIn(0f, 1f)
                val sweepProgress = OnboardingMotionSpec.WaveSweepEasing.transform(waveT)
                val fadeIn = segment(waveT, 0f, 0.12f)
                val fadeOut = 1f - segment(waveT, 0.80f, 1f)
                val envelope = (fadeIn * fadeOut).coerceIn(0f, 1f)
                if (envelope <= 0.005f) return@onDrawBehind

                // 光带中心从左外侧 (-bandHalfW) 单向推进到右外侧 (w + bandHalfW)
                val headX = lerpF(-bandHalfW, w + bandHalfW, sweepProgress)
                val bandLeft = headX - bandHalfW

                translate(left = bandLeft) {
                    drawRect(
                        brush = sweepBandBrush,
                        topLeft = Offset.Zero,
                        size = Size(bandWidth, h),
                        alpha = envelope,
                    )
                }

                // 底边同步向右推进的金色微光轨
                val railLeft = headX - railWidth * 0.62f
                translate(left = railLeft) {
                    drawRect(
                        brush = railBrush,
                        topLeft = Offset(0f, railTop),
                        size = Size(railWidth, railHeight),
                        alpha = envelope,
                    )
                }

                // 向右微凸的波前光脊，强化自左向右推进的方向感
                val crestX = headX + bandHalfW * 0.36f
                crestPath.rewind()
                crestPath.moveTo(crestX - crestBowPx * 0.35f, 0f)
                crestPath.cubicTo(
                    crestX + crestBowPx,
                    h * 0.30f,
                    crestX + crestBowPx,
                    h * 0.70f,
                    crestX - crestBowPx * 0.35f,
                    h,
                )
                drawPath(
                    path = crestPath,
                    color = waveColor.copy(alpha = 0.14f * envelope),
                    style = crestGlowStroke,
                )
                drawPath(
                    path = crestPath,
                    color = waveColor.copy(alpha = 0.38f * envelope),
                    style = crestCoreStroke,
                )
            }
        },
    )
}

private fun DrawScope.drawHermesArchitectureRig(
    scratch: ArchitectureRigScratch,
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
    outerStroke: Float,
    hairlineStroke: Float,
    portalStroke: Float,
    nodeRadius: Float,
) {
    val cx = center.x
    val cy = center.y

    if (frameProgress > 0f) {
        val half = radius
        val chamfer = radius * 0.18f

        if (frameProgress > 0.4f) {
            val fillAlpha = ((frameProgress - 0.4f) / 0.6f).coerceIn(0f, 1f)
            fillChamferedOctagonPath(scratch.octagonPath, cx, cy, half, chamfer)
            drawPath(
                path = scratch.octagonPath,
                color = fillTint.copy(alpha = fillTint.alpha * fillAlpha),
            )
        }

        val span = (half - chamfer) * frameProgress
        // 八段外框边直接绘制，避免每帧分配 List/Pair
        drawLine(structuralColor, Offset(cx - half + chamfer, cy - half), Offset(cx - half + chamfer + span, cy - half), outerStroke, StrokeCap.Square)
        drawLine(structuralColor, Offset(cx - half, cy - half + chamfer), Offset(cx - half, cy - half + chamfer + span), outerStroke, StrokeCap.Square)
        drawLine(structuralColor, Offset(cx + half - chamfer, cy - half), Offset(cx + half - chamfer - span, cy - half), outerStroke, StrokeCap.Square)
        drawLine(structuralColor, Offset(cx + half, cy - half + chamfer), Offset(cx + half, cy - half + chamfer + span), outerStroke, StrokeCap.Square)
        drawLine(structuralColor, Offset(cx + half - chamfer, cy + half), Offset(cx + half - chamfer - span, cy + half), outerStroke, StrokeCap.Square)
        drawLine(structuralColor, Offset(cx + half, cy + half - chamfer), Offset(cx + half, cy + half - chamfer - span), outerStroke, StrokeCap.Square)
        drawLine(structuralColor, Offset(cx - half + chamfer, cy + half), Offset(cx - half + chamfer + span, cy + half), outerStroke, StrokeCap.Square)
        drawLine(structuralColor, Offset(cx - half, cy + half - chamfer), Offset(cx - half, cy + half - chamfer - span), outerStroke, StrokeCap.Square)

        val bevelT = segment(frameProgress, 0.35f, 1f)
        if (bevelT > 0f) {
            val bevelColor = primaryColor.copy(alpha = primaryColor.alpha * 0.85f * bevelT)
            val bevelStep = chamfer * bevelT
            drawLine(bevelColor, Offset(cx - half, cy - half + chamfer), Offset(cx - half + bevelStep, cy - half + chamfer - bevelStep), outerStroke, StrokeCap.Square)
            drawLine(bevelColor, Offset(cx + half - chamfer, cy - half), Offset(cx + half - chamfer + bevelStep, cy - half + bevelStep), outerStroke, StrokeCap.Square)
            drawLine(bevelColor, Offset(cx + half, cy + half - chamfer), Offset(cx + half - bevelStep, cy + half - chamfer + bevelStep), outerStroke, StrokeCap.Square)
            drawLine(bevelColor, Offset(cx - half + chamfer, cy + half), Offset(cx - half + chamfer - bevelStep, cy + half - bevelStep), outerStroke, StrokeCap.Square)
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
        val diamondStroke = hairlineStroke * 1.15f
        rotate(degrees = trussRotationDeg, pivot = center) {
            val strutLen = innerR * trussProgress
            val diag = strutLen * 0.7071f
            val strutColor = secondaryLineColor.copy(alpha = secondaryLineColor.alpha * 0.65f)
            drawLine(strutColor, Offset(cx - diag, cy - diag), Offset(cx + diag, cy + diag), hairlineStroke)
            drawLine(strutColor, Offset(cx + diag, cy - diag), Offset(cx - diag, cy + diag), hairlineStroke)

            val top = Offset(cx, cy - innerR)
            val right = Offset(cx + innerR, cy)
            val bottom = Offset(cx, cy + innerR)
            val left = Offset(cx - innerR, cy)
            drawLine(secondaryLineColor, top, Offset(lerpF(top.x, right.x, trussProgress), lerpF(top.y, right.y, trussProgress)), diamondStroke, StrokeCap.Square)
            drawLine(secondaryLineColor, right, Offset(lerpF(right.x, bottom.x, trussProgress), lerpF(right.y, bottom.y, trussProgress)), diamondStroke, StrokeCap.Square)
            drawLine(secondaryLineColor, bottom, Offset(lerpF(bottom.x, left.x, trussProgress), lerpF(bottom.y, left.y, trussProgress)), diamondStroke, StrokeCap.Square)
            drawLine(secondaryLineColor, left, Offset(lerpF(left.x, top.x, trussProgress), lerpF(left.y, top.y, trussProgress)), diamondStroke, StrokeCap.Square)
        }
    }

    if (rivetProgress > 0f) {
        val innerR = radius * 0.72f
        val rad = Math.toRadians(trussRotationDeg.toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()

        fun drawRivet(idx: Int, x: Float, y: Float) {
            val localT = segment(rivetProgress, idx * 0.09f, idx * 0.09f + 0.28f)
            if (localT <= 0f) return
            val isPrimaryNode = idx % 2 == 1
            val color = if (isPrimaryNode) {
                accentNodeColor.copy(alpha = accentNodeColor.alpha * localT)
            } else {
                structuralColor.copy(alpha = structuralColor.alpha * localT)
            }
            drawCircle(color = color, radius = nodeRadius * (0.5f + 0.5f * localT), center = Offset(x, y))
        }

        drawRivet(0, cx, cy - radius)
        drawRivet(1, cx + innerR * sinA, cy - innerR * cosA)
        drawRivet(2, cx + radius, cy)
        drawRivet(3, cx + innerR * cosA, cy + innerR * sinA)
        drawRivet(4, cx, cy + radius)
        drawRivet(5, cx - innerR * sinA, cy + innerR * cosA)
        drawRivet(6, cx - radius, cy)
        drawRivet(7, cx - innerR * cosA, cy - innerR * sinA)
    }

    if (portalProgress > 0f) {
        val pillarT = segment(portalProgress, 0.0f, 0.68f)
        val beamT = segment(portalProgress, 0.42f, 1.0f)
        val pillarOffsetX = radius * 0.26f
        val pillarHalfH = radius * 0.36f * pillarT

        drawLine(
            color = primaryColor,
            start = Offset(cx - pillarOffsetX, cy + radius * 0.36f),
            end = Offset(cx - pillarOffsetX, cy + radius * 0.36f - pillarHalfH * 2f),
            strokeWidth = portalStroke,
            cap = StrokeCap.Square,
        )
        drawLine(
            color = primaryColor,
            start = Offset(cx + pillarOffsetX, cy - radius * 0.36f),
            end = Offset(cx + pillarOffsetX, cy - radius * 0.36f + pillarHalfH * 2f),
            strokeWidth = portalStroke,
            cap = StrokeCap.Square,
        )
        if (beamT > 0f) {
            val halfSpan = pillarOffsetX * beamT
            val beamStroke = portalStroke * 0.88f
            drawLine(primaryColor, Offset(cx - pillarOffsetX, cy), Offset(cx - pillarOffsetX + halfSpan, cy), beamStroke, StrokeCap.Square)
            drawLine(primaryColor, Offset(cx + pillarOffsetX, cy), Offset(cx + pillarOffsetX - halfSpan, cy), beamStroke, StrokeCap.Square)
            drawDiamond(
                path = scratch.diamondPath,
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
        fillChamferedOctagonPath(scratch.octagonPath, cx, cy, radius, radius * 0.18f)
        drawPath(
            path = scratch.octagonPath,
            brush = Brush.linearGradient(
                colors = listOf(
                    Color.Transparent,
                    primaryColor.copy(alpha = sweepAlpha),
                    Color.Transparent,
                ),
                start = Offset(cx + sweepOffset - radius * 0.45f, cy - radius),
                end = Offset(cx + sweepOffset + radius * 0.45f, cy + radius),
            ),
        )
    }
}

private fun fillChamferedOctagonPath(
    path: Path,
    cx: Float,
    cy: Float,
    half: Float,
    chamfer: Float,
) {
    path.rewind()
    path.moveTo(cx - half + chamfer, cy - half)
    path.lineTo(cx + half - chamfer, cy - half)
    path.lineTo(cx + half, cy - half + chamfer)
    path.lineTo(cx + half, cy + half - chamfer)
    path.lineTo(cx + half - chamfer, cy + half)
    path.lineTo(cx - half + chamfer, cy + half)
    path.lineTo(cx - half, cy + half - chamfer)
    path.lineTo(cx - half, cy - half + chamfer)
    path.close()
}

private fun DrawScope.drawDiamond(
    path: Path,
    center: Offset,
    radius: Float,
    color: Color,
    filled: Boolean,
    stroke: Stroke? = null,
) {
    if (radius <= 0.1f) return
    path.rewind()
    path.moveTo(center.x, center.y - radius)
    path.lineTo(center.x + radius, center.y)
    path.lineTo(center.x, center.y + radius)
    path.lineTo(center.x - radius, center.y)
    path.close()
    if (filled) {
        drawPath(path = path, color = color)
    } else if (stroke != null) {
        drawPath(path = path, color = color, style = stroke)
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

/**
 * v3 原始脉冲条（原样搬自 commit 2ea67072 的 `StructuralTelemetryBar`）：
 * 16 段竖条，波头自左向右扫过，波峰处抬高变亮，其余保持基高与低透明。
 * 节奏由外部 `cyclePhaseProvider`（0..1）驱动，波头位置映射到 -0.25..1.25。
 */
@Composable
internal fun StructuralTelemetryBar(
    cyclePhaseProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val activeColor = colorScheme.primary
    val baseColor = colorScheme.outlineVariant.copy(alpha = 0.45f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp),
    ) {
        val waveHead = lerpF(-0.25f, 1.25f, cyclePhaseProvider().coerceIn(0f, 1f))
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
