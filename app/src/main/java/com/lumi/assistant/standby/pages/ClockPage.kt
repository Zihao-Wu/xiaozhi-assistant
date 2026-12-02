package com.lumi.assistant.standby.pages

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.lumi.assistant.standby.StandbyPage
import com.lumi.assistant.ui.content.IdleModeContent
import com.lumi.assistant.viewmodel.VoiceAssistantState

/**
 * 时钟待机页。
 *
 * 只负责角色表情：时间/日期/天气在左上角（TopInfoBar），
 * 这样角色能以整块区域为中心，而不是被时钟挤到一边。
 */
class ClockPage : StandbyPage {

    override val pageId = "clock"
    override val pageName = "时钟"

    @Composable
    override fun Content(modifier: Modifier, state: VoiceAssistantState) {
        IdleModeContent(
            assistantState = state,
            modifier = modifier
        )
    }
}
