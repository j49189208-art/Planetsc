package com.lbc.liblcat.planetsc.app.capture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * MVP 矩阵的顺序约束。
 *
 * 这是「横屏开始录制画面不正常、竖屏开始却正常」的根因所在：
 * `android.opengl.Matrix` 的方法是**后乘**（`mvp = mvp × arg`），
 * 顶点经过的变换是 `mvp × v`，因此最后一次乘的矩阵最先作用于顶点。
 *
 * 正确顺序是 `P × R × S`，顶点经历 `S → R → P`：
 * 先放大到像素尺寸，再旋转，最后映射到 NDC。
 *
 * 旧代码写成 `S × R × P`，顶点先被 P 压小、再旋转、最后放大，
 * 而 P 是各向异性的，旋转会把形状在 NDC 里扭曲。
 * `rot = 0` 时 S 与 P 都是对角阵、可交换，所以碰巧正确。
 */
class MvpOrderTest {

    private fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        android.opengl.Matrix.multiplyMM(out, 0, a, 0, b, 0)
        return out
    }

    private fun scale(sx: Float, sy: Float): FloatArray =
        FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0)
            android.opengl.Matrix.scaleM(it, 0, sx, sy, 1f) }

    private fun rotate(deg: Float): FloatArray =
        FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0)
            android.opengl.Matrix.rotateM(it, 0, deg, 0f, 0f, 1f) }

    /** 用矩阵变换一个点。 */
    private fun apply(m: FloatArray, x: Float, y: Float): Pair<Float, Float> {
        val v = floatArrayOf(x, y, 0f, 1f)
        val out = FloatArray(4)
        android.opengl.Matrix.multiplyMV(out, 0, m, 0, v, 0)
        return out[0] to out[1]
    }

    // -------------------------------------------------- 旋转 0 时两种顺序等价

    @Test
    fun `零度时两种顺序结果相同`() {
        // rot=0 不产生旋转矩阵的非对角元，S 与 P 可交换。
        val s = scale(720f, 1608f)
        val p = scale(2f / 720f, 2f / 1608f)
        val correct = multiply(p, multiply(rotate(0f), s))
        val wrong = multiply(s, multiply(rotate(0f), p))

        for (pt in listOf(0.5f to 0.5f, -0.5f to -0.5f, 0.5f to -0.5f)) {
            val a = apply(correct, pt.first, pt.second)
            val b = apply(wrong, pt.first, pt.second)
            assertEquals("x", a.first, b.first, 1e-5f)
            assertEquals("y", a.second, b.second, 1e-5f)
        }
    }

    // ------------------------------------------ 旋转 90 时两种顺序结果不同

    @Test
    fun `九十度时错误顺序会产生不同结果`() {
        // 源 720x1608，画布 1608x720，需要旋转 90° 铺满。
        val srcW = 720f
        val srcH = 1608f
        val outW = 1608f
        val outH = 720f
        val scaleFactor = minOf(outW / srcH, outH / srcW) // = 1.0

        val s = scale(srcW * scaleFactor, srcH * scaleFactor)
        val r = rotate(-90f)
        val p = scale(2f / outW, 2f / outH)

        val correct = multiply(p, multiply(r, s))
        val wrong = multiply(s, multiply(r, p))

        val a = apply(correct, 0.5f, 0.5f)
        val b = apply(wrong, 0.5f, 0.5f)
        // 两种顺序必然给出不同顶点，说明顺序确实影响结果。
        val differs = kotlin.math.abs(a.first - b.first) > 1e-3f ||
            kotlin.math.abs(a.second - b.second) > 1e-3f
        assert(differs) {
            "旋转 90° 时两种乘法顺序应产生不同结果，实际都是 $a"
        }
    }

    @Test
    fun `正确顺序下旋转九十度后内容铺满画布`() {
        // 源 720x1608、画布 1608x720、旋转 90°：四角应落在 NDC 边界内且贴边。
        val srcW = 720f
        val srcH = 1608f
        val outW = 1608f
        val outH = 720f
        val scaleFactor = minOf(outW / srcH, outH / srcW)

        val m = multiply(
            scale(2f / outW, 2f / outH),
            multiply(rotate(-90f), scale(srcW * scaleFactor, srcH * scaleFactor)),
        )

        val corners = listOf(
            0.5f to 0.5f, -0.5f to 0.5f, 0.5f to -0.5f, -0.5f to -0.5f,
        ).map { apply(m, it.first, it.second) }

        // 所有角点都必须在 NDC [-1,1] 内（不溢出画布）。
        for ((x, y) in corners) {
            assert(x in -1.001f..1.001f) { "x=$x 超出 NDC" }
            assert(y in -1.001f..1.001f) { "y=$y 超出 NDC" }
        }
        // 且至少一个维度贴边（内容铺满，不是缩小居中）。
        val maxAbsX = corners.maxOf { kotlin.math.abs(it.first) }
        val maxAbsY = corners.maxOf { kotlin.math.abs(it.second) }
        assertEquals(1f, maxAbsX, 0.01f)
        assertEquals(1f, maxAbsY, 0.01f)
    }

    @Test
    fun `错误顺序下旋转九十度会溢出画布`() {
        // 复现旧 bug：S × R × P 会让顶点超出 NDC 范围。
        val srcW = 720f
        val srcH = 1608f
        val outW = 1608f
        val outH = 720f
        val scaleFactor = minOf(outW / srcH, outH / srcW)

        val wrong = multiply(
            scale(srcW * scaleFactor, srcH * scaleFactor),
            multiply(rotate(-90f), scale(2f / outW, 2f / outH)),
        )
        val corner = apply(wrong, 0.5f, 0.5f)
        val overflows = kotlin.math.abs(corner.first) > 1.001f ||
            kotlin.math.abs(corner.second) > 1.001f
        assert(overflows) {
            "旧顺序应当溢出画布，实际得到 $corner —— 若未溢出说明本测试的前提失效"
        }
    }
}
