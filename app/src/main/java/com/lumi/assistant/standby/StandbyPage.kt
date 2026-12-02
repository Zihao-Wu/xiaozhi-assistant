package com.lumi.assistant.standby

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.lumi.assistant.viewmodel.VoiceAssistantState

/**
 * 待机页面接口
 * 所有待机页面必须实现此接口
 */
interface StandbyPage {
    /**
     * 页面唯一标识
     */
    val pageId: String

    /**
     * 页面显示名称
     */
    val pageName: String

    /**
     * 插槽配置
     * 声明该页面需要哪些浮动组件
     */
    val slotConfiguration: SlotConfiguration

    /**
     * 页面内容（Composable 函数）
     * 在 StandbyContainer 中会调用此方法渲染内容。
     *
     * [state] 由容器下传（而非页面自己 hiltViewModel()），
     * 避免 NavHost 内产生第二个 ViewModel 实例、重复去抢麦克风。
     */
    // Kotlin 2.0.21 Compose Compiler 对 interface 中带默认值的 @Composable 方法会抛
    // NotImplementedError: Unknown file（IrUtils.getFile），调用方改为显式传参
    @Composable
    fun Content(modifier: Modifier, state: VoiceAssistantState)
}
