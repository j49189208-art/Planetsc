package com.planetsc.app.service

import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.planetsc.app.util.AppLog

/**
 * 常驻悬浮控制条。
 *
 * 两种模式：
 * - **待机**（[Mode.IDLE]）：只显示一个红色录制键。点它请求开始录制。
 * - **录制中**（[Mode.RECORDING]）：显示计时 + 暂停/继续 + 停止。
 *
 * 为什么待机模式也要常驻：用户希望切到任何应用都能随手开始/停止，
 * 而不是必须先回到 App 点录制。常驻悬浮球是这个交互的前提。
 *
 * ## 「开始」为什么必须经过一次系统弹窗
 *
 * Android 14+ 的 MediaProjection 授权 token 是**一次会话一次性**的，
 * 不能缓存复用，服务侧无法凭空发起录屏。所以点开始只能跳到 Activity
 * 走系统授权流程。这不是实现取舍，是平台强制。
 *
 * ## 实现用原生 View 而非 Compose
 *
 * 悬浮窗需要自己挂 WindowManager，没有 Activity/ComposeView 的生命周期。
 * 用 Compose 得额外搭 LifecycleOwner + SavedStateRegistry，
 * 为三个按钮的控件不划算。
 */
class OverlayControls(
    private val context: Context,
    /** 待机态点录制键时调用。 */
    private val onStartRequest: () -> Unit,
    private val onPauseToggle: () -> Unit,
    private val onStop: () -> Unit,
) {

    enum class Mode { IDLE, RECORDING, PAUSED }

    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var root: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null

    private var pauseIcon: ImageView? = null
    private var stopIcon: ImageView? = null
    private var recordIcon: ImageView? = null
    private var timerText: TextView? = null
    private var barHeight = 0

    private var mode = Mode.IDLE
    private var paused = false

    /** 当前位置（窗口坐标），用于恢复上次拖到的位置。 */
    private var lastX = 24
    private var lastY = 160

    val isShowing: Boolean get() = root != null

    fun canShow(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        Settings.canDrawOverlays(context)
    } else {
        true
    }

    fun requestPermission() {
        if (canShow()) return
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:" + context.packageName),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    fun show() {
        if (root != null) return
        if (!canShow()) {
            AppLog.w(TAG, "无悬浮窗权限，跳过显示")
            return
        }

        val density = context.resources.displayMetrics.density
        barHeight = (44 * density).toInt()
        loadPosition()
        val initialX = lastX
        val initialY = lastY

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(barHeight / 8, 0, barHeight / 8, 0)
            background = GradientDrawable().apply {
                cornerRadius = barHeight / 2f
                setColor(0xE6202530.toInt())
                setStroke((1 * density).toInt(), 0x40FFFFFF)
            }
        }

        // 计时（待机态隐藏）
        timerText = TextView(context).apply {
            text = "00:00"
            setTextColor(Color.WHITE)
            textSize = 13f
            visibility = View.GONE
            setPadding(0, 0, (6 * density).toInt(), 0)
        }
        bar.addView(timerText)

        // 待机态：录制键
        recordIcon = ImageView(context).apply {
            setImageDrawable(IconPainter.record(Color.parseColor("#FF3B5C")))
            setPadding(barHeight / 6, barHeight / 6, barHeight / 6, barHeight / 6)
            makeDraggable { if (mode == Mode.IDLE) onStartRequest() }
        }
        bar.addView(recordIcon, LinearLayout.LayoutParams(barHeight, barHeight))

        // 录制态：暂停/继续
        pauseIcon = ImageView(context).apply {
            setImageDrawable(IconPainter.pause(Color.WHITE))
            setPadding(barHeight / 6, barHeight / 6, barHeight / 6, barHeight / 6)
            visibility = View.GONE
            makeDraggable {
                if (mode == Mode.IDLE) return@makeDraggable
                paused = !paused
                setPaused(paused)
                onPauseToggle()
            }
        }
        bar.addView(pauseIcon, LinearLayout.LayoutParams(barHeight, barHeight))

        // 录制态：停止
        stopIcon = ImageView(context).apply {
            setImageDrawable(IconPainter.stop(Color.parseColor("#FF3B5C")))
            setPadding(barHeight / 6, barHeight / 6, barHeight / 6, barHeight / 6)
            visibility = View.GONE
            makeDraggable { if (mode != Mode.IDLE) onStop() }
        }
        bar.addView(stopIcon, LinearLayout.LayoutParams(barHeight, barHeight))

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            // 不可获得焦点，否则会抢走输入法/游戏手柄的焦点。
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // 先按屏幕范围钳一次：上次保存的位置可能来自横屏（x=1292），
            // 竖屏时屏幕只有 720 宽，悬浮条就被画在屏幕外面，日志里"已显示"
            // 但用户什么都看不到。
            val (sx, sy) = clampInto(initialX, initialY, barHeight, barHeight)
            x = sx
            y = sy
        }

        runCatching {
            windowManager.addView(bar, lp)
            root = bar
            params = lp
            // 容器本身也挂拖动，这样按钮之间的间隙、计时文字区域同样能拖。
            bar.makeDraggable(null)
            applyMode()
            val (sw, sh) = screenSize()
            AppLog.d(
                TAG,
                "悬浮条已显示（待机态） loc=(${lp.x},${lp.y}) 屏幕 ${sw}x$sh",
            )
            // 视图量出真实宽度后再钳一次（悬浮条宽度取决于当前模式）。
            bar.post { reclamp() }
            runCatching { context.registerComponentCallbacks(configCallbacks) }
        }.onFailure {
            AppLog.e(TAG, "悬浮条添加失败", it)
        }
    }

    /** 屏幕旋转等配置变化时把悬浮条重新拉回可见范围。 */
    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            root?.post { reclamp() }
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {}
    }

    /** 当前屏幕宽高（像素）。取不到就用 displayMetrics 兜底。 */
    private fun screenSize(): Pair<Int, Int> = runCatching {
        val bounds = windowManager.currentWindowMetrics.bounds
        bounds.width() to bounds.height()
    }.getOrElse {
        val dm = context.resources.displayMetrics
        dm.widthPixels to dm.heightPixels
    }

    /** 把坐标钳进屏幕内，保证悬浮条整个可见。 */
    private fun clampInto(x: Int, y: Int, viewW: Int, viewH: Int): Pair<Int, Int> {
        val (sw, sh) = screenSize()
        val maxX = (sw - viewW).coerceAtLeast(0)
        val maxY = (sh - viewH).coerceAtLeast(0)
        return x.coerceIn(0, maxX) to y.coerceIn(0, maxY)
    }

    /** 把当前悬浮条位置拉回屏幕内，并写回保存值。 */
    private fun reclamp() {
        val view = root ?: return
        val lp = params ?: return
        val w = view.width.takeIf { it > 0 } ?: barHeight
        val h = view.height.takeIf { it > 0 } ?: barHeight
        val (nx, ny) = clampInto(lp.x, lp.y, w, h)
        if (nx == lp.x && ny == lp.y) return
        val (sw, sh) = screenSize()
        AppLog.w(
            TAG,
            "悬浮条位置越界 (${lp.x},${lp.y}) → ($nx,$ny)（屏幕 ${sw}x$sh）",
        )
        lp.x = nx
        lp.y = ny
        runCatching { windowManager.updateViewLayout(view, lp) }
        savePosition(nx, ny)
    }

    /**
     * 让某个 View 既能拖动悬浮条，又能在「点击」时触发 [onClick]。
     *
     * 为什么不能只在外层容器上设 OnTouchListener：
     * 内部的 ImageView 设了 OnClickListener 后会消费 ACTION_DOWN，
     * 父容器收不到触摸事件，等于拖不动。待机态只有一个按钮占满整条，
     * 表现就是「完全无法拖动」。
     *
     * 因此每个子 View 各自处理触摸，用位移阈值区分点击与拖动：
     * 抬起时若从未超过阈值 → 视为点击；超过过 → 视为拖动，不触发点击。
     *
     * [onClick] 传 null 表示该 View 只负责拖动（容器用）。
     */
    private fun View.makeDraggable(onClick: (() -> Unit)?) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        this.setOnTouchListener { _, event ->
            val lp = params ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    // 返回 true 才能持续收到后续 MOVE/UP。
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (dx * dx + dy * dy) > TOUCH_SLOP_PX * TOUCH_SLOP_PX) {
                        dragging = true
                    }
                    if (dragging) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        val rootView = root
                        if (rootView != null) {
                            runCatching { windowManager.updateViewLayout(rootView, lp) }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragging && onClick != null) onClick()
                    if (dragging) {
                        // 松手后先钳回屏幕内（FLAG_LAYOUT_NO_LIMITS 允许拖到屏幕外，
                        // 拖出去就容易再也找不回来），再保存位置。
                        reclamp()
                        val cur = params
                        if (cur != null) savePosition(cur.x, cur.y)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        reclamp()
                        val cur = params
                        if (cur != null) savePosition(cur.x, cur.y)
                    }
                    dragging = false
                    true
                }

                else -> false
            }
        }
    }

    /** 记住位置，下次显示时回到同一处。 */
    private fun savePosition(x: Int, y: Int) {
        lastX = x
        lastY = y
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_X, x)
                .putInt(KEY_Y, y)
                .apply()
        }
    }

    private fun loadPosition() {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        lastX = prefs.getInt(KEY_X, 24)
        lastY = prefs.getInt(KEY_Y, 160)
    }

    fun hide() {
        val view = root ?: return
        runCatching { context.unregisterComponentCallbacks(configCallbacks) }
        runCatching { windowManager.removeView(view) }
        root = null
        params = null
        pauseIcon = null
        stopIcon = null
        recordIcon = null
        timerText = null
        mode = Mode.IDLE
        paused = false
    }

    /** 切换模式并重排按钮可见性。 */
    fun setMode(newMode: Mode) {
        if (mode == newMode) return
        mode = newMode
        paused = newMode == Mode.PAUSED
        applyMode()
        AppLog.d(TAG, "悬浮条模式 → $newMode")
    }

    private fun applyMode() {
        val idle = mode == Mode.IDLE
        recordIcon?.visibility = if (idle) View.VISIBLE else View.GONE
        stopIcon?.visibility = if (idle) View.GONE else View.VISIBLE
        pauseIcon?.visibility = if (idle) View.GONE else View.VISIBLE
        timerText?.visibility = if (idle) View.GONE else View.VISIBLE
        pauseIcon?.setImageDrawable(
            if (paused) IconPainter.play(Color.WHITE) else IconPainter.pause(Color.WHITE),
        )
        timerText?.setTextColor(if (paused) 0xFFFFC107.toInt() else Color.WHITE)
    }

    fun setPaused(value: Boolean) {
        paused = value
        if (mode == Mode.IDLE) return
        pauseIcon?.setImageDrawable(
            if (value) IconPainter.play(Color.WHITE) else IconPainter.pause(Color.WHITE),
        )
        timerText?.setTextColor(if (value) 0xFFFFC107.toInt() else Color.WHITE)
    }

    fun setTimer(text: String) {
        timerText?.text = text
    }

    private companion object {
        const val TAG = "Overlay"

        const val PREFS = "overlay_pos"
        const val KEY_X = "x"
        const val KEY_Y = "y"

        /** 判定「开始拖动」的位移阈值，单位像素。低于它视为点击。 */
        const val TOUCH_SLOP_PX = 12f
    }
}

/**
 * 用 Canvas 画几个小图标，避免为悬浮条再引入 vector 资源。
 * 尺寸固定，按 Drawable 边界等比绘制。
 */
private object IconPainter {

    fun pause(color: Int): android.graphics.drawable.Drawable =
        object : android.graphics.drawable.Drawable() {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                .apply { this.color = color }

            override fun draw(canvas: android.graphics.Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val barW = w * 0.18f
                canvas.drawRoundRect(
                    w * 0.24f, h * 0.22f, w * 0.24f + barW, h * 0.78f,
                    barW / 2, barW / 2, paint,
                )
                canvas.drawRoundRect(
                    w * 0.58f, h * 0.22f, w * 0.58f + barW, h * 0.78f,
                    barW / 2, barW / 2, paint,
                )
            }

            override fun setAlpha(alpha: Int) {
                paint.alpha = alpha
            }

            override fun setColorFilter(cf: android.graphics.ColorFilter?) {
                paint.colorFilter = cf
            }

            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
        }

    fun play(color: Int): android.graphics.drawable.Drawable =
        object : android.graphics.drawable.Drawable() {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                .apply { this.color = color; style = android.graphics.Paint.Style.FILL }
            private val path = android.graphics.Path()

            override fun draw(canvas: android.graphics.Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                path.reset()
                path.moveTo(w * 0.30f, h * 0.20f)
                path.lineTo(w * 0.78f, h * 0.50f)
                path.lineTo(w * 0.30f, h * 0.80f)
                path.close()
                canvas.drawPath(path, paint)
            }

            override fun setAlpha(alpha: Int) {
                paint.alpha = alpha
            }

            override fun setColorFilter(cf: android.graphics.ColorFilter?) {
                paint.colorFilter = cf
            }

            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
        }

    fun stop(color: Int): android.graphics.drawable.Drawable =
        object : android.graphics.drawable.Drawable() {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                .apply { this.color = color; style = android.graphics.Paint.Style.FILL }

            override fun draw(canvas: android.graphics.Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val r = w * 0.14f
                canvas.drawRoundRect(
                    w * 0.24f, h * 0.24f, w * 0.76f, h * 0.76f,
                    r, r, paint,
                )
            }

            override fun setAlpha(alpha: Int) {
                paint.alpha = alpha
            }

            override fun setColorFilter(cf: android.graphics.ColorFilter?) {
                paint.colorFilter = cf
            }

            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
        }

    /** 待机态的录制键：一个实心圆。 */
    fun record(color: Int): android.graphics.drawable.Drawable =
        object : android.graphics.drawable.Drawable() {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                .apply { this.color = color; style = android.graphics.Paint.Style.FILL }

            override fun draw(canvas: android.graphics.Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                canvas.drawCircle(w / 2f, h / 2f, minOf(w, h) * 0.30f, paint)
            }

            override fun setAlpha(alpha: Int) {
                paint.alpha = alpha
            }

            override fun setColorFilter(cf: android.graphics.ColorFilter?) {
                paint.colorFilter = cf
            }

            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
        }
}
