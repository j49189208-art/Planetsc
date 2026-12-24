package com.lbc.liblcat.planetsc.app.capture

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * 把「只有视频」和「只有音频」的两个 MP4 合成一个。
 *
 * 免弹窗录屏的产物就是这两条独立文件，必须合并后才是用户要的视频。
 * 用 MediaExtractor 读样本、MediaMuxer 原样写出，不做重编码，因此很快且无损。
 *
 * 时间轴处理：以视频为基准。音频若比视频长就截断，比视频短则在末尾留静音缺口
 * （直接把样本写进去，播放器会当作数据结束，不会报错）。
 */
object MediaMerger {

    /**
     * 合并 [videoFile] 与 [audioFile] 到 [outputFile]。
     * 音频文件为 null 或为空时，直接把视频复制成输出。
     */
    fun merge(videoFile: File, audioFile: File?, outputFile: File): Boolean {
        if (!videoFile.exists() || videoFile.length() == 0L) return false
        val hasAudio = audioFile != null && audioFile.exists() && audioFile.length() > 0L
        val videoExtractor = MediaExtractor()
        var audioExtractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null

        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            val videoTrack = findTrack(videoExtractor, "video/")
            if (videoTrack < 0) return false
            videoExtractor.selectTrack(videoTrack)
            val videoFormat = videoExtractor.getTrackFormat(videoTrack)

            var audioFormat: MediaFormat? = null
            if (hasAudio) {
                val ex = MediaExtractor()
                ex.setDataSource(audioFile.absolutePath)
                val t = findTrack(ex, "audio/")
                if (t >= 0) {
                    ex.selectTrack(t)
                    audioFormat = ex.getTrackFormat(t)
                    audioExtractor = ex
                } else {
                    ex.release()
                }
            }

            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val outVideoTrack = muxer.addTrack(videoFormat)
            val outAudioTrack = if (audioFormat != null) muxer.addTrack(audioFormat) else -1
            muxer.start()

            // 视频总时长，用于裁剪过长的音频
            val videoDurationUs = videoFormat.getLongOrZero(MediaFormat.KEY_DURATION)

            copyTrack(videoExtractor, muxer, outVideoTrack, Long.MAX_VALUE)
            if (audioExtractor != null && outAudioTrack >= 0) {
                val limit = if (videoDurationUs > 0) videoDurationUs else Long.MAX_VALUE
                copyTrack(audioExtractor, muxer, outAudioTrack, limit)
            }

            muxer.stop()
            return true
        } catch (t: Throwable) {
            android.util.Log.e("AuroraMediaMerger", "合并失败", t)
            return false
        } finally {
            try {
                muxer?.release()
            } catch (_: Throwable) {
            }
            try {
                videoExtractor.release()
            } catch (_: Throwable) {
            }
            try {
                audioExtractor?.release()
            } catch (_: Throwable) {
            }
        }
    }

    /** 只保留视频轨，去掉音频（用于用户选了「静音」的情况）。 */
    fun stripAudio(videoFile: File, outputFile: File): Boolean =
        merge(videoFile, null, outputFile)

    private fun copyTrack(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        track: Int,
        maxPtsUs: Long,
    ) {
        val bufferSize = 1024 * 1024
        val buffer = ByteBuffer.allocateDirect(bufferSize)
        val info = MediaCodec.BufferInfo()

        while (true) {
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            val pts = extractor.sampleTime
            if (pts > maxPtsUs) break
            info.set(0, size, pts, extractor.sampleFlags)
            muxer.writeSampleData(track, buffer, info)
            if (!extractor.advance()) break
        }
    }

    private fun findTrack(extractor: MediaExtractor, mimePrefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(mimePrefix)) return i
        }
        return -1
    }

    private fun MediaFormat.getLongOrZero(key: String): Long = try {
        if (containsKey(key)) getLong(key) else 0L
    } catch (_: Throwable) {
        0L
    }
}
