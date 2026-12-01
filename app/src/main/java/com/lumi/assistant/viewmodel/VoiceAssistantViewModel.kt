package com.lumi.assistant.viewmodel

import android.media.ToneGenerator
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lumi.assistant.audio.AudioPlayer
import com.lumi.assistant.audio.AudioRecorder
import com.lumi.assistant.audio.SpeechOnsetDetector
import com.lumi.assistant.config.AppSettings
import com.lumi.assistant.model.Message
import com.lumi.assistant.network.WebSocketManager
import com.lumi.assistant.network.NetworkHealthChecker
import com.lumi.assistant.network.HealthCheckResult
import com.lumi.assistant.network.OtaManager
import com.lumi.assistant.network.OtaResult
import com.lumi.assistant.network.ActivationState
import com.lumi.assistant.repository.SettingsRepository
import com.lumi.assistant.wakeup.WakeupConfig
import com.lumi.assistant.wakeup.WakeupListener
import com.lumi.assistant.wakeup.WakeupManager
import android.content.Context
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs

private const val TAG = "VoiceAssistantVM"

/**
 * 语音助手状态机
 */
enum class AssistantState {
    IDLE,       // 待机状态：等待唤醒词
    RECORDING,  // 录音状态：用户说话中，VAD工作中
    PLAYING     // 播放状态：AI回复中
}

data class VoiceAssistantState(
    val isConnected: Boolean = false,
    val isRecording: Boolean = false,
    val isSpeaking: Boolean = false,
    val recordingSeconds: Float = 0f,
    val emotion: String = "😶",
    val messages: List<Message> = emptyList(),
    val isWakeupListening: Boolean = false,
    val isWakeupTriggered: Boolean = false,
    val wakeupStatus: String = "未初始化",
    val waveformBars: List<Float> = List(12) { 0f },
    val currentState: AssistantState = AssistantState.IDLE,
    val healthCheck: HealthCheckResult = HealthCheckResult(),  // 健康检测结果
    val activation: ActivationState = ActivationState()
)

@HiltViewModel
class VoiceAssistantViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val webSocketManager: WebSocketManager,
    private val audioPlayer: AudioPlayer,
    private val wakeupManager: WakeupManager,
    private val networkHealthChecker: NetworkHealthChecker,  // 注入健康检测器
    private val otaManager: OtaManager
) : ViewModel() {
    private val _state = MutableStateFlow(VoiceAssistantState())
    val state: StateFlow<VoiceAssistantState> = _state.asStateFlow()

    // 当前应用配置（从DataStore读取）
    private var currentSettings = AppSettings()

    private lateinit var audioRecorder: AudioRecorder
    private val mainHandler = Handler(Looper.getMainLooper())

    // 音频提示音
    private var toneGenerator: ToneGenerator? = null

    // VAD相关
    private var lastSoundTime = 0L
    private var isSilent = true
    private val vadHandler = Handler(Looper.getMainLooper())
    private var vadCheckRunnable: Runnable? = null

    private var isContinuousWaiting = false        // 是否处于"对话后等待用户继续说"的窗口
    private var sendAudioEnabled = true            // 连续等待期间暂停向服务端推流
    private val continuousHandler = Handler(Looper.getMainLooper())
    private var continuousTimeoutRunnable: Runnable? = null
    private val CONTINUOUS_WAIT_MS = 20_000L
    private var continuousIgnoreUntil = 0L          // 尾音忽略窗口，避免 AI 回答尾音被当作用户开口
    private val speechOnsetDetector = SpeechOnsetDetector()  // 人声起始判定：音量+过零率+持续时长

    // 唤醒启动重试：录音器刚停止时麦克风尚未释放，唤醒引擎会拿不到麦克风，需要延迟重试
    private var wakeupRetryIndex = 0
    private var wakeupRetryRunnable: Runnable? = null
    private val WAKEUP_RETRY_DELAYS = longArrayOf(300L, 600L, 1200L, 2000L, 3000L)
    private var recordingRetryCount = 0                  // 唤醒后录音启动失败的重试次数

    // 亮屏时补启动唤醒（熄屏期间系统会拒绝打开麦克风）
    private val screenOnReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: android.content.Intent?) {
            if (intent?.action != android.content.Intent.ACTION_SCREEN_ON) return
            if (_state.value.isWakeupListening || _state.value.isRecording) return
            Log.i(TAG, "🔆 屏幕点亮，重新启动唤醒监听")
            startWakeupListeningDelayed(300)
        }
    }

    // 音频缓冲队列（录音期间暂存AI音频）
    private val audioBuffer = mutableListOf<ByteArray>()

    // 波形数据
    private val volumeHistory = mutableListOf<Float>()

    private var activationJob: kotlinx.coroutines.Job? = null
    private val activationRunnable = Runnable { pollActivationOnce() }

    init {
        setupWebSocketCallbacks()
        setupAudioRecorder()
        setupToneGenerator()
        registerScreenOnReceiver()

        // 监听配置变化
        viewModelScope.launch {
            var isFirstLoad = true  // 标记是否首次加载配置

            settingsRepository.settingsFlow.collect { settings ->
                val previousKeyword = currentSettings.wakeup.keyword
                currentSettings = settings
                Log.i(TAG, "⚙️ 配置已更新: VAD静音=${settings.vad.silenceThreshold}ms, VAD音量=${settings.vad.volumeThreshold}, 唤醒词=${settings.wakeup.keyword}")

                // 首次加载配置后执行健康检测 + 启动官方 OTA 激活流程
                if (isFirstLoad) {
                    isFirstLoad = false
                    Log.i(TAG, "🏥 配置加载完成，执行健康检测...")
                    performHealthCheck()
                    Log.i(TAG, "🔑 网络就绪检测后启动官方 OTA 绑定流程...")
                    startOtaActivationFlow()
                }

                // 如果唤醒词变化，更新唤醒管理器
                if (settings.wakeup.keyword != previousKeyword) {
                    Log.i(TAG, "🔄 唤醒词已变化: '$previousKeyword' -> '${settings.wakeup.keyword}'")
                    wakeupManager.updateKeyword(settings.wakeup.keyword)

                    // 如果当前正在监听唤醒，需要重新启动
                    if (_state.value.isWakeupListening) {
                        Log.i(TAG, "🔄 重新启动唤醒监听以应用新唤醒词")
                        mainHandler.post {
                            stopWakeupListening()
                            mainHandler.postDelayed({
                                startWakeupListening()
                            }, 500)
                        }
                    }
                }
            }
        }

        // 不再无条件自动连接：连接由 OTA 绑定成功后触发（见 startOtaActivationFlow）
    }

    private fun setupWebSocketCallbacks() {
        webSocketManager.onConnectionStateChange = { connected ->
            Log.d(TAG, "Connection state changed: $connected")
            mainHandler.post {
                _state.update { it.copy(isConnected = connected) }
                if (connected) {
                    audioPlayer.start()
                } else {
                    audioPlayer.stop()
                    _state.update { it.copy(isSpeaking = false) }
                }
            }
        }

        // 注意：连不上**不等于**绑定失效。实测服务端对同一设备只保留一个会话，
        // 旧会话未释放时新连接会被立刻断开。这里绝不清除本地绑定，只按 OTA 的结论决定。
        webSocketManager.onConnectionExhausted = {
            Log.w(TAG, "⚠️ 自动重连已达上限，向 OTA 复核绑定状态")
            mainHandler.post {
                viewModelScope.launch {
                    when (val result = otaManager.checkVersion()) {
                        is OtaResult.NeedActivation -> {
                            val code = result.activation.code
                            val message = result.activation.message
                                ?.takeIf { m -> code == null || !m.contains(code) }
                            Log.w(TAG, "🔑 服务端判定设备未绑定，回到验证码流程")
                            _state.update {
                                it.copy(
                                    isConnected = false,
                                    isSpeaking = false,
                                    activation = ActivationState(
                                        isActivated = false,
                                        code = code,
                                        message = message
                                    )
                                )
                            }
                            startActivationPolling()
                        }

                        is OtaResult.Bound -> {
                            // 仍是已绑定：说明只是服务端会话没释放，保留绑定，等用户稍后重试
                            Log.w(TAG, "服务端仍判定已绑定，保留凭据不重激活；稍后可手动重试")
                            _state.update {
                                it.copy(
                                    isConnected = false,
                                    isSpeaking = false,
                                    activation = it.activation.copy(
                                        isActivated = true,
                                        error = "服务端会话尚未释放，请稍后到设置页点\"重新连接\""
                                    )
                                )
                            }
                        }

                        else -> {
                            Log.w(TAG, "OTA 复核失败，保留现有绑定")
                            _state.update {
                                it.copy(
                                    isConnected = false,
                                    isSpeaking = false,
                                    activation = it.activation.copy(error = "连接失败，请检查网络后重试")
                                )
                            }
                        }
                    }
                }
            }
        }

        webSocketManager.onBinaryMessage = { data ->
            mainHandler.post {
                when (_state.value.currentState) {
                    AssistantState.RECORDING -> {
                        // 录音状态：暂存AI音频，不播放
                        audioBuffer.add(data)
                        Log.d(TAG, "📦 [RECORDING] 收到AI音频，暂存到缓冲区 (共${audioBuffer.size}块)")
                    }
                    AssistantState.PLAYING, AssistantState.IDLE -> {
                        // 播放状态或待机状态：直接播放
                        audioPlayer.enqueue(data)
                        Log.d(TAG, "▶️ [${_state.value.currentState}] 收到AI音频，直接播放")
                    }
                }
            }
        }

        webSocketManager.onSttResult = { text ->
            if (text.isNotEmpty()) {
                mainHandler.post {
                    // 若本地已经添加过同样内容就不再重复（否则聊天页会出现两条一样的用户消息）
                    val last = _state.value.messages.lastOrNull()
                    if (!(last != null && last.isFromUser && last.content == text)) {
                        addMessage(Message(content = text, isFromUser = true))
                    }
                    resetAiStream()
                }
            }
        }

        webSocketManager.onLlmResponse = { text ->
            if (text.isNotEmpty()) {
                mainHandler.post {
                    // llm 事件多为表情/片段，真正的回复文本走 tts.sentence，
                    // 统一交给 appendAiText 累积，避免一条回复被拆成多个气泡
                    appendAiText(text)
                }
            }
        }

        webSocketManager.onTtsStateChange = { speaking ->
            mainHandler.post {
                _state.update { it.copy(isSpeaking = speaking) }
                if (!speaking) {
                    audioPlayer.clear()
                    resetAiStream()

                    // 如果当前是PLAYING状态，播放完成后进入连续对话等待窗口
                    if (_state.value.currentState == AssistantState.PLAYING) {
                        Log.i(TAG, "✅ [PLAYING → 连续等待] AI播放完成，进入20秒连续对话窗口")
                        // 期间用户开口则续接对话，超时则回未唤醒并重启唤醒词监听
                        enterContinuousConversationWindow()
                    }
                }
            }
        }

        webSocketManager.onEmotionChange = { emoji ->
            mainHandler.post {
                _state.update { it.copy(emotion = emoji) }
            }
        }

        webSocketManager.onTtsSentence = { text ->
            if (text.isNotEmpty()) {
                mainHandler.post {
                    appendAiText(text)
                }
            }
        }
    }

    private fun setupAudioRecorder() {
        audioRecorder = AudioRecorder(
            onAudioData = { data ->
                if (sendAudioEnabled) {
                    webSocketManager.sendAudioData(data)
                }
            },
            onRecordingTime = { seconds ->
                _state.update { it.copy(recordingSeconds = seconds) }
            },
            onVolumeUpdate = { volume ->
                updateWaveform(volume)
            },
            onFrameAnalyzed = { volume, zeroCrossRate, periodicity ->
                handleFrameForContinuous(volume, zeroCrossRate, periodicity)
            }
        )
    }

    /**
     * 连续对话窗口内的"用户开口"判定。
     *
     * 不再只看音量：音量过阈值只说明有声音，还要满足周期性（人声强周期）、
     * 过零率落在人声区间，并且连续累计满 [SpeechOnsetDetector.DEFAULT_MIN_VOICED_MS]，
     * 才算真正开口。因此关门声、键盘声、桌面碰撞、空调风噪都不会误触发。
     */
    private fun handleFrameForContinuous(volume: Int, zeroCrossRate: Float, periodicity: Float) {
        if (!isContinuousWaiting) return
        if (System.currentTimeMillis() < continuousIgnoreUntil) return

        val triggered = speechOnsetDetector.feed(
            volume = volume,
            zeroCrossRate = zeroCrossRate,
            periodicity = periodicity,
            threshold = currentSettings.vad.volumeThreshold,
            nowMs = System.currentTimeMillis()
        )
        if (triggered) {
            Log.i(
                TAG,
                "🗣️ 连续对话：检测到人声开口(音量=$volume, 过零率=%.3f, 周期性=%.3f)，续接新一轮对话"
                    .format(zeroCrossRate, periodicity)
            )
            onContinuousSpeechDetected()
        }
    }

    /**
     * 更新波形数据
     * 只在RECORDING状态时更新波形和VAD检测
     */
    private fun updateWaveform(volume: Int) {
        // 🔑 关键：VAD 静音停止只在 RECORDING 状态执行；连续等待/IDLE 状态仅更新波形
        // 用显式布尔条件替代 early-return，让连续等待也能照常走波形更新
        val doVad = _state.value.currentState == AssistantState.RECORDING && !isContinuousWaiting
        if (!doVad && !isContinuousWaiting) {
            // 非录音、非连续等待：完全跳过
            return
        }

        // VAD 检测逻辑（使用配置中的音量阈值）
        // 环境噪音通常在 100-500 之间，说话音量通常在 800 以上
        if (doVad) {
            if (volume > currentSettings.vad.volumeThreshold) {
                // 检测到用户声音
                lastSoundTime = System.currentTimeMillis()
                isSilent = false
                Log.d(TAG, "🔊 VAD检测: 音量=$volume (阈值=${currentSettings.vad.volumeThreshold}) -> 更新lastSoundTime")
            } else {
                val silenceDuration = System.currentTimeMillis() - lastSoundTime
                Log.d(TAG, "🔇 VAD检测: 音量=$volume (阈值=${currentSettings.vad.volumeThreshold}) -> 已静音${silenceDuration}ms")
                if (silenceDuration > currentSettings.vad.silenceThreshold && !isSilent) {
                    isSilent = true
                    Log.i(TAG, "VAD: 检测到${silenceDuration}ms静音，停止录音（阈值=${currentSettings.vad.silenceThreshold}ms）")
                    mainHandler.post {
                        stopRecordingAfterVad()
                    }
                }
            }
        }

        // 将音量归一化到 0-1 范围，使用更灵敏的缩放
        // 实际测试发现正常说话音量约 1000-5000，大声可达 10000+
        val normalizedVolume = when {
            volume < 100 -> 0f  // 过滤背景噪音
            volume < 3000 -> (volume / 3000f) * 0.5f  // 小声：0-0.5
            else -> 0.5f + ((volume - 3000f) / 12000f).coerceAtMost(0.5f)  // 正常/大声：0.5-1.0
        }

        // 使用平方根增强对比度，让变化更明显
        val enhancedVolume = kotlin.math.sqrt(normalizedVolume)

        // 添加到历史记录
        volumeHistory.add(enhancedVolume)

        // 保持最多12个数据点
        if (volumeHistory.size > 12) {
            volumeHistory.removeAt(0)
        }

        // 更新状态（如果不足12个，用0填充）
        val bars = volumeHistory.toList() + List(12 - volumeHistory.size) { 0f }

        _state.update { it.copy(waveformBars = bars) }
    }

    /**
     * 清空波形数据
     */
    private fun clearWaveform() {
        volumeHistory.clear()
        _state.update { it.copy(waveformBars = List(12) { 0f }) }
    }

    fun connect() {
        // 服务器地址完全由官方 OTA 下发（api.tenclass.net），不再回退到任何本地/手动配置的地址。
        val url = otaManager.wsUrl
        Log.d(TAG, "Connecting to: $url (本地凭据=${otaManager.hasLocalCredentials})")
        if (url.isNotEmpty()) {
            webSocketManager.connect(url)
        } else {
            Log.w(TAG, "无可用 WebSocket 地址，请先完成 OTA 绑定")
        }
    }


    /**
     * 启动 OTA 激活流程：
     *  1. 已绑定（本地有 token）→ 直接连接
     *  2. 未绑定 → 请求 OTA 拿验证码，展示并开始轮询
     */
    private fun startOtaActivationFlow() {
        activationJob?.cancel()
        activationJob = viewModelScope.launch {
            _state.update { it.copy(activation = ActivationState(isLoading = true)) }

            // 1. 等待网络就绪：用健康检测确认互联网可达
            val health = networkHealthChecker.performHealthCheck()
            _state.update { it.copy(healthCheck = health) }
            if (!health.internetConnected) {
                Log.w(TAG, "⏳ 网络未就绪，5 秒后重试 OTA 激活")
                _state.update {
                    it.copy(activation = ActivationState(error = "等待网络连接..."))
                }
                mainHandler.postDelayed({ startOtaActivationFlow() }, 5000)
                return@launch
            }
            Log.i(TAG, "✅ 网络就绪，开始 OTA 激活")

            // 2. 不再信任本地缓存的 token：该部署下 token 恒为 test-token，
            //    未绑定与已绑定无差别，只有服务端响应里的 activation 段能区分。
            //    因此每次都向 OTA 询问一次（单次请求约 200ms），以服务端结果为准。
            // 请求 OTA check version
            when (val result = otaManager.checkVersion()) {
                is OtaResult.Bound -> {
                    Log.i(TAG, "✅ OTA 检测：设备已绑定")
                    _state.update { it.copy(activation = ActivationState(isActivated = true)) }
                    mainHandler.postDelayed({ connect() }, 300)
                }

                is OtaResult.NeedActivation -> {
                    val act = result.activation
                    val code = act.code
                    // 服务端 message 形如 "xiaozhi.me\n788362"，与验证码重复，
                    // 这种就直接置空，交给界面用各自的默认引导文案
                    val displayMessage = act.message?.takeIf { m -> code == null || !m.contains(code) }
                    Log.i(TAG, "🔑 设备未绑定，验证码=$code")
                    _state.update {
                        it.copy(
                            activation = ActivationState(
                                isActivated = false,
                                code = code,
                                message = displayMessage
                            )
                        )
                    }
                    // 开始轮询绑定状态
                    startActivationPolling()
                }

                is OtaResult.ServerReady -> {
                    // 服务端在线但未识别设备 → 仍尝试拿验证码
                    Log.w(TAG, "OTA 未识别设备，重试一次换取验证码")
                    _state.update {
                        it.copy(activation = ActivationState(error = "等待服务端下发验证码，正在重试..."))
                    }
                    mainHandler.postDelayed({ startOtaActivationFlow() }, 3000)
                }

                is OtaResult.Failed -> {
                    Log.e(TAG, "OTA 检测失败: ${result.error}")
                    _state.update {
                        it.copy(activation = ActivationState(error = result.error))
                    }
                }
            }
        }
    }

    /** 轮询 /activate：200=绑定成功，202=等待 */
    private fun startActivationPolling() {
        mainHandler.removeCallbacks(activationRunnable)
        mainHandler.postDelayed(activationRunnable, 3000)
    }

    private fun pollActivationOnce() {
        viewModelScope.launch {
            when (val result = otaManager.activate()) {
                is OtaManager.ActivationCheckResult.Bound -> {
                    Log.i(TAG, "✅ 设备绑定成功，重新请求 OTA 获取 websocket 配置")
                    when (val otaResult = otaManager.checkVersion()) {
                        is OtaResult.Bound -> {
                            _state.update { it.copy(activation = ActivationState(isActivated = true)) }
                            mainHandler.postDelayed({ connect() }, 300)
                        }
                        else -> {
                            // 绑定成功但 OTA 暂未下发配置，下次轮询再试
                            startActivationPolling()
                        }
                    }
                }

                is OtaManager.ActivationCheckResult.Waiting -> {
                    Log.d(TAG, "⏳ 等待用户在控制台绑定设备...")
                    startActivationPolling()
                }

                is OtaManager.ActivationCheckResult.Error -> {
                    Log.w(TAG, "激活轮询异常: ${result.message}，稍后重试")
                    _state.update { it.copy(activation = it.activation.copy(error = result.message)) }
                    startActivationPolling()
                }
            }
        }
    }

    /**
     * 手动重试（设置页按钮）。
     *
     * 不销毁本地绑定：先优雅关闭现有连接释放服务端会话，再交由 OTA 判定——
     * 服务端说已绑定就直接重连，说未绑定才回到验证码流程。
     */
    fun retryActivation() {
        Log.i(TAG, "手动重试：释放会话并重新走 OTA 判定")
        mainHandler.removeCallbacks(activationRunnable)
        webSocketManager.disconnect()
        startOtaActivationFlow()
    }


    fun disconnect() {
        stopRecording()
        webSocketManager.disconnect()
    }

    fun startRecording() {
        if (_state.value.isConnected && !_state.value.isRecording) {
            // 如果正在播放，先中断
            if (_state.value.isSpeaking) {
                webSocketManager.sendAbort()
                audioPlayer.clear()
                _state.update { it.copy(isSpeaking = false) }
            }

            if (audioRecorder.start(context)) {
                webSocketManager.sendListenStart()
                _state.update { it.copy(isRecording = true, recordingSeconds = 0f) }

                // 手动录音也需要启动VAD
                lastSoundTime = System.currentTimeMillis()
                isSilent = false
                startVadCheck()
                Log.i(TAG, "🎤 手动录音已启动，VAD已开启")
            }
        }
    }

    fun stopRecording() {
        if (_state.value.isRecording) {
            // 停止VAD检查
            vadCheckRunnable?.let {
                vadHandler.removeCallbacks(it)
                Log.i(TAG, "⏰ VAD检查已停止（手动停止）")
            }

            audioRecorder.stop()
            webSocketManager.sendAudioEnd()
            webSocketManager.sendListenStop()
            clearWaveform()
            _state.update { it.copy(isRecording = false, recordingSeconds = 0f) }

            Log.i(TAG, "🎤 手动停止录音")
        }
    }

    fun sendTextMessage(text: String) {
        if (_state.value.isConnected && text.isNotEmpty()) {
            webSocketManager.sendTextMessage(text)
            addMessage(Message(content = text, isFromUser = true))
        }
    }

    private fun addMessage(message: Message) {
        _state.update { it.copy(messages = it.messages + message) }
    }

    /** 当前正在生成的 AI 消息 id，null 表示下一条片段开新气泡 */
    private var aiMessageId: Long? = null
    private val aiTextBuffer = StringBuilder()

    private fun resetAiStream() {
        aiMessageId = null
        aiTextBuffer.setLength(0)
    }

    /** 把流式片段并入同一条 AI 消息，避免一条回复被拆成多条 */
    private fun appendAiText(fragment: String) {
        val piece = fragment.trim()
        if (piece.isEmpty()) return
        // 纯表情不单独成条：表情已通过 emotion 驱动表情组件
        if (isEmojiOnly(piece) && aiTextBuffer.isEmpty()) return

        if (aiTextBuffer.isNotEmpty()) aiTextBuffer.append('\n')
        aiTextBuffer.append(piece)
        val merged = aiTextBuffer.toString()

        val id = aiMessageId
        if (id == null) {
            val message = Message(id = System.nanoTime(), content = merged, isFromUser = false)
            aiMessageId = message.id
            _state.update { it.copy(messages = it.messages + message) }
        } else {
            _state.update { current ->
                current.copy(
                    messages = current.messages.map {
                        if (it.id == id) it.copy(content = merged) else it
                    }
                )
            }
        }
    }

    /** 判断片段是否只有表情/符号，没有实际文字 */
    private fun isEmojiOnly(text: String): Boolean =
        text.none { ch -> ch.isLetterOrDigit() || ch.code in 0x4E00..0x9FFF }

    fun clearMessages() {
        _state.update { it.copy(messages = emptyList()) }
    }

    /**
     * 以文本方式发起一轮对话。
     *
     * 链路：listen(state=detect, text) → 服务端 stt/llm/tts → 回调更新 messages。
     * 不依赖唤醒与录音，适合排查"是连不上"还是"语音链路有问题"。
     */
    fun sendChatText(text: String) {
        val content = text.trim()
        if (content.isEmpty()) return

        if (!_state.value.isConnected) {
            Log.w(TAG, "未连接，丢弃文本消息: $content")
            addMessage(
                Message(
                    content = if (_state.value.activation.isActivated) {
                        "尚未连接到服务器，请稍后点\"重新连接\"再试。"
                    } else {
                        "设备还未绑定。请先在 xiaozhi.me 输入验证码完成绑定。"
                    },
                    isFromUser = false
                )
            )
            return
        }

        resetAiStream()
        addMessage(Message(id = System.nanoTime(), content = content, isFromUser = true))
        webSocketManager.sendTextMessage(content)
        Log.i(TAG, "📤 发送文本对话: $content")
    }

    // ===== 唤醒相关方法 =====

    /**
     * 初始化唤醒SDK
     */
    fun initWakeup() {
        Log.i(TAG, "initWakeup() called")
        _state.update { it.copy(wakeupStatus = "初始化中...") }
        Log.i(TAG, "Calling wakeupManager.initSDK()...")
        wakeupManager.initSDK(
            onSuccess = {
                Log.i(TAG, "Wakeup SDK initialized successfully")
                mainHandler.post {
                    _state.update { it.copy(wakeupStatus = "已初始化") }
                    // 自动启动唤醒监听
                    startWakeupListening()
                }
            },
            onError = { error ->
                Log.e(TAG, "Wakeup SDK init failed: $error")
                mainHandler.post {
                    _state.update { it.copy(wakeupStatus = "初始化失败: $error") }
                }
            }
        )
        Log.i(TAG, "wakeupManager.initSDK() call returned")
    }

    /**
     * 启动唤醒监听。
     *
     * 关键：启动可能因为麦克风尚未释放而失败（尤其是录音器刚 stop 的几百毫秒内），
     * 此时必须保持 isWakeupListening=false 并按退避重试，否则会卡在
     * "状态显示在监听、实际没开麦克风、再也唤不醒"的死状态。
     */
    private fun startWakeupListening() {
        cancelWakeupRetry()

        if (_state.value.isWakeupListening) {
            Log.w(TAG, "Wakeup already listening")
            return
        }

        val listener = object : WakeupListener {
            override fun onWakeupSuccess(keyword: String, score: Int) {
                Log.i(TAG, "Wakeup success: keyword=$keyword, score=$score")
                mainHandler.post {
                    handleWakeupSuccess()
                }
            }

            override fun onPreWakeup() {
                Log.d(TAG, "Pre-wakeup triggered")
            }

            override fun onWakeupError(errorCode: Int, errorMsg: String) {
                Log.e(TAG, "Wakeup error: code=$errorCode, msg=$errorMsg")
                mainHandler.post {
                    _state.update {
                        it.copy(
                            isWakeupListening = false,
                            wakeupStatus = "麦克风暂不可用，正在重试..."
                        )
                    }
                    scheduleWakeupRetry()
                }
            }

            override fun onAudioData(audioData: ByteArray) {
                // 唤醒触发后,用于VAD检测
                if (_state.value.isWakeupTriggered && _state.value.isRecording) {
                    checkVad(audioData)
                }
            }
        }

        val started = wakeupManager.startWakeup(listener)
        if (started) {
            wakeupRetryIndex = 0
            _state.update {
                it.copy(
                    isWakeupListening = true,
                    wakeupStatus = "正在监听 '${currentSettings.wakeup.keyword}'"
                )
            }
            Log.i(TAG, "Wakeup listening started: ${currentSettings.wakeup.keyword}")
        } else {
            // 麦克风被占用：保持未监听状态，退避重试
            _state.update {
                it.copy(
                    isWakeupListening = false,
                    wakeupStatus = "麦克风暂不可用，正在重试..."
                )
            }
            scheduleWakeupRetry()
        }
    }

    /** 唤醒启动失败后按 300ms→3s 退避重试，之后转为 10 秒一次的保底重试 */
    private fun scheduleWakeupRetry() {
        if (wakeupRetryIndex >= WAKEUP_RETRY_DELAYS.size) {
            // 常见于熄屏时系统禁止打开麦克风：不放弃，低频保底重试，亮屏后能自动接上
            Log.w(TAG, "唤醒启动连续失败，转为 10 秒一次保底重试（可能是熄屏限制了麦克风）")
            _state.update { it.copy(wakeupStatus = "麦克风暂不可用，等待恢复") }
            wakeupRetryIndex = 0
            wakeupRetryRunnable = Runnable { startWakeupListening() }
            mainHandler.postDelayed(wakeupRetryRunnable!!, 10_000)
            return
        }
        val delay = WAKEUP_RETRY_DELAYS[wakeupRetryIndex++]
        Log.i(TAG, "唤醒启动重试 #$wakeupRetryIndex，${delay}ms 后重试")
        wakeupRetryRunnable = Runnable { startWakeupListening() }
        mainHandler.postDelayed(wakeupRetryRunnable!!, delay)
    }

    private fun cancelWakeupRetry() {
        wakeupRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        wakeupRetryRunnable = null
    }

    /**
     * 监听屏幕点亮。
     *
     * 熄屏期间系统（尤其 MIUI）会拒绝应用打开麦克风，唤醒引擎起不来；
     * 用户点亮屏幕时立刻补一次启动，避免要手动重开应用才能再唤醒。
     */
    private fun registerScreenOnReceiver() {
        try {
            androidx.core.content.ContextCompat.registerReceiver(
                context,
                screenOnReceiver,
                android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_ON),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (e: Exception) {
            Log.w(TAG, "注册亮屏广播失败: ${e.message}")
        }
    }

    /**
     * 停止唤醒监听
     */
    private fun stopWakeupListening() {
        cancelWakeupRetry()

        if (!_state.value.isWakeupListening) {
            Log.w(TAG, "Wakeup not listening")
            return
        }

        wakeupManager.stopWakeup()
        _state.update {
            it.copy(
                isWakeupListening = false,
                wakeupStatus = "监听已停止"
            )
        }
        Log.i(TAG, "Wakeup listening stopped")
    }

    /**
     * 处理唤醒成功
     */
    private fun handleWakeupSuccess() {
        // 唤醒反馈：先给"我听到了"的确定性回应，否则用户不知道是没识别还是没反应
        playBeep()
        vibrate(60)

        // 更新状态
        _state.update {
            it.copy(
                isWakeupTriggered = true,
                wakeupStatus = "唤醒成功!正在录音...",
                emotion = "👂"
            )
        }

        // 停止唤醒监听,开始录音
        wakeupManager.stopWakeup()
        _state.update { it.copy(isWakeupListening = false) }

        // 唤醒引擎释放麦克风有滞后，稍等再开录音，否则 AudioRecord 可能拿不到麦克风
        if (_state.value.isConnected) {
            mainHandler.postDelayed({ startRecordingAfterWakeup() }, 250)
        } else {
            // 熄屏期间 WebSocket 常被 Doze 断开，唤醒后先快速重连再录音，
            // 否则会出现"beep 响了却没有反应"
            Log.w(TAG, "唤醒时尚未连接，先尝试重连")
            _state.update { it.copy(wakeupStatus = "正在重连...") }
            connect()
            mainHandler.postDelayed({
                if (_state.value.isConnected) {
                    startRecordingAfterWakeup()
                } else {
                    _state.update { it.copy(wakeupStatus = "网络未连接，请稍后重试") }
                    resetWakeup()
                }
            }, 1500)
        }
    }

    /**
     * 唤醒后开始录音
     */
    private fun startRecordingAfterWakeup() {
        // （防止唤醒词/手动点击触发时 sendAudioEnabled 仍为 false 导致录音不上传）
        if (isContinuousWaiting) {
            cancelContinuousTimeout()
            isContinuousWaiting = false
        }
        sendAudioEnabled = true
        speechOnsetDetector.reset()
        if (_state.value.isConnected && !_state.value.isRecording) {
            // 如果正在播放,先中断
            if (_state.value.isSpeaking) {
                webSocketManager.sendAbort()
                audioPlayer.clear()
                _state.update { it.copy(isSpeaking = false) }
            }

            // 清空音频缓冲区
            audioBuffer.clear()
            Log.i(TAG, "🗑️ 清空音频缓冲区")

            if (audioRecorder.start(context)) {
                recordingRetryCount = 0
                webSocketManager.sendListenStart()

                // 🔑 状态转换: IDLE → RECORDING
                _state.update {
                    it.copy(
                        isRecording = true,
                        recordingSeconds = 0f,
                        currentState = AssistantState.RECORDING
                    )
                }

                // 初始化VAD
                lastSoundTime = System.currentTimeMillis()
                isSilent = false
                startVadCheck()

                Log.i(TAG, "🎤 [IDLE → RECORDING] 唤醒后开始录音")
            } else if (recordingRetryCount < 2) {
                // 唤醒引擎刚释放麦克风时可能还拿不到，短暂退避后重试，避免"唤醒了却没反应"
                recordingRetryCount++
                val delay = 300L * recordingRetryCount
                Log.w(TAG, "录音启动失败，${delay}ms 后重试（第 $recordingRetryCount 次）")
                mainHandler.postDelayed({ startRecordingAfterWakeup() }, delay)
            } else {
                recordingRetryCount = 0
                Log.e(TAG, "录音启动多次失败，麦克风不可用，回到未唤醒")
                _state.update { it.copy(wakeupStatus = "麦克风被占用，请重试") }
                backToIdleAndWakeup()
            }
        }
    }

    /**
     * 播放提示音(简单的beep声)
     */
    private fun playBeep() {
        try {
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        } catch (e: Exception) {
            Log.e(TAG, "Play beep failed", e)
        }
    }

    /** 短震动：作为唤醒/开始聆听的触觉反馈 */
    private fun vibrate(durationMs: Long = 50) {
        try {
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            @Suppress("DEPRECATION")
            vibrator?.vibrate(durationMs)
        } catch (e: Exception) {
            Log.w(TAG, "Vibrate failed: ${e.message}")
        }
    }

    /**
     * 点击语音栏直接开始一轮对话。
     *
     * 本地唤醒词受模型限制（内置模型是英文 "hello world"），说中文不会触发；
     * 提供这条手动通路，既保证设备可用，也便于单独验证"录音→识别→回复"链路。
     */
    fun startManualListening() {
        if (!_state.value.isConnected) {
            Log.w(TAG, "未连接，忽略手动开始说话")
            _state.update { it.copy(wakeupStatus = "尚未连接服务器") }
            playBeep()
            return
        }
        if (_state.value.isRecording) {
            Log.d(TAG, "已在录音中，忽略重复点击")
            return
        }

        Log.i(TAG, "🎤 手动触发录音")
        playBeep()
        vibrate(40)
        _state.update { it.copy(isWakeupTriggered = true, wakeupStatus = "正在录音...") }

        // 录音期间释放唤醒引擎，避免两个录音通道互相抢占麦克风
        if (_state.value.isWakeupListening) {
            stopWakeupListening()
        }
        startRecordingAfterWakeup()
    }

    /**
     * 设置提示音生成器
     */
    private fun setupToneGenerator() {
        try {
            toneGenerator = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
        } catch (e: Exception) {
            Log.e(TAG, "ToneGenerator init failed", e)
        }
    }

    /**
     * VAD检测 - 检测静音
     */
    private fun checkVad(audioData: ByteArray) {
        val volume = calculateVolume(audioData)

        if (volume > currentSettings.vad.volumeThreshold) {
            // 有声音
            lastSoundTime = System.currentTimeMillis()
            if (isSilent) {
                Log.d(TAG, "VAD: 检测到声音恢复, 音量=$volume (阈值=${currentSettings.vad.volumeThreshold})")
            }
            isSilent = false
        } else {
            // 静音
            val silenceDuration = System.currentTimeMillis() - lastSoundTime
            if (silenceDuration > currentSettings.vad.silenceThreshold && !isSilent) {
                isSilent = true
                Log.i(TAG, "VAD: 检测到${silenceDuration}ms静音，停止录音（阈值=${currentSettings.vad.silenceThreshold}ms）")
                mainHandler.post {
                    stopRecordingAfterVad()
                }
            } else if (silenceDuration > 1000 && silenceDuration % 1000 < 100) {
                // 每秒输出一次静音进度
                Log.d(TAG, "VAD: 静音持续${silenceDuration}ms, 音量=$volume (阈值=${currentSettings.vad.volumeThreshold})")
            }
        }
    }

    /**
     * 计算音量
     */
    private fun calculateVolume(audioData: ByteArray): Int {
        var sum = 0L
        for (i in audioData.indices step 2) {
            if (i + 1 < audioData.size) {
                val sample = (audioData[i].toInt() and 0xFF) or
                            ((audioData[i + 1].toInt() and 0xFF) shl 8)
                sum += abs(sample.toShort().toInt())
            }
        }
        return if (audioData.isNotEmpty()) (sum / (audioData.size / 2)).toInt() else 0
    }

    /**
     * 启动VAD定期检查
     */
    private fun startVadCheck() {
        Log.i(TAG, "⏰ VAD检查已启动")
        vadCheckRunnable = object : Runnable {
            override fun run() {
                val isRec = _state.value.isRecording
                Log.d(TAG, "⏰ VAD Timer检查: isRecording=$isRec")

                if (isRec) {
                    val silenceDuration = System.currentTimeMillis() - lastSoundTime
                    Log.d(TAG, "⏰ VAD Timer: 静音时长=${silenceDuration}ms, 阈值=${currentSettings.vad.silenceThreshold}ms")

                    if (silenceDuration > currentSettings.vad.silenceThreshold && !isSilent) {
                        isSilent = true
                        Log.i(TAG, "⏰ VAD Timer: 检测到${silenceDuration}ms静音，停止录音")
                        stopRecordingAfterVad()
                    } else {
                        vadHandler.postDelayed(this, 500) // 每500ms检查一次
                    }
                } else {
                    Log.w(TAG, "⏰ VAD Timer: 录音已停止，停止检查")
                }
            }
        }
        vadHandler.postDelayed(vadCheckRunnable!!, 500)
    }

    /**
     * VAD检测到静音后停止录音，播放缓冲的AI音频
     */
    private fun stopRecordingAfterVad() {
        vadCheckRunnable?.let {
            vadHandler.removeCallbacks(it)
            Log.i(TAG, "⏰ VAD检查已停止（VAD自动停止）")
        }

        if (_state.value.isRecording && _state.value.currentState == AssistantState.RECORDING) {
            // 停止录音
            audioRecorder.stop()
            webSocketManager.sendAudioEnd()
            webSocketManager.sendListenStop()
            clearWaveform()

            Log.i(TAG, "⏰ VAD检测到3秒静音，停止录音")

            // 检查是否有缓冲的AI音频
            if (audioBuffer.isNotEmpty()) {
                Log.i(TAG, "▶️ [RECORDING → PLAYING] 播放缓冲的${audioBuffer.size}块AI音频")

                // 🔑 状态转换: RECORDING → PLAYING
                _state.update {
                    it.copy(
                        isRecording = false,
                        recordingSeconds = 0f,
                        currentState = AssistantState.PLAYING,
                        isSpeaking = true,
                        wakeupStatus = "AI回复中..."
                    )
                }

                // 播放所有缓冲的音频
                audioBuffer.forEach { data ->
                    audioPlayer.enqueue(data)
                }
                audioBuffer.clear()
                Log.i(TAG, "🗑️ 清空音频缓冲区")
            } else {
                // 让用户在20秒内可继续说话，而非立即回到需重新唤醒的状态
                Log.i(TAG, "⚠️ 没有缓冲的AI音频，进入连续对话等待窗口")
                enterContinuousConversationWindow()
            }
        }
    }

    /**
     * 重置唤醒状态
     */
    private fun resetWakeup() {
        _state.update {
            it.copy(
                isWakeupTriggered = false,
                emotion = "😶"
            )
        }
        // 重新开始监听唤醒词
        startWakeupListening()
    }

    /**
     * 进入连续对话等待窗口：一轮对话结束后调用。
     * - 状态保持"已唤醒"(isWakeupTriggered=true)，但切回 IDLE 显示等待用户输入；
     * - 不重新开启唤醒词监听（麦克风不能被唤醒引擎占用）；
     * - 启动 audioRecorder 做纯音量检测（sendAudioEnabled=false，不推流）；
     * - 20 秒内用户开口 → [onContinuousSpeechDetected] 续接对话；否则 [onContinuousTimeout] 回未唤醒。
     */
    private fun enterContinuousConversationWindow() {
        // 取消可能存在的旧窗口
        cancelContinuousTimeout()

        if (!_state.value.isConnected) {
            Log.w(TAG, "未连接，跳过连续对话窗口，直接回未唤醒")
            backToIdleAndWakeup()
            return
        }

        isContinuousWaiting = true
        sendAudioEnabled = false
        speechOnsetDetector.reset()

        _state.update {
            it.copy(
                currentState = AssistantState.IDLE,
                isRecording = false,
                isSpeaking = false,
                recordingSeconds = 0f,
                isWakeupTriggered = true,
                wakeupStatus = "请继续说话（${CONTINUOUS_WAIT_MS / 1000}秒）...",
                emotion = "👂"
            )
        }

        // TTS 尾音忽略窗口：1 秒内的声音不视为用户开口（播放器/扬声器余音常延后于此）
        continuousIgnoreUntil = System.currentTimeMillis() + 1000

        // 启动轻量录音做音量检测（不推流）。避免与唤醒引擎抢占麦克风：本窗口期间唤醒引擎保持停止。
        if (!audioRecorder.isRecording()) {
            if (audioRecorder.start(context)) {
                Log.i(TAG, "🎧 连续对话窗口：麦克风监听已启动")
            } else {
                Log.w(TAG, "连续对话窗口：麦克风启动失败，回未唤醒")
                onContinuousTimeout()
                return
            }
        }
        lastSoundTime = System.currentTimeMillis()
        isSilent = true

        // 20 秒超时
        continuousTimeoutRunnable = Runnable { onContinuousTimeout() }
        continuousHandler.postDelayed(continuousTimeoutRunnable!!, CONTINUOUS_WAIT_MS)
        Log.i(TAG, "⏰ 连续对话窗口已开启（${CONTINUOUS_WAIT_MS / 1000}秒）")
    }

    /** 连续对话窗口内检测到用户开口：取消超时，开启新一轮正式录音对话 */
    private fun onContinuousSpeechDetected() {
        if (!isContinuousWaiting) return
        Log.i(TAG, "🗣️ 连续对话命中，续接新一轮对话")
        cancelContinuousTimeout()
        isContinuousWaiting = false
        sendAudioEnabled = true
        speechOnsetDetector.reset()
        // audioRecorder 已在运行，直接发 listen start 进入录音态
        webSocketManager.sendListenStart()
        _state.update {
            it.copy(
                isRecording = true,
                recordingSeconds = 0f,
                currentState = AssistantState.RECORDING,
                wakeupStatus = "正在录音...",
                emotion = "👂"
            )
        }
        lastSoundTime = System.currentTimeMillis()
        isSilent = false
        startVadCheck()
        Log.i(TAG, "🎤 [连续对话 → RECORDING] 已续接")
    }

    /** 20 秒超时：退出连续对话窗口，回到未唤醒并重启唤醒词监听 */
    private fun onContinuousTimeout() {
        if (!isContinuousWaiting) return
        Log.i(TAG, "⏰ 连续对话窗口超时（${CONTINUOUS_WAIT_MS / 1000}秒无输入），回到未唤醒状态")
        isContinuousWaiting = false
        sendAudioEnabled = true
        speechOnsetDetector.reset()
        // 停止用于音量检测的录音
        if (audioRecorder.isRecording()) {
            audioRecorder.stop()
        }
        clearWaveform()
        backToIdleAndWakeup()
    }

    /**
     * 回到 IDLE 未唤醒状态并重新开启唤醒词监听。
     *
     * 延迟 1200ms 是必须的：录音器 stop() 之后系统释放麦克风有滞后，
     * 若立刻启动唤醒引擎会拿到 STATE_UNINITIALIZED 的 AudioRecord，
     * 表现为"唤醒再也唤不醒"。延迟之外还有 [scheduleWakeupRetry] 兜底。
     */
    private fun backToIdleAndWakeup() {
        _state.update {
            it.copy(
                currentState = AssistantState.IDLE,
                isRecording = false,
                isSpeaking = false,
                recordingSeconds = 0f,
                isWakeupTriggered = false,
                wakeupStatus = "等待唤醒",
                emotion = "😶"
            )
        }
        startWakeupListeningDelayed(1200)
    }

    /** 延迟启动唤醒监听（期间若被新的唤醒/录音打断，[startWakeupListening] 会自行校正状态） */
    private fun startWakeupListeningDelayed(delayMs: Long) {
        cancelWakeupRetry()
        wakeupRetryRunnable = Runnable { startWakeupListening() }
        mainHandler.postDelayed(wakeupRetryRunnable!!, delayMs)
    }

    private fun cancelContinuousTimeout() {
        continuousTimeoutRunnable?.let { continuousHandler.removeCallbacks(it) }
        continuousTimeoutRunnable = null
    }

    /**
     * 执行网络健康检测
     * 检测互联网连接和服务器可达性
     */
    fun performHealthCheck() {
        viewModelScope.launch {
            Log.i(TAG, "🏥 开始执行健康检测...")
            val result = networkHealthChecker.performHealthCheck()

            // 更新状态
            _state.update { it.copy(healthCheck = result) }

            // 记录结果
            Log.i(TAG, "🏥 健康检测完成:")
            Log.i(TAG, "  📡 互联网: ${if (result.internetConnected) "✓ 连接正常 (${result.internetLatency}ms)" else "✗ 连接失败"}")
            Log.i(TAG, "  🖥️ 服务器: ${if (result.serverReachable) "✓ 可达 (${result.serverLatency}ms)" else "✗ 不可达"}")
            if (result.errorMessage != null) {
                Log.w(TAG, "  ⚠️ 错误: ${result.errorMessage}")
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        activationJob?.cancel()
        mainHandler.removeCallbacks(activationRunnable)
        disconnect()
        wakeupManager.release()
        toneGenerator?.release()
        toneGenerator = null
        vadCheckRunnable?.let { vadHandler.removeCallbacks(it) }
        cancelContinuousTimeout()
        cancelWakeupRetry()
        runCatching { context.unregisterReceiver(screenOnReceiver) }
    }
}
