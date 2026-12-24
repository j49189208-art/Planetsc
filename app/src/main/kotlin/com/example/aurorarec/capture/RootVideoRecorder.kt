package com.lbc.liblcat.planetsc.app.capture

import android.content.Context
import com.lbc.liblcat.planetsc.app.root.RootShell
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 以 root 身份运行系统 `screenrecord` 来录屏，**完全绕开 MediaProjection**。
 *
 * 这是 Android 上唯一能免掉「开始录制或投放屏幕？」弹窗的稳定办法：
 * 弹窗是 MediaProjection 授权机制强制的，任何应用内权限（包括 root）都无法绕过它，
 * 但 `screenrecord` 是系统自带二进制，直接与 SurfaceFlinger 交互，根本不需要那个 token。
 *
 * ## 为什么要绕到 /data/local/tmp
 *
 * 关键陷阱：`screenrecord` 以 root 身份运行，但 **write 权限受 SELinux 约束**。
 * App 的私有目录 `/data/data/<pkg>/cache/` 带 `app_data_file` 标签，
 * root 进程（`su` 域的 shell）默认**无法在其中创建文件**。
 * 实测表现就是：命令返回成功、日志无异常，但产物是 0 字节甚至不存在。
 *
 * 因此录制产物与 pid 文件一律落在 `/data/local/tmp/`（shell 域可写），
 * 停止后再用 root 把文件**读**出来写到 App 能访问的位置——
 * 读由 root 完成，写入由 App 自己完成，不触发跨域写限制。
 */
class RootVideoRecorder(
    private val context: Context,
    private val width: Int,
    private val height: Int,
    private val bitRate: Int,
    /** 最终产物路径，由 App 自己写入，因此不受 SELinux 写限制。 */
    private val outputFile: File,
    private val listener: Listener,
) {

    interface Listener {
        fun onStarted()
        fun onError(message: String, cause: Throwable?)
    }

    private var process: Process? = null

    /** root 侧真实文件，在 /data/local/tmp 下。 */
    private var remoteFile: String = ""

    /** screenrecord 的真实 pid，从子进程 stdout 的 `PID:` 行读到。 */
    @Volatile
    private var childPid: String = ""

    @Volatile
    private var running = false

    @Volatile
    private var started = false

    /** 收集 screenrecord 的 stderr，失败时拼进错误信息，便于定位。 */
    private val stderrLines = java.util.Collections.synchronizedList(mutableListOf<String>())

    fun start() {
        val stamp = System.currentTimeMillis()
        remoteFile = "$REMOTE_DIR/aurora_v_$stamp.mp4"

        // 清掉可能残留的同名文件，避免把上一次的产物当成本次结果。
        RootShell.exec("rm -f $remoteFile")

        // 关键改进：pid 直接从 stdout 读出，不再反复调 su 去 cat pid 文件。
        // 旧实现每 100ms 起一个 su 子进程查询，5 秒内可能触发几十次授权弹窗。
        //
        // 结构：
        //   screenrecord ... &   放到后台
        //   echo PID:$!          把真实 pid 打到 stdout，App 直接读到
        //   wait                 让外层 shell 存活到录制结束
        val command = buildString {
            append("screenrecord")
            append(" --size ").append(width).append('x').append(height)
            append(" --bit-rate ").append(bitRate)
            // screenrecord 默认 180 秒就自动停，这里放到 6 小时。
            append(" --time-limit ").append(MAX_SECONDS)
            append(' ').append(remoteFile)
            append(" 2>&1 & echo PID:$!; wait")
        }

        val p = RootShell.startProcess(command)
        if (p == null) {
            listener.onError("无法以 root 身份启动 screenrecord（root 是否已授权？）", null)
            return
        }
        process = p
        running = true

        Thread {
            readPidAndLogs(p)
        }.apply { isDaemon = true }.start()
    }

    /** 从子进程 stdout 里辨认 pid 行，其余行当日志收集。 */
    private fun readPidAndLogs(p: Process) {
        try {
            p.inputStream.bufferedReader().use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.startsWith("PID:")) {
                        val value = line.removePrefix("PID:").trim()
                        if (value.all { it.isDigit() } && value.isNotEmpty()) {
                            childPid = value
                            if (!started) {
                                started = true
                                listener.onStarted()
                            }
                            continue
                        }
                    }
                    synchronized(stderrLines) {
                        if (stderrLines.size < 20) stderrLines.add(line)
                    }
                    android.util.Log.d("AuroraScreenRecord", line)
                }
            }
        } catch (_: Throwable) {
        }

        // stdout 关闭 = screenrecord 进程已退出。
        if (running && !started) {
            running = false
            listener.onError(describeFailure(), null)
        }
    }

    /** 把 stderr 与产物状态拼成一条可读的失败原因。 */
    private fun describeFailure(): String {
        val detail = synchronized(stderrLines) {
            stderrLines.takeLast(3).joinToString("；").trim()
        }
        val exists = runCatching {
            RootShell.exec("ls -l $remoteFile 2>&1")
        }.getOrNull()?.trim().orEmpty()

        return buildString {
            append("screenrecord 启动失败")
            if (detail.isNotEmpty()) append("：$detail")
            if (exists.isNotEmpty() && !exists.contains("No such file")) {
                append("（$exists）")
            } else {
                append("（可能该 ROM 移除了 screenrecord，或 root 未授权）")
            }
        }
    }

    fun stop() {
        running = false

        // SIGINT 让 screenrecord 正常收尾并写入 moov box；SIGKILL 会得到坏文件。
        // 只调一次 su，避免多余的授权弹窗。
        val pid = childPid
        if (pid.isNotEmpty() && pid.all { it.isDigit() }) {
            RootShell.exec("kill -2 $pid")
        }

        val p = process
        if (p != null) {
            try {
                if (!p.waitFor(STOP_TIMEOUT_MS, TimeUnit.SECONDS)) p.destroyForcibly()
            } catch (_: Throwable) {
                p.destroyForcibly()
            }
        }
        process = null

        // SIGINT 之后要给 screenrecord 一点时间把 moov 写完，否则拷出来仍是坏文件。
        try {
            Thread.sleep(800)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        val ok = pullFile()
        RootShell.exec("rm -f $remoteFile")
        if (!ok) {
            android.util.Log.w("AuroraScreenRecord", "产物拉取失败：$remoteFile")
        }
    }

    /**
     * 用 root 读、App 写的方式把产物搬到 [outputFile]。
     * 不能直接 `cp` 到 App 私有目录——那又回到 SELinux 写限制问题上了。
     */
    private fun pullFile(): Boolean {
        val p = RootShell.startProcess("cat $remoteFile") ?: return false
        return try {
            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()
            p.inputStream.use { input ->
                outputFile.outputStream().use { out ->
                    input.copyTo(out, 256 * 1024)
                }
            }
            p.waitFor(5, TimeUnit.SECONDS)
            outputFile.exists() && outputFile.length() > 0
        } catch (t: Throwable) {
            android.util.Log.e("AuroraScreenRecord", "读取产物失败", t)
            false
        } finally {
            try {
                p.destroy()
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        private const val REMOTE_DIR = "/data/local/tmp"
        private const val MAX_SECONDS = 21600
        private const val STOP_TIMEOUT_MS = 8L

        /** 本机是否真的有 screenrecord。 */
        fun isAvailable(): Boolean = runCatching {
            val out = RootShell.exec("which screenrecord || ls /system/bin/screenrecord") ?: return false
            out.contains("screenrecord")
        }.getOrDefault(false)
    }
}
