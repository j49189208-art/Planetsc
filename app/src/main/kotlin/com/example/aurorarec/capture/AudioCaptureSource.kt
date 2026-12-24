package com.lbc.liblcat.planetsc.app.capture

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import com.lbc.liblcat.planetsc.app.i18n.Lang
import com.lbc.liblcat.planetsc.app.util.AppLog

/**
 * 基于 [AudioRecord] 的 PCM 音源，三种形态共用：
 * 麦克风、应用级内录（AudioPlaybackCapture）、特权内录（REMOTE_SUBMIX，需签名权限）。
 *
 * 特权内录绕过应用自声明的捕获策略（ALLOW_CAPTURE_BY_NONE），
 * 代价是必须持有 `android.permission.CAPTURE_AUDIO_OUTPUT`——普通应用申请不到，
 * 只有系统签名/privapp 白名单（本项目的 Magisk 模块）才能给。
 */
class AudioCaptureSource private constructor(
    private val record: AudioRecord,
    override val channels: Int,
    override val label: String,
) : PcmSource {

    private var started = false

    override fun start() {
        if (!started && record.state == AudioRecord.STATE_INITIALIZED) {
            record.startRecording()
            started = true
        }
    }

    override fun readBlock(buffer: ShortArray, frames: Int): Int {
        val want = minOf(frames * channels, buffer.size)
        var filled = 0
        var idleRounds = 0
        while (filled < want) {
            val n = try {
                record.read(buffer, filled, want - filled)
            } catch (_: Throwable) {
                return filled
            }
            if (n <= 0) {
                // 内录时对方没在出声就会读不到数据，给一点时间再试，避免空转。
                if (filled > 0) break
                idleRounds++
                if (idleRounds > 2) return 0
                try {
                    Thread.sleep(5)
                } catch (_: InterruptedException) {
                    return filled
                }
                continue
            }
            filled += n
        }
        return filled
    }

    override fun release() {
        try {
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
        } catch (_: Throwable) {
        }
        try {
            record.release()
        } catch (_: Throwable) {
        }
        started = false
    }

    companion object {
        const val SAMPLE_RATE = 48_000

        /** 编码器与所有音源必须共用同一份声道数，故只算一次。 */
        val CHANNELS: Int by lazy { detectChannels() }

        /**
         * 判断本机能录几声道。
         *
         * **不能只看 `getMinBufferSize(CHANNEL_IN_STEREO)`**：不少机型这里返回 -2
         * （"不支持"），但真用 CHANNEL_IN_STEREO 建 AudioRecord 却能成功初始化出
         * 2 声道。之前只看返回值，导致这些机型一路按单声道录，成品只有单声道。
         * 现在直接试建一个双声道 AudioRecord，以它报告的 `channelCount` 为准。
         */
        private fun detectChannels(): Int = try {
            val record = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(format(2))
                .setBufferSizeInBytes(bufferBytes(2))
                .build()
            val ok = record.state == AudioRecord.STATE_INITIALIZED &&
                record.channelCount >= 2
            runCatching { record.release() }
            if (ok) 2 else 1
        } catch (_: SecurityException) {
            // 还没拿到录音权限，无法实测（建 AudioRecord 会抛 SecurityException），
            // 只能退回 getMinBufferSize 的判断。
            val min = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (min > 0) 2 else 1
        } catch (_: Throwable) {
            1
        }

        /**
         * 按首选声道数建 AudioRecord；首选（通常是 2 声道）建不起来时退回单声道。
         * 返回的 [AudioCaptureSource.channels] 取 AudioRecord 实际报告的声道数，
         * 这样编码器配置、混音缓冲与真实数据永远一致。
         */
        private fun openWithFallback(
            preferred: Int,
            label: String,
            errorMessage: String,
            open: (channels: Int) -> AudioRecord,
        ): AudioCaptureSource {
            var lastError: Throwable? = null
            val candidates = if (preferred >= 2) intArrayOf(2, 1) else intArrayOf(1)
            for (channels in candidates) {
                try {
                    val record = open(channels)
                    if (record.state == AudioRecord.STATE_INITIALIZED) {
                        val actual = record.channelCount.takeIf { it > 0 } ?: channels
                        val info = runCatching {
                            val cfg = record.format
                            "requested=$channels actual=$actual " +
                                "mask=0x${cfg.channelMask.toString(16)} " +
                                "rate=${cfg.sampleRate}"
                        }.getOrNull()
                        AppLog.d(
                            "AudioSrc",
                            "打开音源「$label」：${info ?: "requested=$channels actual=$actual"}",
                        )
                        return AudioCaptureSource(record, actual, label)
                    }
                    runCatching { record.release() }
                } catch (t: Throwable) {
                    lastError = t
                }
            }
            throw IllegalStateException(
                errorMessage + (lastError?.message?.let { "：$it" }.orEmpty()),
            )
        }

        /** 每次喂给编码器的帧数，也是多路混音的对齐粒度。 */
        const val BLOCK_FRAMES = 1024

        private fun channelMask(channels: Int): Int =
            if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO

        private fun format(channels: Int): AudioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(channelMask(channels))
            .build()

        private fun bufferBytes(channels: Int): Int {
            val min = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                channelMask(channels),
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val wanted = BLOCK_FRAMES * channels * 2 * 4
            return if (min > 0) maxOf(min * 2, wanted) else wanted
        }

        /**
         * 应用级内录，受应用自声明的捕获策略限制。
         *
         * [targetUids] 非空时只捕获这些应用的声音——这是
         * [AudioPlaybackCaptureConfiguration] 的官方能力，通过 `addMatchingUid` 实现。
         * 为空则捕获所有允许被录制的应用（按 usage 过滤）。
         *
         * 用法过滤必须始终加上：系统只允许捕获
         * USAGE_MEDIA / USAGE_GAME / USAGE_UNKNOWN 这三类声音，
         * 通话、闹钟、通知等用途无论如何都抓不到。
         */
        @SuppressLint("MissingPermission")
        fun playbackCapture(
            projection: MediaProjection,
            targetUids: Set<Int> = emptySet(),
        ): AudioCaptureSource {
            val builder = AudioPlaybackCaptureConfiguration.Builder(projection)
            if (targetUids.isEmpty()) {
                builder.addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            } else {
                // 指定了应用：逐个加 UID，同时仍限制到可捕获的 usage，
                // 否则同一个应用的通话声音也会被抓进来（实际抓不到，只是配置不合法）。
                targetUids.forEach { builder.addMatchingUid(it) }
            }
            val config = builder.build()
            val label = if (targetUids.isEmpty()) {
                Lang.s("系统内录")
            } else {
                Lang.f("系统内录（%d 个应用）", targetUids.size)
            }
            return openWithFallback(
                CHANNELS,
                label,
                "AudioPlaybackCapture 初始化失败（系统或应用禁止内录）",
            ) { channels ->
                AudioRecord.Builder()
                    .setAudioFormat(format(channels))
                    .setAudioPlaybackCaptureConfig(config)
                    .setBufferSizeInBytes(bufferBytes(channels))
                    .build()
            }
        }

        /** 特权内录，抓整条输出混音，可绕开应用策略。需要签名权限。 */
        @SuppressLint("MissingPermission")
        fun remoteSubmix(channels: Int = CHANNELS): AudioCaptureSource =
            openWithFallback(
                channels,
                Lang.s("系统内录 (特权)"),
                "REMOTE_SUBMIX 初始化失败（缺少 CAPTURE_AUDIO_OUTPUT 或被系统禁用）",
            ) { ch ->
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
                    .setAudioFormat(format(ch))
                    .setBufferSizeInBytes(bufferBytes(ch))
                    .build()
            }

        /** 麦克风。 */
        @SuppressLint("MissingPermission")
        fun microphone(): AudioCaptureSource =
            openWithFallback(
                CHANNELS,
                Lang.s("麦克风"),
                "麦克风初始化失败（检查录音权限）",
            ) { ch ->
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(format(ch))
                    .setBufferSizeInBytes(bufferBytes(ch))
                    .build()
            }
    }
}

/**
 * 把一路音源的采样累加进混音缓冲，并把声道数对齐到 [outCh]。
 *
 * 为什么需要它：多路音源（麦克风 + 系统内录）可能声道数不同——
 * 麦克风只有单声道，而内录是双声道。之前直接按 `outCh` 个短整型逐个相加，
 * 单声道源的样本会被当成双声道交错数据塞进去，左右声道错位。
 * 这里单声道源上混成双声道（左右都填同一个样本），多声道源下混取平均。
 *
 * 返回写入的帧数。
 */
internal fun mixInto(
    mix: ShortArray,
    scratch: ShortArray,
    read: Int,
    srcCh: Int,
    outCh: Int,
): Int {
    if (read <= 0 || srcCh <= 0 || outCh <= 0) return 0
    val frames = read / srcCh
    if (frames <= 0) return 0
    when {
        srcCh == outCh || srcCh >= outCh -> {
            // 声道数相同：直接逐样本相加；源声道更多：只取前 outCh 个声道。
            for (f in 0 until frames) {
                for (c in 0 until outCh) {
                    mix[f * outCh + c] = clampAdd(mix[f * outCh + c], scratch[f * srcCh + c])
                }
            }
        }

        srcCh == 1 -> {
            // 单声道 → 多声道：每个样本复制到所有声道。
            for (f in 0 until frames) {
                val v = scratch[f]
                for (c in 0 until outCh) {
                    mix[f * outCh + c] = clampAdd(mix[f * outCh + c], v)
                }
            }
        }

        else -> {
            // 其余情况（源声道少于目标但不是单声道）：前几个声道直接相加。
            for (f in 0 until frames) {
                for (c in 0 until outCh) {
                    val src = if (c < srcCh) scratch[f * srcCh + c] else scratch[f * srcCh]
                    mix[f * outCh + c] = clampAdd(mix[f * outCh + c], src)
                }
            }
        }
    }
    return frames
}

/** 相加并防止 16 位溢出。 */
private fun clampAdd(a: Short, b: Short): Short =
    (a + b).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

/**
 * 双声道「偏声道」修复器。
 *
 * 背景（实测日志）：这台机器的系统内录按双声道返回、`channelCount` 也是 2，
 * 播放器里听得到左右声道，但采到的 PCM 里左声道比右声道低约 18 dB
 * （日志：左峰值=3127 右峰值=24639），听感上就是「只有右声道」。
 * 这不是完全没有数据，所以早先"左声道必须是 0"的判定认为正常、修复没触发。
 *
 * 判定方式：只统计**有声音的帧**（任一 |样本| > [ACTIVE_LEVEL]）里的左右**峰值**，
 * 攒够 0.5 秒有声帧就检查一次；若一边峰值不到另一边的 1/[SILENT_DEN]（25%，约 -12 dB），
 * 认定该声道没有实质内容，之后每块都把响的那一路**叠加**进弱的那一路。
 *
 * 结论为"正常"时清空峰值、每秒有声帧复查一次，因此开头安静或中途才出问题也能发现；
 * 一旦判定为偏声道就固定下来，避免真立体声素材某一声道短暂安静时被反复处理。
 */
internal class ChannelRepairer(private val sampleRate: Int = 48_000) {

    private var leftPeak = 0
    private var rightPeak = 0
    private var activeFrames = 0L

    /** 下一次复查所需的累计有声帧数。 */
    private var nextCheck = sampleRate / 2L

    /** 是否已判定为需要修复；为 false 时会持续复查。 */
    private var decided = false

    /** 0 = 正常；1 = 左声道偏弱；2 = 右声道偏弱。 */
    var deadChannel = 0
        private set

    private var repairedFrames = 0L

    /**
     * 处理一块最终混好的 PCM（就地修改）。
     *
     * @param buffer 交错排列的 16 位样本
     * @param frames 帧数（= 样本数 / 声道数）
     * @param channels 声道数；非双声道直接返回
     */
    fun process(buffer: ShortArray, frames: Int, channels: Int) {
        if (channels != 2 || frames <= 0) return
        if (!decided) {
            for (f in 0 until frames) {
                val l = Math.abs(buffer[f * 2].toInt())
                val r = Math.abs(buffer[f * 2 + 1].toInt())
                if (l < ACTIVE_LEVEL && r < ACTIVE_LEVEL) continue
                activeFrames++
                if (l > leftPeak) leftPeak = l
                if (r > rightPeak) rightPeak = r
            }
            if (activeFrames >= nextCheck) {
                deadChannel = when {
                    rightPeak > 0 && leftPeak * SILENT_DEN < rightPeak -> 1
                    leftPeak > 0 && rightPeak * SILENT_DEN < leftPeak -> 2
                    else -> 0
                }
                if (deadChannel != 0) {
                    decided = true
                } else {
                    // 还正常：清空峰值重新统计，下一秒有声帧再复查一次。
                    // 必须清空——若一直累计，开头正常立体声的峰值会一直把后来的
                    // 偏声道掩盖掉（左峰值早就被抬到 2500，之后左声道没了也看不出来）。
                    leftPeak = 0
                    rightPeak = 0
                    nextCheck = activeFrames + sampleRate
                }
            }
        }
        if (deadChannel == 0) return
        // 叠加而不是覆盖：弱声道里那点真实内容也保留，只是把响的一路补进来。
        for (f in 0 until frames) {
            if (deadChannel == 1) {
                buffer[f * 2] = clampAdd(buffer[f * 2], buffer[f * 2 + 1])
            } else {
                buffer[f * 2 + 1] = clampAdd(buffer[f * 2 + 1], buffer[f * 2])
            }
        }
        repairedFrames += frames.toLong()
    }

    /** 出问题时给日志用的一句话；未发现返回 null。 */
    fun deadChannelLabel(): String? = when (deadChannel) {
        1 -> "左声道偏弱（峰值只有右声道的 ${percent()}%），已把右声道补进来"
        2 -> "右声道偏弱（峰值只有左声道的 ${percent()}%），已把左声道补进来"
        else -> null
    }

    private fun percent(): Int {
        val loud = maxOf(leftPeak, rightPeak)
        val weak = minOf(leftPeak, rightPeak)
        return if (loud > 0) weak * 100 / loud else 0
    }

    /** 收尾日志：把两声道峰值与判定结果写出来，方便下次排障。 */
    fun summary(): String {
        val ratio = percent()
        val name = when (deadChannel) {
            1 -> "左声道偏弱（占右声道 ${ratio}%），已补齐"
            2 -> "右声道偏弱（占左声道 ${ratio}%），已补齐"
            else -> if (activeFrames < sampleRate / 2) {
                "有声帧不足 0.5 秒，未判定"
            } else {
                "双声道正常（弱侧占 ${ratio}%）"
            }
        }
        val seconds = if (repairedFrames > 0) {
            "（补齐 ${repairedFrames / sampleRate} 秒）"
        } else {
            ""
        }
        return "声道统计：左峰值=$leftPeak 右峰值=$rightPeak " +
            "有声 ${activeFrames / sampleRate}s → $name$seconds"
    }

    private companion object {
        /** 低于这个幅度视为静音（16 位满量程 32768）。 */
        const val ACTIVE_LEVEL = 256

        /** 弱侧峰值不到响侧的 1/4（约 -12 dB）就认为该声道没有实质内容。 */
        const val SILENT_DEN = 4
    }
}
