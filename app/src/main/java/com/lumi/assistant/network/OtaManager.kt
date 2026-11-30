package com.lumi.assistant.network

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

// $XBH_AI_PATCH_BEGIN official-xiaozhi-ota: 官方小智 OTA 激活管理器

/**
 * 官方小智 OTA 激活管理器
 *
 * 对齐 xiaozhi-esp32 固件 ota.cc 协议：
 *  1. GET/POST <OTA_URL> 带设备头 → 响应 activation.code(6位) / websocket 配置
 *  2. 未绑定时 POST <OTA_URL>/activate body "{}" 轮询：200=成功，202=等待
 *  3. 绑定成功后重新请求 OTA 拿到 websocket.url + token
 *  4. token 走 WebSocket 的 Authorization: Bearer 头，不拼进 URL
 *
 * 设备标识（Device-Id = MAC, Client-Id = UUID）持久化，确保重启后仍绑定同一设备。
 */
@Singleton
class OtaManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "OtaManager"

        /** 官方 OTA 默认地址（来自 xiaozhi-esp32 Kconfig CONFIG_OTA_URL） */
        const val OTA_URL = "https://api.tenclass.net/xiaozhi/ota/"

        private const val PREFS_NAME = "xiaozhi_ota"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_CLIENT_ID = "client_id"
        private const val KEY_TOKEN = "token"
        private const val KEY_WS_URL = "ws_url"
        private const val KEY_WS_VERSION = "ws_version"
        private const val KEY_ACTIVATION_CODE = "activation_code"

        private val JSON_MEDIA = "application/json".toMediaType()
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()

    init {
        // 设备标识只生成一次并持久化（固件里 Device-Id 是 MAC，Client-Id 是 UUID）
        if (prefs.getString(KEY_DEVICE_ID, null).isNullOrEmpty()) {
            prefs.edit()
                .putString(KEY_DEVICE_ID, generateMac())
                .putString(KEY_CLIENT_ID, UUID.randomUUID().toString())
                .apply()
            Log.i(TAG, "已生成设备标识: deviceId=$deviceId, clientId=$clientId")
        }
    }

    val deviceId: String get() = prefs.getString(KEY_DEVICE_ID, "") ?: ""
    val clientId: String get() = prefs.getString(KEY_CLIENT_ID, "") ?: ""
    val token: String get() = prefs.getString(KEY_TOKEN, "") ?: ""
    val wsUrl: String get() = prefs.getString(KEY_WS_URL, "") ?: ""
    val wsVersion: Int get() = prefs.getInt(KEY_WS_VERSION, 1)
    val isBound: Boolean get() = token.isNotEmpty() && wsUrl.isNotEmpty()
    val cachedCode: String? get() = prefs.getString(KEY_ACTIVATION_CODE, null)

    /** 展示用 User-Agent，固件里是 SystemInfo::GetUserAgent() */
    private val userAgent: String
        get() = "Xiaozhi/2.5.2 (LumiAssistant; Android ${Build.VERSION.RELEASE}; $deviceId)"

    /**
     * 请求 OTA check version
     * @return Bound / NeedActivation / ServerReady / Failed
     */
    suspend fun checkVersion(): OtaResult = withContext(Dispatchers.IO) {
        try {
            // 请求体：模拟固件 board.GetSystemInfoJson() + protocol 能力
            val body = gson.toJson(
                mapOf(
                    "version" to 2,
                    "language" to "zh-CN",
                    "device_model" to "LumiAssistant",
                    "device_id" to deviceId,
                    "protocol" to mapOf(
                        "v" to 1,
                        "type" to "websocket"
                    )
                )
            )

            val request = Request.Builder()
                .url(OTA_URL)
                .headers(buildCommonHeaders())
                .post(body.toRequestBody(JSON_MEDIA))
                .build()

            Log.i(TAG, "OTA 请求: $OTA_URL, deviceId=$deviceId")
            client.newCall(request).execute().use { response ->
                val responseBody = response.body?.string().orEmpty()
                Log.i(TAG, "OTA 响应: code=${response.code}, body=${responseBody.take(300)}")

                if (response.code != 200) {
                    return@withContext OtaResult.Failed("OTA 请求失败: HTTP ${response.code}")
                }

                val ota = try {
                    gson.fromJson(responseBody, OtaResponse::class.java)
                } catch (e: Exception) {
                    Log.e(TAG, "OTA 响应解析失败", e)
                    return@withContext OtaResult.Failed("OTA 响应解析失败: ${e.message}")
                }

                // 优先：已下发 websocket 配置（含 token）→ 已绑定
                if (ota.websocket != null && !ota.websocket.token.isNullOrEmpty()) {
                    Log.i(TAG, "OTA 下发 websocket 配置，设备已绑定")
                    saveBoundConfig(ota.websocket)
                    return@withContext OtaResult.Bound(ota.websocket)
                }

                // 其次：下发 activation.code → 需要用户去控制台绑定
                if (ota.activation != null && !ota.activation.code.isNullOrEmpty()) {
                    val act = ota.activation
                    Log.i(TAG, "收到激活码: ${act.code}, message=${act.message}, challenge=${act.challenge?.take(8)}...")
                    prefs.edit().putString(KEY_ACTIVATION_CODE, act.code).apply()
                    return@withContext OtaResult.NeedActivation(act)
                }

                // 只有 status/message（请求未被识别为设备）→ 服务端就绪但无设备信息
                Log.w(TAG, "OTA 未返回 websocket 或 activation 字段: $responseBody")
                return@withContext OtaResult.ServerReady(ota.message)
            }
        } catch (e: Exception) {
            Log.e(TAG, "OTA 请求异常", e)
            return@withContext OtaResult.Failed("OTA 请求异常: ${e.message}")
        }
    }

    /**
     * 向 <OTA_URL>/activate 提交激活应答
     * 固件：无 eFuse 序列号时 body 为 "{}"；200=成功，202=未绑定等待
     */
    suspend fun activate(): ActivationCheckResult = withContext(Dispatchers.IO) {
        try {
            // 固件在 challenge 存在时会提交 HMAC；本设备无 eFuse 序列号，按 v1 提交 "{}"
            val payload = "{}"
            val url = if (OTA_URL.endsWith("/")) "${OTA_URL}activate" else "$OTA_URL/activate"

            val request = Request.Builder()
                .url(url)
                .headers(buildCommonHeaders())
                .post(payload.toRequestBody(JSON_MEDIA))
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                Log.d(TAG, "activate 轮询: HTTP ${response.code}, body=${body.take(100)}")
                when (response.code) {
                    200 -> ActivationCheckResult.Bound
                    202 -> ActivationCheckResult.Waiting
                    else -> ActivationCheckResult.Error("激活失败: HTTP ${response.code}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "activate 请求异常", e)
            return@withContext ActivationCheckResult.Error("activate 异常: ${e.message}")
        }
    }

    /** 保存绑定配置 */
    fun saveBoundConfig(config: OtaWebsocketConfig) {
        val url = config.url ?: return
        val token = config.token ?: return
        prefs.edit()
            .putString(KEY_TOKEN, token)
            .putString(KEY_WS_URL, url)
            .putInt(KEY_WS_VERSION, config.version ?: 1)
            .putString(KEY_ACTIVATION_CODE, null)
            .apply()
        Log.i(TAG, "已保存绑定: url=$url, version=${config.version}, token=${token.take(8)}...")
    }

    /** 清除绑定（重新激活） */
    fun clearBinding() {
        prefs.edit()
            .putString(KEY_TOKEN, null)
            .putString(KEY_WS_URL, null)
            .putString(KEY_ACTIVATION_CODE, null)
            .apply()
        Log.i(TAG, "已清除绑定")
    }

    private fun buildCommonHeaders(): okhttp3.Headers {
        return okhttp3.Headers.Builder()
            .add("Activation-Version", "1")   // 无 eFuse 序列号 → v1
            .add("Device-Id", deviceId)
            .add("Client-Id", clientId)
            .add("User-Agent", userAgent)
            .add("Accept-Language", "zh-CN")
            .add("Content-Type", "application/json")
            .build()
    }

    private fun generateMac(): String {
        return (1..6).map { String.format("%02X", (0..255).random()) }.joinToString(":")
    }

    /** 激活轮询结果 */
    sealed class ActivationCheckResult {
        object Bound : ActivationCheckResult()
        object Waiting : ActivationCheckResult()
        data class Error(val message: String) : ActivationCheckResult()
    }
}
// $XBH_AI_PATCH_END official-xiaozhi-ota
