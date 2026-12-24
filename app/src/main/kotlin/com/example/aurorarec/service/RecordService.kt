package com.lbc.liblcat.planetsc.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import com.lbc.liblcat.planetsc.app.MainActivity
import com.lbc.liblcat.planetsc.app.capture.AudioCaptureSource
import com.lbc.liblcat.planetsc.app.capture.AudioOnlyRecorder
import com.lbc.liblcat.planetsc.app.capture.CodecScreenRecorder
import com.lbc.liblcat.planetsc.app.capture.MediaMerger
import com.lbc.liblcat.planetsc.app.capture.RecorderSpec
import com.lbc.liblcat.planetsc.app.capture.RootAudioRecorder
import com.lbc.liblcat.planetsc.app.capture.RootAudioStartResult
import com.lbc.liblcat.planetsc.app.capture.RootVideoRecorder
import com.lbc.liblcat.planetsc.app.data.SettingsStore
import com.lbc.liblcat.planetsc.app.i18n.Lang
import com.lbc.liblcat.planetsc.app.media.VideoLibrary
import com.lbc.liblcat.planetsc.app.model.OrientationMode
import com.lbc.liblcat.planetsc.app.model.RecordingConfig
import com.lbc.liblcat.planetsc.app.model.VideoCodecChoice
import com.lbc.liblcat.planetsc.app.model.VideoPlanner
import com.lbc.liblcat.planetsc.app.root.RootShell
import com.lbc.liblcat.planetsc.app.util.AppLog
import java.io.File

/**
 * 前台录制服务。
 *
 * Android 14 起，必须先让带 mediaProjection 类型的前台服务进入前台，
 * 才能调用 [MediaProjectionManager.getMediaProjection]；顺序错了系统直接抛异常。
 */
class RecordService : Service(), CodecScreenRecorder.Listener {

    private var recorder: CodecScreenRecorder? = null
    private var projection: MediaProjection? = null
    private var outputFile: File? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var settings: SettingsStore

    private val mainHandler = Handler(Looper.getMainLooper())
    private var ticker: Runnable? = null

    /** 录制中的悬浮控制条状态由 [OverlayController] 统一管理，这里只保留计时任务。 */
    private var overlayTicker: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        // 通知文案与提示也会读当前语言；Service 可能在 Activity 不在时被系统重建。
        Lang.init(this)
        settings = SettingsStore(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_NOT_STICKY
        when (intent.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP -> stopRecording()
            ACTION_PAUSE -> setPaused(true)
            ACTION_RESUME -> setPaused(false)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------------ 启动

    @Suppress("DEPRECATION")
    private fun handleStart(intent: Intent) {
        if (recorder != null || rootVideo != null) return
        // 服务实例可能比 Activity 活得久，而 SettingsStore 的 StateFlow 是创建时的快照。
        // 每次开始录制都重新读一次 prefs，避免用上一次录制的旧参数（比如旧码率）。
        settings = SettingsStore(this)
        val config = settings.get()

        // 免弹窗路径：有 root 且用户开启该选项时，用 screenrecord 直接录，
        // 完全不碰 MediaProjection，因此没有授权弹窗。
        // 以 Intent 里的显式标记为准，这样即使配置被中途改动也能按启动时的意图执行。
        val wantSilent = intent.getBooleanExtra(EXTRA_SILENT, false) ||
            (config.silentCapture && RootShell.isAvailable())
        if (wantSilent && RootShell.isAvailable()) {
            startSilentRecording(config)
            return
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (data == null) {
            finishWith(Lang.s("没有拿到录屏授权数据"), error = true)
            return
        }

        startForegroundCompat(buildNotification(paused = false, elapsedBase = 0L), silent = false)
        RecordController.publish(RecordUiState(phase = RecordPhase.PREPARING))

        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mediaProjection = try {
            projectionManager.getMediaProjection(resultCode, data)
        } catch (t: Throwable) {
            finishWith(Lang.f("录屏授权已失效，请重新授权：%s", t.message), error = true)
            return
        }
        if (mediaProjection == null) {
            finishWith(Lang.s("录屏授权被系统拒绝"), error = true)
            return
        }
        projection = mediaProjection

        val spec = buildSpec(config)
        val file = File(cacheDir, "aurora_${System.currentTimeMillis()}.mp4")
        outputFile = file

        acquireWakeLock()
        val instance = CodecScreenRecorder(applicationContext, mediaProjection, spec, file, this)
        recorder = instance
        try {
            instance.start()
        } catch (t: Throwable) {
            finishWith(Lang.f("启动录制失败：%s", t.message), error = true)
        }
    }

    // -------------------------------------------------------- 免弹窗录制路径

    private var rootVideo: RootVideoRecorder? = null

    /** 需要 uid 0 的内录（REMOTE_SUBMIX），走 root 助手进程。 */
    private var rootAudio: RootAudioRecorder? = null

    /** 麦克风录音，在应用进程内完成，不需要 root。 */
    private var micAudio: AudioOnlyRecorder? = null

    private var rootVideoFile: File? = null
    private var rootAudioFile: File? = null

    /**
     * 用 root 的 screenrecord 录视频，同时用 AudioRecord 另录音频，
     * 停止后再由 [MediaMerger] 合成。整个过程没有 MediaProjection，因此无授权弹窗。
     */
    private fun startSilentRecording(config: RecordingConfig) {
        startForegroundCompat(buildNotification(paused = false, elapsedBase = 0L), silent = true)
        RecordController.publish(RecordUiState(phase = RecordPhase.PREPARING))

        val spec = buildSpec(config)
        val stamp = System.currentTimeMillis()
        val video = File(cacheDir, "aurora_v_$stamp.mp4")
        val audio = File(cacheDir, "aurora_a_$stamp.mp4")
        rootVideoFile = video
        rootAudioFile = audio
        outputFile = File(cacheDir, "aurora_$stamp.mp4")

        acquireWakeLock()

        val videoRecorder = RootVideoRecorder(
            context = applicationContext,
            width = spec.size.width,
            height = spec.size.height,
            bitRate = spec.bitRate,
            outputFile = video,
            listener = object : RootVideoRecorder.Listener {
                override fun onStarted() {
                    onSilentStarted()
                }

                override fun onError(message: String, cause: Throwable?) {
                    finishWith(message, error = true)
                }
            },
        )
        rootVideo = videoRecorder

        // 音源初始化可能弹 su 授权框、阻塞数秒，必须离开主线程，
        // 否则 onStartCommand 卡住会直接 ANR。
        Thread {
            try {
                prepareSilentAudio(spec, audio)
                videoRecorder.start()
            } catch (t: Throwable) {
                finishWith(Lang.f("启动免弹窗录制失败：%s", t.message), error = true)
            }
        }.start()
    }

    /**
     * 按需要选择音频方案。
     *
     * 关键区分（之前的设计错误）：
     * - **麦克风不需要 root**。有 RECORD_AUDIO 权限就能在应用进程内录，
     *   既不需要 MediaProjection 也不需要 uid 0。因此走轻量的 [AudioOnlyRecorder]。
     * - **系统内录才需要 uid 0**。免弹窗路径没有 MediaProjection，
     *   AudioPlaybackCapture 构造不出来，只剩 REMOTE_SUBMIX 一条路，
     *   而它要求 CAPTURE_AUDIO_OUTPUT（签名权限），只有 root 能拿到。
     *
     * 两者同时要时，以 root 助手一次做完（它内部混音），避免两套编码器。
     */
    private fun prepareSilentAudio(spec: RecorderSpec, audioFile: File) {
        when {
            spec.usesInternal -> {
                // 先查 HAL：r_submix 缺失时 REMOTE_SUBMIX 根本不存在，
                // 直接给出确定结论，不要再去拉 su 试一遍（那样只会得到空异常）。
                if (!RootShell.hasRemoteSubmixHal()) {
                    if (spec.usesMic && startMicOnly(
                            audioFile,
                            prefixKey = "本机无内录组件，仅麦克风：%s",
                        )
                    ) {
                        return
                    }
                    RecordController.update {
                        it.copy(
                            audioRoute = Lang.s("无音频：本机 ROM 缺少 r_submix 组件，无法内录"),
                            audioDetail = Lang.s(
                                "未找到 audio.r_submix.default.so，无法使用 REMOTE_SUBMIX。\n" +
                                    "请关闭免弹窗录制或改用麦克风。",
                            ),
                        )
                    }
                    return
                }
                when (
                    val result = RootAudioRecorder.start(
                        context = applicationContext,
                        internal = true,
                        mic = spec.usesMic,
                        outputFile = audioFile,
                    )
                ) {
                    is RootAudioStartResult.Ok -> {
                        rootAudio = result.recorder
                        RecordController.update {
                            it.copy(
                                audioRoute = if (spec.usesMic) {
                                    Lang.s("系统内录 + 麦克风 (root)")
                                } else {
                                    Lang.s("系统内录 (root)")
                                },
                            )
                        }
                    }

                    is RootAudioStartResult.Failed -> {
                        // 内录失败但选了麦克风时，退回只用麦克风，至少还有声音。
                        if (spec.usesMic && startMicOnly(
                                audioFile,
                                prefixKey = "内录失败，仅麦克风：%s",
                            )
                        ) {
                            return
                        }
                        RecordController.update {
                            it.copy(
                                audioRoute = Lang.f("无音频：%s", result.reason),
                                audioDetail = result.detail,
                            )
                        }
                    }
                }
            }

            spec.usesMic -> startMicOnly(audioFile, prefixKey = null)

            else -> RecordController.update { it.copy(audioRoute = Lang.s("静音")) }
        }
    }

    /** 在应用进程内录麦克风，不需要 root。返回是否成功启动。 */
    private fun startMicOnly(audioFile: File, prefixKey: String?): Boolean {
        val source = runCatching { AudioCaptureSource.microphone() }.getOrNull()
        if (source == null) {
            RecordController.update {
                it.copy(audioRoute = Lang.s("无音频：麦克风初始化失败"))
            }
            return false
        }
        return try {
            micAudio = AudioOnlyRecorder(
                sources = listOf(source),
                outputFile = audioFile,
                bitRate = settings.get().audioBitRate,
            ).also { it.start() }
            val micLabel = Lang.s("麦克风")
            RecordController.update {
                it.copy(
                    audioRoute = if (prefixKey == null) {
                        micLabel
                    } else {
                        Lang.f(prefixKey, micLabel)
                    },
                )
            }
            true
        } catch (t: Throwable) {
            RecordController.update {
                it.copy(
                    audioRoute = Lang.f(
                        "无音频：麦克风录制启动失败（%s）",
                        t.message,
                    ),
                )
            }
            false
        }
    }

    private fun onSilentStarted() {
        RecordController.update {
            it.copy(
                phase = RecordPhase.RECORDING,
                startedAt = System.currentTimeMillis(),
                accumulatedMs = 0L,
            )
        }
        showOverlay()
        startOverlayTicker()
    }

    // ---------------------------------------------------------- 悬浮控制条

    /**
     * 挂出悬浮控制条。
     *
     * 没有悬浮窗权限时静默跳过——用户仍可通过通知栏里的按钮控制，
     * 不值得为此打断录制流程去弹系统设置。
     */
    private fun showOverlay() {
        // 悬浮条是常驻的（进 App 就挂出待机态），录制开始时只切换模式。
        // 之前是「点录制才创建悬浮条」，用户切到别的应用就无法随手开始，
        // 与「想开就开、想关就关」的诉求相反。
        OverlayController.attach(this)
        if (!OverlayController.isShowing) {
            RecordController.update {
                it.copy(
                    message = Lang.s(
                        "未授予悬浮窗权限，无法显示悬浮控制条。可在「授权与增强」里开启。",
                    ),
                )
            }
            return
        }
        OverlayController.onRecordingStarted()
    }

    /**
     * 录制结束：悬浮条回到待机态而不是隐藏。
     *
     * 用户需要在别的应用里随时开始下一段录制，隐藏掉就得重新切回 App，
     * 违背常驻悬浮条的意义。只在 Service 销毁且确定不再需要时才 [OverlayController.detach]。
     */
    private fun hideOverlay() {
        OverlayController.onRecordingStopped()
    }

    /** 每秒刷新悬浮条上的计时。 */
    private fun startOverlayTicker() {
        stopOverlayTicker()
        val runnable = object : Runnable {
            override fun run() {
                val state = RecordController.state.value
                if (!OverlayController.isShowing) return
                if (state.phase != RecordPhase.RECORDING && state.phase != RecordPhase.PAUSED) {
                    return
                }
                OverlayController.setTimer(formatElapsed(state.elapsedMs()))
                mainHandler.postDelayed(this, 1000)
            }
        }
        overlayTicker = runnable
        mainHandler.postDelayed(runnable, 1000)
    }

    private fun stopOverlayTicker() {
        overlayTicker?.let { mainHandler.removeCallbacks(it) }
        overlayTicker = null
    }

    /** 毫秒 → mm:ss / h:mm:ss。与界面上的格式化逻辑保持一致。 */
    private fun formatElapsed(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", m, s)
        }
    }

    /** 停止免弹窗录制并把两段文件合并。 */
    private fun stopSilentRecording() {
        hideOverlay()
        stopOverlayTicker()
        val video = rootVideo
        val audio = rootAudio
        val mic = micAudio
        val videoFile = rootVideoFile
        val audioFile = rootAudioFile
        val target = outputFile
        val state = RecordController.state.value
        val duration = state.elapsedMs()

        rootVideo = null
        rootAudio = null
        micAudio = null
        rootVideoFile = null
        rootAudioFile = null

        RecordController.update {
            it.copy(
                phase = RecordPhase.STOPPING,
                savingStage = Lang.s("正在停止录制"),
                savingProgress = null,
            )
        }
        releaseWakeLock()

        Thread {
            try {
                video?.stop()
            } catch (_: Throwable) {
            }

            RecordController.update { it.copy(savingStage = Lang.s("正在收尾音频")) }

            // 两套音频互斥，同一时刻只有一套在跑。
            var audioOk = false
            try {
                if (mic != null) {
                    // 应用内录音：stop() 直接收尾并写 moov，无需搬运文件。
                    mic.stop()
                    audioOk = audioFile != null && audioFile.exists() &&
                        audioFile.length() > 0
                } else if (audio != null) {
                    // root 助手：它要把 muxer 收尾并把成品读回本地。
                    audioOk = audio.stop()
                }
            } catch (_: Throwable) {
            }

            RecordController.update {
                it.copy(
                    savingStage = Lang.s(
                        if (audioOk) "正在合并音视频" else "正在导出视频",
                    ),
                )
            }

            var ok = false
            if (videoFile != null && target != null) {
                // 音频不可用时只合并视频，不要因为缺音轨整段失败。
                ok = MediaMerger.merge(
                    videoFile,
                    if (audioOk) audioFile else null,
                    target,
                )
            }
            videoFile?.delete()
            audioFile?.delete()

            RecordController.update { it.copy(savingStage = Lang.s("正在写入相册")) }

            if (ok && target != null && target.length() > 0) {
                saveAndPublish(target, duration)
            } else {
                RecordController.publish(
                    RecordUiState(
                        phase = RecordPhase.IDLE,
                        message = Lang.s("免弹窗录制失败，请查看日志。"),
                        isError = true,
                    ),
                )
            }
            mainHandler.post { stopSelfSafely() }
        }.start()
    }

    /**
     * 把用户设置和真实屏幕参数换算成编码参数。
     *
     * 尺寸来源必须与 [CodecScreenRecorder.currentDisplaySize] 保持一致，
     * 统一用 `Display.getRealSize()`。
     *
     * 之前这里用 `WindowManager.currentWindowMetrics.bounds`，而录制侧用
     * `Display.getRealSize`。横屏开始时两者可能给出**不同方向**的尺寸
     * （窗口 metrics 受应用窗口状态影响），于是画布被算成竖的、而源是横的，
     * 横画面被塞进竖画布留出大片黑边，看起来就是"横屏开始时竖着录"。
     */
    private fun buildSpec(config: RecordingConfig): RecorderSpec {
        val density = resources.displayMetrics.densityDpi
        val displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display = displayManager.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val refresh = display?.refreshRate ?: 60f

        val point = android.graphics.Point()
        @Suppress("DEPRECATION")
        display?.getRealSize(point)
        val screenW = if (point.x > 0) point.x else 1080
        val screenH = if (point.y > 0) point.y else 1920

        val size = VideoPlanner.planSize(screenW, screenH, config)
        val fps = VideoPlanner.planFrameRate(refresh, config)
        val bitRate = VideoPlanner.planBitRate(size, fps, config)

        AppLog.d(
            TAG,
            "buildSpec: 屏幕 ${screenW}x$screenH 方向=${config.orientation} " +
                "→ 画布 $size @${fps}帧 ${bitRate / 1_000_000}Mbps" +
                "（设置 帧率=${trimDecimal(config.customFps)} " +
                "码率=${trimDecimal(config.bitRateMbps)}Mbps）",
        )

        return RecorderSpec(
            size = size,
            frameRate = fps,
            bitRate = bitRate,
            codec = config.codec,
            audio = config.audio,
            audioBitRate = config.audioBitRate,
            densityDpi = density,
            targetUids = config.targetUids,
            // 只有 AUTO 才启用录制中跟随旋转。
            autoRotate = config.orientation == OrientationMode.AUTO,
        )
    }

    // ------------------------------------------------------- 状态回调与收尾

    override fun onStarted() {
        RecordController.publish(
            RecordUiState(
                phase = RecordPhase.RECORDING,
                startedAt = System.currentTimeMillis(),
                accumulatedMs = 0L,
            ),
        )
        val startedAt = RecordController.state.value.startedAt
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(paused = false, elapsedBase = startedAt))
        showOverlay()
        startOverlayTicker()
    }

    override fun onInfo(message: String) {
        // 非错误提示（如参数被编码器能力调整）：用普通横幅，不要 red 报错样式。
        RecordController.update { it.copy(message = message, isError = false) }
    }

    override fun onFatal(message: String, cause: Throwable?) {
        // 整段录制失败（视频编码器中断、启动失败）。必须真正收尾回待机，
        // 只写一条错误消息会让界面永远卡在「录制中」。
        // 临时文件里只有音频轨（视频轨没建起来），直接丢掉，别当成品保存。
        val file = outputFile
        outputFile = null
        runCatching { file?.delete() }
        mainHandler.post {
            // 期间用户可能已经手动停止并保存了成品，那就不要覆盖那个状态。
            if (recorder != null) {
                finishWith(message, error = true)
            }
        }
    }

    override fun onAudioRoute(labels: List<String>) {
        val text = if (labels.isEmpty()) Lang.s("无音频") else labels.joinToString(" + ")
        RecordController.update { it.copy(audioRoute = text) }
    }

    override fun onRotationDebug(info: String) {
        RecordController.update { it.copy(rotationDebug = info) }
        // 不再用 Toast：Android 11+ 从后台 Service 弹 Toast 会被系统静默丢弃，
        // 之前的"完全没有显示"就是它导致的。改为写入应用内日志，由界面读取展示。
        AppLog.d("Rotation", info)
    }

    override fun onError(message: String, cause: Throwable?) {
        // 录制中途某一路音频失败时，画面继续；只有整体失败才终止。
        if (recorder == null) {
            finishWith(message, error = true)
        } else {
            RecordController.update { it.copy(message = message, isError = true) }
        }
    }

    private fun setPaused(paused: Boolean) {
        // 免弹窗路径无法真正暂停：screenrecord 没有暂停接口，
        // root 助手的音频也在独立进程里跑。只暂停音频会造成音画错位，
        // 所以这里明确拒绝，并把原因告诉用户，而不是给出一个假的「已暂停」。
        if (rootVideo != null) {
            RecordController.update {
                it.copy(
                    message = Lang.s("免弹窗录制不支持暂停，请先关闭该选项。"),
                    isError = false,
                )
            }
            return
        }
        val instance = recorder ?: return
        val state = RecordController.state.value
        if (paused && state.phase != RecordPhase.RECORDING) return
        if (!paused && state.phase != RecordPhase.PAUSED) return

        instance.setPaused(paused)
        val now = System.currentTimeMillis()
        val next = if (paused) {
            state.copy(
                phase = RecordPhase.PAUSED,
                accumulatedMs = state.accumulatedMs + (now - state.startedAt).coerceAtLeast(0),
            )
        } else {
            state.copy(phase = RecordPhase.RECORDING, startedAt = now)
        }
        RecordController.publish(next)
        // 悬浮条的外观要和状态一致，否则用户看到「暂停」图标但实际还在录。
        OverlayController.setPaused(paused)

        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(
            NOTIFICATION_ID,
            buildNotification(paused = paused, elapsedBase = next.startedAt),
        )
    }

    /**
     * 把已经录好的临时文件存进系统相册，并把结果写回界面状态。
     * MediaProjection 与免弹窗两条录制路径共用这段收尾逻辑。
     */
    private fun saveAndPublish(file: File, durationMs: Long) {
        try {
            val mime = if (settings.get().codec == VideoCodecChoice.HEVC) {
                "video/hevc"
            } else {
                "video/mp4"
            }
            val result = VideoLibrary.save(this, file, durationMs, mime)
            RecordController.publish(
                RecordUiState(
                    phase = RecordPhase.IDLE,
                    outputUri = result.uri.toString(),
                    outputName = result.displayName,
                    message = Lang.f("已保存到相册：%s", result.displayName),
                ),
            )
        } catch (t: Throwable) {
            RecordController.publish(
                RecordUiState(
                    phase = RecordPhase.IDLE,
                    outputName = file.name,
                    message = Lang.f("保存失败：%s", t.message),
                    isError = true,
                ),
            )
        }
    }

    private fun stopRecording() {
        // 免弹窗路径与 MediaProjection 路径的收尾完全不同，先分流。
        if (rootVideo != null) {
            stopSilentRecording()
            return
        }
        val instance = recorder ?: run {
            stopSelfSafely()
            return
        }
        val state = RecordController.state.value
        val duration = state.elapsedMs()
        RecordController.update { it.copy(phase = RecordPhase.STOPPING) }
        stopTicker()
        recorder = null

        val file = outputFile

        Thread {
            try {
                instance.stop()
            } catch (_: Throwable) {
            }
            releaseProjection()
            releaseWakeLock()

            if (file != null && file.exists() && file.length() > 0) {
                saveAndPublish(file, duration)
            } else {
                RecordController.publish(
                    RecordUiState(
                        phase = RecordPhase.IDLE,
                        message = Lang.s("没有生成有效的录像文件"),
                        isError = true,
                    ),
                )
            }
            mainHandler.post { stopSelfSafely() }
        }.start()
    }

    private fun finishWith(message: String, error: Boolean) {
        hideOverlay()
        stopOverlayTicker()
        releaseProjection()
        releaseWakeLock()
        stopTicker()
        recorder = null
        RecordController.publish(
            RecordUiState(phase = RecordPhase.IDLE, message = message, isError = error),
        )
        stopSelfSafely()
    }

    private fun stopSelfSafely() {
        hideOverlay()
        stopOverlayTicker()
        stopTicker()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        // 悬浮窗必须在 Service 销毁前移除，否则会泄漏一个悬挂在屏幕上的 View。
        hideOverlay()
        stopOverlayTicker()
        stopTicker()
        try {
            recorder?.stop()
        } catch (_: Throwable) {
        }
        recorder = null
        releaseProjection()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun releaseProjection() {
        try {
            projection?.stop()
        } catch (_: Throwable) {
        }
        projection = null
    }

    /** 60.0 → "60"，12.5 → "12.5"：日志里不出现多余的 .0。 */
    private fun trimDecimal(value: Float): String {
        if (value == value.toInt().toFloat()) return value.toInt().toString()
        return "%.2f".format(value).trimEnd('0').trimEnd('.')
    }

    // ------------------------------------------------------------ 计时与通知

    private fun stopTicker() {
        ticker?.let { mainHandler.removeCallbacks(it) }
        ticker = null
    }

    /**
     * 进入前台。
     *
     * 类型必须和实际能力匹配，否则 startForeground 直接抛 SecurityException：
     * - `mediaProjection` 要求先持有 MediaProjection 授权 token；
     * - `microphone` 要求已授予 RECORD_AUDIO。
     *
     * 免弹窗路径（root screenrecord）两者都不成立，因此按是否录音频
     * 选 `microphone` 或 `dataSync`，绝不能带 mediaProjection。
     */
    private fun startForegroundCompat(notification: Notification, silent: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification)
            return
        }
        val type = if (silent) {
            if (usesMicNow()) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        startForeground(NOTIFICATION_ID, notification, type)
    }

    /** 当前配置是否真的需要麦克风，且权限已授予。 */
    private fun usesMicNow(): Boolean {
        val config = settings.get()
        val needs = config.usesMic
        val granted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        return needs && granted
    }

    /**
     * 构建前台通知。
     *
     * 三个动作里「暂停/继续」和「停止」直接通过 [serviceIntent] 触发，
     * 「开始」只能跳到 Activity 走授权流程——因为 Android 14+ 的
     * MediaProjection 授权 token 是一次会话一次性的，不能缓存复用，
     * 服务侧无法自行发起录屏。这一点做不到就是做不到，不能假装可以。
     */
    private fun buildNotification(paused: Boolean, elapsedBase: Long): Notification {
        ensureChannel()
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle(Lang.s(if (paused) "录制已暂停" else "正在录屏"))
            .setContentText(Lang.s("点击返回应用"))
            .setOngoing(true)
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)

        if (elapsedBase > 0 && !paused) {
            builder.setWhen(elapsedBase).setShowWhen(true).setUsesChronometer(true)
        }

        builder.addAction(
            Notification.Action.Builder(
                null,
                Lang.s(if (paused) "继续" else "暂停"),
                serviceIntent(if (paused) ACTION_RESUME else ACTION_PAUSE, 1),
            ).build(),
        )
        builder.addAction(
            Notification.Action.Builder(
                null,
                Lang.s("停止"),
                serviceIntent(ACTION_STOP, 2),
            ).build(),
        )
        // 展开后可以直接看到状态与提示，收起时保留计时器。
        val big = Notification.BigTextStyle().bigText(
            if (paused) {
                Lang.s("已暂停，点「继续」恢复。")
            } else {
                Lang.s("正在录制屏幕。")
            },
        )
        builder.setStyle(big)
        return builder.build()
    }

    private fun serviceIntent(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this,
        code,
        Intent(this, RecordService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                Lang.s("录屏状态"),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = Lang.s("显示录制进行中的状态与停止按钮")
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock() {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Aurora:recording")
            .apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null
    }

    companion object {
        const val ACTION_START = "com.lbc.liblcat.planetsc.app.START"
        const val ACTION_STOP = "com.lbc.liblcat.planetsc.app.STOP"
        const val ACTION_PAUSE = "com.lbc.liblcat.planetsc.app.PAUSE"
        const val ACTION_RESUME = "com.lbc.liblcat.planetsc.app.RESUME"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        /** 标记本次启动走免弹窗（root screenrecord）路径，不需要 MediaProjection 授权数据。 */
        const val EXTRA_SILENT = "silent"

        private const val CHANNEL_ID = "aurora_recording"
        private const val NOTIFICATION_ID = 1001

        /** 日志标签。 */
        private const val TAG = "Service"

        fun startIntent(context: Context, resultCode: Int, data: Intent): Intent =
            Intent(context, RecordService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
    }
}
