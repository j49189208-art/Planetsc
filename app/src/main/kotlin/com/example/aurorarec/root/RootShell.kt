package com.lbc.liblcat.planetsc.app.root

import com.lbc.liblcat.planetsc.app.i18n.Lang
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * root 能力探测与命令执行。
 *
 * 关键设计：**不做任何「先看文件在不在」的预检**。
 * 隐藏 root（Shamiko / DenyList / KernelSU 的隐藏）会把 su 二进制和相关目录
 * 从应用进程的挂载命名空间里藏起来，文件探测因此必然失败，
 * 但真正的 root 请求依然可用。所以这里一律直接尝试执行。
 *
 * 同理，su 的路径随实现和版本变化极大：
 * - Magisk：/system/bin/su、/debug_ramdisk/su
 * - KernelSU：/system/bin/su、/data/adb/ksu/bin/su
 * - APatch：/data/adb/ap/bin/su
 * 因此按候选列表逐个试，且不缓存失败原因，直到某一个成功。
 */
object RootShell {

    private const val CAPTURE_AUDIO_OUTPUT = "android.permission.CAPTURE_AUDIO_OUTPUT"

    /** 首次请求可能需要用户在管理器里点「允许」，给足时间。 */
    private const val PROBE_TIMEOUT_SECONDS = 15L

    @Volatile
    private var cachedAvailability: Boolean? = null

    @Volatile
    private var lastReason: String? = null

    /** 最近一次探测失败的原因，供界面显示。成功时清空。 */
    fun lastReason(): String? = lastReason

    fun isAvailable(): Boolean {
        cachedAvailability?.let { return it }
        val ok = probe()
        cachedAvailability = ok
        return ok
    }

    fun invalidate() {
        cachedAvailability = null
        lastReason = null
    }

    /**
     * su 的可执行形式，按可能性排序。
     * 第一项依赖 PATH，后面几项是各实现的常见绝对路径。
     */
    private val suCandidates: List<String> = listOf(
        "su",
        "/system/bin/su",
        "/debug_ramdisk/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "/sbin/su",
        "/su/bin/su",
        "/system/xbin/su",
    )

    private fun probe(): Boolean {
        val failures = mutableListOf<String>()
        for (su in suCandidates) {
            val result = trySu(su)
            when (result) {
                is SuResult.Ok -> {
                    lastReason = null
                    return true
                }

                is SuResult.Denied -> {
                    // 找到了 su，但被拒绝/未授权：再试别的路径没有意义，
                    // 直接把原因带回界面，让用户去管理器里放行。
                    lastReason = result.message
                    return false
                }

                is SuResult.Missing -> failures += "$su: ${result.message}"
            }
        }
        lastReason = failures.firstOrNull() ?: "未找到 su"
        return false
    }

    private sealed interface SuResult {
        data object Ok : SuResult
        data class Denied(val message: String) : SuResult
        data class Missing(val message: String) : SuResult
    }

    private fun trySu(su: String): SuResult = try {
        val process = ProcessBuilder(su, "-c", "id").redirectErrorStream(true).start()
        val finished = process.waitFor(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            SuResult.Denied("$su 请求超时（可能等待授权）")
        } else {
            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            val code = process.exitValue()
            when {
                code == 0 && output.contains("uid=0") -> SuResult.Ok
                // su 存在但拒绝：管理器里没放行，或者用户点了拒绝。
                code != 0 || output.contains("permission", ignoreCase = true) ||
                    output.contains("denied", ignoreCase = true) ->
                    SuResult.Denied("su 已存在但未获授权：$output")
                else -> SuResult.Denied("su 未返回 uid=0：$output")
            }
        }
    } catch (t: Throwable) {
        // 文件不存在、权限不足、被隐藏：都归到「这条路径不行」，继续试下一条。
        SuResult.Missing(t.message ?: "无法执行")
    }

    /** 根实现类型，只用于界面提示，不参与功能判断。 */
    fun implementation(): String = when {
        File("/data/adb/ksu").exists() -> "KernelSU"
        File("/data/adb/ap").exists() -> "APatch"
        File("/data/adb/magisk").exists() -> "Magisk"
        else -> rootImplementationByCommand()
    }

    /**
     * 隐藏 root 下上面几个目录可能都看不到，
     * 退而用 root 自己的命令问一句它是什么实现。
     */
    private fun rootImplementationByCommand(): String {
        cachedAvailability ?: return "未知"
        if (cachedAvailability != true) return "未知"
        return try {
            val process = ProcessBuilder("su", "-c", "which ksud || which magisk || which apd")
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(5, TimeUnit.SECONDS)
            val output = if (finished) {
                process.inputStream.bufferedReader().use { it.readText() }.trim()
            } else {
                process.destroyForcibly()
                ""
            }
            when {
                output.contains("ksud") -> "KernelSU"
                output.contains("magisk") -> "Magisk"
                output.contains("apd") -> "APatch"
                else -> "未知"
            }
        } catch (_: Throwable) {
            "未知"
        }
    }

    /**
     * 本应用是否已被特权白名单授予内录权限。
     * 只有被装进 priv-app 并列入 privapp-permissions 才会为 true。
     */
    fun hasPrivilegedAudioCapture(context: android.content.Context): Boolean = try {
        context.checkSelfPermission(CAPTURE_AUDIO_OUTPUT) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    /** 在 root 下执行命令，返回合并后的输出；失败返回 null。 */
    fun exec(command: String, timeoutSeconds: Long = 10): String? {
        for (su in suCandidates) {
            try {
                val process = ProcessBuilder(su, "-c", command)
                    .redirectErrorStream(true)
                    .start()
                val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    continue
                }
                if (process.exitValue() == 0) {
                    return process.inputStream.bufferedReader().use { it.readText() }
                }
            } catch (_: Throwable) {
                // 换下一个候选
            }
        }
        return null
    }

    /**
     * 启动一个长期运行的 root 子进程，标准输出交给调用方逐字节读取。
     * [RootPcmSource] 用它来收原始 PCM。
     */
    fun startProcess(command: String): Process? {
        for (su in suCandidates) {
            try {
                val process = ProcessBuilder(su, "-c", command)
                    .redirectErrorStream(false)
                    .start()
                // su 找不到时 shell 会立刻退出并打印错误，这种情况换下一个候选。
                if (process.isAlive) return process
                process.destroy()
            } catch (_: Throwable) {
                // 换下一个候选
            }
        }
        return null
    }

    /**
     * r_submix 内录能力的彻底诊断。
     *
     * REMOTE_SUBMIX 依赖 AudioFlinger 动态加载 `audio.r_submix.default.so`，
     * 但该模块在厂商 ROM 上常被裁剪。仅查几个固定路径容易误判，
     * 因此这里全盘搜索并顺带检查 audio policy 里是否还保留 submix 设备定义——
     * 若策略里还声明了 submix 而只有 .so 缺失，理论上补回 .so 就能恢复。
     */
    fun diagnoseRemoteSubmix(): SubmixDiagnosis {
        // 1) 全盘搜索 HAL 库，覆盖 odm/product/system_ext 与版本后缀名
        val found = RootShell.exec(
            "find /vendor /system /odm /product /system_ext -name '*r_submix*' 2>/dev/null",
            timeoutSeconds = 20,
        ).orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }

        // 2) audio policy 配置里是否还有 submix 设备声明
        val policy = RootShell.exec(
            "grep -ils submix /vendor/etc/*audio* /system/etc/*audio* /odm/etc/*audio* " +
                "2>/dev/null | head -5",
            timeoutSeconds = 15,
        ).orEmpty().trim()

        // 3) audioserver 是否在跑（HAL 只能由它加载）
        val audioServer = RootShell.exec("pidof audioserver", timeoutSeconds = 8)
            .orEmpty().trim()

        // 4) vendor 分区是否可读，判断搜索是否真的覆盖到了
        val vendorReadable = RootShell.exec("ls /vendor/lib64/hw 2>/dev/null | head -3")
            .orEmpty().isNotBlank()

        return SubmixDiagnosis(
            halLibraries = found,
            policyFiles = if (policy.isEmpty()) emptyList() else policy.lines(),
            audioServerRunning = audioServer.isNotEmpty(),
            vendorReadable = vendorReadable,
        )
    }

    /** r_submix 诊断结果。 */
    data class SubmixDiagnosis(
        val halLibraries: List<String>,
        val policyFiles: List<String>,
        val audioServerRunning: Boolean,
        val vendorReadable: Boolean,
    ) {
        val halPresent: Boolean get() = halLibraries.isNotEmpty()
        val policyMentionsSubmix: Boolean get() = policyFiles.isNotEmpty()

        fun summary(): String = buildString {
            appendLine(Lang.s("HAL 库："))
            if (halLibraries.isEmpty()) {
                appendLine("  " + Lang.s("未找到 audio.r_submix.default.so"))
            } else {
                halLibraries.forEach { appendLine("  $it") }
            }
            appendLine(
                Lang.f(
                    "audio policy 含 submix 定义：%s",
                    Lang.s(if (policyMentionsSubmix) "是" else "否"),
                ),
            )
            policyFiles.forEach { appendLine("  $it") }
            appendLine(
                Lang.f(
                    "audioserver 运行中：%s",
                    Lang.s(if (audioServerRunning) "是" else "否"),
                ),
            )
            appendLine(
                Lang.f(
                    "vendor 分区可读：%s",
                    Lang.s(if (vendorReadable) "是" else "否"),
                ),
            )
        }
    }

    /**
     * 本机是否带 r_submix 音频 HAL。
     *
     * REMOTE_SUBMIX 这个音源依赖 AudioFlinger 里的 `r_submix` 模块
     * （`audio.r_submix.default.so`）。AOSP 自带，但它本质是给 CTS 音频测试用的，
     * 很多厂商 ROM 直接把它裁掉了——裁掉之后无论什么权限都打不开 REMOTE_SUBMIX，
     * 报错往往还是没有 message 的空异常。
     * 用 root 查文件最准：应用进程自己的命名空间可能看不到 /vendor/lib64/hw。
     */
    fun hasRemoteSubmixHal(): Boolean {
        val command = "ls /vendor/lib64/hw/audio.r_submix.default.so " +
            "/vendor/lib/hw/audio.r_submix.default.so " +
            "/system/lib64/hw/audio.r_submix.default.so " +
            "/system/lib/hw/audio.r_submix.default.so " +
            "/odm/lib64/hw/audio.r_submix.default.so " +
            "/product/lib64/hw/audio.r_submix.default.so 2>/dev/null"
        val out = RootShell.exec(command, timeoutSeconds = 10)
        return !out.isNullOrBlank() && out.contains("r_submix")
    }

    /**
     * 以 root 身份把某个文件的内容流式读出。
     *
     * 用途：`screenrecord` 运行在 root 域，SELinux 通常禁止它直接写进应用私有目录
     * （/data/data/<pkg>/cache 等），因此录制先落到 /data/local/tmp，
     * 停录后由这里把字节流搬回应用自己的文件。应用写自己的文件永远没有权限问题。
     */
    fun openInputStream(command: String): java.io.InputStream? {
        val process = startProcess(command) ?: return null
        return process.inputStream
    }
}
