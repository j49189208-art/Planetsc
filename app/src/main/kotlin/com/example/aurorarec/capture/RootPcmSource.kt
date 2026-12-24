package com.lbc.liblcat.planetsc.app.capture

import android.content.Context
import com.lbc.liblcat.planetsc.app.i18n.Lang
import com.lbc.liblcat.planetsc.app.root.RootShell
import java.io.File
import java.io.InputStream

/**
 * 通过 root 子进程采集系统内录音频。
 *
 * 流程：用 `su` 启动 `app_process` 跑 [com.lbc.liblcat.planetsc.app.root.RootAudioHelper]，
 * 助手以 uid 0 打开 REMOTE_SUBMIX 并把原始 PCM 写到 stdout，
 * 这里读出来交给混音器。相对「本进程直接开 REMOTE_SUBMIX」的好处是不需要
 * 应用自身持有签名权限，因此不刷 Magisk 模块也能用。
 */
class RootPcmSource private constructor(
    private val process: Process,
    private val input: InputStream,
    override val channels: Int,
    override val label: String,
) : PcmSource {

    private val byteBuffer = ByteArray(AudioCaptureSource.BLOCK_FRAMES * channels * 2)
    private var readError = false

    override fun start() {
        // 数据在构造时就已经开始流动了，这里无需额外动作。
    }

    override fun readBlock(buffer: ShortArray, frames: Int): Int {
        if (readError) return 0
        val wantShorts = minOf(frames * channels, buffer.size)
        val wantBytes = wantShorts * 2
        var got = 0
        while (got < wantBytes) {
            val n = try {
                input.read(byteBuffer, got, wantBytes - got)
            } catch (_: Throwable) {
                -1
            }
            if (n < 0) {
                readError = true
                break
            }
            got += n
        }
        if (got <= 0) return 0
        val shorts = got / 2
        for (i in 0 until shorts) {
            val lo = byteBuffer[i * 2].toInt() and 0xFF
            val hi = byteBuffer[i * 2 + 1].toInt()
            buffer[i] = ((hi shl 8) or lo).toShort()
        }
        return shorts
    }

    override fun release() {
        try {
            input.close()
        } catch (_: Throwable) {
        }
        try {
            process.destroy()
        } catch (_: Throwable) {
        }
        try {
            if (process.isAlive) process.destroyForcibly()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private val MAGIC = "AURAPCM1".toByteArray(Charsets.US_ASCII)

        /** 在 root 下拉起助手。失败返回 null，调用方应回退到其它内录方式。 */
        fun open(context: Context, channels: Int = AudioCaptureSource.CHANNELS): RootPcmSource? {
            if (!RootShell.isAvailable()) return null

            val apk = File(context.applicationInfo.sourceDir)
            if (!apk.exists()) return null

            val command = buildString {
                append("CLASSPATH=")
                append(shellQuote(apk.absolutePath))
                append(" app_process /system/bin ")
                append(RootAudioHelperClass)
                append(' ')
                append(AudioCaptureSource.SAMPLE_RATE)
                append(' ')
                append(channels)
            }

            val process = RootShell.startProcess(command) ?: return null
            drainStderr(process)

            val input = process.inputStream
            // 助手初始化 AudioRecord 需要一点时间，等魔数出现为止。
            if (!awaitMagic(input, 5_000)) {
                try {
                    process.destroy()
                } catch (_: Throwable) {
                }
                return null
            }
            return RootPcmSource(process, input, channels, Lang.s("系统内录 (root)"))
        }

        /** 助手全限定名，避免和调用方循环引用。 */
        private const val RootAudioHelperClass =
            "com.lbc.liblcat.planetsc.app.root.RootAudioHelper"

        /** 读到魔数为止，跳过 app_process 可能打到 stdout 的杂音。 */
        private fun awaitMagic(input: InputStream, timeoutMs: Long): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            val window = ByteArray(MAGIC.size)
            var filled = 0
            while (System.currentTimeMillis() < deadline) {
                val b = try {
                    input.read()
                } catch (_: Throwable) {
                    return false
                }
                if (b < 0) return false
                if (filled < window.size) {
                    window[filled++] = b.toByte()
                } else {
                    System.arraycopy(window, 1, window, 0, window.size - 1)
                    window[window.size - 1] = b.toByte()
                }
                if (filled == window.size && window.contentEquals(MAGIC)) return true
            }
            return false
        }

        /** stderr 必须持续读掉，否则管道满了会把助手卡死。 */
        private fun drainStderr(process: Process) {
            Thread {
                try {
                    process.errorStream.bufferedReader().use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            android.util.Log.d("AuroraRootAudio", line)
                        }
                    }
                } catch (_: Throwable) {
                }
            }.apply { isDaemon = true }.start()
        }

        private fun shellQuote(path: String): String =
            "'" + path.replace("'", "'\\''") + "'"
    }
}
