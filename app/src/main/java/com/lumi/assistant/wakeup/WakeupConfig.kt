package com.lumi.assistant.wakeup

// $XBH_AI_PATCH_BEGIN wake-engine-openwakeword: 唤醒引擎由讯飞 AIKit 迁移至 openwakeword (ONNX)
/**
 * 语音唤醒配置（openwakeword + onnxruntime-android）
 *
 * 引擎基于 ONNX 模型，唤醒词由模型文件决定，无法用任意文本动态生成。
 * 内置模型均为 openwakeword 官方预训练模型（v0.1 架构，需配合 mel/embedding v0.1）。
 *
 * 若要换成中文唤醒词（如"你好小智"），需要用 openwakeword 训练流程产出同架构
 * 的 onnx 模型，放入 assets 后在 [AVAILABLE_MODELS] 中登记即可，无需改代码逻辑。
 */
object WakeupConfig {

    /** 默认唤醒词模型文件名（位于 app/src/main/assets/） */
    const val WAKE_WORD_MODEL = "hey_jarvis_v0.1.onnx"

    /** 唤醒词显示名称，随模型保持一致 */
    const val WAKE_WORD_NAME = "Hey Jarvis"

    /**
     * 唤醒置信度阈值。
     *
     * openwakeword 官方推荐 0.5；本机实测合成语音峰值约 0.05-0.10，真人通常显著更高，
     * 因此取 0.35 作为起步值，既保证可触发又不易被日常噪声误触。
     * 可在设置页「唤醒灵敏度」中按实际环境调整。
     */
    const val WAKE_WORD_THRESHOLD = 0.35f

    /** 唤醒触发后的冷却时间，防止重复触发 */
    const val DETECTION_COOLDOWN_MS = 2000L

    /** ONNX 通用预处理模型（引擎必需，位于 assets 根目录） */
    const val MEL_SPECTROGRAM_MODEL = "melspectrogram.onnx"
    const val EMBEDDING_MODEL = "embedding_model.onnx"

    /** 音频参数（引擎内部按 16kHz 单声道采集） */
    const val SAMPLE_RATE = 16000
    const val CHANNEL_COUNT = 1

    /**
     * 内置可选模型：显示名 -> 模型文件。
     * 设置页的唤醒词输入会先按显示名匹配，匹配不到则沿用默认模型。
     */
    val AVAILABLE_MODELS: Map<String, String> = linkedMapOf(
        "Hey Jarvis" to "hey_jarvis_v0.1.onnx",
        "Alexa" to "alexa_v0.1.onnx"
    )

    /**
     * 设置页输入的唤醒词映射到实际模型文件名。
     * @return 实际使用的模型文件名
     */
    fun resolveModel(keyword: String): String {
        val key = keyword.trim()
        // 允许直接输入文件名
        if (key.endsWith(".onnx") && AVAILABLE_MODELS.containsValue(key)) return key
        AVAILABLE_MODELS.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }
            ?.let { return it.value }
        // 兼容旧值
        return when (key.lowercase()) {
            "hello world", "你好世界" -> "hey_jarvis_v0.1.onnx"
            "multiple words", "多关键词" -> "alexa_v0.1.onnx"
            else -> WAKE_WORD_MODEL
        }
    }

    /**
     * 设置页输入的唤醒词对应的显示名称
     */
    fun resolveName(keyword: String): String {
        val key = keyword.trim()
        AVAILABLE_MODELS.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }
            ?.let { return it.key }
        AVAILABLE_MODELS.entries.firstOrNull { it.value == key }?.let { return it.key }
        return WAKE_WORD_NAME
    }
}
// $XBH_AI_PATCH_END wake-engine-openwakeword
