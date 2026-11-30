package com.lumi.assistant.network

import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.*
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private const val TAG = "WebSocketManager"

// $XBH_AI_PATCH_BEGIN official-xiaozhi-ota: 接入官方 OTA 设备标识与 token
class WebSocketManager(
    private val otaManager: OtaManager
) {
    private companion object {
        /** 握手成功后极短时间内被断开 → 判定为服务端拒绝（token 失效），官方云返回 1005 */
        private const val INSTANT_CLOSE_THRESHOLD_MS = 3000L
        /** 连续被拒多少次后停止重连，转交上层重新激活 */
        private const val MAX_CONSECUTIVE_REJECTIONS = 2
    }

    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val reconnectHandler = Handler(Looper.getMainLooper())
    private val reconnectRunnable = Runnable { attemptReconnect() }

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var connected = false

    /**
     * 连接代号：每建一次连接自增。回调里持有建连时的代号，与当前值不一致就直接丢弃。
     * 这是消除"旧 socket 回调继续调度重连"的关键——否则一次失败会被多条回调重复计数。
     */
    private var generation = 0

    private var sessionId: String? = null
    // 设备标识改为 OTA 持久化值，保证重启后仍是同一设备
    private val deviceId get() = otaManager.deviceId
    private val clientId get() = otaManager.clientId

    // 自动重连相关
    private var currentWsUrl: String? = null

    @Volatile
    private var shouldReconnect = false

    /** 本轮连续重连次数（连接成功即清零） */
    private var reconnectAttempts = 0
    private val maxReconnectAttempts = 10

    /** 本次连接 onOpen 的时间戳，用于识别"刚连上就被踢" */
    private var openedAt = 0L

    /** 连续被服务端拒绝的次数，达到阈值判定 token 失效 */
    private var consecutiveRejections = 0

    // 回调
    var onConnectionStateChange: ((Boolean) -> Unit)? = null
    var onTextMessage: ((JSONObject) -> Unit)? = null
    var onBinaryMessage: ((ByteArray) -> Unit)? = null
    var onSttResult: ((String) -> Unit)? = null
    var onLlmResponse: ((String) -> Unit)? = null
    var onTtsStateChange: ((Boolean) -> Unit)? = null
    var onEmotionChange: ((String) -> Unit)? = null
    var onTtsSentence: ((String) -> Unit)? = null

    /** token 被服务端判定失效（连上即被断开）→ 由上层清除绑定并重新激活 */
    var onAuthRejected: (() -> Unit)? = null

    fun connect(wsUrl: String) {
        // 保存URL用于重连
        currentWsUrl = wsUrl
        shouldReconnect = true
        reconnectAttempts = 0
        consecutiveRejections = 0

        // 取消之前的重连尝试
        reconnectHandler.removeCallbacks(reconnectRunnable)

        openSocket()
    }

    @Synchronized
    private fun openSocket() {
        val wsUrl = currentWsUrl ?: return
        val myGeneration = ++generation

        // 先关掉上一个 socket：只置空引用不会断开底层连接，旧连接会继续触发回调
        webSocket?.let { old ->
            Log.d(TAG, "关闭上一个连接 (gen=${myGeneration - 1})")
            old.cancel()
        }
        webSocket = null

        // 官方协议：直接使用 OTA 下发的完整 url，不再拼 ?device-id=
        // 认证走 HTTP 头：Authorization: Bearer <token>
        Log.d(TAG, "Connecting to: $wsUrl (attempt ${reconnectAttempts + 1}, gen=$myGeneration)")

        val requestBuilder = Request.Builder()
            .url(wsUrl)
            .addHeader("Device-Id", deviceId)
            .addHeader("Client-Id", clientId)
            .addHeader("Protocol-Version", otaManager.wsVersion.toString())

        val token = otaManager.token
        if (token.isNotEmpty()) {
            val authValue = if (token.contains(" ")) token else "Bearer $token"
            requestBuilder.addHeader("Authorization", authValue)
            Log.d(TAG, "已附带 Authorization 头: ${authValue.take(12)}...")
        } else {
            Log.w(TAG, "token 为空，连接可能被服务端拒绝")
        }

        webSocket = client.newWebSocket(requestBuilder.build(), listener(myGeneration))
    }

    /** 统一构造监听器，所有回调先校验连接代号，过期回调一律忽略 */
    private fun listener(myGeneration: Int) = object : WebSocketListener() {

        private fun stale() = myGeneration != generation

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (stale()) {
                Log.d(TAG, "忽略过期连接的 onOpen (gen=$myGeneration)")
                return
            }
            Log.i(TAG, "WebSocket connected successfully (gen=$myGeneration)")
            connected = true
            openedAt = System.currentTimeMillis()
            reconnectAttempts = 0 // 连接成功，重置本轮重连计数
            onConnectionStateChange?.invoke(true)
            sendHelloMessage()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (stale()) return
            Log.d(TAG, "Received text: $text")
            handleTextMessage(text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (stale()) return
            Log.d(TAG, "Received binary: ${bytes.size} bytes")
            onBinaryMessage?.invoke(bytes.toByteArray())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            if (stale()) return
            Log.w(TAG, "WebSocket closing: $code - $reason")
            // 仅完成关闭握手，重连由 onClosed 单一路径负责，避免两条回调各调度一次
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (stale()) return
            Log.w(TAG, "WebSocket closed: $code - $reason")
            handleDisconnected(code, reason)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (stale()) return
            Log.e(TAG, "WebSocket failure: ${t.message}", t)
            handleDisconnected(-1, t.message)
        }
    }

    /**
     * 连接结束的唯一出口。
     *
     * code: -1 表示连接失败（未建立），其余为关闭码。
     */
    private fun handleDisconnected(code: Int, reason: String?) {
        connected = false
        webSocket = null
        onConnectionStateChange?.invoke(false)

        val livedMs = if (openedAt > 0) System.currentTimeMillis() - openedAt else 0L
        openedAt = 0L

        // 正常关闭：用户主动断开或服务端正常下线，不重连
        if (code == 1000) {
            Log.i(TAG, "连接正常关闭，不重连")
            return
        }

        // 握手成功但几乎立刻被断开 → 多半是 token 被服务端拒绝（官方云用 1005）
        val rejected = livedMs in 1..INSTANT_CLOSE_THRESHOLD_MS ||
            code == 1005 || code == 4001 || code == 4003
        if (rejected) {
            consecutiveRejections++
            Log.w(
                TAG,
                "连接建立 ${livedMs}ms 即被断开 (code=$code, reason=$reason)，" +
                    "连续第 $consecutiveRejections/$MAX_CONSECUTIVE_REJECTIONS 次"
            )
            if (consecutiveRejections >= MAX_CONSECUTIVE_REJECTIONS) {
                Log.e(TAG, "token 疑似失效，停止重连，转交上层重新激活")
                shouldReconnect = false
                consecutiveRejections = 0
                reconnectHandler.removeCallbacks(reconnectRunnable)
                onAuthRejected?.invoke()
                return
            }
        } else {
            consecutiveRejections = 0
        }

        scheduleReconnect()
    }

    private fun scheduleReconnect() {
        if (!shouldReconnect) return
        if (reconnectAttempts >= maxReconnectAttempts) {
            Log.e(TAG, "Max reconnect attempts reached, giving up")
            return
        }

        // 同一时刻只允许一个待执行的重连任务，重复调度直接覆盖
        reconnectHandler.removeCallbacks(reconnectRunnable)

        reconnectAttempts++
        val delayMs = minOf(1000L * reconnectAttempts, 30000L) // 最多延迟30秒
        Log.i(TAG, "Scheduling reconnect in ${delayMs}ms (attempt $reconnectAttempts/$maxReconnectAttempts)")

        reconnectHandler.postDelayed(reconnectRunnable, delayMs)
    }

    private fun attemptReconnect() {
        if (!shouldReconnect) {
            Log.d(TAG, "重连已被取消，跳过")
            return
        }
        Log.i(TAG, "Attempting to reconnect...")
        openSocket()
    }

    fun disconnect() {
        Log.i(TAG, "User initiated disconnect")
        shouldReconnect = false // 禁止自动重连
        reconnectHandler.removeCallbacks(reconnectRunnable) // 取消待执行的重连
        generation++ // 让所有在途回调失效

        val ws = webSocket
        webSocket = null
        connected = false
        sessionId = null
        currentWsUrl = null

        ws?.close(1000, "User disconnect")
        onConnectionStateChange?.invoke(false)
    }

    fun isConnected(): Boolean = connected

    private fun sendHelloMessage() {
        // 官方固件 GetHelloMessage() 格式：type/version/transport/audio_params
        val audioParams = JSONObject().apply {
            put("format", "opus")
            put("sample_rate", 16000)
            put("channels", 1)
            put("frame_duration", 60)
        }
        val hello = JSONObject().apply {
            put("type", "hello")
            put("version", otaManager.wsVersion)
            put("transport", "websocket")
            put("audio_params", audioParams)
        }
        Log.d(TAG, "发送 hello: $hello")
        webSocket?.send(hello.toString())
    }

    fun sendListenStart() {
        val msg = JSONObject().apply {
            put("type", "listen")
            put("mode", "manual")
            put("state", "start")
        }
        webSocket?.send(msg.toString())
    }

    fun sendListenStop() {
        val msg = JSONObject().apply {
            put("type", "listen")
            put("mode", "manual")
            put("state", "stop")
        }
        webSocket?.send(msg.toString())
    }

    fun sendTextMessage(text: String) {
        val msg = JSONObject().apply {
            put("type", "listen")
            put("mode", "manual")
            put("state", "detect")
            put("text", text)
        }
        webSocket?.send(msg.toString())
    }

    fun sendAbort() {
        sessionId?.let { sid ->
            val msg = JSONObject().apply {
                put("session_id", sid)
                put("type", "abort")
                put("reason", "wake_word_detected")
            }
            webSocket?.send(msg.toString())
        }
    }

    fun sendAudioData(data: ByteArray) {
        webSocket?.send(ByteString.of(*data))
    }

    fun sendAudioEnd() {
        webSocket?.send(ByteString.of(*ByteArray(0)))
    }

    private fun handleTextMessage(text: String) {
        val json = JSONObject(text)
        onTextMessage?.invoke(json)

        when (json.optString("type")) {
            "hello" -> {
                sessionId = json.optString("session_id")
            }
            "stt" -> {
                onSttResult?.invoke(json.optString("text"))
            }
            "llm" -> {
                val llmText = json.optString("text")
                onLlmResponse?.invoke(llmText)
                // 提取表情
                val emoji = extractEmoji(llmText)
                if (emoji.isNotEmpty()) {
                    onEmotionChange?.invoke(emoji)
                }
            }
            "tts" -> {
                when (json.optString("state")) {
                    "start" -> onTtsStateChange?.invoke(true)
                    "stop" -> onTtsStateChange?.invoke(false)
                    "sentence_start" -> {
                        val text = json.optString("text")
                        if (text.isNotEmpty()) {
                            onTtsSentence?.invoke(text)
                        }
                    }
                }
            }
        }
    }

    private fun extractEmoji(text: String): String {
        val emojiPattern = Regex("[\\p{So}\\p{Cn}]")
        return emojiPattern.find(text)?.value ?: ""
    }
}
