package com.lbc.liblcat.planetsc.app.capture

import android.content.Context
import android.util.Log
import com.lbc.liblcat.planetsc.app.root.DexExtractor
import com.lbc.liblcat.planetsc.app.root.RootShell
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * root 音频启动结果。失败时带上可读原因与完整诊断日志，
 * 前者显示在界面上，后者供一键复制求助。
 */
sealed interface RootAudioStartResult {
    data class Ok(val recorder: RootAudioRecorder) : RootAudioStartResult

    data class Failed(
        val reason: String,
        /** 完整日志，含每一条尝试路径的结果，便于定位。 */
        val detail: String = "",
    ) : RootAudioStartResult
}

/**
 * 在 root 进程里录音频的宿主侧控制器。
 *
 * 音频的采集、AAC 编码与 MP4 封装全部在 [com.lbc.liblcat.planetsc.app.root.RootAudioHelper]
 * 里完成——只有 uid 0 才能打开 REMOTE_SUBMIX 抓系统输出混音，
 * 而应用进程即使有 root 也无法把自己的 AudioRecord 变成特权调用。
 * 应用只负责启动它、在停止时把成品文件读回来。
 *
 * ## 启动方式（关键）
 *
 * 用 `app_process -Djava.class.path=<dex 路径>` 而不是 `CLASSPATH=<apk>`。
 * 后者在多数设备上会失败：ART 无法从 APK 里直接加载 deflate 压缩的 dex，
 * 表现就是「类找不到」。因此先把 APK 内的 classes*.dex 解压到应用缓存，
 * 再以冒号分隔的 dex 列表作为 classpath。
 */
class RootAudioRecorder private constructor(
    private val process: Process,
    private val remoteFile: String,
    private val stopFile: String,
    private val outputFile: File,
) {

    @Volatile
    private var stopped = false

    fun stop(): Boolean {
        if (stopped) return outputFile.exists() && outputFile.length() > 0
        stopped = true

        // 用「停止标志文件」而不是杀进程：助手轮询到该文件后自己收尾，
        // muxer 能正常 stop 并写入 moov box。直接 kill 会得到无法播放的文件。
        RootShell.exec("touch $stopFile")

        try {
            if (!process.waitFor(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroy()
            }
        } catch (_: Throwable) {
            process.destroy()
        }

        val ok = pull()
        RootShell.exec("rm -f $remoteFile $stopFile")
        return ok
    }

    private fun pull(): Boolean {
        val p = RootShell.startProcess("cat $remoteFile") ?: return false
        return try {
            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()
            p.inputStream.use { input ->
                outputFile.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
            }
            p.waitFor(5, TimeUnit.SECONDS)
            val length = outputFile.length()
            Log.d(TAG, "取回音频 $length 字节")
            length > 0
        } catch (t: Throwable) {
            Log.e(TAG, "取回音频失败", t)
            false
        } finally {
            runCatching { p.destroy() }
        }
    }

    companion object {
        private const val TAG = "AuroraRootAudio"
        private const val REMOTE_DIR = "/data/local/tmp"
        private const val READY_TIMEOUT_SECONDS = 25L
        private const val STOP_TIMEOUT_SECONDS = 10L

        private const val HELPER_CLASS = "com.lbc.liblcat.planetsc.app.root.RootAudioHelper"

        fun start(
            context: Context,
            internal: Boolean,
            mic: Boolean,
            outputFile: File,
        ): RootAudioStartResult {
            if (!internal && !mic) return RootAudioStartResult.Failed("没有选择音频来源")
            if (!RootShell.isAvailable()) {
                return RootAudioStartResult.Failed("未取得 root")
            }
            if (mic && !internal) {
                // 麦克风不需要 root，由应用进程的 AudioOnlyRecorder 负责。
                // 这里明确拒绝，避免把简单场景绕进 app_process。
                return RootAudioStartResult.Failed("麦克风应由应用进程录制")
            }

            val apk = File(context.applicationInfo.sourceDir)
            if (!apk.exists()) return RootAudioStartResult.Failed("找不到 APK：${apk.absolutePath}")

            // 解压 dex 到应用缓存目录。应用写自己的目录永远没有权限问题。
            val dexDir = File(context.cacheDir, "aurora_dex")
            val extracted = DexExtractor.extract(apk, dexDir)
                ?: return RootAudioStartResult.Failed("无法从 APK 解压 dex")

            val stamp = System.currentTimeMillis()
            val remoteFile = "$REMOTE_DIR/aurora_a_$stamp.mp4"
            val stopFile = "$REMOTE_DIR/aurora_a_$stamp.stop"
            RootShell.exec("rm -f $remoteFile $stopFile")

            // root 进程要读得到 dex 目录，先复制到 /data/local/tmp（shell 域可读）。
            val remoteDexDir = "$REMOTE_DIR/aurora_dex"
            val prepared = prepareRemoteDex(extracted, remoteDexDir)
            if (prepared == null) {
                return RootAudioStartResult.Failed("无法把 dex 复制到 $remoteDexDir")
            }

            val command = buildString {
                append("app_process")
                append(" -Djava.class.path=").append(prepared)
                append(" /system/bin ")
                append(HELPER_CLASS)
                append(' ').append(remoteFile)
                append(' ').append(stopFile)
            }

            Log.d(TAG, "启动命令：$command")
            val process = RootShell.startProcess(command)
                ?: return RootAudioStartResult.Failed("su 无法执行 app_process")

            val logs = java.util.Collections.synchronizedList(mutableListOf<String>())
            drainStderr(process, logs)

            val ready = awaitReady(process, logs)
            if (ready is Ready.Failed) {
                runCatching { process.destroy() }
                RootShell.exec("rm -f $remoteFile $stopFile")
                // 堆栈片段对用户没有价值，只保留能说明问题的行。
                val meaningful = logs.filterNot {
                    val t = it.trim()
                    t.startsWith("at ") || t.startsWith("...") || t.startsWith("Caused by: at")
                }
                val fullDetail = buildString {
                    appendLine("r_submix HAL: ")
                    appendLine(
                        if (RootShell.hasRemoteSubmixHal()) "存在" else "缺失（ROM 已裁剪）",
                    )
                    appendLine("---- 助手日志 ----")
                    meaningful.forEach { appendLine(it) }
                    appendLine("---- 结束 ----")
                }
                // 界面上的那行摘要：优先用最后一条有内容的日志。
                val summary = meaningful.lastOrNull { it.isNotBlank() } ?: ready.reason
                return RootAudioStartResult.Failed(summary, fullDetail)
            }

            return RootAudioStartResult.Ok(
                RootAudioRecorder(process, remoteFile, stopFile, outputFile),
            )
        }

        /**
         * 把解压出来的 dex 复制到 /data/local/tmp 并放开读权限。
         * 返回冒号分隔的 classpath；失败返回 null。
         */
        private fun prepareRemoteDex(localDir: File, remoteDir: String): String? {
            RootShell.exec("rm -rf $remoteDir && mkdir -p $remoteDir")
            val dexFiles = localDir.listFiles { f -> f.name.endsWith(".dex") } ?: return null
            if (dexFiles.isEmpty()) return null

            // 逐个用 cat 写入：应用侧读、root 侧写，避免 cp 跨 SELinux 域被拒。
            for (file in dexFiles) {
                val p = RootShell.startProcess("cat > $remoteDir/${file.name}") ?: return null
                try {
                    p.outputStream.use { out ->
                        file.inputStream().use { input -> input.copyTo(out, 64 * 1024) }
                    }
                    if (!p.waitFor(10, TimeUnit.SECONDS)) {
                        p.destroy()
                        return null
                    }
                } catch (_: Throwable) {
                    runCatching { p.destroy() }
                    return null
                }
            }
            RootShell.exec("chmod 644 $remoteDir/*.dex")
            return dexFiles.sortedBy { it.name }
                .joinToString(":") { "$remoteDir/${it.name}" }
        }

        private sealed interface Ready {
            data object Ok : Ready
            data class Failed(val reason: String) : Ready
        }

        /** 读 stdout 等 `READY`；模型进程提前退出或超时都算失败。 */
        private fun awaitReady(
            process: Process,
            logs: MutableList<String>,
        ): Ready {
            val reader = process.inputStream.bufferedReader()
            val deadline = System.currentTimeMillis() + READY_TIMEOUT_SECONDS * 1000
            return try {
                while (System.currentTimeMillis() < deadline) {
                    if (!process.isAlive) {
                        // 给 stderr 线程一点时间把最后几行写进来
                        Thread.sleep(150)
                        return Ready.Failed("root 助手进程已退出")
                    }
                    if (reader.ready()) {
                        val line = reader.readLine()
                        if (line == null) {
                            Thread.sleep(150)
                            return Ready.Failed("root 助手进程已退出")
                        }
                        if (line.contains("READY")) return Ready.Ok
                        if (line.isNotBlank()) logs.add(line)
                    } else {
                        Thread.sleep(50)
                    }
                }
                Ready.Failed("等待 root 助手就绪超时")
            } catch (t: Throwable) {
                Ready.Failed("读取助手输出失败：${t.message}")
            }
        }

        /** stderr 必须持续读掉，否则管道写满会把助手卡死。 */
        private fun drainStderr(process: Process, logs: MutableList<String>) {
            Thread {
                try {
                    process.errorStream.bufferedReader().use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (logs.size < 30) logs.add(line)
                            Log.d(TAG, line)
                        }
                    }
                } catch (_: Throwable) {
                }
            }.apply { isDaemon = true }.start()
        }
    }
}
