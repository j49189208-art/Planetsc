package com.lbc.liblcat.planetsc.app

import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.lbc.liblcat.planetsc.app.i18n.Lang
import com.lbc.liblcat.planetsc.app.service.RecordController
import com.lbc.liblcat.planetsc.app.service.RecordService
import com.lbc.liblcat.planetsc.app.util.AppLog

/**
 * 从悬浮条发起录制授权用的透明 Activity。
 *
 * ## 为什么需要它
 *
 * 悬浮条上点「开始」时，不能直接启动录制服务——Android 14+ 的
 * MediaProjection 授权 token 是一次会话一次性的，必须先由 Activity
 * 弹出系统授权框拿到新 token。
 *
 * 用一个无界面 Activity 承载这次弹窗，用户确认后立刻启动服务并自行关闭。
 * 这样体验上是：在任何应用里点悬浮球 → 弹一次系统授权 → 直接开始录制，
 * 不需要切换到本应用。
 *
 * ## 为什么是透明主题
 *
 * 用户此时可能正停留在别的应用里，弹出全屏的黑色界面会很突兀。
 * 用 `Theme.Translucent.NoTitleBar` 让授权框浮在原有界面之上。
 */
class RecordStartActivity : ComponentActivity() {

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data: Intent? = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            AppLog.d(TAG, "授权成功，启动录制服务")
            runCatching {
                startForegroundService(
                    RecordService.startIntent(this, result.resultCode, data),
                )
            }.onFailure {
                AppLog.e(TAG, "启动录制服务失败", it)
                RecordController.update {
                    it.copy(message = Lang.f("启动录制失败：%s", it.message), isError = true)
                }
            }
        } else {
            AppLog.d(TAG, "用户取消了录制授权")
        }
        finish()
        // 无过渡动画，避免从悬浮条返回时闪一下。
        overridePendingTransition(0, 0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 悬浮条发起的授权流程可能在本进程首次启动时进入这里，先加载语言包。
        Lang.init(this)
        if (savedInstanceState != null) {
            // 屏幕旋转等导致重建时不重复申请，直接退出。
            finish()
            return
        }
        AppLog.d(TAG, "透明授权界面启动")
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        runCatching {
            captureLauncher.launch(manager.createScreenCaptureIntent())
        }.onFailure {
            AppLog.e(TAG, "无法打开录屏授权", it)
            finish()
        }
    }

    private companion object {
        const val TAG = "StartActivity"
    }
}
