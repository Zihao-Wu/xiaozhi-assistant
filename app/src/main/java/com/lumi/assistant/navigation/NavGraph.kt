package com.lumi.assistant.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.lumi.assistant.standby.StandbyContainer
import com.lumi.assistant.ui.ChatScreen
import com.lumi.assistant.ui.SettingsScreen
import com.lumi.assistant.viewmodel.SettingsViewModel
import com.lumi.assistant.viewmodel.VoiceAssistantViewModel

/**
 * 应用导航图
 */
@Composable
fun LumiNavGraph(
    navController: NavHostController,
    viewModel: VoiceAssistantViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.state.collectAsState()
    val settingsViewModel: SettingsViewModel = hiltViewModel()
    val settings by settingsViewModel.settings.collectAsState()

    NavHost(
        navController = navController,
        startDestination = Routes.STANDBY,
        modifier = modifier
    ) {
        // 主页面（待机模式）- 使用新的组件插槽系统
        composable(Routes.STANDBY) {
            StandbyContainer(
                state = state,
                // 显示名取模型实际支持的唤醒词，避免界面提示一个模型根本不识别的词
                wakeupKeyword = com.lumi.assistant.wakeup.WakeupConfig.resolveName(settings.wakeup.keyword),
                onNavigateToSettings = {
                    navController.navigate(Routes.SETTINGS)
                },
                onTapVoiceBar = viewModel::startManualListening
            )
        }

        // 设置页面
        composable(Routes.SETTINGS) {
            SettingsScreen(
                settings = settings,
                healthCheck = state.healthCheck,
                // $XBH_AI_PATCH_BEGIN official-xiaozhi-ota: 绑定状态 + 去掉服务器地址回调
                activation = state.activation,
                onRetryActivation = viewModel::retryActivation,
                // $XBH_AI_PATCH_END official-xiaozhi-ota
                onOpenChat = { navController.navigate(Routes.CHAT) },
                onNavigateBack = {
                    navController.popBackStack()
                },
                onUpdateVadSilenceThreshold = settingsViewModel::updateVadSilenceThreshold,
                onUpdateVadVolumeThreshold = settingsViewModel::updateVadVolumeThreshold,
                onUpdateWakeupKeyword = settingsViewModel::updateWakeupKeyword,
                onUpdateWeatherEnabled = settingsViewModel::updateWeatherEnabled,
                onUpdateWeatherApiKey = settingsViewModel::updateWeatherApiKey,
                onUpdateWeatherCredentialsId = settingsViewModel::updateWeatherCredentialsId,
                onPerformHealthCheck = viewModel::performHealthCheck
            )
        }

        // $XBH_AI_PATCH_BEGIN chat-test-page: 文本对话验证页
        composable(Routes.CHAT) {
            ChatScreen(
                state = state,
                onSend = viewModel::sendChatText,
                onReconnect = viewModel::retryActivation,
                onBack = { navController.popBackStack() },
                onClear = viewModel::clearMessages
            )
        }
        // $XBH_AI_PATCH_END chat-test-page
    }
}
