package com.lumi.assistant.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.lumi.assistant.config.AppSettings
import com.lumi.assistant.network.HealthCheckResult
import com.lumi.assistant.network.ActivationState
import java.text.SimpleDateFormat
import java.util.*

/**
 * 设置页面
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    healthCheck: HealthCheckResult,
    activation: ActivationState,
    onRetryActivation: () -> Unit,
    onOpenChat: () -> Unit,
    onNavigateBack: () -> Unit,
    onUpdateVadSilenceThreshold: (Long) -> Unit,
    onUpdateVadVolumeThreshold: (Int) -> Unit,
    onUpdateWakeupKeyword: (String) -> Unit,
    onUpdateWeatherEnabled: (Boolean) -> Unit,
    onUpdateWeatherApiKey: (String) -> Unit,
    onUpdateWeatherCredentialsId: (String) -> Unit,
    onPerformHealthCheck: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            // 健康检测部分
            HealthCheckSection(
                healthCheck = healthCheck,
                onPerformHealthCheck = onPerformHealthCheck
            )

            // VAD 配置部分
            SettingsSection(title = "语音活动检测 (VAD)") {
                // 静音阈值
                SliderSetting(
                    label = "静音阈值",
                    value = settings.vad.silenceThreshold.toFloat(),
                    valueRange = 500f..5000f,
                    steps = 8,
                    unit = "ms",
                    onValueChange = { onUpdateVadSilenceThreshold(it.toLong()) }
                )

                // 音量阈值
                SliderSetting(
                    label = "音量阈值",
                    value = settings.vad.volumeThreshold.toFloat(),
                    valueRange = 100f..2000f,
                    steps = 18,
                    unit = "",
                    onValueChange = { onUpdateVadVolumeThreshold(it.toInt()) }
                )
            }

            ActivationSection(
                activation = activation,
                onRetryActivation = onRetryActivation
            )

            SettingsSection(title = "与小智对话") {
                Text(
                    text = "直接和小智聊天：文字输入，或按住麦克风说话、松手发送。不依赖唤醒词。",
                    style = MaterialTheme.typography.bodySmall
                )
                Button(
                    onClick = onOpenChat,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("打开对话")
                }
            }

            // 开机自启动说明
            // 代码侧已经监听 BOOT_COMPLETED/QUICKBOOT_POWERON 并拉起界面，
            // 但 MIUI 还有两道系统级闸门（自启动管理、后台弹出界面），只能引导用户去开。
            SettingsSection(title = "开机自启动") {
                Text(
                    text = "已开启：开机后自动拉起待机界面，并启动麦克风前台服务开始监听唤醒词。",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "小米/红米需额外授权，否则系统会拦掉开机广播或拒绝后台弹出界面：" +
                        "① 安全中心 → 自启动管理 → 允许本应用；" +
                        "② 权限管理 → 后台弹出界面 → 允许。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val context = LocalContext.current
                OutlinedButton(
                    onClick = { openAutoStartSettings(context) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("打开权限设置")
                }
            }

            // 唤醒词配置部分
            SettingsSection(title = "唤醒词配置") {
                var keyword by remember(settings.wakeup.keyword) {
                    mutableStateOf(settings.wakeup.keyword)
                }

                // 常用唤醒词：标签组按宽度自动换行。
                // 之前是固定 Row，三个词在窄屏上会挤成一行、最后一个被裁到屏幕外。
                Text(
                    text = "常用唤醒词",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val current = com.lumi.assistant.wakeup.WakeupConfig.resolveName(keyword)
                    com.lumi.assistant.wakeup.WakeupConfig.AVAILABLE_MODELS.keys.forEach { name ->
                        FilterChip(
                            selected = current == name,
                            onClick = {
                                keyword = name
                                // 点一下就用，不必再按一次"保存"
                                if (settings.wakeup.keyword != name) onUpdateWakeupKeyword(name)
                            },
                            label = { Text(name) }
                        )
                    }
                }

                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    label = { Text("自定义唤醒词") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    supportingText = {
                        Text("填上面的内置词，或直接粘关键词行，如 n ǐ h ǎo x iǎo zh ì @你好小智")
                    }
                )

                Text(
                    text = "唤醒词由内置中文关键词模型（sherpa-onnx KWS）识别，保存后立即生效，不需要训练。" +
                        "想加新词，在 assets/kws/keywords.txt 里补一行拼音即可。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (keyword != settings.wakeup.keyword) {
                    Button(
                        onClick = { onUpdateWakeupKeyword(keyword) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("保存唤醒词")
                    }
                }
            }

            // 天气设置部分
            SettingsSection(title = "天气设置") {
                // 启用开关
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "启用天气功能",
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = "在待机界面显示实时天气信息",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Switch(
                        checked = settings.weather.enabled,
                        onCheckedChange = onUpdateWeatherEnabled
                    )
                }

                // 凭据ID 输入
                if (settings.weather.enabled) {
                    var credentialsId by remember(settings.weather.credentialsId) {
                        mutableStateOf(settings.weather.credentialsId)
                    }

                    OutlinedTextField(
                        value = credentialsId,
                        onValueChange = { credentialsId = it },
                        label = { Text("和风天气凭据ID") },
                        placeholder = { Text("请输入您的凭据ID") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        supportingText = {
                            Text("在 dev.qweather.com 获取的公共凭据ID")
                        }
                    )

                    if (credentialsId != settings.weather.credentialsId) {
                        Button(
                            onClick = { onUpdateWeatherCredentialsId(credentialsId) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("保存凭据ID")
                        }
                    }
                }

                // API Key 输入
                if (settings.weather.enabled) {
                    var apiKey by remember(settings.weather.apiKey) {
                        mutableStateOf(settings.weather.apiKey)
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("和风天气 API Key") },
                        placeholder = { Text("请输入您的 API Key") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        supportingText = {
                            Text("在 dev.qweather.com 注册获取免费 API Key")
                        }
                    )

                    if (apiKey != settings.weather.apiKey) {
                        Button(
                            onClick = { onUpdateWeatherApiKey(apiKey) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("保存 API Key")
                        }
                    }

                    // 提示信息
                    if (settings.weather.apiKey.isBlank() || settings.weather.credentialsId.isBlank()) {
                        Text(
                            text = "⚠️ 请先配置凭据ID和API Key 才能使用天气功能",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * 跳到系统的自启动/权限管理页。
 *
 * MIUI 的自启动管理没有公开的 action，只能靠它私有的 APP_PERM_EDITOR；
 * 跳不过去就退回应用详情页，至少用户能顺着找到权限入口。
 */
private fun openAutoStartSettings(context: android.content.Context) {
    val candidates = listOf(
        android.content.Intent("miui.intent.action.APP_PERM_EDITOR")
            .putExtra("extra_pkgname", context.packageName),
        android.content.Intent("miui.intent.action.OP_AUTO_START")
            .putExtra("extra_pkgname", context.packageName),
        android.content.Intent(
            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            android.net.Uri.parse("package:${context.packageName}")
        )
    )
    for (intent in candidates) {
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
}

/**
 * 官方小智设备绑定状态
 * - 已绑定：显示绿色状态
 * - 未绑定：显示 6 位验证码，引导用户去 xiaozhi.me 控制台绑定
 */
@Composable
private fun ActivationSection(
    activation: ActivationState,
    onRetryActivation: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (activation.isActivated) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "设备绑定（小智官方）",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )

            if (activation.isActivated) {
                Text(
                    text = "✓ 设备已绑定，可正常使用语音对话",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            } else {
                Text(
                    text = activation.message ?: "设备尚未绑定",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )

                if (!activation.code.isNullOrEmpty()) {
                    Text(
                        text = "请在 xiaozhi.me 控制台输入以下验证码绑定设备：",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    // 6 位验证码大字展示
                    Text(
                        text = activation.code.chunked(1).joinToString(" "),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                    Text(
                        text = "绑定后无需操作，应用会自动检测并连接",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }

                if (activation.error != null) {
                    Text(
                        text = "⚠ ${activation.error}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                Button(
                    onClick = onRetryActivation,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (activation.code != null) "刷新验证码" else "重新获取验证码")
                }
            }
        }
    }
}

/**
 * 设置区块组件
 */
@Composable
private fun SettingsSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

/**
 * 滑块设置组件
 */
@Composable
private fun SliderSetting(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    unit: String,
    onValueChange: (Float) -> Unit
) {
    var sliderValue by remember(value) { mutableFloatStateOf(value) }

    Column {
        Text(
            text = "$label: ${sliderValue.toInt()}$unit",
            style = MaterialTheme.typography.bodyMedium
        )
        Slider(
            value = sliderValue,
            onValueChange = { sliderValue = it },
            onValueChangeFinished = { onValueChange(sliderValue) },
            valueRange = valueRange,
            steps = steps
        )
    }
}

/**
 * 健康检测部分
 */
@Composable
private fun HealthCheckSection(
    healthCheck: HealthCheckResult,
    onPerformHealthCheck: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (healthCheck.internetConnected && healthCheck.serverReachable) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.errorContainer
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 标题和刷新按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "网络健康检测",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )

                TextButton(onClick = onPerformHealthCheck) {
                    Text("刷新")
                }
            }

            // 互联网连接状态
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (healthCheck.internetConnected) "✓" else "✗",
                    style = MaterialTheme.typography.titleLarge,
                    color = if (healthCheck.internetConnected)
                        MaterialTheme.colorScheme.primary
                    else
                        MaterialTheme.colorScheme.error
                )
                Column {
                    Text(
                        text = "互联网连接",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    if (healthCheck.internetConnected && healthCheck.internetLatency > 0) {
                        Text(
                            text = "延迟: ${healthCheck.internetLatency}ms",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                        )
                    }
                }
            }

            // 服务器可达性
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (healthCheck.serverReachable) "✓" else "✗",
                    style = MaterialTheme.typography.titleLarge,
                    color = if (healthCheck.serverReachable)
                        MaterialTheme.colorScheme.primary
                    else
                        MaterialTheme.colorScheme.error
                )
                Column {
                    Text(
                        text = "语音助手服务器",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    if (healthCheck.serverReachable && healthCheck.serverLatency > 0) {
                        Text(
                            text = "延迟: ${healthCheck.serverLatency}ms",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                        )
                    }
                }
            }

            // 错误信息
            if (healthCheck.errorMessage != null) {
                Text(
                    text = "错误: ${healthCheck.errorMessage}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            // 最后检测时间
            if (healthCheck.lastCheckTime > 0) {
                val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                val timeStr = timeFormat.format(Date(healthCheck.lastCheckTime))
                Text(
                    text = "最后检测: $timeStr",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.6f)
                )
            }
        }
    }
}
