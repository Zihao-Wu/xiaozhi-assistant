package com.lumi.assistant.wakeup

import android.content.Context
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 语音唤醒管理器（sherpa-onnx KWS）
 *
 * 对外接口保持不变（initSDK / startWakeup / stopWakeup / updateKeyword / release / setThreshold），
 * ViewModel 层无需改动。
 *
 * 历史：最初用 `xyz.rementia:openwakeword`，它把 PCM 归一化到 [-1,1] 再喂 mel 模型，
 * 与模型要求的 int16 数值范围不符，置信度恒定在 0.0008；后来改成直接 onnxruntime 推理
 * openWakeWord 的三段式模型（mel -> embedding -> 分类），能跑通但**中文唤醒词必须训练**。
 * 现在换成 sherpa-onnx KWS：单模型、中文、换词只改拼音文本。
 */
class WakeupManager(private val context: Context) {

    companion object {
        private const val TAG = "WakeupManager-KWS"
    }

    private val isInitialized = AtomicBoolean(false)
    private val isListening = AtomicBoolean(false)

    private var detector: SherpaKwsDetector? = null
    private var wakeupListener: WakeupListener? = null

    /** 当前生效的关键词行（拼音 token + @中文） */
    private var currentKeywords = WakeupConfig.AVAILABLE_MODELS.values.first()
    private var currentKeywordName = WakeupConfig.WAKE_WORD_NAME

    /**
     * 初始化唤醒引擎。
     * 无授权流程，此处仅校验 assets 中模型文件是否齐全，实际推理在 startWakeup 时构建。
     */
    fun initSDK(onSuccess: () -> Unit, onError: (String) -> Unit) {
        try {
            val required = listOf(
                WakeupConfig.ENCODER_MODEL,
                WakeupConfig.DECODER_MODEL,
                WakeupConfig.JOINER_MODEL,
                WakeupConfig.TOKENS_FILE,
                WakeupConfig.KEYWORDS_FILE
            )
            val missing = required.filter { !assetExists(it) }
            if (missing.isNotEmpty()) {
                val msg = "缺少唤醒模型文件: ${missing.joinToString()}"
                Log.e(TAG, msg)
                onError(msg)
                return
            }
            isInitialized.set(true)
            Log.i(TAG, "唤醒模型校验通过，初始化完成（当前唤醒词: $currentKeywordName）")
            onSuccess()
        } catch (e: Exception) {
            Log.e(TAG, "初始化失败", e)
            onError("唤醒引擎初始化失败: ${e.message}")
        }
    }

    private fun assetExists(path: String): Boolean = runCatching {
        context.assets.open(path).use { }
        true
    }.getOrDefault(false)

    /**
     * 启动唤醒监听。
     *
     * @return 是否真正启动成功。麦克风被占用（如录音器刚停止、系统未释放）时返回 false，
     *         调用方需要延迟重试，否则会卡在"看似在监听、实际没开麦克风"的状态。
     */
    fun startWakeup(listener: WakeupListener): Boolean {
        if (!isInitialized.get()) {
            Log.e(TAG, "引擎未初始化")
            listener.onWakeupError(-1, "引擎未初始化")
            return false
        }
        if (isListening.get()) {
            Log.w(TAG, "已在监听中")
            return true
        }

        wakeupListener = listener
        val d = detector ?: SherpaKwsDetector(context).also { detector = it }
        val started = try {
            d.start(
                keywords = currentKeywords,
                onDetected = { name ->
                    Log.i(TAG, "唤醒命中: $name")
                    // KWS 不输出置信度，第二个参数只用于界面展示，给满值
                    wakeupListener?.onWakeupSuccess(name, 100)
                },
                onError = { msg ->
                    isListening.set(false)
                    wakeupListener?.onWakeupError(-3, msg)
                }
            )
        } catch (e: Throwable) {
            Log.e(TAG, "启动唤醒失败", e)
            listener.onWakeupError(-3, "启动唤醒失败: ${e.message}")
            false
        }

        isListening.set(started)
        if (started) {
            Log.i(TAG, "唤醒监听已启动: keywords='$currentKeywords'")
        } else {
            Log.w(TAG, "唤醒监听启动失败，麦克风暂不可用，等待重试")
        }
        return started
    }

    /**
     * 更新唤醒词。KWS 下只是换关键词文本，必要时重启监听。
     */
    fun updateKeyword(newKeyword: String) {
        if (newKeyword.isBlank()) {
            Log.w(TAG, "唤醒词为空，忽略")
            return
        }
        val keywords = WakeupConfig.resolveKeywords(newKeyword)
        val name = WakeupConfig.resolveName(newKeyword)
        val wasListening = isListening.get()

        if (keywords == currentKeywords) {
            currentKeywordName = name
            Log.i(TAG, "唤醒词映射到同一关键词: '$newKeyword' -> $name")
            return
        }

        if (wasListening) stopWakeup()

        currentKeywords = keywords
        currentKeywordName = name
        Log.i(TAG, "唤醒词已更新: '$newKeyword' -> $name ($keywords)")

        if (wasListening) {
            wakeupListener?.let { startWakeup(it) }
        }
    }

    /** 运行期调整灵敏度（0~1），0 表示沿用配置默认值；下次启动监听时生效 */
    fun setThreshold(value: Float) {
        if (value <= 0f) return
        detector?.threshold = value
        Log.i(TAG, "唤醒阈值已记录为 $value（重启监听后生效）")
    }

    /**
     * 停止唤醒监听（会释放麦克风，供后续录音使用）
     */
    fun stopWakeup() {
        if (!isListening.get()) return
        try {
            detector?.stop()
            Log.i(TAG, "唤醒监听已停止")
        } catch (e: Exception) {
            Log.e(TAG, "停止唤醒失败", e)
        } finally {
            isListening.set(false)
        }
    }

    /**
     * 释放资源
     */
    fun release() {
        if (isListening.get()) stopWakeup()
        try {
            detector?.release()
        } catch (e: Exception) {
            Log.e(TAG, "释放引擎失败", e)
        } finally {
            detector = null
        }
        wakeupListener = null
        isInitialized.set(false)
        Log.i(TAG, "WakeupManager 已释放")
    }
}
