package com.lbc.liblcat.planetsc.app.capture

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.view.Surface
import com.lbc.liblcat.planetsc.app.util.AppLog

/**
 * 把 VirtualDisplay 的画面合成到编码器的输入 Surface 上，支持旋转与等比适配。
 *
 * ## 解决什么问题
 *
 * `VirtualDisplay` 的宽高在创建时固定。若手机竖屏（720x1608）开始录制，
 * 中途某个应用转成横屏，系统会把 1608x720 的画面**等比缩小塞进 720x1608**，
 * 结果就是画面变成中间一条小横带——这是系统行为，无法靠改 API 参数避免。
 *
 * 这里的做法：让 VirtualDisplay 始终按**当前真实屏幕尺寸**创建，
 * 再通过 OpenGL 把内容按当前旋转角度画进固定尺寸的编码器 Surface。
 * 竖屏录制的成品固定为竖屏，内容永远铺满，不会出现黑边缩图。
 *
 * ## 为什么必须用 GL
 *
 * MediaCodec 的输入 Surface 尺寸在 configure 后不可更改，MP4 视频轨也不允许
 * 中途变分辨率。因此只能在「送进编码器之前」把画面重排，
 * 而这只有 GPU 能做（CPU 逐帧拷贝 1080p60 会直接掉帧）。
 */
class GlScreenCompositor(
    private val outputSurface: Surface,
    private val outputWidth: Int,
    private val outputHeight: Int,
) {

    /** VirtualDisplay 应当渲染到的 Surface。 */
    @Volatile
    var inputSurface: Surface? = null
        private set

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var program = 0
    private var textureId = 0
    private var surfaceTexture: SurfaceTexture? = null

    private var aPosition = 0
    private var aTexCoord = 0
    private var uMvp = 0
    private var uTexMatrix = 0

    /** 源画面（VirtualDisplay 尺寸）。 */
    @Volatile
    private var srcWidth = outputWidth

    @Volatile
    private var srcHeight = outputHeight

    /** 顺时针旋转角度：0 / 90 / 180 / 270。 */
    @Volatile
    private var rotationDegrees = 0

    @Volatile
    private var running = false
    private var thread: Thread? = null

    /** 保护 surfaceTexture / inputSurface 的替换，与渲染线程共享。 */
    private val surfaceLock = Any()

    /** 等待 VirtualDisplay 切换完成后才释放的旧资源。 */
    private var pendingSurface: Surface? = null
    private var pendingSt: SurfaceTexture? = null

    /** 新帧信号。用信号量而不是每帧新建 CountDownLatch，避免 60fps 下的对象分配。 */
    private val frameSignal = java.util.concurrent.Semaphore(0)

    /** SurfaceTexture 累计收到的新帧回调次数。用于定位"没有帧"的环节。 */
    private val framesAvailable = java.util.concurrent.atomic.AtomicLong(0)

    /** 帧回调专用 Looper 线程，保证 setOnFrameAvailableListener 必定被触发。 */
    private val frameCallbackThread = android.os.HandlerThread("planetsc-st").also {
        it.start()
    }
    private val frameCallbackHandler = android.os.Handler(frameCallbackThread.looper)

    private val mvp = FloatArray(16)
    private val texMatrix = FloatArray(16)

    /** 创建 EGL 环境与 SurfaceTexture，返回给 VirtualDisplay 用的 Surface。 */
    fun prepare(): Boolean {
        initEgl()
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            AppLog.e(TAG, "prepare 失败：EGL 窗口表面未创建")
            return false
        }

        // 关键：编译着色器、创建纹理之前必须让当前线程持有 EGL context。
        //
        // 之前这里漏了 makeCurrent，于是 buildProgram() 里所有 GL 调用
        // 都在"没有当前 context"的线程上执行，全部静默失败
        // （glCreateShader 返回 0），表现为"着色器编译失败"。
        // 而 eglMakeCurrent 只在渲染线程的 renderLoop 里调过，为时已晚。
        if (!makeCurrent()) {
            AppLog.e(TAG, "prepare 失败：主线程 makeCurrent 失败")
            return false
        }
        AppLog.d(TAG, "makeCurrent 完成，开始编译着色器")
        program = buildProgram()
        if (program == 0) {
            AppLog.e(TAG, "prepare 失败：着色器编译/链接失败")
            return false
        }
        val ids = IntArray(2)
        GLES20.glGenTextures(2, ids, 0)
        textureId = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_S,
            GLES20.GL_CLAMP_TO_EDGE,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_T,
            GLES20.GL_CLAMP_TO_EDGE,
        )

        val st = SurfaceTexture(textureId)
        st.setDefaultBufferSize(srcWidth, srcHeight)
        AppLog.d(TAG, "SurfaceTexture bufferSize=${srcWidth}x$srcHeight")
        // 用信号量通知渲染线程有新帧，避免每帧分配 CountDownLatch。
        // 同时计数，用于区分"VirtualDisplay 没往这里渲染"和"渲染线程取不到帧"。
        //
        // 显式指定一个带 Looper 的 Handler：单参数版本的
        // setOnFrameAvailableListener 依赖调用线程的 Looper，若创建线程没有
        // Looper 则回调永不触发，表现为"SurfaceTexture 一帧都收不到"。
        st.setOnFrameAvailableListener(
            {
                framesAvailable.incrementAndGet()
                frameSignal.release()
            },
            frameCallbackHandler,
        )
        surfaceTexture = st
        inputSurface = Surface(st)
        AppLog.d(
            TAG,
            "SurfaceTexture 已创建 bufferSize=${srcWidth}x$srcHeight " +
                "surfaceValid=${inputSurface?.isValid}",
        )

        aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
        uMvp = GLES20.glGetUniformLocation(program, "uMvp")
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
        AppLog.d(
            TAG,
            "prepare 成功：loc=$aPosition/$aTexCoord/$uMvp/$uTexMatrix " +
                "纹理=$textureId",
        )

        // 关键：主线程用完必须解绑 context。
        // 一个 EGL context 同一时刻只能被一个线程 current；主线程若不释放，
        // 渲染线程再 eglMakeCurrent 会返回 EGL_BAD_ACCESS (0x3002)，
        // 表现为"渲染线程无法绑定 EGL context，退出"，于是编码器永远收不到帧。
        releaseCurrent()
        return true
    }

    /** 解除当前线程与 EGL context 的绑定，让其它线程可以接管。 */
    private fun releaseCurrent() {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return
        val ok = EGL14.eglMakeCurrent(
            eglDisplay,
            EGL14.EGL_NO_SURFACE,
            EGL14.EGL_NO_SURFACE,
            EGL14.EGL_NO_CONTEXT,
        )
        if (!ok) {
            AppLog.w(
                TAG,
                "释放 context 失败 err=0x" + EGL14.eglGetError().toString(16),
            )
        } else {
            AppLog.d(TAG, "主线程已释放 EGL context")
        }
    }

    fun start() {
        if (running) return
        running = true
        thread = Thread(::renderLoop, "planetsc-gl").also { it.start() }
    }

    /**
     * 重建输入 Surface，返回新 Surface 供调用方交给 `VirtualDisplay.setSurface()`。
     *
     * 为什么必须换 Surface 而不是只改 bufferSize：
     * `setDefaultBufferSize` 对已被图形生产者绑定的 SurfaceTexture 并不可靠，
     * 多次修改会让缓冲区重分配与 `getTransformMatrix()` 的裁剪补偿不同步，
     * 表现就是「旋转是对的，但多转几次画面开始偏移」。
     *
     * 换一块全新的 SurfaceTexture（bufferSize 精确等于新尺寸）就没有这个历史包袱：
     * 生产者按新尺寸分配 buffer，transform 矩阵恒为单位矩阵，
     * MVP 里的缩放计算每次都是干净的。
     */
    /**
     * 创建新的输入 Surface，但**不释放旧的**。
     *
     * 调用方必须先执行 `VirtualDisplay.setSurface(newSurface)`，确认切换完成后
     * 再调 [releasePendingSurface] 释放旧资源。
     *
     * 为什么不能在这里就直接释放旧 Surface：
     * 此刻 `VirtualDisplay` 仍在往旧 Surface 上渲染，提前 release 会得到
     * 未定义行为——实测表现为 `updateTexImage` 抛 RuntimeException、画面黑帧。
     * 这解释了「横屏开始录制后画面异常」的一部分现象。
     */
    fun rebuildInputSurface(width: Int, height: Int, degrees: Int): Surface? {
        if (width <= 0 || height <= 0) return null
        synchronized(surfaceLock) {
            // 先建新的，一切就绪后再由调用方通知释放旧的。
            val st = SurfaceTexture(textureId)
            st.setDefaultBufferSize(width, height)
            st.setOnFrameAvailableListener(
                {
                    framesAvailable.incrementAndGet()
                    frameSignal.release()
                },
                frameCallbackHandler,
            )
            val surface = Surface(st)

            // 旧资源暂存，等 VirtualDisplay 切换完成后再释放。
            runCatching { pendingSt?.release() }
            pendingSt = surfaceTexture
            pendingSurface = inputSurface

            surfaceTexture = st
            inputSurface = surface

            srcWidth = width
            srcHeight = height
            rotationDegrees = ((degrees % 360) + 360) % 360
            debugDirty = true
            AppLog.d(TAG, "已建新 Surface: ${width}x$height rot=$rotationDegrees")
            return surface
        }
    }

    /** VirtualDisplay 已切换到新 Surface 后调用，安全释放旧资源。 */
    fun releasePendingSurface() {
        synchronized(surfaceLock) {
            runCatching { pendingSurface?.release() }
            pendingSurface = null
            runCatching { pendingSt?.release() }
            pendingSt = null
        }
    }

    /**
     * 更新源尺寸与旋转角。
     *
     * 只在**不换 Surface** 的场合使用（目前仅首次创建后同步一次）。
     * 旋转请走 [rebuildInputSurface]，避免在同一块 SurfaceTexture 上反复改尺寸。
     */
    fun updateSourceSize(width: Int, height: Int, degrees: Int) {
        if (width <= 0 || height <= 0) return
        val normalized = ((degrees % 360) + 360) % 360
        AppLog.d(
            TAG,
            "updateSourceSize ${width}x$height rot=$normalized " +
                "(was ${srcWidth}x$srcHeight rot=$rotationDegrees)",
        )
        srcWidth = width
        srcHeight = height
        rotationDegrees = normalized
        debugDirty = true
    }

    /** 仅首次创建时调用：把 buffer 设为初始屏幕尺寸。 */
    fun setInitialBufferSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        srcWidth = width
        srcHeight = height
        synchronized(surfaceLock) {
            surfaceTexture?.setDefaultBufferSize(width, height)
        }
        AppLog.d(TAG, "初始 bufferSize=${width}x$height")
    }

    fun stop() {
        running = false
        frameSignal.release()
        thread?.let { runCatching { it.join(1500) } }
        thread = null
        synchronized(surfaceLock) {
            runCatching { inputSurface?.release() }
            inputSurface = null
            runCatching { surfaceTexture?.release() }
            surfaceTexture = null
            runCatching { pendingSurface?.release() }
            pendingSurface = null
            runCatching { pendingSt?.release() }
            pendingSt = null
        }
        releaseEgl()
        if (program != 0) {
            runCatching { GLES20.glDeleteProgram(program) }
            program = 0
        }
        runCatching { frameCallbackThread.quitSafely() }
    }

    // ------------------------------------------------------------- 渲染循环

    private fun renderLoop() {
        AppLog.d(TAG, "渲染线程启动")
        if (!makeCurrent()) {
            AppLog.e(TAG, "渲染线程无法绑定 EGL context，退出")
            return
        }
        AppLog.d(TAG, "渲染线程 makeCurrent 成功")

        var received = 0L
        var drawn = 0L
        var swapFail = 0L
        var waitTimeouts = 0L
        val frame = FloatArray(16)

        while (running) {
            try {
                // 等待新帧；超时说明 VirtualDisplay 没有往这块 Surface 上渲染。
                if (!frameSignal.tryAcquire(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    waitTimeouts++
                    if (waitTimeouts == 1L || waitTimeouts % 10 == 0L) {
                        AppLog.w(
                            TAG,
                            "等待帧超时 ${waitTimeouts}次（received=$received " +
                                "framesAvailable=${framesAvailable.get()}）",
                        )
                    }
                    continue
                }
                received++
                val st = synchronized(surfaceLock) { surfaceTexture } ?: continue
                st.updateTexImage()
                val ts = st.timestamp
                st.getTransformMatrix(frame)

                drawFrame(frame)

                EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ts)
                if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                    swapFail++
                    if (swapFail <= 3L) {
                        AppLog.e(
                            TAG,
                            "eglSwapBuffers 失败 err=0x" +
                                EGL14.eglGetError().toString(16),
                        )
                    }
                } else {
                    drawn++
                }

                if (received == 1L || received % 120 == 0L) {
                    AppLog.d(
                        TAG,
                        "渲染进度 received=$received drawn=$drawn swapFail=$swapFail " +
                            "framesAvailable=${framesAvailable.get()}",
                    )
                }
            } catch (t: Throwable) {
                if (!running) break
                // 之前这里用 android.util.Log，应用内日志完全看不到，
                // 导致"编码器收不到帧"时毫无线索。改用 AppLog。
                AppLog.e(TAG, "渲染单帧失败", t)
            }
        }
        AppLog.d(TAG, "渲染线程退出 received=$received drawn=$drawn swapFail=$swapFail")
    }

    private fun drawFrame(texMatrixFromSurface: FloatArray) {
        GLES20.glViewport(0, 0, outputWidth, outputHeight)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        computeMvp()

        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

        System.arraycopy(texMatrixFromSurface, 0, texMatrix, 0, 16)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)

        GLES20.glEnableVertexAttribArray(aPosition)
        GLES20.glVertexAttribPointer(
            aPosition, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer,
        )
        GLES20.glEnableVertexAttribArray(aTexCoord)
        GLES20.glVertexAttribPointer(
            aTexCoord, 2, GLES20.GL_FLOAT, false, 0, texBuffer,
        )

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    /**
     * 构造 MVP。
     *
     * ## 顺序为什么至关重要
     *
     * `android.opengl.Matrix` 的方法是**后乘**：`mvp = mvp × arg`。
     * 顶点实际经过的变换是 `mvp × v`，因此最后一次乘的矩阵**最先**作用于顶点。
     *
     * 正确顺序必须是 `P × R × S`（投影 × 旋转 × 缩放），即代码里
     * 先写 P、再写 R、最后写 S。这样顶点经历的是 `S → R → P`：
     * 先放大到像素尺寸，再旋转，最后映射到 NDC。
     *
     * **旧代码写反了**：`S × R × P`，顶点先被 P 压成极小的 NDC 值，
     * 再旋转，最后被 S 放大。由于 P 是各向异性的（2/outW ≠ 2/outH），
     * 旋转会让形状在 NDC 空间里被扭曲。
     *
     * 但 `rot = 0` 时 S 与 P 都是对角矩阵，可交换，`S×P == P×S`，
     * 所以**竖屏开始（rot=0）碰巧正常，横屏开始（rot=90）就错**。
     * 这正好对应用户反馈的现象。
     */
    private fun computeMvp() {
        Matrix.setIdentityM(mvp, 0)

        val swap = rotationDegrees == 90 || rotationDegrees == 270
        // 旋转后的包围盒：90/270 度时宽高互换。
        val boxW = if (swap) srcHeight else srcWidth
        val boxH = if (swap) srcWidth else srcHeight

        // 等比**铺满**（center crop）：用「旋转后的包围盒」去比画布，取较大值，
        // 超出画布的部分由 glViewport 裁掉。
        //
        // 之前这里取 minOf（contain）：画面三等分缩小塞进画布，四周留黑边。
        // 选了 3:2 之类的画面比例时（例如竖屏 720x1608 → 画布 720x1080），
        // 源被缩到 482x1080、左右两大条黑边，正是用户说的「画面没有铺满」。
        // 画面比例这个功能本身定义就是"按比例裁切画布"，因此必须用 maxOf。
        val scale = maxOf(
            outputWidth.toFloat() / boxW,
            outputHeight.toFloat() / boxH,
        )

        // ① 投影：NDC 空间（最后作用于顶点）
        Matrix.scaleM(mvp, 0, 2f / outputWidth, 2f / outputHeight, 1f)
        // ② 旋转（绕中心）。
        // 取负：OpenGL 的 rotateM 正角度是逆时针，而屏幕旋转语义要求顺时针。
        Matrix.rotateM(mvp, 0, -rotationDegrees.toFloat(), 0f, 0f, 1f)
        // ③ 缩放：单位四边形（-0.5..0.5）→ 源画面像素尺寸（最先作用于顶点）
        Matrix.scaleM(mvp, 0, srcWidth * scale, srcHeight * scale, 1f)

        // 首次计算与旋转后各打一次，便于对照源/画布/旋转三者关系。
        if (debugDirty) {
            debugDirty = false
            val renderedW = boxW * scale
            val renderedH = boxH * scale
            AppLog.d(
                TAG,
                "MVP: 源 ${srcWidth}x$srcHeight rot=$rotationDegrees " +
                    "画布 ${outputWidth}x$outputHeight " +
                    "→ 渲染 ${renderedW.toInt()}x${renderedH.toInt()} " +
                    "scale=${"%.3f".format(scale)}",
            )
        }
    }

    /** 旋转或尺寸变化后置位，下一帧打印一次 MVP 参数。 */
    @Volatile
    private var debugDirty = true

    // ---------------------------------------------------------------- EGL

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
            AppLog.e(TAG, "eglGetDisplay 失败")
            return
        }
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            AppLog.e(TAG, "eglInitialize 失败 err=${EGL14.eglGetError()}")
            eglDisplay = EGL14.EGL_NO_DISPLAY
            return
        }
        AppLog.d(TAG, "EGL ${version[0]}.${version[1]} 已初始化")

        // 关键：必须带 EGL_RECORDABLE_ANDROID。
        // MediaCodec 的输入 Surface 只有在带这个属性的 EGLConfig 下才能创建
        // WindowSurface，否则 eglCreateWindowSurface 直接失败——
        // 这就是"GL 合成器初始化失败"最可能的原因。
        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(
                eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0,
            ) || numConfigs[0] == 0
        ) {
            AppLog.e(TAG, "eglChooseConfig 失败 err=${EGL14.eglGetError()}")
            // 退回不带 RECORDABLE 的配置再试一次：个别老驱动不认这个属性。
            val fallback = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_NONE,
            )
            if (!EGL14.eglChooseConfig(
                    eglDisplay, fallback, 0, configs, 0, 1, numConfigs, 0,
                ) || numConfigs[0] == 0
            ) {
                AppLog.e(TAG, "eglChooseConfig 回退也失败")
                return
            }
            AppLog.w(TAG, "使用不带 RECORDABLE 的 EGLConfig")
        }

        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
            EGL14.EGL_NONE,
        )
        eglContext = EGL14.eglCreateContext(
            eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0,
        )
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            AppLog.e(TAG, "eglCreateContext 失败 err=${EGL14.eglGetError()}")
            return
        }

        eglSurface = EGL14.eglCreateWindowSurface(
            eglDisplay, configs[0], outputSurface, intArrayOf(EGL14.EGL_NONE), 0,
        )
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            AppLog.e(
                TAG,
                "eglCreateWindowSurface 失败 err=${EGL14.eglGetError()} " +
                    "（编码器 Surface 尺寸 ${outputWidth}x$outputHeight）",
            )
        } else {
            AppLog.d(TAG, "EGL 窗口表面已创建 ${outputWidth}x$outputHeight")
        }
    }

    private fun makeCurrent(): Boolean {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
        if (eglSurface == EGL14.EGL_NO_SURFACE) return false
        val ok = EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        if (!ok) {
            AppLog.e(
                TAG,
                "eglMakeCurrent 失败 err=0x" + EGL14.eglGetError().toString(16),
            )
        }
        return ok
    }

    private fun releaseEgl() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT,
                )
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface)
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                }
                EGL14.eglTerminate(eglDisplay)
            }
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }

    private fun buildProgram(): Int {
        val vertex = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uMvp;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = uMvp * aPosition;
                vTexCoord = (uTexMatrix * aTexCoord).xy;
            }
        """.trimIndent()

        // 注意：`#extension` 必须是源码的第一个字符，前面连空行都不能有。
        // 用字符串拼接而不是 trimIndent，避免缩进处理引入前导空白导致编译失败。
        val fragment = "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "varying vec2 vTexCoord;\n" +
            "uniform samplerExternalOES uTexture;\n" +
            "void main() {\n" +
            "    gl_FragColor = texture2D(uTexture, vTexCoord);\n" +
            "}\n"

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertex) ?: return 0
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragment) ?: return 0
        val p = GLES20.glCreateProgram()
        if (p == 0) {
            AppLog.e(TAG, "glCreateProgram 返回 0")
            return 0
        }
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            AppLog.e(TAG, "着色器链接失败: ${GLES20.glGetProgramInfoLog(p)}")
            GLES20.glDeleteProgram(p)
            return 0
        }
        // 片元着色器的 samplerExternalOES 需要显式绑到 0 号纹理单元。
        GLES20.glUseProgram(p)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        return p
    }

    private fun compileShader(type: Int, source: String): Int? {
        val shader = GLES20.glCreateShader(type)
        if (shader == 0) {
            AppLog.e(
                TAG,
                "glCreateShader 返回 0（type=$type），" +
                    "最常见原因是当前线程没有 EGL context",
            )
            return null
        }
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            AppLog.e(TAG, "着色器编译失败 type=$type: $log")
            // 把源码首行也打出来，便于对照是哪一行有问题。
            val firstLine = source.lineSequence().firstOrNull().orEmpty()
            AppLog.e(TAG, "源码首行：$firstLine")
            GLES20.glDeleteShader(shader)
            return null
        }
        return shader
    }

    private companion object {
        const val TAG = "GL"

        /**
         * EGL_RECORDABLE_ANDROID 的值。
         * `EGL14` 没有导出这个常量（它来自 EGL_ANDROID_recordable 扩展），
         * 但 MediaCodec 的输入 Surface 必须用它才能创建 WindowSurface。
         */
        const val EGL_RECORDABLE_ANDROID = 0x3142

        /** 单位四边形，逆时针。（-0.5..0.5 便于绕中心旋转） */
        val vertexBuffer: java.nio.FloatBuffer = java.nio.ByteBuffer
            .allocateDirect(4 * 2 * 4)
            .order(java.nio.ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(
                    floatArrayOf(
                        -0.5f, -0.5f,
                        0.5f, -0.5f,
                        -0.5f, 0.5f,
                        0.5f, 0.5f,
                    ),
                )
                position(0)
            }

        val texBuffer: java.nio.FloatBuffer = java.nio.ByteBuffer
            .allocateDirect(4 * 2 * 4)
            .order(java.nio.ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(
                    floatArrayOf(
                        0f, 0f,
                        1f, 0f,
                        0f, 1f,
                        1f, 1f,
                    ),
                )
                position(0)
            }
    }
}
