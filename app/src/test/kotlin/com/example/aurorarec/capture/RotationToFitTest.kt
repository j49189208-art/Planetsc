package com.lbc.liblcat.planetsc.app.capture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「让源画面铺满画布」的旋转判定。
 *
 * 这是修复「横屏应用竖着录」的核心逻辑：当源尺寸与画布方向不一致时，
 * 必须旋转 90° 才能铺满，否则等比缩小后上下留大片黑边。
 *
 * 判定只看方向（横/竖）是否一致，是二元判断，
 * 不依赖屏幕绝对旋转角度的累积差值——后者在多次旋转后会算错。
 */
class RotationToFitTest {

    /** 复刻 CodecScreenRecorder.rotationToFit 的逻辑。 */
    private fun rotationToFit(
        sourceW: Int, sourceH: Int,
        canvasW: Int, canvasH: Int,
    ): Int {
        val sourceLandscape = sourceW > sourceH
        val canvasLandscape = canvasW > canvasH
        return if (sourceLandscape == canvasLandscape) 0 else 90
    }

    // ------------------------------------------------- 用户报告的实际场景

    @Test
    fun `横屏源配竖画布必须旋转九十度`() {
        // 这正是 bug：源 1608x720（横），画布 720x1608（竖）
        // 修复前旋转角被写死为 0，横画面被缩小塞进竖画布 → 「竖着录」
        assertEquals(90, rotationToFit(1608, 720, 720, 1608))
    }

    @Test
    fun `竖屏源配横画布必须旋转九十度`() {
        assertEquals(90, rotationToFit(720, 1608, 1608, 720))
    }

    @Test
    fun `方向一致时不旋转`() {
        assertEquals(0, rotationToFit(720, 1608, 720, 1608))
        assertEquals(0, rotationToFit(1608, 720, 1608, 720))
    }

    // ------------------------------------------------------------- 边界情况

    @Test
    fun `正方形不算横向`() {
        // width == height 时 sourceLandscape 为 false，按竖向处理。
        // 正方形与正方形之间应不旋转。
        assertEquals(0, rotationToFit(1000, 1000, 1000, 1000))
        // 正方形画布 vs 横屏源：方向不同，需要转。
        assertEquals(90, rotationToFit(1608, 720, 1000, 1000))
    }

    @Test
    fun `十六比九裁切出的画布仍按方向判定`() {
        // 720x1280 是 9:16 竖画布
        assertEquals(90, rotationToFit(1608, 720, 720, 1280))
        // 1280x720 是 16:9 横画布
        assertEquals(0, rotationToFit(1608, 720, 1280, 720))
    }

    @Test
    fun `极端宽高比也能正确判定`() {
        assertEquals(90, rotationToFit(4096, 100, 100, 4096))
        assertEquals(0, rotationToFit(4096, 100, 4096, 100))
    }

    @Test
    fun `旋转结果只有零和九十两种取值`() {
        val sizes = listOf(
            720 to 1608, 1608 to 720,
            1080 to 1920, 1920 to 1080,
            1000 to 1000, 4096 to 100,
        )
        for ((sw, sh) in sizes) {
            for ((cw, ch) in sizes) {
                val r = rotationToFit(sw, sh, cw, ch)
                assert(r == 0 || r == 90) {
                    "$sw x $sh → $cw x $ch 得到非法角度 $r"
                }
            }
        }
    }
}
