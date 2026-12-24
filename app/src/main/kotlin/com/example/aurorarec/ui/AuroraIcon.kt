package com.lbc.liblcat.planetsc.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/**
 * 应用内所有图标。项目没有引入 androidx.compose.material:material-icons，
 * 因此这里用 Canvas 直接画：路径简单、体积可控、任意尺寸都清晰。
 *
 * 所有坐标按 0..1 的比例写，所以同一个图标换成 16dp 或 32dp 都不需要改。
 */
enum class AuroraIconKind {
    RECORD,
    PAUSE,
    STOP,
    SETTINGS,
    VIDEO,
    DELETE,
    SHARE,
    SHIELD,
    CLOSE,
    CHEVRON,
    CHECK,
    SEARCH,
    LOG,
}

@Composable
fun AuroraIcon(
    kind: AuroraIconKind,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Canvas(modifier = modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.09f
        fun p(x: Float, y: Float) = Offset(w * x, h * y)

        when (kind) {
            AuroraIconKind.RECORD ->
                drawCircle(tint, radius = w * 0.30f, center = center)

            AuroraIconKind.PAUSE -> {
                drawRoundRect(
                    tint,
                    topLeft = p(0.28f, 0.22f),
                    size = Size(w * 0.15f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.06f),
                )
                drawRoundRect(
                    tint,
                    topLeft = p(0.57f, 0.22f),
                    size = Size(w * 0.15f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.06f),
                )
            }

            AuroraIconKind.STOP -> drawRoundRect(
                tint,
                topLeft = p(0.26f, 0.26f),
                size = Size(w * 0.48f, h * 0.48f),
                cornerRadius = CornerRadius(w * 0.10f),
            )

            AuroraIconKind.SETTINGS -> {
                // 三条滑杆，比齿轮更贴合「参数设置」的含义
                val rows = listOf(0.30f to 0.36f, 0.50f to 0.66f, 0.70f to 0.44f)
                for ((y, knobX) in rows) {
                    drawLine(tint, p(0.16f, y), p(0.84f, y), stroke, StrokeCap.Round)
                    drawCircle(tint, radius = w * 0.11f, center = p(knobX, y))
                }
            }

            AuroraIconKind.VIDEO -> {
                drawRoundRect(
                    tint,
                    topLeft = p(0.14f, 0.26f),
                    size = Size(w * 0.72f, h * 0.48f),
                    cornerRadius = CornerRadius(w * 0.10f),
                    style = Stroke(stroke),
                )
                val play = Path().apply {
                    moveTo(w * 0.43f, h * 0.38f)
                    lineTo(w * 0.66f, h * 0.50f)
                    lineTo(w * 0.43f, h * 0.62f)
                    close()
                }
                drawPath(play, tint)
            }

            AuroraIconKind.DELETE -> {
                drawLine(tint, p(0.20f, 0.28f), p(0.80f, 0.28f), stroke, StrokeCap.Round)
                drawLine(tint, p(0.40f, 0.18f), p(0.60f, 0.18f), stroke, StrokeCap.Round)
                drawRoundRect(
                    tint,
                    topLeft = p(0.28f, 0.34f),
                    size = Size(w * 0.44f, h * 0.46f),
                    cornerRadius = CornerRadius(w * 0.07f),
                    style = Stroke(stroke),
                )
            }

            AuroraIconKind.SHARE -> {
                val a = p(0.28f, 0.50f)
                val b = p(0.72f, 0.26f)
                val c = p(0.72f, 0.74f)
                drawLine(tint, a, b, stroke * 0.8f, StrokeCap.Round)
                drawLine(tint, a, c, stroke * 0.8f, StrokeCap.Round)
                drawCircle(tint, w * 0.10f, a)
                drawCircle(tint, w * 0.10f, b)
                drawCircle(tint, w * 0.10f, c)
            }

            AuroraIconKind.SHIELD -> {
                val path = Path().apply {
                    moveTo(w * 0.50f, h * 0.14f)
                    lineTo(w * 0.80f, h * 0.28f)
                    lineTo(w * 0.80f, h * 0.52f)
                    quadraticTo(w * 0.80f, h * 0.74f, w * 0.50f, h * 0.88f)
                    quadraticTo(w * 0.20f, h * 0.74f, w * 0.20f, h * 0.52f)
                    lineTo(w * 0.20f, h * 0.28f)
                    close()
                }
                drawPath(path, tint, style = Stroke(stroke))
            }

            AuroraIconKind.CLOSE -> {
                drawLine(tint, p(0.28f, 0.28f), p(0.72f, 0.72f), stroke, StrokeCap.Round)
                drawLine(tint, p(0.72f, 0.28f), p(0.28f, 0.72f), stroke, StrokeCap.Round)
            }

            AuroraIconKind.CHEVRON -> {
                drawLine(tint, p(0.42f, 0.30f), p(0.62f, 0.50f), stroke, StrokeCap.Round)
                drawLine(tint, p(0.62f, 0.50f), p(0.42f, 0.70f), stroke, StrokeCap.Round)
            }

            AuroraIconKind.CHECK -> {
                drawLine(tint, p(0.24f, 0.52f), p(0.43f, 0.71f), stroke, StrokeCap.Round)
                drawLine(tint, p(0.43f, 0.71f), p(0.77f, 0.30f), stroke, StrokeCap.Round)
            }

            AuroraIconKind.SEARCH -> {
                // 放大镜：一个圆环加一条斜柄。
                drawCircle(
                    tint,
                    radius = w * 0.24f,
                    center = p(0.44f, 0.44f),
                    style = Stroke(stroke),
                )
                drawLine(tint, p(0.62f, 0.62f), p(0.80f, 0.80f), stroke, StrokeCap.Round)
            }

            AuroraIconKind.LOG -> {
                // 三条横线代表日志行，长度错落表示内容不均。
                val rows = listOf(0.28f to 0.72f, 0.50f to 0.56f, 0.72f to 0.66f)
                for ((y, endX) in rows) {
                    drawLine(tint, p(0.22f, y), p(endX, y), stroke, StrokeCap.Round)
                }
            }
        }
    }
}
