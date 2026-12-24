package com.lbc.liblcat.planetsc.app.capture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 旋转合成器的核心数学：缩放比与相对旋转角。
 *
 * 这两处是最容易算错、又只能用肉眼在设备上发现的地方，
 * 因此把公式抽到这里用纯算术验证。
 * GL/EGL 本身无法在单元测试里跑，但矩阵推导可以。
 */
class RotationMathTest {

    /**
     * 计算等比适配的缩放比。
     *
     * 复刻 [GlScreenCompositor.computeMvp] 的算法：
     * 用「旋转后的包围盒」去比画布尺寸，取两者较小值。
     */
    private fun scaleFor(
        srcW: Int,
        srcH: Int,
        outW: Int,
        outH: Int,
        rotation: Int,
    ): Float {
        val swap = rotation == 90 || rotation == 270
        val boxW = if (swap) srcH else srcW
        val boxH = if (swap) srcW else srcH
        return minOf(outW.toFloat() / boxW, outH.toFloat() / boxH)
    }

    /** 旋转后内容实际占用的像素尺寸。 */
    private fun renderedSize(
        srcW: Int,
        srcH: Int,
        outW: Int,
        outH: Int,
        rotation: Int,
    ): Pair<Float, Float> {
        val s = scaleFor(srcW, srcH, outW, outH, rotation)
        val swap = rotation == 90 || rotation == 270
        val w = if (swap) srcH * s else srcW * s
        val h = if (swap) srcW * s else srcH * s
        return w to h
    }

    // ------------------------------------------------------- 竖屏开始转横屏

    @Test
    fun `竖屏画布下横屏内容旋转后正好铺满`() {
        // 画布 720x1608（竖屏开始），内容 1608x720（应用转横屏），转 90 度
        val (w, h) = renderedSize(1608, 720, 720, 1608, 90)
        assertEquals(720f, w, 0.5f)
        assertEquals(1608f, h, 0.5f)
    }

    @Test
    fun `竖屏画布下不旋转就会缩成一条窄带`() {
        // 这正是用户截图里「错误」的效果：内容 1608x720 塞进 720x1608 不旋转
        val (w, h) = renderedSize(1608, 720, 720, 1608, 0)
        assertEquals(720f, w, 0.5f)
        // 高度只有 322 左右，上下大片黑边
        assertEquals(322f, h, 1f)
    }

    // ------------------------------------------------------- 横屏开始转竖屏

    @Test
    fun `横屏画布下竖屏内容旋转后正好铺满`() {
        // 画布 1608x720（横屏开始），内容 720x1608（应用转竖屏），转 90 度
        val (w, h) = renderedSize(720, 1608, 1608, 720, 90)
        assertEquals(1608f, w, 0.5f)
        assertEquals(720f, h, 0.5f)
    }

    @Test
    fun `横屏画布下不旋转同样会缩成窄带`() {
        val (w, h) = renderedSize(720, 1608, 1608, 720, 0)
        assertEquals(322f, w, 1f)
        assertEquals(720f, h, 0.5f)
    }

    // ------------------------------------------------------------ 不旋转情况

    @Test
    fun `方向未变时缩放比为 1`() {
        assertEquals(1f, scaleFor(720, 1608, 720, 1608, 0), 0.001f)
        assertEquals(1f, scaleFor(1608, 720, 1608, 720, 0), 0.001f)
    }

    @Test
    fun `一百八十度旋转不改变包围盒`() {
        val (w, h) = renderedSize(720, 1608, 720, 1608, 180)
        assertEquals(720f, w, 0.5f)
        assertEquals(1608f, h, 0.5f)
    }

    @Test
    fun `二百七十度与九十度包围盒相同`() {
        val (w90, h90) = renderedSize(1608, 720, 720, 1608, 90)
        val (w270, h270) = renderedSize(1608, 720, 720, 1608, 270)
        assertEquals(w90, w270, 0.5f)
        assertEquals(h90, h270, 0.5f)
    }

    // ------------------------------------------------------------ 相对角度

    /** 复刻 [CodecScreenRecorder] 里的相对旋转计算。 */
    private fun relativeRotation(base: Int, current: Int): Int =
        ((current - base) % 360 + 360) % 360

    @Test
    fun `相对旋转角正确`() {
        // 竖屏开始（0），转 90 度
        assertEquals(90, relativeRotation(0, 90))
        // 竖屏开始，转 270 度
        assertEquals(270, relativeRotation(0, 270))
        // 横屏开始（90），转回竖屏（0）→ 应该是 270，而不是 0
        assertEquals(270, relativeRotation(90, 0))
        // 横屏开始（270），转回竖屏（0）
        assertEquals(90, relativeRotation(270, 0))
    }

    @Test
    fun `转一圈回到原位时相对角度为零`() {
        assertEquals(0, relativeRotation(0, 0))
        assertEquals(0, relativeRotation(90, 90))
    }

    @Test
    fun `相对角度永远落在零到三百五十九`() {
        val bases = listOf(0, 90, 180, 270)
        for (b in bases) {
            for (c in bases) {
                val r = relativeRotation(b, c)
                assert(r in 0..359) { "relativeRotation($b, $c) = $r 越界" }
            }
        }
    }
}
