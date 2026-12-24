package com.lbc.liblcat.planetsc.app.root

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream

/**
 * 在 root 身份下录制系统内录（REMOTE_SUBMIX）的助手，由 `app_process` 以 uid 0 启动。
 *
 * ## 两个必须绕过的坑
 *
 * 1. **Context 为 null 导致 NPE。**
 *    Android 15 的 `AudioRecord` 构造器会执行 `context.getOpPackageName()`
 *    （实测报错：`getOpPackageName() on a null object reference`）。
 *    在 `app_process` 里没有应用 Context，所以这里通过反射调用
 *    `ActivityThread.systemMain().getSystemContext()` 造一个系统 Context。
 *    拿到之后 `AudioRecord.Builder` 才能正常构造。
 *
 * 2. **REMOTE_SUBMIX 需要 uid 0。**
 *    它是 `CAPTURE_AUDIO_OUTPUT` 保护的音源（signature|privileged），
 *    普通应用永远拿不到；uid 0 能通过权限检查，
 *    且不受其他应用 `ALLOW_CAPTURE_BY_NONE` 策略的约束。
 *
 * 采集到的 PCM 在这里自行做 AAC 编码并封装 MP4，
 * 宿主应用只在停止后把成品读回去。
 */
object RootAudioHelper {

    private const val SAMPLE_RATE = 48_000
    private const val CHANNELS = 2
    private const val BLOCK_FRAMES = 1024

    @JvmStatic
    fun main(args: Array<String>) {
        val log = PrintStream(System.err, true)
        val stdout = FileOutputStream(FileDescriptor.out)

        val outputPath = args.getOrNull(0)
        val stopFile = args.getOrNull(1)
        if (outputPath == null || stopFile == null) {
            log.println("[aurora] 参数缺失")
            Runtime.getRuntime().halt(64)
            return
        }

        log.println("[aurora] 启动 uid=${android.os.Process.myUid()} out=$outputPath")

        val context = obtainSystemContext(log)
        log.println("[aurora] 系统 Context: ${if (context == null) "获取失败" else "已获取"}")

        val record = openRemoteSubmix(context, log)
        if (record == null) {
            log.println("[aurora] REMOTE_SUBMIX 不可用，退出")
            Runtime.getRuntime().halt(3)
            return
        }

        val file = File(outputPath)
        file.parentFile?.mkdirs()
        if (file.exists()) file.delete()

        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                SAMPLE_RATE,
                CHANNELS,
            ).apply {
                setInteger(
                    MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC,
                )
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            codec = c

            val m = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = m

            record.startRecording()
            log.println("[aurora] 已开始采集")

            stdout.write("READY\n".toByteArray())
            stdout.flush()

            encodeLoop(c, m, record, stopFile, log)
        } catch (t: Throwable) {
            log.println("[aurora] 录制异常: ${t.message}")
            t.printStackTrace(log)
        } finally {
            try {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
            } catch (_: Throwable) {
            }
            try {
                record.release()
            } catch (_: Throwable) {
            }
            try {
                codec?.stop()
            } catch (_: Throwable) {
            }
            try {
                codec?.release()
            } catch (_: Throwable) {
            }
            try {
                muxer?.stop()
            } catch (_: Throwable) {
            }
            try {
                muxer?.release()
            } catch (_: Throwable) {
            }
            try {
                stdout.close()
            } catch (_: Throwable) {
            }
        }

        val size = if (file.exists()) file.length() else 0L
        log.println("[aurora] 结束，产物 $size 字节")
        Runtime.getRuntime().halt(0)
    }

    /**
     * 通过反射造一个系统 Context。
     *
     * `ActivityThread.systemMain()` 会创建 ActivityThread 并 `attach(true, 0)`，
     * 其中初始化 `mSystemContext`；`getSystemContext()` 把它取出来。
     * 这两个都是隐藏 API，但 uid 0 运行时不受 hidden-API 限制。
     */
    private fun obtainSystemContext(log: PrintStream): Context? = try {
        val atClass = Class.forName("android.app.ActivityThread")
        val systemMain = atClass.getMethod("systemMain")
        val thread = systemMain.invoke(null)
            ?: return null.also { log.println("[aurora] systemMain 返回 null") }
        val getSystemContext = atClass.getMethod("getSystemContext")
        val ctx = getSystemContext.invoke(thread) as? Context
        if (ctx == null) log.println("[aurora] getSystemContext 返回 null")
        ctx
    } catch (t: Throwable) {
        log.println("[aurora] 获取系统 Context 失败: ${t.javaClass.simpleName}: ${t.message}")
        null
    }

    /** 打开 REMOTE_SUBMIX 音源。优先用带 Context 的 Builder（Android 15 必需）。 */
    @Suppress("DEPRECATION")
    private fun openRemoteSubmix(context: Context?, log: PrintStream): AudioRecord? {
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val bufferBytes = if (minBytes > 0) minBytes * 4 else 256 * 1024
        val audioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()

        // 路径一：带 Context 的 Builder。这是 Android 15 上唯一不会 NPE 的构造方式。
        // setContext 是 API 31 才有的，旧系统上直接跳过。
        if (context != null && android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                val record = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
                    .setAudioFormat(audioFormat)
                    .setBufferSizeInBytes(bufferBytes)
                    .setContext(context)
                    .build()
                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    log.println("[aurora] REMOTE_SUBMIX 已通过 Builder(context) 打开")
                    return record
                }
                log.println("[aurora] Builder(context) state=${record.state}")
                record.release()
            } catch (t: Throwable) {
                log.println("[aurora] Builder(context) 失败: ${t.message}")
            }
        }

        // 路径二：旧构造器。不需要 Context，但在 Android 15 上可能内部仍会 NPE。
        try {
            val record = AudioRecord(
                MediaRecorder.AudioSource.REMOTE_SUBMIX,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
            if (record.state == AudioRecord.STATE_INITIALIZED) {
                log.println("[aurora] REMOTE_SUBMIX 已通过旧构造器打开")
                return record
            }
            log.println("[aurora] 旧构造器 state=${record.state}")
            record.release()
        } catch (t: Throwable) {
            log.println("[aurora] 旧构造器失败: ${t.javaClass.simpleName}: ${t.message}")
        }

        // 路径三：MediaRecorder。纯 native 链路，可作为兜底确认是否为音源本身不可用。
        try {
            log.println("[aurora] 尝试 MediaRecorder 探测（仅用于诊断）")
            val probe = MediaRecorder()
            probe.setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
            probe.release()
            log.println("[aurora] MediaRecorder.setAudioSource 未抛异常，说明音源本身可寻址")
        } catch (t: Throwable) {
            log.println("[aurora] MediaRecorder.setAudioSource 失败: ${t.message}")
        }

        return null
    }

    private fun encodeLoop(
        codec: MediaCodec,
        muxer: MediaMuxer,
        record: AudioRecord,
        stopFile: String,
        log: PrintStream,
    ) {
        val blockSamples = BLOCK_FRAMES * CHANNELS
        val pcm = ShortArray(blockSamples)
        val info = MediaCodec.BufferInfo()
        val bytes = java.nio.ByteBuffer.allocateDirect(blockSamples * 2)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)

        var track = -1
        var muxerStarted = false
        var totalFrames = 0L
        var lastPts = 0L
        var readTotal = 0L
        var loops = 0L
        val stopFlag = File(stopFile)

        while (true) {
            if (stopFlag.exists()) break
            if (++loops % 50 == 0L && stopFlag.exists()) break

            val n = try {
                record.read(pcm, 0, blockSamples)
            } catch (t: Throwable) {
                log.println("[aurora] read 异常: ${t.message}")
                break
            }
            if (n <= 0) {
                Thread.sleep(5)
                continue
            }
            readTotal += n

            // 双声道直通，不做混音，因此不存在削波风险。
            var offset = 0
            while (offset < n) {
                val inIndex = codec.dequeueInputBuffer(10_000)
                if (inIndex < 0) break
                val input = codec.getInputBuffer(inIndex) ?: break
                input.clear()
                val chunk = minOf(n - offset, input.remaining() / 2)
                if (chunk <= 0) break
                bytes.clear()
                for (k in 0 until chunk) bytes.putShort(pcm[offset + k])
                bytes.flip()
                input.put(bytes)
                offset += chunk

                val stamp = maxOf(totalFrames * 1_000_000L / SAMPLE_RATE, lastPts + 1)
                totalFrames += (chunk / CHANNELS).toLong()
                lastPts = stamp
                codec.queueInputBuffer(inIndex, 0, chunk * 2, stamp, 0)
            }

            while (true) {
                val index = codec.dequeueOutputBuffer(info, 0)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            track = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }

                    index >= 0 -> {
                        val buffer = codec.getOutputBuffer(index)
                        val isConfig =
                            info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buffer != null && info.size > 0 && !isConfig && muxerStarted) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buffer, info)
                        }
                        codec.releaseOutputBuffer(index, false)
                    }

                    else -> break
                }
            }
        }

        log.println("[aurora] 共采集 $readTotal 个 short，编码 ${lastPts / 1000} ms")

        // 送结束标记并排空编码器
        val inIndex = codec.dequeueInputBuffer(50_000)
        if (inIndex >= 0) {
            codec.queueInputBuffer(
                inIndex, 0, 0, lastPts + 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
            )
        }
        val deadline = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < deadline) {
            val index = codec.dequeueOutputBuffer(info, 20_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    muxerStarted = true
                }
                continue
            }
            if (index < 0) continue
            val buffer = codec.getOutputBuffer(index)
            val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (buffer != null && info.size > 0 && !isConfig && muxerStarted) {
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                muxer.writeSampleData(track, buffer, info)
            }
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    }
}
