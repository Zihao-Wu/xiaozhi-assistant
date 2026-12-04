package com.lumi.assistant.wakeup

/**
 * 语音唤醒配置（sherpa-onnx KWS 中文关键词检测）
 *
 * 引擎换成 sherpa-onnx 的 Zipformer-transducer 关键词检测后，唤醒词不再是"一个词一个模型"：
 * 模型只有一个（3.3M 参数，本质是微型流式识别），解码时被约束成只输出给定关键词，
 * 所以**改唤醒词只是换一行拼音文本**，不需要训练、也不需要重新打包模型。
 *
 * 关键词行的格式：`声母 韵母 声母 韵母 ... @显示名`，例如
 *   n ǐ h ǎo x iǎo zh ì @你好小智
 * 拼音 token 必须存在于 assets/kws/tokens.txt，写错了启动会直接报错。
 */
object WakeupConfig {

    // ===== 模型文件（assets 内相对路径）=====
    const val ENCODER_MODEL = "kws/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val DECODER_MODEL = "kws/decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
    const val JOINER_MODEL = "kws/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val TOKENS_FILE = "kws/tokens.txt"
    const val KEYWORDS_FILE = "kws/keywords.txt"

    /** 默认唤醒词显示名 */
    const val WAKE_WORD_NAME = "你好，小智"

    /**
     * 触发阈值（0~1）。值越小越灵敏、误唤醒越多。
     * 0.25 是 sherpa 官方示例的默认值，实测先按这个跑，误唤醒多就往上调。
     */
    const val KEYWORDS_THRESHOLD = 0.25f

    /** 唤醒触发后的冷却时间，防止一句话重复触发 */
    const val DETECTION_COOLDOWN_MS = 2000L

    /** 音频参数（16kHz 单声道，KWS 模型固定要求） */
    const val SAMPLE_RATE = 16000
    const val CHANNEL_COUNT = 1

    /**
     * 内置可切换的唤醒词：显示名 -> 关键词行。
     *
     * 加新词时把对应拼音行写进来即可（声母、带调韵母用空格分隔，中文放 @ 后面）。
     * 如果某个拼音 token 不在 tokens.txt 里，启动会报 "Failed to create ... KeywordSpotter"。
     */
    val AVAILABLE_MODELS: Map<String, String> = linkedMapOf(
        "你好，小智" to "n ǐ h ǎo x iǎo zh ì @你好小智",
        "小智小智" to "x iǎo zh ì x iǎo zh ì @小智小智",
        "小爱同学" to "x iǎo ài t óng x ué @小爱同学"
    )

    /**
     * 把设置页里保存的唤醒词文本解析成真正喂给引擎的关键词行。
     *
     * 允许用户直接输入中文（"你好小智"/"你好，小智"都能匹配内置词），
     * 匹配不到就退回默认词——总比引擎起不来好。
     */
    fun resolveKeywords(keyword: String): String {
        val key = normalize(keyword)
        if (key.isEmpty()) return AVAILABLE_MODELS.values.first()
        AVAILABLE_MODELS.entries.firstOrNull { normalize(it.key) == key }?.let { return it.value }
        // 允许直接存关键词行（拼音 token 形式），给手工定制留个口子
        if (keyword.contains("@") && keyword.any { it.isWhitespace() }) return keyword.trim()
        return AVAILABLE_MODELS.values.first()
    }

    /** 关键词行 -> 显示名（取 @ 后面的中文） */
    fun resolveName(keyword: String): String {
        val key = normalize(keyword)
        AVAILABLE_MODELS.entries.firstOrNull { normalize(it.key) == key }?.let { return it.key }
        val line = resolveKeywords(keyword)
        return line.substringAfter("@", WAKE_WORD_NAME).trim()
    }

    /** 去掉标点与空白，只留下文字，用于宽松匹配"你好，小智"和"你好小智" */
    private fun normalize(text: String): String =
        text.filter { it.isLetterOrDigit() }.lowercase()
}
