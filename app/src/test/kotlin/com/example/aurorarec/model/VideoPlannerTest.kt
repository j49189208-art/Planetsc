package com.lbc.liblcat.planetsc.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [VideoPlanner] 的单元测试。
 *
 * 这块逻辑不依赖任何 Android 类，纯算术，因此可以完整覆盖：
 * 分辨率换算、帧率钳制、码率推导。它们是录制能否成功启动的第一道关卡
 * （宽高奇数会让编码器直接初始化失败，超越屏幕会放大画质），
 * 所以在发布前必须锁住行为。
 */
class VideoPlannerTest {

    private val base = RecordingConfig()

    // ------------------------------------------------------------ 分辨率

    @Test
    fun `原生画质等于屏幕尺寸`() {
        val size = VideoPlanner.planSize(
            1080, 2400,
            base.copy(resolution = ResolutionMode.NATIVE),
        )
        assertEquals(Dimensions(1080, 2400), size)
    }

    @Test
    fun `1080p 模式在宽屏上保持短边 1080`() {
        // 1440x3200 的屏幕，短边 1440 > 1080，应缩到短边 1080。
        val size = VideoPlanner.planSize(
            1440, 3200,
            base.copy(resolution = ResolutionMode.P1080),
        )
        assertEquals(1080, minOf(size.width, size.height))
        // 长边按比例跟随：3200 * 1080 / 1440 = 2400
        assertEquals(2400, maxOf(size.width, size.height))
    }

    @Test
    fun `360p 最低档把短边缩到 360`() {
        val size = VideoPlanner.planSize(
            1080, 2400,
            base.copy(resolution = ResolutionMode.P360),
        )
        assertEquals(360, minOf(size.width, size.height))
        assertEquals(800, maxOf(size.width, size.height))
    }

    @Test
    fun `720p 与 1440p 档位短边正确`() {
        val p720 = VideoPlanner.planSize(
            1440, 3200,
            base.copy(resolution = ResolutionMode.P720),
        )
        assertEquals(720, minOf(p720.width, p720.height))

        val p1440 = VideoPlanner.planSize(
            1440, 3200,
            base.copy(resolution = ResolutionMode.P1440),
        )
        // 屏幕短边正好 1440，不放大也不再缩小。
        assertEquals(Dimensions(1440, 3200), p1440)
    }

    @Test
    fun `480p 档位在低分屏上不放大`() {
        val size = VideoPlanner.planSize(
            360, 800,
            base.copy(resolution = ResolutionMode.P480),
        )
        assertEquals(Dimensions(360, 800), size)
    }

    @Test
    fun `屏幕短边小于 1080 时不放大`() {
        // 720x1608 的手机选 1080p，不能放大，保持原分辨率。
        val size = VideoPlanner.planSize(
            720, 1608,
            base.copy(resolution = ResolutionMode.P1080),
        )
        assertEquals(Dimensions(720, 1608), size)
    }

    @Test
    fun `自定义尺寸大于屏幕时被等比压缩`() {
        val size = VideoPlanner.planSize(
            720, 1608,
            base.copy(
                resolution = ResolutionMode.CUSTOM,
                customWidth = 1080,
                customHeight = 1920,
            ),
        )
        // 缩放比 = min(720/1080, 1608/1920, 1.0) = 2/3
        assertEquals(720, size.width)
        assertEquals(1280, size.height)
    }

    @Test
    fun `自定义尺寸小于屏幕时原样使用`() {
        val size = VideoPlanner.planSize(
            1080, 2400,
            base.copy(
                resolution = ResolutionMode.CUSTOM,
                customWidth = 640,
                customHeight = 480,
            ),
        )
        assertEquals(Dimensions(640, 480), size)
    }

    @Test
    fun `宽高永远是偶数`() {
        // 奇数输入是最容易踩的坑：H.264/HEVC 编码器要求宽高为偶数。
        val size = VideoPlanner.planSize(
            1081, 2401,
            base.copy(resolution = ResolutionMode.NATIVE),
        )
        assertEquals(0, size.width % 2)
        assertEquals(0, size.height % 2)
    }

    @Test
    fun `非法屏幕尺寸回退到默认值`() {
        assertEquals(Dimensions(1080, 1920), VideoPlanner.planSize(0, 0, base))
        assertEquals(Dimensions(1080, 1920), VideoPlanner.planSize(-1, 100, base))
    }

    @Test
    fun `单边不超过编码器上限`() {
        val size = VideoPlanner.planSize(
            1080, 9000,
            base.copy(resolution = ResolutionMode.NATIVE),
        )
        assertTrue(size.width <= VideoPlanner.MAX_EDGE)
        assertTrue(size.height <= VideoPlanner.MAX_EDGE)
    }

    // -------------------------------------------------------------- 帧率

    @Test
    fun `最高帧率跟随屏幕刷新率`() {
        val config = base.copy(frameRate = FrameRateMode.MAX)
        assertEquals(60, VideoPlanner.planFrameRate(60f, config))
        assertEquals(120, VideoPlanner.planFrameRate(120f, config))
        assertEquals(90, VideoPlanner.planFrameRate(90f, config))
    }

    @Test
    fun `60 帧模式在高刷屏上仍为 60`() {
        val config = base.copy(frameRate = FrameRateMode.FPS60)
        assertEquals(60, VideoPlanner.planFrameRate(120f, config))
    }

    @Test
    fun `30 帧模式固定 30`() {
        val config = base.copy(frameRate = FrameRateMode.FPS30)
        assertEquals(30, VideoPlanner.planFrameRate(120f, config))
        assertEquals(30, VideoPlanner.planFrameRate(60f, config))
    }

    @Test
    fun `自定义帧率被钳制在合法范围`() {
        assertEquals(
            VideoPlanner.MIN_FPS,
            VideoPlanner.planFrameRate(
                60f,
                base.copy(frameRate = FrameRateMode.CUSTOM, customFps = 1f),
            ),
        )
        assertEquals(
            VideoPlanner.MAX_FPS,
            VideoPlanner.planFrameRate(
                60f,
                base.copy(frameRate = FrameRateMode.CUSTOM, customFps = 500f),
            ),
        )
    }

    @Test
    fun `自定义帧率允许小数并四舍五入取整`() {
        assertEquals(
            60,
            VideoPlanner.planFrameRate(
                60f,
                base.copy(frameRate = FrameRateMode.CUSTOM, customFps = 59.5f),
            ),
        )
        assertEquals(
            30,
            VideoPlanner.planFrameRate(
                60f,
                base.copy(frameRate = FrameRateMode.CUSTOM, customFps = 29.6f),
            ),
        )
    }

    @Test
    fun `刷新率非法时回退到 60`() {
        val config = base.copy(frameRate = FrameRateMode.MAX)
        assertEquals(60, VideoPlanner.planFrameRate(0f, config))
        assertEquals(60, VideoPlanner.planFrameRate(-1f, config))
        assertEquals(60, VideoPlanner.planFrameRate(Float.NaN, config))
    }

    @Test
    fun `刷新率超出范围时被钳制`() {
        val config = base.copy(frameRate = FrameRateMode.MAX)
        assertEquals(VideoPlanner.MAX_FPS, VideoPlanner.planFrameRate(240f, config))
    }

    // -------------------------------------------------------------- 码率

    @Test
    fun `画质越高码率越大`() {
        val size = Dimensions(1080, 1920)
        val low = VideoPlanner.planBitRate(size, 60, base.copy(quality = Quality.LOW))
        val medium = VideoPlanner.planBitRate(size, 60, base.copy(quality = Quality.MEDIUM))
        val high = VideoPlanner.planBitRate(size, 60, base.copy(quality = Quality.HIGH))
        assertTrue("中等画质应高于省空间", medium > low)
        assertTrue("高画质应高于中等", high > medium)
    }

    @Test
    fun `HEVC 同画质只需更少码率`() {
        val size = Dimensions(1080, 1920)
        val avc = VideoPlanner.planBitRate(
            size, 60,
            base.copy(codec = VideoCodecChoice.AVC, quality = Quality.HIGH),
        )
        val hevc = VideoPlanner.planBitRate(
            size, 60,
            base.copy(codec = VideoCodecChoice.HEVC, quality = Quality.HIGH),
        )
        assertTrue("HEVC 码率应低于 AVC", hevc < avc)
    }

    @Test
    fun `帧率越高码率越大`() {
        val size = Dimensions(1080, 1920)
        val at30 = VideoPlanner.planBitRate(size, 30, base)
        val at60 = VideoPlanner.planBitRate(size, 60, base)
        assertTrue(at60 > at30)
    }

    @Test
    fun `码率被钳制在合法范围`() {
        val tiny = VideoPlanner.planBitRate(Dimensions(16, 16), 15, base.copy(quality = Quality.LOW))
        assertTrue("码率下限", tiny >= 2_000_000)

        val huge = VideoPlanner.planBitRate(
            Dimensions(4096, 4096), 120,
            base.copy(quality = Quality.HIGH),
        )
        assertTrue("码率上限", huge <= VideoPlanner.MAX_BITRATE_MBPS * 1_000_000)
    }

    @Test
    fun `手动码率允许小数并生效`() {
        val size = Dimensions(720, 1608)
        val got = VideoPlanner.planBitRate(size, 60, base.copy(bitRateMbps = 12.5f))
        assertEquals(12_500_000, got)
    }

    @Test
    fun `手动码率为零走自动，极小值被抬到下限`() {
        val size = Dimensions(720, 1608)
        val auto = VideoPlanner.planBitRate(size, 60, base.copy(bitRateMbps = 0f))
        assertTrue("自动码率应远大于 0", auto > VideoPlanner.MIN_BITRATE_MBPS.toInt() * 1_000_000)

        val tiny = VideoPlanner.planBitRate(size, 60, base.copy(bitRateMbps = 0.01f))
        assertEquals((VideoPlanner.MIN_BITRATE_MBPS * 1_000_000).toInt(), tiny)
    }

    // ------------------------------------------------------------ 配置派生

    @Test
    fun `声音模式派生正确`() {
        assertTrue(base.copy(audio = AudioSourceMode.MIC).usesMic)
        assertTrue(!base.copy(audio = AudioSourceMode.MIC).usesInternalAudio)

        assertTrue(base.copy(audio = AudioSourceMode.INTERNAL).usesInternalAudio)
        assertTrue(!base.copy(audio = AudioSourceMode.INTERNAL).usesMic)

        val both = base.copy(audio = AudioSourceMode.BOTH)
        assertTrue(both.usesMic && both.usesInternalAudio)

        assertTrue(!base.copy(audio = AudioSourceMode.NONE).hasAudio)
    }

    @Test
    fun `限定应用时 restrictsApps 为真`() {
        assertTrue(!base.restrictsApps)
        assertTrue(base.copy(targetUids = setOf(10123)).restrictsApps)
    }

    // ---------------------------------------------------------- 宽高比

    @Test
    fun `十六比九在竖屏上得到九比十六`() {
        val size = VideoPlanner.planSize(
            720, 1608,
            base.copy(aspectRatio = AspectRatioMode.R16_9),
        )
        // 竖屏：9:16，即 w/h = 0.5625
        assertEquals(9.0 / 16.0, size.width.toDouble() / size.height, 0.01)
    }

    @Test
    fun `十六比九在横屏上得到十六比九`() {
        val size = VideoPlanner.planSize(
            1608, 720,
            base.copy(aspectRatio = AspectRatioMode.R16_9),
        )
        assertEquals(16.0 / 9.0, size.width.toDouble() / size.height, 0.01)
    }

    @Test
    fun `一比一在两个方向都是正方形`() {
        val portrait = VideoPlanner.planSize(
            720, 1608, base.copy(aspectRatio = AspectRatioMode.R1_1),
        )
        assertEquals(portrait.width, portrait.height)

        val landscape = VideoPlanner.planSize(
            1608, 720, base.copy(aspectRatio = AspectRatioMode.R1_1),
        )
        assertEquals(landscape.width, landscape.height)
    }

    @Test
    fun `三比二比例正确`() {
        val size = VideoPlanner.planSize(
            1608, 720,
            base.copy(aspectRatio = AspectRatioMode.R3_2),
        )
        assertEquals(3.0 / 2.0, size.width.toDouble() / size.height, 0.01)
    }

    @Test
    fun `自定义比例生效`() {
        val size = VideoPlanner.planSize(
            1608, 720,
            base.copy(
                aspectRatio = AspectRatioMode.CUSTOM,
                customAspectW = 21f,
                customAspectH = 9f,
            ),
        )
        assertEquals(21.0 / 9.0, size.width.toDouble() / size.height, 0.02)
    }

    @Test
    fun `自定义比例支持小数`() {
        val size = VideoPlanner.planSize(
            1608, 720,
            base.copy(
                aspectRatio = AspectRatioMode.CUSTOM,
                customAspectW = 2.35f,
                customAspectH = 1f,
            ),
        )
        assertEquals(2.35, size.width.toDouble() / size.height, 0.02)
    }

    @Test
    fun `非法自定义比例被忽略`() {
        val size = VideoPlanner.planSize(
            720, 1608,
            base.copy(
                aspectRatio = AspectRatioMode.CUSTOM,
                customAspectW = 0f,
                customAspectH = 0f,
            ),
        )
        // 退化为不裁切，保持屏幕比例
        assertEquals(720.0 / 1608.0, size.width.toDouble() / size.height, 0.01)
    }

    @Test
    fun `裁切后仍然是偶数`() {
        val size = VideoPlanner.planSize(
            721, 1609,
            base.copy(aspectRatio = AspectRatioMode.R16_9),
        )
        assertEquals(0, size.width % 2)
        assertEquals(0, size.height % 2)
    }

    @Test
    fun `AUTO 比例不做裁切`() {
        val size = VideoPlanner.planSize(
            720, 1608,
            base.copy(aspectRatio = AspectRatioMode.AUTO),
        )
        assertEquals(720.0 / 1608.0, size.width.toDouble() / size.height, 0.01)
    }

    // ------------------------------------------------------------ 方向

    @Test
    fun `强制竖屏时宽小于高`() {
        // 传入的是横屏尺寸，但用户要求竖屏录制
        val size = VideoPlanner.planSize(
            1608, 720,
            base.copy(orientation = OrientationMode.PORTRAIT),
        )
        assertTrue("竖屏应满足 h > w", size.height > size.width)
    }

    @Test
    fun `强制横屏时宽大于高`() {
        val size = VideoPlanner.planSize(
            720, 1608,
            base.copy(orientation = OrientationMode.LANDSCAPE),
        )
        assertTrue("横屏应满足 w > h", size.width > size.height)
    }

    @Test
    fun `AUTO 方向跟随屏幕`() {
        val portrait = VideoPlanner.planSize(
            720, 1608, base.copy(orientation = OrientationMode.AUTO),
        )
        assertTrue(portrait.height > portrait.width)

        val landscape = VideoPlanner.planSize(
            1608, 720, base.copy(orientation = OrientationMode.AUTO),
        )
        assertTrue(landscape.width > landscape.height)
    }

    @Test
    fun `横屏十六比九不会出现黑边缩放`() {
        // 这是用户反馈的核心问题：横屏应用在竖屏画布上被压小。
        // 强制横屏 + 16:9 后，画布本身就该是横的，不需要把内容塞进竖画布。
        val size = VideoPlanner.planSize(
            1608, 720,
            base.copy(
                orientation = OrientationMode.LANDSCAPE,
                aspectRatio = AspectRatioMode.R16_9,
            ),
        )
        assertTrue(size.width > size.height)
        assertEquals(16.0 / 9.0, size.width.toDouble() / size.height, 0.01)
    }

    @Test
    fun `AUTO 模式横屏开始时画布必须是横的`() {
        // 用户报告的实际 bug：自动旋转下，横屏开始录制却得到竖的画布。
        // 屏幕参数已按当前方向给出（1608x720），AUTO 必须跟随。
        val size = VideoPlanner.planSize(
            1608, 720,
            base.copy(
                orientation = OrientationMode.AUTO,
                resolution = ResolutionMode.NATIVE,
            ),
        )
        assertTrue(
            "横屏开始时应得到横向画布，实际 ${size.width}x${size.height}",
            size.width > size.height,
        )
    }

    @Test
    fun `AUTO 模式横屏开始配合十六比九仍是横的`() {
        val size = VideoPlanner.planSize(
            1608, 720,
            base.copy(
                orientation = OrientationMode.AUTO,
                aspectRatio = AspectRatioMode.R16_9,
            ),
        )
        assertTrue(size.width > size.height)
    }

    @Test
    fun `AUTO 模式竖屏开始时画布必须是竖的`() {
        val size = VideoPlanner.planSize(
            720, 1608,
            base.copy(
                orientation = OrientationMode.AUTO,
                resolution = ResolutionMode.NATIVE,
            ),
        )
        assertTrue(
            "竖屏开始时应得到竖向画布，实际 ${size.width}x${size.height}",
            size.height > size.width,
        )
    }
}
