package com.lbc.liblcat.planetsc.app.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RecordPhase {
    IDLE,
    PREPARING,
    RECORDING,
    PAUSED,
    STOPPING,
}

/** 界面要显示的全部录制状态，Service 写入，Compose 读取。 */
data class RecordUiState(
    val phase: RecordPhase = RecordPhase.IDLE,
    /** 当前这一段的开始时刻；暂停后再次继续会重置。 */
    val startedAt: Long = 0L,
    /** 之前各段累计的时长，暂停期间界面显示它。 */
    val accumulatedMs: Long = 0L,
    val outputUri: String? = null,
    val outputName: String? = null,
    /** 本次录制实际使用的音频路径，例如「系统内录 (root)」。 */
    val audioRoute: String? = null,
    /** 音频失败的完整诊断日志，供「复制」按钮取用。 */
    val audioDetail: String? = null,
    /** 旋转诊断信息，显示在录制卡片上，避免用户去翻 logcat。 */
    val rotationDebug: String? = null,
    /** 已经结束但还没被界面消费的提示，例如「已保存到相册」。 */
    val message: String? = null,
    val isError: Boolean = false,
    /** 保存阶段的具体步骤，例如「正在合并音视频」。 */
    val savingStage: String? = null,
    /** 保存进度 0..1；未知时为 null，界面显示不确定进度条。 */
    val savingProgress: Float? = null,
) {
    /** 已经录了多久。 */
    fun elapsedMs(now: Long = System.currentTimeMillis()): Long = when (phase) {
        RecordPhase.RECORDING -> accumulatedMs + (now - startedAt).coerceAtLeast(0)
        RecordPhase.PAUSED, RecordPhase.STOPPING -> accumulatedMs
        else -> 0L
    }
}

/**
 * 进程内的录制状态总线。Service 与 Activity 因此不需要互相持有引用，
 * 也不依赖广播（同一进程内没有跨进程需求）。
 */
object RecordController {

    private val _state = MutableStateFlow(RecordUiState())
    val state: StateFlow<RecordUiState> = _state.asStateFlow()

    fun publish(state: RecordUiState) {
        _state.value = state
    }

    fun update(transform: (RecordUiState) -> RecordUiState) {
        _state.value = transform(_state.value)
    }

    fun consumeMessage() {
        if (_state.value.message != null) {
            _state.value = _state.value.copy(message = null, isError = false)
        }
    }

    fun reset() {
        _state.value = RecordUiState()
    }
}
