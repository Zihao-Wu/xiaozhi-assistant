package com.lumi.assistant.network

import com.google.gson.annotations.SerializedName

// $XBH_AI_PATCH_BEGIN official-xiaozhi-ota: 官方小智 OTA 激活协议数据模型

/**
 * OTA check version 响应（官方 xiaozhi-esp32 协议）
 *
 * 对应固件 ota.cc 解析的字段：
 *   activation.message / code / challenge / timeout_ms
 *   websocket.url / token / version
 */
data class OtaResponse(
    @SerializedName("status")
    val status: String? = null,

    @SerializedName("message")
    val message: String? = null,

    @SerializedName("activation")
    val activation: OtaActivation? = null,

    @SerializedName("websocket")
    val websocket: OtaWebsocketConfig? = null,

    @SerializedName("mqtt")
    val mqtt: Map<String, Any>? = null
)

/** 激活信息：未绑定时下发 code/challenge，已绑定时通常无此字段 */
data class OtaActivation(
    @SerializedName("message")
    val message: String? = null,

    @SerializedName("code")
    val code: String? = null,

    @SerializedName("challenge")
    val challenge: String? = null,

    @SerializedName("timeout_ms")
    val timeoutMs: Long? = null
)

/** 官方 WebSocket 连接配置：url + token（token 走 Authorization: Bearer 头） */
data class OtaWebsocketConfig(
    @SerializedName("url")
    val url: String? = null,

    @SerializedName("token")
    val token: String? = null,

    @SerializedName("version")
    val version: Int? = null
)

/**
 * OTA 激活状态（UI 展示用）
 */
data class ActivationState(
    /** 是否已绑定设备并拿到 token */
    val isActivated: Boolean = false,
    /** 6 位验证码，未绑定时由服务端下发 */
    val code: String? = null,
    /** 服务端提示文字 */
    val message: String? = null,
    /** 是否正在请求/轮询 */
    val isLoading: Boolean = false,
    /** 错误信息 */
    val error: String? = null
)

/**
 * OTA 请求结果（内部使用）
 */
sealed class OtaResult {
    /** 已绑定：拿到 websocket 配置，可直接连接 */
    data class Bound(val config: OtaWebsocketConfig) : OtaResult()

    /** 未绑定：拿到验证码，等待用户在控制台绑定 */
    data class NeedActivation(val activation: OtaActivation) : OtaResult()

    /** 服务端仅返回健康检查信息（请求头不被识别时） */
    data class ServerReady(val message: String?) : OtaResult()

    /** 请求失败 */
    data class Failed(val error: String) : OtaResult()
}
// $XBH_AI_PATCH_END official-xiaozhi-ota
