package com.lumi.assistant.ui.content

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lumi.assistant.ui.components.CompanionFace
import com.lumi.assistant.ui.components.CompanionMood
import com.lumi.assistant.viewmodel.AssistantState
import com.lumi.assistant.viewmodel.VoiceAssistantState
import kotlin.math.min

/**
 * 待机主视觉：只有角色表情。
 *
 * 时间/日期/天气已上移到左上角（见 TopInfoBar），对话内容在底部语音栏，
 * 所以这里整块空间都留给角色，让它成为画面主体。
 *
 * 上下留白是为了避开左上角信息条和底部对话区，
 * 因此在 BoxWithConstraints 里按可用宽高取较小值，任何屏幕都不会溢出。
 */
@Composable
fun IdleModeContent(
    assistantState: VoiceAssistantState,
    modifier: Modifier = Modifier
) {
    val mood = remember(assistantState) { assistantState.toCompanionMood() }
    // 说话/聆听时用实时音量驱动光晕，静默时给一个稳定的低值
    val level = remember(assistantState.waveformBars) {
        val recent = assistantState.waveformBars.takeLast(8)
        if (recent.isEmpty()) 0f else (recent.sum() / recent.size).coerceIn(0f, 1f)
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // 底部要同时容纳"对话区（状态行+一行提问+三行回答）"和可能出现的音乐卡片，
        // 所以留白按是否有音乐分档；角色尺寸取宽高较小值，任何屏幕都不会溢出。
        val hasMusic = assistantState.music != null
        val faceSize = min(
            maxWidth.value * 0.88f,
            maxHeight.value * (if (hasMusic) 0.30f else 0.56f)
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 62.dp, bottom = if (hasMusic) 292.dp else 196.dp),
            contentAlignment = Alignment.Center
        ) {
            CompanionFace(
                mood = mood,
                level = level,
                modifier = Modifier.size(faceSize.dp)
            )
        }
    }
}

/**
 * 由对话状态推导角色表情。
 *
 * 优先级：离线 > 在听 > 说话 > 思考 > 待机。
 * "在听"排在"说话"前面是因为录音/连续等待时即使扬声器还有余音，
 * 用户最该知道的是"它在听我说话"。
 */
private fun VoiceAssistantState.toCompanionMood(): CompanionMood = when {
    !isConnected -> CompanionMood.OFFLINE
    isRecording || isContinuousWaiting -> CompanionMood.LISTENING
    isSpeaking -> CompanionMood.SPEAKING
    currentState == AssistantState.PLAYING -> CompanionMood.THINKING
    else -> CompanionMood.IDLE
}
