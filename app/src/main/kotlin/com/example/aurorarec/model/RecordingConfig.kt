package com.lbc.liblcat.planetsc.app.model

/**
 * 分辨率策略。
 *
 * 固定档位用「短边像素」表示（[shortEdge]），长边按屏幕比例推导；
 * 例如 1080p 在 1440x3200 的屏幕上得到 1080x2400。
 * 只会缩小、不会放大超过屏幕；[NATIVE] / [CUSTOM] 不使用 [shortEdge]。
 */
enum class ResolutionMode(val shortEdge: Int) {
    /** 360p，最省空间，长时间录屏用。 */
    P360(360),

    /** 480p。 */
    P480(480),

    /** 720p。 */
    P720(720),

    /** 短边固定 1080，长边按屏幕比例推导（手机上常见 1080x2400 这类）。 */
    P1080(1080),

    /** 1440p（2K）。 */
    P1440(1440),

    /** 屏幕原生分辨率。 */
    NATIVE(0),

    /** 自定义宽高。 */
    CUSTOM(0),
}

/** 帧率策略。 */
enum class FrameRateMode {
    /** 30 帧。 */
    FPS30,

    /** 60 帧（屏幕不足 60 时取屏幕刷新率）。 */
    FPS60,

    /** 取屏幕当前刷新率作为上限，最高 120。 */
    MAX,

    /** 自定义帧率。 */
    CUSTOM,
}

/** 音频来源。 */
enum class AudioSourceMode {
    /** 不录声音。 */
    NONE,

    /** 仅麦克风。 */
    MIC,

    /** 仅系统内录（其他应用播放的声音）。 */
    INTERNAL,

    /** 麦克风 + 系统内录，实时混音成一条音轨。 */
    BOTH,
}

/** 视频编码格式。 */
enum class VideoCodecChoice { AUTO, AVC, HEVC }

/** 画质档位，决定码率。 */
enum class Quality { LOW, MEDIUM, HIGH }

/**
 * 画面宽高比。
 *
 * 选定后录制画布会按该比例裁切，而不是拉伸——拉伸会让圆变椭圆。
 * [AUTO] 沿用屏幕比例，其余为固定比例。
 */
enum class AspectRatioMode {
    /** 跟随屏幕（不平裁）。 */
    AUTO,

    /** 16:9，最常见的视频比例（竖屏录制时自动取 9:16）。 */
    R16_9,

    /** 4:3。 */
    R4_3,

    /** 3:2。 */
    R3_2,

    /** 1:1 方形，适合社交平台的方形视频。 */
    R1_1,

    /** 21:9 超宽。 */
    R21_9,

    /** 自定义，取 [RecordingConfig.customAspectW] / [RecordingConfig.customAspectH]。 */
    CUSTOM,
}

/**
 * 录制方向。
 *
 * [AUTO] 跟随录制开始那一刻的屏幕方向；录制中旋转需要额外的分段处理，
 * 见 [com.lbc.liblcat.planetsc.app.capture.RotationAwareRecorder]。
 */
enum class OrientationMode { AUTO, PORTRAIT, LANDSCAPE }

data class Dimensions(val width: Int, val height: Int) {
    val pixels: Int get() = width * height
    override fun toString(): String = "${width}x$height"
}

/**
 * 一次录制的完整参数。全部字段都有默认值，便于逐步设置和持久化。
 */
data class RecordingConfig(
    val resolution: ResolutionMode = ResolutionMode.P1080,
    val customWidth: Int = 1080,
    val customHeight: Int = 1920,
    val frameRate: FrameRateMode = FrameRateMode.CUSTOM,
    /** 自定义帧率；允许小数（滑条旁的数值可直接键入），实际编码时取整。 */
    val customFps: Float = 60f,
    val codec: VideoCodecChoice = VideoCodecChoice.AUTO,
    val quality: Quality = Quality.HIGH,
    /** 手动码率（Mbps，允许小数）；0 表示按 [quality] 档位自动计算。 */
    val bitRateMbps: Float = 0f,
    val audio: AudioSourceMode = AudioSourceMode.MIC,
    val audioBitRate: Int = 192_000,
    /**
     * 免弹窗录制：有 root 时用系统 screenrecord 录视频，绕开 MediaProjection 授权弹窗。
     * 代价是编码器与码率参数不受控，且音频需要先单独录、录完再合并。
     */
    val silentCapture: Boolean = false,
    /** 画面宽高比。选定后按比例裁切画布，不拉伸画面。 */
    val aspectRatio: AspectRatioMode = AspectRatioMode.AUTO,
    /** 自定义宽高比的分子（[aspectRatio] 为 CUSTOM 时生效），允许小数，如 2.35:1。 */
    val customAspectW: Float = 16f,
    /** 自定义宽高比的分母。 */
    val customAspectH: Float = 9f,
    /** 录制方向。 */
    val orientation: OrientationMode = OrientationMode.AUTO,
    /**
     * 只捕获这些应用（UID）发出的声音；为空表示捕获所有可捕获应用。
     *
     * 底层是 [android.media.AudioPlaybackCaptureConfiguration.Builder.addMatchingUid]，
     * 因此仅在「系统内录」路径（MediaProjection + AudioPlaybackCapture）下有效，
     * 麦克风不涉及这个过滤。
     *
     * 注意仍受两条系统限制：目标应用必须允许被录制
     * （未声明 allowAudioPlaybackCapture=false），且声音必须是
     * USAGE_MEDIA / USAGE_GAME / USAGE_UNKNOWN 之一。
     */
    val targetUids: Set<Int> = emptySet(),
) {
    val usesMic: Boolean get() = audio == AudioSourceMode.MIC || audio == AudioSourceMode.BOTH
    val usesInternalAudio: Boolean
        get() = audio == AudioSourceMode.INTERNAL || audio == AudioSourceMode.BOTH
    val hasAudio: Boolean get() = audio != AudioSourceMode.NONE

    /** 是否限定了只录部分应用。 */
    val restrictsApps: Boolean get() = targetUids.isNotEmpty()
}

/**
 * 把「屏幕信息 + 用户设置」换算成编码器真正拿到的宽高、帧率与码率。
 *
 * 这里刻意不依赖任何 Android 类，纯 Kotlin 运算，方便直接单元测试。
 * 三条硬性约束：宽高必须是偶数（H.264/HEVC 编码器要求）、绝不放大超过屏幕、
 * 单边不超过 [MAX_EDGE]（超越多数硬编码器能力会直接初始化失败）。
 */
object VideoPlanner {

    const val MAX_EDGE = 4096
    const val MIN_EDGE = 16
    const val MAX_FPS = 120
    const val MIN_FPS = 15
    const val MAX_BITRATE_MBPS = 60
    const val MIN_BITRATE_MBPS = 0.1f

    /**
     * 计算录制画布尺寸。
     *
     * [displayWidth] × [displayHeight] 是屏幕**当前**的宽高（已随旋转变化）。
     *
     * 处理顺序刻意如此：
     * 1. 先按 [OrientationMode] 决定竖向还是横向——这是用户明确的意图；
     * 2. 再按 [ResolutionMode] 限制短边/取原生/自定义；
     * 3. 最后按 [AspectRatioMode] 裁切画布。
     *
     * 顺序反了会得到奇怪结果：先裁切再限分辨率，短边可能被二次缩放到非预期值。
     */
    fun planSize(
        displayWidth: Int,
        displayHeight: Int,
        config: RecordingConfig,
    ): Dimensions {
        if (displayWidth <= 0 || displayHeight <= 0) return Dimensions(1080, 1920)
        val screen = Dimensions(displayWidth, displayHeight)

        // 1) 方向：把屏幕归一成「竖向」再按需换轴。
        val wantLandscape = when (config.orientation) {
            OrientationMode.PORTRAIT -> false
            OrientationMode.LANDSCAPE -> true
            OrientationMode.AUTO -> displayWidth > displayHeight
        }
        val shortEdge = minOf(screen.width, screen.height)
        val longEdge = maxOf(screen.width, screen.height)
        val oriented = if (wantLandscape) {
            Dimensions(longEdge, shortEdge)
        } else {
            Dimensions(shortEdge, longEdge)
        }

        // 2) 分辨率限制
        val limited = when (config.resolution) {
            // 原生模式也要遵守方向：竖屏录制就该保持 h > w。
            ResolutionMode.NATIVE -> if (wantLandscape) screen.landscape() else screen.portrait()
            ResolutionMode.CUSTOM -> fitInside(
                Dimensions(config.customWidth, config.customHeight),
                oriented,
            )
            // 其余档位统一按短边缩放（360p / 480p / 720p / 1080p / 1440p）。
            else -> scaleShortEdgeTo(oriented, config.resolution.shortEdge)
        }

        // 3) 宽高比裁切
        val cropped = applyAspectRatio(limited, config, wantLandscape)

        return sanitize(cropped, oriented)
    }

    /** 归一成竖向（h ≥ w）。 */
    private fun Dimensions.portrait(): Dimensions =
        if (height >= width) this else Dimensions(height, width)

    /** 归一成横向（w ≥ h）。 */
    private fun Dimensions.landscape(): Dimensions =
        if (width >= height) this else Dimensions(height, width)

    /**
     * 按目标比例从 [base] 中裁出最大可用画布。
     *
     * 只裁不拉伸：拉伸会让画面里的圆形变成椭圆，且所有 UI 元素变形。
     * 若目标比例比屏幕更宽，则以宽度为准、裁掉上下；反之裁掉左右。
     */
    private fun applyAspectRatio(
        base: Dimensions,
        config: RecordingConfig,
        landscape: Boolean,
    ): Dimensions {
        val target = aspectValue(config) ?: return base
        // 横向画布用 w/h，竖向画布用 h/w，保证 16:9 在竖屏下是 9:16。
        val ratio = if (landscape) target else 1.0 / target
        if (ratio <= 0.0) return base

        val current = base.width.toDouble() / base.height
        return if (current > ratio) {
            // 太宽，裁左右
            Dimensions((base.height * ratio).toInt(), base.height)
        } else {
            // 太高，裁上下
            Dimensions(base.width, (base.width / ratio).toInt())
        }
    }

    /** 目标宽高比的数值（宽/高）；[AspectRatioMode.AUTO] 返回 null 表示不裁切。 */
    fun aspectValue(config: RecordingConfig): Double? = when (config.aspectRatio) {
        AspectRatioMode.AUTO -> null
        AspectRatioMode.R16_9 -> 16.0 / 9.0
        AspectRatioMode.R4_3 -> 4.0 / 3.0
        AspectRatioMode.R3_2 -> 3.0 / 2.0
        AspectRatioMode.R1_1 -> 1.0
        AspectRatioMode.R21_9 -> 21.0 / 9.0
        AspectRatioMode.CUSTOM -> {
            val w = config.customAspectW
            val h = config.customAspectH
            // 用 java.lang.Float 判有限值：Compose 预览解释器不认 Kotlin 的 inline 扩展。
            val ok = java.lang.Float.isFinite(w) && java.lang.Float.isFinite(h) && w > 0f && h > 0f
            if (ok) w.toDouble() / h.toDouble() else null
        }
    }

    fun planFrameRate(displayRefreshRate: Float, config: RecordingConfig): Int {
        // 用 java.lang.Float.isFinite 而不是 Kotlin 的 inline 扩展：
        // 语义完全相同，但 Compose 预览解释器只认前者。
        val refresh = if (java.lang.Float.isFinite(displayRefreshRate) && displayRefreshRate > 0f) {
            Math.round(displayRefreshRate)
        } else {
            60
        }.coerceIn(MIN_FPS, MAX_FPS)

        val raw: Float = when (config.frameRate) {
            FrameRateMode.FPS30 -> 30f
            FrameRateMode.FPS60 -> minOf(60, maxOf(refresh, 60)).toFloat()
            FrameRateMode.MAX -> refresh.toFloat()
            FrameRateMode.CUSTOM -> config.customFps
        }
        // 自定义值可以是小数（数值框里能键入 59.5），编码器只接受整数帧率。
        return Math.round(raw).coerceIn(MIN_FPS, MAX_FPS)
    }

    fun planBitRate(size: Dimensions, fps: Int, config: RecordingConfig): Int {
        // 手动码率优先，限制在 0.1–60 Mbps（允许小数，例如 12.5）；0 回退到自动计算。
        if (config.bitRateMbps > 0f) {
            val mbps = config.bitRateMbps.coerceIn(
                MIN_BITRATE_MBPS,
                MAX_BITRATE_MBPS.toFloat(),
            )
            return (mbps * 1_000_000).toInt()
        }
        val bitsPerPixel = when (config.quality) {
            Quality.LOW -> 0.05
            Quality.MEDIUM -> 0.10
            Quality.HIGH -> 0.16
        }
        // HEVC 同画质大约只需 AVC 的 65% 码率。
        val codecFactor = if (config.codec == VideoCodecChoice.HEVC) 0.65 else 1.0
        val raw = size.pixels.toDouble() * fps * bitsPerPixel * codecFactor
        // 自动计算也受手动滑块的同一个上限约束（60 Mbps）：
        // 4K@120 按公式会算到 150 Mbps 以上，远超多数硬编码器能稳撑的范围。
        return raw.toInt().coerceIn(2_000_000, MAX_BITRATE_MBPS * 1_000_000)
    }

    /** 短边缩放到 [target]，长边按比例跟随，且不放大。 */
    private fun scaleShortEdgeTo(base: Dimensions, target: Int): Dimensions {
        val shortEdge = minOf(base.width, base.height)
        if (shortEdge <= target) return base
        val ratio = target.toDouble() / shortEdge
        return Dimensions(
            (base.width * ratio).toInt(),
            (base.height * ratio).toInt(),
        )
    }

    /** 把 wants 等比塞进 bounds，不放大。 */
    private fun fitInside(wants: Dimensions, bounds: Dimensions): Dimensions {
        if (wants.width <= 0 || wants.height <= 0) return bounds
        val scale = minOf(
            bounds.width.toDouble() / wants.width,
            bounds.height.toDouble() / wants.height,
            1.0,
        )
        return Dimensions(
            (wants.width * scale).toInt(),
            (wants.height * scale).toInt(),
        )
    }

    private fun sanitize(wants: Dimensions, bounds: Dimensions): Dimensions {
        var w = wants.width.coerceAtMost(bounds.width)
        var h = wants.height.coerceAtMost(bounds.height)
        w = w.coerceIn(MIN_EDGE, MAX_EDGE) and 0x7FFFFFFE // 向下对齐到偶数
        h = h.coerceIn(MIN_EDGE, MAX_EDGE) and 0x7FFFFFFE
        return Dimensions(w, h)
    }
}
