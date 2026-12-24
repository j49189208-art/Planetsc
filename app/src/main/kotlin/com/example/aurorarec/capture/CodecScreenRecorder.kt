package com.lbc.liblcat.planetsc.app.capture

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import com.lbc.liblcat.planetsc.app.model.AudioSourceMode
import com.lbc.liblcat.planetsc.app.model.Dimensions
import com.lbc.liblcat.planetsc.app.model.VideoCodecChoice
import com.lbc.liblcat.planetsc.app.root.RootShell
import com.lbc.liblcat.planetsc.app.util.AppLog
import java.io.File
import java.util.concurrent.locks.ReentrantLock

/** 一次录制要用到的、已经算好的参数。 */
data class RecorderSpec(
    val size: Dimensions,
    val frameRate: Int,
    val bitRate: Int,
    val codec: VideoCodecChoice,
    val audio: AudioSourceMode,
    val audioBitRate: Int,
    val densityDpi: Int,
    /** 只捕获这些应用的声音；空集表示全部。仅内录路径有效。 */
    val targetUids: Set<Int> = emptySet(),
    /**
     * 是否启用「录制中自动跟随旋转」。
     *
     * 只在录制方向 = AUTO 时为 true。语义是：
     * 画布尺寸由开始录制那一刻的方向决定并固定；
     * 之后应用转向，就把新方向的画面旋转到能铺满原画布，而不是缩小塞进去。
     *
     * 显式选了竖屏/横屏时不启用——那种情况下用户已经明确指定了画布，
     * 内容该被裁切/留边，不应该再替他改变画面朝向。
     */
    val autoRotate: Boolean = false,
) {
    val hasAudio: Boolean get() = audio != AudioSourceMode.NONE
    val usesMic: Boolean
        get() = audio == AudioSourceMode.MIC || audio == AudioSourceMode.BOTH
    val usesInternal: Boolean
        get() = audio == AudioSourceMode.INTERNAL || audio == AudioSourceMode.BOTH
}

/**
 * 基于 MediaCodec + MediaMuxer 的录屏引擎。
 *
 * 为什么不直接用 MediaRecorder：系统内录（AudioPlaybackCapture）只能拿到 AudioRecord，
 * 而 MediaRecorder 不接受外部音频源；只有走 MediaCodec 才能同时支持
 * 「麦克风 / 内录 / 两者混音 / 静音」四种模式，并共享同一个 MP4。
 *
 * 视频帧直接由 VirtualDisplay 投进编码器的输入 Surface，帧率和时间戳由系统合成器给出，
 * 因此能真正跑满屏幕刷新率，不需要我们逐帧拷贝。
 */
class CodecScreenRecorder(
    private val context: android.content.Context,
    private val projection: MediaProjection,
    private val spec: RecorderSpec,
    private val outputFile: File,
    private val listener: Listener,
) {

    interface Listener {
        fun onStarted()

        /** 本次录制实际用到的音频来源，用于诊断（例如「麦克风」「系统内录 (root)」）。 */
        fun onAudioRoute(labels: List<String>)

        /** 旋转诊断信息，直接显示在界面上，免得用户去翻 logcat。 */
        fun onRotationDebug(info: String) {}

        /** 非错误的提示，例如参数被编码器能力调整，用普通横幅显示。 */
        fun onInfo(message: String) {}

        /**
         * 整段录制失败（编码器中断、启动失败等），录制已经没救了。
         * 与 [onError] 的区别：[onError] 只报某一路音频出问题、视频还在继续录。
         */
        fun onFatal(message: String, cause: Throwable?)

        fun onError(message: String, cause: Throwable?)
    }

    private val lock = Any()
    private var running = false
    private var paused = false

    private var videoCodec: MediaCodec? = null
    private var videoSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mime = MediaFormat.MIMETYPE_VIDEO_AVC

    /**
     * 实际交给编码器的画布尺寸、帧率与码率。
     *
     * 初值与 [spec] 相同，但 [prepareVideo] 会按编码器声明的能力范围把它们钳制住，
     * 因此可能与用户设置不同（例如设备最高只支持 60 帧而用户拖到了 120）。
     */
    private var canvas = spec.size
    private var encoderFps = spec.frameRate
    private var encoderBitRate = spec.bitRate
    private var encoderName = ""

    /** 实际生效的码率模式（BITRATE_MODE_CBR / BITRATE_MODE_VBR）。 */
    private var bitrateMode = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR

    /** GL 合成器；为 null 表示走直连模式（不支持录制中旋转）。 */
    private var glCompositor: GlScreenCompositor? = null

    /** 旋转轮询任务；停止时必须移除，否则会一直跑下去。 */
    private var rotationPoller: Runnable? = null

    /**
     * 上一次观察到的屏幕尺寸。
     * 轮询只比对「横/竖」这一个二元状态，尺寸本身用于更新缓存与日志。
     */
    private var lastSize = Dimensions(0, 0)

    private val expectedTracks = if (spec.hasAudio) 2 else 1
    private lateinit var sink: MuxerSink
    private val videoThread = Thread(::videoLoop, "aurora-video")
    private val audioThread = Thread(::audioLoop, "aurora-audio")

    // 音频侧状态，由 audioLoop 独占写入
    private val audioSources = mutableListOf<PcmSource>()
    private var audioCodec: MediaCodec? = null
    private var audioFailed = false

    private var handlerThread: HandlerThread? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            // 用户在系统 UI 里点了「停止共享」，或者权限被回收。
            stop()
        }
    }

    fun start() {
        synchronized(lock) {
            if (running) return
            check(!outputFile.exists()) { "输出文件已存在：${outputFile.absolutePath}" }
            outputFile.parentFile?.mkdirs()
            sink = MuxerSink(outputFile, expectedTracks)
            running = true
        }
        try {
            prepareVideo()
            prepareAudio()
            projection.registerCallback(projectionCallback, mainHandler())
            createVirtualDisplay()
            videoThread.start()
            if (spec.hasAudio) audioThread.start()
        } catch (t: Throwable) {
            fail("启动录制失败：${t.message}", t)
        }
    }

    fun setPaused(value: Boolean) {
        synchronized(lock) { paused = value }
        val display = virtualDisplay ?: return
        // 恢复时必须把 VirtualDisplay 指回 **GL 合成器的输入表面**（SurfaceTexture），
        // 而不是编码器的输入表面 videoSurface。
        //
        // 之前直接写 videoSurface，在走 GL 合成（录制中可旋转）的机型上会踩两个坑：
        // 1) 绕过了合成器，旋转/裁剪全部失效；
        // 2) VirtualDisplay 与 GL 的 EGL 窗口表面同时往同一个编码器 Surface 送帧，
        //    编码器直接进入错误状态，dequeueOutputBuffer 抛
        //    IllegalStateException（「Invalid to call at Released state」/
        //    「Pending dequeue output buffer request cancelled」），整段录制作废。
        //    日志里表现为「暂停→继续」后视频编码中断、eglSwapBuffers 失败。
        //
        // 直连模式（合成器为 null）下 videoSurface 才是正确的目标。
        val target = if (value) null else (glCompositor?.inputSurface ?: videoSurface)
        try {
            // 断开/接回输入表面即可冻结画面，编码器不需要重建。
            display.surface = target
        } catch (_: Throwable) {
        }
    }

    fun stop() {
        val shouldStop = synchronized(lock) {
            if (!running) return
            running = false
            true
        }
        if (!shouldStop) return
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {
        }
        virtualDisplay = null
        try {
            projection.unregisterCallback(projectionCallback)
        } catch (_: Throwable) {
        }
        try {
            videoCodec?.signalEndOfInputStream()
        } catch (_: Throwable) {
        }

        // 视频线程自己也可以调 stop()（编码出错时 fail() → stop()）。
        // join 自己会一直等到超时，白等 2 秒后再假装"线程未退出"，
        // 所以这里必须跳过自 join。
        if (Thread.currentThread() !== videoThread) {
            videoThread.join(2000)
            if (videoThread.isAlive) {
                AppLog.w(TAG, "视频线程 2s 内未退出，仍继续收尾")
            }
        }

        // 音频线程内部可能正卡在 dequeueInputBuffer(10s) 或 readBlock 的重试里。
        // 之前只等 1500ms 就 releaseAll()，等于在音频线程还在用编码器时把它释放了，
        // 直接抛 IllegalStateException，表现为"音频编码中断"。
        // 现在给足时间，并在线程仍存活时明确记录下来。
        if (spec.hasAudio) {
            audioThread.join(AUDIO_STOP_TIMEOUT_MS)
            if (audioThread.isAlive) {
                // 线程没退出就不能安全释放音频编码器；muxer 会在收尾时
                // 因未收到该轨道的 format 而自动只保留视频轨。
                AppLog.w(TAG, "音频线程 ${AUDIO_STOP_TIMEOUT_MS}ms 内未退出，跳过音频收尾")
            } else {
                AppLog.d(TAG, "音频线程已正常退出")
            }
        }

        releaseAll()
        try {
            sink.finish()
        } catch (_: Throwable) {
        }
        // 实测码率远低于目标时明确写出来：码率滑块"拖了没变化"就靠这行定位。
        if (encoderBitRate > 0) {
            val target = encoderBitRate / 1_000_000.0
            val actual = sink.videoMbps
            if (actual > 0 && target > 0 && actual < target * 0.5) {
                AppLog.w(
                    TAG,
                    "实测视频码率 ${"%.1f".format(actual)}Mbps，远低于目标 " +
                        "${"%.1f".format(target)}Mbps（编码器没有按目标码率产出）",
                )
            }
        }
        handlerThread?.quitSafely()
        handlerThread = null
    }

    // ---------------------------------------------------------------- 视频

    /**
     * 准备好视频编码器。
     *
     * 候选 mime 有多个：首选失败（板载硬件编码器不支持该尺寸、或 start 直接抛错）
     * 时按顺序回退，全部失败才把异常抛给调用方。
     */
    private fun prepareVideo() {
        val candidates = videoMimeCandidates(spec.codec)
        var lastError: Throwable? = null
        for (candidate in candidates) {
            try {
                openVideoEncoder(candidate)
                mime = candidate
                AppLog.d(
                    TAG,
                    "视频编码器就绪：${mimeLabel(mime)} $encoderName " +
                        "${canvas.width}x${canvas.height} " +
                        "@${encoderFps}帧 ${encoderBitRate / 1_000_000}Mbps " +
                        "${bitrateModeLabel()}",
                )
                notifyIfClamped()
                return
            } catch (t: Throwable) {
                lastError = t
                AppLog.e(
                    TAG,
                    "创建 ${mimeLabel(candidate)} 编码器失败" +
                        "（${spec.size.width}x${spec.size.height} " +
                        "@${spec.frameRate}帧 ${spec.bitRate / 1_000_000}Mbps）：" +
                        "${t.javaClass.simpleName}: ${t.message}",
                    t,
                )
                releaseVideoEncoder()
            }
        }
        throw lastError ?: IllegalStateException("没有可用的视频编码器")
    }

    private fun bitrateModeLabel(): String =
        if (bitrateMode == MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) "CBR" else "VBR"

    /** 参数被能力范围调整过时，把差异同时写进日志与界面。 */
    private fun notifyIfClamped() {
        val notes = mutableListOf<String>()
        if (canvas != spec.size) notes += "画布 ${spec.size}→$canvas"
        if (encoderFps != spec.frameRate) notes += "帧率 ${spec.frameRate}→$encoderFps"
        if (encoderBitRate != spec.bitRate) {
            notes += "码率 ${spec.bitRate / 1_000_000}→${encoderBitRate / 1_000_000}Mbps"
        }
        if (notes.isEmpty()) return
        val text = notes.joinToString("，")
        AppLog.w(TAG, "设置超出编码器能力，已自动调整为：$text")
        listener.onInfo("已按编码器能力调整：$text")
    }

    /**
     * 配置并启动视频编码器。
     *
     * 配置前先把尺寸/帧率/码率钳到该编码器 [MediaCodecInfo.VideoCapabilities]
     * 声明的范围内：`MediaCodec.configure` 自己不做校验，超范围的参数照样能
     * configure+start，几百毫秒后底层才报错，同步接口上表现为
     * `dequeueOutputBuffer` 抛「Pending dequeue output buffer request cancelled」，
     * 整段录制直接作废。所以我们先自己对齐，并对尺寸做对齐修正。
     */
    private fun openVideoEncoder(targetMime: String) {
        val info = findEncoderInfo(targetMime)
        val vc = info?.let {
            runCatching { it.getCapabilitiesForType(targetMime).videoCapabilities }.getOrNull()
        }
        val encCaps = info?.let {
            runCatching { it.getCapabilitiesForType(targetMime).encoderCapabilities }.getOrNull()
        }

        var w = spec.size.width
        var h = spec.size.height
        var fps = spec.frameRate
        var bitRate = spec.bitRate

        if (vc != null) {
            // 尺寸适配：精确 → 对齐修正 → 一路缩小，直到该编码器真的接受。
            //
            // 之前只做到"对齐修正"，不再接受就直接抛错。有些机型（例如 iQOO Z10X 的
            // c2.mtk.avc.encoder）声明的最大尺寸就不含 1080x2408（高度往往要求
            // 16 的倍数，2408 不是），于是录屏一启动就失败——用户只看到
            // "创建编码器失败"，实际只要缩到编码器支持的尺寸就能录。
            val fitted = fitSupportedSize(vc, w, h)
            if (fitted == null) {
                throw IllegalArgumentException(
                    "${info.name} 不支持尺寸 ${spec.size.width}x${spec.size.height}",
                )
            }
            if (fitted.first != w || fitted.second != h) {
                AppLog.w(
                    TAG,
                    "${info.name} 不支持 ${spec.size.width}x${spec.size.height}，" +
                        "改用编码器支持的 ${fitted.first}x${fitted.second}",
                )
            }
            w = fitted.first
            h = fitted.second
            runCatching { vc.getSupportedFrameRatesFor(w, h) }.getOrNull()?.let { rates ->
                val max = rates.upper.toInt().coerceAtLeast(1)
                val min = Math.ceil(rates.lower).toInt().coerceAtLeast(1)
                fps = fps.coerceIn(min, max)
            }
            val br = vc.bitrateRange
            bitRate = bitRate.coerceIn(br.lower, br.upper)
        }

        val format = MediaFormat.createVideoFormat(targetMime, w, h).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        // 码率模式按候选顺序尝试：先 CBR（码率可控），失败再退回 VBR。
        // 很多编码器明明能跑 CBR，isBitrateModeSupported 却返回 false，
        // 所以不能只信声明——真的 configure+start 一次才知道。
        var modeError: Throwable? = null
        for (mode in bitrateModeCandidates(encCaps)) {
            val codec = MediaCodec.createEncoderByType(targetMime)
            try {
                format.setInteger(MediaFormat.KEY_BITRATE_MODE, mode)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = codec.createInputSurface()
                codec.start()
                videoCodec = codec
                videoSurface = surface
                canvas = Dimensions(w, h)
                encoderFps = fps
                encoderBitRate = bitRate
                encoderName = info?.name ?: targetMime
                bitrateMode = mode
                return
            } catch (t: Throwable) {
                modeError = t
                runCatching { codec.release() }
                AppLog.w(
                    TAG,
                    "码率模式 $mode 启动失败，尝试下一个：" +
                        "${t.javaClass.simpleName}: ${t.message}",
                )
            }
        }
        throw modeError ?: IllegalStateException("视频编码器无法启动")
    }

    /**
     * 码率模式的候选顺序。
     *
     * 固定用 VBR 时，滑块上的码率只是"上限"：录静态画面时编码器几 Mbps
     * 就打发了，拖到 60 Mbps 也看不出区别，等于滑块没用。
     * CBR 会按目标码率持续产出，滑多少就是多少（代价是文件更大）。
     * 声明支持 CBR 就只用 CBR；没声明也先试一次 CBR，失败再退回 VBR。
     */
    private fun bitrateModeCandidates(
        encCaps: MediaCodecInfo.EncoderCapabilities?,
    ): List<Int> {
        val cbr = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
        val vbr = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
        if (encCaps == null) return listOf(vbr)
        val supportsCbr = runCatching { encCaps.isBitrateModeSupported(cbr) }
            .getOrDefault(false)
        return if (supportsCbr) listOf(cbr) else listOf(cbr, vbr)
    }

    private fun releaseVideoEncoder() {
        runCatching { videoCodec?.stop() }
        runCatching { videoCodec?.release() }
        videoCodec = null
        runCatching { videoSurface?.release() }
        videoSurface = null
    }

    /** 找到某个 mime 的编码器声明，优先硬件编码器。 */
    private fun findEncoderInfo(targetMime: String): MediaCodecInfo? {
        val infos = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                info.isEncoder &&
                    info.supportedTypes.any { it.equals(targetMime, ignoreCase = true) }
            }
        }.getOrNull().orEmpty()
        return infos.firstOrNull { !isSoftwareCodec(it.name) } ?: infos.firstOrNull()
    }

    /** 软件编码器（Google 的 OMX/google 与 c2.android）性能低，仅作兜底。 */
    private fun isSoftwareCodec(name: String): Boolean =
        name.startsWith("OMX.google.") || name.startsWith("c2.android.")

    /** 精确询问编码器是否支持该尺寸；查询本身抛异常时返回 null（视为未知）。 */
    private fun exactSizeSupported(
        vc: MediaCodecInfo.VideoCapabilities,
        width: Int,
        height: Int,
    ): Boolean? = runCatching { vc.isSizeSupported(width, height) }.getOrNull()

    /** 编码器是否接受该尺寸，或者按它的对齐要求向下对齐后接受。 */
    private fun sizeSupported(
        vc: MediaCodecInfo.VideoCapabilities,
        width: Int,
        height: Int,
    ): Boolean = exactSizeSupported(vc, width, height) == true ||
        exactSizeSupported(
            vc,
            downAlign(width, vc.widthAlignment),
            downAlign(height, vc.heightAlignment),
        ) == true

    /**
     * 找出该编码器真正接受的一个尺寸。
     *
     * 顺序：请求尺寸 → 按对齐要求向下对齐 → 按比例逐步缩小（0.9、0.8 …）。
     * 全部不行返回 null，由调用方抛错交给下一种编码格式兜底。
     *
     * 为什么不只依赖声明：部分实现 `isSizeSupported` 恰好返回 true，
     * 但 configure/start 之后底层才报错，所以调用方仍保留最终的失败回退。
     */
    private fun fitSupportedSize(
        vc: MediaCodecInfo.VideoCapabilities,
        width: Int,
        height: Int,
    ): Pair<Int, Int>? {
        if (exactSizeSupported(vc, width, height) == true) return width to height

        val aw = downAlign(width, vc.widthAlignment)
        val ah = downAlign(height, vc.heightAlignment)
        if (exactSizeSupported(vc, aw, ah) == true) return aw to ah

        // 再按比例缩小：从 0.9 一路降到 0.3，每档都先对齐再询问。
        var scale = 0.9f
        while (scale >= 0.3f) {
            val cw = downAlign((width * scale).toInt(), vc.widthAlignment)
            val ch = downAlign((height * scale).toInt(), vc.heightAlignment)
            if (cw > 0 && ch > 0 && exactSizeSupported(vc, cw, ch) == true) {
                return cw to ch
            }
            scale -= 0.1f
        }
        return null
    }

    /** 向下对齐到 [alignment] 的整数倍，且绝不为 0。 */
    private fun downAlign(value: Int, alignment: Int): Int {
        val step = if (alignment > 1) alignment else 2
        val aligned = value / step * step
        return if (aligned >= step) aligned else step
    }

    /**
     * 候选视频 mime，按优先级排列。
     *
     * AUTO 现在**优先 AVC**：HEVC 只有明确选择时才用。
     * 原因是硬件 HEVC 编码器在尺寸不是 16 的整数倍时（例如 720x1608）
     * 常常 start 成功、随后异步出错，表现为 dequeueOutputBuffer 抛
     * 「Pending dequeue output buffer request cancelled」，整段录制作废。
     * 之前 AUTO = 有 HEVC 编码器就用，等于默认踩这个坑。
     *
     * 选 HEVC 时还要求该编码器确实声明支持当前画布尺寸，
     * 只"存在一个 HEVC 编码器"并不代表它能编这个分辨率。
     */
    private fun videoMimeCandidates(choice: VideoCodecChoice): List<String> {
        val avc = MediaFormat.MIMETYPE_VIDEO_AVC
        val hevc = MediaFormat.MIMETYPE_VIDEO_HEVC
        val usable = when (choice) {
            VideoCodecChoice.AVC -> true
            else -> hevcUsable()
        }
        if (choice != VideoCodecChoice.AVC && !usable) {
            AppLog.w(
                TAG,
                "没有支持 ${spec.size.width}x${spec.size.height} 的 H.265 编码器，改用 H.264",
            )
        }
        return when (choice) {
            VideoCodecChoice.AVC -> listOf(avc)
            VideoCodecChoice.HEVC -> if (usable) listOf(hevc, avc) else listOf(avc)
            // AUTO 先 AVC，失败再试 HEVC。
            VideoCodecChoice.AUTO -> if (usable) listOf(avc, hevc) else listOf(avc)
        }
    }

    private fun mimeLabel(target: String): String = when (target) {
        MediaFormat.MIMETYPE_VIDEO_HEVC -> "H.265"
        MediaFormat.MIMETYPE_VIDEO_AVC -> "H.264"
        else -> target
    }

    /** 是否存在**能为当前画布尺寸编码**的 HEVC 硬件/软件编码器。 */
    private fun hevcUsable(): Boolean = runCatching {
        val hevc = MediaFormat.MIMETYPE_VIDEO_HEVC
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        list.codecInfos.any { info ->
            if (!info.isEncoder) return@any false
            if (info.supportedTypes.none { it.equals(hevc, ignoreCase = true) }) {
                return@any false
            }
            val caps = runCatching { info.getCapabilitiesForType(hevc) }.getOrNull()
            val vc = caps?.videoCapabilities ?: return@any false
            sizeSupported(vc, spec.size.width, spec.size.height)
        }
    }.getOrDefault(false)

    /**
     * 计算让 [source] 铺满 [canvas] 所需的旋转角度（0 或 90）。
     *
     * 判断依据只看**方向是否一致**：源的宽高比与画布的宽高比
     * 一个横一个竖时，必须转 90° 才能铺满，否则等比缩小后必然留大黑边。
     *
     * 这个判断对三种方向模式都成立：
     * - AUTO：画布跟随开始时的屏幕，源变化后靠轮询重新计算；
     * - PORTRAIT：画布固定竖的，若开始就是横屏则源是横的 → 转 90°；
     * - LANDSCAPE：画布固定横的，若开始是竖屏则源是竖的 → 转 90°。
     *
     * 之前只在「创建时」把 0 写死，等于所有情况都不旋转，
     * 于是横屏应用被缩成一条——这就是「竖着录」的成因。
     */
    private fun rotationToFit(source: Dimensions, canvas: Dimensions): Int {
        val sourceLandscape = source.width > source.height
        val canvasLandscape = canvas.width > canvas.height
        return if (sourceLandscape == canvasLandscape) 0 else 90
    }

    /**
     * 创建 VirtualDisplay。
     *
     * 关键改动：不再把编码器的 Surface 直接交给 VirtualDisplay，而是经过
     * [GlScreenCompositor] 中转。原因是 VirtualDisplay 的尺寸固定，
     * 屏幕旋转后系统会把内容缩小塞进原尺寸，出现「画面被压小」。
     * 经 GL 中转后，VirtualDisplay 始终按当前真实屏幕尺寸创建，
     * 由合成器把内容按旋转角度画满固定尺寸的编码器 Surface。
     */
    private fun createVirtualDisplay() {
        val encoderSurface = videoSurface ?: error("编码器输入表面未就绪")
        val source = currentDisplaySize()
        AppLog.d(
            TAG,
            "创建 VirtualDisplay: 源 ${source.width}x${source.height} " +
                "画布 ${canvas.width}x${canvas.height} " +
                "rotation=${currentRotationDegrees()} autoRotate=${spec.autoRotate}",
        )

        val compositor = GlScreenCompositor(
            outputSurface = encoderSurface,
            outputWidth = canvas.width,
            outputHeight = canvas.height,
        )
        if (!compositor.prepare()) {
            // GL 初始化失败时退回直连模式：画面仍可录制，只是旋转支持退化。
            AppLog.e(TAG, "GL 合成器初始化失败，退回直连模式")
            listener.onError("图形合成器初始化失败，已退回直连录制（不支持录制中旋转）", null)
            virtualDisplay = projection.createVirtualDisplay(
                "planetsc-recorder",
                canvas.width,
                canvas.height,
                spec.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                encoderSurface,
                null,
                mainHandler(),
            )
            listener.onStarted()
            return
        }

        // 计算「源画面需要转多少度才能铺满画布」。
        //
        // 这是修复「横屏应用竖着录」的核心：当源尺寸与画布方向不一致时
        // （例如源 1608x720 但画布 720x1608），必须把内容旋转 90° 才能铺满，
        // 否则 GL 只会等比缩小塞进去，上下留下大片黑边。
        //
        // 之前这里硬编码传 0，旋转完全没生效——日志里能看到
        // 「rotation=90」却「updateSourceSize rot=0」，两者矛盾。
        val initialRotation = rotationToFit(source, canvas)
        AppLog.d(
            TAG,
            "初始旋转 $initialRotation°（源 ${source.width}x${source.height} " +
                "画布 ${canvas.width}x${canvas.height}）",
        )

        compositor.setInitialBufferSize(source.width, source.height)
        compositor.updateSourceSize(source.width, source.height, initialRotation)
        compositor.start()
        glCompositor = compositor

        virtualDisplay = projection.createVirtualDisplay(
            "planetsc-recorder",
            source.width,
            source.height,
            spec.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            compositor.inputSurface,
            null,
            mainHandler(),
        )
        // 只有 AUTO 模式才监听旋转。轮询只比对「横/竖」状态，不需要记录起始角度。
        if (spec.autoRotate) {
            lastSize = source
            registerRotationListener()
            AppLog.d(TAG, "自动旋转已启用 起始=${source.width}x${source.height}")
            listener.onRotationDebug(
                "自动旋转已启用；起始 ${source.width}x${source.height} " +
                    "画布 ${canvas.width}x${canvas.height}",
            )
        } else {
            AppLog.w(TAG, "未启用自动旋转，orientation 不是 AUTO")
            listener.onRotationDebug("未启用自动旋转（方向为固定值）")
        }
        listener.onStarted()
    }

    /**
     * 当前默认屏幕的像素尺寸。
     *
     * `getRealSize()` 会按**当前旋转**返回尺寸，旋转后自动变成 1608x720，
     * 因此这里绝不能再手工交换宽高——之前多交换了一次，导致旋转后
     * 日志里尺寸仍是 720x1608，等于没变。
     */
    private fun currentDisplaySize(): Dimensions {
        val dm = context.getSystemService(android.content.Context.DISPLAY_SERVICE)
            as DisplayManager
        val display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            ?: return spec.size

        val point = android.graphics.Point()
        @Suppress("DEPRECATION")
        display.getRealSize(point)
        if (point.x <= 0 || point.y <= 0) return spec.size
        return Dimensions(point.x, point.y)
    }

    private fun currentRotationDegrees(): Int {
        val dm = context.getSystemService(android.content.Context.DISPLAY_SERVICE)
            as DisplayManager
        val display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: return 0
        return when (display.rotation) {
            android.view.Surface.ROTATION_90 -> 90
            android.view.Surface.ROTATION_180 -> 180
            android.view.Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    /**
     * 监听屏幕旋转（仅 AUTO 模式）。
     *
     * 用**主动轮询**而不是 [DisplayManager.DisplayListener]：
     * `onDisplayChanged` 在部分 ROM 上不为默认显示器的旋转触发。
     *
     * 检测条件同时看两样东西——`display.rotation` 和**实际像素尺寸**：
     * 某些 ROM（尤其在 VirtualDisplay 存在时）rotation 字段不更新，
     * 但 `getRealSize` 配合 rotation 算出来的宽高会变。
     * 只看 rotation 会漏掉这种情况，表现就是"转屏后什么都没发生"。
     */
    private fun registerRotationListener() {
        val poller = object : Runnable {
            override fun run() {
                if (synchronized(lock) { !running }) return
                val size = currentDisplaySize()
                // 只看「内容方向（横↔竖）」是否真的变了。
                //
                // 不能依赖 rotation 值或尺寸的任意变化：日志显示 getRealSize 与
                // display.rotation 的更新并不同步（有时尺寸先变、有时 rotation 先变），
                // 同一个方向变化会触发两次重建，每次都造成帧流中断与画面卡顿。
                // 方向是二元状态，比对它才不会重复触发。
                val nowLandscape = size.width > size.height
                val wasLandscape = lastSize.width > lastSize.height

                lastSize = size
                if (size.width > 0 && nowLandscape != wasLandscape) {
                    val delta = rotationToFit(size, canvas)
                    AppLog.d(
                        TAG,
                        "方向变化 ${if (wasLandscape) "横" else "竖"}→" +
                            "${if (nowLandscape) "横" else "竖"} " +
                            "size=${size.width}x${size.height} delta=$delta",
                    )
                    rebuildForRotation(delta)
                }
                mainHandler().postDelayed(this, ROTATION_POLL_MS)
            }
        }
        rotationPoller = poller
        mainHandler().postDelayed(poller, ROTATION_POLL_MS)
        AppLog.d(TAG, "旋转轮询已启动，间隔 ${ROTATION_POLL_MS}ms")
    }

    /**
     * 按相对旋转量切换 VirtualDisplay 的输出 Surface。
     *
     * 走 `VirtualDisplay.setSurface()` 而不是 `resize()`：
     * resize 只改尺寸，SurfaceTexture 的缓冲尺寸是首次绑定时确定的，
     * 之后再改会让 `getTransformMatrix()` 的裁剪补偿与 buffer 实际尺寸不同步，
     * 表现就是「旋转方向对了，但多转几次画面偏移」。
     *
     * 换一块全新的 Surface（尺寸精确匹配新方向）可以彻底避免这个状态污染：
     * 生产者按新尺寸分配 buffer，transform 矩阵恒为单位矩阵。
     *
     * 注意 setSurface 是允许的——Android 14+ 限制的是重复调用
     * `createVirtualDisplay`，更换输出目标不受此项限制。
     */
    private fun rebuildForRotation(deltaDegrees: Int) {
        val compositor = glCompositor ?: return
        if (synchronized(lock) { !running }) return
        val display = virtualDisplay ?: return
        val source = currentDisplaySize()

        val newSurface = compositor.rebuildInputSurface(
            source.width,
            source.height,
            deltaDegrees,
        )
        if (newSurface == null) {
            AppLog.e(TAG, "换 Surface 失败，跳过本次旋转")
            return
        }

        runCatching {
            // 顺序很重要：先把 VirtualDisplay 指向新 Surface，再释放旧资源。
            // 反过来的话 VirtualDisplay 会短暂渲染到已释放的 Surface 上，
            // 产生黑帧和 updateTexImage 异常（日志里确实出现过）。
            display.surface = newSurface
            compositor.releasePendingSurface()
            display.resize(source.width, source.height, spec.densityDpi)
            // 暂停期间换 Surface 的话，建好之后仍要保持"不送帧"的状态，
            // 否则会在暂停中突然多出一段画面。
            if (synchronized(lock) { paused }) {
                display.surface = null
            }
            val info = "已旋转 $deltaDegrees° 源 ${source.width}x${source.height} " +
                "画布 ${canvas.width}x${canvas.height}"
            AppLog.d(TAG, info)
            listener.onRotationDebug(info)
        }.onFailure {
            AppLog.e(TAG, "切换输出 Surface 失败", it)
            listener.onRotationDebug("旋转失败：${it.message}")
        }
    }

    private fun videoLoop() {
        val codec = videoCodec ?: return
        val info = MediaCodec.BufferInfo()
        var track = -1
        var formatAdded = false
        try {
            while (true) {
                val finished = synchronized(lock) { !running }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!formatAdded) {
                            track = sink.addTrack(codec.outputFormat)
                            formatAdded = true
                        }
                    }

                    index >= 0 -> {
                        val buffer = codec.getOutputBuffer(index)
                        val isConfig =
                            info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buffer != null && info.size > 0 && !isConfig && formatAdded) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            sink.write(track, buffer, info)
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
                if (finished && index < 0) break
            }
            if (!formatAdded) {
                AppLog.e(TAG, "视频轨未建立（编码器未输出 format），无法生成文件")
                sink.abandonTrack()
            }
        } catch (t: Throwable) {
            AppLog.e(
                TAG,
                "视频编码中断（${mimeLabel(mime)} $encoderName " +
                    "${canvas.width}x${canvas.height} " +
                    "@${encoderFps}帧 ${encoderBitRate / 1_000_000}Mbps）：" +
                    "${t.javaClass.simpleName}: ${t.message}",
                t,
            )
            if (!formatAdded) sink.abandonTrack()
            val hint = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) {
                "，可将编码格式改为 H.264 重试"
            } else {
                ""
            }
            fail("视频编码中断：${t.message}$hint", t)
        }
    }

    // ---------------------------------------------------------------- 音频

    private fun audioLoop() {
        val codec = audioCodec ?: return
        val sources = audioSources
        if (sources.isEmpty()) {
            sink.abandonTrack()
            return
        }
        // 取所有音源里最高的声道数作为编码声道数；声道数不同的音源在
        // mixInto 里对齐（单声道会被上混成双声道），不会错位成噪声。
        val channels = sources.maxOf { it.channels }
        // 有的机型系统内录是"双声道但只有一边有声"，这里统计并补齐。
        val repairer = ChannelRepairer(SAMPLE_RATE)
        var deadReported = false
        val block = AudioCaptureSource.BLOCK_FRAMES
        val blockSamples = block * channels
        val mix = ShortArray(blockSamples)
        val scratch = ShortArray(blockSamples)
        val info = MediaCodec.BufferInfo()
        var track = -1
        var formatAdded = false
        var totalFrames = 0L
        var lastPts = 0L
        val bytes = java.nio.ByteBuffer.allocateDirect(blockSamples * 2)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)

        try {
            sources.forEach { it.start() }
            while (true) {
                if (synchronized(lock) { !running }) break
                if (synchronized(lock) { paused }) {
                    Thread.sleep(20)
                    continue
                }

                // 每路都读满同一块帧数，再逐样本相加；这样声道不会错位。
                mix.fill(0)
                var framesMixed = 0
                var anyData = false
                for (source in sources) {
                    val read = source.readBlock(scratch, block)
                    if (read <= 0) continue
                    anyData = true
                    val frames = mixInto(mix, scratch, read, source.channels, channels)
                    framesMixed = maxOf(framesMixed, frames)
                }
                if (!anyData || framesMixed <= 0) continue

                // 声道修复：若判定某个声道全程无声，把有声的一路复制过去。
                repairer.process(mix, framesMixed, channels)
                if (!deadReported) {
                    val label = repairer.deadChannelLabel()
                    if (label != null) {
                        deadReported = true
                        AppLog.w(TAG, "音频源$label，已复制到另一声道补齐")
                    }
                }

                val sampleCount = framesMixed * channels
                var offset = 0
                while (offset < sampleCount) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex < 0) break
                    val input = codec.getInputBuffer(inIndex) ?: break
                    input.clear()
                    val chunk = minOf(sampleCount - offset, input.remaining() / 2)
                    if (chunk <= 0) break
                    bytes.clear()
                    for (k in 0 until chunk) bytes.putShort(mix[offset + k])
                    bytes.flip()
                    input.put(bytes)
                    offset += chunk

                    val stamp = maxOf(totalFrames * 1_000_000L / SAMPLE_RATE, lastPts + 1)
                    totalFrames += (chunk / channels).toLong()
                    lastPts = stamp
                    codec.queueInputBuffer(inIndex, 0, chunk * 2, stamp, 0)
                }

                // 收编码完的包
                while (true) {
                    val outIndex = codec.dequeueOutputBuffer(info, 0)
                    when {
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!formatAdded) {
                                val out = codec.outputFormat
                                // 记录编码器实际输出的声道数：单看输入配置判断不了
                                // "成品只有一边声道"是输入的问题还是编码器的问题。
                                val outCh = runCatching {
                                    out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                }.getOrNull()
                                val outRate = runCatching {
                                    out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                }.getOrNull()
                                AppLog.d(
                                    TAG,
                                    "AAC 输出格式：channels=$outCh sampleRate=$outRate " +
                                        "mime=${out.getString(MediaFormat.KEY_MIME)}",
                                )
                                track = sink.addTrack(out)
                                formatAdded = true
                            }
                        }

                        outIndex >= 0 -> {
                            val buffer = codec.getOutputBuffer(outIndex)
                            val isConfig =
                                info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                            if (buffer != null && info.size > 0 && !isConfig && formatAdded) {
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                sink.write(track, buffer, info)
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                        }

                        else -> break
                    }
                }
            }
            // 收尾：把缓冲里的音频写完
            drainAudio(codec, info, lastPts)
        } catch (t: Throwable) {
            // 若这条轨道还没建起来就崩了，必须放弃它，否则 muxer 会一直等不到而永不启动。
            if (!formatAdded) sink.abandonTrack()
            // 记录完整堆栈：t.message 经常是 null（如 IllegalStateException 的某些构造），
            // 只记 message 会得到"音频编码中断：null"这种无用信息。
            AppLog.e(TAG, "音频编码中断：${t.javaClass.simpleName}: ${t.message}", t)
            // 关键：音频失败**不能终止整个录制**。
            // 之前走 fail() 会调用 stop()，结果画面也被中断，用户整段录制作废。
            // 这里只标记该轨道失败，让视频继续录到用户主动停止。
            listener.onError("音频中断，视频继续录制（${t.javaClass.simpleName}）", t)
        } finally {
            // 关键：如果本线程从头到尾没成功添加过轨道，必须放弃这一轨，
            // 否则 muxer 的 pending 计数永远到不了 0 → never start() →
            // 视频样本全部在 write() 的超时等待里被丢弃 → 产出 0 字节文件。
            //
            // 之前只在异常分支里调用 abandonTrack()，正常退出（running=false）
            // 时漏掉了，于是"音频线程已正常退出"之后拿到的是空文件。
            if (!formatAdded) {
                AppLog.w(TAG, "音频轨未建立，放弃该轨道（muxer 将只写视频）")
                sink.abandonTrack()
            }
            AppLog.d(TAG, "音频收尾：${repairer.summary()}")
            sources.forEach { it.release() }
            audioSources.clear()
        }
    }

    private fun drainAudio(codec: MediaCodec, info: MediaCodec.BufferInfo, endPts: Long) {
        try {
            val inIndex = codec.dequeueInputBuffer(50_000)
            if (inIndex >= 0) {
                codec.queueInputBuffer(
                    inIndex,
                    0,
                    0,
                    endPts,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                )
            }
            var track = -1
            var formatAdded = false
            val deadline = SystemClock.elapsedRealtime() + 1500
            while (SystemClock.elapsedRealtime() < deadline) {
                val outIndex = codec.dequeueOutputBuffer(info, 20_000)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!formatAdded) {
                            track = sink.addTrack(codec.outputFormat)
                            formatAdded = true
                        }
                    }

                    outIndex >= 0 -> {
                        val buffer = codec.getOutputBuffer(outIndex)
                        val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buffer != null && info.size > 0 && !isConfig && formatAdded) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            sink.write(track, buffer, info)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun prepareAudio() {
        if (!spec.hasAudio) return
        val records = buildAudioRecords()
        if (records.isEmpty()) {
            audioFailed = true
            listener.onError("没有可用的音频输入（检查录音权限或系统内录支持）", null)
            sink.abandonTrack()
            return
        }
        audioSources += records
        // 编码器声道数必须和音源实际声道数一致：之前用静态的 CHANNELS（靠
        // getMinBufferSize 猜），猜成 1 时整条音轨就成了单声道。
        val channels = records.maxOf { it.channels }
        AppLog.d(
            TAG,
            "音频编码器：AAC ${SAMPLE_RATE}Hz ${channels}声道 " +
                "${spec.audioBitRate / 1000}kbps（${records.joinToString("+") { it.label }}）",
        )
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, channels)
            .apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, spec.audioBitRate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                // 顺手把声道掩码也写上：个别编码器只认 mask 不认 count。
                setInteger(
                    MediaFormat.KEY_CHANNEL_MASK,
                    if (channels == 2) {
                        android.media.AudioFormat.CHANNEL_IN_STEREO
                    } else {
                        android.media.AudioFormat.CHANNEL_IN_MONO
                    },
                )
            }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        audioCodec = codec
    }

    private fun buildAudioRecords(): MutableList<PcmSource> {
        val out = mutableListOf<PcmSource>()
        if (spec.usesInternal) {
            openInternalAudio()?.let { out += it }
        }
        if (spec.usesMic) {
            runCatching {
                out += AudioCaptureSource.microphone()
            }.onFailure { listener.onError("麦克风不可用：${it.message}", it) }
        }
        // 把最终选中的音频路径回报给界面，便于确认是否真的走了 root / 特权内录。
        listener.onAudioRoute(out.map { it.label })
        return out
    }

    /**
     * 内录的三级回退，能力从强到弱：
     *
     * 1. 应用已被 Magisk 模块授予 CAPTURE_AUDIO_OUTPUT —— 本进程直开 REMOTE_SUBMIX，
     *    抓整条输出混音，绕开应用自声明的捕获策略，且每次录制无额外弹窗。
     * 2. 有 root —— 拉起 root 助手进程采 REMOTE_SUBMIX，效果同上，无需刷模块，
     *    但每次会走一次 su 授权。
     * 3. 都没有 —— 退回 MediaProjection 的 AudioPlaybackCapture，
     *    受应用策略限制（设成 ALLOW_CAPTURE_BY_NONE 的应用会静音）。
     */
    private fun openInternalAudio(): PcmSource? {
        if (RootShell.hasPrivilegedAudioCapture(context)) {
            runCatching { AudioCaptureSource.remoteSubmix() }
                .onSuccess { return it }
                .onFailure { listener.onError("特权内录不可用，尝试 root：${it.message}", it) }
        }
        runCatching { RootPcmSource.open(context) }
            .onSuccess { if (it != null) return it }
            .onFailure { listener.onError("root 内录失败，回退到应用内录：${it.message}", it) }
        return runCatching { AudioCaptureSource.playbackCapture(projection, spec.targetUids) }
            .onFailure { listener.onError("应用内录也不可用：${it.message}", it) }
            .getOrNull()
    }

    // ------------------------------------------------------------- 收尾清理

    private fun releaseAll() {
        // 先停轮询，避免停止过程中仍有回调去重建 VirtualDisplay。
        rotationPoller?.let { mainHandler().removeCallbacks(it) }
        rotationPoller = null

        runCatching { glCompositor?.stop() }
        glCompositor = null

        try {
            videoCodec?.stop()
        } catch (_: Throwable) {
        }
        try {
            videoCodec?.release()
        } catch (_: Throwable) {
        }
        videoCodec = null
        try {
            videoSurface?.release()
        } catch (_: Throwable) {
        }
        videoSurface = null
        try {
            audioCodec?.stop()
        } catch (_: Throwable) {
        }
        try {
            audioCodec?.release()
        } catch (_: Throwable) {
        }
        audioCodec = null
    }

    private fun fail(message: String, cause: Throwable?) {
        listener.onFatal(message, cause)
        try {
            stop()
        } catch (_: Throwable) {
        }
    }

    private fun mainHandler(): Handler {
        val thread = handlerThread ?: HandlerThread("aurora-projection").also {
            it.start()
            handlerThread = it
        }
        return Handler(thread.looper)
    }

    companion object {
        const val SAMPLE_RATE = 48_000

        /** 旋转轮询间隔。400ms 足够跟上用户转屏，开销可忽略。 */
        private const val ROTATION_POLL_MS = 400L

        /** 日志标签。 */
        private const val TAG = "Recorder"

        /** 停止时等待音频线程退出的上限，需覆盖其内部 10s 的 dequeue 超时。 */
        private const val AUDIO_STOP_TIMEOUT_MS = 12_000L
    }

    /**
     * muxer 的封装：轨道是编码器输出格式变化时才动态添加的，
     * 必须等所有轨道都到齐才能 start()，期间写样本要阻塞等待。
     */
    private class MuxerSink(outputFile: File, expectedTracks: Int) {

        private val muxer = MediaMuxer(
            outputFile.absolutePath,
            MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
        )

        // 用 ReentrantLock + Condition 而不是 synchronized/wait/notify：
        // 后者在 Kotlin 里要拿 java.lang.Object 当锁，编译器会警告，而 Any 又不带 wait/notify。
        private val lock = ReentrantLock()
        private val ready = lock.newCondition()
        private var pending = expectedTracks
        private var started = false
        private var failed = false
        private var closed = false
        private var trackCount = 0

        /** 成功写入的样本数与丢弃数，收尾时打日志用于定位空文件问题。 */
        private var writtenSamples = 0L
        private var droppedSamples = 0L

        /**
         * 每条轨道实际写入的字节数与时间跨度。
         * 收尾时用它们算出**实际平均码率**：滑块拖到 60 Mbps 但编码器在 VBR 下
         * 只产出几 Mbps 时，只有这个数字能看出来。
         */
        private val trackBytes = LongArray(4)
        private val trackSpanUs = LongArray(4)

        /**
         * 视频轨的轨道号。
         *
         * 不能假设「视频永远是轨 0」：轨道号按 format 到达顺序分配，
         * 音频比视频先出 format 时音频才是 0（日志里真实出现过），
         * 于是实测码率会拿音频的 0.2 Mbps 去和 60 Mbps 的目标比，报出一句假警告。
         */
        private var videoTrackIndex = 0

        /**
         * 每条轨道的首帧 PTS，用于把绝对时间戳归一化到 0 起点。
         * 轨道号在 addTrack 时分配，最多 2 条（视频 + 音频），初始化成 -1 表示未设置。
         */
        private val basePts = longArrayOf(-1L, -1L, -1L, -1L)

        fun addTrack(format: MediaFormat): Int {
            lock.lock()
            try {
                if (failed || closed) return -1
                val index = try {
                    muxer.addTrack(format)
                } catch (_: Throwable) {
                    failed = true
                    ready.signalAll()
                    return -1
                }
                trackCount++
                // 记住哪一条是视频轨（实测码率要用它，不能默认 0）。
                val mimeText = format.getString("mime").orEmpty()
                if (mimeText.startsWith("video/")) videoTrackIndex = index
                // 关键：每真正加入一条轨道，就少等一条。
                // 漏掉这一步会让 pending 永远到不了 0，muxer 永不 start，
                // 最终产出 0 字节的 mp4（曾经的真实 bug）。
                if (pending > 0) pending--
                AppLog.d(TAG, "加入轨道 idx=$index mime=${format.getString("mime")}")
                maybeStart()
                return index
            } finally {
                lock.unlock()
            }
        }

        /** 某一路音源彻底用不了时调用，否则 muxer 会永远等不到那条轨道。 */
        fun abandonTrack() {
            lock.lock()
            try {
                if (pending > 0) {
                    pending--
                    maybeStart()
                }
            } finally {
                lock.unlock()
            }
        }

        /** 调用时必须已持有锁。 */
        private fun maybeStart() {
            if (pending == 0 && !started && !failed && !closed && trackCount > 0) {
                try {
                    muxer.start()
                    started = true
                    AppLog.d(TAG, "muxer 已启动，共 $trackCount 条轨道")
                } catch (t: Throwable) {
                    failed = true
                    AppLog.e(TAG, "muxer.start() 失败", t)
                }
            } else {
                AppLog.d(
                    TAG,
                    "muxer 未启动：pending=$pending started=$started " +
                        "failed=$failed closed=$closed tracks=$trackCount",
                )
            }
            // 无论成功还是失败都要唤醒等待中的写线程，否则它们会白等到超时。
            ready.signalAll()
        }

        fun write(track: Int, buffer: java.nio.ByteBuffer, info: MediaCodec.BufferInfo) {
            if (track < 0 || info.size <= 0) return
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return

            lock.lock()
            try {
                if (closed || failed) return
                // 等所有轨道到齐；唤醒是信号式的，因此用循环重检条件。
                var waitedMs = 0L
                while (!started && !failed && !closed && waitedMs < WAIT_TIMEOUT_MS) {
                    try {
                        ready.await(200, java.util.concurrent.TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return
                    }
                    waitedMs += 200
                }
                if (!started || failed || closed) {
                    droppedSamples++
                    return
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
                val copy = java.nio.ByteBuffer.allocateDirect(info.size)
                val slice = buffer.duplicate()
                slice.position(info.offset)
                slice.limit(info.offset + info.size)
                copy.put(slice)
                copy.position(0)
                copy.limit(info.size)

                // 时间戳归一化。
                // VirtualDisplay 投进编码器的帧时间戳来自 SurfaceFlinger 的系统单调时钟，
                // 是「开机以来」的绝对时间（可达数小时乃至数天），不是从录制开始算。
                // 若直接写进 muxer，播放器会把开机时长当成视频时长（曾出现录 3 秒
                // 却显示 28:15:51 的 bug）。因此每条轨道都以自己的首帧为 0 点。
                val base = if (track < basePts.size && basePts[track] < 0) {
                    basePts[track] = info.presentationTimeUs
                    info.presentationTimeUs
                } else if (track < basePts.size) {
                    basePts[track]
                } else {
                    info.presentationTimeUs
                }
                val normalized = (info.presentationTimeUs - base).coerceAtLeast(0L)

                val outInfo = MediaCodec.BufferInfo().also {
                    it.set(0, info.size, normalized, info.flags)
                }
                muxer.writeSampleData(track, copy, outInfo)
                writtenSamples++
                if (track in trackBytes.indices) {
                    trackBytes[track] += info.size
                    if (normalized > trackSpanUs[track]) trackSpanUs[track] = normalized
                }
            } catch (_: Throwable) {
                failed = true
            } finally {
                lock.unlock()
            }
        }

        fun finish() {
            lock.lock()
            try {
                // 先置位再关 muxer：并发的写线程看到 closed 就不会再去碰已释放的 muxer。
                closed = true
                val wasStarted = started
                started = false
                ready.signalAll()
                AppLog.d(
                    TAG,
                    "muxer 收尾：wasStarted=$wasStarted written=$writtenSamples " +
                        "tracks=$trackCount dropped=$droppedSamples",
                )
                // 每条轨道的实测码率：滑块调了却没变化时，这一行能直接分辨
                // 是"参数没传进去"还是"传进去了但编码器不照做"。
                for (i in 0 until minOf(trackCount, trackBytes.size)) {
                    val span = trackSpanUs[i]
                    if (trackBytes[i] <= 0L || span <= 0L) continue
                    // mbps = 字节×8 ÷ 秒 ÷ 1e6，秒 = spanUs/1e6，约掉 1e6 后即 bytes×8/spanUs
                    val mbps = trackBytes[i] * 8.0 / span
                    AppLog.d(
                        TAG,
                        "轨$i 实测：${trackBytes[i] / 1024}KB / " +
                            "${"%.1f".format(span / 1_000_000.0)}s = " +
                            "${"%.1f".format(mbps)} Mbps",
                    )
                }
                if (!wasStarted) {
                    AppLog.e(TAG, "muxer 从未 start()，产出文件必为 0 字节")
                }
                try {
                    if (wasStarted) muxer.stop()
                } catch (t: Throwable) {
                    AppLog.e(TAG, "muxer.stop() 失败", t)
                }
                try {
                    muxer.release()
                } catch (_: Throwable) {
                }
            } finally {
                lock.unlock()
            }
        }

        /** 视频轨的实测平均码率，单位 Mbps；没写完就是 0。 */
        val videoMbps: Double get() {
            val i = videoTrackIndex.coerceIn(0, trackBytes.size - 1)
            val bytes = trackBytes[i]
            val span = trackSpanUs[i]
            return if (bytes > 0L && span > 0L) bytes * 8.0 / span else 0.0
        }

        private companion object {
            /** 等轨道到齐的最长时间。超时后丢弃样本，避免录制卡死。 */
            const val WAIT_TIMEOUT_MS = 3000L
        }
    }
}
