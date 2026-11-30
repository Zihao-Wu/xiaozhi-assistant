package com.lumi.assistant.wakeup

// $XBH_AI_PATCH_BEGIN wake-engine-openwakeword: 唤醒引擎由讯飞 AIKit 迁移至 openwakeword (ONNX)
/**
 * 语音唤醒配置（openwakeword-android-kt）
 *
 * 引擎基于 ONNX 模型，唤醒词由模型文件决定，不再支持任意文本动态生成。
 * 内置模型来自 openwakeword 官方仓库（hello_world / multiple_words）。
 * 如需中文唤醒词（如"你好天天"），需训练对应 ONNX 模型并放入 assets，
 * 然后修改 [WAKE_WORD_MODEL] 与 [WAKE_WORD_NAME]。
 */
object WakeupConfig {
    /** 默认唤醒词模型文件名（位于 app/src/main/assets/） */
    const val WAKE_WORD_MODEL = "hello_world.onnx"

    /** 唤醒词显示名称，随模型保持一致 */
    const val WAKE_WORD_NAME = "Hello World"

    /** 唤醒置信度阈值，越高越不易误触发 */
    const val WAKE_WORD_THRESHOLD = 0.5f

    /** 唤醒触发后的冷却时间，防止重复触发 */
    const val DETECTION_COOLDOWN_MS = 2000L

    /** ONNX 通用预处理模型（引擎必需，位于 assets 根目录） */
    const val MEL_SPECTROGRAM_MODEL = "melspectrogram.onnx"
    const val EMBEDDING_MODEL = "embedding_model.onnx"

    /** 音频参数（引擎内部按 16kHz 单声道采集） */
    const val SAMPLE_RATE = 16000
    const val CHANNEL_COUNT = 1

    /**
     * 设置页输入的唤醒词在 ONNX 引擎下无法即时生效。
     * 该方法仅做映射：若输入匹配已知模型别名则切换，否则忽略。
     * @return 实际使用的模型文件名
     */
    fun resolveModel(keyword: String): String {
        return when (keyword.trim()) {
            "Hello World", "hello world", "你好世界" -> "hello_world.onnx"
            "Multiple Words", "multiple words", "多关键词" -> "multiple_words.onnx"
            else -> WAKE_WORD_MODEL
        }
    }

    /**
     * 设置页输入的唤醒词对应的显示名称
     */
    fun resolveName(keyword: String): String {
        return when (keyword.trim()) {
            "Multiple Words", "multiple words", "多关键词" -> "Multiple Words"
            else -> WAKE_WORD_NAME
        }
    }
}
// $XBH_AI_PATCH_END wake-engine-openwakeword
