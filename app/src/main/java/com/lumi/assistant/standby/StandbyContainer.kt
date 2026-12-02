package com.lumi.assistant.standby

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.lumi.assistant.standby.pages.ClockPage
import com.lumi.assistant.viewmodel.VoiceAssistantState
import com.lumi.assistant.viewmodel.AssistantState

/**
 * 待机桌面容器
 * 管理：组件插槽层 + 待机页面导航
 */
@Composable
fun StandbyContainer(
    state: VoiceAssistantState,
    wakeupKeyword: String,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
    onTapVoiceBar: () -> Unit = {}
) {
    // 当前页面的插槽配置
    var currentSlotConfig by remember { mutableStateOf(SlotConfiguration.Default) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // 内容层：待机页面导航
        //
        // 原先在非 IDLE 状态下给整层加 24dp 模糊（避免与旧对话浮层重叠）。
        // 现在对话内容只在底部语音栏，不再遮挡中间区域；而中间的角色表情
        // 恰恰要在"说话/响应"时被看清，模糊掉就没意义了，因此移除。
        // 顺带省掉老设备上每帧一次的高斯模糊开销。
        NavHost(
            navController = navController,
            startDestination = "clock",  // 默认显示时钟页
            modifier = Modifier.fillMaxSize()
        ) {
            // 时钟页（第一版实现）
            composable("clock") {
                val page = ClockPage()

                // 更新插槽配置
                LaunchedEffect(Unit) {
                    currentSlotConfig = page.slotConfiguration
                }

                // 渲染页面内容
                // 配合 StandbyPage.Content 移除接口默认参数（Compose Compiler bug 规避）
                page.Content(Modifier, state)
            }

            // 未来可添加更多待机页面...
            // composable("calendar") { CalendarPage().Content() }
            // composable("photo_frame") { PhotoFramePage().Content() }
        }

        // 插槽层：浮动组件（覆盖在内容之上）
        ComponentSlotLayer(
            slotConfiguration = currentSlotConfig,
            assistantState = state,
            wakeupKeyword = wakeupKeyword,
            onNavigateToSettings = onNavigateToSettings,
            onTapVoiceBar = onTapVoiceBar
        )

        val act = state.activation
        if (!act.isActivated && !act.code.isNullOrEmpty() && state.currentState == AssistantState.IDLE) {
            Card(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                colors = CardDefaults.cardColors(
                    containerColor = Color(0xFF1E1E2E).copy(alpha = 0.92f)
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
                        text = act.code.chunked(1).joinToString(" "),
                        color = Color(0xFF4FC3F7),
                        fontSize = 34.sp,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = act.message ?: "输入验证码后自动连接",
                        color = Color(0xFFB0B0B0),
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}
