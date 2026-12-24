package com.lbc.liblcat.planetsc.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ChannelRepairer] 的单元测试。
 *
 * 背景（实测日志）：有设备的系统内录按双声道返回数据，但左声道峰值只有右声道的
 * 约 12%（左峰值=3127 右峰值=24639），听感上就是「只有右声道」。
 * 修复器要在攒够 0.5 秒有声帧后判定出偏声道，并把响的那一路叠加进弱的那一路。
 */
class ChannelRepairerTest {

    private val rate = 48_000
    private val blockFrames = 1024

    /** 造一块左右声道振幅不同的 PCM（交替符号保证峰值就是传入的振幅）。 */
    private fun block(leftAmp: Int, rightAmp: Int, frames: Int = blockFrames): ShortArray {
        val out = ShortArray(frames * 2)
        for (f in 0 until frames) {
            val sign = if (f % 2 == 0) 1 else -1
            out[f * 2] = (sign * leftAmp).toShort()
            out[f * 2 + 1] = (sign * rightAmp).toShort()
        }
        return out
    }

    /** 喂若干块，返回最后一块。 */
    private fun feed(
        repairer: ChannelRepairer,
        leftAmp: Int,
        rightAmp: Int,
        blocks: Int,
    ): ShortArray {
        var last = ShortArray(0)
        repeat(blocks) {
            last = block(leftAmp, rightAmp)
            repairer.process(last, blockFrames, 2)
        }
        return last
    }

    @Test
    fun `左声道完全没数据时用右声道补齐`() {
        val repairer = ChannelRepairer(rate)
        val last = feed(repairer, leftAmp = 0, rightAmp = 4000, blocks = 30)
        assertEquals(1, repairer.deadChannel)
        for (f in 0 until blockFrames) {
            assertEquals(
                "补齐后左声道应等于右声道",
                last[f * 2 + 1].toInt(),
                last[f * 2].toInt(),
            )
        }
    }

    @Test
    fun `左声道只有右声道一成多时也算偏声道`() {
        // 复现日志里的真实比例：左 3127 / 右 24639 ≈ 12.7%
        val repairer = ChannelRepairer(rate)
        val last = feed(repairer, leftAmp = 3127, rightAmp = 24639, blocks = 30)
        assertEquals(1, repairer.deadChannel)
        // 叠加：左 = 左 + 右（未溢出）
        assertEquals(3127 + 24639, last[0].toInt())
    }

    @Test
    fun `右声道没数据时用左声道补齐`() {
        val repairer = ChannelRepairer(rate)
        val last = feed(repairer, leftAmp = 3000, rightAmp = 0, blocks = 30)
        assertEquals(2, repairer.deadChannel)
        for (f in 0 until blockFrames) {
            assertEquals(last[f * 2].toInt(), last[f * 2 + 1].toInt())
        }
    }

    @Test
    fun `正常的立体声不被改动`() {
        val repairer = ChannelRepairer(rate)
        val last = feed(repairer, leftAmp = 3000, rightAmp = 2000, blocks = 30)
        assertEquals(0, repairer.deadChannel)
        assertNull(repairer.deadChannelLabel())
        assertEquals(3000, Math.abs(last[0].toInt()))
        assertEquals(2000, Math.abs(last[1].toInt()))
    }

    @Test
    fun `静音开头不会误判`() {
        val repairer = ChannelRepairer(rate)
        repeat(90) {
            val silent = ShortArray(blockFrames * 2)
            repairer.process(silent, blockFrames, 2)
        }
        assertEquals(0, repairer.deadChannel)
        feed(repairer, leftAmp = 2500, rightAmp = 2500, blocks = 30)
        assertEquals(0, repairer.deadChannel)
    }

    @Test
    fun `开头正常后来偏声道时仍会开始补齐`() {
        val repairer = ChannelRepairer(rate)
        // 先 2 秒正常立体声 → 判定正常
        feed(repairer, leftAmp = 2500, rightAmp = 2500, blocks = 90)
        assertEquals(0, repairer.deadChannel)
        // 之后左声道突然没了。复查是每秒一次、且以「上一个窗口」的峰值为准，
        // 因此需要足够长（>2 秒）才能拿到一个干净的全部偏声道的窗口。
        val last = feed(repairer, leftAmp = 0, rightAmp = 4000, blocks = 150)
        assertEquals(1, repairer.deadChannel)
        assertEquals(last[1].toInt(), last[0].toInt())
    }

    @Test
    fun `叠加不会溢出 16 位`() {
        val repairer = ChannelRepairer(rate)
        val last = feed(repairer, leftAmp = 0, rightAmp = 32767, blocks = 30)
        assertEquals(1, repairer.deadChannel)
        assertTrue("不能溢出成负数", last[0].toInt() > 0)
        assertEquals(32767, last[0].toInt())
    }

    @Test
    fun `单声道输入直接跳过`() {
        val repairer = ChannelRepairer(rate)
        val mono = ShortArray(blockFrames) { 3000.toShort() }
        repeat(30) { repairer.process(mono, blockFrames, 1) }
        assertEquals(0, repairer.deadChannel)
        assertEquals(3000.toShort(), mono[0])
    }
}
