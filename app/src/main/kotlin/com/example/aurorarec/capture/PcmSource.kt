package com.lbc.liblcat.planetsc.app.capture

/**
 * 一路 PCM 音源。麦克风、应用内录、root 子进程内录都归一到这个接口，
 * 统一 48kHz / 16bit / 小端，混音器因此不需要知道声音是从哪来的。
 */
interface PcmSource {

    /** 声道数，必须与编码器配置一致。 */
    val channels: Int

    /** 给日志和界面看的名字，例如「系统内录 (root)」。 */
    val label: String

    fun start()

    /**
     * 尽量读满 [frames] 帧（即 frames * channels 个 short）。
     * 返回实际读到的 short 个数；完全没有数据返回 0。
     */
    fun readBlock(buffer: ShortArray, frames: Int): Int

    fun release()
}
