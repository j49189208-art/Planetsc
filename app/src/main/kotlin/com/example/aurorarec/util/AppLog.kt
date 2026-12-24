package com.lbc.liblcat.planetsc.app.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 应用内日志缓冲。
 *
 * 为什么需要它：CodeAssist 没有独立的 logcat 面板，而 `Toast` 在 Android 11+
 * 从后台 Service 弹出会被系统静默丢弃（这正是一次诊断"完全没有任何显示"的原因）。
 * 因此把关键节点同时写进一个内存环形缓冲，由界面读出来展示与复制。
 *
 * 只保留最近 [MAX_LINES] 行，避免长时间录制后占用过多内存。
 * 进程被杀后丢失——正好符合"本次录制为什么失败"这种排障场景。
 */
object AppLog {

    private const val MAX_LINES = 500

    private val buffer = ArrayDeque<String>()
    private val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** 缓存一份快照，供 Compose 观察变化。 */
    private val _lines = kotlinx.coroutines.flow.MutableStateFlow<List<String>>(emptyList())
    val lines: kotlinx.coroutines.flow.StateFlow<List<String>> = _lines

    fun d(tag: String, message: String) {
        append("D", tag, message)
    }

    fun w(tag: String, message: String) {
        append("W", tag, message)
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        val suffix = throwable?.let { " | ${it.javaClass.simpleName}: ${it.message}" }.orEmpty()
        append("E", tag, message + suffix)
    }

    private fun append(level: String, tag: String, message: String) {
        val line = "${stamp.format(Date())} $level/$tag: $message"
        // 同时写系统日志，方便用其他工具抓取。
        when (level) {
            "E" -> android.util.Log.e(tag, message)
            "W" -> android.util.Log.w(tag, message)
            else -> android.util.Log.d(tag, message)
        }
        synchronized(buffer) {
            if (buffer.size >= MAX_LINES) buffer.removeFirst()
            buffer.addLast(line)
            _lines.value = buffer.toList()
        }
    }

    /** 供「复制」按钮取用的完整文本。 */
    fun dump(): String = synchronized(buffer) {
        if (buffer.isEmpty()) "（暂无日志）" else buffer.joinToString("\n")
    }

    fun clear() {
        synchronized(buffer) {
            buffer.clear()
            _lines.value = emptyList()
        }
    }
}
