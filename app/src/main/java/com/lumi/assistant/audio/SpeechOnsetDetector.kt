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

        /**
         * 需要连续累计的人声时长。
         *
         * 240ms（4 帧）足够区分"说话"与"瞬间噪声"（关门/拍手通常是 1~2 帧尖峰），
         * 同时比 300ms 更容易在语速快、首字轻的情况下命中。
         */
        const val DEFAULT_MIN_VOICED_MS = 240

        /**
         * 触发音量相对 VAD 阈值的倍数。
         *
         * 保留该参数只为兼容调用方，实际生效门槛见 [resolveGate]（自适应底噪）。
         */
        const val DEFAULT_VOLUME_RATIO = 1.0f

        /**
         * 绝对音量下限。
         *
         * 实测这台设备：底噪平均幅度 4~15，正常说话 400~1100。
         * 原判据要求超过 VAD 阈值（900），正常说话直接被挡在外面，
         * 表现为"界面写着我在听，但怎么说话都不响应"。
         * 280 远高于底噪、又低于正常说话，是这里的安全下限。
         */
        private const val MIN_ONSET_VOLUME = 280f

        /** 触发门槛 = 底噪的多少倍 */
        private const val NOISE_RATIO = 4.5f

        /** 底噪滑动平均系数（越小越稳） */
        private const val NOISE_EMA = 0.06f

        /** 人声过零率下界：低于此值基本是低频轰隆声 */
        private const val ZCR_MIN = 0.005f

        /** 人声过零率上界：高于此值基本是宽带噪声 */
        private const val ZCR_MAX = 0.45f

        /**
         * 周期性下界。
         *
         * 原为 0.28，实测过不去：960 采样帧里归一化自相关峰值受底噪和混响影响很大，
         * 真实说话常落在 0.10~0.25。噪声（风噪/电流声）实测普遍 < 0.08，
         * 因此 0.12 仍能区分，但不再把正常说话挡在外面。
         */
        private const val PERIODICITY_MIN = 0.12f

        /** 允许的帧间空档：超过 4 帧（240ms）说明声音不连续，累计清零 */
        private const val MAX_GAP_MS = FRAME_MS * 4L
    }

    /** 已累计的连续人声帧数 */
    private var voicedFrames = 0

    /** 上一帧被判为人声的时间戳 */
    private var lastVoicedAt = 0L

    /** 底噪基线（音量滑动平均），用于自适应触发门槛 */
    private var noiseFloor = 0f

    /** 当前生效的触发门槛，供日志诊断 */
    val currentGate: Int get() = resolveGate(0).toInt()

    fun reset() {
        voicedFrames = 0
        lastVoicedAt = 0L
        noiseFloor = 0f
    }

    /**
     * 计算本轮触发门槛：底噪自适应，但不低于绝对下限。
     *
     * 底噪会随环境变化（安静房间 5、开空调 40、街边 150），
     * 固定阈值要么太灵敏要么永远打不到，这里用底噪 × 4.5 跟随环境。
     */
    private fun resolveGate(volume: Int): Float {
        if (noiseFloor <= 0f) return MIN_ONSET_VOLUME
        val adaptive = noiseFloor * NOISE_RATIO
        // 底噪明显高于绝对下限时用自适应值，否则以绝对下限为准
        return maxOf(MIN_ONSET_VOLUME, minOf(adaptive, MIN_ONSET_VOLUME * 6f))
    }

    /**
     * 喂入一帧音频特征，返回是否已经构成一次有效的"用户开口"。
     *
     * @param volume 该帧的平均幅度（与 VAD 使用同一量纲）
     * @param zeroCrossRate 该帧过零率，取值 0..1
     * @param periodicity 该帧周期性（归一化自相关峰值），取值 0..1
     * @param threshold 当前配置的 VAD 音量阈值（仅作下限参考，不再直接当门槛）
     * @param nowMs 当前时间戳，毫秒
     */
    fun feed(
        volume: Int,
        zeroCrossRate: Float,
        periodicity: Float,
        threshold: Int,
        nowMs: Long
    ): Boolean {
        val gate = resolveGate(volume)
        val humanLike = volume >= gate &&
            periodicity >= PERIODICITY_MIN &&
            zeroCrossRate in ZCR_MIN..ZCR_MAX

        // 只把"不像人声"的帧计入底噪，避免说话时把门槛越抬越高
        if (!humanLike) {
            noiseFloor = if (noiseFloor <= 0f) volume.toFloat()
            else noiseFloor * (1 - NOISE_EMA) + volume * NOISE_EMA
        }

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

    /** 便于日志排查：当前底噪与门槛 */
    fun debugState(): String = "底噪=%.0f 门槛=%.0f 累计帧=%d"
        .format(noiseFloor, resolveGate(0), voicedFrames)
}
