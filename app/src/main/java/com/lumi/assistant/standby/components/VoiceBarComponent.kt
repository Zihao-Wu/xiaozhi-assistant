package com.lumi.assistant.standby.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.assistant.model.Message
import com.lumi.assistant.ui.components.AutoScrollText
import com.lumi.assistant.viewmodel.AssistantState

/**
 * 底部对话区。
 *
 * 设计目标：
 * 1. 任何时候用户都能一眼看出设备处于哪个环节（等唤醒 / 在听 / 在想 / 在说 / 断线）；
 * 2. 对话内容直接可读——原先字号 15sp 只给 2 行、状态行还限 1 行，
 *    稍长一点的回复就被截断，用户只看到"小智正在回答…"。
 *
 * 状态优先级：未连接 > 录音中 > 播报中 > 思考中 > 连续等待 > 等唤醒
 */
@Composable
fun VoiceBarComponent(
    assistantState: AssistantState,
    isRecording: Boolean,
    isContinuousWaiting: Boolean,
    continuousRemainSeconds: Int,
    isSpeaking: Boolean,
    isConnected: Boolean,
    isAiStreaming: Boolean,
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
    val listening = isRecording || isContinuousWaiting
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
            statusColor = Color.White.copy(alpha = 0.62f)
        }
    }

    // 录音时用波形占位，其余时候展示最近一轮对话
    val lastUser = messages.lastOrNull { it.isFromUser && !it.isSystem }
    val lastAi = messages.lastOrNull { !it.isFromUser && !it.isSystem }
    val showMessages = !isRecording && (lastUser != null || lastAi != null)

    Surface(
        modifier = modifier
            // 有对话内容时给足高度（状态行 + 一行提问 + 三行回答），空态时收紧
            .heightIn(min = if (showMessages) 138.dp else 72.dp)
            .clickable { onTap() },
        shape = RoundedCornerShape(20.dp),
        color = Color.White.copy(alpha = 0.08f),
        border = if (listening) {
            BorderStroke(1.dp, statusColor.copy(alpha = 0.45f))
        } else {
            BorderStroke(1.dp, Color.White.copy(alpha = 0.06f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(
                when {
                    isRecording -> 10.dp
                    showMessages -> 9.dp
                    else -> 0.dp
                }
            )
        ) {
            // 状态行
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(
                            color = if (listening) statusColor else statusColor.copy(alpha = 0.5f),
                            shape = CircleShape
                        )
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = statusText,
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    color = statusColor,
                    fontWeight = if (listening) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isRecording) {
                // 一排细波形铺满宽度，让"确实在收音"有可见反馈（原来只有一个静态圆点）
                InlineWaveform(
                    bars = waveformBars,
                    color = statusColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp)
                )
            }

            // 最近一轮对话：用户一行浅灰，小智的回答给三行窗口并自动滚动。
            // 长文/读步骤时不再被省略号截断，用户能跟着滚下来的文字读完。
            if (showMessages) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    lastUser?.let { msg ->
                        Text(
                            text = "你：${msg.content}",
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            color = Color.White.copy(alpha = 0.5f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    lastAi?.let { msg ->
                        AutoScrollText(
                            text = msg.content,
                            fontSize = 16.sp,
                            lineHeight = 23.sp,
                            color = Color.White.copy(alpha = 0.95f),
                            maxLines = 3,
                            resetKey = msg.id,
                            // 还在出字时只跟随底部；说完了才回顶部完整重放一遍
                            streaming = isAiStreaming
                        )
                    }
                }
            }
        }
    }
}

/**
 * 内联波形：把 12 个采样值插值成 40 根细条铺满整宽。
 *
 * 之前用的是固定 4dp 宽 + 6dp 间距的 Row，栏体变宽后中间只剩一小撮，
 * 看着像"一排省略号"。Canvas 直接按宽度均分，疏密跟着屏幕走。
 */
@Composable
private fun InlineWaveform(
    bars: List<Float>,
    color: Color,
    modifier: Modifier = Modifier
) {
    val source = rememberNonEmptyBars(bars)

    Canvas(modifier = modifier) {
        val count = 40
        val cell = size.width / count
        val barW = cell * 0.42f
        val minH = 3f

        for (i in 0 until count) {
            // 两端向中间取源值，形成对称的声波形状
            val pos = if (i < count / 2) {
                (count / 2 - i) * source.size / (count / 2)
            } else {
                (i - count / 2) * source.size / (count / 2)
            }
            val amp = source[pos.coerceIn(0, source.lastIndex)].coerceIn(0f, 1f)
            val h = minH + amp * (size.height - minH)
            drawRoundRect(
                color = color.copy(alpha = 0.30f + 0.55f * amp),
                topLeft = Offset(cell * i + (cell - barW) / 2f, (size.height - h) / 2f),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f)
            )
        }
    }
}

@Composable
private fun rememberNonEmptyBars(bars: List<Float>): List<Float> =
    androidx.compose.runtime.remember(bars) {
        if (bars.isEmpty()) listOf(0f) else bars
    }
