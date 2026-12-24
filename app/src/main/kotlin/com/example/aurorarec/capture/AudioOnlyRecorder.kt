package com.lbc.liblcat.planetsc.app.capture

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.lbc.liblcat.planetsc.app.util.AppLog
import java.io.File

/**
 * 只录音频到独立的 mp4 文件。
 *
 * 存在的理由：免弹窗录屏走 root 的 `screenrecord`，而它没有音频能力，
 * 因此声音必须另外编码成一个文件，录完再由 [MediaMerger] 合成。
 *
 * 输出是「只有音轨」的 MP4，方便后面用 MediaExtractor 直接取轨合并。
 */
class AudioOnlyRecorder(
    private val sources: List<PcmSource>,
    private val outputFile: File,
    private val bitRate: Int,
) {

    private val lock = Any()
    private var running = false
    private var paused = false

    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var trackIndex = -1
    private var muxerStarted = false
    private val thread = Thread(::loop, "aurora-audio-only")

    /** 实际录制到的音频总时长，用于合并时对齐。 */
    @Volatile
    var recordedUs: Long = 0L
        private set

    fun start() {
        val channels = sources.maxOfOrNull { it.channels } ?: AudioCaptureSource.CHANNELS
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            AudioCaptureSource.SAMPLE_RATE,
            channels,
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            // 个别编码器只认 mask 不认 count，两个都写上。
            setInteger(
                MediaFormat.KEY_CHANNEL_MASK,
                if (channels == 2) {
                    android.media.AudioFormat.CHANNEL_IN_STEREO
                } else {
                    android.media.AudioFormat.CHANNEL_IN_MONO
                },
            )
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        c.start()
        codec = c

        outputFile.parentFile?.mkdirs()
        muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        synchronized(lock) { running = true }
        thread.start()
    }

    fun setPaused(value: Boolean) {
        synchronized(lock) { paused = value }
    }

    fun stop() {
        synchronized(lock) { running = false }
        try {
            thread.join(4000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        try {
            codec?.stop()
        } catch (_: Throwable) {
        }
        try {
            codec?.release()
        } catch (_: Throwable) {
        }
        codec = null
        try {
            if (muxerStarted) muxer?.stop()
        } catch (_: Throwable) {
        }
        try {
            muxer?.release()
        } catch (_: Throwable) {
        }
        muxer = null
        sources.forEach { it.release() }
    }

    private fun loop() {
        val c = codec ?: return
        val m = muxer ?: return
        val channels = sources.maxOfOrNull { it.channels } ?: AudioCaptureSource.CHANNELS
        val block = AudioCaptureSource.BLOCK_FRAMES
        val blockSamples = block * channels
        val mix = ShortArray(blockSamples)
        val scratch = ShortArray(blockSamples)
        val info = MediaCodec.BufferInfo()
        val bytes = java.nio.ByteBuffer.allocateDirect(blockSamples * 2)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)

        var totalFrames = 0L
        var lastPts = 0L
        val repairer = ChannelRepairer(AudioCaptureSource.SAMPLE_RATE)
        var deadReported = false

        try {
            sources.forEach { it.start() }
            while (true) {
                if (synchronized(lock) { !running }) break
                if (synchronized(lock) { paused }) {
                    Thread.sleep(20)
                    continue
                }

                mix.fill(0)
                var framesMixed = 0
                for (source in sources) {
                    val read = source.readBlock(scratch, block)
                    if (read <= 0) continue
                    val frames = mixInto(mix, scratch, read, source.channels, channels)
                    framesMixed = maxOf(framesMixed, frames)
                }
                if (framesMixed <= 0) continue

                repairer.process(mix, framesMixed, channels)
                if (!deadReported) {
                    val label = repairer.deadChannelLabel()
                    if (label != null) {
                        deadReported = true
                        AppLog.w("AuroraAudioOnly", "音频源$label，已复制到另一声道补齐")
                    }
                }

                val sampleCount = framesMixed * channels
                var offset = 0
                while (offset < sampleCount) {
                    val inIndex = c.dequeueInputBuffer(10_000)
                    if (inIndex < 0) break
                    val input = c.getInputBuffer(inIndex) ?: break
                    input.clear()
                    val chunk = minOf(sampleCount - offset, input.remaining() / 2)
                    if (chunk <= 0) break
                    bytes.clear()
                    for (k in 0 until chunk) bytes.putShort(mix[offset + k])
                    bytes.flip()
                    input.put(bytes)
                    offset += chunk

                    val stamp = maxOf(totalFrames * 1_000_000L / AudioCaptureSource.SAMPLE_RATE, lastPts + 1)
                    totalFrames += (chunk / channels).toLong()
                    lastPts = stamp
                    c.queueInputBuffer(inIndex, 0, chunk * 2, stamp, 0)
                }

                drainOutput(c, m, info, flush = false)
                recordedUs = lastPts
            }
            // 收尾：送结束标记并把剩余数据写完
            val inIndex = c.dequeueInputBuffer(50_000)
            if (inIndex >= 0) {
                c.queueInputBuffer(
                    inIndex, 0, 0, lastPts + 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                )
            }
            val deadline = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < deadline) {
                if (drainOutput(c, m, info, flush = true)) break
                Thread.sleep(10)
            }
        } catch (t: Throwable) {
            android.util.Log.e("AuroraAudioOnly", "音频录制失败", t)
        }
    }

    /** 取走已编码的数据；返回是否收到 END_OF_STREAM。 */
    private fun drainOutput(
        c: MediaCodec,
        m: MediaMuxer,
        info: MediaCodec.BufferInfo,
        flush: Boolean,
    ): Boolean {
        while (true) {
            val index = c.dequeueOutputBuffer(info, if (flush) 20_000 else 0)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!muxerStarted) {
                        trackIndex = m.addTrack(c.outputFormat)
                        m.start()
                        muxerStarted = true
                    }
                }

                index >= 0 -> {
                    val buffer = c.getOutputBuffer(index)
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buffer != null && info.size > 0 && !isConfig && muxerStarted) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        m.writeSampleData(trackIndex, buffer, info)
                    }
                    c.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                }

                else -> return false
            }
        }
    }
}
