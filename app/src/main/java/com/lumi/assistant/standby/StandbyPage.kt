package com.lumi.assistant.standby

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.lumi.assistant.viewmodel.VoiceAssistantState

/**
 * 待机页面接口。
 *
 * 页面只负责画自己的主体内容（当前只有角色表情）。时间/天气、对话区、媒体卡
 * 都由 [StandbyContainer] 在同一图层里统一摆放，页面不再声明插槽——
 * 插槽层会把组件按"顶/中/底"绝对定位，和页面内容叠成两层，
 * 一旦去掉遮罩就会互相压字（之前"时钟和已连接状态重叠"就是这么来的）。
 */
interface StandbyPage {
    /** 页面唯一标识 */
    val pageId: String

    /** 页面显示名称 */
    val pageName: String

    /**
     * 页面内容（Composable 函数）。
     *
     * [state] 由容器下传（而非页面自己 hiltViewModel()），
     * 避免 NavHost 内产生第二个 ViewModel 实例、重复去抢麦克风。
     */
    @Composable
    fun Content(modifier: Modifier, state: VoiceAssistantState)
}
