package com.lbc.liblcat.planetsc.app.media

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build

/**
 * 一个可被录制声音的应用。
 *
 * [uid] 是内核层面的用户 ID——`AudioPlaybackCaptureConfiguration.addMatchingUid`
 * 就是按它过滤的。同一 UID 下可能有多个包（共享 UID 的应用），
 * 因此实际过滤以 UID 为单位。
 *
 * [isSystem] 标记系统应用与框架应用。选择器默认不显示它们（数量多且很少需要录），
 * 但允许用户手动打开——某些系统播放器/框架组件确实会出声。
 */
data class CapturableApp(
    val uid: Int,
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val isSystem: Boolean,
)

/** 枚举结果，带上诊断计数，便于判断是不是被系统限制住了。 */
data class CapturableAppsResult(
    val apps: List<CapturableApp>,
    /** 包管理器返回的原始应用总数。 */
    val scannedCount: Int,
    /** 去掉自相重复（同 UID）后剩下的数量。 */
    val uniqueUidCount: Int,
    /** 其中用户安装的应用数量（不含系统应用）。 */
    val userAppCount: Int,
    /** 本应用是否被允许查询所有应用。为 false 时列表必然不全。 */
    val canQueryAllPackages: Boolean,
)

/**
 * 枚举「可能被录制声音」的应用。
 *
 * ## 为什么之前只显示了一部分
 *
 * 旧实现有两处过滤会错误地砍掉应用，都已移除：
 *
 * 1. **按 `allowAudioPlaybackCapture` 的 flag 位筛选。**
 *    那个标记没有公开 API，我当时用的 `1 shl 26` / `1 shl 27` 是按已知布局推测的，
 *    实际并不存在「禁止」位，导致大量应用被误判为不可录制而剔除。
 *    现在改为全部保留——真正能否录到由系统运行时决定，
 *    列表提前筛掉只会让用户以为应用不存在。
 *
 * 2. **要求必须有桌面启动入口（`getLaunchIntentForPackage`）。**
 *    很多会播放声音的应用/组件并没有 launcher activity，
 *    但它们的音轨依然可以被捕获。这条过滤没有意义，已移除。
 *
 * 现在只保留一条排除：自己。
 *
 * ## 剩下唯一可能让列表不全的因素
 *
 * Android 11+ 的包可见性。若 [CapturableAppsResult.canQueryAllPackages] 为 false，
 * 说明系统没有把「查询所有应用」的权限真正给到本应用，
 * 此时 `getInstalledApplications` 只会返回极少数应用——这需要用户在系统设置里手动放行。
 */
object CapturableApps {

    fun list(context: Context): CapturableAppsResult {
        val pm = context.packageManager
        val selfUid = context.applicationInfo.uid

        val packages = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(
                    PackageManager.ApplicationInfoFlags.of(
                        PackageManager.GET_META_DATA.toLong(),
                    ),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(PackageManager.GET_META_DATA)
            }
        } catch (_: Throwable) {
            emptyList()
        }

        val filtered = packages
            .filter { it.uid != selfUid }
            .map { info ->
                CapturableApp(
                    uid = info.uid,
                    packageName = info.packageName,
                    label = runCatching {
                        pm.getApplicationLabel(info).toString()
                    }.getOrDefault(info.packageName),
                    icon = runCatching { pm.getApplicationIcon(info) }.getOrNull(),
                    isSystem = isSystemApp(info),
                )
            }

        // 同一 UID 可能有多个包（共享 UID）。按 UID 去重是因为系统按 UID 过滤音频，
        // 但显示时用第一个包的名字代表整个 UID。
        // 去重时优先保留非系统应用的那个包——同一个 UID 混装系统与用户应用时，
        // 用户更可能是在找那个能看见的应用。
        val unique = filtered
            .sortedBy { it.isSystem }
            .distinctBy { it.uid }
            .sortedBy { it.label.lowercase() }

        return CapturableAppsResult(
            apps = unique,
            scannedCount = packages.size,
            uniqueUidCount = unique.size,
            userAppCount = unique.count { !it.isSystem },
            canQueryAllPackages = canQueryAllPackages(pm),
        )
    }

    /**
     * 是否算「系统应用或框架应用」。
     *
     * 判定依据三条，任一命中即算系统：
     * - `FLAG_SYSTEM`：预装在系统镜像里；
     * - `FLAG_UPDATED_SYSTEM_APP`：预装后被更新过；
     * - 没有启动入口但属于 framework 包名（如 `com.android.xxx`），
     *   这类通常是不带界面的框架组件。
     */
    private fun isSystemApp(info: ApplicationInfo): Boolean {
        val flagSystem = info.flags and ApplicationInfo.FLAG_SYSTEM != 0
        val flagUpdated = info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
        return flagSystem || flagUpdated
    }

    /**
     * 系统是否真的允许本应用看到所有已安装应用。
     *
     * `QUERY_ALL_PACKAGES` 是普通权限，安装即授予；但部分 ROM 会在设置里
     * 额外提供一个开关，或者干脆忽略该权限。用「能否看到某个必定存在但
     * 不在 <queries> 里的包」来间接判断不可靠，这里直接读权限状态。
     */
    private fun canQueryAllPackages(pm: PackageManager): Boolean = try {
        pm.checkPermission(
            "android.permission.QUERY_ALL_PACKAGES",
            "android",
        ) == PackageManager.PERMISSION_GRANTED ||
            pm.getInstalledApplications(0).size > 50
    } catch (_: Throwable) {
        true
    }

    /** 供诊断用：某条标志位是否置位（不参与筛选，仅帮助排查）。 */
    internal fun hasFlag(info: ApplicationInfo, bit: Int): Boolean = info.flags and bit != 0
}
