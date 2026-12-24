package com.lbc.liblcat.planetsc.app.service

import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lbc.liblcat.planetsc.app.util.AppLog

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
    /**
     * 用户把悬浮条拖进底部关闭区、成功收起时调用。
     *
     * 这里**只通知、不落盘任何「关闭」偏好**：拖拽关闭是本次会话的临时操作，
     * 下次进入 App（onResume 的 attach）或下次开始录制（RecordService 的 attach）
     * 悬浮条仍然会自动出现。所以控制器收到后只需要记日志、清掉引用。
     */
    private val onDismissed: () -> Unit = {},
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

    // ---- 拖拽关闭 ----
    /** 拖动时才挂出的「拖到这里关闭」圆区；不拖动时不占窗口。 */
    private var dismissZone: DismissZoneView? = null
    private var zoneCx = 0
    private var zoneCy = 0
    private var zoneRadius = 0
    /** 悬浮条当前是否压在关闭区上（决定松手时收起还是放回原处）。 */
    private var hoveringDismiss = false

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
        // 首次显示（没存过位置）摆到右边缘、屏幕中线偏下：既贴边不挡内容，
        // 又在拇指够得到的区域。x 传屏幕宽度，后面的 clampInto 会把它拉到右边缘。
        val (screenW, screenH) = screenSize()
        val initialX = if (lastX < 0) screenW else lastX
        val initialY = if (lastY < 0) (screenH * 0.55f).toInt() else lastY

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(barHeight / 8, 0, barHeight / 8, 0)
            background = GradientDrawable().apply {
                cornerRadius = barHeight / 2f
                // 和 App 内一致的深空蓝 + 星青色细边
                setColor(0xE6111A2B.toInt())
                setStroke((1 * density).toInt(), 0x556FD3FF.toInt())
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
            overlayWindowType(),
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

    /** 悬浮窗类型。API 26 起必须用 APPLICATION_OVERLAY，否则 addView 直接抛异常。 */
    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    // ------------------------------------------------------------ 拖拽关闭

    /**
     * 拖动开始时把「松手就关闭」的圆区挂到屏幕底部中间。
     *
     * 为什么是**第二个窗口**而不是在悬浮条里塞一个关闭按钮：关闭目标要固定在
     * 屏幕底部不动，而悬浮条本身是被拖着走的；同一个窗口里做不到。
     *
     * 这个窗口必须是 FLAG_NOT_TOUCHABLE，否则它会吃掉手指事件，
     * 拖动中的 move/up 就断在圆区上了。
     *
     * 只在 [Mode.IDLE] 挂出：录制中收起悬浮条，用户就失去了停止按钮，
     * 而没有入口关闭它，只能等回到 App。待机态收起无此风险。
     */
    private fun showDismissZone() {
        if (mode != Mode.IDLE) return
        if (dismissZone != null) return
        val d = context.resources.displayMetrics.density
        val size = (DISMISS_ZONE_DP * d).toInt()
        val (sw, sh) = screenSize()
        // 圆心水平居中，圆的下缘离屏幕底部 DISMISS_ZONE_BOTTOM_DP，避开手势导航条。
        val cx = sw / 2
        val cy = sh - (DISMISS_ZONE_BOTTOM_DP * d).toInt() - size / 2
        val view = DismissZoneView(context)
        val lp = WindowManager.LayoutParams(
            size,
            size,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = cx - size / 2
            y = cy - size / 2
        }
        runCatching {
            windowManager.addView(view, lp)
            dismissZone = view
            zoneCx = cx
            zoneCy = cy
            zoneRadius = size / 2
            hoveringDismiss = false
        }.onFailure { AppLog.e(TAG, "关闭区添加失败", it) }
    }

    /** 拖动结束（松手/取消）后把关闭区摘掉，不留常驻窗口。 */
    private fun hideDismissZone() {
        hoveringDismiss = false
        val zone = dismissZone ?: return
        dismissZone = null
        runCatching { windowManager.removeView(zone) }
    }

    /**
     * 按悬浮条当前位置判断有没有压在关闭区上。
     *
     * 用「关闭区圆心到悬浮条矩形的最近距离 ≤ 圆半径」判定，
     * 也就是只要两个图形有接触就算命中，比要求圆心落进圆里宽松得多——
     * 手指拖着一根长条时很难精确对准一个小圆。
     */
    private fun updateDismissHover(lp: WindowManager.LayoutParams) {
        if (dismissZone == null) return
        val view = root ?: return
        val w = view.width.takeIf { it > 0 } ?: barHeight
        val h = view.height.takeIf { it > 0 } ?: barHeight
        val nearestX = zoneCx.coerceIn(lp.x, lp.x + w)
        val nearestY = zoneCy.coerceIn(lp.y, lp.y + h)
        val dx = (zoneCx - nearestX).toFloat()
        val dy = (zoneCy - nearestY).toFloat()
        val r = zoneRadius.toFloat()
        setHovering(dx * dx + dy * dy <= r * r)
    }

    private fun setHovering(hit: Boolean) {
        if (hoveringDismiss == hit) return
        hoveringDismiss = hit
        dismissZone?.active = hit
        if (hit) {
            // 命中给一次震动反馈：松手前就能确认「现在放开是会关掉的」。
            runCatching {
                root?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        }
    }

    /** 松手落在关闭区：收起悬浮条。不写任何持久化偏好，下次照常自动显示。 */
    private fun dismissByUser() {
        AppLog.d(
            TAG,
            "悬浮条被拖入关闭区收起；未写入关闭偏好，回到 App 或开始录制时会重新显示",
        )
        hideDismissZone()
        onDismissed()
        hide()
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
                        // 一旦确认是拖动（而不是点击），就把关闭区亮出来。
                        showDismissZone()
                    }
                    if (dragging) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        val rootView = root
                        if (rootView != null) {
                            runCatching { windowManager.updateViewLayout(rootView, lp) }
                        }
                        updateDismissHover(lp)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragging && onClick != null) onClick()
                    if (dragging) {
                        if (hoveringDismiss) {
                            // 松手时压在关闭区上：直接收起，不再钳位置也不保存坐标。
                            dismissByUser()
                            dragging = false
                            return@setOnTouchListener true
                        }
                        hideDismissZone()
                        // 松手后先钳回屏幕内（FLAG_LAYOUT_NO_LIMITS 允许拖到屏幕外，
                        // 拖出去就容易再也找不回来），再保存位置。
                        reclamp()
                        val cur = params
                        if (cur != null) savePosition(cur.x, cur.y)
                        // 再贴到最近的左右边缘：悬浮球停在屏幕中间会一直挡住内容。
                        snapToEdge()
                    }
                    dragging = false
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    hideDismissZone()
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
        // 没存过位置时不再用固定的 (24,160)：那个位置正好压在首页卡片的文字上。
        // -1 表示「还没摆过」，由 show() 按当前屏幕算一个贴右边缘的位置。
        lastX = prefs.getInt(KEY_X, -1)
        lastY = prefs.getInt(KEY_Y, -1)
    }

    /**
     * 松手后贴到最近的左右边缘。
     *
     * 悬浮球停在屏幕中间会一直压住内容，贴边是这类常驻控件的通行做法：
     * 横向只剩半个球宽占位，纵向位置完全由用户决定。
     */
    private fun snapToEdge() {
        val view = root ?: return
        val lp = params ?: return
        val w = view.width.takeIf { it > 0 } ?: barHeight
        val h = view.height.takeIf { it > 0 } ?: barHeight
        val (sw, _) = screenSize()
        val margin = (8 * context.resources.displayMetrics.density).toInt()
        val maxX = (sw - w).coerceAtLeast(0)
        val onLeftHalf = lp.x + w / 2 < sw / 2
        val targetX = if (onLeftHalf) margin else maxX - margin
        val (nx, ny) = clampInto(targetX.coerceIn(0, maxX), lp.y, w, h)
        if (nx == lp.x && ny == lp.y) return
        lp.x = nx
        lp.y = ny
        runCatching { windowManager.updateViewLayout(view, lp) }
        savePosition(nx, ny)
    }

    fun hide() {
        val view = root ?: return
        // 兜底：拖动中途被打断（权限被收回、服务被销毁）时关闭区可能还挂着。
        hideDismissZone()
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

        /** 拖拽关闭圆区的直径（dp）。 */
        const val DISMISS_ZONE_DP = 62f

        /** 关闭区下缘距屏幕底部的高度（dp），避开手势导航条。 */
        const val DISMISS_ZONE_BOTTOM_DP = 132f
    }
}

/**
 * 「拖到这里关闭」圆区。
 *
 * 自己用 Canvas 画，而不是叠一层 drawable + 图：命中时要整体变色，
 * 一个 View 里改两个颜色字段就够，不用换图。
 */
private class DismissZoneView(context: Context) : View(context) {

    /** 悬浮条压在圆区上时置 true，圆区由半透明深色变成醒目的红色。 */
    var active: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f

        fill.color = if (active) 0xFFFF3B5C.toInt() else 0x99191D24.toInt()
        canvas.drawCircle(cx, cy, r, fill)

        cross.color = if (active) Color.WHITE else 0xE6FFFFFF.toInt()
        cross.strokeWidth = r * 0.15f
        val arm = r * 0.34f
        canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, cross)
        canvas.drawLine(cx + arm, cy - arm, cx - arm, cy + arm, cross)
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

    /** 待机态的录制键：一颗带星环的迷你行星，红色代表录制。 */
    fun record(color: Int): android.graphics.drawable.Drawable =
        object : android.graphics.drawable.Drawable() {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                .apply { this.color = color; style = android.graphics.Paint.Style.FILL }
            private val ringPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                .apply {
                    this.color = 0xFF6FD3FF.toInt()
                    style = android.graphics.Paint.Style.STROKE
                    strokeCap = android.graphics.Paint.Cap.ROUND
                }
            private val starPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                .apply {
                    this.color = 0xFFFFD27D.toInt()
                    style = android.graphics.Paint.Style.FILL
                }
            private val highlightPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                .apply {
                    this.color = 0x55FFFFFF
                    style = android.graphics.Paint.Style.FILL
                }

            override fun draw(canvas: android.graphics.Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val cx = bounds.left + w / 2f
                val cy = bounds.top + h / 2f
                val r = minOf(w, h) * 0.24f
                // 行星本体 + 高光
                canvas.drawCircle(cx, cy, r, paint)
                canvas.drawCircle(cx - r * 0.32f, cy - r * 0.34f, r * 0.26f, highlightPaint)
                // 倾斜的星环
                canvas.save()
                canvas.rotate(-22f, cx, cy)
                ringPaint.strokeWidth = minOf(w, h) * 0.055f
                canvas.drawOval(
                    cx - r * 1.65f, cy - r * 0.56f,
                    cx + r * 1.65f, cy + r * 0.56f,
                    ringPaint,
                )
                canvas.restore()
                // 星环上的小卫星
                canvas.drawCircle(cx + r * 1.05f, cy - r * 0.72f, r * 0.18f, starPaint)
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
