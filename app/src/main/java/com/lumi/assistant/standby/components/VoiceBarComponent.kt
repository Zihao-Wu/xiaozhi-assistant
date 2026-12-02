package com.lumi.assistant.standby.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.assistant.model.Message
import com.lumi.assistant.ui.components.WaveformVisualization
import com.lumi.assistant.viewmodel.AssistantState

/**
 * 语音栏组件。
 *
 * 设计目标：任何时候用户都能一眼看出设备处于哪个环节。
 * 原先只有一句固定的"轻点说话 · 或说 'xxx'"，分不清是"正在听"、"AI 在回答"
 * 还是"已经回到等唤醒"，用户说第二句话没反应时会认为是坏了。
 *
 * 状态优先级：
 * 1. 未连接          → 橙色，正在重连
 * 2. 录音中          → 绿色 + 波形，"我在听，请说…"
 * 3. 连续对话等待窗口 → 绿色，明确倒计时，"我在听，请继续说（还剩 N 秒）"
 * 4. AI 播报中       → 蓝色，"正在回答…"
 * 5. 其余            → 灰色，提示唤醒词与点击入口
 */
@Composable
fun VoiceBarComponent(
    assistantState: AssistantState,
    isRecording: Boolean,
    isContinuousWaiting: Boolean,
    continuousRemainSeconds: Int,
    isSpeaking: Boolean,
    isConnected: Boolean,
    waveformBars: List<Float>,
    messages: List<Message>,
    wakeupKeyword: String,
    modifier: Modifier = Modifier,
    onTap: () -> Unit = {}
) {
    val listeningColor = Color(0xFF4ADE80)   // 绿：在听
    val speakingColor = Color(0xFF60A5FA)    // 蓝：AI 在说
    val offlineColor = Color(0xFFFFA94D)     // 橙：断线

    val statusText: String
    val statusColor: Color
    when {
        !isConnected -> {
            statusText = "未连接 · 正在重连…"
            statusColor = offlineColor
        }
        isRecording -> {
            statusText = "我在听，请说…"
            statusColor = listeningColor
        }
        isSpeaking -> {
            statusText = "小智正在回答…"
            statusColor = speakingColor
        }
        // PLAYING 但还没出声：服务端在处理/生成回复。
        // 漏了这一档会落到 else，显示"说 xxx 唤醒我"，与中间角色的思考表情互相矛盾。
        assistantState == AssistantState.PLAYING -> {
            statusText = "小智正在想…"
            statusColor = speakingColor
        }
        isContinuousWaiting -> {
            statusText = "我在听，请继续说 · 还剩 ${continuousRemainSeconds} 秒"
            statusColor = listeningColor
        }
        else -> {
            statusText = "说 \"$wakeupKeyword\" 唤醒我 · 或轻点这里"
            statusColor = Color.White.copy(alpha = 0.65f)
        }
    }

    // 只有在不录音的时候才展示对话内容，录音时优先给波形留空间
    val lastMessage = messages.lastOrNull()?.content.orEmpty()
    val showMessage = !isRecording && lastMessage.isNotEmpty()

    Surface(
        modifier = modifier
            .heightIn(min = 80.dp)
            .clickable { onTap() },
        shape = RoundedCornerShape(16.dp),
        color = Color.White.copy(alpha = 0.1f),
        border = if (isRecording || isContinuousWaiting) {
            BorderStroke(1.dp, statusColor.copy(alpha = 0.45f))
        } else {
            null
        }
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // 录音中：波形铺满整个语音栏
            if (isRecording) {
                WaveformVisualization(
                    waveformBars = waveformBars,
                    modifier = Modifier.fillMaxWidth().height(80.dp)
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = if (isRecording) 8.dp else 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 状态圆点：只有"在听"时做成实心高亮，便于远距离一眼识别
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(
                                color = if (isRecording || isContinuousWaiting) {
                                    statusColor
                                } else {
                                    statusColor.copy(alpha = 0.5f)
                                },
                                shape = CircleShape
                            )
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = statusText,
                        fontSize = 13.sp,
                        color = statusColor,
                        fontWeight = if (isRecording || isContinuousWaiting) {
                            FontWeight.Medium
                        } else {
                            FontWeight.Normal
                        },
                        maxLines = 1,
                        textAlign = TextAlign.Center
                    )
                }

                if (showMessage) {
                    Text(
                        text = lastMessage,
                        fontSize = 15.sp,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        maxLines = 2
                    )
                }
            }
        }
    }
}
