package com.lumi.assistant.standby.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.assistant.model.Message
import com.lumi.assistant.ui.components.WaveformVisualization
import com.lumi.assistant.viewmodel.AssistantState

/**
 * 语音栏组件
 * 显示：唤醒提示 / 波纹动画 / 对话内容
 */
@Composable
fun VoiceBarComponent(
    assistantState: AssistantState,
    isRecording: Boolean,
    waveformBars: List<Float>,
    messages: List<Message>,
    wakeupKeyword: String,
    modifier: Modifier = Modifier,
    onTap: () -> Unit = {}
) {
    Surface(
        modifier = modifier
            .height(80.dp)
            // $XBH_AI_PATCH_BEGIN wake-feedback: 点击直接开始对话，绕开唤醒词限制
            .clickable { onTap() },
            // $XBH_AI_PATCH_END wake-feedback
        shape = RoundedCornerShape(16.dp),
        color = Color.White.copy(alpha = 0.1f)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            when {
                isRecording -> {
                    WaveformVisualization(
                        waveformBars = waveformBars,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                messages.isNotEmpty() -> {
                    // 既保留"可以点我说话"的入口提示，又显示最近一条回复，
                    // 否则对话过后这段提示会永久消失，用户不知道还能点。
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    ) {
                        Text(
                            text = "轻点说话 · 或说 '$wakeupKeyword'",
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.5f)
                        )
                        Text(
                            text = messages.lastOrNull()?.content.orEmpty(),
                            fontSize = 15.sp,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            maxLines = 2
                        )
                    }
                }
                else -> {
                    Text(
                        text = "轻点说话 · 或说 '$wakeupKeyword'",
                        fontSize = 14.sp,
                        color = Color.White.copy(alpha = 0.7f)
                    )
                }
            }
        }
    }
}
