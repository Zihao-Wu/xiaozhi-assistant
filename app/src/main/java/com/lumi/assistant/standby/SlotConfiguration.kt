package com.lumi.assistant.standby

/**
 * 完整的插槽配置（所有插槽）
 */
data class SlotConfiguration(
    val topSlot: SlotConfig = SlotConfig.Empty,
    val bottomSlot: SlotConfig = SlotConfig.Empty,
    val startSlot: SlotConfig = SlotConfig.Empty,
    val endSlot: SlotConfig = SlotConfig.Empty,
    val centerSlot: SlotConfig = SlotConfig.Empty
) {
    companion object {
        /**
         * 默认配置：状态栏 + 语音栏。
         *
         * 中间位置不再挂 VOICE_ASSISTANT：那个组件会把"已连接|已唤醒|录音中"这行字
         * 和 emoji 顶到画面正中，与时钟、日期重叠（以前靠整层 24dp 模糊掩盖，
         * 现在中间要放角色表情，模糊已移除，重叠就露出来了）。
         * 它要表达的信息，底部语音栏和中间角色都已经覆盖。
         */
        val Default = SlotConfiguration(
            topSlot = SlotConfig.Component(ComponentType.STATUS_BAR),
            bottomSlot = SlotConfig.Component(ComponentType.VOICE_BAR)
        )

        /**
         * 极简配置：仅显示状态栏
         */
        val Minimal = SlotConfiguration(
            topSlot = SlotConfig.Component(ComponentType.STATUS_BAR)
        )

        /**
         * 全屏配置：不显示任何浮动组件
         */
        val Fullscreen = SlotConfiguration()
    }
}
