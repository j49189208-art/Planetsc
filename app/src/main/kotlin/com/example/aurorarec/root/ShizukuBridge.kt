package com.lbc.liblcat.planetsc.app.root

import android.content.Context
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/**
 * Shizuku 状态与授权。
 *
 * 定位要说清楚：Shizuku 让本应用以 shell（uid 2000）身份调用系统 API，
 * 拿到的是 shell 的权限集合。它能省掉「重复弹授权框」，但**换不来内录**——
 * shell 没有 CAPTURE_AUDIO_OUTPUT，开不了 REMOTE_SUBMIX。
 * 所以本应用的内录能力由 root 提供，Shizuku 只作为免 root 的增强项。
 */
object ShizukuBridge {

    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val REQUEST_CODE = 0x51

    enum class Status {
        /** 没装 Shizuku。 */
        NOT_INSTALLED,

        /** 装了但服务没启动。 */
        NOT_RUNNING,

        /** 服务在跑，但本应用还没被授权。 */
        NO_PERMISSION,

        /** 已授权。 */
        GRANTED,
    }

    fun status(context: Context): Status = try {
        if (!isInstalled(context)) {
            Status.NOT_INSTALLED
        } else if (!Shizuku.pingBinder()) {
            Status.NOT_RUNNING
        } else if (Shizuku.isPreV11() || Shizuku.checkSelfPermission() ==
            PackageManager.PERMISSION_GRANTED
        ) {
            Status.GRANTED
        } else {
            Status.NO_PERMISSION
        }
    } catch (_: Throwable) {
        Status.NOT_INSTALLED
    }

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    } catch (_: Throwable) {
        false
    }

    /** 申请授权。结果通过 [addResultListener] 注册的回调送达。 */
    fun requestPermission(): Boolean = try {
        if (Shizuku.pingBinder() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
        ) {
            Shizuku.requestPermission(REQUEST_CODE)
            true
        } else {
            false
        }
    } catch (_: Throwable) {
        false
    }

    fun addResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
        try {
            Shizuku.addRequestPermissionResultListener(listener)
        } catch (_: Throwable) {
        }
    }

    fun removeResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
        try {
            Shizuku.removeRequestPermissionResultListener(listener)
        } catch (_: Throwable) {
        }
    }

    /** Shizuku 服务版本，用于界面显示。 */
    fun serverVersion(): Int = try {
        if (Shizuku.pingBinder()) Shizuku.getVersion() else 0
    } catch (_: Throwable) {
        0
    }
}
