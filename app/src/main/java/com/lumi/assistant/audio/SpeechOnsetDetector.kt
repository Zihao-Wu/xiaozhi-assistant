package com.lumi.assistant.audio

/**
 * 连续对话窗口内判断"用户是否真的开口说话"。
 *
 * 只按音量阈值判断会把关门声、键盘敲击、空调风声、桌面碰撞全部当成用户开口。
 * 这里叠加四重约束，只有同时满足才计为一帧"人声"：
 *
 * 1. 音量明显高于 VAD 阈值（默认 1.15 倍），排除贴阈值徘徊的底噪；
 * 2. 周期性（归一化自相关峰值）≥ 0.28：人声浊音段强周期，风噪/电流声几乎无周期；
 * 3. 过零率落在 0.01~0.35：排除 50Hz 低频轰隆（<0.01）与宽带噪声（>0.35）；
 * 4. 必须连续累计满 [minVoicedMs]：单帧尖峰（拍手、关门）累计不到时长，不会触发。
 */
class SpeechOnsetDetector(
    private val minVoicedMs: Int = DEFAULT_MIN_VOICED_MS,
    private val volumeRatio: Float = DEFAULT_VOLUME_RATIO
) {
    companion object {
        /** 与 AudioRecorder 的单帧时长保持一致：960 samples @ 16kHz = 60ms */
        const val FRAME_MS = 60

        /** 需要连续累计的人声时长，300ms 足够区分"说话"与"瞬间噪声" */
        const val DEFAULT_MIN_VOICED_MS = 300

        /** 触发音量相对 VAD 阈值的放大倍数 */
        const val DEFAULT_VOLUME_RATIO = 1.15f

        /** 人声过零率下界：低于此值基本是低频轰隆声 */
        private const val ZCR_MIN = 0.01f

        /** 人声过零率上界：高于此值基本是宽带噪声 */
        private const val ZCR_MAX = 0.35f

        /** 周期性下界：浊音自相关峰值远高于此值，噪声远低于此值 */
        private const val PERIODICITY_MIN = 0.28f

        /** 允许的帧间空档：超过 4 帧（240ms）说明声音不连续，累计清零 */
        private const val MAX_GAP_MS = FRAME_MS * 4L
    }

    /** 已累计的连续人声帧数 */
    private var voicedFrames = 0

    /** 上一帧被判为人声的时间戳 */
    private var lastVoicedAt = 0L

    fun reset() {
        voicedFrames = 0
        lastVoicedAt = 0L
    }

    /**
     * 喂入一帧音频特征，返回是否已经构成一次有效的"用户开口"。
     *
     * @param volume 该帧的平均幅度（与 VAD 使用同一量纲）
     * @param zeroCrossRate 该帧过零率，取值 0..1
     * @param periodicity 该帧周期性（归一化自相关峰值），取值 0..1
     * @param threshold 当前配置的 VAD 音量阈值
     * @param nowMs 当前时间戳，毫秒
     */
    fun feed(
        volume: Int,
        zeroCrossRate: Float,
        periodicity: Float,
        threshold: Int,
        nowMs: Long
    ): Boolean {
        val humanLike = volume > threshold * volumeRatio &&
            periodicity >= PERIODICITY_MIN &&
            zeroCrossRate in ZCR_MIN..ZCR_MAX

        if (nowMs - lastVoicedAt > MAX_GAP_MS) {
            // 声音中断太久，重新开始累计
            voicedFrames = 0
        }

        if (!humanLike) {
            return false
        }

        voicedFrames++
        lastVoicedAt = nowMs
        return voicedFrames * FRAME_MS >= minVoicedMs
    }
}
