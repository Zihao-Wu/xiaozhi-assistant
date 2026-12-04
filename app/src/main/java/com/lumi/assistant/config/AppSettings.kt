package com.lumi.assistant.config

/**
 * 应用配置数据模型
 * 使用 DataStore 持久化存储
 */
data class AppSettings(
    val vad: VadSettings = VadSettings(),
    val wakeup: WakeupSettings = WakeupSettings(),
    val weather: WeatherSettings = WeatherSettings()
)

/**
 * VAD (Voice Activity Detection) 配置
 */
data class VadSettings(
    /** 静音阈值(毫秒) - 超过此时间无声音则认为说话结束 */
    val silenceThreshold: Long = 2000L,

    /**
     * 音量阈值 - 低于此值认为是静音。
     *
     * 原值 900 是按"正常说话 1000~5000"估的，但实测这台设备（Redmi Pro / Android 6）
     * 平均幅度底噪只有 4~15，正常说话 400~1100。900 会把整段说话判成静音，
     * 导致录音 2 秒就被切断、以及连续对话窗口里"怎么说话都不响应"。
     * 300 在底噪之上、正常说话之下，是这台设备的安全取值。
     */
    val volumeThreshold: Int = 300
)

/**
 * 唤醒词配置
 */
data class WakeupSettings(
    /** 唤醒关键词（sherpa-onnx KWS 下是中文词，引擎内部转成拼音 token） */
    val keyword: String = "你好，小智"
)

/**
 * 天气配置
 */
data class WeatherSettings(
    /** 是否启用天气功能 */
    val enabled: Boolean = true,

    /** 和风天气凭据ID */
    val credentialsId: String = "T7PT8KRCB4",

    /** 和风天气 API Key */
    val apiKey: String = "eb6cdd44048d446e9a94b29793caaefc",

    /** 天气数据刷新间隔（分钟） */
    val refreshIntervalMinutes: Int = 30
)
