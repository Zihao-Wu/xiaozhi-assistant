package com.lumi.assistant.standby

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.lumi.assistant.standby.components.VoiceBarComponent
import com.lumi.assistant.standby.pages.ClockPage
import com.lumi.assistant.ui.components.MusicCard
import com.lumi.assistant.ui.components.TopInfoBar
import com.lumi.assistant.viewmodel.AssistantState
import com.lumi.assistant.viewmodel.VoiceAssistantState
import com.lumi.assistant.viewmodel.WeatherViewModel

/**
 * 待机桌面容器——单层布局。
 *
 * 之前是"页面内容 + 插槽层 + 半透明黑色遮罩"三层叠在一起：
 * 只要不是 IDLE 状态就盖一层 85% 黑，把待机页整块盖掉，视觉上像另一个页面；
 * 同时时间出现了两次（顶部状态栏一次、中央大时钟一次）。
 *
 * 现在所有元素都在同一图层，直接叠在背景上，不再有任何遮罩：
 *
 * ```
 * ┌──────────────────────────────┐
 * │ 23:41   ● ●            ⚙    │  左上角：时间/日期/天气，右上角：连接与设置
 * │ 12月02日 周三                 │
 * │ ☁ 21°C 阴                    │
 * │                              │
 * │           ( 表情 )            │  中间：角色，画面主体
 * │                              │
 * │ ┌──────────────────────────┐ │
 * │ │ ♪ 晴天 · 周杰伦  ━━━━───  │ │  音乐卡片（播放时出现）
 * │ └──────────────────────────┘ │
 * │ ┌──────────────────────────┐ │
 * │ │ ● 我在听，请说…            │ │  底部对话区
 * │ │ 小智：……                   │ │
 * │ └──────────────────────────┘ │
 * └──────────────────────────────┘
 * ```
 */
@Composable
fun StandbyContainer(
    state: VoiceAssistantState,
    wakeupKeyword: String,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onTapVoiceBar: () -> Unit = {}
) {
    val weatherViewModel: WeatherViewModel = hiltViewModel()
    val weatherState by weatherViewModel.weatherState.collectAsState()

    val navController = rememberNavController()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF161A23), Color(0xFF0A0C11))
                )
            )
    ) {
        // 内容层：页面（目前只有角色）
        NavHost(
            navController = navController,
            startDestination = "clock",
            modifier = Modifier.fillMaxSize()
        ) {
            composable("clock") {
                ClockPage().Content(Modifier, state)
            }
        }

        // 左上角：时间 / 日期；右上角：天气 / 连接状态 / 设置
        //
        // 这里刻意不加 status bar 的 inset padding：应用以 windowFullscreen 方式全屏运行，
        // 状态栏已经隐藏，再按 inset 预留一次就会在顶部留出一条空白（用户看到的就是"顶上还有空间"）。
        TopInfoBar(
            weatherState = weatherState,
            internetConnected = state.healthCheck.internetConnected,
            serverConnected = state.healthCheck.serverReachable,
            onNavigateToSettings = onNavigateToSettings,
            modifier = Modifier.align(Alignment.TopStart)
        )

        // 绑定引导
        val act = state.activation
        if (!act.isActivated && !act.code.isNullOrEmpty() && state.currentState == AssistantState.IDLE) {
            ActivationCard(
                code = act.code,
                message = act.message,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp)
            )
        }

        // 底部：音乐卡片 + 对话区
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Bottom))
                .padding(horizontal = 16.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            state.music?.let { music ->
                MusicCard(music = music, modifier = Modifier.fillMaxWidth())
            }

            VoiceBarComponent(
                assistantState = state.currentState,
                isRecording = state.isRecording,
                isContinuousWaiting = state.isContinuousWaiting,
                continuousRemainSeconds = state.continuousRemainSeconds,
                isSpeaking = state.isSpeaking,
                isConnected = state.isConnected,
                isAiStreaming = state.isAiStreaming,
                waveformBars = state.waveformBars,
                messages = state.messages,
                wakeupKeyword = wakeupKeyword,
                modifier = Modifier.fillMaxWidth(),
                onTap = onTapVoiceBar
            )
        }
    }
}

@Composable
private fun ActivationCard(
    code: String,
    message: String?,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = Color(0xFF1E1E2E).copy(alpha = 0.94f)
        )
    ) {
        Column(
            modifier = Modifier
                .padding(24.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "请在小智控制台绑定设备",
                color = Color.White,
                fontSize = 16.sp,
                textAlign = TextAlign.Center
            )
            Text(
                text = "xiaozhi.me/console/agents",
                color = Color(0xFF9E9E9E),
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
            Text(
                text = code.chunked(1).joinToString(" "),
                color = Color(0xFF4FC3F7),
                fontSize = 34.sp,
                textAlign = TextAlign.Center
            )
            Text(
                text = message ?: "输入验证码后自动连接",
                color = Color(0xFFB0B0B0),
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}
