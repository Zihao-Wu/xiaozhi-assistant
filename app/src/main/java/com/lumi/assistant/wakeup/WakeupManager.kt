package com.lumi.assistant.wakeup

import android.content.Context
import android.util.Log
import com.rementia.openwakeword.lib.WakeWordEngine
import com.rementia.openwakeword.lib.model.DetectionMode
import com.rementia.openwakeword.lib.model.WakeWordModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

// $XBH_AI_PATCH_BEGIN wake-engine-openwakeword: 唤醒引擎由讯飞 AIKit 迁移至 openwakeword (ONNX)
/**
 * 语音唤醒管理器（openwakeword-android-kt）
 *
 * 对外接口保持不变（initSDK / startWakeup / stopWakeup / updateKeyword / release），
 * ViewModel 层无需改动。内部由讯飞 AIKit 替换为基于 ONNX 的本地唤醒引擎。
 *
 * 注意：ONNX 模型的唤醒词由模型文件决定，设置页传入的任意文本无法即时生效，
 * 仅通过 [WakeupConfig.resolveModel] 映射到已内置的可用模型。
 */
class WakeupManager(private val context: Context) {

    companion object {
        private const val TAG = "WakeupManager-OWW"
    }

    private val isInitialized = AtomicBoolean(false)
    private val isListening = AtomicBoolean(false)

    private var engine: WakeWordEngine? = null
    private var wakeupListener: WakeupListener? = null
    private var currentModelFile = WakeupConfig.WAKE_WORD_MODEL
    private var currentKeywordName = WakeupConfig.WAKE_WORD_NAME

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /**
     * 初始化唤醒引擎。
     * openwakeword 无授权流程，此处仅校验 assets 中模型文件是否齐全，
     * 实际引擎在 startWakeup 时构建，避免常驻占用麦克风。
     */
    fun initSDK(onSuccess: () -> Unit, onError: (String) -> Unit) {
        try {
            val required = listOf(
                WakeupConfig.MEL_SPECTROGRAM_MODEL,
                WakeupConfig.EMBEDDING_MODEL,
                WakeupConfig.WAKE_WORD_MODEL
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
            Log.i(TAG, "openwakeword 模型校验通过，初始化完成")
            onSuccess()
        } catch (e: Exception) {
            Log.e(TAG, "初始化失败", e)
            onError("唤醒引擎初始化失败: ${e.message}")
        }
    }

    /**
     * 启动唤醒监听
     */
    fun startWakeup(listener: WakeupListener) {
        if (!isInitialized.get()) {
            Log.e(TAG, "引擎未初始化")
            listener.onWakeupError(-1, "引擎未初始化")
            return
        }
        if (isListening.get()) {
            Log.w(TAG, "已在监听中")
            return
        }

        wakeupListener = listener
        try {
            val model = WakeWordModel(
                name = currentKeywordName,
                modelPath = currentModelFile,
                threshold = WakeupConfig.WAKE_WORD_THRESHOLD
            )

            engine = WakeWordEngine(
                context = context,
                models = listOf(model),
                detectionMode = DetectionMode.SINGLE_BEST,
                detectionCooldownMs = WakeupConfig.DETECTION_COOLDOWN_MS,
                scope = scope
            ).also { wwe ->

                // 采集检测事件
                scope.launch {
                    wwe.detections
                        .catch { e ->
                            Log.e(TAG, "唤醒检测流异常", e)
                            wakeupListener?.onWakeupError(-2, "检测异常: ${e.message}")
                        }
                        .collect { detection ->
                            Log.i(TAG, "唤醒命中: ${detection.model.name}, score=${detection.score}")
                            // 引擎回调在后台线程，切回主线程由 ViewModel 处理
                            wakeupListener?.onWakeupSuccess(
                                detection.model.name,
                                (detection.score * 100).toInt()
                            )
                        }
                }

                wwe.start()
            }

            isListening.set(true)
            Log.i(TAG, "唤醒监听已启动: model=$currentModelFile, name=$currentKeywordName")
        } catch (e: Exception) {
            Log.e(TAG, "启动唤醒失败", e)
            listener.onWakeupError(-3, "启动唤醒失败: ${e.message}")
        }
    }

    /**
     * 更新唤醒词。ONNX 引擎下仅映射到已内置模型。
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

    /**
     * 停止唤醒监听
     */
    fun stopWakeup() {
        if (!isListening.get()) return
        try {
            engine?.stop()
            Log.i(TAG, "唤醒监听已停止")
        } catch (e: Exception) {
            Log.e(TAG, "停止唤醒失败", e)
        } finally {
            engine = null
            isListening.set(false)
        }
    }

    /**
     * 释放资源
     */
    fun release() {
        // stopWakeup 会置空 engine，先保留实例引用再释放
        val currentEngine = engine
        if (isListening.get()) stopWakeup()
        try {
            currentEngine?.release()
        } catch (e: Exception) {
            Log.e(TAG, "释放引擎失败", e)
        } finally {
            engine = null
        }
        // 保留 scope：WakeupManager 为单例，ViewModel 清除后可能重新初始化
        wakeupListener = null
        isInitialized.set(false)
        Log.i(TAG, "WakeupManager 已释放")
    }
}
// $XBH_AI_PATCH_END wake-engine-openwakeword
