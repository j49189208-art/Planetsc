package com.lbc.liblcat.planetsc.app.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.lbc.liblcat.planetsc.app.service.RecordPhase
import com.lbc.liblcat.planetsc.app.ui.theme.AuroraColors
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 全屏的低调星空背景。
 *
 * 只画很淡的星点和几条轨道弧线：星星用固定的伪随机种子生成，避免每次
 * 重组都闪烁/换位置，也不做闪烁动画（省电，且不会干扰读数）。
 */
@Composable
fun PlanetBackdrop(modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val stars = remember {
        val rnd = Random(20261224)
        List(48) {
            StarSpec(
                x = rnd.nextFloat(),
                y = rnd.nextFloat(),
                radius = 0.45f + rnd.nextFloat() * 1.1f,
                alpha = 0.22f + rnd.nextFloat() * 0.55f,
                accent = rnd.nextInt(5) == 0,
            )
        }
    }
    Canvas(modifier) {
        val baseStar = if (dark) Color(0xFFEAF6FF) else scheme.primary
        val starAlpha = if (dark) 0.30f else 0.20f
        stars.forEach { star ->
            drawCircle(
                color = (if (star.accent) AuroraColors.PlanetGold else baseStar)
                    .copy(alpha = star.alpha * starAlpha),
                radius = star.radius.dp.toPx() * (if (dark) 1f else 0.8f),
                center = Offset(star.x * size.width, star.y * size.height),
            )
        }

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
}

private data class StarSpec(
    val x: Float,
    val y: Float,
    val radius: Float,
    val alpha: Float,
    val accent: Boolean,
)

/**
 * 首页的「行星录制键」。
 *
 * 待机：青色行星 + 金色星环缓慢旋转，中央是录制圆点。
 * 录制：行星变珊瑚红、星环加速，外圈有呼吸光环，中央变成停止方块。
 * 暂停：星环停住，颜色保持珊瑚红。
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
    val accent = if (active) AuroraColors.Record else MaterialTheme.colorScheme.primary
    val ringColor = if (active) AuroraColors.Record else AuroraColors.PlanetGold

    val transition = rememberInfiniteTransition(label = "planet-orbit")
    val orbit by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when {
                    recording -> 2600
                    paused -> 22000
                    else -> 18000
                },
                easing = LinearEasing,
            ),
        ),
        label = "orbit-angle",
    )
    val pulse by transition.animateFloat(
        initialValue = 0.18f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "planet-pulse",
    )

    // 暂停时让星环停在一个固定角度，表示「轨道停止」。
    val angle = if (paused) -22f else orbit
    val glow = if (recording) pulse else 0.16f

    Box(
        modifier
            .size(112.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val c = center
            val r = size.minDimension * 0.255f

            // 外圈呼吸光晕
            drawCircle(
                color = accent.copy(alpha = 0.06f + glow * 0.10f),
                radius = r * 1.95f,
                center = c,
            )
            if (recording) {
                drawCircle(
                    color = accent.copy(alpha = glow * 0.55f),
                    radius = r * 1.42f,
                    center = c,
                    style = Stroke(width = 1.6.dp.toPx()),
                )
            }

            // 行星本体：用径向渐变做出球体的受光面
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.85f),
                        accent.copy(alpha = 0.95f),
                        accent.copy(alpha = 0.70f),
                    ),
                    center = Offset(c.x - r * 0.38f, c.y - r * 0.42f),
                    radius = r * 1.9f,
                ),
                radius = r,
                center = c,
            )
            // 表面淡淡的云带
            clipPath(
                Path().apply {
                    addOval(Rect(c.x - r, c.y - r, c.x + r, c.y + r))
                },
            ) {
                drawArc(
                    color = Color.White.copy(alpha = 0.10f),
                    startAngle = 15f,
                    sweepAngle = 150f,
                    useCenter = false,
                    topLeft = Offset(c.x - r * 1.3f, c.y - r * 0.15f),
                    size = Size(r * 2.6f, r * 1.1f),
                    style = Stroke(width = r * 0.16f),
                )
                drawArc(
                    color = Color.White.copy(alpha = 0.07f),
                    startAngle = 20f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(c.x - r * 1.3f, c.y + r * 0.35f),
                    size = Size(r * 2.6f, r * 1.0f),
                    style = Stroke(width = r * 0.12f),
                )
            }
            // 高光点
            drawCircle(
                color = Color.White.copy(alpha = 0.24f),
                radius = r * 0.28f,
                center = Offset(c.x - r * 0.36f, c.y - r * 0.40f),
            )

            // 倾斜的星环：椭圆长轴沿 -22° 方向，录制时随轨道角度旋转
            val ringAngle = -22f + angle
            rotate(degrees = ringAngle, pivot = c) {
                drawOval(
                    color = ringColor.copy(alpha = 0.90f),
                    topLeft = Offset(c.x - r * 1.72f, c.y - r * 0.62f),
                    size = Size(r * 3.44f, r * 1.24f),
                    style = Stroke(width = 2.2.dp.toPx()),
                )
                drawOval(
                    color = ringColor.copy(alpha = 0.32f),
                    topLeft = Offset(c.x - r * 1.42f, c.y - r * 0.50f),
                    size = Size(r * 2.84f, r * 1.00f),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }

            // 沿星环运行的小卫星
            val fixedTilt = Math.toRadians(-22.0)
            val theta = Math.toRadians((-22.0 + angle))
            val ex = cos(theta) * r * 1.72f
            val ey = sin(theta) * r * 0.62f
            val dx = c.x + (ex * cos(fixedTilt) - ey * sin(fixedTilt)).toFloat()
            val dy = c.y + (ex * sin(fixedTilt) + ey * cos(fixedTilt)).toFloat()
            drawCircle(
                color = if (active) AuroraColors.PlanetGold else Color.White.copy(alpha = 0.95f),
                radius = if (recording) 3.4.dp.toPx() else 2.4.dp.toPx(),
                center = Offset(dx, dy),
            )
        }
        AuroraIcon(
            kind = if (active) AuroraIconKind.STOP else AuroraIconKind.RECORD,
            modifier = Modifier.size(24.dp),
            tint = Color.White,
        )
    }
}
