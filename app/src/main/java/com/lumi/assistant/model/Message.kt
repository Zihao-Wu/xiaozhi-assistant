package com.lumi.assistant.model

data class Message(
    val id: Long = System.currentTimeMillis(),
    val content: String,
    val isFromUser: Boolean,
    val type: MessageType = MessageType.TEXT,
    /**
     * 系统提示（已连接 / 已断开等）。
     *
     * 这类内容以前是钉在页面顶部的一条状态条，永远占一行高度；
     * 现在作为普通消息进入列表，只在发生的时刻出现一次，滚上去就过去了。
     */
    val isSystem: Boolean = false
)

enum class MessageType {
    TEXT,
    VOICE
}
