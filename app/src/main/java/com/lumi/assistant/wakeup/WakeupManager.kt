package com.lumi.assistant.wakeup

import android.content.Context
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 语音唤醒管理器（openwakeword + onnxruntime-android）
 *
 * 对外接口保持不变（initSDK / startWakeup / stopWakeup / updateKeyword / release），
 * ViewModel 层无需改动。
 *
 * 内部不再使用 `xyz.rementia:openwakeword`：该库把 PCM 归一化到 [-1,1] 后喂给
 * mel 模型，与 openwakeword 要求的 int16 数值范围不符，导致置信度恒定在 0.0008、
 * 唤醒永不触发（已实测确认）。改为 [OpenWakeWordDetector] 直接推理。
 */
class WakeupManager(private val context: Context) {

    companion object {
        private const val TAG = "WakeupManager-OWW"
    }

    private val isInitialized = AtomicBoolean(false)
    private val isListening = AtomicBoolean(false)

    private var detector: OpenWakeWordDetector? = null
    private var wakeupListener: WakeupListener? = null
    private var currentModelFile = WakeupConfig.WAKE_WORD_MODEL
    private var currentKeywordName = WakeupConfig.WAKE_WORD_NAME

    /**
     * 初始化唤醒引擎。
     * 无授权流程，此处仅校验 assets 中模型文件是否齐全，实际推理在 startWakeup 时构建。
     */
    fun initSDK(onSuccess: () -> Unit, onError: (String) -> Unit) {
        try {
            val required = listOf(
                WakeupConfig.MEL_SPECTROGRAM_MODEL,
                WakeupConfig.EMBEDDING_MODEL,
                currentModelFile
            )
            val assets = context.assets.list("")?.toSet() ?: emptySet()
            val missing = required.filter { it !in assets }
            if (missing.isNotEmpty()) {
                val msg = "缺少唤醒模型文件: ${missing.joinToString()}"
                Log.e(TAG, msg)
                onError(msg)
                return
            }
            isInitialized.set(true)
            Log.i(TAG, "唤醒模型校验通过 ($currentModelFile)，初始化完成")
            onSuccess()
        } catch (e: Exception) {
            Log.e(TAG, "初始化失败", e)
            onError("唤醒引擎初始化失败: ${e.message}")
        }
    }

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
        val d = detector ?: OpenWakeWordDetector(context).also { detector = it }
        val started = try {
            d.start(
                modelFile = currentModelFile,
                onScore = null,
                onDetected = { score ->
                    Log.i(TAG, "唤醒命中: $currentKeywordName, score=$score")
                    wakeupListener?.onWakeupSuccess(
                        currentKeywordName,
                        (score * 100).toInt()
                    )
                },
                onError = { msg ->
                    isListening.set(false)
                    wakeupListener?.onWakeupError(-3, msg)
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "启动唤醒失败", e)
            listener.onWakeupError(-3, "启动唤醒失败: ${e.message}")
            false
        }

        isListening.set(started)
        if (started) {
            Log.i(TAG, "唤醒监听已启动: model=$currentModelFile, name=$currentKeywordName")
        } else {
            Log.w(TAG, "唤醒监听启动失败，麦克风暂不可用，等待重试")
        }
        return started
    }

    /**
     * 更新唤醒词。ONNX 引擎下映射到已内置模型。
     */
    fun updateKeyword(newKeyword: String) {
        if (newKeyword.isBlank()) {
            Log.w(TAG, "唤醒词为空，忽略")
            return
        }
        val modelFile = WakeupConfig.resolveModel(newKeyword)
        val name = WakeupConfig.resolveName(newKeyword)
        val wasListening = isListening.get()

        // 模型未变化时仅同步显示名，不重启引擎
        if (modelFile == currentModelFile) {
            currentKeywordName = name
            Log.i(TAG, "唤醒词映射到同一模型: '$newKeyword' -> $name ($modelFile)")
            return
        }

        if (wasListening) stopWakeup()

        currentModelFile = modelFile
        currentKeywordName = name
        Log.i(TAG, "唤醒词已更新: '$newKeyword' -> $name ($modelFile)")

        if (wasListening) {
            wakeupListener?.let { startWakeup(it) }
        }
    }

    /** 运行期调整灵敏度（0~1），0 表示沿用配置默认值 */
    fun setThreshold(value: Float) {
        if (value <= 0f) return
        detector?.threshold = value
        Log.i(TAG, "唤醒阈值已调整为 $value")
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
