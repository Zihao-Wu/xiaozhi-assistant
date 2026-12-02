package com.lumi.assistant.ui.content

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.res.Configuration
import com.lumi.assistant.model.WeatherState
import com.lumi.assistant.ui.components.CompanionFace
import com.lumi.assistant.ui.components.CompanionMood
import com.lumi.assistant.ui.components.WeatherDisplay
import com.lumi.assistant.ui.utils.getCurrentDate
import com.lumi.assistant.ui.utils.getCurrentTime
import com.lumi.assistant.viewmodel.AssistantState
import com.lumi.assistant.viewmodel.VoiceAssistantState
import kotlinx.coroutines.delay

/**
 * 待机模式内容：角色表情 + 时间 + 日期 + 天气
 *
 * 字号按可用宽度自适应：原先竖屏写死 140sp，在 720p 手机上 "23:04" 会超出屏宽被裁切，
 * 并与其它元素重叠。这里改为按容器宽度推算，任何屏幕都不会溢出。
 *
 * 中间的 [CompanionFace] 会随对话状态换表情（在听/思考/说话/离线），
 * 让"设备现在到底在干嘛"不用读文字也能看出来。
 */
@Composable
fun IdleModeContent(
    weatherState: WeatherState,
    assistantState: VoiceAssistantState,
    modifier: Modifier = Modifier
) {
    // 当前时间（每秒更新）
    var currentTime by remember { mutableStateOf(getCurrentTime()) }

    LaunchedEffect(Unit) {
        while (true) {
            currentTime = getCurrentTime()
            delay(1000) // 每秒更新一次
        }
    }

    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val currentDate = getCurrentDate()

    val mood = remember(assistantState) { assistantState.toCompanionMood() }
    // 说话/聆听时用实时音量驱动光晕，静默时给一个稳定的低值
    val level = remember(assistantState.waveformBars) {
        val recent = assistantState.waveformBars.takeLast(8)
        if (recent.isEmpty()) 0f else (recent.sum() / recent.size).coerceIn(0f, 1f)
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val widthDp = maxWidth.value

        if (isLandscape) {
            // 横屏：角色在左，时间居中，日期与天气在右
            val clockSize = (widthDp * 0.155f).coerceIn(40f, 96f)
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CompanionFace(
                    mood = mood,
                    level = level,
                    modifier = Modifier.size((clockSize * 1.5f).dp)
                )

                Text(
                    text = currentTime,
                    fontSize = clockSize.sp,
                    fontWeight = FontWeight.Light,
                    color = Color.White,
                    maxLines = 1,
                    softWrap = false,
                    letterSpacing = (clockSize * 0.03f).sp
                )

                Column(
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = currentDate,
                        fontSize = (clockSize * 0.26f).coerceIn(16f, 30f).sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.9f),
                        maxLines = 1
                    )

                    WeatherDisplay(
                        weatherState = weatherState,
                        textColor = Color.White,
                        iconSize = (clockSize * 0.42f).toInt().coerceIn(28, 56),
                        temperatureFontSize = (clockSize * 0.30f).coerceIn(20f, 36f).sp,
                        descriptionFontSize = (clockSize * 0.17f).coerceIn(13f, 20f).sp
                    )
                }
            }
        } else {
            // 竖屏：角色在上，时间/日期/天气依次向下居中
            // 总高预留：角色 ~1.15×时钟字号 + 时钟行高 + 日期 + 天气 + 间距
            val clockSize = (widthDp * 0.255f).coerceIn(38f, 100f)
            val faceSize = (clockSize * 1.15f).dp

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                CompanionFace(
                    mood = mood,
                    level = level,
                    modifier = Modifier.size(faceSize)
                )

                Spacer(Modifier.height(4.dp))

                Text(
                    text = currentTime,
                    fontSize = clockSize.sp,
                    fontWeight = FontWeight.Light,
                    color = Color.White,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center,
                    letterSpacing = (clockSize * 0.03f).sp
                )

                Spacer(Modifier.height(8.dp))

                Text(
                    text = currentDate,
                    fontSize = (clockSize * 0.21f).coerceIn(14f, 26f).sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White.copy(alpha = 0.9f),
                    maxLines = 1,
                    textAlign = TextAlign.Center
                )

                Spacer(Modifier.height(14.dp))

                WeatherDisplay(
                    weatherState = weatherState,
                    textColor = Color.White,
                    iconSize = (clockSize * 0.40f).toInt().coerceIn(26, 48),
                    temperatureFontSize = (clockSize * 0.32f).coerceIn(22f, 36f).sp,
                    descriptionFontSize = (clockSize * 0.18f).coerceIn(14f, 22f).sp
                )
            }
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
