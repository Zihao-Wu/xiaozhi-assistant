package com.lumi.assistant.model

/**
 * 音乐播放信息，供首页媒体卡片展示。
 *
 * 小智协议本身不下发曲目元数据（服务端只推 Opus 音频流），
 * 所以 title/artist 是从服务端返回的文本里解析出来的（如"好的，为你播放《晴天》- 周杰伦"），
 * 解析不到时退回中性文案。
 *
 * [durationMs] 为 0 表示总时长未知，此时界面显示"已播放 mm:ss"而不是硬造一个假进度。
 */
data class MusicInfo(
    val title: String,
    val artist: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isPlaying: Boolean = true,
    /**
     * 当前这句歌词。
     *
     * 协议本身不下发歌词，这里取自播放期间服务端下发的文本句子（每句一行），
     * 拿不到就留空，卡片不显示歌词行——不硬编造内容。
     */
    val lyric: String = ""
) {
    /** 总时长已知时才画确定进度，否则用不确定动画 */
    val hasDuration: Boolean get() = durationMs > 0L
}
