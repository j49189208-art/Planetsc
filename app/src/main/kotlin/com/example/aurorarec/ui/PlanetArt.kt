package com.lbc.liblcat.planetsc.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.PathParser
import dev.chrisbanes.haze.HazeState
import com.lbc.liblcat.planetsc.app.service.RecordPhase
import com.lbc.liblcat.planetsc.app.util.PlanetGlyphPaths
import com.lbc.liblcat.planetsc.app.ui.theme.AuroraColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** 卡片磨砂背景共用的星空图层状态。没有 Provider 时卡片自动退回普通样式。 */
val LocalStarHaze = staticCompositionLocalOf<HazeState?> { null }

/**
 * 全屏的低调星空背景。
 *
 * 性能优化：
 * - 轨道弧线是静态的，单独一层 Canvas，只在首次布局时绘制，不随星星刷新；
 * - 星星用 8fps 的时钟驱动（每 125ms 更新一次），缓慢移动时肉眼几乎看不出差异，
 *   但大幅减少全屏重绘和后面卡片的模糊重算；
 * - 坐标按 [0,1) 取模回绕，星星漂出屏幕边缘就会从另一边回来，永远不会全部跑光；
 * - 颜色在冷白、淡蓝、暖金白、淡紫之间轻微变化，部分星星带柔和光晕。
 */
@Composable
fun PlanetBackdrop(modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val stars = remember {
        val rnd = Random(20261224)
        val palette = listOf(
            Color(0xFFF2F8FF),
            Color(0xFFC7E6FF),
            Color(0xFFFFF0D4),
            Color(0xFFE3D7FF),
        )
        List(22) {
            val angle = rnd.nextFloat() * (2f * Math.PI.toFloat())
            val speed = 0.0015f + rnd.nextFloat() * 0.0035f
            StarSpec(
                x = rnd.nextFloat(),
                y = rnd.nextFloat(),
                radius = 0.55f + rnd.nextFloat() * 1.05f,
                alpha = 0.32f + rnd.nextFloat() * 0.5f,
                color = palette[rnd.nextInt(palette.size)],
                speedX = cos(angle) * speed,
                speedY = sin(angle) * speed,
                glow = rnd.nextFloat() < 0.45f,
            )
        }
    }
    val time = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = System.nanoTime()
        while (true) {
            delay(125)
            time.floatValue = (System.nanoTime() - start) / 1_000_000_000f
        }
    }
    Box(modifier) {
        // 静态轨道层：不读动画状态，不会跟着星星一起重绘。
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val orbit = scheme.primary.copy(alpha = if (dark) 0.11f else 0.09f)
            val orbitViolet = scheme.tertiary.copy(alpha = if (dark) 0.08f else 0.06f)
            val stroke = 1.2.dp.toPx()
            // 右上角的大轨道：从页头后面掠过
            drawArc(
                color = orbit,
                startAngle = 195f,
                sweepAngle = 100f,
                useCenter = false,
                topLeft = Offset(w * 0.42f, -w * 0.10f),
                size = Size(w * 0.95f, w * 0.95f),
                style = Stroke(stroke),
            )
            // 左侧中部的第二条轨道，和右下角的第三条错开
            drawArc(
                color = orbitViolet,
                startAngle = 110f,
                sweepAngle = 85f,
                useCenter = false,
                topLeft = Offset(-w * 0.36f, h * 0.30f),
                size = Size(w * 0.85f, w * 0.85f),
                style = Stroke(stroke),
            )
            drawArc(
                color = orbit,
                startAngle = 300f,
                sweepAngle = 70f,
                useCenter = false,
                topLeft = Offset(w * 0.55f, h * 0.58f),
                size = Size(w * 0.62f, w * 0.62f),
                style = Stroke(stroke),
            )
        }
        // 星星层：只重绘这一层，且 8fps 刷新。
        Canvas(Modifier.fillMaxSize()) {
            val t = time.floatValue
            val starAlpha = if (dark) 0.55f else 0.28f
            stars.forEach { star ->
                // 取模回绕：星星离开屏幕后从对侧回来，保证画面里一直有星星。
                val sx = ((star.x + star.speedX * t) % 1f + 1f) % 1f
                val sy = ((star.y + star.speedY * t) % 1f + 1f) % 1f
                val center = Offset(sx * size.width, sy * size.height)
                val color = if (dark) star.color else scheme.primary
                val alpha = star.alpha * starAlpha
                val radius = star.radius.dp.toPx() * (if (dark) 1f else 0.85f)
                if (star.glow) {
                    // 一层柔和外晕即可，避免每帧画太多同心圆。
                    drawCircle(
                        color = color.copy(alpha = alpha * 0.12f),
                        radius = radius * 3.2f,
                        center = center,
                    )
                }
                drawCircle(
                    color = color.copy(alpha = alpha),
                    radius = radius,
                    center = center,
                )
            }
        }
    }
}

private data class StarSpec(
    val x: Float,
    val y: Float,
    val radius: Float,
    val alpha: Float,
    val color: Color,
    val speedX: Float,
    val speedY: Float,
    val glow: Boolean,
)

/**
 * 首页的「行星录制键」。
 *
 * 直接使用用户提供的 Planet.svg 的两条路径（星球月牙 + 星环），两层都保持透明画布，
 * 这样星环可以独立做动画：
 * - 星环只上下缓慢浮动，不绕中心旋转；
 * - 点击时星环轻轻晃动一下（阻尼衰减）；
 * - 待机是青→紫的主题渐变，录制/暂停时整体变暖黄色，不再使用红色；
 * - 发光用两层放大的低透明度路径模拟，没有卡通高光。
 */
@Composable
fun PlanetRecordDial(
    phase: RecordPhase,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val recording = phase == RecordPhase.RECORDING
    val paused = phase == RecordPhase.PAUSED
    val active = recording || paused

    // 青紫 ⇄ 暖黄的平滑过渡，而不是一帧内硬切。
    val color1 by animateColorAsState(
        targetValue = if (active) Color(0xFFFFC857) else Color(0xFF6FD3FF),
        animationSpec = tween(380), label = "planet-color-1",
    )
    val color2 by animateColorAsState(
        targetValue = if (active) Color(0xFFFFD27D) else Color(0xFF8ED8FF),
        animationSpec = tween(380), label = "planet-color-2",
    )
    val color3 by animateColorAsState(
        targetValue = if (active) Color(0xFFFFE9A8) else Color(0xFFB485FF),
        animationSpec = tween(380), label = "planet-color-3",
    )
    val glowColor by animateColorAsState(
        targetValue = if (active) AuroraColors.PlanetGold else Color(0xFF6FD3FF),
        animationSpec = tween(380), label = "planet-glow-color",
    )

    val bodyPath = remember { PathParser().parsePathString(PlanetGlyphPaths.BODY).toPath() }
    val ringPath = remember { PathParser().parsePathString(PlanetGlyphPaths.RING).toPath() }

    val transition = rememberInfiniteTransition(label = "planet-ring")
    val bob by transition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "ring-bob",
    )
    val pulse by transition.animateFloat(
        initialValue = 0.22f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "planet-glow",
    )
    val scope = rememberCoroutineScope()
    val wobble = remember { Animatable(0f) }

    Box(
        modifier
            .size(112.dp)
            .clip(CircleShape)
            .clickable {
                onClick()
                scope.launch {
                    wobble.snapTo(0f)
                    wobble.animateTo(
                        targetValue = 0f,
                        animationSpec = keyframes {
                            durationMillis = 520
                            0f at 0
                            4f at 60
                            -3f at 145
                            2.2f at 235
                            -1.5f at 330
                            0.8f at 420
                            0f at 520
                        },
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val c = center
            val scale = size.minDimension / PlanetGlyphPaths.VIEWBOX * 0.90f
            val glyphX = PlanetGlyphPaths.CENTER_X
            val glyphY = PlanetGlyphPaths.CENTER_Y
            val colors = listOf(color1, color2, color3)
            val glowStrength = if (recording) pulse else 0.22f
            val bobPx = bob * 1.2.dp.toPx()
            val brush = Brush.linearGradient(
                colors = colors,
                start = Offset(30f, 40f),
                end = Offset(280f, 280f),
            )

            fun drawGlyphLayer(
                path: Path,
                expand: Float,
                dy: Float,
                wobbleDeg: Float,
                glow: Color? = null,
                fill: Brush? = null,
            ) {
                rotate(degrees = wobbleDeg, pivot = c) {
                    translate(top = dy) {
                        withTransform({
                            translate(
                                left = c.x - glyphX * scale * expand,
                                top = c.y - glyphY * scale * expand,
                            )
                            scale(scaleX = scale * expand, scaleY = scale * expand, pivot = Offset.Zero)
                        }) {
                            if (fill != null) {
                                drawPath(path, fill)
                            } else if (glow != null) {
                                drawPath(path, glow)
                            }
                        }
                    }
                }
            }

            // 星球与星环各自的柔光（不填背景，只沿图形外轮廓发光）
            drawGlyphLayer(
                bodyPath, 1.10f, 0f, 0f,
                glow = glowColor.copy(alpha = 0.08f + glowStrength * 0.10f),
            )
            drawGlyphLayer(
                bodyPath, 1.05f, 0f, 0f,
                glow = glowColor.copy(alpha = 0.12f + glowStrength * 0.16f),
            )
            drawGlyphLayer(
                ringPath, 1.10f, bobPx, wobble.value,
                glow = glowColor.copy(alpha = 0.08f + glowStrength * 0.10f),
            )
            drawGlyphLayer(
                ringPath, 1.05f, bobPx, wobble.value,
                glow = glowColor.copy(alpha = 0.12f + glowStrength * 0.16f),
            )

            // 清晰的实体路径：两层都是透明画布，只保留自己的形状
            drawGlyphLayer(bodyPath, 1f, 0f, 0f, fill = brush)
            drawGlyphLayer(ringPath, 1f, bobPx, wobble.value, fill = brush)
        }
    }
}
