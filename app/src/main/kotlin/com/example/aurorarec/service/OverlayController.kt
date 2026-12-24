package com.lbc.liblcat.planetsc.app.service

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.lbc.liblcat.planetsc.app.RecordStartActivity
import com.lbc.liblcat.planetsc.app.util.AppLog

/**
 * 悬浮控制条的进程级单例。
 *
 * 为什么需要单例：悬浮条要同时被两处操作——
 * - [com.lbc.liblcat.planetsc.app.MainActivity] 负责在进 App 时显示它（待机态）；
 * - [RecordService] 负责录制开始/暂停/停止时切换它的模式。
 * 两处必须作用于**同一个** WindowManager 视图，否则会出现两个悬浮球。
 *
 * 生命周期跟随进程，`mainHandler` 上的定时刷新也在 [detach] 时清掉。
 */
object OverlayController {

    private const val TAG = "OverlayCtl"

    private var controls: OverlayControls? = null

    /** 悬浮条是否正在显示。 */
    val isShowing: Boolean get() = controls?.isShowing == true

    fun canShow(context: Context): Boolean = if (android.os.Build.VERSION.SDK_INT >= 23) {
        Settings.canDrawOverlays(context)
    } else {
        true
    }

    /**
     * 确保悬浮条已显示。已在显示则复用。
     *
     * 这里刻意允许「待机态常驻」：用户希望在任何应用里都能随手开始录制，
     * 所以进 App 就挂出来，而不是等点了录制才出现。
     */
    fun attach(context: Context) {
        if (controls?.isShowing == true) return
        if (!canShow(context)) {
            AppLog.w(TAG, "未授予悬浮窗权限，不显示悬浮条")
            return
        }
        val created = OverlayControls(
            context = context.applicationContext,
            onStartRequest = {
                AppLog.d(TAG, "悬浮条请求开始录制")
                // 服务侧无法自行发起录屏（MediaProjection token 一次性），
                // 只能拉起透明 Activity 去弹系统授权框。
                runCatching {
                    context.applicationContext.startActivity(
                        Intent(context.applicationContext, RecordStartActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }.onFailure { AppLog.e(TAG, "启动授权界面失败", it) }
            },
            onPauseToggle = {
                val paused = RecordController.state.value.phase == RecordPhase.PAUSED
                // 用 startForegroundService：本项目 minSdk 30，后台 startService
                // 会被系统拒绝（IllegalStateException），而录屏本来就带前台服务，
                // 这条路径必定合法。
                runCatching {
                    context.applicationContext.startForegroundService(
                        Intent(context.applicationContext, RecordService::class.java)
                            .setAction(
                                if (paused) RecordService.ACTION_RESUME
                                else RecordService.ACTION_PAUSE,
                            ),
                    )
                }.onFailure { AppLog.e(TAG, "悬浮条切换暂停失败", it) }
            },
            onStop = {
                runCatching {
                    context.applicationContext.startForegroundService(
                        Intent(context.applicationContext, RecordService::class.java)
                            .setAction(RecordService.ACTION_STOP),
                    )
                }.onFailure { AppLog.e(TAG, "悬浮条停止录制失败", it) }
            },
            onDismissed = {
                // 拖拽关闭只是本次会话的临时收起：这里**不写任何偏好**，
                // 所以下一次进 App（MainActivity 的 attach）或开始录制
                // （RecordService 的 attach）悬浮条都会自动重新显示。
                AppLog.d(TAG, "悬浮条已被用户拖入关闭区收起，下次进入应用会自动再显示")
                controls = null
            },
        )
        created.show()
        controls = created
        AppLog.d(TAG, "悬浮条已挂出（待机态）")
    }

    /** 录制开始后切到录制模式。 */
    fun onRecordingStarted() {
        controls?.setMode(OverlayControls.Mode.RECORDING)
    }

    fun setPaused(paused: Boolean) {
        controls?.setMode(
            if (paused) OverlayControls.Mode.PAUSED else OverlayControls.Mode.RECORDING,
        )
    }

    /** 录制结束后回到待机态（不是隐藏——用户仍要能随手开始下一段）。 */
    fun onRecordingStopped() {
        controls?.setMode(OverlayControls.Mode.IDLE)
        controls?.setTimer("00:00")
    }

    fun setTimer(text: String) {
        controls?.setTimer(text)
    }

    /** 彻底移除悬浮条。仅在用户主动关闭或权限被收回时调用。 */
    fun detach() {
        controls?.hide()
        controls = null
    }
}
